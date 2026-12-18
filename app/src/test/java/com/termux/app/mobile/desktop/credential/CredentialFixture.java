package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Looper;
import org.robolectric.util.ReflectionHelpers;

import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise the real vault and Android gate using an in-memory key and system response. */
public final class CredentialFixture {
    public final DesktopCredentialController controller;
    public final DesktopCredentialRepository vault;
    public DesktopCredentialUnlock.Completion confirmation;
    public DesktopCredentialController.Failure error;
    public boolean legacy;
    public DesktopCredentialUnlock.Prompt host;

    public CredentialFixture(Activity activity) {
        shadowOf(activity.getSystemService(KeyguardManager.class)).setIsDeviceSecure(true);
        vault = new DesktopCredentialRepository(activity, new DesktopCredentialCrypto(activity,
            (spec, create) -> new SecretKeySpec(new byte[32], "AES")));
        controller = new DesktopCredentialController(activity, vault, new DesktopCredentialUnlock(
            (prompt, signal, done) -> {
                confirmation = done;
                host = prompt;
                if (legacy) prompt.confirmCredential(new android.content.Intent("test.confirm"));
            }), Runnable::run, failure -> error = failure);
    }

    /** Complete the failed AndroidKeyStore step using the in-memory provider. */
    public void resumeAfterProviderFailure(Activity activity, DesktopCredentialScope scope) {
        DesktopCredentialRepository retry = new DesktopCredentialRepository(activity,
            new DesktopCredentialCrypto(activity,new DesktopCredentialCrypto.Keys() {
                @Override public javax.crypto.SecretKey get(android.security.keystore.KeyGenParameterSpec spec,
                        boolean create) { throw new AssertionError(); }
                @Override public void reset(String alias) { assertEquals("vghost_desktop_webrtc_v1",alias); }
            }));
        String id = "0123456789abcdef0123456789abcdef";
        try (DesktopCredentialUnlock gate = new DesktopCredentialUnlock((prompt,signal,done)->done.finish(null))) {
            gate.begin(activity,id,(session,failure)->assertTrue(retry.reset(activity,id,session,retry.diagnose(scope))));
        }
        assertEquals(DesktopCredentialStatus.MISSING,vault.status(scope));
    }

    public void damage(Activity activity, DesktopCredentialScope scope) {
        assertTrue(activity.getSharedPreferences("desktop_credentials",0).edit()
            .putString(scope.storageKey(),scope.id()+":broken").commit());
    }

    public void installEditGate(Activity activity) {
        ReflectionHelpers.setField(activity,"editGate",new DesktopCredentialUnlock(
            (prompt, signal, done) -> confirmation = done));
    }

    public void seed(DesktopCredentialScope scope) {
        char[] password = {'a', 'b'};
        try { assertTrue(vault.saveVerified(scope, password)); }
        finally { Arrays.fill(password, '\0'); }
    }

    public void cancel() {
        assertNotNull(confirmation);
        confirmation.finish(DesktopCredentialUnlock.Failure.CANCELLED);
    }

    public void confirm() {
        assertNotNull(confirmation);
        confirmation.finish(null);
    }

    public static void awaitVault() {
        CountDownLatch read = new CountDownLatch(1);
        Executor io = ReflectionHelpers.getStaticField(DesktopCredentialController.class, "IO");
        io.execute(read::countDown);
        try { assertTrue(read.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        shadowOf(Looper.getMainLooper()).idle();
    }
}
