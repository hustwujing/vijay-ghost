package com.termux.app.mobile.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.View;
import com.termux.R;
import com.termux.app.mobile.runtime.RelayHealthProbe;
import com.termux.app.mobile.runtime.RelayMaintenance;
import com.termux.app.mobile.runtime.RelayTunnelService;
import java.text.DateFormat;
import java.util.Date;

/** A small diagram driven only by measured reverse-path health. */
public final class TunnelStatusView extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TunnelMonitor monitor=new TunnelMonitor();
    private RelayHealthProbe.Snapshot snapshot=new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0);
    private boolean compact,active;
    private long retryRevision;
    private boolean awaitingRetry;
    private final Runnable countdown=new Runnable(){public void run(){
        if(!active)return;
        boolean pending=RelayTunnelService.retryPending();
        long revision=RelayTunnelService.retryRevision();
        if(pending && !awaitingRetry)setSnapshot(new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0));
        if(!pending && (awaitingRetry || retryRevision!=revision))monitor.refresh();
        retryRevision=revision;
        awaitingRetry=pending;
        renderSession();updateDescription();invalidate();postDelayed(this,1000);
    }};
    public TunnelStatusView(Context c){this(c,null);}
    public TunnelStatusView(Context c,AttributeSet a){super(c,a);setClickable(true);setFocusable(true);setOnClickListener(v->showDetails());updateDescription();}
    public void setCompact(boolean value){compact=value;invalidate();}
    public void start(){if(active)return;active=true;retryRevision=RelayTunnelService.retryRevision();awaitingRetry=RelayTunnelService.retryPending();monitor.start(this::setSnapshot);post(countdown);}
    public void stop(){active=false;monitor.stop();removeCallbacks(countdown);}
    private android.widget.TextView sessionLabel,homeStatus;
    public void bindSession(android.widget.TextView view,android.widget.TextView status){sessionLabel=view;homeStatus=status;renderSession();}
    private void renderSession(){
        if(sessionLabel==null)return;
        String state="手机回连 · "+label();
        if (!state.contentEquals(homeStatus.getText())) homeStatus.setText(state);
        homeStatus.setTextColor(tint());
        String session="Relay 会话 · "+snapshot.sessionLabel();
        if (!session.contentEquals(sessionLabel.getText())) sessionLabel.setText(session);
    }
    public void setSnapshot(RelayHealthProbe.Snapshot value){snapshot=value;renderSession();updateDescription();invalidate();}
    public RelayHealthProbe.State getState(){return snapshot.state;}
    private String label(){
        if(RelayTunnelService.isPaused(getContext()))return "回连已暂停";
        if(RelayTunnelService.retryPending())return "正在重连并验证";
        if(RelayTunnelService.currentState()==RelayMaintenance.State.RETRYING &&
                "credential_unavailable".equals(RelayTunnelService.failureReason()))return "密码暂时无法读取";
        if("listener_start_failed".equals(snapshot.reason))return "手机监听启动失败";
        if("port_unavailable".equals(snapshot.reason))return "固定端口不可用";
        if(snapshot.state!=RelayHealthProbe.State.HEALTHY && snapshot.state!=RelayHealthProbe.State.RUNTIME_UNAVAILABLE){
            RelayMaintenance.State maintenance=RelayTunnelService.currentState();
            if(maintenance==RelayMaintenance.State.CREDENTIAL_REQUIRED)return "需要登录凭证";
            if(maintenance==RelayMaintenance.State.CONNECTING || maintenance==RelayMaintenance.State.RETRYING)return RelayTunnelService.retrySeconds()>0?RelayTunnelService.retrySeconds()+" 秒后自动重试":"正在自动重连";
        }
        switch(snapshot.state){case HEALTHY:return "通道已连通";case CHECKING:return "正在检查";case PARTIAL:return "通道待恢复";case RUNTIME_UNAVAILABLE:return "运行环境未就绪";default:return "尚未连接";}
    }
    private void updateDescription(){setContentDescription("Relay 会话"+snapshot.sessionLabel()+"，手机回连："+label()+"，点按查看详情");}
    private int tint(){
        if(RelayTunnelService.isPaused(getContext()))return RelayUi.color(getContext(),R.color.mr_secondary);
        if(snapshot.state!=RelayHealthProbe.State.HEALTHY && snapshot.state!=RelayHealthProbe.State.RUNTIME_UNAVAILABLE){
            RelayMaintenance.State maintenance=RelayTunnelService.currentState();
            if(maintenance==RelayMaintenance.State.CREDENTIAL_REQUIRED)return RelayUi.color(getContext(),R.color.mr_orange);
            if(maintenance==RelayMaintenance.State.CONNECTING || maintenance==RelayMaintenance.State.RETRYING)return RelayUi.color(getContext(),R.color.mr_blue);
        }
        switch(snapshot.state){case HEALTHY:return RelayUi.color(getContext(),R.color.mr_green);case PARTIAL:return RelayUi.color(getContext(),R.color.mr_orange);case CHECKING:return RelayUi.color(getContext(),R.color.mr_blue);default:return RelayUi.color(getContext(),R.color.mr_secondary);}
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);float density=getResources().getDisplayMetrics().density;
        canvas.save();canvas.scale(density,density);float w=getWidth()/density,h=getHeight()/density;
        int color=tint();float left=compact?12:42,right=w-left,y=compact?h/2:42;
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(compact?1.7f:2);paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(compact&&homeStatus==null?0xFF455166:RelayUi.color(getContext(),R.color.mr_border));
        canvas.drawLine(left+12,y,right-12,y,paint);
        boolean flowing=snapshot.state==RelayHealthProbe.State.HEALTHY&&!RelayTunnelService.isPaused(getContext());
        boolean probing=snapshot.state==RelayHealthProbe.State.CHECKING ||
            (!flowing && (RelayTunnelService.currentState()==RelayMaintenance.State.CONNECTING || RelayTunnelService.currentState()==RelayMaintenance.State.RETRYING));
        if(flowing || probing){
            paint.setColor(color);paint.setAlpha(flowing?180:90);
            canvas.drawLine(left+12,y-3,right-12,y-3,paint);
            canvas.drawLine(left+12,y+3,right-12,y+3,paint);paint.setAlpha(255);
            boolean animate=active&&Settings.Global.getFloat(getContext().getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0;
            float phase=animate?(SystemClock.uptimeMillis()%2200)/2200f:.5f;
            float from=left+17,to=right-17;
            float forward=from+(to-from)*phase,backward=to-(to-from)*phase;
            canvas.drawLine(forward-3,y-6,forward,y-3,paint);canvas.drawLine(forward,y-3,forward-3,y,paint);
            canvas.drawLine(backward+3,y,backward,y+3,paint);canvas.drawLine(backward,y+3,backward+3,y+6,paint);
            if(animate)postInvalidateDelayed(40);
        }
        paint.setStyle(Paint.Style.FILL);paint.setColor(color);paint.setAlpha(18);
        canvas.drawCircle(left,y,compact?10:22,paint);canvas.drawCircle(right,y,compact?10:22,paint);paint.setAlpha(255);
        paint.setStyle(Paint.Style.STROKE);paint.setColor(color);
        if(compact){canvas.drawCircle(left,y,3,paint);canvas.drawCircle(right,y,3,paint);}
        else{
            canvas.drawRoundRect(left-7,y-12,left+7,y+12,3,3,paint);canvas.drawLine(left-2,y+8,left+2,y+8,paint);
            canvas.drawRoundRect(right-10,y-10,right+10,y-1,2,2,paint);canvas.drawRoundRect(right-10,y+3,right+10,y+12,2,2,paint);
            canvas.drawPoint(right-5,y-6,paint);canvas.drawPoint(right-5,y+7,paint);
            paint.setStyle(Paint.Style.FILL);paint.setTextAlign(Paint.Align.CENTER);paint.setTextSize(12);
            paint.setColor(RelayUi.color(getContext(),R.color.mr_secondary));canvas.drawText("手机",left,82,paint);canvas.drawText("Relay",right,82,paint);
            paint.setColor(color);paint.setTextSize(13);canvas.drawText(label(),w/2,82,paint);
        }
        if(flowing){
            paint.setColor(compact&&homeStatus==null?0xFF111821:RelayUi.color(getContext(),R.color.mr_surface));paint.setStyle(Paint.Style.FILL);canvas.drawCircle(w/2,y,10,paint);
            paint.setColor(color);paint.setStyle(Paint.Style.STROKE);canvas.drawLine(w/2-4,y,w/2-1,y+3,paint);canvas.drawLine(w/2-1,y+3,w/2+5,y-4,paint);
        }
        canvas.restore();
    }
    private void showDetails(){
        boolean paused=RelayTunnelService.isPaused(getContext());
        boolean healthy=snapshot.state==RelayHealthProbe.State.HEALTHY;
        boolean blocked=new com.termux.app.mobile.runtime.ChannelControls(getContext()).isAuthBlocked();
        String detail=snapshot.state==RelayHealthProbe.State.HEALTHY?"已通过 Relay 验证到本手机的回连通道。":
            snapshot.state==RelayHealthProbe.State.RUNTIME_UNAVAILABLE?"连接组件尚未准备完成。请等待初始化；若准备失败，可返回设置点击“重试准备环境”。无需重新注册账号。":
            snapshot.state==RelayHealthProbe.State.CHECKING?"正在检查连接，请稍候。":
            "通道尚未通过检查，App 会持续检查并自动重连。请确认公司 VPN 已开启；若提示需要凭证，请到设置更新并保存登录密码。";
        detail="手机 → Relay 会话 · "+snapshot.sessionLabel()+"\nRelay → 手机回连 · "+label()+"\n\n"+detail;
        detail+="\n\n会话已建立表示本机 SSH 主连接在运行。新建到 Mac 的连接仍需单独检查。回连异常时，已有终端和桌面仍可能正常使用。";
        detail+="\n\n保持后台运行和通知权限有助于维持连接。若华为系统强制结束 App，请重新打开，通道会自动恢复。";
        int fixed=new com.termux.app.mobile.OnboardingStateRepository(getContext()).load().getRelayPort();
        detail+="\n\n回连端口  "+(fixed>0?"固定 "+fixed:"动态分配")+(snapshot.port>0?" · 当前 "+snapshot.port:"");
        detail+="\n可在「诊断与控制」中更改。";
        if(!healthy&&!paused){
            String reason=blocked?new com.termux.app.mobile.runtime.ChannelControls(getContext()).blockReason():
                snapshot.state==RelayHealthProbe.State.PARTIAL?snapshot.reason:RelayTunnelService.failureReason();
            detail+="\n\n最近状态："+com.termux.app.mobile.diagnostics.ConnectionDiagnosis.message(reason);
        }
        if(snapshot.state!=RelayHealthProbe.State.CHECKING)detail+="\n最近检查  "+DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(snapshot.checkedAt));
        RelayUi.sheet(new AlertDialog.Builder(getContext()).setTitle("Relay 连接详情").setMessage(detail)
            .setNegativeButton("关闭",null).setNeutralButton("诊断与控制",(d,w)->getContext().startActivity(new android.content.Intent(getContext(),com.termux.app.mobile.diagnostics.ConnectionDiagnosticsActivity.class)))
            .setPositiveButton(paused?"恢复回连":blocked?"查看认证诊断":healthy?"重新检查":"立即重试",(d,w)->{
                if(paused)RelayTunnelService.setPaused(getContext(),false);
                else if(blocked){getContext().startActivity(new android.content.Intent(getContext(),com.termux.app.mobile.diagnostics.ConnectionDiagnosticsActivity.class));return;}
                else if(!healthy) {
                    RelayTunnelService.retryNow(getContext());
                    awaitingRetry=true;
                    setSnapshot(new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0));
                    return;
                }
                monitor.refresh();
            }).create());
    }
    @Override protected void onDetachedFromWindow(){stop();super.onDetachedFromWindow();}
}
