package com.termux.app.mobile.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.*;
import android.view.View;
import android.widget.*;
import com.termux.R;
import static com.termux.app.mobile.ui.RelayUi.*;

public final class DesktopSheet {
    public interface Select { void connect(boolean control,boolean vnc); }
    private DesktopSheet() {}

    public static void show(Activity host,String machine,Select select,Runnable settings) {
        LinearLayout body=column(host);
        LinearLayout heading=row(host);
        heading.addView(text(host,"远程桌面",24,R.color.mr_text,true),new LinearLayout.LayoutParams(0,-2,1));
        TextView cancel=text(host,"取消",16,R.color.mr_blue,true);
        cancel.setGravity(android.view.Gravity.CENTER);
        heading.addView(cancel,dp(host,56),dp(host,48));
        body.addView(heading);
        body.addView(text(host,machine,14,R.color.mr_secondary,false));
        space(body,20);
        body.addView(text(host,"选择连接方式",14,R.color.mr_secondary,true));
        RadioGroup options=new RadioGroup(host);
        options.setOrientation(RadioGroup.VERTICAL);
        body.addView(options);
        RadioButton vnc=option(host,options,"method_vnc","Mac 屏幕共享 · VNC","使用系统共享，无需安装 Mac 客户端");
        RadioButton rtc=option(host,options,"method_webrtc","Vijay Ghost · WebRTC","需要在 Mac 上运行 Vijay Ghost Desktop");
        space(body,14);
        TextView hint=text(host,"",14,R.color.mr_secondary,false);
        body.addView(hint);
        space(body,20);
        LinearLayout actions=row(host);
        Button view=button(host,"仅查看",false);
        Button control=button(host,"控制桌面",true);
        view.setTag("desktop_view");
        control.setTag("desktop_control");
        actions.addView(view,new LinearLayout.LayoutParams(0,-2,1));
        actions.addView(new Space(host),dp(host,12),1);
        actions.addView(control,new LinearLayout.LayoutParams(0,-2,1));
        body.addView(actions);
        space(body,12);
        Button credentials=button(host,"管理桌面密码",false);
        credentials.setTag("desktop_credentials");
        body.addView(credentials);
        options.setOnCheckedChangeListener((group,id)->{
            boolean system=id==vnc.getId();
            highlight(vnc,system);
            highlight(rtc,!system);
            hint.setText(system?"优先使用 Mac 本机账号登录。首次连接前，请先通过终端登录，并在 Mac 上开启屏幕共享。":
                "首次连接时可安全保存连接密码。控制权限由 Mac 客户端管理。");
        });
        options.check(vnc.getId());
        ScrollView content=scroll(host,body);
        content.setFillViewport(false);
        AlertDialog dialog=new AlertDialog.Builder(host).setView(content).create();
        cancel.setOnClickListener(v->dialog.dismiss());
        credentials.setOnClickListener(v->{dialog.dismiss();settings.run();});
        view.setOnClickListener(v->{dialog.dismiss();select.connect(false,vnc.isChecked());});
        control.setOnClickListener(v->{dialog.dismiss();select.connect(true,vnc.isChecked());});
        sheet(dialog);
    }

    private static RadioButton option(Activity host, RadioGroup group,String tag,String name,String note) {
        RadioButton b=new RadioButton(host);
        b.setId(View.generateViewId());
        b.setTag(tag);
        b.setTextSize(16);
        b.setTextColor(color(host,R.color.mr_text));
        b.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},
            new int[]{color(host,R.color.mr_blue),color(host,R.color.mr_secondary)}));
        b.setPadding(dp(host,10),dp(host,16),dp(host,12),dp(host,16));
        b.setLineSpacing(dp(host,4),1);
        SpannableString text=new SpannableString(name+"\n"+note);
        int flag=Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        text.setSpan(new StyleSpan(Typeface.BOLD),0,name.length(),flag);
        text.setSpan(new RelativeSizeSpan(.81f),name.length()+1,text.length(),flag);
        text.setSpan(new ForegroundColorSpan(color(host,R.color.mr_secondary)),name.length()+1,text.length(),flag);
        b.setText(text);
        RadioGroup.LayoutParams lp=new RadioGroup.LayoutParams(-1,-2);
        lp.topMargin=dp(host,10);
        group.addView(b,lp);
        return b;
    }

    private static void highlight(RadioButton b,boolean selected) {
        GradientDrawable bg=surface(b.getContext(),selected?R.color.mr_blue_soft:R.color.mr_surface,16,true);
        if(selected)bg.setStroke(dp(b.getContext(),2),color(b.getContext(),R.color.mr_blue));
        b.setBackground(bg);
    }
}
