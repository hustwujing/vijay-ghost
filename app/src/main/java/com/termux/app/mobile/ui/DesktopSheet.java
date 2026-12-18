package com.termux.app.mobile.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.*;
import com.termux.R;
import static com.termux.app.mobile.ui.RelayUi.*;

public final class DesktopSheet {
    public interface Select { void connect(boolean control); }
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
        ScrollView content=scroll(host,body);
        content.setFillViewport(false);
        AlertDialog dialog=new AlertDialog.Builder(host).setView(content).create();
        cancel.setOnClickListener(v->dialog.dismiss());
        credentials.setOnClickListener(v->{dialog.dismiss();settings.run();});
        view.setOnClickListener(v->{dialog.dismiss();select.connect(false);});
        control.setOnClickListener(v->{dialog.dismiss();select.connect(true);});
        sheet(dialog);
    }
}
