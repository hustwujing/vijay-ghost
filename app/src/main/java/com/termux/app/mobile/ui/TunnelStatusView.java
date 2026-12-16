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
import java.text.DateFormat;
import java.util.Date;

/** A small diagram driven only by measured reverse-path health. */
public final class TunnelStatusView extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TunnelMonitor monitor=new TunnelMonitor();
    private RelayHealthProbe.Snapshot snapshot=new RelayHealthProbe.Snapshot(RelayHealthProbe.State.CHECKING,0);
    private boolean compact,active;
    public TunnelStatusView(Context c){this(c,null);}
    public TunnelStatusView(Context c,AttributeSet a){super(c,a);setClickable(true);setFocusable(true);setOnClickListener(v->showDetails());updateDescription();}
    public void setCompact(boolean value){compact=value;invalidate();}
    public void start(){if(active)return;active=true;monitor.start(this::setSnapshot);}
    public void stop(){active=false;monitor.stop();}
    public void setSnapshot(RelayHealthProbe.Snapshot value){snapshot=value;updateDescription();invalidate();}
    public RelayHealthProbe.State getState(){return snapshot.state;}
    private String label(){
        switch(snapshot.state){case HEALTHY:return "通道已连通";case CHECKING:return "正在检查";case PARTIAL:return "通道待恢复";case RUNTIME_UNAVAILABLE:return "运行环境未就绪";default:return "尚未连接";}
    }
    private void updateDescription(){setContentDescription("Relay："+label()+"，点按查看详情");}
    private int tint(){
        switch(snapshot.state){case HEALTHY:return RelayUi.color(getContext(),R.color.mr_green);case PARTIAL:return RelayUi.color(getContext(),R.color.mr_orange);case CHECKING:return RelayUi.color(getContext(),R.color.mr_blue);default:return RelayUi.color(getContext(),R.color.mr_secondary);}
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);float density=getResources().getDisplayMetrics().density;
        canvas.save();canvas.scale(density,density);float w=getWidth()/density,h=getHeight()/density;
        int color=tint();float left=compact?12:42,right=w-left,y=compact?h/2:42;
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(compact?1.7f:2);paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(compact?0xFF455166:RelayUi.color(getContext(),R.color.mr_border));
        canvas.drawLine(left+12,y,right-12,y,paint);
        if(snapshot.state==RelayHealthProbe.State.HEALTHY){paint.setColor(color);canvas.drawLine(left+12,y,right-12,y,paint);}
        else if(snapshot.state==RelayHealthProbe.State.CHECKING){
            float phase=(SystemClock.uptimeMillis()%1400)/1400f;paint.setColor(color);
            float x=left+12+(right-left-24)*phase;canvas.drawLine(Math.max(left+12,x-12),y,x,y,paint);
            if(active&&Settings.Global.getFloat(getContext().getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0)postInvalidateDelayed(40);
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
        if(snapshot.state==RelayHealthProbe.State.HEALTHY){
            paint.setColor(compact?0xFF111821:RelayUi.color(getContext(),R.color.mr_surface));paint.setStyle(Paint.Style.FILL);canvas.drawCircle(w/2,y,10,paint);
            paint.setColor(color);paint.setStyle(Paint.Style.STROKE);canvas.drawLine(w/2-4,y,w/2-1,y+3,paint);canvas.drawLine(w/2-1,y+3,w/2+5,y-4,paint);
        }
        canvas.restore();
    }
    private void showDetails(){
        String detail=snapshot.state==RelayHealthProbe.State.HEALTHY?"已通过 Relay 验证到本手机的回连通道。":
            snapshot.state==RelayHealthProbe.State.RUNTIME_UNAVAILABLE?"连接组件尚未准备完成。请等待初始化；若准备失败，可返回设置点击“重试准备环境”。无需重新注册账号。":
            snapshot.state==RelayHealthProbe.State.CHECKING?"正在检查连接，请稍候。":
            "通道尚未通过检查。连接一台机器可建立通道，也可以稍后重新检查。";
        if(snapshot.port>0)detail+="\n\nRelay 端口  "+snapshot.port;
        if(snapshot.state!=RelayHealthProbe.State.CHECKING)detail+="\n最近检查  "+DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(snapshot.checkedAt));
        new AlertDialog.Builder(getContext()).setTitle("Relay · "+label()).setMessage(detail)
            .setNegativeButton("关闭",null).setPositiveButton("重新检查",(d,w)->monitor.refresh()).show();
    }
    @Override protected void onDetachedFromWindow(){stop();super.onDetachedFromWindow();}
}
