package com.termux.app.mobile.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewStub;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import com.termux.R;
import static com.termux.app.mobile.ui.RelayUi.*;

/** Native screen composition using the same typography, surfaces and touch targets. */
public final class RelayScreens {
    private RelayScreens(){}
    public static View home(Activity a,Runnable add,Runnable settings,Runnable back,Runnable setup){
        FrameLayout root=new FrameLayout(a);root.setBackgroundColor(color(a,R.color.mr_background));
        LinearLayout home=column(a);ScrollView homeScroll=scroll(a,home);homeScroll.setId(R.id.mr_home);homeScroll.setTag("home_page");root.addView(homeScroll,new FrameLayout.LayoutParams(-1,-1));
        View plus=iconButton(a,"plus","添加机器");plus.setId(R.id.mobile_relay_add_shortcut_button);plus.setOnClickListener(v->add.run());
        View gear=iconButton(a,"settings","设置");gear.setTag("open_settings");gear.setOnClickListener(v->settings.run());
        home.addView(heading(a,"连接",plus,gear));space(home,12);
        TextView account=text(a,"连接公司账号以开始",13,R.color.mr_secondary,false);account.setId(R.id.mr_account);home.addView(account);space(home,24);
        home.addView(new HomeTotpCard(a));
        LinearLayout setupCard=card(a);setupCard.setId(R.id.mr_setup_card);setupCard.setTag("setup_card");
        setupCard.addView(text(a,"先连接你的公司账号",20,R.color.mr_text,true));space(setupCard,10);
        setupCard.addView(text(a,"完成一次设置，之后自动登录 Relay。",14,R.color.mr_secondary,false));space(setupCard,18);
        Button start=button(a,"连接公司账号",true);start.setId(R.id.mr_setup_primary);start.setOnClickListener(v->setup.run());setupCard.addView(start);
        LinearLayout.LayoutParams sc=new LinearLayout.LayoutParams(-1,-2);sc.bottomMargin=dp(a,20);home.addView(setupCard,sc);
        LinearLayout tunnel=card(a);tunnel.setPadding(dp(a,18),dp(a,16),dp(a,18),dp(a,4));
        LinearLayout tunnelHeader=row(a);tunnelHeader.addView(text(a,"手机回连",13,R.color.mr_secondary,true),new LinearLayout.LayoutParams(0,-2,1));
        tunnelHeader.addView(text(a,"查看详情  ›",11,R.color.mr_secondary,false));tunnel.addView(tunnelHeader);
        TunnelStatusView status=new TunnelStatusView(a);status.setId(R.id.mr_tunnel);tunnel.addView(status,new LinearLayout.LayoutParams(-1,dp(a,100)));
        TextView purpose=text(a,"",13,R.color.mr_secondary,false);
        status.bindSession(purpose);
        purpose.setPadding(0,0,0,dp(a,14));tunnel.addView(purpose);
        tunnel.setOnClickListener(v->status.performClick());home.addView(tunnel);
        space(home,12);Button phoneAccess=button(a,"从其他电脑访问手机",false);phoneAccess.setTag("open_phone_access");
        phoneAccess.setOnClickListener(v->a.startActivity(new android.content.Intent(a,com.termux.app.mobile.phonekey.PhoneKeyManagerActivity.class)));home.addView(phoneAccess);
        space(home,28);LinearLayout section=row(a);section.addView(text(a,"我的机器",18,R.color.mr_text,true),new LinearLayout.LayoutParams(0,-2,1));
        TextView count=text(a,"",13,R.color.mr_secondary,false);count.setId(R.id.mr_count);section.addView(count);home.addView(section);space(home,14);
        LinearLayout list=column(a);list.setId(R.id.mr_machine_list);home.addView(list);
        LinearLayout empty=card(a);empty.setId(R.id.mr_empty);empty.setTag("empty_machines");empty.setGravity(Gravity.CENTER_HORIZONTAL);
        RelayIconView server=new RelayIconView(a,"server",color(a,R.color.mr_blue));server.setBackground(surface(a,R.color.mr_blue_soft,18,false));empty.addView(server,new LinearLayout.LayoutParams(dp(a,58),dp(a,58)));space(empty,18);
        empty.addView(text(a,"你的第一台机器",20,R.color.mr_text,true));space(empty,8);
        TextView hint=text(a,"添加公司堡垒机、Linux 或 Mac，\n下次一键连接。",14,R.color.mr_secondary,false);hint.setGravity(Gravity.CENTER);empty.addView(hint);space(empty,22);
        Button first=button(a,"添加第一台机器",true);first.setTag("add_first_machine");first.setOnClickListener(v->add.run());empty.addView(first);home.addView(empty);
        TextView message=text(a,"",14,R.color.mr_orange,false);message.setId(R.id.mobile_relay_status);space(home,12);home.addView(message);
        space(home,18);TextView note=text(a,"登录信息仅加密保存在此设备",12,R.color.mr_secondary,false);note.setGravity(Gravity.CENTER);home.addView(note);

        LinearLayout prefs=column(a);ScrollView settingsScroll=scroll(a,prefs);settingsScroll.setId(R.id.mr_settings);settingsScroll.setTag("settings_page");settingsScroll.setVisibility(View.GONE);root.addView(settingsScroll,new FrameLayout.LayoutParams(-1,-1));
        View backButton=iconButton(a,"back","返回连接");backButton.setOnClickListener(v->back.run());prefs.addView(backButton);space(prefs,10);prefs.addView(text(a,"设置",32,R.color.mr_text,true));space(prefs,24);
        LinearLayout profile=card(a);RelayIconView shield=new RelayIconView(a,"shield",color(a,R.color.mr_blue));profile.addView(shield,new LinearLayout.LayoutParams(dp(a,36),dp(a,36)));space(profile,14);
        TextView profileName=text(a,"尚未配置",22,R.color.mr_text,true);profileName.setId(R.id.mr_settings_account);profile.addView(profileName);space(profile,8);
        TextView profileState=text(a,"",14,R.color.mr_secondary,false);profileState.setTag("account_configuration");profile.addView(profileState);prefs.addView(profile);space(prefs,24);
        prefs.addView(text(a,"账号",13,R.color.mr_secondary,true));space(prefs,10);LinearLayout login=card(a);login.setPadding(dp(a,16),dp(a,4),dp(a,16),dp(a,4));
        login.addView(settingButton(a,"shield","登录凭证",R.id.mobile_relay_credentials_button));
        login.addView(settingButton(a,"key","动态口令密钥",R.id.mr_totp_export));
        login.addView(settingButton(a,"settings","重新配置账号",R.id.mobile_relay_setup_button));prefs.addView(login);space(prefs,24);
        prefs.addView(text(a,"工具",13,R.color.mr_secondary,true));space(prefs,10);LinearLayout tools=card(a);tools.setPadding(dp(a,16),dp(a,4),dp(a,16),dp(a,4));
        tools.addView(settingButton(a,"key","访问这台手机",R.id.mobile_relay_authorize_key_button));tools.addView(settingButton(a,"terminal","高级终端",R.id.mobile_relay_terminal_button));prefs.addView(tools);space(prefs,24);
        LinearLayout enhancements=card(a);
        String[][] links={{"连接诊断与通道控制","diagnostics"},{"后台运行引导","background"},{"终端与远程会话","terminal_preferences"},{"备份与迁移","backup"},{"应用更新","updates"}};
        for(String[] link:links){Button b=button(a,link[0],false);b.setTag(link[1]);enhancements.addView(b);space(enhancements,10);}
        prefs.addView(enhancements);space(prefs,20);
        TextView feedback=text(a,"",14,R.color.mr_secondary,false);feedback.setTag("settings_feedback");prefs.addView(feedback);space(prefs,16);
        TextView brand=text(a,a.getString(R.string.application_name),12,R.color.mr_secondary,false);brand.setGravity(Gravity.CENTER);prefs.addView(brand);
        return root;
    }
    private static View settingButton(Activity a,String icon,String title,int id){
        LinearLayout r=row(a);RelayIconView image=new RelayIconView(a,icon,color(a,R.color.mr_blue));r.addView(image,new LinearLayout.LayoutParams(dp(a,28),dp(a,28)));
        Button b=new androidx.appcompat.widget.AppCompatButton(a);b.setId(id);b.setText(title);b.setAllCaps(false);b.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);b.setTextSize(16);b.setTextColor(color(a,R.color.mr_text));b.setBackgroundColor(android.graphics.Color.TRANSPARENT);b.setPadding(dp(a,14),0,0,0);b.setMinHeight(dp(a,58));r.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        r.addView(text(a,"›",24,R.color.mr_secondary,false));r.setOnClickListener(v->{if(b.isEnabled())b.performClick();});return r;
    }
    public static View enrollment(Activity a){
        LinearLayout root=column(a);root.setPadding(dp(a,24),dp(a,12),dp(a,24),dp(a,16));root.setBackgroundColor(color(a,R.color.mr_background));
        LinearLayout body=column(a);ScrollView scroll=new ScrollView(a);scroll.setFillViewport(false);scroll.setId(R.id.mr_enrollment_body);scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        View back=iconButton(a,"back","返回");back.setOnClickListener(v->a.finish());body.addView(back);space(body,8);
        body.addView(text(a,"连接公司账号",28,R.color.mr_text,true));space(body,8);body.addView(text(a,"一次设置，自动登录 Relay",14,R.color.mr_secondary,false));space(body,22);
        LinearLayout form=card(a);form.setId(R.id.mr_form);
        EditText account=field(a,"例如 wujing03","");account.setId(R.id.enrollment_account);account.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        form.addView(text(a,"AD 账号",13,R.color.mr_secondary,true));form.addView(account);
        EditText password=field(a,"输入 AD 密码","");password.setId(R.id.enrollment_password);password.setInputType(129);password.setSaveEnabled(false);label(form,"密码",password);space(form,12);
        CheckBox remember=new CheckBox(a);remember.setId(R.id.enrollment_save_password);remember.setText("在此设备安全保存密码");remember.setTextSize(14);remember.setTextColor(color(a,R.color.mr_text));remember.setButtonTintList(android.content.res.ColorStateList.valueOf(color(a,R.color.mr_blue)));form.addView(remember);body.addView(form);space(body,16);
        space(form,12);
        Button migrate=button(a,"导入已有动态口令",false);migrate.setTag("import_totp");form.addView(migrate);
        space(form,8);
        Button reset=button(a,"丢失配置？通过企微重置",false);reset.setTag("reset_totp");form.addView(reset);
        TextView status=text(a,"首次绑定请填写账号和密码。换手机可直接导入已有配置，无需重置。",13,R.color.mr_secondary,false);status.setId(R.id.enrollment_status);space(root,16);root.addView(status);space(root,16);
        ViewStub web=new ViewStub(a);web.setId(R.id.enrollment_webview_stub);web.setInflatedId(R.id.enrollment_webview);web.setLayoutResource(R.layout.view_enrollment_webview);root.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        Button action=button(a,"继续",true);action.setId(R.id.enrollment_action);root.addView(action);return root;
    }

    public static View phoneKeys(Activity a) {
        LinearLayout body=column(a);ScrollView page=scroll(a,body);page.setBackgroundColor(color(a,R.color.mr_background));
        View back=iconButton(a,"back","返回设置");back.setOnClickListener(v->a.finish());body.addView(back);space(body,12);
        body.addView(text(a,"访问此手机",28,R.color.mr_text,true));space(body,10);
        body.addView(text(a,"管理获准通过 SSH 登录此手机的设备。",14,R.color.mr_secondary,false));space(body,24);
        LinearLayout group=card(a);group.addView(text(a,"已授权设备",14,R.color.mr_secondary,true));space(group,12);
        Spinner spinner=new Spinner(a);spinner.setId(R.id.phone_key_spinner);spinner.setMinimumHeight(dp(a,52));group.addView(spinner);
        Button edit=button(a,"编辑公钥",false);edit.setId(R.id.phone_key_edit);space(group,16);group.addView(edit);
        Button copy=button(a,"复制登录命令",false);copy.setId(R.id.phone_key_copy_command);space(group,10);group.addView(copy);
        Button delete=button(a,"移除设备权限",false);delete.setId(R.id.phone_key_delete);delete.setTextColor(color(a,R.color.mr_danger));space(group,10);group.addView(delete);body.addView(group);space(body,20);
        Button add=button(a,"添加授权设备",true);add.setId(R.id.phone_key_add);body.addView(add);space(body,16);
        TextView status=text(a,"公钥只用于授权设备登录手机，\n与你连接堡垒机的身份相互独立。",13,R.color.mr_secondary,false);status.setId(R.id.phone_key_status);body.addView(status);
        return page;
    }
}
