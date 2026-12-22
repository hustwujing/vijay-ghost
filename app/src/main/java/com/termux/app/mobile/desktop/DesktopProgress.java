package com.termux.app.mobile.desktop;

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

import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Stage;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.Consumer;

/** Only confirmed milestones become green. Never include SSH output or SDP in a report. */
final class DesktopProgress extends ScrollView {
    enum Step {
        SSH("连接 Mac","正在建立到 Mac 的 SSH 连接。"),
        AUTH("验证密码与设备","Mac 正在准备验证请求…"),
        WAKE("唤醒桌面","Mac 正在唤醒桌面。"),
        CAPTURE("启动屏幕采集","Mac 正在启动屏幕采集。"),
        MEDIA("建立媒体网络","正在建立低延迟连接。"),
        FRAME("接收第一帧","等待 Mac 发送桌面画面。"),
        LIVE("桌面已连接","会话已经结束，可在手机上重新连接。");
        final String label, hint;
        Step(String label, String hint) {this.label=label; this.hint=hint;}
    }

    enum Recovery {
        RETRY("重新连接"), PASSWORD("重新输入连接密码"), VIEW_ONLY("改为仅查看");

        final String label;
        Recovery(String label) { this.label=label; }
    }
    private static final int GREEN=0xff62deb1, BLUE=0xff86c1ff, DIM=0xff92a5bd, WHITE=0xffeff5ff, RED=0xffff9e87;
    private final long started=SystemClock.elapsedRealtime();
    private final TextView title, detail, code;
    private final LinearLayout list, actions;
    private final int[] times=new int[Step.LIVE.ordinal()];
    private String report;
    Step current=Step.SSH;

    private final Consumer<Recovery> recover;

