package com.termux.app.mobile.runtime;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebView;
import android.widget.*;
import java.util.Locale;

/** Only confirmed milestones become green. Never include SSH output or SDP in a report. */
final class DesktopProgress extends ScrollView {
    enum Step {
        SSH("连接 Mac 终端","正在通过 Relay 连接 Mac。"),
        MAC("启动 Mac 共享服务","请检查 Mac 上的 Vijay Ghost Desktop 和启动脚本。"),
        PREPARE("等待 Mac 响应","Mac 正在准备验证请求…"),
        PASSWORD("验证连接密码","正在生成本次连接的验证信息…"),
        APPROVE("核对设备授权","正在检查 Mac 的设备授权策略。"),
        ANSWER("交换连接信息","正在手机上准备 WebRTC 应答。"),
        ICE("建立点对点连接","正在检查两端网络是否可以直连。"),
        VIDEO("接收首帧画面","等待 Mac 发送桌面画面。"),
        LIVE("桌面已连接","会话已经结束，可在手机上重新连接。");
        final String label, hint;
        Step(String label, String hint) {this.label=label; this.hint=hint;}
    }
    private static final int GREEN=0xff62deb1, BLUE=0xff86c1ff, DIM=0xff92a5bd, WHITE=0xffeff5ff, RED=0xffff9e87;
    private final long started=SystemClock.elapsedRealtime();
    private final TextView title, detail, code;
    private final LinearLayout list, actions;
    private final int[] times=new int[Step.LIVE.ordinal()];
    private String report;
    Step current=Step.SSH;

    DesktopProgress(Activity host, boolean control) {
        super(host);
        setBackgroundColor(0xff0b1018);
        setFillViewport(true);
        setClickable(true);
        LinearLayout column=new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_VERTICAL);
        column.setPadding(dp(24),dp(28),dp(24),dp(28));
        addView(column);
        column.addView(text(control?"远程桌面   /   申请控制":"远程桌面   /   仅查看",13,BLUE));
        title=text("正在连接",26,WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0,dp(8),0,dp(22));
        column.addView(title);
        list=new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16),dp(10),dp(16),dp(10));
        list.setBackground(fill(0xff151f2d,20));
        column.addView(list);
        detail=text("",15,WHITE);
        detail.setPadding(0,dp(22),0,dp(8));
        column.addView(detail);
        code=text("",13,RED);
        column.addView(code);
        actions=new LinearLayout(host);
        actions.setPadding(0,dp(20),0,0);
        column.addView(actions);
        button("取消连接",false,v->host.finish());
        render(false);
    }

    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private GradientDrawable fill(int color,int radius){
        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(dp(radius)); bg.setColor(color); return bg;
    }
    private TextView text(String value,int size,int color){
        TextView t=new TextView(getContext());
        t.setText(value);t.setTextColor(color);t.setTextSize(size);return t;
    }
    private void button(String label,boolean primary,OnClickListener listener){
        Button b=new Button(getContext());
        b.setText(label);b.setTextColor(primary?0xff0b1830:WHITE);
        b.setBackground(fill(primary?BLUE:0xff23344a,14));
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(50),1);
        if(actions.getChildCount()>0) lp.setMarginStart(dp(12));
        actions.addView(b,lp);
    }

    void hint(String value){ detail.setText(value); }

    void advance(Step next){
        if(report!=null || next.ordinal()<=current.ordinal())return;
        int elapsed=(int)(SystemClock.elapsedRealtime()-started);
        for(int i=current.ordinal();i<next.ordinal();i++) times[i]=elapsed;
        current=next;
        render(false);
    }

    private void render(boolean failed){
        list.removeAllViews();
        for(int i=0;i<times.length;i++){
            Step step=Step.values()[i];
            boolean passed=i<current.ordinal(), active=current==step;
            int color=passed?GREEN:active?(failed?RED:BLUE):DIM;
            LinearLayout row=new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(49));
            if(active && !failed){
                ProgressBar spinner=new ProgressBar(getContext(),null,android.R.attr.progressBarStyleSmall);
                spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(BLUE));
                row.addView(spinner,dp(22),dp(22));
            } else {
                TextView icon=text(passed?"✓":active?"!":"○",15,color);
                icon.setGravity(Gravity.CENTER);
                icon.setBackground(fill((color&0x00ffffff)|0x22000000,11));
                row.addView(icon,dp(22),dp(22));
            }
            TextView name=text(step.label,15,color);
            name.setPadding(dp(12),0,dp(4),0);
            row.addView(name,new LinearLayout.LayoutParams(0,-2,1));
            row.addView(text(passed?String.format(Locale.ROOT,"%.1f s",times[i]/1000.0):active?(failed?"失败":"进行中"):"等待",12,color));
            list.addView(row);
        }
        detail.setText(current.hint);
        if(!failed)title.setText(current==Step.LIVE?"连接成功":"正在连接   "+(current.ordinal()+1)+" / "+times.length);
    }

    void failure(Activity activity,String reason,String advice){
        if(report!=null)return;
        render(true);
        title.setText(current==Step.LIVE?"共享已结束":"连接未完成");
        detail.setText(advice);
        String id="RD-"+(current.ordinal()+1)+"-"+reason;
        code.setText(id);
        String version="unknown";
        try {version=activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName;}
        catch(Exception ignored){}
        String web="unknown";
        if(Build.VERSION.SDK_INT>=26 && WebView.getCurrentWebViewPackage()!=null)
            web=WebView.getCurrentWebViewPackage().versionName;
        report="Vijay Ghost "+version+" · Android "+Build.VERSION.SDK_INT+" · WebView "+web+
            "\n"+id+" · "+current.label+" · "+(SystemClock.elapsedRealtime()-started)+" ms\n"+advice;
        actions.removeAllViews();
        button("复制诊断",false,v->{
            ClipboardManager cm=(ClipboardManager)activity.getSystemService(Activity.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("远程桌面诊断",report));
            ((Button)v).setText("已复制");
        });
        if ("OCCUPIED".equals(reason)) {
            button("改为仅查看",true,v->{
                activity.getIntent().putExtra("control",false);
                activity.recreate();
            });
        } else button("重新连接",true,v->activity.recreate());
        setVisibility(View.VISIBLE);
        bringToFront();
    }
}
