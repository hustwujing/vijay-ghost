package com.termux.app.mobile.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.widget.*;
import com.termux.app.mobile.runtime.RelayProgress;
import com.termux.app.mobile.diagnostics.ConnectionDiagnosis;
import com.termux.app.mobile.diagnostics.ConnectionDiagnosticsActivity;
import com.termux.app.mobile.MobileRelayActivity;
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
    private RelayProgress progress;
    private boolean pending,paused,wasRetrying;
    private int fixedPort;
    private LinearLayout controls;
    private ProgressBar bar;
    private Button action;
    private TextView advice;
    private AlertDialog dialog;
    private TextView detailTitle,detailInfo,detailHelp;
    private TextView[] stages;
    private final Runnable countdown=new Runnable(){public void run(){
        if(!active)return;
        refresh();
        postDelayed(this,500);
    }};
    private void refresh(){
        paused=RelayTunnelService.isPaused(getContext());
        progress=RelayTunnelService.progress();
        pending=!paused && RelayTunnelService.reconnecting();
        if(pending || paused) snapshot=new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0);
        else if(progress!=null && progress.health!=null)snapshot=progress.health;
        else if(progress!=null)snapshot=new RelayHealthProbe.Snapshot(RelayHealthProbe.State.OFFLINE,0);
        if(wasRetrying && healthy() && isShown() && active)Toast.makeText(getContext(),"回连已恢复",Toast.LENGTH_SHORT).show();
        wasRetrying=!paused && (waiting() || (pending && (wasRetrying || RelayTunnelService.retryPending() || (progress!=null && progress.lastSuccess>0))));
        renderSession();renderDetails();updateDescription();invalidate();
    }
    private boolean healthy(){return !paused && !pending && snapshot.state==RelayHealthProbe.State.HEALTHY;}
    private boolean waiting(){return progress!=null && progress.state==RelayMaintenance.State.RETRYING;}
    private boolean blocked(){return progress!=null && progress.state==RelayMaintenance.State.CREDENTIAL_REQUIRED;}
    private String reason(){return ConnectionDiagnosis.message(progress!=null?progress.reason:snapshot.reason);}
    private String stage(){
        return progress!=null && progress.running()?progress.description(SystemClock.elapsedRealtime()):"等待连接服务响应…";
    }
    private String actionText(){
        if(paused)return "恢复回连";
        if(pending)return "重连中…";
        if(blocked())return getContext() instanceof MobileRelayActivity?"更新登录凭证":"查看认证诊断";
        return healthy()?"重新检查":"立即重试";
    }
    private void performAction(){
        if(pending)return;
        if(paused)RelayTunnelService.setPaused(getContext(),false);
        else if(blocked()){
            if(dialog!=null)dialog.dismiss();
            if(getContext() instanceof MobileRelayActivity)((MobileRelayActivity)getContext()).showRelayCredentialDialog(null);
            else openDiagnostics();
        } else RelayTunnelService.retryNow(getContext());
        refresh();
    }
    private void openDiagnostics(){
        getContext().startActivity(new android.content.Intent(getContext(),ConnectionDiagnosticsActivity.class));
    }
    void addRecoveryControls(LinearLayout parent){
        Context c=getContext();
        controls=RelayUi.column(c);
        controls.setVisibility(GONE);
        parent.addView(controls);
        RelayUi.space(controls,10);
        bar=new ProgressBar(c,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(RelayProgress.Step.values().length+1);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(RelayUi.color(c,R.color.mr_blue)));
        controls.addView(bar,-1,RelayUi.dp(c,6));
        advice=RelayUi.text(c,"",13,R.color.mr_secondary,false);
        controls.addView(advice);
        RelayUi.space(controls,6);
        action=RelayUi.button(c,"立即重试",false);
        action.setOnClickListener(v->performAction());
        controls.addView(action);
    }
    public TunnelStatusView(Context c){this(c,null);}
    public TunnelStatusView(Context c,AttributeSet a){super(c,a);setClickable(true);setFocusable(true);setOnClickListener(v->showDetails());updateDescription();}
    public void setCompact(boolean value){compact=value;invalidate();}
    public void start(){
        if(active)return;
        active=true;
        monitor.start(this::setSnapshot);
        countdown.run();
        wasRetrying=waiting() || RelayTunnelService.retryPending();
    }
    public void stop(){active=false;monitor.stop();removeCallbacks(countdown);wasRetrying=false;}
    private android.widget.TextView sessionLabel,homeStatus;
    public void bindSession(android.widget.TextView view,android.widget.TextView status){sessionLabel=view;homeStatus=status;renderSession();}
    private void renderSession(){
        if(sessionLabel==null)return;
        String state="手机回连 · "+label();
        if (!state.contentEquals(homeStatus.getText())) homeStatus.setText(state);
        homeStatus.setTextColor(tint());
        String session=pending?stage():"Relay 会话 · "+snapshot.sessionLabel()+(healthy()?" · 端口 "+snapshot.port:"");
        if(controls!=null){
            controls.setVisibility(pending || waiting() || blocked() || paused?VISIBLE:GONE);
            bar.setVisibility(pending?VISIBLE:GONE);
            bar.setProgress(progress!=null && progress.running()?progress.step.ordinal()+1:0);
            advice.setVisibility(pending || paused?GONE:VISIBLE);
            if(!pending && !paused && controls.getVisibility()==VISIBLE && !reason().contentEquals(advice.getText()))advice.setText(reason());
            action.setVisibility(pending?GONE:VISIBLE);
            if(!actionText().contentEquals(action.getText()))action.setText(actionText());
            action.setEnabled(!pending);
        }
        if (!session.contentEquals(sessionLabel.getText())) sessionLabel.setText(session);
    }
    public void setSnapshot(RelayHealthProbe.Snapshot value){snapshot=value;refresh();}
    public RelayHealthProbe.State getState(){return snapshot.state;}
    private String label(){
        if(paused)return "回连已暂停";
        if(pending)return "正在重连并验证";
        if(blocked())return "需要登录凭证";
        if(waiting())return RelayTunnelService.retrySeconds()>0?RelayTunnelService.retrySeconds()+" 秒后自动重试":"正在准备重试";
        switch(snapshot.state){case HEALTHY:return "通道已连通";case CHECKING:return "正在检查";case PARTIAL:return "通道待恢复";case RUNTIME_UNAVAILABLE:return "运行环境未就绪";default:return "尚未连接";}
    }
    private void updateDescription(){setContentDescription("Relay 会话"+snapshot.sessionLabel()+"，手机回连："+label()+"，点按查看详情");}
    private int tint(){
        if(paused)return RelayUi.color(getContext(),R.color.mr_secondary);
        if(pending)return RelayUi.color(getContext(),R.color.mr_blue);
        if(blocked())return RelayUi.color(getContext(),R.color.mr_danger);
        if(waiting())return RelayUi.color(getContext(),R.color.mr_orange);
        switch(snapshot.state){case HEALTHY:return RelayUi.color(getContext(),R.color.mr_green);case PARTIAL:return RelayUi.color(getContext(),R.color.mr_orange);case CHECKING:return RelayUi.color(getContext(),R.color.mr_blue);default:return RelayUi.color(getContext(),R.color.mr_secondary);}
    }
    private boolean animateLink(){
        return active && isShown() && getWindowVisibility()==VISIBLE &&
            Settings.Global.getFloat(getContext().getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0;
    }

    /** Keep the verified badge steady while paired waves travel away from it. */
    private void drawConnectedBadge(Canvas canvas,float width,float height,int color){
        boolean animate=animateLink();
        float phase=animate?(SystemClock.uptimeMillis()%1800)/1800f:.20f;
        canvas.translate(width/2,height/2);
        float scale=Math.min(1f,Math.min(width/64f,height/44f));
        canvas.scale(scale,scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        paint.setAlpha(32);
        canvas.drawCircle(0,0,16,paint);
        paint.setAlpha(255);
        canvas.drawCircle(0,0,12.5f,paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2.5f);
        paint.setColor(RelayUi.color(getContext(),R.color.mr_surface));
        canvas.drawLine(-5,0,-1.5f,3.5f,paint);
        canvas.drawLine(-1.5f,3.5f,5.5f,-4,paint);

        paint.setColor(color);
        paint.setStrokeWidth(2.3f);
        for(int i=0;i<2;i++){
            float t=(phase+i*.5f)%1f;
            float radius=16+14*t;
            paint.setAlpha((int)(255*Math.min(1,t*8)*(1-t*t)));
            canvas.drawArc(-radius,-radius,radius,radius,-32,64,false,paint);
            canvas.drawArc(-radius,-radius,radius,radius,148,64,false,paint);
        }
        if(animate)postInvalidateDelayed(40);
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);float density=getResources().getDisplayMetrics().density;
        canvas.save();canvas.scale(density,density);float w=getWidth()/density,h=getHeight()/density;
        int color=tint();float left=compact?12:42,right=w-left,y=compact?h/2:42;
        if(compact && homeStatus!=null && healthy()){
            drawConnectedBadge(canvas,w,h,color);
            canvas.restore();
            return;
        }
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(compact?1.7f:2);paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(compact&&homeStatus==null?0xFF455166:RelayUi.color(getContext(),R.color.mr_border));
        canvas.drawLine(left+12,y,right-12,y,paint);
        boolean flowing=healthy();
        boolean probing=pending || (!paused && progress==null && snapshot.state==RelayHealthProbe.State.CHECKING);
        if(flowing || probing){
            paint.setColor(color);paint.setAlpha(flowing?180:90);
            canvas.drawLine(left+12,y-3,right-12,y-3,paint);
            canvas.drawLine(left+12,y+3,right-12,y+3,paint);paint.setAlpha(255);
            boolean animate=animateLink();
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
        if(dialog!=null)return;
        Context c=getContext();
        fixedPort=new com.termux.app.mobile.OnboardingStateRepository(c).load().getRelayPort();
        LinearLayout body=RelayUi.column(c);
        detailTitle=RelayUi.text(c,"",17,R.color.mr_blue,true);
        detailInfo=RelayUi.text(c,"",13,R.color.mr_secondary,false);
        body.addView(detailTitle);RelayUi.space(body,6);body.addView(detailInfo);
        stages=new TextView[RelayProgress.Step.values().length];
        for(int i=0;i<stages.length;i++){
            stages[i]=RelayUi.text(c,"",14,R.color.mr_text,false);
            stages[i].setPadding(0,RelayUi.dp(c,10),0,0);
            body.addView(stages[i]);
        }
        RelayUi.space(body,14);
        detailHelp=RelayUi.text(c,"",13,R.color.mr_secondary,false);
        body.addView(detailHelp);
        RelayUi.space(body,12);
        Button copy=RelayUi.button(c,"复制诊断摘要",false);
        copy.setOnClickListener(v->{
            StringBuilder summary=new StringBuilder("手机回连 · ").append(detailTitle.getText());
            for(TextView row:stages)if(row.getVisibility()==VISIBLE)summary.append("\n").append(row.getText());
            summary.append("\n").append(detailHelp.getText());
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)c.getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Relay",summary));
            Toast.makeText(c,"已复制诊断摘要",Toast.LENGTH_SHORT).show();
        });
        body.addView(copy);
        dialog=new AlertDialog.Builder(c).setTitle("Relay 连接详情").setView(RelayUi.scroll(c,body))
            .setNegativeButton("关闭",null).setNeutralButton("诊断与控制",(d,w)->openDiagnostics())
            .setPositiveButton(actionText(),null).create();
        dialog.setOnDismissListener(d->{dialog=null;stages=null;detailTitle=detailInfo=detailHelp=null;});
        RelayUi.sheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->performAction());
        refresh();
    }
    private void renderDetails(){
        if(dialog==null)return;
        Button primary=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if(!actionText().contentEquals(primary.getText()))primary.setText(actionText());
        primary.setEnabled(!pending);
        detailTitle.setText(label());
        detailTitle.setTextColor(tint());
        boolean show=!paused && progress!=null && (!pending || progress.running());
        String info=pending?stage():"Relay 会话 · "+snapshot.sessionLabel();
        if(healthy())info+=" · "+(fixedPort>0?"固定":"动态")+"端口 "+snapshot.port;
        else if(!pending && fixedPort>0)info+=" · 配置端口 "+fixedPort;
        if(show){
            info+="\n第 "+progress.attempt+" 次尝试";
            if(progress.lastSuccess>0)info+=" · 最近验证成功 "+DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(progress.lastSuccess));
        }
        detailInfo.setText(info);
        for(RelayProgress.Step step:RelayProgress.Step.values()){
            TextView row=stages[step.ordinal()];
            row.setVisibility(show?VISIBLE:GONE);
            if(!show)continue;
            long duration=progress.duration(step,SystemClock.elapsedRealtime());
            boolean current=progress.step==step;
            boolean failed=current && !pending && !healthy();
            String mark=duration<0?"–":failed?"×":current && pending?"●":"✓";
            String time=duration<0?(step.ordinal()<progress.step.ordinal()?"跳过":"未执行"):
                duration<1000?duration+" ms":String.format(java.util.Locale.ROOT,"%.1f 秒",duration/1000.0);
            row.setText(mark+"   "+step.title+"    ·    "+time);
            row.setTextColor(RelayUi.color(getContext(),duration<0?R.color.mr_secondary:failed?R.color.mr_danger:
                current && pending?R.color.mr_blue:R.color.mr_green));
        }
        detailHelp.setText(paused?"回连已暂停，已有终端可继续使用。":pending?"验证通过后会自动更新，无需再次点击。":
            healthy()?"回连已验证。到 Mac 的终端和桌面连接会单独检查。":
            snapshot.state==RelayHealthProbe.State.CHECKING?"正在检查连接…":reason());
    }
    @Override protected void onDetachedFromWindow(){
        stop();if(dialog!=null)dialog.dismiss();super.onDetachedFromWindow();
    }
}
