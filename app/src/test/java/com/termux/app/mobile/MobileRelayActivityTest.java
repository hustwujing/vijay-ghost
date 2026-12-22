package com.termux.app.mobile;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;

import com.termux.R;
import com.termux.app.mobile.desktop.credential.*;
import com.termux.app.mobile.shortcut.*;
import android.widget.EditText;
import android.view.View;
import org.robolectric.util.ReflectionHelpers;
import com.termux.app.mobile.enrollment.TotpEnrollmentActivity;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = MobileRelayActivityTest.ReadyRuntime.class)
public class MobileRelayActivityTest {
    @Test public void launchingFromHomeDoesNotClearAnActiveDesktop() throws Exception {
        android.content.Context app=RuntimeEnvironment.getApplication();
        android.content.pm.ActivityInfo home=app.getPackageManager().getActivityInfo(
            new android.content.ComponentName(app,MobileRelayActivity.class),0);
        Assert.assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TOP,home.launchMode);
        Intent icon=Intent.makeMainActivity(new android.content.ComponentName(app,MobileRelayActivity.class));
        Assert.assertFalse(MobileRelayActivity.duplicateLauncher(true,icon));
        Assert.assertTrue(MobileRelayActivity.duplicateLauncher(false,icon));
        Assert.assertFalse(MobileRelayActivity.duplicateLauncher(false,new Intent(Intent.ACTION_MAIN)));
        Assert.assertFalse(MobileRelayActivity.duplicateLauncher(false,new Intent(MobileRelayActivity.ACTION_ENROLLMENT_FINISHED)));
    }

    @Test public void desktopPreferencesStayOnOneMachine() {
        android.content.Context c=RuntimeEnvironment.getApplication();
        ConnectionShortcutRepository repo=new ConnectionShortcutRepository(c);
        repo.save(new ConnectionShortcut("first","First","mac1","me"));
        repo.save(new ConnectionShortcut("second","Second","mac2","me"));
        MobileRelayActivity activity=Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        View root=activity.getWindow().getDecorView();
        View files=root.findViewWithTag("files_first");
        android.view.ViewGroup parent=(android.view.ViewGroup)files.getParent();
        View desktop=root.findViewWithTag("desktop_first");
        int width=com.termux.app.mobile.ui.RelayUi.dp(activity,340);
        parent.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        parent.layout(0,0,width,parent.getMeasuredHeight());
        int gap=com.termux.app.mobile.ui.RelayUi.dp(activity,10);
        if (desktop.getParent()==parent && desktop.getTop()==files.getTop()) {
            Assert.assertEquals(gap,files.getLeft()-desktop.getRight());
            Assert.assertEquals(desktop.getHeight(),files.getHeight());
        } else {
            View previous=parent.getChildAt(parent.indexOfChild(files)-1);
            Assert.assertEquals(gap,previous.getHeight());
        }
        root.findViewWithTag("pin_second").performClick();
        View card=root.findViewWithTag("machine_second");
        Assert.assertEquals(0,((android.view.ViewGroup)card.getParent()).indexOfChild(card));
        Assert.assertEquals("☆ 置顶",((android.widget.TextView)root.findViewWithTag("pin_first")).getText());
    }
    @Test public void updatesRequireExplicitMacSelection() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        View root = activity.getWindow().getDecorView();
        root.findViewWithTag("open_settings").performClick();
        root.findViewWithTag("updates").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertTrue(dialog.isShowing());
        Assert.assertEquals("选择 Mac",dialog.getButton(DialogInterface.BUTTON_NEUTRAL).getText().toString());
        Assert.assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isShown());
    }
    // These existing screen tests explicitly model an already prepared installation.
    @org.robolectric.annotation.Implements(com.termux.app.mobile.runtime.RuntimeReadiness.class)
    public static class ReadyRuntime {
        @org.robolectric.annotation.Implementation public static boolean isReady() { return true; }
    }

    @Test public void expiredSecretClipboardIsRetriedWhenWindowRegainsFocus() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
            activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        com.termux.app.mobile.totp.SensitiveClipboard.copy(activity,"TEST-ONLY");
        android.content.ClipData expired = clipboard.getPrimaryClip();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(61,java.util.concurrent.TimeUnit.SECONDS);
        // Simulate a background cleanup denied by Android's clipboard focus policy.
        clipboard.setPrimaryClip(expired);
        activity.onWindowFocusChanged(true);
        Assert.assertFalse(clipboard.hasPrimaryClip());
    }

    @Test public void credentialActionFeedbackIsVisibleOnSettings() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        activity.getWindow().getDecorView().findViewWithTag("open_settings").performClick();
        android.content.SharedPreferences saved=activity.getSharedPreferences("mobile_relay_secure_relay_credential",0);
        saved.edit().putString("tester","synthetic-ciphertext").commit();
        activity.findViewById(R.id.mobile_relay_credentials_button).performClick();
        Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        android.widget.TextView feedback = activity.getWindow().getDecorView().findViewWithTag("settings_feedback");
        Assert.assertNotNull(feedback);
        Assert.assertFalse(feedback.getText().toString().contains("已删除"));
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertEquals("确认删除",confirm.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        confirm.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Assert.assertTrue(saved.contains("tester"));
        activity.findViewById(R.id.mobile_relay_credentials_button).performClick();
        Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        confirm = ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        Assert.assertFalse(saved.contains("tester"));
        Assert.assertTrue(feedback.isShown());
        Assert.assertTrue(feedback.getText().toString().contains("已删除"));
    }

    @Test public void disabledSettingsActionCannotBeTriggeredThroughItsRow() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        activity.getWindow().getDecorView().findViewWithTag("open_settings").performClick();
        android.view.View button = activity.findViewById(R.id.mobile_relay_credentials_button);
        Assert.assertFalse(button.isEnabled());
        ((android.view.View) button.getParent()).performClick();
        Assert.assertNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test public void configuredEmptyHomeGuidesUserToAddFirstMachine() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        android.view.View empty = activity.getWindow().getDecorView().findViewWithTag("empty_machines");
        Assert.assertNotNull(empty);
        Assert.assertEquals(android.view.View.VISIBLE, empty.getVisibility());
        android.view.View setup = activity.getWindow().getDecorView().findViewWithTag("setup_card");
        Assert.assertEquals(android.view.View.GONE, setup.getVisibility());
        empty.findViewWithTag("add_first_machine").performClick();
        Assert.assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
    }

    @Test public void setupRequiredHomeShowsSetupActionAndSettingsReturnsHome() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        android.view.View setup = activity.getWindow().getDecorView().findViewWithTag("setup_card");
        Assert.assertNotNull(setup);
        Assert.assertEquals(android.view.View.VISIBLE, setup.getVisibility());
        activity.getWindow().getDecorView().findViewWithTag("open_settings").performClick();
        Assert.assertTrue(activity.getWindow().getDecorView().findViewWithTag("settings_page").isShown());
        activity.onBackPressed();
        Assert.assertTrue(activity.getWindow().getDecorView().findViewWithTag("home_page").isShown());
    }

    @Test
    public void connectionResultSurvivesRotationAndDeliversOnlyOnce() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        org.robolectric.android.controller.ActivityController<MobileRelayActivity> lifecycle =
            Robolectric.buildActivity(MobileRelayActivity.class).setup();
        MobileRelayActivity original = lifecycle.get();
        MobileRelayActivity.ConnectionOperation operation = original.connectionOperation;
        Assert.assertTrue(operation.begin());
        lifecycle.recreate();
        MobileRelayActivity replacement = lifecycle.get();
        Assert.assertNotSame(original, replacement);
        Assert.assertSame(operation, replacement.connectionOperation);
        Assert.assertFalse(replacement.findViewById(R.id.mobile_relay_credentials_button).isEnabled());
        java.util.List<MobileRelayActivity> recipients = new java.util.ArrayList<>();
        operation.complete(recipients::add, () -> Assert.fail("Rotating must not discard completion"));
        Assert.assertEquals(java.util.Collections.singletonList(replacement), recipients);
        Assert.assertTrue(replacement.findViewById(R.id.mobile_relay_credentials_button).isEnabled());
        lifecycle.pause().resume();
        Assert.assertEquals(1, recipients.size());
    }

    @Test
    public void backgroundCompletionWaitsForResume() {
        org.robolectric.android.controller.ActivityController<MobileRelayActivity> lifecycle =
            Robolectric.buildActivity(MobileRelayActivity.class).setup();
        MobileRelayActivity.ConnectionOperation operation = lifecycle.get().connectionOperation;
        Assert.assertTrue(operation.begin());
        lifecycle.pause();
        java.util.List<MobileRelayActivity> recipients = new java.util.ArrayList<>();
        operation.complete(recipients::add, () -> Assert.fail("Background is not cancellation"));
        Assert.assertTrue(recipients.isEmpty());
        lifecycle.resume();
        Assert.assertEquals(java.util.Collections.singletonList(lifecycle.get()), recipients);
    }

    @Test
    public void credentialDialogDoesNotPrefillPasswordOrOptIn() throws Exception {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();
        java.lang.reflect.Method show = MobileRelayActivity.class.getDeclaredMethod("showRelayCredentialDialog",
            com.termux.app.mobile.shortcut.ConnectionShortcut.class);
        show.setAccessible(true);
        show.invoke(activity, new Object[]{null});
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        android.widget.EditText password = findChild(dialog.getWindow().getDecorView(), android.widget.EditText.class);
        android.widget.CheckBox save = findChild(dialog.getWindow().getDecorView(), android.widget.CheckBox.class);
        Assert.assertEquals(0, password.length());
        Assert.assertFalse(password.isSaveEnabled());
        Assert.assertFalse(save.isChecked());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Assert.assertTrue(dialog.isShowing());
        Assert.assertNotNull(password.getError());
    }

    private static <T extends android.view.View> T findChild(android.view.View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = findChild(group.getChildAt(i), type);
                if (child != null) return child;
            }
        }
        return null;
    }

    @Test
    public void shortcutDialogUsesChineseCancelLabel() {
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();

        activity.findViewById(R.id.mobile_relay_add_shortcut_button).performClick();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertEquals("取消",
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).getText().toString());
    }

    @Test
    public void completedReconfigureOpensEnrollment() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        MobileRelayActivity activity = Robolectric.buildActivity(MobileRelayActivity.class).setup().get();

        activity.findViewById(R.id.mobile_relay_setup_button).performClick();

        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(TotpEnrollmentActivity.class.getName(),
            started.getComponent().getClassName());
    }

    private final ConnectionShortcut machine = new ConnectionShortcut("mac","Office","host","user");

    private MobileRelayActivity home() {
        new OnboardingStateRepository(RuntimeEnvironment.getApplication()).save(
            new OnboardingState(OnboardingState.Step.COMPLETE, "tester", 0, true, true));
        new ConnectionShortcutRepository(RuntimeEnvironment.getApplication()).save(machine);
        return Robolectric.setupActivity(MobileRelayActivity.class);
    }

    @Test public void bastionIsTerminalOnlyEvenWithPreviousDesktopHistory() {
        RuntimeEnvironment.getApplication().getSharedPreferences("machine_home",0).edit()
            .putString("recent","jump").putBoolean("desktopRecent",true).apply();
        new ConnectionShortcutRepository(RuntimeEnvironment.getApplication()).save(
            new ConnectionShortcut("jump", "Jump", ConnectionShortcut.Type.BASTION, "proxy", ""));
        MobileRelayActivity activity = home();
        View root = activity.getWindow().getDecorView();
        View jump = root.findViewWithTag("machine_jump");
        Assert.assertNotNull(jump);
        android.widget.Button terminal=jump.findViewById(R.id.mobile_relay_connect_button);
        Assert.assertEquals("连接终端",terminal.getText().toString());
        Assert.assertNull(root.findViewWithTag("desktop_jump"));
        Assert.assertNull(root.findViewWithTag("recent_jump"));
        Assert.assertNotNull(root.findViewWithTag("desktop_mac"));
        Assert.assertNull(root.findViewWithTag("files_jump"));
        root.findViewWithTag("files_mac").performClick();
        Intent launch = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertEquals(com.termux.app.mobile.files.RemoteFilesActivity.class.getName(),
            launch.getComponent().getClassName());
        Assert.assertEquals("mac", launch.getStringExtra("shortcut"));
    }

    @Test public void onlyExistingPinnedTargetsCanLaunch(){
        MobileRelayActivity a=home();
        HomeTools tools=new HomeTools(a);
        tools.launch(new Intent("com.vghost.action.PINNED_MACHINE")
            .putExtra("pinToken",java.util.UUID.randomUUID().toString()).putExtra("mode",2));
        Assert.assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        android.content.SharedPreferences prefs=a.getSharedPreferences("machine_home",0);
        String token=java.util.UUID.randomUUID().toString();
        prefs.edit().putString("pinLaunch.mac.1",token+"|tester|mac|SSH|host|user").apply();
        tools.launch(new Intent("com.vghost.action.PINNED_MACHINE").putExtra("pinToken",token).putExtra("mode",2));
        Intent selected=Shadows.shadowOf(a).getNextStartedActivity();
        Assert.assertNotNull(selected);
        Assert.assertFalse(selected.getBooleanExtra("control",false));
    }

    @Test public void desktopOffersOnlyModeAndStartsOneAutomaticConnection() {
        MobileRelayActivity activity = home();
        for (boolean control : new boolean[]{false, true}) {
            activity.getWindow().getDecorView().findViewWithTag("desktop_mac").performClick();
            AlertDialog sheet = ShadowAlertDialog.getLatestAlertDialog();
            View panel = sheet.getWindow().getDecorView();
            Assert.assertNull(panel.findViewWithTag("method_vnc"));
            Assert.assertNull(panel.findViewWithTag("method_webrtc"));
            Assert.assertNull(findChild(panel, android.widget.RadioButton.class));
            java.util.ArrayList<View> matches = new java.util.ArrayList<>();
            for (String value : new String[]{"VNC", "WebRTC", "选择连接方式"})
                panel.findViewsWithText(matches, value, View.FIND_VIEWS_WITH_TEXT);
            Assert.assertTrue(matches.isEmpty());
            panel.findViewsWithText(matches, "Office", View.FIND_VIEWS_WITH_TEXT);
            Assert.assertEquals(1, matches.size());
            panel.findViewWithTag(control ? "desktop_control" : "desktop_view").performClick();
            Assert.assertFalse(sheet.isShowing());
            Intent launch = Shadows.shadowOf(activity).getNextStartedActivity();
            Assert.assertEquals(com.termux.app.mobile.desktop.RemoteDesktopActivity.class.getName(),
                launch.getComponent().getClassName());
            Assert.assertEquals("mac", launch.getStringExtra("shortcut"));
            Assert.assertEquals(control, launch.getBooleanExtra("control", !control));
            Assert.assertFalse(launch.hasExtra("transport"));
            Assert.assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
        }
    }

    @Test public void desktopSheetOpensCredentialSettingsForSelectedMachine() {
        MobileRelayActivity activity = home();
        activity.getWindow().getDecorView().findViewWithTag("desktop_mac").performClick();
        ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView()
            .findViewWithTag("desktop_credentials").performClick();
        Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertTrue(next.getComponent().getClassName().endsWith(".DesktopCredentialSettingsActivity"));
        Assert.assertEquals("mac",next.getStringExtra("shortcut"));
    }

    @Test public void editorKeepsDirectRouteAndSeparatesCredentials() {
        MobileRelayActivity activity = home();
        View card = activity.getWindow().getDecorView().findViewWithTag("machine_mac");
        ((android.view.ViewGroup)((android.view.ViewGroup)card).getChildAt(0)).getChildAt(2).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        View root = dialog.getWindow().getDecorView();
        android.widget.Spinner type = root.findViewWithTag("shortcut_type");
        Assert.assertEquals(1, type.getSelectedItemPosition());
        type.setSelection(2);
        EditText host = root.findViewWithTag("shortcut_host");
        host.setText("100.100.50.999");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Assert.assertNotNull(host.getError());
        Assert.assertFalse(host.getError().toString().contains("名称"));
        host.setText("100.100.50.7");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        awaitEdit();
        ConnectionShortcut direct = new ConnectionShortcutRepository(activity).selected();
        Assert.assertTrue(direct.isDirect());
        ConnectionShortcut relay = new ConnectionShortcut("mac", "Office", direct.getHost(), "user");
        Assert.assertNotEquals(DesktopCredentialScope.from(direct, DesktopCredentialType.WEBRTC, null).id(),
            DesktopCredentialScope.from(relay, DesktopCredentialType.WEBRTC, null).id());
        card = activity.getWindow().getDecorView().findViewWithTag("machine_mac");
        ((android.view.ViewGroup)((android.view.ViewGroup)card).getChildAt(0)).getChildAt(2).performClick();
        AlertDialog reopened = ShadowAlertDialog.getLatestAlertDialog();
        type = reopened.getWindow().getDecorView().findViewWithTag("shortcut_type");
        Assert.assertEquals(2, type.getSelectedItemPosition());
        reopened.dismiss();
    }

    private AlertDialog submitEditor(MobileRelayActivity activity,String name,String host,String user) {
        AlertDialog form = startEdit(activity,name,host,user);
        awaitEdit();
        return form;
    }

    private void awaitEdit() {
        // Preflight or authorization returns on main before scheduling the durable commit.
        CredentialFixture.awaitVault();
        CredentialFixture.awaitVault();
    }

    private AlertDialog startEdit(MobileRelayActivity activity,String name,String host,String user) {
        View card = activity.getWindow().getDecorView().findViewWithTag("machine_mac");
        ((android.view.ViewGroup)((android.view.ViewGroup)card).getChildAt(0)).getChildAt(2).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        View root = dialog.getWindow().getDecorView();
        ((EditText)root.findViewWithTag("shortcut_name")).setText(name);
        ((EditText)root.findViewWithTag("shortcut_host")).setText(host);
        ((EditText)root.findViewWithTag("shortcut_user")).setText(user);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        return dialog;
    }

    private boolean edit(MobileRelayActivity activity,String name,String host,String user) {
        AlertDialog dialog = submitEditor(activity,name,host,user);
        boolean saved = !dialog.isShowing();
        dialog.dismiss();
        return saved;
    }

    private final DesktopCredentialScope webScope = DesktopCredentialScope.from(machine,DesktopCredentialType.WEBRTC,null);
    private final DesktopCredentialScope macScope = DesktopCredentialScope.from(machine,DesktopCredentialType.MAC_LOGIN,
        DesktopCredentialScope.MacAuth.ARD);

    private void acceptWarning() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test public void damagedHostEditCancelOrInsecurePhoneKeepsMachineAndBothSlots() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.damage(activity,webScope);
        fixture.seed(macScope);
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        Assert.assertTrue(editor.isShowing());
        AlertDialog warning = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotSame(warning, editor);
        Assert.assertTrue(Shadows.shadowOf(warning).getMessage().toString().contains("无法撤销"));
        warning.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        editor.dismiss();
        Shadows.shadowOf(activity.getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        Assert.assertFalse(edit(activity,"Office","new","user"));
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.RECOVERY_REQUIRED,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(macScope));
    }

    @Test public void protectedAccountEditAuthenticatesThenCleansOnlyMac() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.damage(activity,macScope);
        fixture.seed(webScope);
        AlertDialog editor = submitEditor(activity,"Office","host","other");
        acceptWarning();
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        fixture.confirm();
        awaitEdit();
        Assert.assertFalse(editor.isShowing());
        Assert.assertEquals("other",new ConnectionShortcutRepository(activity).selected().getUser());
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(macScope));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(webScope));
    }

    @Test public void twoDamagedTypesRequireTwoDistinctAuthenticationsBeforeHostChange() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.damage(activity,webScope);
        fixture.damage(activity,macScope);
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        String message = Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString();
        Assert.assertTrue(message.contains("低延迟连接密码") && message.contains("Mac 登录 / 屏幕共享密码"));
        acceptWarning();
        Object first = fixture.confirmation;
        fixture.confirm();
        awaitEdit();
        Assert.assertNotSame(first,fixture.confirmation);
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        fixture.confirm();
        awaitEdit();
        Assert.assertFalse(editor.isShowing());
        Assert.assertEquals("new",new ConnectionShortcutRepository(activity).selected().getHost());
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(macScope));
    }

    @Test public void changedRecordDuringPhoneChallengeAbortsHostEdit() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.damage(activity,webScope);
        fixture.seed(macScope);
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        acceptWarning();
        fixture.damage(activity,macScope);
        fixture.confirm();
        awaitEdit();
        Assert.assertTrue(editor.isShowing());
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.RECOVERY_REQUIRED,fixture.vault.status(macScope));
    }

    @Test public void cancelledAuthenticationPreservesBothAndShortcut() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.damage(activity,webScope);
        fixture.seed(macScope);
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        acceptWarning();
        fixture.cancel();
        CredentialFixture.awaitVault();
        Assert.assertTrue(editor.isShowing());
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.RECOVERY_REQUIRED,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(macScope));
    }

    private void failShortcutPersistence(MobileRelayActivity activity) {
        ReflectionHelpers.setField(activity,"shortcutRepository",new ConnectionShortcutRepository(
            new ConnectionShortcutRepository.Storage() {
                public String get(String key,String fallback) {
                    return activity.getSharedPreferences("mobile_relay_shortcuts",0).getString(key,fallback);
                }
                public void put(String key,String value) { throw new IllegalStateException(); }
            }));
    }

    @Test public void failedCommitAfterResetKeepsMachineAndHealthyCredential() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.damage(activity,webScope);
        fixture.seed(macScope);
        failShortcutPersistence(activity);
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        acceptWarning();
        fixture.confirm();
        awaitEdit();
        Assert.assertTrue(editor.isShowing());
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(macScope));
        Assert.assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("重新输入"));
    }

    @Test public void secondSaveAfterFailedSlotRemovalStillNeedsAuthentication() {
        retryInterruptedEdit(true);
    }

    @Test public void secondSaveAfterFailedAliasDeletionStillNeedsAuthentication() {
        retryInterruptedEdit(false);
    }

    private void retryInterruptedEdit(boolean slotFailure) {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.seed(webScope);
        fixture.seed(macScope);
        fixture.failEditorResetOnce(activity,slotFailure);
        activity.getSharedPreferences("desktop_credentials",0).edit().putString("key.WEBRTC","BROKEN").commit();
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        acceptWarning();
        Object first = fixture.confirmation;
        fixture.confirm();
        awaitEdit();
        Assert.assertTrue(editor.isShowing());
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.RECOVERY_REQUIRED,fixture.vault.status(webScope));
        editor.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        awaitEdit();
        Assert.assertTrue(editor.isShowing());
        Assert.assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
        acceptWarning();
        Assert.assertNotSame(first,fixture.confirmation);
        Object second = fixture.confirmation;
        fixture.cancel();
        CredentialFixture.awaitVault();
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(macScope));
        editor.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        awaitEdit();
        acceptWarning();
        Assert.assertNotSame(second,fixture.confirmation);
        fixture.confirm();
        awaitEdit();
        Assert.assertFalse(editor.isShowing());
        Assert.assertEquals("new",new ConnectionShortcutRepository(activity).selected().getHost());
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(macScope));
    }

    @Test public void sharedResetFailureDuringEditorKeepsMachineAndHealthyCredential() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.installEditGate(activity);
        fixture.seed(webScope);
        fixture.seed(macScope);
        activity.getSharedPreferences("desktop_credentials",0).edit().putString("key.WEBRTC","BROKEN").commit();
        AlertDialog editor = submitEditor(activity,"Office","new","user");
        Assert.assertTrue(Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage()
            .toString().contains("所有机器的低延迟连接密码"));
        acceptWarning();
        // Robolectric has no AndroidKeyStore provider, so alias deletion fails.
        fixture.confirm();
        awaitEdit();
        Assert.assertTrue(editor.isShowing());
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        Assert.assertEquals(DesktopCredentialStatus.RECOVERY_REQUIRED,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(macScope));
        Assert.assertEquals("RESETTING", activity.getSharedPreferences("desktop_credentials",0).getString("key.WEBRTC",""));
        fixture.resumeAfterProviderFailure(activity,webScope);
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(macScope));
    }

    @Test public void machineEditorCleansOnlyChangedIdentitiesAfterDurableSave() {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        DesktopCredentialScope web = DesktopCredentialScope.from(machine, DesktopCredentialType.WEBRTC,null);
        DesktopCredentialScope mac = DesktopCredentialScope.from(machine, DesktopCredentialType.MAC_LOGIN,
            DesktopCredentialScope.MacAuth.ARD);
        fixture.seed(web);
        fixture.seed(mac);
        Assert.assertFalse(edit(activity,"Office","!invalid","user"));
        Assert.assertTrue(edit(activity,"Home","host","user"));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(mac));
        Assert.assertTrue(edit(activity,"Home","host","other"));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(mac));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(web));
        ConnectionShortcutRepository original = ReflectionHelpers.getField(activity,"shortcutRepository");
        failShortcutPersistence(activity);
        Assert.assertFalse(edit(activity,"Home","other","other"));
        Assert.assertEquals(DesktopCredentialStatus.VALID,fixture.vault.status(web));
        ReflectionHelpers.setField(activity,"shortcutRepository",original);
        Assert.assertTrue(edit(activity,"Home","other","other"));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(web));
    }

    @Test public void resettingPhoneKeyRequiresFreshDesktopPasswordsAndCancelsPendingFirstSave() throws Exception {
        MobileRelayActivity activity = home();
        CredentialFixture fixture = new CredentialFixture(activity);
        fixture.seed(webScope);
        fixture.seed(macScope);
        DesktopCredentialScope other = new DesktopCredentialScope("other","host","user",DesktopCredentialType.WEBRTC);
        DesktopCredentialLease[] pending =
            new DesktopCredentialLease[1];
        fixture.controller.request(other,"0123456789abcdef0123456789abcdef",
            (status, entry) -> entry.submit(new char[]{'a'},true),
            (lease,save,failure) -> pending[0] = lease);
        ReflectionHelpers.callInstanceMethod(activity,"showDeviceKeyRecoveryDialog");
        acceptWarning();
        CredentialFixture.awaitVault();
        fixture.controller.authenticationSucceeded(other,pending[0],true);
        Assert.assertEquals(DesktopCredentialStatus.NEEDS_UPDATE,fixture.vault.status(webScope));
        Assert.assertEquals(DesktopCredentialStatus.NEEDS_UPDATE,fixture.vault.status(macScope));
        Assert.assertEquals(DesktopCredentialStatus.MISSING,fixture.vault.status(other));
    }

    @Test public void closingEditorWhileWorkerBlockedDiscardsStaleSave() {
        MobileRelayActivity activity = home();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Executor io = ReflectionHelpers.getStaticField(
            DesktopCredentialController.class,"IO");
        io.execute(() -> {
            try { release.await(5,java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        });
        try {
            AlertDialog dialog = startEdit(activity,"Office","new","user");
            Assert.assertTrue(dialog.isShowing());
            Assert.assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled());
            dialog.dismiss();
        } finally { release.countDown(); }
        CredentialFixture.awaitVault();
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
    }

    @Test public void formChangeDuringWorkerRevalidationCannotPersistObsoleteTarget() throws Exception {
        MobileRelayActivity activity = home();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ReflectionHelpers.setField(activity,"shortcutRepository",new ConnectionShortcutRepository(
            new ConnectionShortcutRepository.Storage() {
                @Override public String get(String key, String fallback) {
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                        Assert.fail("machine storage read on UI thread");
                    }
                    entered.countDown();
                    try { Assert.assertTrue(release.await(5,java.util.concurrent.TimeUnit.SECONDS)); }
                    catch (InterruptedException ex) { throw new AssertionError(ex); }
                    return activity.getSharedPreferences("mobile_relay_shortcuts",0).getString(key,fallback);
                }
                @Override public void put(String key,String value) {
                    activity.getSharedPreferences("mobile_relay_shortcuts",0).edit().putString(key,value).commit();
                }
            }));
        AlertDialog dialog = startEdit(activity,"Office","new","user");
        try {
            CredentialFixture.awaitVault();
            Assert.assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            EditText input = dialog.getWindow().getDecorView().findViewWithTag("shortcut_host");
            input.setText("changed");
            Assert.assertTrue(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled());
        } finally { release.countDown(); }
        awaitEdit();
        Assert.assertTrue(dialog.isShowing());
        Assert.assertEquals(machine,new ConnectionShortcutRepository(activity).selected());
        dialog.dismiss();
    }
}
