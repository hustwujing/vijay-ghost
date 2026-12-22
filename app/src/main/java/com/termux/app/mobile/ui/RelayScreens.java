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
        View search=iconButton(a,"search","搜索机器、会话、传输和命令");search.setTag("global_search");
        home.addView(heading(a,"连接",search,plus,gear));space(home,4);
        TextView account=text(a,"连接公司账号以开始",13,R.color.mr_secondary,false);account.setId(R.id.mr_account);home.addView(account);space(home,16);
        home.addView(new HomeTotpCard(a));
        LinearLayout setupCard=card(a);setupCard.setId(R.id.mr_setup_card);setupCard.setTag("setup_card");
        setupCard.addView(text(a,"先连接你的公司账号",20,R.color.mr_text,true));space(setupCard,10);
        setupCard.addView(text(a,"完成一次设置，之后自动登录 Relay。",14,R.color.mr_secondary,false));space(setupCard,18);
        Button start=button(a,"连接公司账号",true);start.setId(R.id.mr_setup_primary);start.setOnClickListener(v->setup.run());setupCard.addView(start);
        LinearLayout.LayoutParams sc=new LinearLayout.LayoutParams(-1,-2);sc.bottomMargin=dp(a,20);home.addView(setupCard,sc);
        LinearLayout tunnel=card(a);
        tunnel.setTag("relay_card");
        tunnel.setPadding(cardInset(a),dp(a,12),cardInset(a),0);
        LinearLayout health=row(a);
        TunnelStatusView status=new TunnelStatusView(a);
        status.setId(R.id.mr_tunnel);
        status.setCompact(true);
        status.setBackground(surface(a,R.color.mr_background,12,false));
        boolean enlarged = a.getResources().getConfiguration().fontScale > 1.15f;
        health.addView(status,dp(a,enlarged ? 52 : 68),dp(a,48));
        LinearLayout summary=column(a);
        summary.setPadding(dp(a,12),0,dp(a,6),0);
        TextView state=text(a,"",15,R.color.mr_text,true);
        TextView purpose=text(a,"",13,R.color.mr_secondary,false);
        status.bindSession(purpose,state);
        summary.addView(state);
        space(summary,4);
        summary.addView(purpose);
        health.addView(summary,new LinearLayout.LayoutParams(0,-2,1));
        health.addView(text(a,"›",22,R.color.mr_secondary,false));
        health.setOnClickListener(v->status.performClick());
        tunnel.addView(health);
        status.addRecoveryControls(tunnel);
        space(tunnel,12);
        divider(tunnel,0);
        Button phoneAccess=navigationLabel(a,"从其他电脑访问手机");
        phoneAccess.setTag("open_phone_access");
        phoneAccess.setOnClickListener(v->a.startActivity(new android.content.Intent(a,com.termux.app.mobile.phonekey.PhoneKeyManagerActivity.class)));
        phoneAccess.setTextColor(color(a,R.color.mr_blue));
        phoneAccess.setMinHeight(dp(a,48));
        LinearLayout phoneRow=row(a);
        phoneRow.addView(phoneAccess,new LinearLayout.LayoutParams(0,-2,1));
        phoneRow.addView(text(a,"›",22,R.color.mr_secondary,false));
        phoneRow.setOnClickListener(v->phoneAccess.performClick());
        tunnel.addView(phoneRow);
        home.addView(tunnel);
        space(home,20);LinearLayout section=row(a);section.addView(text(a,"我的机器",18,R.color.mr_text,true),new LinearLayout.LayoutParams(0,-2,1));
        TextView count=text(a,"",13,R.color.mr_secondary,false);count.setId(R.id.mr_count);section.addView(count);
        TextView organize=text(a,"管理",14,R.color.mr_blue,true);organize.setTag("manage_machines");organize.setGravity(Gravity.CENTER);
        section.addView(organize,dp(a,60),dp(a,48));home.addView(section);space(home,10);
        LinearLayout list=column(a);list.setId(R.id.mr_machine_list);home.addView(list);
        LinearLayout empty=card(a);empty.setId(R.id.mr_empty);empty.setTag("empty_machines");empty.setGravity(Gravity.CENTER_HORIZONTAL);
        RelayIconView server=new RelayIconView(a,"server",color(a,R.color.mr_blue));server.setBackground(surface(a,R.color.mr_blue_soft,18,false));empty.addView(server,new LinearLayout.LayoutParams(dp(a,58),dp(a,58)));space(empty,18);
        empty.addView(text(a,"你的第一台机器",20,R.color.mr_text,true));space(empty,8);
        TextView hint=text(a,"添加公司堡垒机、Linux 或 Mac，\n下次一键连接。",14,R.color.mr_secondary,false);hint.setGravity(Gravity.CENTER);empty.addView(hint);space(empty,22);
        Button first=button(a,"添加第一台机器",true);first.setTag("add_first_machine");first.setOnClickListener(v->add.run());empty.addView(first);home.addView(empty);
        TextView message=text(a,"",14,R.color.mr_orange,false);message.setId(R.id.mobile_relay_status);space(home,12);home.addView(message);
        space(home,18);TextView note=text(a,"登录信息仅加密保存在此设备",12,R.color.mr_secondary,false);note.setGravity(Gravity.CENTER);home.addView(note);

        LinearLayout prefs=column(a);ScrollView settingsScroll=scroll(a,prefs);settingsScroll.setId(R.id.mr_settings);settingsScroll.setTag("settings_page");settingsScroll.setVisibility(View.GONE);root.addView(settingsScroll,new FrameLayout.LayoutParams(-1,-1));
        prefs.addView(pageHeader(a,"设置",back));
        space(prefs,16);
        LinearLayout profile=card(a);
        profile.setOrientation(LinearLayout.HORIZONTAL);
        profile.setGravity(Gravity.CENTER_VERTICAL);
        profile.addView(tile(a,"shield"),dp(a,44),dp(a,44));
        LinearLayout identity=column(a);
        identity.setPadding(dp(a,12),0,0,0);
        TextView profileName=text(a,"尚未配置",18,R.color.mr_text,true);
        profileName.setId(R.id.mr_settings_account);
        identity.addView(profileName);
        space(identity,4);
        TextView profileState=text(a,"",13,R.color.mr_secondary,false);
        profileState.setTag("account_configuration");
        identity.addView(profileState);
        profile.addView(identity,new LinearLayout.LayoutParams(0,-2,1));
        prefs.addView(profile);

        LinearLayout login=section(a,prefs,"账号与安全");
        item(a,login,"shield","登录凭证",R.id.mobile_relay_credentials_button,null);
        item(a,login,"clock","动态口令密钥",R.id.mr_totp_export,null);
        item(a,login,"key","重新配置账号",R.id.mobile_relay_setup_button,null);
        LinearLayout links=section(a,prefs,"连接与会话");
        item(a,links,"diagnostics","连接与诊断",View.NO_ID,"diagnostics");
        item(a,links,"battery","后台运行设置",View.NO_ID,"background");
        item(a,links,"phone","访问这台手机",R.id.mobile_relay_authorize_key_button,null);
        item(a,links,"settings","终端设置",View.NO_ID,"terminal_preferences");
        item(a,links,"terminal","高级终端",R.id.mobile_relay_terminal_button,null);
        LinearLayout app=section(a,prefs,"数据与应用");
        item(a,app,"backup","备份与迁移",View.NO_ID,"backup");
        item(a,app,"update","应用更新",View.NO_ID,"updates");
        TextView feedback=text(a,"",14,R.color.mr_secondary,false);
        feedback.setTag("settings_feedback");
        prefs.addView(feedback);
        TextView brand=text(a,a.getString(R.string.application_name),12,R.color.mr_secondary,false);
        brand.setGravity(Gravity.CENTER);
        prefs.addView(brand);
        return root;
    }

    private static LinearLayout section(Activity a,LinearLayout parent,String title) {
        space(parent,20);
        parent.addView(text(a,title,14,R.color.mr_secondary,true));
        space(parent,8);
        LinearLayout group=card(a);
        group.setPadding(cardInset(a),0,cardInset(a),0);
        parent.addView(group);
        return group;
    }

    private static View tile(Activity a,String icon) {
        RelayIconView v=new RelayIconView(a,icon,color(a,R.color.mr_blue));
        v.setBackground(surface(a,R.color.mr_blue_soft,12,false));
        v.setPadding(dp(a,5),dp(a,5),dp(a,5),dp(a,5));
        return v;
    }

    private static Button navigationLabel(Activity a,String label) {
        Button b=new androidx.appcompat.widget.AppCompatButton(a);
        b.setText(label);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        b.setTextSize(15);
        b.setLetterSpacing(0);
        b.setTextColor(color(a,R.color.mr_text));
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x182563eb),null,
                surface(a,R.color.mr_surface,10,false)));
        b.setPadding(0,dp(a,8),dp(a,6),dp(a,8));
        b.setMinHeight(dp(a,54));
        return b;
    }

    private static void item(Activity a,LinearLayout group,String icon,String title,int id,String tag) {
        if(group.getChildCount()>0) divider(group,44);
        LinearLayout r=row(a);
        r.addView(tile(a,icon),dp(a,32),dp(a,32));
        Button b=navigationLabel(a,title);
        if(id!=View.NO_ID)b.setId(id);
        if(tag!=null)b.setTag(tag);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
        lp.setMarginStart(dp(a,12));
        r.addView(b,lp);
        r.addView(text(a,"›",22,R.color.mr_secondary,false));
        r.setOnClickListener(v->{if(b.isEnabled())b.performClick();});
        group.addView(r);
    }

    public static View enrollment(Activity a){
        LinearLayout root=column(a);int edge=Math.max(inset(a),(a.getResources().getDisplayMetrics().widthPixels-dp(a,640))/2);root.setPadding(edge,dp(a,12),edge,dp(a,16));root.setBackgroundColor(color(a,R.color.mr_background));
        LinearLayout body=column(a);ScrollView scroll=new ScrollView(a);scroll.setFillViewport(false);scroll.setId(R.id.mr_enrollment_body);scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        body.addView(pageHeader(a,"连接公司账号",a::finish));
        space(body,8);
        body.addView(text(a,"一次设置，自动登录 Relay",14,R.color.mr_secondary,false));
        space(body,16);
        LinearLayout form=card(a);form.setId(R.id.mr_form);
        EditText account=field(a,"输入公司账号","");account.setId(R.id.enrollment_account);account.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        form.addView(text(a,"AD 账号",13,R.color.mr_secondary,true));form.addView(account);
        EditText password=field(a,"输入 AD 密码","");password.setId(R.id.enrollment_password);password.setInputType(129);password.setSaveEnabled(false);label(form,"密码",password);space(form,12);
        CheckBox remember=new CheckBox(a);remember.setId(R.id.enrollment_save_password);remember.setText("在此设备安全保存密码");checkbox(remember);remember.setTextColor(color(a,R.color.mr_text));remember.setButtonTintList(android.content.res.ColorStateList.valueOf(color(a,R.color.mr_blue)));form.addView(remember);body.addView(form);space(body,16);
        space(form,12);
        Button migrate=button(a,"导入已有动态口令",false);migrate.setTag("import_totp");form.addView(migrate);
        space(form,8);
        Button reset=button(a,"丢失配置？通过企微重置",false);reset.setTag("reset_totp");form.addView(reset);
        TextView status=text(a,"首次绑定请填写账号和密码。换手机可直接导入已有配置，无需重置。",13,R.color.mr_secondary,false);status.setId(R.id.enrollment_status);body.addView(status);space(root,12);
        ViewStub web=new ViewStub(a);web.setId(R.id.enrollment_webview_stub);web.setInflatedId(R.id.enrollment_webview);web.setLayoutResource(R.layout.view_enrollment_webview);root.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        Button action=button(a,"继续",true);action.setId(R.id.enrollment_action);root.addView(action);return root;
    }

}
