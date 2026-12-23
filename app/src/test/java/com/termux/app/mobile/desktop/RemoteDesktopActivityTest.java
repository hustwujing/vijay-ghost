package com.termux.app.mobile.desktop;

import android.app.AlertDialog;
import com.termux.app.mobile.desktop.log.DesktopLogStore;
import com.termux.app.mobile.desktop.log.DesktopLogEvent;
import com.termux.app.mobile.desktop.log.DesktopSessionLog;
import com.termux.app.mobile.desktop.log.FailingWriter;
import org.robolectric.util.ReflectionHelpers;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Looper;
import android.os.Parcel;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;

import com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.Route;
import com.termux.app.mobile.desktop.credential.CredentialFixture;
import com.termux.app.mobile.desktop.credential.DesktopCredentialController;
import com.termux.app.mobile.desktop.credential.DesktopCredentialLease;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope;
import com.termux.app.mobile.desktop.credential.DesktopCredentialStatus;
import com.termux.app.mobile.desktop.credential.DesktopCredentialType;
import com.termux.app.mobile.runtime.DesktopStatusProtocol.Failure;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.Event;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class RemoteDesktopActivityTest {
    private final Context context = RuntimeEnvironment.getApplication();
    private final List<Fake> sessions = new ArrayList<>();
    private Intent intent;

    @Before public void target() {
        new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","host","user"));
        intent = RemoteDesktopActivity.intent(context, "office", true, Route.WEBRTC);
    }

    private static final class Fake implements RemoteDesktopTransport {
        final View view;
        final long generation;
        Listener listener;
        int starts, enables, clears, closes, freezes;
        boolean prioritizing, parked;
        public boolean holdLogin() {
            assertFalse(enabled);
            assertEquals(0, closes);
            parked = true;
            return true;
        }
        @Override public void prioritizeHandshake(boolean active) { prioritizing=active; }
        Route route;
        DesktopCredentialLease lease;
        DesktopCredentialController.Failure problem;
        boolean acknowledgeFreeze = true;
        static final DesktopViewport VIEW = DesktopViewport.parse(
            "[\"original\",1000000,500000,500000,500000,500000,\"pan\",10]");
        Consumer<DesktopViewport> cleared;
        Consumer<Boolean> resumed;
        @Override public void clearForHandoff(Consumer<DesktopViewport> callback) {
            assertFalse(enabled);
            cleared = callback;
        }
        @Override public void resumeForHandoff(DesktopViewport fit, Consumer<Boolean> callback) {
            if (fit != null) assertSame(VIEW, fit);
            assertFalse(enabled);
            resumed = callback;
        }
        Consumer<Boolean> freezeCallback;
        @Override public void freezeFrame(Consumer<Boolean> result) {
            freezes++;
            freezeCallback = result;
            if (acknowledgeFreeze) result.accept(true);
        }
        void requestMac() {
            listener.requestCredential(generation, "0123456789abcdef0123456789abcdef",
                DesktopCredentialScope.MacAuth.ARD, (credential, username, failure) -> {
                    lease = credential;
                    problem = failure;
                });
        }
        boolean enabled;
        Fake(Context context, long generation) {
            view = new View(context);
            this.generation = generation;
        }
        @Override public View view() { return view; }
        boolean beforeProof;
        @Override public boolean beforeAuthenticationProof() { return beforeProof; }
        @Override public void start(Listener listener) {
            starts++;
            this.listener = listener;
            emit(Event.CONNECTING);
        }
        int keyboardRestores;
        @Override public void restoreKeyboard(){keyboardRestores++;}
        @Override public void setInputEnabled(boolean enable) {
            enabled = enable;
            if (enable) enables++;
        }
        @Override public void clearInputState() { clears++; }
        @Override public void close() { closes++; }
        void emit(Event event) { listener.onEvent(generation, event, null); }
        void live() {
            emit(Event.AUTHENTICATED);
            emit(Event.FIRST_FRAME);
            emit(Event.LIVE);
        }
    }

    private ActivityController<RemoteDesktopActivity> open() {
        return build(new Intent(intent)).setup();
    }

    private ActivityController<RemoteDesktopActivity> build(Intent launch) {
        ActivityController<RemoteDesktopActivity> owner = Robolectric.buildActivity(RemoteDesktopActivity.class, launch);
        owner.get().factory = (route, generation) -> {
            Fake session = new Fake(owner.get(), generation);
            session.route = route;
            sessions.add(session);
            return session;
        };
        return owner;
    }

    @Test public void machinePreferencesAreBoundedAndIsolated() {
        DesktopWebView.ToolbarPreferences a = new DesktopWebView.ToolbarPreferences(context,".a",null);
        DesktopWebView.ToolbarPreferences b = new DesktopWebView.ToolbarPreferences(context,".b",null);
        a.saveView(true,"free,3000000,trackpad",700000,500000);
        a.saveView(false,"fit,1000000,direct",500000,500000);
        a.savePadSize(true,37);a.savePadSize(false,61);
        a.savePadSize(false,200);
        assertEquals("700000,500000",a.centerFor(true));
        assertEquals("fit,1000000,direct",a.geometryFor(false));
        assertEquals(37,a.padSize(true));assertEquals(61,a.padSize(false));
        assertEquals(0,b.padSize(false));
        String tag="0123456789abcdef01234567";
        a.saveAppCombos(tag,"Cmd+Shift+S");a.saveAppCombos(tag,"bad-key");
        assertEquals("Cmd+Shift+S",a.appCombos(tag));
        assertEquals("",b.appCombos(tag));
        a.saveCenter(830000,175000);
        a.saveCenter(-1,0);
        a.saveAcceleration(17);
        a.saveAcceleration(21);
        a.saveShortcuts("Cmd+C,Ctrl+C");
        a.saveShortcuts("text with spaces");
        assertEquals("830000,175000",a.center());
        assertEquals("500000,500000",b.center());
        assertEquals(17,a.acceleration());
        assertEquals("Cmd+C,Ctrl+C",a.shortcuts());
        a.saveMachine("free,2100000,trackpad");
        a.saveMachine("original,2000000,pan");
        a.saveMachine("free,64000001,direct");
        a.saveQuality("text");
        a.saveQuality("invalid");
        a.saveTray(false,"posk:1011:01");
        a.saveTray(false,"ssss:1111:11");
        a.saveTray(true,"ksop:1000:10");
        assertEquals("posk:1011:01",a.tray(false));
        assertEquals("ksop:1000:10",a.tray(true));
        assertEquals("ksop:1111:11",b.tray(false));
        a.saveDisplay(2);
        a.saveDisplay(9);
        assertEquals("free,2100000,trackpad",a.loadMachine());
        assertEquals("text",a.quality());
        assertEquals(2,a.display());
        assertEquals("",b.loadMachine());
        assertEquals("network",b.quality());
        assertEquals(0,b.display());
    }

    @Test public void renewalReservesSpaceOutsideDesktopControls() {
        try (ActivityController<RemoteDesktopActivity> owner=open()) {
            Fake old=sessions.get(0);
            old.live();
            shadowOf(Looper.getMainLooper()).idleFor(19,TimeUnit.MINUTES);
            View button=tag(owner.get(),"desktop_renew");
            android.view.ViewGroup root=owner.get().findViewById(android.R.id.content);
            View desktop=ReflectionHelpers.getField(owner.get(),"content");
            for(int[] size:new int[][]{{320,640},{640,320},{280,420}}) {
                root.measure(View.MeasureSpec.makeMeasureSpec(size[0],View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(size[1],View.MeasureSpec.EXACTLY));
                root.layout(0,0,size[0],size[1]);
                android.graphics.Rect a=new android.graphics.Rect(),b=new android.graphics.Rect();
                button.getDrawingRect(a);desktop.getDrawingRect(b);
                root.offsetDescendantRectToMyCoords(button,a);
                root.offsetDescendantRectToMyCoords(desktop,b);
                assertTrue(a.toString(),a.height()>=48 && a.left>=0 && a.right<=size[0]);
                assertTrue(b.toString(),b.height()>size[1]/2);
                assertFalse(a+" overlaps "+b,android.graphics.Rect.intersects(a,b));
            }
        }
    }

    @Test public void renewalStartsFreshSessionWithoutExtendingOldLease() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old=sessions.get(0);
            old.live();
            shadowOf(Looper.getMainLooper()).idleFor(19,TimeUnit.MINUTES);
            tag(owner.get(),"desktop_renew").performClick();
            assertTrue(owner.get().isFinishing());
            assertEquals(1,old.closes);
            Intent next=shadowOf(owner.get()).getNextStartedActivity();
            assertEquals("office",next.getStringExtra("shortcut"));
            assertFalse(next.hasExtra("transport"));
        }
    }

    @Test public void reconnectGraceAndStaleCallbacks() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            old.listener.connectivity(old.generation, false);
            assertFalse(old.enabled);
            shadowOf(Looper.getMainLooper()).idleFor(2999, TimeUnit.MILLISECONDS);
            old.listener.connectivity(old.generation, true);
            assertFalse(old.enabled);
            assertNull(old.resumed);
            old.listener.recoveredFrame(old.generation);
            assertFalse(old.enabled);
            old.resumed.accept(true);
            assertTrue(old.enabled);
            old.listener.connectivity(old.generation, false);
            shadowOf(Looper.getMainLooper()).idleFor(3000, TimeUnit.MILLISECONDS);
            old.cleared.accept(Fake.VIEW);
            old.emit(Event.CLOSED);
            assertFalse(owner.get().isFinishing());
            shadowOf(Looper.getMainLooper()).idleFor(1000, TimeUnit.MILLISECONDS);
            assertEquals(2, sessions.size());
            Fake replacement = sessions.get(1);
            replacement.live();
            assertFalse(replacement.enabled);
            replacement.resumed.accept(true);
            assertTrue(replacement.enabled);
            assertFalse(old.enabled);
            assertEquals(1, old.closes);
        }
    }

    @Test public void secondNetworkLossCanRetireOnlyAnUnsubmittedAuthentication() {
        for (boolean preparing : new boolean[]{true, false}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = open()) {
                Fake old = sessions.get(0);
                old.live();
                old.listener.connectivity(old.generation, false);
                shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
                Fake candidate = sessions.get(1);
                candidate.beforeProof = preparing;
                ReflectionHelpers.setField(candidate.listener, "scope",
                    new com.termux.app.mobile.desktop.credential.DesktopCredentialScope(
                        "office", "host", "user",
                        com.termux.app.mobile.desktop.credential.DesktopCredentialType.WEBRTC));
                android.net.ConnectivityManager.NetworkCallback callback =
                    ReflectionHelpers.getField(owner.get(), "observer");
                callback.onLost(ReflectionHelpers.getField(owner.get(), "network"));
                shadowOf(Looper.getMainLooper()).idle();
                shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
                assertEquals(!preparing, owner.get().isFinishing());
                assertEquals(preparing ? 3 : 2, sessions.size());
                assertEquals(1, candidate.closes);
                assertFalse(candidate.enabled);
            }
        }
    }

    @Test public void reconnectRepeatedLossAndMissingSnapshot() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            old.listener.connectivity(old.generation, false);
            shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            Fake candidate = sessions.get(1);
            android.net.ConnectivityManager.NetworkCallback callback =
                ReflectionHelpers.getField(owner.get(), "observer");
            callback.onLost(ReflectionHelpers.getField(owner.get(), "network"));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, candidate.closes);
            candidate.live();
            assertFalse(candidate.enabled);
            DesktopReconnect budget = ReflectionHelpers.getField(owner.get(), "recovery");
            assertEquals(2, budget.attempts);
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertEquals(2, sessions.size());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            Fake next = sessions.get(2);
            next.live();
            assertFalse(next.enabled);
            assertNotNull(next.resumed);
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
            assertTrue(owner.get().isFinishing());
            next.resumed.accept(true);
            assertFalse(next.enabled);
        }
    }

    @Test public void vncAdviceRequiresLiveSession() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            RemoteDesktopActivity activity = owner.get();
            ReflectionHelpers.setField(activity, "route", Route.VNC);
            for (ProbeResult probe : new ProbeResult[]{ProbeResult.UNAVAILABLE, ProbeResult.TIMEOUT}) {
                ReflectionHelpers.setField(activity, "probeResult", probe);
                ReflectionHelpers.setField(activity, "stage", Event.CONNECTING);
                assertFalse(activity.healthReport().contains("兼容画面可用"));
                ReflectionHelpers.setField(activity, "stage", Event.FAILED);
                ReflectionHelpers.setField(activity, "error", "SSH_UNAVAILABLE");
                String report = activity.healthReport();
                assertFalse(report.contains("兼容画面可用"));
                assertTrue(report.contains("SSH · 连接失败"));
                assertTrue(report.contains("主机地址"));
                ReflectionHelpers.setField(activity, "stage", Event.LIVE);
                assertTrue(activity.healthReport().contains("兼容画面可用"));
            }
        }
    }

    @Test public void recoveryWaitsForRelayWithinOriginalRetryBudget() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            old.listener.connectivity(old.generation, false);
            shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS);
            for (int i = 1; i <= 5; i++) {
                shadowOf(Looper.getMainLooper()).idleFor(1 << (i - 1), TimeUnit.SECONDS);
                Fake retry = sessions.get(i);
                assertFalse(retry.enabled);
                retry.listener.onLocalFailure(retry.generation, RemoteDesktopTransport.LocalFailure.RELAY);
                assertEquals(1, retry.closes);
            }
            shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.SECONDS);
            assertEquals(6, sessions.size());
        }
    }

    @Test public void recoveryRetriesTransientDialButStopsAtTrustFailure(){
        try(ActivityController<RemoteDesktopActivity> owner=open()){
            Fake old=sessions.get(0);
            old.live();
            old.listener.connectivity(old.generation,false);
            shadowOf(Looper.getMainLooper()).idleFor(3,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
            Fake retry=sessions.get(1);
            retry.listener.onLocalFailure(retry.generation,RemoteDesktopTransport.LocalFailure.SSH_UNAVAILABLE);
            shadowOf(Looper.getMainLooper()).idleFor(2,TimeUnit.SECONDS);
            Fake next=sessions.get(2);
            next.listener.onLocalFailure(next.generation,RemoteDesktopTransport.LocalFailure.HOST_KEY_REJECTED);
            shadowOf(Looper.getMainLooper()).idleFor(30,TimeUnit.SECONDS);
            assertEquals(3,sessions.size());
        }
    }

    @Test public void vncTunnelClosedDuringBackgroundNetworkChangeResumesWithInputGated() {
        try (ActivityController<RemoteDesktopActivity> owner =
                 build(RemoteDesktopActivity.intent(context,"office",true,Route.VNC)).setup()) {
            Fake old = sessions.get(0);
            old.live();
            owner.pause();
            ReflectionHelpers.setField(owner.get(), "network",
                ReflectionHelpers.callConstructor(android.net.Network.class,
                    ReflectionHelpers.ClassParameter.from(int.class, 65001)));
            old.listener.onLocalFailure(old.generation, RemoteDesktopTransport.LocalFailure.CLOSED);
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS);
            assertEquals(1, sessions.size());
            owner.resume();
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
            assertEquals(2, sessions.size());
            Fake next = sessions.get(1);
            assertEquals(Route.VNC, next.route);
            assertFalse(next.enabled);
            next.live();
            assertFalse(next.enabled);
            next.resumed.accept(true);
            assertTrue(next.enabled);
        }
    }

    @Test public void vncCloseWithoutNetworkChangeRemainsStopped() {
        try (ActivityController<RemoteDesktopActivity> owner =
                 build(RemoteDesktopActivity.intent(context,"office",true,Route.VNC)).setup()) {
            Fake old = sessions.get(0);
            old.live();
            owner.pause();
            old.listener.onLocalFailure(old.generation, RemoteDesktopTransport.LocalFailure.CLOSED);
            owner.resume();
            shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS);
            assertEquals(1, sessions.size());
            assertFalse(old.enabled);
        }
    }

    @Test public void vncNetworkLossJustAfterEofRecoversOnlyWithinGrace() {
        for (long delay : new long[]{250, DesktopReconnect.GRACE + 100}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner =
                     build(RemoteDesktopActivity.intent(context,"office",true,Route.VNC)).setup()) {
                Fake old = sessions.get(0);
                old.live();
                owner.pause();
                old.listener.onLocalFailure(old.generation, RemoteDesktopTransport.LocalFailure.CLOSED);
                shadowOf(Looper.getMainLooper()).idleFor(delay, TimeUnit.MILLISECONDS);
                ReflectionHelpers.setField(owner.get(), "network",
                    ReflectionHelpers.callConstructor(android.net.Network.class,
                        ReflectionHelpers.ClassParameter.from(int.class, 65002)));
                owner.resume();
                shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
                assertEquals(delay < DesktopReconnect.GRACE ? 2 : 1, sessions.size());
                assertFalse(old.enabled);
                assertEquals(1, old.closes);
            }
        }
    }

    @Test public void webRtcSshExitNeedsNetworkEvidenceAndGatesReplacement() throws Exception {
        for (int status : new int[]{0, 1, 255}) {
            Process child = new ProcessBuilder("sh", "-c", "exit " + status).start();
            child.waitFor();
            assertEquals(status == 255, WebRtcTransport.sshTransportLost(child));
        }
        for (int order : new int[]{-1, 0, 1}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = open()) {
                Fake old = sessions.get(0);
                old.live();
                android.net.ConnectivityManager.NetworkCallback callback =
                    ReflectionHelpers.getField(owner.get(), "observer");
                android.net.Network net = ReflectionHelpers.getField(owner.get(), "network");
                ReflectionHelpers.setField(owner.get(), "vpnBearer", 1);
                android.net.NetworkCapabilities cell = new android.net.NetworkCapabilities();
                shadowOf(cell).addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN);
                shadowOf(cell).addTransportType(android.net.NetworkCapabilities.TRANSPORT_CELLULAR);
                if (order < 0) callback.onCapabilitiesChanged(net, cell);
                shadowOf(Looper.getMainLooper()).idle();
                old.listener.onLocalFailure(old.generation, RemoteDesktopTransport.LocalFailure.CLOSED);
                if (order > 0) callback.onCapabilitiesChanged(net, cell);
                shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
                assertFalse(old.enabled);
                assertEquals(order == 0 ? 1 : 2, sessions.size());
                if (order != 0) assertFalse(sessions.get(1).enabled);
            }
        }
    }

    @Test public void reconnectSuspendsUntilForeground() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            old.listener.connectivity(old.generation, false);
            shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS);
            owner.pause();
            shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS);
            assertEquals(1, sessions.size());
            assertFalse(old.enabled);
            assertEquals(1, old.closes);
            assertFalse(owner.get().isFinishing());
            owner.resume();
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
            assertEquals(2, sessions.size());
        }
    }

    @Test public void reconnectStopsOnRevocationOrUnknownCloseDuringGrace() {
        for (Failure failure : new Failure[]{Failure.ACCESSIBILITY_PERMISSION_REVOKED, null}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = open()) {
                Fake old = sessions.get(0);
                old.live();
                old.listener.connectivity(old.generation, false);
                if (failure == null) old.emit(Event.CLOSED);
                else fail(old, failure);
                shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.SECONDS);
                assertEquals(1, sessions.size());
                assertFalse(old.enabled);
            }
        }
    }

    @Test public void reconnectDefaultLossWithEditedTargetStops() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            android.net.ConnectivityManager.NetworkCallback callback =
                ReflectionHelpers.getField(owner.get(), "observer");
            callback.onLost(ReflectionHelpers.getField(owner.get(), "network"));
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(old.enabled);
            new ConnectionShortcutRepository(context).save(new ConnectionShortcut("office","Office","other","user"));
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertTrue(owner.get().isFinishing());
            assertEquals(1, sessions.size());
        }
    }

    private void diagnosticAction(RemoteDesktopActivity activity, int index) {
        tag(activity, "desktop_details").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        shadowOf(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(index);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private byte[] pick(RemoteDesktopActivity activity, int index) throws Exception {
        diagnosticAction(activity, index);
        org.robolectric.shadows.ShadowActivity.IntentForResult pick = shadowOf(activity).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, pick.intent.getAction());
        assertEquals("application/zip", pick.intent.getType());
        android.net.Uri uri = android.net.Uri.parse("content://diagnostics/test" + index);
        CountDownLatch closed = new CountDownLatch(1);
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream() {
            @Override public void close() { closed.countDown(); }
        };
        shadowOf(context.getContentResolver()).registerOutputStream(uri, output);
        activity.onActivityResult(pick.requestCode, android.app.Activity.RESULT_OK, new Intent().setData(uri));
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        return output.toByteArray();
    }

    private String events(byte[] archive) throws Exception {
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(
                new java.io.ByteArrayInputStream(archive))) {
            assertEquals("manifest.json", zip.getNextEntry().getName());
            assertEquals("events.jsonl", zip.getNextEntry().getName());
            String text = new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertNull(zip.getNextEntry());
            return text;
        }
    }

    @Test public void pickerScopesAndConfirmedDeletion() throws Exception {
        DesktopLogStore store = DesktopLogStore.get(context);
        String older = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
        DesktopLogEvent priorDay =
            DesktopLogEvent.builder(System.currentTimeMillis() - 90_000_000, 1,
                DesktopLogEvent.Level.INFO,
                DesktopLogEvent.Component.SESSION,
                DesktopLogEvent.Event.START, older).build();
        ReflectionHelpers.callInstanceMethod(store, "append", ReflectionHelpers.ClassParameter.from(
            DesktopLogEvent.class, priorDay));
        String other;
        try (DesktopSessionLog prior =
                DesktopSessionLog.start(store, "hidden")) {
            other = prior.sessionId;
        }
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            RemoteDesktopActivity activity = owner.get();
            String id = sessions.get(0).listener.diagnostics().sessionId;
            byte[] archive = pick(activity, 0);
            String current = events(archive);
            assertTrue(current.contains(id));
            assertFalse(current.contains(other) || current.contains("office") || current.contains("hidden"));
            java.nio.file.Path folder = java.nio.file.Paths.get("build", "test-diagnostics");
            java.nio.file.Files.createDirectories(folder);
            java.nio.file.Files.write(folder.resolve("phone.zip"), archive);
            String launched = WebRtcTransport.launchCommand(true, id).split("VG_SESSION_ID=")[1].split(" ")[0];
            java.nio.file.Files.write(folder.resolve("launch.id"), launched.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            diagnosticAction(activity, 3);
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            String day = events(pick(activity, 1));
            assertTrue(day.contains(other) && day.contains(id));
            assertFalse(day.contains(older));
            diagnosticAction(activity, 3);
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!events(pick(activity, 1)).isEmpty()) assertTrue(System.nanoTime() < deadline);
        }
    }

    @Test public void rejectedProbeStopsWithTypedCode() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            owner.get().probe = (target, control) -> ProbeResult.HOST_KEY_REJECTED;
            owner.setup();
            awaitSelection(owner.get());
            assertTrue(sessions.isEmpty());
            String records = events(pick(owner.get(), 0));
            assertTrue(records.contains("CLASSIFICATION") && records.contains("HOST_KEY_REJECTED") && records.contains("STOP"));
        }
    }

    @Test public void rejectedSshKeyProbeStopsWithTypedCode() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            owner.get().probe = (target, control) -> ProbeResult.SSH_KEY_REJECTED;
            owner.setup();
            awaitSelection(owner.get());
            assertTrue(sessions.isEmpty());
            String records = events(pick(owner.get(), 0));
            for (String event : new String[]{"CLASSIFICATION", "STOP"}) {
                assertTrue(records, records.lines().anyMatch(line ->
                    line.contains(event) && line.contains("SSH_KEY_REJECTED")));
            }
        }
    }

    @Test public void failedLogWritesDoNotBlockLiveInputOrFallback() {
        DesktopLogStore previous = DesktopLogStore.get(context);
        DesktopLogStore broken = FailingWriter.store(context);
        ReflectionHelpers.setStaticField(DesktopLogStore.class, "instance", broken);
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake first = sessions.get(0);
            first.live();
            assertTrue(first.enabled);
            fail(first, Failure.ICE_DIRECT_FAILED);
            Fake next = sessions.get(1);
            assertEquals(Route.VNC, next.route);
            next.live();
            assertTrue(next.enabled);
            assertTrue(broken.dropped() > 0);
        } finally {
            ReflectionHelpers.setStaticField(DesktopLogStore.class, "instance", previous);
        }
    }

    @Test public void desktopAllowsScreenshotsAndKeepsInputAcrossRotation() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            RemoteDesktopActivity activity = owner.get();
            ActivityInfo info = context.getPackageManager().getActivityInfo(intent.getComponent(), 0);
            assertFalse(info.exported);
            for (String name : new String[]{"VncActivity", "DesktopActivity"}) {
                assertThrows(PackageManager.NameNotFoundException.class, () ->
                    context.getPackageManager().getActivityInfo(new android.content.ComponentName(context,
                        "com.termux.app.mobile.runtime." + name), 0));
            }
            assertEquals(0, activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
            assertTrue((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);
            Fake first = sessions.get(0);
            assertFalse(first.enabled);
            first.live();
            assertTrue(first.enabled);
            Configuration landscape = new Configuration(activity.getResources().getConfiguration());
            landscape.orientation = Configuration.ORIENTATION_LANDSCAPE;
            owner.configurationChange(landscape);
            assertSame(activity, owner.get());
            assertEquals(1, sessions.size());
            assertEquals(1, first.starts);
            assertEquals(1, first.enables);
            assertTrue(first.view.isShown());
        }
        assertEquals(1, sessions.get(0).closes);
    }

    @Test public void staleEventsCannotOwnInputOrCloseAnUnrelatedGeneration() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake first = sessions.get(0);
            first.live();
            owner.get().restart(Route.VNC, true);
            Fake next = sessions.get(1);
            assertTrue(next.generation > first.generation);
            assertFalse(first.enabled);
            assertNull(first.view.getParent());
            assertEquals(1, first.closes);
            assertTrue(next.view.isShown());
            first.live();
            next.listener.onEvent(first.generation, Event.LIVE, null);
            first.emit(Event.CLOSED);
            assertFalse(next.enabled);
            assertFalse(owner.get().isFinishing());
            next.live();
            next.emit(Event.LIVE);
            assertEquals(1, next.enables);
            next.emit(Event.FAILED);
            next.live();
            assertFalse(next.enabled);
            assertEquals(1, next.closes);
            owner.get().finish();
        }
        assertEquals(1, sessions.get(0).closes);
        assertEquals(1, sessions.get(1).closes);
    }

    @Test public void backgroundDisablesAndClearsLiveInputUntilResume() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake live = sessions.get(0);
            live.live();
            owner.pause().stop();
            live.emit(Event.LIVE);
            assertFalse(live.enabled);
            assertEquals(1, live.clears);
            assertEquals(0, live.closes);
            owner.restart().start().resume();
            assertTrue(live.enabled);
            assertEquals(1, live.starts);
            live.emit(Event.CLOSED);
            assertTrue(owner.get().isFinishing());
            assertEquals(1, live.closes);
        }
    }

    @Test public void pauseDuringAuthenticationRetiresTransportAndIgnoresLateSuccess() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake pending = sessions.get(0);
            pending.emit(Event.AUTH_REQUIRED);
            owner.pause();
            pending.live();
            owner.resume();
            assertFalse(pending.enabled);
            assertEquals(1, pending.closes);
        }
    }

    @Test public void recreationStartsWithAnEmptyPromptAndNoCredentialInStateOrIntent() {
        String marker = "test-secret-marker";
        Bundle state = new Bundle();
        try (ActivityController<RemoteDesktopActivity> owner =
                Robolectric.buildActivity(RemoteDesktopActivity.class, intent).setup()) {
            CredentialFixture.awaitVault();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            EditText field = dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
            field.setText(marker);
            owner.saveInstanceState(state);
            Parcel parcel = Parcel.obtain();
            try {
                parcel.writeBundle(state);
                assertFalse(new String(parcel.marshall(), java.nio.charset.StandardCharsets.UTF_16LE).contains(marker));
            } finally { parcel.recycle(); }
            assertFalse(owner.get().getIntent().toUri(0).contains(marker));
            owner.pause().stop().destroy();
            assertEquals(0, field.length());
        }
        try (ActivityController<RemoteDesktopActivity> owner =
                Robolectric.buildActivity(RemoteDesktopActivity.class, intent).setup(state)) {
            CredentialFixture.awaitVault();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            EditText fresh = dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
            assertEquals(0, fresh.length());
        }
    }

    @Test public void inputRequiresTheCurrentAuthenticatedFirstFrame() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake session = sessions.get(0);
            session.emit(Event.LIVE);
            assertFalse(session.enabled);
            session.emit(Event.AUTHENTICATED);
            session.listener.onEvent(session.generation - 1, Event.FIRST_FRAME, null);
            session.emit(Event.LIVE);
            assertFalse(session.enabled);
            session.emit(Event.FIRST_FRAME);
            session.emit(Event.LIVE);
            assertTrue(session.enabled);
        }
    }

    private boolean control(Intent launch, Bundle state) {
        ActivityController<RemoteDesktopActivity> owner = Robolectric.buildActivity(
            RemoteDesktopActivity.class, new Intent(launch));
        try {
            if (state == null) owner.setup();
            else owner.setup(new Bundle(state));
            return org.robolectric.util.ReflectionHelpers.getField(owner.get(), "control");
        } finally { owner.close(); }
    }

    @Test public void controlRequiresCurrentProcessAndUnambiguousSavedModeAndRoute() {
        Intent launch = RemoteDesktopActivity.intent(context,"office",true,Route.VNC);
        Bundle valid = new Bundle();
        try (ActivityController<RemoteDesktopActivity> owner =
                 Robolectric.buildActivity(RemoteDesktopActivity.class, new Intent(launch)).setup()) {
            assertTrue((boolean) org.robolectric.util.ReflectionHelpers.getField(owner.get(), "control"));
            owner.saveInstanceState(valid);
        }
        assertTrue(control(launch, valid));
        assertFalse(control(launch, new Bundle()));
        Intent missing = new Intent(launch);
        missing.removeExtra("desktopProcess");
        assertFalse(control(missing, null));
        assertFalse(control(missing, valid));
        Intent stale = new Intent(launch).putExtra("desktopProcess","another-process");
        assertFalse(control(stale, null));
        assertFalse(control(stale, valid));
        Bundle broken = new Bundle(valid);
        broken.putString("desktopRoute","unknown");
        assertFalse(control(launch, broken));
        broken = new Bundle(valid);
        broken.remove("desktopControl");
        assertFalse(control(launch, broken));
        assertFalse(control(RemoteDesktopActivity.intent(context,"office",false,Route.VNC), valid));
        assertFalse(control(new Intent(launch).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), null));
    }
    private TextView tag(RemoteDesktopActivity activity, String name) {
        return activity.getWindow().getDecorView().findViewWithTag(name);
    }

    private void fail(Fake session, Failure reason) {
        session.listener.onEvent(session.generation, Event.FAILED, reason);
        CredentialFixture.awaitVault();
    }

    @Test public void retiringLiveInputKeepsOnlyTheOldFrameUntilAuthenticatedReplacement() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            assertTrue(old.enabled);
            fail(old, Failure.ICE_DIRECT_FAILED);
            assertEquals(2, sessions.size());
            Fake candidate = sessions.get(1);
            assertEquals(Route.VNC, candidate.route);
            assertCorrelation(old, candidate, "FALLBACK");
            assertFalse(old.enabled);
            assertEquals(1, old.clears);
            assertEquals(1, old.freezes);
            assertFalse(tag(owner.get(), "desktop_tip").isShown());
            assertEquals(0, old.closes);
            assertTrue(old.view.isShown());
            // The renderer needs animation frames. Keep its laid-out view behind an opaque cover.
            android.view.ViewGroup layers = (android.view.ViewGroup)old.view.getParent();
            assertTrue(candidate.view.isShown());
            assertTrue(layers.indexOfChild(candidate.view) < layers.indexOfChild(old.view));
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                candidate.view.getImportantForAccessibility());
            old.live();
            old.emit(Event.CLOSED);
            candidate.emit(Event.FIRST_FRAME);
            candidate.emit(Event.LIVE);
            assertFalse(old.enabled);
            assertFalse(candidate.enabled);
            assertEquals(0, old.closes);
            candidate.emit(Event.AUTHENTICATED);
            candidate.emit(Event.DESKTOP_READY);
            assertTrue(old.view.isShown());
            candidate.emit(Event.FIRST_FRAME);
            assertEquals(1, old.closes);
            assertNull(old.view.getParent());
            assertTrue(candidate.view.isShown());
            assertFalse(candidate.enabled);
            candidate.emit(Event.LIVE);
            assertTrue(candidate.enabled);
            assertEquals("已使用兼容连接", tag(owner.get(), "desktop_tip").getText());
            fail(candidate, Failure.PASSWORD_REJECTED);
            assertFalse(candidate.enabled);
            assertEquals(2, sessions.size());
        }
        for (Fake session : sessions) assertEquals(1, session.closes);
    }

    @Test public void failedCandidateKeepsFrameWithExplicitRetryAndStopAndNeverResumesOldInput() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.live();
            fail(old, Failure.USER_SESSION_LOCKED);
            assertEquals(2, sessions.size());
            fail(sessions.get(1), null);
            owner.pause().resume();
            assertTrue(old.view.isShown());
            assertFalse(old.enabled);
            assertEquals(0, old.closes);
            assertTrue(tag(owner.get(), "desktop_retry").isShown());
            tag(owner.get(), "desktop_retry").performClick();
            assertEquals(Route.VNC, sessions.get(2).route);
            assertTrue(old.view.isShown());
            fail(sessions.get(2), Failure.PASSWORD_REJECTED);
            assertEquals(3, sessions.size());
            tag(owner.get(), "desktop_stop").performClick();
            assertTrue(owner.get().isFinishing());
            for (Fake session : sessions) assertEquals(1, session.closes);
        }
    }

    @Test public void fallbackBeforeFirstFrameHasProgressAndBudgetSurvivesRestartAndRecreation() {
        Bundle saved = new Bundle();
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            fail(old, Failure.CAPTURE_START_FAILED);
            assertEquals(2, sessions.size());
            assertEquals(1, old.closes);
            assertEquals(0, old.freezes);
            assertTrue(tag(owner.get(), "desktop_loading").isShown());
            owner.saveInstanceState(saved);
        }
        try (ActivityController<RemoteDesktopActivity> restored = build(intent).setup(saved)) {
            assertEquals(Route.VNC, sessions.get(2).route);
            restored.get().restart(Route.WEBRTC, true);
            Fake upgraded = sessions.get(3);
            upgraded.live();
            fail(upgraded, Failure.ICE_DIRECT_FAILED);
            assertEquals(4, sessions.size());
            assertEquals(1, upgraded.closes);
            assertFalse(upgraded.enabled);
        }
    }

    @Test public void securityAndUnknownFailuresNeverStartAnotherTransport() {
        for (Failure reason : new Failure[]{Failure.DEVICE_PROOF_REJECTED, Failure.HOST_KEY_REJECTED,
                Failure.PASSWORD_REJECTED, Failure.KEYCHAIN_LOCKED, null}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = open()) {
                fail(sessions.get(0), reason);
                assertEquals(1, sessions.size());
                assertEquals(1, sessions.get(0).closes);
                assertFalse(owner.get().isFinishing());
            }
        }
    }

    private CredentialFixture fallbackCredentials(RemoteDesktopActivity activity) {
        CredentialFixture fixture = new CredentialFixture(activity);
        Object current = ReflectionHelpers.getField(activity, "current");
        ReflectionHelpers.setField(current, "credentials", fixture.controller);
        return fixture;
    }

    private final DesktopCredentialScope mac = new DesktopCredentialScope(
        "office", "host", "user", DesktopCredentialType.MAC_LOGIN);

    @Test public void savedMacPasswordRequiresUnlockAndNeverReusesWebPassword() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            new CredentialFixture(owner.get()).seed(mac);
            Fake old = sessions.get(0);
            old.live();
            fail(old, Failure.USER_SESSION_LOCKED);
            assertEquals(2, sessions.size());
            CredentialFixture fixture = fallbackCredentials(owner.get());
            Fake next = sessions.get(1);
            next.requestMac();
            assertTrue(old.view.isShown());
            assertNull(next.lease);
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
            fixture.confirm();
            assertNotNull(next.lease);
            assertTrue(next.listener.credentialResult(next.generation, next.lease, false));
            // The VNC page reports a consumed typed credential result, then a generic stop.
            fail(next, null);
            assertTrue(details(owner.get()).contains("PASSWORD_REJECTED"));
            assertEquals(DesktopCredentialStatus.NEEDS_UPDATE, fixture.vault.status(mac));
            assertEquals(2, sessions.size());
            assertTrue(old.view.isShown());
        }
    }

    @Test public void missingOrStaleMacPasswordPromptsOnceOverFrameAndCannotSubmitOldValue() {
        for (boolean stale : new boolean[]{false, true}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = open()) {
                CredentialFixture seed = new CredentialFixture(owner.get());
                seed.seed(new DesktopCredentialScope("office","host","user",DesktopCredentialType.WEBRTC));
                if (stale) {
                    seed.seed(mac);
                    assertTrue(seed.vault.markRejected(mac));
                }
                Fake old = sessions.get(0);
                old.live();
                fail(old, Failure.DISPLAY_UNAVAILABLE);
                assertEquals(2, sessions.size());
                fallbackCredentials(owner.get());
                Fake next = sessions.get(1);
                next.requestMac();
                AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
                next.requestMac();
                assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog());
                assertTrue(dialog.isShowing());
                assertTrue(old.view.isShown());
                assertFalse(old.enabled);
                assertNull(next.lease);
                EditText password = dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
                assertEquals(0, password.length());
                assertEquals(stale, shadowOf(dialog).getMessage().toString().contains("保存的密码已失效"));
                owner.pause();
                assertFalse(dialog.isShowing());
                owner.resume();
                assertFalse(old.enabled);
                assertTrue(tag(owner.get(), "desktop_retry").isShown());
                assertEquals(2, sessions.size());
            }
        }
    }

    @Test public void damagedMacRecordDoesNotPromptOrAuthenticate() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            CredentialFixture seed = new CredentialFixture(owner.get());
            seed.damage(owner.get(), mac);
            Fake old = sessions.get(0);
            old.live();
            fail(old, Failure.ICE_DIRECT_FAILED);
            assertEquals(2, sessions.size());
            fallbackCredentials(owner.get());
            Fake next = sessions.get(1);
            next.requestMac();
            assertNull(next.lease);
            assertEquals(DesktopCredentialController.Failure.RECOVERY, next.problem);
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
            fail(next, null);
            assertTrue(tag(owner.get(), "desktop_loading").getText().toString().contains("恢复"));
            assertTrue(old.view.isShown());
        }
    }

    private void awaitSelection(RemoteDesktopActivity activity) throws Exception {
        Thread worker = ReflectionHelpers.getField(activity, "selection");
        if (worker != null) {
            worker.join(4000);
            assertFalse(worker.isAlive());
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    private String details(RemoteDesktopActivity activity) {
        tag(activity, "desktop_details").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(0, dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        String message = shadowOf(dialog).getMessage().toString();
        dialog.dismiss();
        for (String forbidden : new String[]{"host", "user", "Office", "office", "SDP", "candidate:", "password"})
            assertFalse(message, message.contains(forbidden));
        return message;
    }

    @Test public void automaticEntryRoutesEveryProbeAndExposesOnlySafeDetails() throws Exception {
        for (ProbeResult result : ProbeResult.values()) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner =
                    build(RemoteDesktopActivity.intent(context, "office", true))) {
                RemoteDesktopActivity activity = owner.get();
                boolean[] backgroundControl = new boolean[1];
                activity.probe = (target, control) -> {
                    backgroundControl[0] = control && "office".equals(target.getId())
                        && Thread.currentThread() != Looper.getMainLooper().getThread();
                    return result;
                };
                owner.setup();
                awaitSelection(activity);
                assertTrue(result.name(), backgroundControl[0]);
                assertFalse(activity.getIntent().hasExtra("transport"));
                String message = details(activity);
                assertTrue(message, message.contains(result.name()));
                switch (result) {
                    case HOST_KEY_REJECTED: case SSH_KEY_REJECTED: case CANCELLED: case UPDATE_REQUIRED:
                        assertTrue(sessions.isEmpty());
                        assertTrue(tag(activity, "desktop_loading").isShown());
                        break;
                    default:
                        assertEquals(1, sessions.size());
                        boolean ready = result == ProbeResult.READY;
                        assertEquals(ready ? Route.WEBRTC : Route.VNC, sessions.get(0).route);
                        sessions.get(0).live();
                        assertEquals(ready ? "已使用低延迟连接" : "已使用兼容连接", tag(activity, "desktop_tip").getText());
                        message = details(activity);
                        assertTrue(message, message.contains(ready ? "WebRTC" : "VNC"));
                        assertTrue(message, message.contains("LIVE"));
                }
            }
        }
    }

    @Test public void slowProbeHasNonblockingTimedTipAndIgnoresLateReadinessAfterPause() throws Exception {
        CountDownLatch begun = new CountDownLatch(1), cancelled = new CountDownLatch(1);
        try (ActivityController<RemoteDesktopActivity> owner =
                build(RemoteDesktopActivity.intent(context, "office", true))) {
            RemoteDesktopActivity activity = owner.get();
            activity.probe = (target, control) -> {
                begun.countDown();
                try { cancelled.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { cancelled.countDown(); }
                return ProbeResult.READY;
            };
            owner.setup();
            assertTrue(begun.await(2, TimeUnit.SECONDS));
            TextView tip = tag(activity, "desktop_tip");
            assertEquals("正在选择最佳连接方式…", tip.getText());
            assertFalse(tip.isFocusable() || tip.isClickable());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, tip.getImportantForAccessibility());
            assertTrue(tip.isShown());
            shadowOf(Looper.getMainLooper()).idleFor(2500, TimeUnit.MILLISECONDS);
            assertFalse(tip.isShown());
            assertTrue(tag(activity, "desktop_loading").isShown());
            Thread first = ReflectionHelpers.getField(activity, "selection");
            owner.pause();
            assertTrue(cancelled.await(2, TimeUnit.SECONDS));
            first.join(1000);
            activity.probe = (target, control) -> ProbeResult.LOGIN_WINDOW;
            owner.resume();
            awaitSelection(activity);
            assertEquals(1, sessions.size());
            assertEquals(Route.VNC, sessions.get(0).route);
            sessions.get(0).live();
            shadowOf(Looper.getMainLooper()).idleFor(2499, TimeUnit.MILLISECONDS);
            assertTrue(tip.isShown());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS);
            assertFalse(tip.isShown());
        } finally { cancelled.countDown(); }
    }

    @Test public void staleProcessRestartsSelectionAsViewerAndNeverResetsSpentBudget() throws Exception {
        Intent launch = RemoteDesktopActivity.intent(context, "office", true);
        Bundle saved = new Bundle();
        try (ActivityController<RemoteDesktopActivity> owner = build(new Intent(launch))) {
            owner.get().probe = (target, control) -> ProbeResult.READY;
            owner.setup();
            awaitSelection(owner.get());
            fail(sessions.get(0), Failure.CAPTURE_START_FAILED);
            assertEquals(2, sessions.size());
            owner.saveInstanceState(saved);
        }
        launch.putExtra("desktopProcess", "stale");
        try (ActivityController<RemoteDesktopActivity> owner = build(launch)) {
            owner.get().probe = (target, control) -> control ? ProbeResult.LOCKED : ProbeResult.READY;
            owner.setup(saved);
            awaitSelection(owner.get());
            assertFalse(owner.get().getIntent().getBooleanExtra("control", true));
            assertEquals(Route.WEBRTC, sessions.get(2).route);
            fail(sessions.get(2), Failure.ICE_DIRECT_FAILED);
            assertEquals(3, sessions.size());
            assertTrue(details(owner.get()).contains("ICE_DIRECT_FAILED"));
        }
    }

    @Test public void freezeTimeoutDisposesOnlyTheOldViewAndDoesNotLoseProgress() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake old = sessions.get(0);
            old.acknowledgeFreeze = false;
            old.live();
            fail(old, Failure.CAPTURE_START_FAILED);
            assertFalse(old.enabled);
            assertEquals(2, sessions.size());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertEquals(1, old.closes);
            assertTrue(tag(owner.get(), "desktop_loading").isShown());
            old.freezeCallback.accept(true);
            assertNull(old.view.getParent());
            sessions.get(1).live();
            assertTrue(sessions.get(1).enabled);
            assertEquals(1, old.closes);
        }
    }

    @Test public void restoredTipRetainsRemainingDurationAndCannotOutliveItsDeadline() {
        Bundle state = new Bundle();
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            sessions.get(0).live();
            shadowOf(Looper.getMainLooper()).idleFor(1500, TimeUnit.MILLISECONDS);
            owner.saveInstanceState(state);
        }
        try (ActivityController<RemoteDesktopActivity> owner = build(new Intent(intent)).setup(state)) {
            TextView tip = tag(owner.get(), "desktop_tip");
            assertEquals("已使用低延迟连接", tip.getText());
            assertTrue(tip.isShown());
            shadowOf(Looper.getMainLooper()).idleFor(1000, TimeUnit.MILLISECONDS);
            assertFalse(tip.isShown());
            ((ConnectionTipView)tip).show(ConnectionTipView.Tip.OPTIMIZING, 2500);
            assertEquals("桌面已登录，正在优化连接…", tip.getText());
        }
    }

    @Test public void fallbackRestoredWhileMetadataIsPendingCannotLeaveOnlyAnEmptyRoot() {
        Bundle state = new Bundle();
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            Fake first = sessions.get(0);
            first.listener.onEvent(first.generation, Event.FAILED, Failure.RUNTIME_UNAVAILABLE);
            owner.saveInstanceState(state);
        }
        try (ActivityController<RemoteDesktopActivity> owner = build(new Intent(intent)).setup(state)) {
            CredentialFixture.awaitVault();
            assertEquals(2, sessions.size());
            assertEquals(Route.VNC, sessions.get(1).route);
            assertTrue(tag(owner.get(), "desktop_loading").isShown());
        }
    }

    @Test public void selectingRecreationDoesNotResetTipOrTrustMalformedSavedRoute() throws Exception {
        Bundle state = new Bundle();
        Intent launch = RemoteDesktopActivity.intent(context, "office", true);
        CountDownLatch blocked = new CountDownLatch(1);
        try {
            java.util.function.BiFunction<ConnectionShortcut,Boolean,ProbeResult> slow = (target, request) -> {
                try { blocked.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { return ProbeResult.CANCELLED; }
                return ProbeResult.READY;
            };
            try (ActivityController<RemoteDesktopActivity> owner = build(new Intent(launch))) {
                owner.get().probe = slow;
                owner.setup();
                shadowOf(Looper.getMainLooper()).idleFor(1800, TimeUnit.MILLISECONDS);
                owner.saveInstanceState(state);
            }
            try (ActivityController<RemoteDesktopActivity> owner = build(new Intent(launch))) {
                owner.get().probe = slow;
                owner.setup(new Bundle(state));
                assertTrue(owner.get().getIntent().getBooleanExtra("control",false));
                shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS);
                assertFalse(tag(owner.get(),"desktop_tip").isShown());
            }
            state.putString("desktopRoute","bad-route");
            assertFalse(control(launch, state));
            blocked.countDown();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(sessions.isEmpty());
        } finally { blocked.countDown(); }
    }

    @Test public void authenticationFailureCannotGrantInputOnLateFrames() {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            new CredentialFixture(owner.get()).seed(mac);
            Fake first = sessions.get(0);
            fail(first, Failure.LID_CLOSED_NO_DISPLAY);
            Fake next = sessions.get(1);
            CredentialFixture fixture = fallbackCredentials(owner.get());
            next.requestMac();
            fixture.confirm();
            assertTrue(next.listener.credentialResult(next.generation, next.lease, false));
            next.live();
            assertFalse(next.enabled);
        }
    }

    @Test public void hiddenCandidatePreservesAllowlistedSshAndServiceFailuresOverTheCover() {
        for (String[] row : new String[][] {
                {"Host key verification failed", "HOST_KEY_REJECTED", "核实 Mac 主机身份"},
                {"Permission denied (publickey)", "SSH_KEY_REJECTED", "公钥授权"},
                {"administratively prohibited", "SSH_POLICY", "转发策略"},
                {"connect failed: Connection refused", "VNC_SERVICE", "开启屏幕共享"},
                {"unrecognized diagnostic", "SSH_UNAVAILABLE", "SSH 连接"},
                {"", "CLOSED", "连接已断开"}}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = open()) {
                RemoteDesktopActivity activity = owner.get();
                Fake old = sessions.get(0);
                old.live();
                activity.factory = (route, generation) -> new VncTransport(activity,
                    new ConnectionShortcut("office", "Office", "host", "user"), true, generation, () -> {});
                fail(old, Failure.ICE_DIRECT_FAILED);
                VncTransport candidate = ReflectionHelpers.getField(activity, "transport");
                String privateText = "private-machine@internal.example";
                byte[] diagnostic = (privateText + " " + row[0]).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                ReflectionHelpers.callInstanceMethod(candidate, "readErrors",
                    ReflectionHelpers.ClassParameter.from(Process.class, new Process() {
                        @Override public java.io.InputStream getErrorStream() {
                            return new java.io.ByteArrayInputStream(diagnostic);
                        }
                        @Override public java.io.InputStream getInputStream() { throw new AssertionError(); }
                        @Override public java.io.OutputStream getOutputStream() { throw new AssertionError(); }
                        @Override public int waitFor() { throw new AssertionError(); }
                        @Override public int exitValue() { throw new AssertionError(); }
                        @Override public void destroy() { throw new AssertionError(); }
                    }));
                String code = row[0].isEmpty() ? "CLOSED" : ReflectionHelpers.getField(candidate, "problem");
                ReflectionHelpers.callInstanceMethod(candidate, "error", ReflectionHelpers.ClassParameter.from(String.class, code));
                shadowOf(Looper.getMainLooper()).idle();
                String message = tag(activity, "desktop_loading").getText().toString();
                assertTrue(message, message.contains(row[2]));
                String report = details(activity);
                assertTrue(report, report.contains(row[1]));
                assertFalse(report.contains(privateText) || message.contains(privateText));
                assertFalse(report.contains("DEVICE_PROOF_REJECTED"));
                assertTrue(old.view.isShown());
                assertFalse(old.enabled);
                assertEquals(0, old.closes);
                assertTrue(tag(activity, "desktop_retry").isShown());
                assertTrue(tag(activity, "desktop_stop").isShown());
                assertNull(shadowOf(activity).getNextStartedActivity());
            }
        }
    }

    private Fake prepareUpgrade(ActivityController<RemoteDesktopActivity> owner) throws Exception {
        RemoteDesktopActivity activity = owner.get();
        activity.probe = (target, control) -> ProbeResult.LOGIN_WINDOW;
        owner.setup();
        awaitSelection(activity);
        sessions.get(0).live();
        activity.probe = (target, control) -> ProbeResult.READY;
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS);
        awaitSelection(activity);
        CredentialFixture.awaitVault();
        assertEquals(1, sessions.size());
        tag(activity, "desktop_upgrade").performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        EditText password = dialog.getWindow().getDecorView().findViewWithTag("desktop_password");
        password.setText("sample-desktop-password");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Fake candidate = sessions.get(1);
        candidate.listener.requestCredential(candidate.generation, "0123456789abcdef0123456789abcdef", null,
            (lease, name, failure) -> candidate.lease = lease);
        assertTrue(candidate.listener.credentialResult(candidate.generation, candidate.lease, true));
        return candidate;
    }

    private void assertCorrelation(Fake old, Fake candidate, String event) throws Exception {
        String id = old.listener.diagnostics().sessionId;
        assertEquals(id, candidate.listener.diagnostics().sessionId);
        assertTrue(WebRtcTransport.launchCommand(true, id).contains(id));
        assertFalse(WebRtcTransport.launchCommand(true, id + ";secret").contains("secret"));
        java.io.ByteArrayOutputStream archive = new java.io.ByteArrayOutputStream();
        com.termux.app.mobile.desktop.log.DesktopLogExporter.export(
            DesktopLogStore.get(context), archive, 0, Long.MAX_VALUE, id);
        java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(
            new java.io.ByteArrayInputStream(archive.toByteArray()));
        zip.getNextEntry();
        zip.getNextEntry();
        String events = new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(events, events.contains(id) && events.contains(event));
        assertFalse(events.matches("(?is).*(office|secret|sdp|candidate:|ssh-|@|192[.]168[.]).*"));
    }

    @Test public void upgradeRequiresFrameAndBothPageAcks() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            Fake next = prepareUpgrade(owner), old = sessions.get(0);
            owner.get().keyboardOpen=true;
            next.emit(Event.FIRST_FRAME);
            next.emit(Event.LIVE);
            assertTrue(old.enabled);
            assertNull(old.cleared);
            next.live();
            assertFalse(old.enabled);
            assertNull(next.resumed);
            old.cleared.accept(Fake.VIEW);
            assertFalse(next.enabled);
            assertEquals(0, old.closes);
            assertEquals(0,next.keyboardRestores);
            next.resumed.accept(true);
            assertEquals(1,next.keyboardRestores);
            assertCorrelation(old, next, "HANDOFF");
            next.resumed.accept(true);
            assertTrue(old.parked);
            assertNull(old.view.getParent());
            assertEquals(0, old.closes);
            assertEquals(1, next.enables);
            old.emit(Event.CLOSED);
            assertTrue(next.enabled);
            owner.pause().resume();
            assertFalse(old.enabled);
            assertEquals(0, old.closes);
            assertTrue(next.enabled);
            owner.get().finish();
            assertEquals(1, old.closes);
            assertEquals(1, next.closes);
        }
    }

    @Test public void upgradedConnectionFailureReleasesLoginOnce() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            Fake next = prepareUpgrade(owner), old = sessions.get(0);
            next.live();
            old.cleared.accept(Fake.VIEW);
            next.resumed.accept(true);
            assertTrue(old.parked);
            assertEquals(0,old.closes);
            next.emit(Event.CLOSED);
            assertEquals(1,old.closes);
            assertFalse(old.enabled);
            assertTrue(owner.get().isFinishing());
        }
    }

    @Test public void stalledUpgradeRetainsVncThroughDeadline() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",false))) {
            Fake next = prepareUpgrade(owner), old = sessions.get(0);
            shadowOf(Looper.getMainLooper()).idleFor(DesktopHandoff.PREPARE_MS-1, TimeUnit.MILLISECONDS);
            assertTrue(old.enabled);
            assertEquals(0, next.closes);
            next.live();
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS);
            assertFalse(old.enabled);
            assertEquals(0,next.closes);
            shadowOf(Looper.getMainLooper()).idleFor(DesktopHandoff.INPUT_TRANSFER_MS-1, TimeUnit.MILLISECONDS);
            old.cleared.accept(Fake.VIEW);
            assertTrue(old.enabled);
            assertEquals(0, old.closes);
            assertEquals(1, next.closes);
            assertNull(next.resumed);
        }
    }

    @Test public void failedOrPausedUpgradeNeverTakesInput() throws Exception {
        for (boolean pause : new boolean[]{true,false}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
                Fake next = prepareUpgrade(owner), old = sessions.get(0);
                next.live();
                old.cleared.accept(Fake.VIEW);
                if (pause) owner.pause().resume();
                else next.emit(Event.FAILED);
                next.resumed.accept(true);
                assertTrue(old.enabled);
                assertEquals(0, old.closes);
                assertEquals(1, next.closes);
                assertFalse(next.enabled);
            }
        }
    }

    @Test public void finishAndRevocationInvalidatePendingPageAck() throws Exception {
        for (boolean finish : new boolean[]{true,false}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
                Fake next = prepareUpgrade(owner), old = sessions.get(0);
                next.live();
                old.cleared.accept(Fake.VIEW);
                if (finish) owner.get().finish();
                else {
                    ConnectionShortcut target = new ConnectionShortcut("office","Office","host","user");
                    assertTrue(new CredentialFixture(owner.get()).vault.delete(
                        DesktopCredentialScope.from(target, DesktopCredentialType.WEBRTC, null)));
                }
                next.resumed.accept(true);
                assertEquals(finish ? 1 : 0, old.closes);
                assertEquals(finish ? 1 : 2, old.enables);
                assertEquals(1, next.closes);
                assertFalse(next.enabled);
            }
        }
    }

    @Test public void spentFallbackAllowsManualProbeButNeverAutoLoops() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            RemoteDesktopActivity activity = owner.get();
            activity.probe = (target, control) -> ProbeResult.READY;
            owner.setup();
            awaitSelection(activity);
            fail(sessions.get(0), Failure.ICE_DIRECT_FAILED);
            Fake vnc = sessions.get(1);
            vnc.live();
            java.util.concurrent.atomic.AtomicInteger probes = new java.util.concurrent.atomic.AtomicInteger();
            activity.probe = (target, control) -> { probes.incrementAndGet(); return ProbeResult.TIMEOUT; };
            vnc.listener.onDetails(vnc.generation);
            AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(details.getButton(AlertDialog.BUTTON_NEGATIVE).isShown());
            details.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            awaitSelection(activity);
            shadowOf(Looper.getMainLooper()).idleFor(35, TimeUnit.SECONDS);
            awaitSelection(activity);
            assertEquals(1, probes.get());
            assertTrue(vnc.enabled);
            assertEquals(0, vnc.closes);
            assertEquals(2, sessions.size());
        }
    }

    @Test public void mediaDisconnectAfterAuthenticationKeepsVncAndExplainsStage() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            Fake next = prepareUpgrade(owner), vnc = sessions.get(0);
            next.listener.onPreparationStep(next.generation, DesktopProgress.Step.MEDIA);
            fail(next, null);
            assertTrue(vnc.enabled);
            assertEquals(0, vnc.closes);
            assertEquals(1, next.closes);
            assertTrue(owner.get().routeReason().contains("媒体"));
            String report = details(owner.get());
            assertTrue(report, report.contains("上次低延迟连接错误  HANDOFF_MEDIA_FAILED"));
            assertFalse(report, report.contains("错误码  HANDOFF_MEDIA_FAILED"));
            assertTrue(report, report.contains("兼容连接仍可使用"));
            assertFalse(report, report.contains("密码不正确"));
        }
    }

    @Test public void slowAuthenticationGetsItsOwnBudgetAndTimeoutRechecksOnce() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner=build(RemoteDesktopActivity.intent(context,"office",true))) {
            Fake next=prepareUpgrade(owner), vnc=sessions.get(0);
            android.os.Looper main=Looper.getMainLooper();
            shadowOf(main).idleFor(24,TimeUnit.SECONDS);
            next.listener.onPreparationStep(next.generation,DesktopProgress.Step.AUTH);
            shadowOf(main).idleFor(8,TimeUnit.SECONDS);
            assertEquals(0,next.closes);
            assertTrue(vnc.enabled);
            next.listener.onPreparationStep(next.generation,DesktopProgress.Step.MEDIA);
            shadowOf(main).idleFor(29,TimeUnit.SECONDS);
            next.listener.onPreparationStep(next.generation,DesktopProgress.Step.MEDIA);
            shadowOf(main).idleFor(1,TimeUnit.SECONDS);
            assertEquals(1,next.closes);
            assertTrue(vnc.enabled);
            assertTrue(owner.get().routeReason().contains("媒体"));
            shadowOf(main).idleFor(5,TimeUnit.SECONDS);
            awaitSelection(owner.get());
            CredentialFixture.awaitVault();
            assertNotNull(tag(owner.get(),"desktop_upgrade"));
            assertEquals(2,sessions.size());
        }
    }

    @Test public void authenticationTimeoutLeavesVncWithoutRepeatingTheChallenge() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner=build(RemoteDesktopActivity.intent(context,"office",true))) {
            Fake next=prepareUpgrade(owner), vnc=sessions.get(0);
            next.listener.onPreparationStep(next.generation,DesktopProgress.Step.AUTH);
            shadowOf(Looper.getMainLooper()).idleFor(91,TimeUnit.SECONDS);
            assertEquals(0,next.closes);
            owner.get().probe=(target,control)->{org.junit.Assert.fail("Unexpected retry after authentication timeout");return ProbeResult.READY;};
            shadowOf(Looper.getMainLooper()).idleFor(50,TimeUnit.SECONDS);
            awaitSelection(owner.get());
            assertEquals(1,next.closes);
            assertTrue(vnc.enabled);
            assertTrue(owner.get().routeReason().contains("验证密码与设备"));
            assertNull(tag(owner.get(),"desktop_upgrade"));
        }
    }

    @Test public void firstFrameAfterPreparationDeadlineCannotInterruptVnc() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
            Fake next = prepareUpgrade(owner), old = sessions.get(0);
            shadowOf(Looper.getMainLooper()).idleFor(DesktopHandoff.PREPARE_MS, TimeUnit.MILLISECONDS);
            assertTrue(owner.get().routeReason().contains("准备超时"));
            next.live();
            assertNull(old.cleared);
            assertTrue(old.enabled);
            assertEquals(1, next.closes);
            assertFalse(next.enabled);
        }
    }

    @Test public void slowRecoveryStillOffersUpgradeAfterThreeFailuresWithoutLosingInput() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner=build(RemoteDesktopActivity.intent(context,"office",true))) {
            RemoteDesktopActivity a=owner.get();
            a.probe=(target,control)->ProbeResult.TIMEOUT;
            owner.setup();
            awaitSelection(a);
            Fake vnc=sessions.get(0);
            vnc.live();
            java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
            a.probe=(target,control)->calls.incrementAndGet()<=3?ProbeResult.UNAVAILABLE:ProbeResult.READY;
            for(int i=0;i<3;i++){
                shadowOf(Looper.getMainLooper()).idleFor(5,TimeUnit.SECONDS);
                awaitSelection(a);
                assertTrue(vnc.enabled);
            }
            shadowOf(Looper.getMainLooper()).idleFor(29,TimeUnit.SECONDS);
            assertEquals(3,calls.get());
            shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
            awaitSelection(a);
            CredentialFixture.awaitVault();
            assertEquals(4,calls.get());
            assertNotNull(tag(a,"desktop_upgrade"));
            assertTrue(vnc.enabled);
        }
    }

    @Test public void relayRecoveryAcceleratesBackoffAndStopsAtHostRejection() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner=build(RemoteDesktopActivity.intent(context,"office",true))) {
            RemoteDesktopActivity a=owner.get();
            a.probe=(target,control)->ProbeResult.TIMEOUT;
            owner.setup();
            awaitSelection(a);
            Fake vnc=sessions.get(0);
            vnc.live();
            ReflectionHelpers.setField(a,"transientChecks",3);
            java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
            a.probe=(target,control)->{calls.incrementAndGet();return ProbeResult.HOST_KEY_REJECTED;};
            owner.pause().resume();
            shadowOf(Looper.getMainLooper()).idleFor(5,TimeUnit.SECONDS);
            assertEquals(0,calls.get());
            Class<?> service=com.termux.app.mobile.runtime.RelayTunnelService.class;
            long revision=ReflectionHelpers.getStaticField(service,"recoveryRevision");
            ReflectionHelpers.setStaticField(service,"recoveryRevision",revision+1);
            shadowOf(Looper.getMainLooper()).idleFor(5,TimeUnit.SECONDS);
            awaitSelection(a);
            shadowOf(Looper.getMainLooper()).idleFor(60,TimeUnit.SECONDS);
            assertEquals(1,calls.get());
            assertTrue(vnc.enabled);
            assertFalse(vnc.prioritizing);
        }
    }

    @Test public void foregroundLoginAndTimeoutRecoveryPollAndOfferExpiresWithoutRetry() throws Exception {
        for (ProbeResult result : new ProbeResult[]{ProbeResult.CLIENT_UNAVAILABLE, ProbeResult.LOCKED, ProbeResult.TIMEOUT}) {
            sessions.clear();
            try (ActivityController<RemoteDesktopActivity> owner = build(RemoteDesktopActivity.intent(context,"office",true))) {
                RemoteDesktopActivity activity = owner.get();
                activity.probe = (target, control) -> result;
                owner.setup();
                awaitSelection(activity);
                sessions.get(0).live();
                java.util.concurrent.atomic.AtomicInteger polls = new java.util.concurrent.atomic.AtomicInteger();
                activity.probe = (target, control) -> polls.incrementAndGet() == 1
                    ? ProbeResult.TIMEOUT : ProbeResult.READY;
                owner.pause();
                shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS);
                assertEquals(0, polls.get());
                owner.resume();
                for (int i = 0; i < 2; i++) {
                    shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS);
                    awaitSelection(activity);
                }
                CredentialFixture.awaitVault();
                assertEquals(result != ProbeResult.CLIENT_UNAVAILABLE, tag(activity, "desktop_upgrade") != null);
                shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS);
                assertNull(tag(activity, "desktop_upgrade"));
                assertEquals(result == ProbeResult.CLIENT_UNAVAILABLE ? 0 : 2, polls.get());
                assertEquals(1, sessions.size());
                assertTrue(sessions.get(0).enabled);
            }
        }
    }
}
