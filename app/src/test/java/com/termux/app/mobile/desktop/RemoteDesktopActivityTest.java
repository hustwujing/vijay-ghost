package com.termux.app.mobile.desktop;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Parcel;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;

import com.termux.app.mobile.desktop.DesktopRoutePlanner.Route;
import com.termux.app.mobile.desktop.RemoteDesktopTransport.Event;
import com.termux.app.mobile.desktop.credential.CredentialFixture;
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

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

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
        int starts, enables, clears, closes;
        boolean enabled;
        Fake(Context context, long generation) {
            view = new View(context);
            this.generation = generation;
        }
        @Override public View view() { return view; }
        @Override public void start(Listener listener) {
            starts++;
            this.listener = listener;
            emit(Event.CONNECTING);
        }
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
        ActivityController<RemoteDesktopActivity> owner = Robolectric.buildActivity(RemoteDesktopActivity.class, intent);
        owner.get().factory = (route, generation) -> {
            Fake session = new Fake(owner.get(), generation);
            sessions.add(session);
            return session;
        };
        return owner.setup();
    }

    @Test public void singlePrivateSecureRootSurvivesHandledRotationWithoutReopeningInput() throws Exception {
        try (ActivityController<RemoteDesktopActivity> owner = open()) {
            RemoteDesktopActivity activity = owner.get();
            ActivityInfo info = context.getPackageManager().getActivityInfo(intent.getComponent(), 0);
            assertFalse(info.exported);
            for (String name : new String[]{"VncActivity", "DesktopActivity"}) {
                assertThrows(PackageManager.NameNotFoundException.class, () ->
                    context.getPackageManager().getActivityInfo(new android.content.ComponentName(context,
                        "com.termux.app.mobile.runtime." + name), 0));
            }
            assertTrue((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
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
}
