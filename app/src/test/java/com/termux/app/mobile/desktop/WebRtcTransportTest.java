package com.termux.app.mobile.desktop;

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
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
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
public class WebRtcTransportTest {
    private static WebRtcTransport transport(RemoteDesktopActivity owner) {
        return ReflectionHelpers.getField(owner, "transport");
    }

    private static Object session(RemoteDesktopActivity owner) {
        return ReflectionHelpers.getField(owner, "current");
    }

    @Test public void passwordComesBeforeAnySshOrMacResponse() {
        Context context=RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","tester"));
        for(boolean control:new boolean[]{false,true}) {
            Intent intent=RemoteDesktopActivity.intent(context, "office", control, DesktopRoutePlanner.Route.WEBRTC);
            org.robolectric.android.controller.ActivityController<RemoteDesktopActivity> activity=
                Robolectric.buildActivity(RemoteDesktopActivity.class,intent).setup();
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
        try (ActivityController<RemoteDesktopActivity> owner = Robolectric.buildActivity(RemoteDesktopActivity.class,
                RemoteDesktopActivity.intent(context, "office", false, DesktopRoutePlanner.Route.WEBRTC)).setup()) {
            CredentialFixture.awaitVault();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox save = dialog.getWindow().getDecorView().findViewWithTag("desktop_save");
            assertNotNull(save);
            assertTrue(save.isChecked());
            assertTrue(shadowOf(dialog).getMessage().toString().contains("保存的密码已失效"));
            assertTrue(shadowOf(dialog).getMessage().toString().contains("Vijay Ghost"));
            assertTrue(save.getText().toString().contains("安全保存"));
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
        try (ActivityController<RemoteDesktopActivity> owner = Robolectric.buildActivity(RemoteDesktopActivity.class,
                RemoteDesktopActivity.intent(context, "office", false, DesktopRoutePlanner.Route.WEBRTC)).setup()) {
            CredentialFixture.awaitVault();
            DesktopCredentialPrompt prompt = ReflectionHelpers.getField(session(owner.get()), "prompt");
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

    private static CredentialFixture beforeProof(RemoteDesktopActivity activity, boolean saved) {
        DesktopCredentialController previous = ReflectionHelpers.getField(session(activity), "credentials");
        previous.close();
        CredentialFixture fixture = new CredentialFixture(activity);
        if (saved) fixture.seed(WEB);
        ReflectionHelpers.setField(session(activity), "credentials",fixture.controller);
        fixture.controller.request(WEB, "0123456789abcdef0123456789abcdef",
            (update, entry) -> entry.submit(new char[]{'x'}, true), (lease, save, failure) -> {
                assertNull(failure);
                ReflectionHelpers.setField(transport(activity), "password",lease);
                ReflectionHelpers.setField(session(activity), "active", lease);
                ReflectionHelpers.setField(session(activity), "saveRequested",save);
            });
        return fixture;
    }

    private static CredentialFixture afterProof(RemoteDesktopActivity activity, boolean saved) throws Exception {
        CredentialFixture fixture = beforeProof(activity, saved);
        ProofPipe pipe = new ProofPipe();
        pipe.release.countDown();
        write(activity, pipe);
        awaitWrite(activity);
        return fixture;
    }

    private static class ProofPipe extends Process {
        final CountDownLatch writing = new CountDownLatch(1);
        final CountDownLatch flushing = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        boolean blockWrite, failWrite, failFlush;
        int bytes;
        @Override public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override public void write(int data) throws IOException {
                    bytes++;
                    writing.countDown();
                    if (blockWrite) awaitRelease();
                    if (failWrite) throw new IOException();
                }
                @Override public void flush() throws IOException {
                    flushing.countDown();
                    awaitRelease();
                    if (failFlush) throw new IOException();
                }
                private void awaitRelease() throws IOException {
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new IOException();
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

    private static void write(RemoteDesktopActivity activity, ProofPipe pipe) {
        ReflectionHelpers.setField(transport(activity), "ssh", pipe);
        transport(activity).writeSignal("synthetic-proof".getBytes(StandardCharsets.UTF_8),
            ReflectionHelpers.getField(transport(activity), "password"));
    }

    private static void awaitWrite(RemoteDesktopActivity activity) throws Exception {
        ExecutorService worker = ReflectionHelpers.getField(transport(activity), "signals");
        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static String resultLine(boolean reject) {
        return reject ? "VG-ERROR 1 PASSWORD_REJECTED" : "VG-STATUS 1 AUTHENTICATED";
    }

    private static boolean readSignals(RemoteDesktopActivity activity, InputStream stream) throws Exception {
        WebRtcTransport.SignalReader reader = transport(activity).new SignalReader(stream);
        for (WebRtcTransport.Signal line; (line = reader.next()) != null; ) {
            if (transport(activity).handleMacLine(line, activity.getIntent().getBooleanExtra("control", false))) return true;
        }
        return false;
    }

    private static void queueResult(RemoteDesktopActivity activity, boolean reject) throws Exception {
        // Force the SSH reader to return before the main looper processes this result.
        byte[] line = (resultLine(reject) + "\n").getBytes(StandardCharsets.UTF_8);
        FutureTask<Boolean> record = new FutureTask<>(() -> readSignals(activity, new ByteArrayInputStream(line)));
        new Thread(record).start();
        record.get(5, TimeUnit.SECONDS);
    }

    /** Each read signals that all data in the previous chunk has been consumed. */
    private static final class SignalStream extends InputStream {
        private final PipedInputStream fromServer = new PipedInputStream();
        private final PipedOutputStream server;
        private final java.util.concurrent.Semaphore reads = new java.util.concurrent.Semaphore(0);
        private final FutureTask<Boolean> reader;

        SignalStream(RemoteDesktopActivity activity) throws IOException {
            server = new PipedOutputStream(fromServer);
            reader = new FutureTask<>(() -> readSignals(activity, this));
            new Thread(reader).start();
        }

        @Override public int read() throws IOException {
            if (fromServer.available() == 0) reads.release();
            return fromServer.read();
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            reads.release();
            return fromServer.read(buffer, offset, length);
        }

        void awaitRead() throws Exception {
            assertTrue(reads.tryAcquire(5, TimeUnit.SECONDS));
        }

        void send(String value) throws IOException {
            server.write(value.getBytes(StandardCharsets.UTF_8));
            server.flush();
        }

        void complete() throws Exception {
            server.close();
            reader.get(5, TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
        }

        @Override public void close() throws IOException {
            server.close();
            fromServer.close();
        }
    }

    @Test public void allLinesInAnAlreadyReadBatchKeepTheOriginalEligibility() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            byte[] batch = ("VG-SSH\n" + resultLine(false) + "\n").getBytes(StandardCharsets.UTF_8);
            WebRtcTransport.SignalReader reader = transport(activity).new SignalReader(new ByteArrayInputStream(batch));
            assertFalse(transport(activity).handleMacLine(reader.next(), false));
            CredentialFixture fixture = afterProof(activity, false);
            transport(activity).handleMacLine(reader.next(), false);
            assertEquals(MISSING, fixture.vault.status(WEB));
        }
    }

    @Test public void boundedSignalsAllowExactLimitAndIgnoreUnterminatedTail() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            byte[] data = new byte[65540];
            data[65536] = '\n';
            data[65537] = '\n';
            WebRtcTransport.SignalReader reader = transport(activity).new SignalReader(new ByteArrayInputStream(data));
            assertEquals(65536, reader.next().line.length());
            assertTrue(reader.next().line.isEmpty());
            assertNull(reader.next());
            data[65536] = 0;
            WebRtcTransport.SignalReader tooLong = transport(activity).new SignalReader(new ByteArrayInputStream(data));
            assertThrows(IOException.class, tooLong::next);
        }
    }

    @Test public void earlyFirstByteDoesNotBecomeEligibleWhenNewlineArrivesAfterFlush() throws Exception {
        for (boolean reject : new boolean[]{false, true}) {
            for (boolean oneByte : new boolean[]{false,true}) {
                try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false);
                     SignalStream stream = new SignalStream(owner.get())) {
                    RemoteDesktopActivity activity = owner.get();
                    CredentialFixture fixture = beforeProof(activity, reject);
                    ProofPipe pipe = new ProofPipe();
                    write(activity, pipe);
                    assertTrue(pipe.flushing.await(5, TimeUnit.SECONDS));
                    String line = resultLine(reject);
                    int split = oneByte ? 1 : line.length();
                    stream.awaitRead();
                    stream.send("VG-SSH\n" + line.substring(0, split));
                    stream.awaitRead();
                    pipe.release.countDown();
                    awaitWrite(activity);
                    stream.send(line.substring(split) + "\n");
                    stream.complete();
                    assertEquals(reject ? VALID : MISSING, fixture.vault.status(WEB));
                    fixture.vault.delete(WEB);
                }
            }
        }
    }

    @Test public void blockingReadBeforeFlushAcceptsFragmentedLineStartingAfterFlush() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false);
                 SignalStream stream = new SignalStream(owner.get())) {
                stream.awaitRead();
                CredentialFixture fixture = afterProof(owner.get(), reject);
                String line = resultLine(reject);
                stream.send(line.substring(0, 1));
                stream.awaitRead();
                stream.send(line.substring(1));
                stream.awaitRead();
                stream.send("\n");
                stream.complete();
                assertEquals(reject ? NEEDS_UPDATE : VALID, fixture.vault.status(WEB));
                fixture.vault.delete(WEB);
            }
        }
    }

    @Test public void splitLineCannotAuthenticateTheNextProofGeneration() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false);
                 SignalStream stream = new SignalStream(owner.get())) {
                afterProof(owner.get(), reject);
                stream.awaitRead();
                stream.send(resultLine(reject));
                stream.awaitRead();
                CredentialFixture current = afterProof(owner.get(), reject);
                stream.send("\n");
                stream.complete();
                assertEquals(reject ? VALID : MISSING, current.vault.status(WEB));
                current.vault.delete(WEB);
            }
        }
    }

    @Test public void earlyAndBlockedResultsDoNotBecomeEligibleWhenUiRunsAfterFlush() throws Exception {
        for (boolean reject : new boolean[]{false, true}) {
            for (String phase : new String[]{"before", "write", "flush"}) {
                try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                    RemoteDesktopActivity activity = owner.get();
                    CredentialFixture fixture = beforeProof(activity, reject);
                    ProofPipe pipe = new ProofPipe();
                    if (!phase.equals("before")) {
                        pipe.blockWrite = phase.equals("write");
                        write(activity, pipe);
                        CountDownLatch barrier = pipe.blockWrite ? pipe.writing : pipe.flushing;
                        assertTrue(barrier.await(5, TimeUnit.SECONDS));
                    }
                    queueResult(activity, reject);
                    if (phase.equals("before")) write(activity, pipe);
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
                try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                    RemoteDesktopActivity activity = owner.get();
                    CredentialFixture fixture = beforeProof(activity, reject);
                    ProofPipe pipe = new ProofPipe();
                    pipe.failWrite = !flush;
                    pipe.failFlush = flush;
                    pipe.release.countDown();
                    write(activity, pipe);
                    awaitWrite(activity);
                    readSignals(activity, new ByteArrayInputStream(
                        (resultLine(reject) + "\n").getBytes(StandardCharsets.UTF_8)));
                    assertEquals(reject ? VALID : MISSING, fixture.vault.status(WEB));
                    fixture.vault.delete(WEB);
                }
            }
        }
    }

    @Test public void queuedResultCannotApplyToAnotherCredentialGeneration() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                RemoteDesktopActivity activity = owner.get();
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
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                RemoteDesktopActivity activity = owner.get();
                CredentialFixture fixture = afterProof(activity, true);
                DesktopCredentialLease lease = ReflectionHelpers.getField(transport(activity), "password");
                macLine(activity,"VG-SSH");
                if (value.equals("timeout")) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(130));
                else macLine(activity,value.equals("legacy") ? "ERROR proof" : "VG-ERROR 1 " + value);
                assertEquals(value.equals("PASSWORD_REJECTED") ? NEEDS_UPDATE : VALID, fixture.vault.status(WEB));
                assertThrows(IllegalStateException.class, lease::copy);
                assertTrue(fixture.vault.delete(WEB));
            }
        }
    }

    @Test public void offerWithoutTypedAuthenticationStopsAndDiscardsPassword() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            CredentialFixture fixture = afterProof(activity, false);
            DesktopCredentialLease lease = ReflectionHelpers.getField(transport(activity), "password");
            macLine(activity, "VG1 " + offer(false));
            assertNull(ReflectionHelpers.getField(transport(activity), "viewer"));
            assertTrue(labels(activity).contains("请更新手机和 Mac 客户端"));
            assertThrows(IllegalStateException.class, lease::copy);
            assertEquals(MISSING, fixture.vault.status(WEB));
        }
    }

    @Test public void onlyTypedAuthenticationCommitsOptedInDesktopPassword() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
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
    @Test public void pairingHintOnlyUsesLocalControlIdentity() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            WebRtcTransport viewer = transport(owner.get());
            ReflectionHelpers.setField(viewer, "pairingCode", "A123-BCD4");
            for (boolean control : new boolean[]{true, false}) {
                String page = viewer.buildPage(offer(control), control);
                String payload = page.split("atob\\('", 2)[1].split("'", 2)[0];
                JSONObject config = new JSONObject(new String(
                        android.util.Base64.decode(payload, android.util.Base64.NO_WRAP), "UTF-8"));
                assertEquals(control ? "A123-BCD4" : "", config.optString("pairingCode"));
            }
        }
    }

    @Test public void pageKeepsRemoteDataOutOfExecutableMarkup() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            String page = transport(owner.get()).buildPage(offer(false),false);
            assertFalse(page.contains("unexpected()"));
            assertFalse(page.contains("__CONFIG__"));
            assertTrue(page.contains("RTCPeerConnection"));
        }
    }
    @Test(expected=java.io.IOException.class)
    public void rejectsControlWhenOnlyViewing() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            transport(owner.get()).buildPage(offer(true),false);
        }
    }

    @Test public void macStatusesUpdateOnlyTheSixConnectionRows() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            afterProof(activity, false);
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

    @Test public void typedMacErrorsAutomaticallyStartCompatibleConnectionInPlace() throws Exception {
        for (String failure : new String[]{"USER_SESSION_LOCKED", "CAPTURE_START_FAILED", "ICE_DIRECT_FAILED"}) {
            try (ActivityController<RemoteDesktopActivity> controller = openDesktop(true)) {
                RemoteDesktopActivity activity = controller.get();
                macLine(activity, "VG-ERROR 1 " + failure);
                CredentialFixture.awaitVault();
                assertNull(shadowOf(activity).getNextStartedActivity());
                Object next = ReflectionHelpers.getField(activity, "transport");
                assertTrue(next instanceof VncTransport);
                assertTrue((boolean) ReflectionHelpers.getField(next, "control"));
                assertEquals("office", activity.getIntent().getStringExtra("shortcut"));
            }
        }
    }

    @Test public void genericPageFailureDoesNotSpendTheFallbackBudget() {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            WebRtcTransport rtc = transport(activity);
            assertTrue((boolean) ReflectionHelpers.callInstanceMethod(rtc, "handleMessage",
                ReflectionHelpers.ClassParameter.from(String.class, "{\"type\":\"stop\",\"failed\":true}")));
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue((boolean) ReflectionHelpers.getField(rtc, "closed"));
            assertSame(rtc, transport(activity));
            assertFalse(labels(activity).contains("改用兼容连接"));
            assertFalse(labels(activity).stream().anyMatch(text -> text.contains("WebRTC")));
        }
    }

    private static boolean pageSignal(WebRtcTransport current, String signal) {
        return ReflectionHelpers.callInstanceMethod(current, "handleMessage",
            ReflectionHelpers.ClassParameter.from(String.class, signal));
    }

    @Test public void authenticatedMediaStopOffersExplicitVncOnly() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            WebRtcTransport rtc = transport(activity);
            afterProof(activity, false);
            macLine(activity, resultLine(false));
            macLine(activity, "VG1 " + offer(false));
            assertTrue(pageSignal(rtc, "{\"type\":\"answer\",\"sdp\":\"synthetic\"}"));
            awaitWrite(activity);
            assertTrue(pageSignal(rtc, "{\"type\":\"stop\",\"failed\":true}"));
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(rtc, transport(activity));
            android.view.View action = activity.getWindow().getDecorView().findViewWithTag("desktop_manual_vnc");
            assertNotNull(action);
            action.performClick();
            CredentialFixture.awaitVault();
            assertEquals("MEDIA", (String) ReflectionHelpers.getField(activity, "error"));
            Object next = ReflectionHelpers.getField(activity, "transport");
            assertTrue(next instanceof VncTransport);
            assertFalse((boolean) ReflectionHelpers.getField(next, "control"));
            action.performClick();
            assertSame(next, ReflectionHelpers.getField(activity, "transport"));
        }
    }

    @Test public void onlyCurrentAuthenticatedAnsweredIceFailureCanStartFallback() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            WebRtcTransport old = transport(activity);
            String ice = "{\"type\":\"ice-failed\"}";
            assertFalse(pageSignal(old, ice));
            afterProof(activity, false);
            macLine(activity, resultLine(false));
            macLine(activity, "VG1 " + offer(false));
            assertFalse(pageSignal(old, ice));
            assertTrue(pageSignal(old, "{\"type\":\"answer\",\"sdp\":\"synthetic\"}"));
            awaitWrite(activity);
            assertFalse(pageSignal(old, "{\"type\":\"disconnected\"}"));
            assertTrue(pageSignal(old, ice));
            shadowOf(Looper.getMainLooper()).idle();
            CredentialFixture.awaitVault();
            Object next = ReflectionHelpers.getField(activity, "transport");
            assertTrue(next instanceof VncTransport);
            assertFalse(pageSignal(old, ice));
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(next, ReflectionHelpers.getField(activity, "transport"));
        }
    }

    @Test public void queuedIceFailureCannotReplaceANewerSession() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            afterProof(activity, false);
            macLine(activity, resultLine(false));
            macLine(activity, "VG1 " + offer(false));
            WebRtcTransport rtc = transport(activity);
            assertTrue(pageSignal(rtc, "{\"type\":\"answer\",\"sdp\":\"synthetic\"}"));
            awaitWrite(activity);
            assertTrue(pageSignal(rtc, "{\"type\":\"ice-failed\"}"));
            activity.restart(DesktopRoutePlanner.Route.WEBRTC, false);
            WebRtcTransport next = transport(activity);
            assertNotSame(rtc, next);
            CredentialFixture.awaitVault();
            assertSame(next, transport(activity));
        }
    }

    @Test public void keychainFailureAsksForMacAuthorizationWithoutPasswordRetry() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            macLine(activity, "VG-ERROR 1 KEYCHAIN_LOCKED");
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("授权读取连接密码")));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("授权读取已信任手机")));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("授权保存已信任手机")));
            assertEquals(List.of("复制诊断"), buttons(activity));
        }
    }

    @Test public void passwordFailureOffersOnlyPasswordReentry() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            afterProof(activity, true);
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
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            assertFalse(macLine(activity, "VG-ERROR 1 INVALID extra"));
            assertFalse(macLine(activity, "VG-STATUS 2 Host key verification failed"));
            assertFalse(macLine(activity, "VG-UPDATE-REQUIRED Permission denied ("));
            assertEquals(List.of("取消连接"), buttons(activity));
        }
    }

    private static void assertUpdateRequired(String line) throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            assertTrue(macLine(activity, line));
            assertTrue(labels(activity).contains("请更新手机和 Mac 客户端"));
            assertFalse(labels(activity).stream().anyMatch(text -> text.contains("FUTURE")));
            assertEquals(List.of("复制诊断"), buttons(activity));
        }
    }

    @Test public void expiredChallengeOffersReconnectWithoutBlamingDeviceKeys() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            assertTrue(macLine(activity, "ERROR expired"));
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
            try (ActivityController<RemoteDesktopActivity> controller = openDesktop(true)) {
                RemoteDesktopActivity activity = controller.get();
                macLine(activity, "ERROR " + legacy[0]);
                List<String> text = labels(activity);
                assertTrue(text.stream().anyMatch(label -> label.contains(legacy[1])));
                assertTrue(text.contains(legacy[2]));
            }
        }
    }

    @Test public void legacyWaitStillShowsKeychainPreparationHint() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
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
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            afterProof(activity, false);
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
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            afterProof(activity, false);
            macLine(activity, record);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(130));

            List<String> text = labels(activity);
            assertFalse(text.toString(), text.contains("等待 Mac 完成验证超时，请重试。"));
            assertTrue(text.toString(), text.contains("等待 Mac 完成设备授权和屏幕采集准备超时，请检查 Mac 后重试。"));
        }
    }

    @Test public void verifiedAndTypedAuthenticationStartViewerAfterProof() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            macLine(activity, "VG-SSH");
            // Represent the proof already sent by the SSH handshake, without opening a live session.
            afterProof(activity, false);
            ReflectionHelpers.setField(transport(activity), "pairingCode", "123456");
            macLine(activity, "VG-VERIFIED");
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("配对码 123456")));
            macLine(activity, "VG-STATUS 1 AUTHENTICATED");
            macLine(activity, "VG1 " + offer(false));
            assertTrue(labels(activity).contains("正在连接   5 / 6"));
            assertEquals(2, labels(activity).stream().filter("未报告"::equals).count());
            WebView viewer = ReflectionHelpers.getField(transport(activity), "viewer");
            assertEquals("https://desktop.invalid/", viewer.getUrl());
        }
    }

    @Test public void offerCannotStartViewerBeforeProof() throws Exception {
        try (ActivityController<RemoteDesktopActivity> controller = openDesktop(false)) {
            RemoteDesktopActivity activity = controller.get();
            assertTrue(macLine(activity, "VG1 " + offer(false)));
            assertTrue(labels(activity).stream().anyMatch(text -> text.contains("安装支持连接密码的版本")));
            assertNull(ReflectionHelpers.getField(transport(activity), "viewer"));
        }
    }

    private static ActivityController<RemoteDesktopActivity> openDesktop(boolean control) {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office", "Office", "host", "tester"));
        Intent intent = RemoteDesktopActivity.intent(context, "office", control, DesktopRoutePlanner.Route.WEBRTC);
        ActivityController<RemoteDesktopActivity> controller = Robolectric.buildActivity(RemoteDesktopActivity.class, intent).setup();
        CredentialFixture.awaitVault();
        ShadowAlertDialog.getLatestAlertDialog().dismiss();
        return controller;
    }

    private static boolean macLine(RemoteDesktopActivity activity, String line) throws Exception {
        return readSignals(activity, new ByteArrayInputStream((line + "\n").getBytes(StandardCharsets.UTF_8)));
    }

    private static List<String> labels(RemoteDesktopActivity activity) {
        return textViews(activity).stream().map(view -> view.getText().toString()).collect(java.util.stream.Collectors.toList());
    }

    private static List<String> buttons(RemoteDesktopActivity activity) {
        return textViews(activity).stream().filter(view -> view instanceof Button)
            .map(view -> view.getText().toString()).collect(java.util.stream.Collectors.toList());
    }

    private static List<TextView> textViews(RemoteDesktopActivity activity) {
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

    private ActivityController<RemoteDesktopActivity> startPrompt() {
        Context context = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","tester"));
        return Robolectric.buildActivity(RemoteDesktopActivity.class,
            RemoteDesktopActivity.intent(context, "office", false, DesktopRoutePlanner.Route.WEBRTC)).setup();
    }

    @Test public void pauseBeforeDeliveryCannotOpenAPromptOnResume() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.Executor io = ReflectionHelpers.getStaticField(DesktopCredentialController.class, "IO");
        io.execute(() -> {
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        });
        try (ActivityController<RemoteDesktopActivity> owner = startPrompt()) {
            owner.pause();
            release.countDown();
            CredentialFixture.awaitVault();
            owner.resume();
            DesktopCredentialPrompt prompt = ReflectionHelpers.getField(session(owner.get()), "prompt");
            assertTrue(ReflectionHelpers.getField(prompt,"dialog") == null);
            assertTrue((boolean) ReflectionHelpers.getField(transport(owner.get()), "closed"));
        } finally { release.countDown(); }
    }

    @Test public void pauseDuringEntryDismissesAndWipesEditor() {
        try (ActivityController<RemoteDesktopActivity> owner = startPrompt()) {
            CredentialFixture.awaitVault();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            EditText input = dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
            input.append("sample");
            owner.pause();
            assertFalse(dialog.isShowing());
            input.onTextContextMenuItem(android.R.id.undo);
            assertEquals(0, input.length());
        }
    }

    @Test public void pauseRevokesProofBeforeQueuedSuccessOrRejection() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                CredentialFixture fixture = afterProof(owner.get(), reject);
                DesktopCredentialLease lease = ReflectionHelpers.getField(transport(owner.get()), "password");
                char[] owned = ReflectionHelpers.getField(lease, "password");
                queueResult(owner.get(), reject);
                owner.pause();
                assertThrows(IllegalStateException.class, lease::copy);
                assertTrue(java.util.Arrays.equals(owned, new char[owned.length]));
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(reject ? VALID : MISSING, fixture.vault.status(WEB));
                fixture.vault.delete(WEB);
            }
        }
    }

    @Test public void pausePreservesAuthenticatedSessionAndLiveViewer() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            afterProof(activity, false);
            macLine(activity, resultLine(false));
            owner.pause().resume();
            assertFalse((boolean)ReflectionHelpers.getField(transport(activity), "closed"));
            macLine(activity,"VG1 " + offer(false));
            ReflectionHelpers.setField(transport(activity), "answered",true);
            assertTrue((boolean)ReflectionHelpers.callInstanceMethod(transport(activity), "handleMessage",
                ReflectionHelpers.ClassParameter.from(String.class,"{\"type\":\"playing\"}")));
            WebView viewer = ReflectionHelpers.getField(transport(activity), "viewer");
            owner.pause().resume();
            assertFalse((boolean)ReflectionHelpers.getField(transport(activity), "closed"));
            assertNotNull(viewer.getParent());
        }
    }

    @Test public void onlyStdoutCanDecideAProofAndStderrIsDrainedIndependently() throws Exception {
        for (boolean reject : new boolean[]{false,true}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                RemoteDesktopActivity activity = owner.get();
                CredentialFixture fixture = afterProof(activity,reject);
                CountDownLatch drained = new CountDownLatch(1);
                byte[] spoof = (resultLine(reject) + "\nVG-CHALLENGE invalid\n").getBytes(StandardCharsets.UTF_8);
                Process child = new ProofPipe() {
                    @Override public InputStream getErrorStream() {
                        return new ByteArrayInputStream(spoof) {
                            @Override public void close() { drained.countDown(); }
                        };
                    }
                    @Override public InputStream getInputStream() {
                        return new ByteArrayInputStream(new byte[0]) {
                            @Override public synchronized int read(byte[] b,int off,int len) {
                                try { assertTrue(drained.await(5,TimeUnit.SECONDS)); }
                                catch (InterruptedException failed) { throw new AssertionError(failed); }
                                return -1;
                            }
                        };
                    }
                };
                transport(activity).readServer(child,"test",false,() -> {});
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(reject ? VALID : MISSING,fixture.vault.status(WEB));
                assertFalse((boolean)ReflectionHelpers.getField(transport(activity), "closed"));
                Process real = new ProofPipe() {
                    @Override public InputStream getErrorStream() {
                        return new ByteArrayInputStream((resultLine(!reject) + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                    @Override public InputStream getInputStream() {
                        return new ByteArrayInputStream((resultLine(reject) + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                };
                transport(activity).readServer(real,"test",false,() -> {});
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(reject ? NEEDS_UPDATE : VALID,fixture.vault.status(WEB));
                fixture.vault.delete(WEB);
            }
        }
    }

    @Test public void onlyAllowlistedSshDiagnosticsMapToFailures() {
        assertNull(DesktopSshDiagnostic.classify(resultLine(true)));
        assertNull(DesktopSshDiagnostic.classify(resultLine(false)));
        assertNull(DesktopSshDiagnostic.classify("unrecognized diagnostic"));
        assertEquals(DesktopSshDiagnostic.KEY,DesktopSshDiagnostic.classify("Permission denied (publickey)."));
        assertEquals(DesktopSshDiagnostic.HOST,DesktopSshDiagnostic.classify("Host key verification failed."));
    }

    @Test public void revokedProofNeverEntersSshEvenAfterQueueing() throws Exception {
        for (boolean reset : new boolean[]{false, true}) {
            for (boolean saved : new boolean[]{false, true}) {
                try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                    RemoteDesktopActivity activity = owner.get();
                    CredentialFixture fixture = beforeProof(activity, saved);
                    DesktopCredentialLease lease = ReflectionHelpers.getField(transport(activity), "password");
                    ProofPipe pipe = new ProofPipe();
                    pipe.release.countDown();
                    CountDownLatch blocked = new CountDownLatch(1);
                    ExecutorService worker = ReflectionHelpers.getField(transport(activity), "signals");
                    worker.submit(() -> blocked.await(5, TimeUnit.SECONDS));
                    try {
                        write(activity, pipe);
                        if (reset) fixture.resetPhoneKey();
                        else assertTrue(fixture.vault.onShortcutChanged(
                            new ConnectionShortcut("office","Office","host","tester"),
                            new ConnectionShortcut("office","Office","new","tester")));
                    } finally { blocked.countDown(); }
                    awaitWrite(activity);
                    assertEquals(0, pipe.bytes);
                    assertNull(ReflectionHelpers.getField(transport(activity), "submittedProof"));
                    assertThrows(IllegalStateException.class, lease::copy);
                    fixture.vault.delete(WEB);
                }
            }
        }
    }

    @Test public void resetDuringProofFlushCannotAuthorizeTheResult() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            CredentialFixture fixture = beforeProof(activity, false);
            ProofPipe pipe = new ProofPipe();
            write(activity, pipe);
            try {
                assertTrue(pipe.flushing.await(5,TimeUnit.SECONDS));
                fixture.resetPhoneKey();
            } finally { pipe.release.countDown(); }
            awaitWrite(activity);
            assertNull(ReflectionHelpers.getField(transport(activity), "submittedProof"));
            macLine(activity, resultLine(false));
            assertEquals(MISSING, fixture.vault.status(WEB));
        }
    }

    @Test public void oldRecoveryButtonCannotRestartNewTransport() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(true)) {
            RemoteDesktopActivity activity = owner.get();
            macLine(activity, "VG-ERROR 1 CONTROLLER_BUSY");
            Button old = (Button) textViews(activity).stream()
                .filter(view -> view instanceof Button && "改为仅查看".contentEquals(view.getText()))
                .findFirst().get();
            old.performClick();
            Object next = session(activity);
            old.performClick();
            assertSame(next, session(activity));
        }
    }

    @Test public void resetAfterDeliveryBeforeChallengeCannotSignOrSubmit() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            CredentialFixture fixture = beforeProof(activity, true);
            DesktopCredentialLease lease = ReflectionHelpers.getField(transport(activity), "password");
            ProofPipe pipe = new ProofPipe() {
                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream("VG-CHALLENGE synthetic\n".getBytes(StandardCharsets.US_ASCII));
                }
                @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
            };
            fixture.resetPhoneKey();
            transport(activity).readServer(pipe, "test", false, () -> {});
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0, pipe.bytes);
            assertThrows(IllegalStateException.class, lease::copy);
            assertTrue(labels(activity).stream().anyMatch(label -> label.endsWith("-CANCELLED")));
        }
    }

    @Test public void copiedProofIsWipedBeforeEnqueueAfterEditAndOnPauseWhileQueued() throws Exception {
        for (boolean edit : new boolean[]{false, true}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                RemoteDesktopActivity activity = owner.get();
                CredentialFixture fixture = beforeProof(activity, false);
                WebRtcTransport transport = transport(activity);
                DesktopCredentialLease lease = ReflectionHelpers.getField(transport, "password");
                byte[] proof = {1,2,3};
                CountDownLatch blocked = new CountDownLatch(1);
                ExecutorService worker = ReflectionHelpers.getField(transport, "signals");
                ProofPipe pipe = new ProofPipe();
                ReflectionHelpers.setField(transport, "ssh", pipe);
                worker.submit(() -> blocked.await(5, TimeUnit.SECONDS));
                try {
                    if (edit) assertTrue(fixture.vault.onShortcutDeleted(
                        new ConnectionShortcut("office","Office","host","tester")));
                    transport.writeSignal(proof, lease);
                    if (!edit) owner.pause();
                    assertArrayEquals(new byte[3], proof);
                    assertEquals(0, pipe.bytes);
                } finally { blocked.countDown(); }
            }
        }
    }

    @Test public void viewerDisablesFormStorageAutofillAndLocalAccess() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            RemoteDesktopActivity activity = owner.get();
            afterProof(activity, false);
            macLine(activity, resultLine(false));
            macLine(activity, "VG1 " + offer(false));
            WebView viewer = ReflectionHelpers.getField(transport(activity), "viewer");
            assertFalse(viewer.getSettings().getAllowFileAccess());
            assertFalse(viewer.getSettings().getAllowContentAccess());
            assertFalse(viewer.getSettings().getDomStorageEnabled());
            assertFalse(viewer.isSaveEnabled());
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, viewer.getImportantForAutofill());
        }
    }

    @Test public void longStderrWithSplitHostErrorIsClassifiedWithoutEnteringTheProtocol() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
            WebRtcTransport transport = transport(owner.get());
            Process process = new ProofPipe() {
                @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
                @Override public InputStream getErrorStream() {
                    String noise = "X".repeat(131065) + "Host key verification failed.\nVG-STATUS 1 AUTHENTICATED";
                    return new ByteArrayInputStream(noise.getBytes(StandardCharsets.US_ASCII));
                }
            };
            transport.readServer(process, "test", false, () -> {});
            assertEquals(DesktopSshDiagnostic.HOST, ReflectionHelpers.getField(transport, "sshProblem"));
            assertFalse((boolean) ReflectionHelpers.getField(transport, "macAuthenticated"));
        }
    }

    @Test public void controllerRefusalDuringVerificationOrSaveCannotStartViewer() throws Exception {
        for (int check : new int[]{2, 3}) {
            try (ActivityController<RemoteDesktopActivity> owner = openDesktop(false)) {
                RemoteDesktopActivity activity = owner.get();
                CredentialFixture fixture = afterProof(activity, false);
                DesktopCredentialLease lease = ReflectionHelpers.getField(transport(activity), "password");
                fixture.revokeOnCheck(lease, check);
                macLine(activity, resultLine(false));
                macLine(activity, "VG1 " + offer(false));
                assertFalse((boolean) ReflectionHelpers.getField(transport(activity), "macAuthenticated"));
                assertNull(ReflectionHelpers.getField(transport(activity), "viewer"));
                assertTrue((boolean) ReflectionHelpers.getField(transport(activity), "closed"));
                assertEquals(MISSING, fixture.vault.status(WEB));
                assertThrows(IllegalStateException.class, lease::copy);
            }
        }
    }

    @Test public void originalControlIntentCannotUndoViewOnlyOrTheCurrentRouteAfterRestore() throws Exception {
        android.os.Bundle state = new android.os.Bundle();
        Intent original;
        try (ActivityController<RemoteDesktopActivity> owner = openDesktop(true)) {
            RemoteDesktopActivity activity = owner.get();
            original = new Intent(activity.getIntent());
            assertTrue((boolean) ReflectionHelpers.getField(transport(activity), "control"));
            macLine(activity, "VG-ERROR 1 CONTROLLER_BUSY");
            textViews(activity).stream().filter(view -> "改为仅查看".contentEquals(view.getText()))
                .findFirst().get().performClick();
            CredentialFixture.awaitVault();
            assertFalse((boolean) ReflectionHelpers.getField(transport(activity), "control"));
            ShadowAlertDialog.getLatestAlertDialog().dismiss();
            macLine(activity, "VG-ERROR 1 USER_SESSION_LOCKED");
            CredentialFixture.awaitVault();
            owner.saveInstanceState(state);
        }
        assertTrue(original.getBooleanExtra("control", false));
        try (ActivityController<RemoteDesktopActivity> restored = Robolectric.buildActivity(
                RemoteDesktopActivity.class, new Intent(original)).setup(state)) {
            Object transport = ReflectionHelpers.getField(restored.get(), "transport");
            assertTrue(transport instanceof VncTransport);
            assertFalse((boolean) ReflectionHelpers.getField(transport, "control"));
        }
    }
}
