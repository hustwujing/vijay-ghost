package com.termux.app.mobile.background;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationManagerCompat;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.StatusCard;
import java.util.*;

public final class BackgroundSettingsActivity extends AppCompatActivity {
    private TextView observed,feedback;
    private StatusCard notifications,battery,power;
    private final String family=BackgroundGuidance.family(Build.MANUFACTURER,Build.BRAND);
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);RelayUi.prepare(this);
        LinearLayout body=RelayUi.column(this);setContentView(RelayUi.scroll(this,body));
        android.view.View back=RelayUi.iconButton(this,"back","返回设置");back.setOnClickListener(v->finish());body.addView(back);
        RelayUi.space(body,16);body.addView(RelayUi.text(this,"保持后台连接",28,R.color.mr_text,true));
        RelayUi.space(body,12);body.addView(RelayUi.text(this,Build.MANUFACTURER+" · Android "+Build.VERSION.RELEASE,14,R.color.mr_secondary,false));
        RelayUi.space(body,20);observed=RelayUi.text(this,"根据此手机自动匹配设置指引",13,R.color.mr_secondary,false);body.addView(observed);RelayUi.space(body,14);
        notifications=new StatusCard(this,"bell","通知权限");body.addView(notifications);
        battery=new StatusCard(this,"battery","系统电池优化");body.addView(battery);
        power=new StatusCard(this,"shield","省电模式");body.addView(power);
        RelayUi.space(body,12);LinearLayout guide=RelayUi.card(this);guide.addView(RelayUi.text(this,"适合这台手机的设置",18,R.color.mr_text,true));RelayUi.space(guide,10);guide.addView(RelayUi.text(this,BackgroundGuidance.instructions(family),14,R.color.mr_secondary,false));body.addView(guide);
        button(body,"打开启动 / 后台管理",()->openFirst(oemIntents()));
        button(body,"通知设置",()->openFirst(Arrays.asList(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()))));
        button(body,"电池优化设置",()->openFirst(Arrays.asList(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))));
        button(body,"应用详情",()->openFirst(Collections.singletonList(details())));
        RelayUi.space(body,20);feedback=RelayUi.text(this,"厂商的自启动开关无法由 App 准确读取，请按上方说明检查。设置页面名称可能随系统版本变化。",13,R.color.mr_secondary,false);body.addView(feedback);
        RelayUi.space(body,16);body.addView(RelayUi.text(this,"保持公司 VPN 开启。系统强制停止应用后无法自行唤醒；重新打开 App 才能恢复维护。后台持续连接会增加少量耗电。",13,R.color.mr_secondary,false));
    }
    private void button(LinearLayout body,String title,Runnable action) { RelayUi.space(body,14);Button b=RelayUi.button(this,title,false);b.setOnClickListener(v->action.run());body.addView(b); }
    @Override protected void onResume() {
        super.onResume();if(observed==null)return;
        PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
        boolean enabled=NotificationManagerCompat.from(this).areNotificationsEnabled();
        notifications.setStatus(enabled?"已允许显示连接状态":"建议开启，以便查看后台连接状态",enabled?StatusCard.Tone.PASS:StatusCard.Tone.WARNING);
        boolean ignored=pm!=null&&pm.isIgnoringBatteryOptimizations(getPackageName());
        battery.setStatus(ignored?"已豁免系统电池优化":"仍受优化限制，后台连接可能受影响",ignored?StatusCard.Tone.PASS:StatusCard.Tone.WARNING);
        boolean saving=pm!=null&&pm.isPowerSaveMode();power.setStatus(saving?"已开启，可能限制后台网络":"未开启省电模式",saving?StatusCard.Tone.WARNING:StatusCard.Tone.PASS);
    }
    private Intent details() { return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())); }
    private List<Intent> oemIntents() {
        List<Intent> values=new ArrayList<>();
        switch(family) {
            case "HUAWEI": values.add(new Intent("huawei.intent.action.HSM_STARTUPAPP_MANAGER").setPackage("com.huawei.systemmanager"));break;
            case "HONOR": values.add(new Intent("huawei.intent.action.HSM_STARTUPAPP_MANAGER").setPackage("com.hihonor.systemmanager"));break;
            case "XIAOMI": values.add(new Intent().setComponent(new ComponentName("com.miui.securitycenter","com.miui.permcenter.autostart.AutoStartManagementActivity")));break;
            case "OPPO": values.add(new Intent().setComponent(new ComponentName("com.coloros.safecenter","com.coloros.safecenter.permission.startup.StartupAppListActivity")));break;
            case "VIVO": values.add(new Intent().setComponent(new ComponentName("com.vivo.permissionmanager","com.vivo.permissionmanager.activity.BgStartUpManagerActivity")));break;
            case "SAMSUNG": values.add(new Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY"));break;
        }
        values.add(details());return values;
    }
    private void openFirst(List<Intent> candidates) {
        List<Intent> all=new ArrayList<>(candidates);all.add(details());
        for(Intent intent:SettingsRoute.available(this,all)) {
            try { startActivity(intent);feedback.setText(Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(intent.getAction())?
                "已打开应用详情；若没有对应开关，请在系统设置中按上方名称搜索。":"返回后会刷新通知和电池状态；厂商后台开关请手动确认。");return; }
            catch(ActivityNotFoundException|SecurityException unavailable) { /* Try the next available system page. */ }
        }
        feedback.setText("系统未提供可打开的入口，请到系统设置搜索“应用管理”，选择 vijay ghost。");
    }
}
