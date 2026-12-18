package com.termux.app.mobile.runtime;

import org.json.JSONObject;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.CheckBox;
import android.view.WindowManager;
import com.termux.app.mobile.desktop.credential.*;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import android.widget.EditText;
import android.widget.TextView;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowAlertDialog;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.util.ReflectionHelpers;
import java.time.Duration;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class DesktopActivityTest {
    @Test public void passwordComesBeforeAnySshOrMacResponse() {
        Context context=RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","tester"));
        for(boolean control:new boolean[]{false,true}) {
            Intent intent=new Intent(context,DesktopActivity.class)
                .putExtra("shortcut","office").putExtra("control",control);
            org.robolectric.android.controller.ActivityController<DesktopActivity> activity=
                Robolectric.buildActivity(DesktopActivity.class,intent).setup();
            CredentialFixture.awaitVault();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            EditText field=dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
            assertNotNull(field);
            assertFalse(field.isSaveEnabled());
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO,field.getImportantForAutofill());
            assertTrue((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
            CheckBox save=dialog.getWindow().getDecorView().findViewWithTag("desktop_save");
            assertNotNull(save);
            assertFalse(save.isChecked());
            assertEquals(0,field.length());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(dialog.isShowing());
            assertNotNull(field.getError());
            dialog.cancel();
            activity.pause().stop().destroy();
        }
    }

    private static final DesktopCredentialScope WEB = new DesktopCredentialScope(
        "office", "host", "tester", DesktopCredentialType.WEBRTC);

    @Test public void staleDesktopStartsWithUpdateOnAndCancellingClearsTheField() {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","tester"));
        CredentialFixture fixture = new CredentialFixture(Robolectric.setupActivity(android.app.Activity.class));
        fixture.seed(WEB);
        assertTrue(fixture.vault.markRejected(WEB));
        try (ActivityController<DesktopActivity> owner = Robolectric.buildActivity(DesktopActivity.class,
                new Intent(context, DesktopActivity.class).putExtra("shortcut","office")).setup()) {
            CredentialFixture.awaitVault();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox save = dialog.getWindow().getDecorView().findViewWithTag("desktop_save");
            assertNotNull(save);
            assertTrue(save.isChecked());
            EditText field = dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
            assertEquals(0, field.length());
            field.setText("test-value");
            dialog.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0, field.length());
            assertEquals(NEEDS_UPDATE, fixture.vault.status(WEB));
        }
    }

    @Test public void finishDropsPasswordEditorWithoutWaitingForDestroy() {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","tester"));
        try (ActivityController<DesktopActivity> owner = Robolectric.buildActivity(DesktopActivity.class,
                new Intent(context, DesktopActivity.class).putExtra("shortcut","office")).setup()) {
            CredentialFixture.awaitVault();
            DesktopCredentialPrompt prompt = ReflectionHelpers.getField(owner.get(), "prompt");
            EditText input = ReflectionHelpers.getField(prompt, "input");
            input.append("sample");
            android.text.Editable previous = input.getText();
            owner.get().finish();
            assertTrue(previous != input.getText());
            assertTrue(ReflectionHelpers.getField(prompt, "input") == null);
            assertTrue(ReflectionHelpers.getField(prompt, "dialog") == null);
            assertEquals(0, input.length());
        }
    }

    private static CredentialFixture beforeProof(DesktopActivity activity, boolean saved) {
        DesktopCredentialController previous = ReflectionHelpers.getField(activity,"credentials");
        previous.close();
        CredentialFixture fixture = new CredentialFixture(activity);
        if (saved) fixture.seed(WEB);
        ReflectionHelpers.setField(activity,"credentials",fixture.controller);
        fixture.controller.request(WEB, "0123456789abcdef0123456789abcdef",
            (update, entry) -> entry.submit(new char[]{'x'}, true), (lease, save, failure) -> {
                assertNull(failure);
                ReflectionHelpers.setField(activity,"password",lease);
                ReflectionHelpers.setField(activity,"saveRequested",save);
            });
        return fixture;
    }

    private static CredentialFixture afterProof(DesktopActivity activity, boolean saved) throws Exception {
        CredentialFixture fixture = beforeProof(activity, saved);
        ProofPipe pipe = new ProofPipe();
        pipe.release.countDown();
        write(activity, pipe);
        awaitWrite(activity);
        return fixture;
    }

    private static final class ProofPipe extends Process {
        final CountDownLatch flushing = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        boolean failWrite, failFlush;
        @Override public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override public void write(int data) throws IOException {
                    if (failWrite) throw new IOException();
                }
                @Override public void flush() throws IOException {
                    flushing.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS) || failFlush) throw new IOException();
                    } catch (InterruptedException cancelled) {
                        throw new IOException();
                    }
                }
            };
        }
        @Override public void destroy() { release.countDown(); }
        @Override public InputStream getInputStream() { throw new AssertionError(); }
        @Override public InputStream getErrorStream() { throw new AssertionError(); }
        @Override public int waitFor() { throw new AssertionError(); }
        @Override public int exitValue() { throw new AssertionError(); }
    }

    private static void write(DesktopActivity activity, ProofPipe pipe) {
        ReflectionHelpers.setField(activity, "ssh", pipe);
        ReflectionHelpers.callInstanceMethod(activity, "writeSignal",
            ReflectionHelpers.ClassParameter.from(String.class, "synthetic-proof"));
    }

    private static void awaitWrite(DesktopActivity activity) throws Exception {
        ExecutorService worker = ReflectionHelpers.getField(activity, "signals");
        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static void queueResult(DesktopActivity activity, boolean reject) throws Exception {
        // Force the SSH reader to return before the main looper processes this result.
        FutureTask<Boolean> record = new FutureTask<>(() -> activity.handleMacLine(
            reject ? "VG-ERROR 1 PASSWORD_REJECTED" : "VG-STATUS 1 AUTHENTICATED", false));
        new Thread(record).start();
        record.get(5, TimeUnit.SECONDS);
    }

    @Test public void earlyAndBlockedResultsDoNotBecomeEligibleWhenUiRunsAfterFlush() throws Exception {
        for (boolean reject : new boolean[]{false, true}) {
            for (boolean blocked : new boolean[]{false, true}) {
                try (ActivityController<DesktopActivity> owner = openDesktop(false)) {
                    DesktopActivity activity = owner.get();
                    CredentialFixture fixture = beforeProof(activity, reject);
                    ProofPipe pipe = new ProofPipe();
                    if (blocked) {
                        write(activity, pipe);
                        assertTrue(pipe.flushing.await(5, TimeUnit.SECONDS));
                    }
                    queueResult(activity, reject);
                    if (!blocked) write(activity, pipe);
                    pipe.release.countDown();
                    awaitWrite(activity);
                    shadowOf(Looper.getMainLooper()).idle();
                    assertEquals(reject ? VALID : MISSING, fixture.vault.status(WEB));
                    fixture.vault.delete(WEB);
                }
            }
        }
    }

    @Test public void failedProofWritesAndFlushesNeverAuthorizeAResult() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            for (boolean flush : new boolean[]{false,true}) {
                try (ActivityController<DesktopActivity> owner = openDesktop(false)) {
                    DesktopActivity activity = owner.get();
                    CredentialFixture fixture = beforeProof(activity, reject);
                    ProofPipe pipe = new ProofPipe();
                    pipe.failWrite = !flush;
                    pipe.failFlush = flush;
                    pipe.release.countDown();
                    write(activity, pipe);
                    awaitWrite(activity);
                    macLine(activity, reject ? "VG-ERROR 1 PASSWORD_REJECTED" : "VG-STATUS 1 AUTHENTICATED");
                    assertEquals(reject ? VALID : MISSING, fixture.vault.status(WEB));
                    fixture.vault.delete(WEB);
                }
            }
        }
    }

    @Test public void queuedResultCannotApplyToAnotherCredentialGeneration() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            try (ActivityController<DesktopActivity> owner = openDesktop(false)) {
                DesktopActivity activity = owner.get();
                afterProof(activity, reject);
                queueResult(activity, reject);
                CredentialFixture current = afterProof(activity, reject);
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(reject ? VALID : MISSING, current.vault.status(WEB));
                current.vault.delete(WEB);
            }
        }
    }

    @Test public void onlyTypedRejectionAfterProofStalesTheSavedCredential() throws Exception {
        for (String value : new String[]{"SSH_UNAVAILABLE","HOST_KEY_REJECTED","DEVICE_PROOF_REJECTED",
                "KEYCHAIN_LOCKED","POWER_WAKE_FAILED","SYSTEM_ASLEEP","SCREEN_PERMISSION_REVOKED",
                "CAPTURE_START_FAILED","ICE_DIRECT_FAILED","PASSWORD_REJECTED","legacy","timeout"}) {
            try (ActivityController<DesktopActivity> owner = openDesktop(false)) {
                DesktopActivity activity = owner.get();
                CredentialFixture fixture = afterProof(activity, true);
                DesktopCredentialLease lease = ReflectionHelpers.getField(activity,"password");
                macLine(activity,"VG-SSH");
                if (value.equals("timeout")) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(130));
                else macLine(activity,value.equals("legacy") ? "ERROR proof" : "VG-ERROR 1 " + value);
                assertEquals(value.equals("PASSWORD_REJECTED") ? NEEDS_UPDATE : VALID, fixture.vault.status(WEB));
                assertThrows(IllegalStateException.class, lease::copy);
                assertTrue(fixture.vault.delete(WEB));
            }
        }
    }

    @Test public void legacyOfferDiscardsPasswordEvenWithoutTypedResult() throws Exception {
        try (ActivityController<DesktopActivity> owner = openDesktop(false)) {
            DesktopActivity activity = owner.get();
            CredentialFixture fixture = afterProof(activity, false);
            DesktopCredentialLease lease = ReflectionHelpers.getField(activity,"password");
            macLine(activity, "VG1 " + offer(false));
            assertThrows(IllegalStateException.class, lease::copy);
            assertEquals(MISSING, fixture.vault.status(WEB));
        }
    }

    @Test public void onlyTypedAuthenticationCommitsOptedInDesktopPassword() throws Exception {
        try (ActivityController<DesktopActivity> owner = openDesktop(false)) {
            DesktopActivity activity = owner.get();
            CredentialFixture fixture = afterProof(activity, false);
            macLine(activity, "VG-SSH");
            macLine(activity, "VG-VERIFIED");
            assertEquals(MISSING, fixture.vault.status(WEB));
            macLine(activity, "VG-STATUS 1 AUTHENTICATED");
            assertEquals(VALID, fixture.vault.status(WEB));
            macLine(activity,"VG-ERROR 1 PASSWORD_REJECTED");
            assertEquals(VALID, fixture.vault.status(WEB));
        }
    }

    private String offer(boolean control) throws Exception {
        return new JSONObject().put("control",control).put("offer",new JSONObject()
            .put("type","offer").put("sdp","</script><script>unexpected()</script>")).toString();
    }
    @Test public void pageKeepsRemoteDataOutOfExecutableMarkup() throws Exception {
        DesktopActivity activity = Robolectric.buildActivity(DesktopActivity.class).create().get();
        String page = activity.buildPage(offer(false),false);
        assertFalse(page.contains("unexpected()"));
        assertFalse(page.contains("__CONFIG__"));
        assertTrue(page.contains("RTCPeerConnection"));
    }
    @Test(expected=java.io.IOException.class)
    public void rejectsControlWhenOnlyViewing() throws Exception {
        DesktopActivity activity = Robolectric.buildActivity(DesktopActivity.class).create().get();
        activity.buildPage(offer(true),false);
    }

    @Test public void macStatusesUpdateOnlyTheSixConnectionRows() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            assertTrue(labels(activity).contains("正在连接   1 / 6"));
            macLine(activity, "VG-SSH");
            assertTrue(labels(activity).contains("正在连接   2 / 6"));
            macLine(activity, "VG-STATUS 1 AUTHENTICATED");
            assertTrue(labels(activity).contains("正在连接   2 / 6"));
            assertEquals(2, labels(activity).stream().filter("✓"::equals).count());
            macLine(activity, "VG-STATUS 1 DEVICE_ENROLLED");
            assertTrue(labels(activity).contains("此手机已获授权"));
            assertTrue(labels(activity).contains("正在连接   2 / 6"));
            macLine(activity, "VG-STATUS 1 POWER_WAKING");
            assertTrue(labels(activity).contains("正在连接   3 / 6"));
            macLine(activity, "VG-STATUS 1 CAPTURE_STARTING");
            assertTrue(labels(activity).contains("正在连接   4 / 6"));
            macLine(activity, "VG-STATUS 1 MEDIA_CONNECTING");
            assertTrue(labels(activity).contains("正在连接   5 / 6"));
        }
    }

    @Test public void lockedSessionOffersVncWithCurrentTargetAndMode() throws Exception {
        assertVncRecovery("USER_SESSION_LOCKED", "使用 VNC 登录 Mac", true);
    }

    @Test public void directIceFailureOffersCompatibleConnection() throws Exception {
        assertVncRecovery("ICE_DIRECT_FAILED", "改用兼容连接", false);
    }

    private static void assertVncRecovery(String failure, String action, boolean control) throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(control)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-ERROR 1 " + failure);
            assertEquals(List.of("复制诊断", action), buttons(activity));
            assertNull(shadowOf(activity).getNextStartedActivity());
            textViews(activity).stream().filter(view -> view instanceof Button && action.contentEquals(view.getText()))
                .findFirst().get().performClick();
            Intent vnc = shadowOf(activity).getNextStartedActivity();
            assertNotNull(vnc);
            assertEquals(VncActivity.class.getName(), vnc.getComponent().getClassName());
            assertEquals("office", vnc.getStringExtra("shortcut"));
            assertEquals(control, vnc.getBooleanExtra("control", !control));
            assertEquals(2, vnc.getExtras().size());
        }
    }

    @Test public void keychainFailureAsksForMacAuthorizationWithoutPasswordRetry() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-ERROR 1 KEYCHAIN_LOCKED");
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("授权读取连接密码")));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("授权读取已信任手机")));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("授权保存已信任手机")));
            assertEquals(List.of("复制诊断"), buttons(activity));
        }
    }

    @Test public void passwordFailureOffersOnlyPasswordReentry() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-ERROR 1 PASSWORD_REJECTED");
            assertEquals(List.of("复制诊断", "重新输入连接密码"), buttons(activity));
            assertFalse(labels(activity).stream().anyMatch(text -> text.contains("钥匙串")));
        }
    }

    @Test public void unknownProtocolVersionAsksToUpdateBothClients() throws Exception {
        assertUpdateRequired("VG-STATUS 2 AUTHENTICATED");
        assertUpdateRequired("VG-ERROR 2 FUTURE_FAILURE");
    }

    @Test public void unknownCodeAsksToUpdateBothClients() throws Exception {
        assertUpdateRequired("VG-STATUS 1 FUTURE_STAGE");
        assertUpdateRequired("VG-ERROR 1 FUTURE_FAILURE");
    }

    @Test public void bridgeSignalAsksToUpdateBothClients() throws Exception {
        assertUpdateRequired("VG-UPDATE-REQUIRED");
    }

    @Test public void malformedStatusCannotBeMistakenForAnSshError() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            assertFalse(activity.handleMacLine("VG-ERROR 1 INVALID extra", false));
            assertFalse(activity.handleMacLine("VG-STATUS 2 Host key verification failed", false));
            assertFalse(activity.handleMacLine("VG-UPDATE-REQUIRED Permission denied (", false));
            assertEquals(List.of("取消连接"), buttons(activity));
        }
    }

    private static void assertUpdateRequired(String line) throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            assertTrue(activity.handleMacLine(line, false));
            assertTrue(labels(activity).contains("请更新手机和 Mac 客户端"));
            assertFalse(labels(activity).stream().anyMatch(text -> text.contains("FUTURE")));
            assertEquals(List.of("复制诊断"), buttons(activity));
        }
    }

    @Test public void expiredChallengeOffersReconnectWithoutBlamingDeviceKeys() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            assertTrue(activity.handleMacLine("ERROR expired", false));
            assertTrue(labels(activity).contains("RD-2-TIMEOUT"));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("请求已过期")));
            assertEquals(List.of("复制诊断", "重新连接"), buttons(activity));
        }
    }

    @Test public void legacyErrorsKeepTheirOwnRemediationAndCodes() throws Exception {
        String[][] legacyErrors = {
            {"unset", "设置桌面连接密码", "RD-1-UNSET"},
            {"locked", "一分钟后重试", "RD-1-LIMIT"},
            {"accessibility", "辅助功能权限", "RD-1-INPUT"},
            {"control-disabled", "允许手机申请控制", "RD-1-CONTROL"},
        };
        for (String[] legacy : legacyErrors) {
            try (ActivityController<DesktopActivity> controller = openDesktop(true)) {
                DesktopActivity activity = controller.get();
                macLine(activity, "ERROR " + legacy[0]);
                List<String> text = labels(activity);
                assertTrue(text.stream().anyMatch(label -> label.contains(legacy[1])));
                assertTrue(text.contains(legacy[2]));
            }
        }
    }

    @Test public void legacyWaitStillShowsKeychainPreparationHint() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-WAIT");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
            assertTrue(labels(activity).contains("正在连接   2 / 6"));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("钥匙串授权提示")));
        }
    }

    @Test public void typedAuthenticationTimeoutPointsToMacAuthorization() throws Exception {
        assertPostAuthenticationTimeout("VG-STATUS 1 AUTHENTICATED");
    }

    @Test public void legacyVerificationTimeoutPointsToMacAuthorization() throws Exception {
        assertPostAuthenticationTimeout("VG-VERIFIED");
    }

    @Test public void enrolledDeviceTimeoutOnlyMentionsCapturePreparation() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            macLine(activity, "VG-STATUS 1 AUTHENTICATED");
            macLine(activity, "VG-STATUS 1 DEVICE_ENROLLED");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(130));
            assertTrue(labels(activity).contains("RD-2-TIMEOUT"));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("屏幕采集准备超时")));
            assertFalse(labels(activity).stream().anyMatch(text -> text.contains("设备授权")));
        }
    }

    private static void assertPostAuthenticationTimeout(String record) throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            afterProof(activity, false);
            macLine(activity, record);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(130));

            List<String> text = labels(activity);
            assertFalse(text.toString(), text.contains("等待 Mac 完成验证超时，请重试。"));
            assertTrue(text.toString(), text.contains("等待 Mac 完成设备授权和屏幕采集准备超时，请检查 Mac 后重试。"));
        }
    }

    @Test public void legacyVerifiedAndOfferStillStartViewerAfterProof() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            // Represent the proof already sent by the SSH handshake, without opening a live session.
            afterProof(activity, false);
            ReflectionHelpers.setField(activity, "pairingCode", "123456");
            macLine(activity, "VG-VERIFIED");
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("配对码 123456")));
            macLine(activity, "VG1 " + offer(false));
            assertTrue(labels(activity).contains("正在连接   5 / 6"));
            assertEquals(2, labels(activity).stream().filter("未报告"::equals).count());
            WebView viewer = ReflectionHelpers.getField(activity, "viewer");
            assertEquals("https://desktop.invalid/", viewer.getUrl());
        }
    }

    @Test public void legacyOfferCannotStartViewerBeforeProof() throws Exception {
        try (ActivityController<DesktopActivity> controller = openDesktop(false)) {
            DesktopActivity activity = controller.get();
            assertTrue(activity.handleMacLine("VG1 " + offer(false), false));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("安装支持连接密码的版本")));
            assertNull(ReflectionHelpers.getField(activity, "viewer"));
        }
    }

    private static ActivityController<DesktopActivity> openDesktop(boolean control) {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office", "Office", "host", "tester"));
        Intent intent = new Intent(context, DesktopActivity.class)
            .putExtra("shortcut", "office").putExtra("control", control);
        ActivityController<DesktopActivity> controller = Robolectric.buildActivity(DesktopActivity.class, intent).setup();
        CredentialFixture.awaitVault();
        ShadowAlertDialog.getLatestAlertDialog().dismiss();
        return controller;
    }

    private static void macLine(DesktopActivity activity, String line) throws Exception {
        activity.handleMacLine(line, activity.getIntent().getBooleanExtra("control", false));
    }

    private static List<String> labels(DesktopActivity activity) {
        return textViews(activity).stream().map(view -> view.getText().toString()).collect(java.util.stream.Collectors.toList());
    }

    private static List<String> buttons(DesktopActivity activity) {
        return textViews(activity).stream().filter(view -> view instanceof Button)
            .map(view -> view.getText().toString()).collect(java.util.stream.Collectors.toList());
    }

    private static List<TextView> textViews(DesktopActivity activity) {
        List<TextView> result = new ArrayList<>();
        collectTextViews(activity.getWindow().getDecorView(), result);
        return result;
    }

    private static void collectTextViews(View view, List<TextView> result) {
        if (view instanceof TextView) result.add((TextView) view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectTextViews(group.getChildAt(i), result);
        }
    }
}
