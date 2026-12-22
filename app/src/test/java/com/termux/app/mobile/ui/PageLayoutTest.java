package com.termux.app.mobile.ui;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.*;
import android.widget.*;
import com.termux.R;
import com.termux.app.mobile.*;
import com.termux.app.mobile.shortcut.*;
import com.termux.app.mobile.backup.BackupActivity;
import com.termux.app.mobile.background.BackgroundSettingsActivity;
import com.termux.app.mobile.diagnostics.*;
import com.termux.app.mobile.desktop.credential.DesktopCredentialSettingsActivity;
import com.termux.app.mobile.runtime.RelayMaintenance;
import com.termux.app.mobile.terminal.TerminalSettingsActivity;
import com.termux.app.mobile.phonekey.PhoneKeyManagerActivity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import java.io.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,qualifiers="zh-rCN-w372dp-h800dp-mdpi",shadows=MobileRelayActivityTest.ReadyRuntime.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PageLayoutTest {
    @Test public void homeAndSettings() throws Exception { mainPages(372,800); }
    @Test @Config(qualifiers="zh-rCN-w300dp-h580dp-mdpi")
    public void smallPhone() throws Exception { mainPages(300,580); }
    @Test @Config(qualifiers="zh-rCN-w800dp-h360dp-land-night-mdpi")
    public void wideNight() throws Exception { mainPages(800,360); }

    private void mainPages(int w,int h) throws Exception {
        try (org.robolectric.android.controller.ActivityController<MobileRelayActivity> owner=Robolectric.buildActivity(MobileRelayActivity.class).setup()) {
            MobileRelayActivity a=owner.get();
            OnboardingState ready=new OnboardingState(OnboardingState.Step.COMPLETE,"demo",0,true,true);
            new OnboardingStateRepository(a).save(ready);
            ConnectionShortcutRepository repo=new ConnectionShortcutRepository(a);
            repo.save(new ConnectionShortcut("mini","Mac mini","mac-mini.local","demo"));
            repo.save(new ConnectionShortcut("dev","开发服务器","dev.example.org","developer"));
            ReflectionHelpers.callInstanceMethod(a,"renderState",ReflectionHelpers.ClassParameter.from(OnboardingState.class,ready));
            ReflectionHelpers.callInstanceMethod(a,"renderShortcuts");
            View root=a.findViewById(android.R.id.content);
            View otp=root.findViewWithTag("home_totp_card");
            otp.setVisibility(View.VISIBLE);
            ((TextView)otp.findViewWithTag("totp_digits")).setText("123 456");
            ((TextView)otp.findViewWithTag("totp_remaining")).setText("21 秒");
            ((ProgressBar)ReflectionHelpers.getField(otp,"progress")).setProgress(70);
            if (w==372) {
                root.findViewById(R.id.mobile_relay_add_shortcut_button).performClick();
                android.app.AlertDialog editor=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                check("machine-editor", editor.getWindow().getDecorView(),w,440);
                editor.dismiss();
            }
            check("home",root,w,h);
            root.findViewWithTag("global_search").performClick();
            android.app.AlertDialog search=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            check("search",search.getWindow().getDecorView(),w,Math.min(h,530));
            search.dismiss();
            root.findViewWithTag("manage_machines").performClick();
            android.app.AlertDialog manage=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            org.robolectric.Shadows.shadowOf(manage).clickOnItem(0);
            android.app.AlertDialog group=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            check("group",group.getWindow().getDecorView(),w,Math.min(h,540));
            group.dismiss();manage.dismiss();
            TunnelStatusView tunnel=root.findViewById(R.id.mr_tunnel);
            tunnel.setSnapshot(new com.termux.app.mobile.runtime.RelayHealthProbe.Snapshot(
                com.termux.app.mobile.runtime.RelayHealthProbe.State.HEALTHY,23456));
            check("relay-connected",root,w,h);
            Bitmap icon=Bitmap.createBitmap(tunnel.getWidth(),tunnel.getHeight(),Bitmap.Config.ARGB_8888);
            tunnel.draw(new Canvas(icon));
            assertEquals(RelayUi.color(a,R.color.mr_green),icon.getPixel(icon.getWidth()/2,icon.getHeight()/2-7));
            tunnel.performClick();
            android.app.AlertDialog details=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            try {
                com.termux.app.mobile.runtime.RelayRecoveryTest.previewVerification();
                tunnel.setSnapshot(new com.termux.app.mobile.runtime.RelayHealthProbe.Snapshot(
                    com.termux.app.mobile.runtime.RelayHealthProbe.State.CHECKING,0));
                check("relay-retry",root,w,h);
                check("relay-details",details.getWindow().getDecorView(),w,h);
            } finally {
                details.dismiss();
                ReflectionHelpers.setStaticField(com.termux.app.mobile.runtime.RelayTunnelService.class,"published",null);
            }
            View add=root.findViewById(R.id.mobile_relay_add_shortcut_button);
            View settingsButton=root.findViewWithTag("open_settings");
            assertEquals(8,settingsButton.getLeft()-add.getRight());
            View terminal=root.findViewById(R.id.mobile_relay_connect_button);
            View desktop=root.findViewWithTag("desktop_mini");
            View files=root.findViewWithTag("files_mini");
            if(w==372) {
                assertEquals(10,desktop.getLeft()-terminal.getRight());
                assertEquals(10,files.getLeft()-desktop.getRight());
                assertEquals(terminal.getHeight(),files.getHeight());
            }
            if (w==300) {
                assertTrue(files.getParent()!=desktop.getParent());
                assertEquals(10,files.getTop()-((View)desktop.getParent()).getBottom());
            }
            root.findViewWithTag("open_settings").performClick();
            check("settings",root,w,h);
            if (w==372) {
                root.findViewWithTag("updates").performClick();
                android.app.AlertDialog updates=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                check("updates", updates.getWindow().getDecorView(),w,224);
                updates.dismiss();
            }
            android.widget.Button settings=(android.widget.Button)root.findViewWithTag("updates");
            android.graphics.Rect item=new android.graphics.Rect(),login=new android.graphics.Rect();
            settings.getDrawingRect(item);
            View credential=a.findViewById(R.id.mobile_relay_credentials_button);
            credential.getDrawingRect(login);
            ((ViewGroup)root).offsetDescendantRectToMyCoords(settings,item);
            ((ViewGroup)root).offsetDescendantRectToMyCoords(credential,login);
            assertEquals(item.left,login.left);
            assertEquals(item.right,login.right);
            assertTrue(root.findViewWithTag("updates").getParent() instanceof LinearLayout);
            assertTrue(root.findViewWithTag("updates") instanceof Button);
            assertNotNull(root.findViewWithTag("page_header"));
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h680dp-mdpi")
    public void largeText() throws Exception {
        android.content.res.Resources resources=RuntimeEnvironment.getApplication().getResources();
        android.content.res.Configuration before=new android.content.res.Configuration(resources.getConfiguration());
        android.content.res.Configuration larger=new android.content.res.Configuration(before);
        larger.fontScale=1.4f;
        resources.updateConfiguration(larger,resources.getDisplayMetrics());
        try { mainPages(320,680); }
        finally { resources.updateConfiguration(before,resources.getDisplayMetrics()); }
    }

    @Test @Config(shadows={DiagnosticRefreshTest.Probe.class,DiagnosticRefreshTest.Service.class})
    public void diagnostics() throws Exception {
        ReflectionHelpers.setStaticField(DiagnosticRefreshTest.Service.class,"state",RelayMaintenance.State.CONNECTED);
        ReflectionHelpers.setStaticField(DiagnosticRefreshTest.Probe.class,"healthy",true);
        try (org.robolectric.android.controller.ActivityController<ConnectionDiagnosticsActivity> owner=
                Robolectric.buildActivity(ConnectionDiagnosticsActivity.class).setup()) {
            View root=owner.get().findViewById(android.R.id.content);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            check("diagnostics",root,372,800);
            check("diagnostics",root,300,580);
        }
    }

    @Test public void credentialPage() throws Exception {
        android.content.Context c=RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(c).save(new ConnectionShortcut("mini","Mac mini","mac-mini.local","demo"));
        android.content.Intent intent = new android.content.Intent(c,DesktopCredentialSettingsActivity.class)
                .putExtra("shortcut","mini");
        try (org.robolectric.android.controller.ActivityController<DesktopCredentialSettingsActivity> owner =
                     Robolectric.buildActivity(DesktopCredentialSettingsActivity.class,intent).setup()) {
            View root=owner.get().findViewById(android.R.id.content);
            for (int i=0;i<100 && root.findViewWithTag("page_header")==null;i++) {
                Thread.sleep(20);
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            assertNotNull(root.findViewWithTag("page_header"));
            check("credentials",root,372,800);
        }
    }

    @Test public void secondaryPages() throws Exception {
        RuntimeEnvironment.getApplication().getSharedPreferences("mobile_relay_terminal",0).edit()
                .putString("commands","git status\npwd").putString("commandNames","查看状态\n当前目录").commit();
        org.robolectric.shadows.ShadowBuild.setManufacturer("HUAWEI");
        for (Class<? extends Activity> screen : java.util.Arrays.asList(
                BackgroundSettingsActivity.class,TerminalSettingsActivity.class,BackupActivity.class,PhoneKeyManagerActivity.class)) {
            try (org.robolectric.android.controller.ActivityController<? extends Activity> owner=Robolectric.buildActivity(screen).create()) {
                View root=owner.get().findViewById(android.R.id.content);
                check(screen.getSimpleName(),root,372,800);
                assertNotNull(screen.getSimpleName(),root.findViewWithTag("page_header"));
            }
        }
        try (org.robolectric.android.controller.ActivityController<Activity> owner=Robolectric.buildActivity(Activity.class).create()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            check("enrollment",RelayScreens.enrollment(a),372,800);
            check("enrollment",RelayScreens.enrollment(a),640,320);
            DesktopSheet.show(a,"Mac mini",c->{},()->{});
            android.app.AlertDialog sheet=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            check("desktop",sheet.getWindow().getDecorView(),372,236);
            sheet.dismiss();
        }
    }

    @Test @Config(qualifiers="zh-rCN-w300dp-h540dp-night-mdpi")
    public void compactSheets() throws Exception {
        try (org.robolectric.android.controller.ActivityController<android.app.Activity> owner =
                Robolectric.buildActivity(android.app.Activity.class).setup()) {
            android.app.Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            android.app.AlertDialog details=new RelaySheet(a).setTitle("连接详情")
                .setMessage("连接方式  VNC\n预检  TIMEOUT\n当前桌面仍可使用。")
                .setNeutralButton("诊断日志",null).setNegativeButton("检查低延迟连接",null)
                .setPositiveButton("关闭",null).show();
            check("sheet-details",details.getWindow().getDecorView(),300,360);
            assertEquals(details.getButton(-1).getWidth(),details.getButton(-2).getWidth());
            assertEquals(details.getButton(-1).getWidth(),details.getButton(-3).getWidth());
            check("sheet-wide",details.getWindow().getDecorView(),560,280);
            assertEquals(details.getButton(-1).getTop(),details.getButton(-2).getTop());
            details.dismiss();
            android.app.AlertDialog conflict=new RelaySheet(a).options(2,"保留两个文件","只传输新文件","替换前再次确认")
                .setTitle("下载 · 同名文件").setItems(new String[]{"自动改名","跳过已有文件","覆盖同名文件…"},null)
                .setNegativeButton("取消",null).show();
            check("sheet-options",conflict.getWindow().getDecorView(),300,400);
            conflict.dismiss();
            android.app.AlertDialog deletion=new RelaySheet(a).destructive().setTitle("删除应用内副本？")
                .setMessage("note.txt\n~/first/  ·  14 B\n\n只删除应用内副本和传输记录。远端原件和已另存的文件都会保留。")
                .setNegativeButton("取消",null).setPositiveButton("确认删除",null).show();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            check("sheet-delete",deletion.getWindow().getDecorView(),300,300);
            deletion.dismiss();
            android.app.AlertDialog progress=new RelaySheet(a).progress().setTitle("应用更新")
                .setMessage("正在下载 65%").setNegativeButton("暂停",null).setPositiveButton("后台下载",null).show();
            android.widget.ProgressBar bar=progress.getWindow().getDecorView().findViewWithTag("sheet_progress");
            bar.setIndeterminate(false);
            bar.setProgress(65);
            check("sheet-progress",progress.getWindow().getDecorView(),300,230);
            assertEquals(65,bar.getProgress());
            progress.dismiss();
        }
    }

    private void check(String page, View v, int w, int h) throws Exception {
        v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        v.layout(0,0,w,h);
        String dir=System.getenv("VG_UI_PREVIEW");
        if(dir!=null){
            Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(RelayUi.color(v.getContext(),R.color.mr_background));
            // Robolectric can draw detached dialog trees without a Window.AttachInfo.
            // Framework scroll indicators alone require that private window state.
            preparePreview(v);
            v.draw(new Canvas(bitmap));
            try(FileOutputStream out=new FileOutputStream(dir+"/"+page+"-"+w+".png")){
                bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
            }
        }
        if (page.startsWith("sheet-") || page.equals("updates") || page.equals("machine-editor")) {
            for (int id:new int[]{android.R.id.button1,android.R.id.button2,android.R.id.button3}){
                TextView b=v.findViewById(id);
                if (b==null || b.getVisibility()!=View.VISIBLE) continue;
                android.graphics.Rect bounds = new android.graphics.Rect();
                b.getDrawingRect(bounds);
                ((ViewGroup)v).offsetDescendantRectToMyCoords(b,bounds);
                assertTrue(page+" action hidden",b.isShown());
                assertTrue(page+" "+bounds,bounds.bottom<=v.getHeight() && bounds.height()>=48);
            }
        }
        inspect(page,v);
    }

    private void preparePreview(View v) {
        if (!v.isAttachedToWindow()) v.setScrollIndicators(0);
        if (v instanceof ViewGroup) {
            ViewGroup g=(ViewGroup)v;
            for (int i=0;i<g.getChildCount();i++) preparePreview(g.getChildAt(i));
        }
    }

    private void inspect(String page,View v){
        if(v.getVisibility()!=View.VISIBLE)return;
        if(v instanceof Button){
            Button b=(Button)v;
            assertTrue(page+" "+b.getText()+" height "+b.getHeight(), b.getHeight()>=48);
            if(b.getLayout()!=null) assertTrue(page+" clipped "+b.getText(),
                b.getLayout().getHeight()<=b.getHeight()-b.getCompoundPaddingTop()-b.getCompoundPaddingBottom()+1);
        }
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)inspect(page,g.getChildAt(i));
        }
    }
}
