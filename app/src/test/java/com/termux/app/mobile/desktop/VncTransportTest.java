package com.termux.app.mobile.desktop;

import org.junit.Test;
import org.junit.After;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.fakes.RoboWebMessagePort;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.webkit.WebMessage;
import android.widget.CheckBox;
import android.widget.EditText;

import com.termux.app.mobile.desktop.credential.*;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static org.robolectric.Shadows.shadowOf;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=android.app.Application.class)
public class VncTransportTest {
    @Test public void onlyApkAssetsAreServed() {
        assertEquals("vnc/index.html",VncTransport.assetPath("https://vnc.invalid/"));
        assertEquals("vnc/novnc/core/rfb.js",VncTransport.assetPath("https://vnc.invalid/novnc/core/rfb.js"));
        for(String url:new String[]{"https://vnc.invalid.evil/a.js","https://vnc.invalid/../bad.js",
            "https://vnc.invalid/%2e%2e/a.js","file:///a.js","https://vnc.invalid/foo.json","https://example.org/"})
            assertNull(VncTransport.assetPath(url));
    }

    @Test public void tunnelIsBoundToTargetLoopbackWithoutServerExecution() {
        ProcessBuilder builder=VncTransport.command(new File("/tmp/machine.conf"));
        List<String> args=builder.command();
        assertEquals("127.0.0.1:5900",args.get(args.indexOf("-W")+1));
        assertEquals("target",args.get(args.size()-1));
        assertTrue(args.contains("StrictHostKeyChecking=yes"));
        assertTrue(args.contains("BatchMode=yes"));
        assertFalse(builder.redirectErrorStream());
    }

    @Test public void diagnosticsDistinguishSshAndScreenSharing() {
        assertEquals(DesktopSshDiagnostic.POLICY,DesktopSshDiagnostic.classify("open failed: administratively prohibited"));
        assertEquals(DesktopSshDiagnostic.SERVICE,DesktopSshDiagnostic.classify("connect failed: Connection refused"));
        assertEquals(DesktopSshDiagnostic.KEY,DesktopSshDiagnostic.classify("Permission denied (publickey)"));
        assertEquals(DesktopSshDiagnostic.HOST,DesktopSshDiagnostic.classify("Host key verification failed."));
        assertNull(DesktopSshDiagnostic.classify("unrecognized diagnostic"));
    }

    private static final ConnectionShortcut MACHINE = new ConnectionShortcut("office","Office","host","tester");
    private static final DesktopCredentialScope ARD = DesktopCredentialScope.from(
        MACHINE, DesktopCredentialType.MAC_LOGIN, DesktopCredentialScope.MacAuth.ARD);
    private static final DesktopCredentialScope VNC = DesktopCredentialScope.from(
        MACHINE, DesktopCredentialType.MAC_LOGIN, DesktopCredentialScope.MacAuth.VNC);

    private ActivityController<RemoteDesktopActivity> owner;
    private VncTransport transport;
    private Object session;
    private android.webkit.WebMessagePort.WebMessageCallback callback;
    private CredentialFixture fixture;
    private RoboWebMessagePort[] ports;

    private void open() { open(false); }

    private void open(boolean control) {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(MACHINE);
        owner = Robolectric.buildActivity(RemoteDesktopActivity.class,
            RemoteDesktopActivity.intent(context, MACHINE.getId(), control, DesktopRoutePlanner.Route.VNC)).setup();
        session = ReflectionHelpers.getField(owner.get(), "current");
        transport = ReflectionHelpers.getField(owner.get(), "transport");
        VncTransport activity = transport;
        fixture = new CredentialFixture(owner.get());
        ReflectionHelpers.setField(session, "credentials", fixture.controller);
        WebView view = ReflectionHelpers.getField(activity, "viewer");
        view.getWebViewClient().onPageFinished(view, VncTransport.ORIGIN);
        ports = shadowOf(view).getCreatedPorts().get(0);
        callback = ports[0].getWebMessageCallback();
        ReflectionHelpers.setField(activity, "started", true);
    }

    @After public void close() {
        if (owner != null) owner.close();
    }

    private void send(String message) {
        callback.onMessage(ports[0], new WebMessage(message));
    }

