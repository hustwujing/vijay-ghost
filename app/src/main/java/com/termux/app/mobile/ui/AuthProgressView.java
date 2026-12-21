package com.termux.app.mobile.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import com.termux.R;
import java.util.*;

/** Event-driven authentication timeline; skipped challenges never become green. */
public final class AuthProgressView extends View {
    private static final String[] CODES={"password_prompt","password_submitted","otp_prompt","otp_submitted","authenticated"};
    private static final String[] LABELS={"收到密码提示","提交密码","收到动态口令提示","提交当前口令","认证成功"};
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private Set<String> stages=Collections.emptySet();
    private boolean running;
    private String label(int index) {
        if (index!=4 || stages.contains("authenticated")) return LABELS[index];
        return running ? "等待验证结果" : "验证未通过";
    }
    public AuthProgressView(Context context){super(context);setMinimumHeight(RelayUi.dp(context,224));}
    public void setStages(List<String> values,boolean running){
        this.stages=new HashSet<>(values);this.running=running;
        StringBuilder description=new StringBuilder("独立登录验证");
        for(int i=0;i<CODES.length;i++)description.append("，").append(label(i)).append(stages.contains(CODES[i])?"已完成":i==4?"":"未完成");
        setContentDescription(description.toString());invalidate();
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);float density=getResources().getDisplayMetrics().density;c.save();c.scale(density,density);
        boolean done=stages.contains("authenticated");boolean failed=stages.contains("auth_rejected")||stages.contains("password_rejected")||stages.contains("otp_rejected")||stages.contains("transport_failed")||stages.contains("timeout")||stages.contains("credential_missing")||stages.contains("otp_unavailable");
        if(!running&&!done)failed=true;
        int reached=-1;for(int i=0;i<CODES.length;i++)if(stages.contains(CODES[i]))reached=i;
        int active=Math.min(4,reached+1);
        paint.setStrokeWidth(1.6f);paint.setStrokeCap(Paint.Cap.ROUND);
        for(int i=0;i<5;i++){
            float y=20+i*42;boolean complete=stages.contains(CODES[i]);
            int color=RelayUi.color(getContext(),complete?R.color.mr_green:failed&&i==active?R.color.mr_orange:running&&!done&&i==active?R.color.mr_blue:R.color.mr_border);
            if(i<4){paint.setColor(RelayUi.color(getContext(),complete&&stages.contains(CODES[i+1])?R.color.mr_green:R.color.mr_border));c.drawLine(13,y+8,13,y+34,paint);}
            paint.setColor(color);paint.setStyle(Paint.Style.FILL);
            if(running&&!done&&!failed&&i==active){paint.setAlpha(20+(int)(15*(1+Math.sin(SystemClock.uptimeMillis()/300.0))));c.drawCircle(13,y,12,paint);paint.setAlpha(255);}
            c.drawCircle(13,y,6,paint);
            if(complete){paint.setColor(RelayUi.color(getContext(),R.color.mr_surface));paint.setStyle(Paint.Style.STROKE);c.drawLine(10,y,12,y+2,paint);c.drawLine(12,y+2,16,y-2,paint);}
            paint.setStyle(Paint.Style.FILL);paint.setTextSize(14*getResources().getDisplayMetrics().scaledDensity/density);
            paint.setColor(RelayUi.color(getContext(),complete?R.color.mr_green:failed&&i==4?R.color.mr_orange:R.color.mr_text));c.drawText(label(i),34,y+5,paint);
        }
        c.restore();
        if(running&&!done&&!failed&&Settings.Global.getFloat(getContext().getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0)postInvalidateDelayed(60);
    }
}