    DesktopProgress(Activity host, boolean control, Consumer<Recovery> recover) {
        super(host);
        this.recover = recover;
        Arrays.fill(times, -1);
        setBackgroundColor(0xff0b1018);
        setFillViewport(true);
        setClickable(true);
        LinearLayout column=new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_VERTICAL);
        addView(column);
        column.addView(text(control?"远程桌面   /   申请控制":"远程桌面   /   仅查看",13,BLUE));
        title=text("正在连接",26,WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0,dp(8),0,dp(22));
        column.addView(title);
        list=new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16),dp(10),dp(16),dp(10));
        list.setBackground(fill(0xff151f2d,18));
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
    @Override protected void onMeasure(int width,int height) {
        int available = MeasureSpec.getSize(width);
        int edge = Math.max(com.termux.app.mobile.ui.RelayUi.inset(getContext()),(available-dp(520))/2);
        View column = getChildAt(0);
        if (column.getPaddingLeft()!=edge) column.setPadding(edge,dp(16),edge,dp(20));
        super.onMeasure(width,height);
    }

    private void button(String label,boolean primary,OnClickListener listener){
        Button b=new Button(getContext());
        b.setText(label);b.setTextColor(primary?0xff0b1830:WHITE);
        b.setBackground(fill(primary?BLUE:0xff23344a,12));
        b.setMinHeight(dp(48));
        b.setPadding(dp(8),dp(10),dp(8),dp(10));
        b.setTextSize(15);
        b.setLetterSpacing(0);
        b.setOnClickListener(listener);
        boolean stack=getResources().getConfiguration().screenWidthDp<340 ||
                getResources().getConfiguration().fontScale>1.15f;
        actions.setOrientation(stack?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp=stack?new LinearLayout.LayoutParams(-1,-2)
                :new LinearLayout.LayoutParams(0,-2,1);
        if(actions.getChildCount()>0) {
            if(stack) lp.topMargin=dp(10);
            else lp.setMarginStart(dp(10));
        }
        actions.addView(b,lp);
    }

    void hint(String value){ detail.setText(value); }

    void offerCompatible(Runnable connect) {
        if (report == null || current != Step.MEDIA) return;
        LinearLayout column = (LinearLayout)getChildAt(0);
        Button button = new Button(getContext());
        button.setTag("desktop_manual_vnc");
        button.setText("改用兼容连接");
        button.setTextColor(WHITE);
        button.setBackground(fill(0xff23344a,12));
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> connect.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin = dp(10);
        column.addView(button,params);
    }

    void showStage(Stage stage) {
        switch (stage) {
            case AUTHENTICATED:
                if (current.ordinal() > Step.AUTH.ordinal()) return;
                advance(Step.AUTH);
                markComplete();
                render(false);
                hint("密码与设备验证通过，正在等待 Mac 继续连接。");
                break;
            case DEVICE_ENROLLED:
                if (current == Step.AUTH) hint("此手机已获授权");
                break;
            case POWER_WAKING: advance(Step.WAKE); break;
            case CAPTURE_STARTING: advance(Step.CAPTURE); break;
            case MEDIA_CONNECTING: advance(Step.MEDIA); break;
        }
    }

    void advance(Step next){
        if(report!=null || next.ordinal()<=current.ordinal())return;
        markComplete();
        current=next;
        render(false);
    }

    private void markComplete() {
        int row = current.ordinal();
        if (times[row] < 0) times[row] = (int)(SystemClock.elapsedRealtime()-started);
    }

    private void render(boolean failed){
        list.removeAllViews();
        for(int i=0;i<times.length;i++){
            Step step=Step.values()[i];
            boolean passed=times[i]>=0, active=current==step && !passed;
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
            String status = passed ? String.format(Locale.ROOT,"%.1f s",times[i]/1000.0)
                : active ? (failed ? "失败" : "进行中") : i < current.ordinal() ? "未报告" : "等待";
            row.addView(text(status,12,color));
            list.addView(row);
        }
        detail.setText(current.hint);
        if(!failed)title.setText(current==Step.LIVE?"连接成功":"正在连接   "+(current.ordinal()+1)+" / "+times.length);
    }

    void failure(Activity activity, Failure failure) {
        String advice;
        Recovery recovery = null;
        switch (failure) {
            case SSH_UNAVAILABLE:
                advice = "SSH 连接未建立，请检查 Mac 电源、远程登录和网络。";
                recovery = Recovery.RETRY;
                break;
            case HOST_KEY_REJECTED:
                advice = "Mac 主机身份未验证或已更改，请先在终端中核实主机身份。";
                break;
            case KEYCHAIN_LOCKED:
                advice = "请打开 Mac 菜单栏中的远程桌面，按提示选择「授权读取连接密码」、「授权读取已信任手机」或「授权保存已信任手机」，然后重新连接。";
                break;
            case PASSWORD_REJECTED:
                advice = "桌面连接密码不正确，请重新输入 Mac 上设置的连接密码。";
                recovery = Recovery.PASSWORD;
                break;
            case DEVICE_PROOF_REJECTED:
                advice = "Mac 未能验证此手机的设备签名。请检查手机的系统密钥库后重新连接。";
                break;
            case POWER_WAKE_FAILED:
                advice = "无法唤醒 Mac 显示器，请在 Mac 上唤醒显示器后重试。";
                recovery = Recovery.RETRY;
                break;
            case SYSTEM_ASLEEP:
                advice = "Mac 正在睡眠，请唤醒 Mac 后重试。";
                recovery = Recovery.RETRY;
                break;
            case FILEVAULT_LOGIN_REQUIRED:
                advice = "请在 Mac 本机解锁 FileVault 后重新连接。";
                break;
            case USER_SESSION_LOCKED:
                advice = "Mac 用户会话已锁定，请登录 Mac 后重新连接。";
                recovery = Recovery.RETRY;
                break;
            case LID_CLOSED_NO_DISPLAY:
                advice = "Mac 已合盖且没有可用显示器，请打开上盖或连接外接显示器。";
                break;
            case DISPLAY_UNAVAILABLE:
                advice = "Mac 没有可用显示器，请检查显示器连接后重试。";
                recovery = Recovery.RETRY;
                break;
            case SCREEN_PERMISSION_REVOKED:
                advice = "请在 Mac 系统设置中为远程桌面客户端授予录屏权限。";
                break;
            case ACCESSIBILITY_PERMISSION_REVOKED:
                advice = "要控制 Mac，请在 Mac 系统设置中为远程桌面客户端授予辅助功能权限。也可以改为仅查看。";
                recovery = Recovery.VIEW_ONLY;
                break;
            case CAPTURE_START_FAILED:
                advice = "Mac 无法启动屏幕采集，请重启 Mac 客户端后重试。";
                recovery = Recovery.RETRY;
                break;
            case RUNTIME_UNAVAILABLE:
                advice = "Mac 的远程桌面运行时不可用，请修复或更新 Mac 客户端。";
                break;
            case ICE_DIRECT_FAILED:
                advice = "手机与 Mac 无法建立媒体直连，请检查网络后重试。";
                recovery = Recovery.RETRY;
                break;
            case CONTROLLER_BUSY:
                advice = "已有一台手机正在控制 Mac，可以改为仅查看。";
                recovery = Recovery.VIEW_ONLY;
                break;
            case BATTERY_CRITICAL:
                advice = "Mac 电量过低或设备过热，请接上电源或等待设备降温后重新连接。";
                break;
            default:
                throw new AssertionError(failure);
        }
        failure(activity, failure.name(), advice, recovery);
    }

    void unsupported(Activity activity) {
        failure(activity, "VERSION", "请更新手机和 Mac 客户端", null);
    }

    void failure(Activity activity,String reason,String advice){
        failure(activity, reason, advice, "OCCUPIED".equals(reason) ? Recovery.VIEW_ONLY : Recovery.RETRY);
    }

    private void failure(Activity activity, String reason, String advice, Recovery recovery) {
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
        if (recovery != null) button(recovery.label, true, v -> recover.accept(recovery));
        setVisibility(View.VISIBLE);
        bringToFront();
    }
}