    private String attempt() {
        String frame = ports[1].getReceivedMessages().get(0);
        assertTrue(frame.startsWith("credential:"));
        String id = frame.split(":",4)[2];
        assertTrue(id.matches("[0-9a-f]{32}"));
        return id;
    }

    private void response() {
        send("auth-response:" + attempt() + ":AQIDBA==");
    }

    private void flushResponse() {
        response();
        try { transport.writeNext(new ByteArrayOutputStream()); }
        catch (Exception unexpected) { throw new AssertionError(unexpected); }
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue(ports[1].getReceivedMessages().contains("auth-sent:" + attempt()));
    }

    private View prompt() {
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertTrue((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return dialog.getWindow().getDecorView();
    }

    private void submit() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    }

    @Test public void insecurePhoneCanConnectOnceWithoutTouchingRecoveryRecord() {
        open();
        fixture.seed(ARD);
        android.content.SharedPreferences prefs = owner.get().getSharedPreferences("desktop_credentials",0);
        for (String name : prefs.getAll().keySet()) {
            if (prefs.getString(name,"").startsWith(ARD.id())) prefs.edit().putString(name,"broken").commit();
        }
        assertEquals(RECOVERY_REQUIRED,fixture.vault.status(ARD));
        shadowOf(owner.get().getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        send("credential-request:ARD");
        View form = prompt();
        assertFalse(form.findViewWithTag("desktop_save").isEnabled());
        ((EditText)form.findViewWithTag("desktop_password")).setText("once");
        submit();
        assertNull(fixture.confirmation);
        flushResponse();
        send("credential-accepted:" + attempt());
        assertEquals(RECOVERY_REQUIRED,fixture.vault.status(ARD));
    }

    @Test public void insecurePhoneWithSavedMacCredentialStillSupportsOneTimeUse() {
        open();
        fixture.seed(ARD);
        shadowOf(owner.get().getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        send("credential-request:ARD");
        View form = prompt();
        CheckBox save = form.findViewWithTag("desktop_save");
        assertFalse(save.isEnabled());
        assertFalse(save.isChecked());
        assertFalse(shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString().contains("新密码"));
        ((EditText)form.findViewWithTag("desktop_password")).setText("once");
        submit();
        assertNull(fixture.confirmation);
        assertEquals(1,ports[1].getReceivedMessages().size());
        flushResponse();
        send("credential-rejected:" + attempt());
        assertEquals(VALID,fixture.vault.status(ARD));
    }

    @Test public void explicitUpdatePromptsEvenForValidAndRejectDoesNotStaleOriginal() {
        open();
        fixture.seed(ARD);
        owner.get().getIntent().putExtra("updateCredential",true).putExtra("credentialAuth","ARD");
        send("credential-request:ARD");
        View form = prompt();
        assertTrue(((CheckBox)form.findViewWithTag("desktop_save")).isChecked());
        ((EditText)form.findViewWithTag("desktop_password")).setText("new");
        submit();
        fixture.confirm();
        flushResponse();
        send("credential-rejected:" + attempt());
        assertEquals(VALID,fixture.vault.status(ARD));
    }

    @Test public void authSwitchDuringUpdateIsOneTimeOnly() {
        open();
        fixture.seed(ARD);
        owner.get().getIntent().putExtra("updateCredential",true).putExtra("credentialAuth","ARD");
        send("credential-request:VNC");
        View form = prompt();
        assertFalse(form.findViewWithTag("desktop_save").isEnabled());
        ((EditText)form.findViewWithTag("desktop_password")).setText("new");
        submit();
        flushResponse();
        send("credential-accepted:" + attempt());
        assertEquals(VALID,fixture.vault.status(ARD));
        assertEquals(MISSING,fixture.vault.status(VNC));
    }

    @Test public void savedArdRequiresPhoneConfirmationBeforeTheOnlyPortTransfer() {
        open();
        fixture.seed(ARD);
        send("credential-request:ARD");
        assertTrue(ports[1].getReceivedMessages().isEmpty());
        fixture.confirm();
        assertEquals(1, ports[1].getReceivedMessages().size());
        assertTrue(ports[1].getReceivedMessages().get(0).startsWith("credential:ARD:" + attempt() + ":tester\n"));
        send("credential-request:VNC");
        assertEquals(1, ports[1].getReceivedMessages().size());
        flushResponse();
        send("credential-rejected:" + attempt());
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
        assertEquals(MISSING, fixture.vault.status(VNC));
        send("credential-accepted:" + attempt());
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void immediateServerCloseWaitsForTheFinalQueuedSecurityResult() {
        open();
        fixture.seed(VNC);
        send("credential-request:VNC");
        fixture.confirm();
        flushResponse();
        java.util.concurrent.Semaphore window = ReflectionHelpers.getField(transport, "window");
        window.acquireUninterruptibly();
        ReflectionHelpers.callInstanceMethod(transport, "error",
            ReflectionHelpers.ClassParameter.from(String.class, "CLOSED"));
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(VALID, fixture.vault.status(VNC));
        // The WebView runs independently. Its last chunk may be decoded after SSH EOF.
        send("credential-rejected:" + attempt());
        send("ack");
        assertEquals(NEEDS_UPDATE, fixture.vault.status(VNC));
        assertTrue((boolean)ReflectionHelpers.getField(transport, "closed"));
    }

    @Test public void disconnectDoesNotStaleAnIndependentPassword() {
        open();
        fixture.seed(VNC);
        send("credential-request:VNC");
        fixture.confirm();
        assertTrue(ports[1].getReceivedMessages().get(0).startsWith("credential:VNC:"));
        flushResponse();
        send("stop");
        send("credential-rejected:" + attempt());
        assertEquals(VALID, fixture.vault.status(VNC));
    }

    @Test public void anotherMacAccountCanOnlyConnectOnceAndNeverUpdatesTheConfiguredAccount() {
        open();
        fixture.seed(ARD);
        fixture.vault.markRejected(ARD);
        send("credential-request:ARD");
        View form = prompt();
        EditText user = form.findViewWithTag("desktop_user");
        EditText password = form.findViewWithTag("desktop_password");
        CheckBox save = form.findViewWithTag("desktop_save");
        assertTrue("tester".contentEquals(user.getText()));
        assertTrue(save.isChecked());
        assertFalse(password.isSaveEnabled());
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO,password.getImportantForAutofill());
        user.setText("other");
        assertFalse(save.isEnabled());
        assertFalse(save.isChecked());
        password.setText("sample");
        submit();
        assertEquals(0,password.length());
        assertNull(fixture.confirmation);
        assertTrue(ports[1].getReceivedMessages().get(0).startsWith("credential:ARD:" + attempt() + ":other\n"));
        flushResponse();
        send("credential-accepted:" + attempt());
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void independentPasswordIsValidatedAndOnlySavedAfterAcceptance() {
        open();
        fixture.seed(ARD);
        send("credential-request:VNC");
        View form = prompt();
        assertNull(form.findViewWithTag("desktop_user"));
        EditText password = form.findViewWithTag("desktop_password");
        CheckBox save = form.findViewWithTag("desktop_save");
        assertFalse(save.isChecked());
        save.setChecked(true);
        password.setText("123456789");
        submit();
        assertNotNull(password.getError());
        password.setText("sample");
        submit();
        fixture.confirm();
        assertEquals(MISSING, fixture.vault.status(VNC));
        assertEquals(VALID, fixture.vault.status(ARD));
        flushResponse();
        send("credential-accepted:" + attempt());
        assertEquals(VALID, fixture.vault.status(VNC));
        assertEquals(MISSING, fixture.vault.status(ARD));
    }

    private void enterManual() {
        send("credential-request:ARD");
        View form = prompt();
        ((CheckBox)form.findViewWithTag("desktop_save")).setChecked(true);
        ((EditText)form.findViewWithTag("desktop_password")).setText("sample");
        submit();
    }

    @Test public void backgroundRevokesManualLeaseAndLateAcceptanceCannotReplace() {
        open();
        fixture.seed(ARD);
        fixture.vault.markRejected(ARD);
        enterManual();
        fixture.confirm();
        flushResponse();
        DesktopCredentialLease lease = ReflectionHelpers.getField(transport, "password");
        char[] owned = ReflectionHelpers.getField(lease, "password");
        owner.pause();
        assertTrue(java.util.Arrays.equals(owned, new char[owned.length]));
        assertThrows(IllegalStateException.class, lease::copy);
        owner.resume();
        send("credential-accepted:" + attempt());
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void systemCredentialActivityCanReturnToManualSaveBeforeSubmission() {
        open();
        fixture.legacy = true;
        enterManual();
        int code = shadowOf(owner.get()).getNextStartedActivityForResult().requestCode;
        owner.pause().stop();
        fixture.host.onActivityResult(code, android.app.Activity.RESULT_OK, null);
        assertTrue(ports[1].getReceivedMessages().isEmpty());
        owner.restart().start().resume();
        assertEquals(1, ports[1].getReceivedMessages().size());
        flushResponse();
        send("credential-accepted:" + attempt());
        assertEquals(VALID, fixture.vault.status(ARD));
    }

    @Test public void noUndoOrDialogReferencesAfterSubmitCancelDismissOrTransportStop() {
        for (String exit : new String[]{"submit","cancel","dismiss","stop","pause","finish"}) {
            open();
            send("credential-request:ARD");
            View form = prompt();
            DesktopCredentialPrompt prompt = ReflectionHelpers.getField(session, "prompt");
            EditText password = form.findViewWithTag("desktop_password");
            password.append("sample");
            android.text.Editable previous = password.getText();
            switch (exit) {
                case "submit": submit(); break;
                case "cancel": ShadowAlertDialog.getLatestAlertDialog().cancel(); break;
                case "dismiss": ShadowAlertDialog.getLatestAlertDialog().dismiss(); break;
                case "pause": owner.pause(); break;
                case "finish": owner.get().finish(); break;
                default: send("stop");
            }
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(previous != password.getText());
            password.onTextContextMenuItem(android.R.id.undo);
            assertEquals(0, password.length());
            for (String field : new String[]{"input","account","dialog"}) {
                assertTrue(ReflectionHelpers.getField(prompt, field) == null);
            }
            owner.close();
            owner = null;
        }
    }

    @Test public void cancelledUnlockPreservesRecordAndNeverSendsPassword() {
        open();
        fixture.seed(ARD);
        send("credential-request:ARD");
        fixture.cancel();
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(VALID, fixture.vault.status(ARD));
        assertEquals(1, ports[1].getReceivedMessages().size());
        assertTrue("error:CANCELLED".equals(ports[1].getReceivedMessages().get(0)));
    }

    @Test public void diagnosticsOnlyAllowKnownCodesAndNoCredentialsReachStorageOrLogs() {
        open();
        Context context = owner.get();
        android.content.ClipboardManager clipboard = context.getSystemService(android.content.ClipboardManager.class);
        send("credential-request:VNC");
        String marker = "SENTINEL";
        EditText password = prompt().findViewWithTag("desktop_password");
        password.setText(marker);
        submit();
        flushResponse();
        send("credential-rejected:" + attempt());
        send("stop");
        send("copy:VNC-4-" + marker);
        assertFalse(clipboard.hasPrimaryClip());
        send("copy:VNC-4-AUTH");
        assertTrue(clipboard.hasPrimaryClip());
        assertFalse(clipboard.getPrimaryClip().getItemAt(0).getText().toString().contains(marker));
        assertFalse(owner.get().getIntent().toUri(0).contains(marker));
        assertTrue(context.getSharedPreferences("desktop_credentials", Context.MODE_PRIVATE).getAll().isEmpty());
        assertFalse(org.robolectric.shadows.ShadowLog.getLogs().stream()
            .anyMatch(log -> log.msg != null && log.msg.contains(marker)));
        WebView view = ReflectionHelpers.getField(transport, "viewer");
        assertFalse(view.getSettings().getDomStorageEnabled());
        assertFalse(view.isSaveEnabled());
        assertFalse(view.getUrl().contains(marker));
    }

    @Test public void teardownClearsInputAndRevokesThePort() {
        open();
        shadowOf(owner.get().getSystemService(android.app.KeyguardManager.class)).setIsDeviceSecure(false);
        send("credential-request:VNC");
        View form = prompt();
        CheckBox save = form.findViewWithTag("desktop_save");
        assertFalse(save.isEnabled());
        EditText password = form.findViewWithTag("desktop_password");
        password.setText("sample");
        owner.close();
        owner = null;
        assertEquals(0,password.length());
        assertTrue(ports[0].isClosed());
    }

    @Test public void resultAfterPageTransferAloneCannotRejectEitherPassword() {
        for (DesktopCredentialScope target : new DesktopCredentialScope[]{ARD, VNC}) {
            open();
            fixture.seed(target);
            send(target == ARD ? "credential-request:ARD" : "credential-request:VNC");
            fixture.confirm();
            send("credential-rejected");
            assertEquals(VALID,fixture.vault.status(target));
            owner.close();
            owner = null;
        }
    }

    private void begin(DesktopCredentialScope target) {
        open();
        fixture.seed(target);
        send(target == ARD ? "credential-request:ARD" : "credential-request:VNC");
        fixture.confirm();
    }

    private static final class ProofOutput extends OutputStream {
        final CountDownLatch blocked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final boolean blockFlush;
        boolean fail;
        ProofOutput(boolean blockFlush) { this.blockFlush = blockFlush; }
        private void barrier() throws IOException {
            blocked.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException();
            } catch (InterruptedException interrupted) { throw new IOException(); }
            if (fail) throw new IOException();
        }
        @Override public void write(int data) throws IOException { if (!blockFlush) barrier(); }
        @Override public void flush() throws IOException { if (blockFlush) barrier(); }
    }

    @Test public void nativeAcknowledgmentRequiresSuccessfulWriteAndFlushForBothSchemes() throws Exception {
        for (DesktopCredentialScope target : new DesktopCredentialScope[]{ARD,VNC}) {
            for (boolean flush : new boolean[]{false,true}) {
                for (boolean failure : new boolean[]{false,true}) {
                    begin(target);
                    response();
                    ProofOutput out = new ProofOutput(flush);
                    out.fail = failure;
                    VncTransport activity = transport;
                    FutureTask<Boolean> task = new FutureTask<>(() -> {
                        try { activity.writeNext(out); return true; }
                        catch (IOException failed) { return false; }
                    });
                    new Thread(task).start();
                    try {
                        assertTrue(out.blocked.await(5,TimeUnit.SECONDS));
                        shadowOf(android.os.Looper.getMainLooper()).idle();
                        assertFalse(ports[1].getReceivedMessages().contains("auth-sent:" + attempt()));
                        send("credential-rejected:" + attempt());
                        assertEquals(VALID,fixture.vault.status(target));
                    } finally { out.release.countDown(); }
                    assertEquals(!failure,task.get(5,TimeUnit.SECONDS));
                    shadowOf(android.os.Looper.getMainLooper()).idle();
                    assertEquals(!failure,ports[1].getReceivedMessages().contains("auth-sent:" + attempt()));
                    send("credential-rejected:00000000000000000000000000000000");
                    assertEquals(VALID,fixture.vault.status(target));
                    send("credential-rejected:" + attempt());
                    assertEquals(failure ? VALID : NEEDS_UPDATE,fixture.vault.status(target));
                    owner.close();
                    owner = null;
                }
            }
        }
    }

    @Test public void delayedChunkReadBeforeFlushKeepsItsOriginalGeneration() throws Exception {
        for (DesktopCredentialScope target : new DesktopCredentialScope[]{ARD,VNC}) {
            begin(target);
            VncTransport activity = transport;
            CountDownLatch queued = new CountDownLatch(1), resume = new CountDownLatch(1);
            ReflectionHelpers.setField(activity,"window",new java.util.concurrent.Semaphore(8) {
                @Override public void acquire() throws InterruptedException {
                    queued.countDown();
                    assertTrue(resume.await(5,TimeUnit.SECONDS));
                    super.acquire();
                }
            });
            FutureTask<Void> reader = new FutureTask<>(() -> {
                activity.readFrames(new java.io.ByteArrayInputStream(new byte[]{0}), () -> {});
                return null;
            });
            new Thread(reader).start();
            try {
                assertTrue(queued.await(5,TimeUnit.SECONDS));
                flushResponse();
            } finally { resume.countDown(); }
            reader.get(5,TimeUnit.SECONDS);
            activity.readFrames(new java.io.ByteArrayInputStream(new byte[]{0,0,1}), () -> {});
            shadowOf(android.os.Looper.getMainLooper()).idle();
            List<String> messages = ports[1].getReceivedMessages();
            assertTrue(messages.contains("b:AA=="));
            assertTrue(messages.contains("b:" + attempt() + ":AAAB"));
            owner.close();
            owner = null;
        }
    }

    @Test public void editOrResetAfterPageDeliveryPreventsQueueAndWrite() throws Exception {
        for (DesktopCredentialScope target : new DesktopCredentialScope[]{ARD, VNC}) {
            for (boolean reset : new boolean[]{false, true}) {
                for (boolean queued : new boolean[]{false, true}) {
                    begin(target);
                    VncTransport activity = transport;
                    DesktopCredentialLease lease = ReflectionHelpers.getField(activity, "password");
                    java.util.Queue<?> queue = ReflectionHelpers.getField(activity, "outgoing");
                    if (queued) response();
                    if (reset) fixture.resetPhoneKey();
                    else assertTrue(fixture.vault.onShortcutChanged(MACHINE,
                        new ConnectionShortcut("office","Office","new","tester")));
                    if (queued) {
                        byte[] owned = ReflectionHelpers.getField(queue.element(), "bytes");
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        activity.writeNext(out);
                        assertEquals(0, out.size());
                        assertArrayEquals(new byte[owned.length], owned);
                    } else response();
                    assertTrue(queue.isEmpty());
                    assertThrows(IllegalStateException.class, lease::copy);
                    shadowOf(android.os.Looper.getMainLooper()).idle();
                    assertFalse(ports[1].getReceivedMessages().contains("auth-sent:" + attempt()));
                    owner.close();
                    owner = null;
                    fixture.vault.delete(target);
                }
            }
        }
    }

    @Test public void phoneResetDuringFlushCannotAcknowledgeVncProof() throws Exception {
        begin(ARD);
        response();
        transport.writeNext(new ByteArrayOutputStream() {
            @Override public void flush() { fixture.resetPhoneKey(); }
        });
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertFalse(ports[1].getReceivedMessages().contains("auth-sent:" + attempt()));
        send("credential-accepted:" + attempt());
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void editDuringVncWriteStopsBeforeFlushAndWipesBuffer() throws Exception {
        begin(ARD);
        response();
        java.util.Queue<?> frames = ReflectionHelpers.getField(transport, "outgoing");
        byte[] bytes = ReflectionHelpers.getField(frames.element(), "bytes");
        transport.writeNext(new ByteArrayOutputStream() {
            @Override public void write(byte[] bytes) {
                assertTrue(fixture.vault.onShortcutChanged(MACHINE,
                    new ConnectionShortcut("office","Office","host","other")));
            }
            @Override public void flush() { fail("revoked response flushed"); }
        });
        assertArrayEquals(new byte[bytes.length], bytes);
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertFalse(ports[1].getReceivedMessages().contains("auth-sent:" + attempt()));
    }

    @Test public void unrelatedAccountChangeDoesNotInterruptIndependentVnc() {
        begin(VNC);
        assertTrue(fixture.vault.onShortcutChanged(MACHINE,
            new ConnectionShortcut("office","Office","host","other")));
        flushResponse();
        send("credential-accepted:" + attempt());
        send("live");
        owner.pause().resume();
        List<String> messages = ports[1].getReceivedMessages();
        assertEquals(List.of("pause-input:2", "clear-input:2", "resume-input:3"),
            messages.subList(messages.size() - 3, messages.size()));
        assertEquals(VALID, fixture.vault.status(VNC));
    }

    @Test public void errorPageRetryRetiresThePortAndKeepsTheSameActivity() {
        open();
        send("stop");
        send("retry");
        assertTrue(ports[0].isClosed());
        assertNotSame(transport, ReflectionHelpers.getField(owner.get(), "transport"));
        send("exit");
        assertFalse(owner.get().isFinishing());
        assertNull(shadowOf(owner.get()).getNextStartedActivity());
    }

    @Test public void untaggedDataCannotBypassRevocationDuringAuthentication() {
        begin(ARD);
        fixture.resetPhoneKey();
        send("protocol:0:AQIDBA==");
        java.util.Queue<?> frames = ReflectionHelpers.getField(transport, "outgoing");
        assertTrue(frames.isEmpty());
    }

    @Test public void controllerRefusalCannotAuthorizeVncLive() {
        begin(ARD);
        flushResponse();
        fixture.revokeOnCheck(ReflectionHelpers.getField(transport, "password"), 2);
        send("credential-accepted:" + attempt());
        send("live");
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertFalse((boolean) ReflectionHelpers.getField(transport, "authenticated"));
        assertTrue((boolean) ReflectionHelpers.getField(transport, "closed"));
        assertEquals(NEEDS_UPDATE, fixture.vault.status(ARD));
    }

    @Test public void terminalSystemConfirmationWhilePausedClosesNowAndOffersImmediateRetry() {
        for (boolean timeout : new boolean[]{true, false}) {
            open();
            fixture.legacy = true;
            enterManual();
            int code = shadowOf(owner.get()).getNextStartedActivityForResult().requestCode;
            owner.pause().stop();
            if (timeout) shadowOf(android.os.Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS);
            else fixture.host.onActivityResult(code, android.app.Activity.RESULT_CANCELED, null);
            assertTrue(ports[0].isClosed());
            assertTrue((boolean) ReflectionHelpers.getField(transport, "closed"));
            fixture.host.onActivityResult(code, android.app.Activity.RESULT_OK, null);
            owner.restart().start().resume();
            android.view.ViewGroup root = owner.get().findViewById(android.R.id.content);
            java.util.ArrayList<View> retry = new java.util.ArrayList<>();
            root.findViewsWithText(retry, "重新连接", View.FIND_VIEWS_WITH_TEXT);
            retry.removeIf(view -> !(view instanceof android.widget.Button));
            assertEquals(1, retry.size());
            assertTrue(retry.get(0).isShown());
            assertEquals(MISSING, fixture.vault.status(ARD));
            assertFalse(ports[1].getReceivedMessages().stream().anyMatch(m -> m.startsWith("credential:")));
            retry.get(0).performClick();
            assertNotSame(transport, ReflectionHelpers.getField(owner.get(), "transport"));
            owner.close();
            owner = null;
        }
    }

    private void inputSession(boolean control) {
        open(control);
        fixture.seed(VNC);
        send("credential-request:VNC");
        fixture.confirm();
        flushResponse();
        send("credential-accepted:" + attempt());
        send("live");
    }

    private void packet(String type, int epoch, int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) bytes[i] = (byte) values[i];
        send(type + ":" + epoch + ":" + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
    }

    @Test public void credentialAcceptanceAndForegroundingCannotEnableInputBeforeTheRenderedFrame() {
        open(true);
        fixture.seed(VNC);
        send("credential-request:VNC");
        fixture.confirm();
        flushResponse();
        send("credential-accepted:" + attempt());
        owner.pause().resume();
        java.util.Queue<?> pending = ReflectionHelpers.getField(transport, "outgoing");
        assertTrue(pending.isEmpty());
        packet("input", 0, 4,1,0,0,0,0,0,97);
        assertTrue(pending.isEmpty());
        assertFalse(ports[1].getReceivedMessages().stream().anyMatch(value -> value.startsWith("resume-input:")));
        send("live");
        assertTrue(ports[1].getReceivedMessages().contains("resume-input:1"));
        packet("input", 1, 4,1,0,0,0,0,0,97);
        assertEquals(1, pending.size());
    }

    @Test public void heldLoginDropsViewerInputAndAllFrameRequests() throws Exception {
        inputSession(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        packet("protocol",1,150,1,0,0,0,0,0,42,0,38);
        transport.writeNext(out);
        out.reset();
        assertFalse(transport.holdLogin());
        transport.setInputEnabled(false);
        packet("protocol",2,3,1,0,0,0,0,0,42,0,38);
        assertTrue(transport.holdLogin());
        assertNull(ReflectionHelpers.getField(transport,"viewer"));
        assertNull(ReflectionHelpers.getField(transport,"port"));
        transport.setInputEnabled(true);
        assertFalse((boolean)ReflectionHelpers.getField(transport,"inputEnabled"));
        assertFalse((boolean)ReflectionHelpers.getField(transport,"closed"));
        packet("input",2,5,1,0,7,0,8);
        packet("protocol",2,3,1,0,0,0,0,0,42,0,38);
        java.util.Queue<?> frames=ReflectionHelpers.getField(transport,"outgoing");
        while (!frames.isEmpty()) transport.writeNext(out);
        assertArrayEquals(new byte[]{(byte)150,0,0,0,0,0,0,42,0,38},out.toByteArray());
        transport.readFrames(new java.io.ByteArrayInputStream(new byte[32768*12]),()->fail());
        transport.close();
        assertTrue((boolean)ReflectionHelpers.getField(transport,"closed"));
    }

    @Test public void pausedWriterDropsAndWipesQueuedKeysAndPointerButPreservesProtocolAndReleases() throws Exception {
        inputSession(true);
        java.util.Queue<?> frames = ReflectionHelpers.getField(transport, "outgoing");
        packet("input", 1, 4,1,0,0,0,0,0,97);
        packet("input", 1, 5,1,0,7,0,8);
        assertEquals(2, frames.size());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        transport.writeNext(output);
        transport.writeNext(output);
        output.reset();

        packet("protocol", 1, 3,1,0,0,0,0,0,42,0,38);
        ProofOutput blocked = new ProofOutput(false);
        FutureTask<Void> writer = new FutureTask<>(() -> { transport.writeNext(blocked); return null; });
        new Thread(writer).start();
        try {
            assertTrue(blocked.blocked.await(5, TimeUnit.SECONDS));
            packet("input", 1, 4,1,0,0,0,0,0,98);
            packet("input", 1, 5,1,0,8,0,10);
            assertEquals(2, frames.size());
            Object[] pending = frames.toArray();
            byte[] key = ReflectionHelpers.getField(pending[0], "bytes");
            byte[] drag = ReflectionHelpers.getField(pending[1], "bytes");
            owner.pause();
            assertTrue(frames.isEmpty());
            assertArrayEquals(new byte[8], key);
            assertArrayEquals(new byte[6], drag);
            packet("input", 1, 4,1,0,0,0,0,0,100);
            packet("input", 2, 5,0,0,99,0,100);
            packet("release", 2, 4,0,0,0,0,0,0,97);
            packet("release", 2, 5,0,0,8,0,10);
            packet("protocol", 2, 3,1,0,0,0,0,0,42,0,38);
            owner.resume();
            packet("input", 1, 4,1,0,0,0,0,0,101);
            assertEquals(3, frames.size());
        } finally { blocked.release.countDown(); }
        writer.get(5, TimeUnit.SECONDS);
        while (!frames.isEmpty()) transport.writeNext(output);
        assertArrayEquals(new byte[]{4,0,0,0,0,0,0,97, 5,0,0,7,0,8, 3,1,0,0,0,0,0,42,0,38}, output.toByteArray());
    }

    @Test public void viewOnlyAndPausedInputCannotBeDisguisedAsProtocolOrRelease() {
        inputSession(false);
        packet("input", 1, 4,1,0,0,0,0,0,97);
        packet("release", 1, 5,1,0,7,0,8);
        packet("protocol", 1, 255,0,0,1,0,0,0,97,0,0,0,1);
        java.util.Queue<?> frames = ReflectionHelpers.getField(transport, "outgoing");
        assertTrue(frames.isEmpty());
    }

    @Test public void handoffWaitsForCorrectEpochAndFlushedKeyRelease() throws Exception {
        inputSession(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        packet("input", 1, 4,1,0,0,0,0,0,97);
        transport.writeNext(out);
        transport.setInputEnabled(false);
        String snapshot = "[\"free\",3000000,400000,500000,350000,420000,\"direct\",17]";
        assertNull(DesktopViewport.parse(snapshot.replace("350000", "1000001")));
        assertNull(DesktopViewport.parse(snapshot.replace("direct", "other")));
        assertNull(DesktopViewport.parse(snapshot.replace("17]", "31]")));
        assertNull(DesktopViewport.parse(snapshot + ";alert(1)"));
        List<DesktopViewport> fit = new java.util.ArrayList<>();
        transport.clearForHandoff(fit::add);
        send("cleared:1:" + snapshot);
        packet("release", 2, 4,0,0,0,0,0,0,97);
        send("cleared:2:" + snapshot);
        java.util.Queue<?> frames = ReflectionHelpers.getField(transport, "outgoing");
        assertEquals(2, frames.size());
        transport.writeNext(out);
        assertEquals(16, out.size());
        assertTrue(fit.isEmpty());
        transport.writeNext(out);
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(1, fit.size());
        assertEquals(snapshot, fit.get(0).json());
        assertEquals(16, out.size());
    }
}
