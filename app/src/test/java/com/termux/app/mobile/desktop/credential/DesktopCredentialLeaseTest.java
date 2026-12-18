package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.os.Looper;

import com.termux.app.mobile.desktop.credential.DesktopCredentialUnlock.Failure;
import com.termux.app.mobile.desktop.credential.DesktopCredentialUnlock.Session;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.annotation.Resetter;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class DesktopCredentialLeaseTest {
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final String OTHER = "0123456789abcdef0123456789abcdee";
    private static final DesktopCredentialScope MAC = new DesktopCredentialScope("home", "host", "a", MAC_LOGIN);
    private final ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
    private final Activity owner = controller.get();
    private final Challenge challenge = new Challenge();
    private final DesktopCredentialUnlock gate = new DesktopCredentialUnlock(challenge);
    private final Result result = new Result();
    private final Secret secret = new Secret();

    @Before public void setUp() {
        shadowOf(owner.getSystemService(KeyguardManager.class)).setIsDeviceSecure(true);
    }

    @Test public void closeZeroesOnlyTheTransferredArrayAndRefusesFurtherCopies() {
        char[] owned = {'a', 'b'};
        DesktopCredentialLease lease = new DesktopCredentialLease(owned);
        char[] copy = lease.copy();
        assertNotSame(owned, copy);
        lease.close();
        lease.close();
        assertArrayEquals(new char[2], owned);
        assertArrayEquals(new char[] {'a', 'b'}, copy);
        Arrays.fill(copy, '\0');
        assertThrows(IllegalStateException.class, lease::copy);
    }

    @Test public void invalidSessionsAndInsecureDevicesNeverStartAChallenge() {
        for (String bad : new String[] {null, "", ID.toUpperCase(), ID.substring(1)}) {
            gate.begin(owner, bad, result);
            assertEquals(Failure.INVALID_SESSION, result.failure);
        }
        shadowOf(owner.getSystemService(KeyguardManager.class)).setIsDeviceSecure(false);
        gate.begin(owner, ID, result);
        assertEquals(Failure.INSECURE_DEVICE, result.failure);
        assertEquals(0, challenge.calls);
    }

    @Test @Config(sdk = {24, 28, 33})
    public void oneChallengeAuthorizesOnlyOneActivitySessionAndMacScope() throws Exception {
        DesktopCredentialLease lease = unlock();
        Result next = new Result();
        gate.begin(owner, ID, next);
        assertSame(result.session, next.session);
        assertEquals(1, challenge.calls);
        Session token = next.session;
        Activity second = Robolectric.setupActivity(Activity.class);
        DesktopCredentialScope web = new DesktopCredentialScope("home", "host", "a", WEBRTC);
        DesktopCredentialScope other = new DesktopCredentialScope("home", "host", "b", MAC_LOGIN);
        assertThrows(GeneralSecurityException.class, () -> token.open(owner, OTHER, MAC, secret, "sealed"));
        assertThrows(GeneralSecurityException.class, () -> token.open(second, ID, MAC, secret, "sealed"));
        assertThrows(GeneralSecurityException.class, () -> token.open(owner, ID, web, secret, "sealed"));
        assertThrows(GeneralSecurityException.class, () -> token.open(owner, ID, other, secret, "sealed"));
        assertEquals(1, secret.reads);
        char[] first = secret.owned;
        DesktopCredentialLease repeated = token.open(owner, ID, MAC, secret, "sealed");
        assertWiped(lease, first);
        gate.begin(owner, OTHER, next);
        assertWiped(repeated, secret.owned);
        assertEquals(2, challenge.calls);
        assertThrows(GeneralSecurityException.class, () -> token.open(owner, ID, MAC, secret, "sealed"));
        gate.close();
    }

    @Test public void finishImmediatelyBlocksCopyBeforeTheSystemDispatchesPause() throws Exception {
        DesktopCredentialLease lease = unlock();
        owner.finish();
        assertThrows(IllegalStateException.class, lease::copy);
        assertArrayEquals(new char[2], secret.owned);
    }

    @Test public void slowDecryptCannotReplaceANewerLease() throws Exception {
        gate.begin(owner, ID, result);
        challenge.complete(null);
        Secret latest = new Secret();
        secret.duringDecrypt = () -> {
            try {
                result.session.open(owner, ID, MAC, latest, "newer");
            } catch (GeneralSecurityException unexpected) {
                throw new AssertionError(unexpected);
            }
        };
        assertThrows(GeneralSecurityException.class, () -> result.session.open(owner, ID, MAC, secret, "old"));
        assertArrayEquals(new char[2], secret.owned);
        assertArrayEquals(new char[] {'p', 'w'}, latest.owned);
        gate.close();
        assertArrayEquals(new char[2], latest.owned);
    }

    @Test public void deliveredLeaseOutlivesThePromptTimeoutOnlyWhileForegrounded() throws Exception {
        DesktopCredentialLease lease = unlock();
        shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS);
        char[] copy = lease.copy();
        try {
            assertArrayEquals(new char[] {'p', 'w'}, copy);
            assertEquals(1, result.calls);
        } finally {
            Arrays.fill(copy, '\0');
        }
        controller.pause().stop();
        assertWiped(lease, secret.owned);
    }

    @Test public void pauseRevokesLeaseEvenIfTheSameActivityResumes() throws Exception {
        DesktopCredentialLease lease = unlock();
        controller.pause();
        assertWiped(lease, secret.owned);
        controller.resume();
        assertThrows(GeneralSecurityException.class, () -> result.session.open(owner, ID, MAC, secret, "sealed"));
        gate.begin(owner, ID, new Result());
        assertEquals(2, challenge.calls);
    }

    @Test public void recreationAndFinishRequireFreshAuthorization() throws Exception {
        DesktopCredentialLease lease = unlock();
        controller.recreate();
        assertWiped(lease, secret.owned);
        Activity recreated = controller.get();
        assertNotSame(owner, recreated);
        gate.begin(recreated, ID, result);
        assertEquals(2, challenge.calls);
        challenge.complete(null);
        DesktopCredentialLease replacement = result.session.open(recreated, ID, MAC, secret, "sealed");
        recreated.finish();
        controller.pause().stop().destroy();
        assertWiped(replacement, secret.owned);
    }

    @Test public void cancelClosesLeaseAndRejectsLateOperations() throws Exception {
        DesktopCredentialLease lease = unlock();
        gate.close();
        gate.close();
        assertWiped(lease, secret.owned);
        assertThrows(GeneralSecurityException.class, () -> result.session.open(owner, ID, MAC, secret, "sealed"));
        assertEquals(1, result.calls);
    }

    @Test public void cancellationDuringDecryptWipesReturnedBuffer() {
        gate.begin(owner, ID, result);
        challenge.complete(null);
        secret.duringDecrypt = gate::close;
        assertThrows(GeneralSecurityException.class, () -> result.session.open(owner, ID, MAC, secret, "sealed"));
        assertArrayEquals(new char[2], secret.owned);
    }

    @Test public void callbackExceptionClosesAnyLeaseItOpened() {
        gate.begin(owner, ID, (session, failure) -> {
            try {
                session.open(owner, ID, MAC, secret, "sealed");
            } catch (GeneralSecurityException unexpected) {
                throw new AssertionError(unexpected);
            }
            throw new IllegalStateException();
        });
        assertThrows(IllegalStateException.class, () -> challenge.complete(null));
        assertArrayEquals(new char[2], secret.owned);
        gate.begin(owner, ID, result);
        assertEquals(2, challenge.calls);
    }

    @Test public void timeoutCancelsThePromptAndIgnoresItsLateSuccess() {
        gate.begin(owner, ID, result);
        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS);
        assertTrue(challenge.signal.isCanceled());
        assertEquals(Failure.TIMEOUT, result.failure);
        challenge.complete(null);
        assertEquals(1, result.calls);
        assertNull(result.session);
    }

    @Test public void supersededPromptCannotCompleteASecondRequest() {
        gate.begin(owner, ID, result);
        DesktopCredentialUnlock.Completion stale = challenge.completion;
        Result other = new Result();
        gate.begin(owner, OTHER, other);
        assertEquals(Failure.CANCELLED, result.failure);
        stale.finish(null);
        assertNull(result.session);
        assertEquals(0, other.calls);
        gate.close();
        assertEquals(Failure.CANCELLED, other.failure);
    }

    @Test public void terminalFailuresAndPausedPromptsCannotBeReplayed() {
        for (Failure failure : new Failure[] {Failure.CANCELLED, Failure.LOCKED_OUT, Failure.UNAVAILABLE}) {
            Result attempt = new Result();
            gate.begin(owner, ID, attempt);
            challenge.complete(failure);
            challenge.complete(null);
            assertEquals(failure, attempt.failure);
            assertEquals(1, attempt.calls);
            assertNull(attempt.session);
        }
        gate.begin(owner, ID, result);
        controller.pause();
        challenge.complete(null);
        assertEquals(Failure.CANCELLED, result.failure);
        assertTrue(challenge.signal.isCanceled());
        assertNull(result.session);
    }

    @Test @Config(sdk = {24, 28})
    public void systemCredentialResultCanOnlyUnlockTheResumedOwnerOnce() {
        challenge.legacy = true;
        gate.begin(owner, ID, result);
        int code = shadowOf(owner).getNextStartedActivityForResult().requestCode;
        controller.pause().stop();
        challenge.host.onActivityResult(code, Activity.RESULT_OK, null);
        assertEquals(0, result.calls);
        controller.restart().start().resume();
        assertNotNull(result.session);
        challenge.host.onActivityResult(code, Activity.RESULT_OK, null);
        assertEquals(1, result.calls);
    }

    @Test @Config(sdk = {24, 28})
    public void legacyCancellationAndRecreationNeverAuthorizeALateResult() {
        challenge.legacy = true;
        gate.begin(owner, ID, result);
        int code = shadowOf(owner).getNextStartedActivityForResult().requestCode;
        controller.pause();
        challenge.host.onActivityResult(code, Activity.RESULT_CANCELED, null);
        controller.resume();
        assertEquals(Failure.CANCELLED, result.failure);
        assertEquals(1, result.calls);

        Result pending = new Result();
        gate.begin(owner, ID, pending);
        int staleCode = shadowOf(owner).getNextStartedActivityForResult().requestCode;
        controller.recreate();
        challenge.host.onActivityResult(staleCode, Activity.RESULT_OK, null);
        assertEquals(Failure.CANCELLED, pending.failure);
        assertEquals(1, pending.calls);
        assertNull(pending.session);
    }

    @Test @Config(sdk = 33, shadows = PromptShadow.class)
    public void modernPlatformRequestsStrongOrDeviceCredentialAndClassifiesHardwareErrors() {
        DesktopCredentialUnlock platform = new DesktopCredentialUnlock();
        platform.begin(owner, ID, result);
        assertEquals(BiometricManager.Authenticators.BIOMETRIC_STRONG |
            BiometricManager.Authenticators.DEVICE_CREDENTIAL, PromptShadow.allowed);
        PromptShadow.callback.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT, "ignored");
        assertEquals(Failure.UNAVAILABLE, result.failure);

        platform.begin(owner, ID, result);
        PromptShadow.callback.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT, "ignored");
        assertEquals(Failure.LOCKED_OUT, result.failure);

        platform.begin(owner, ID, result);
        PromptShadow.callback.onAuthenticationSucceeded(null);
        assertNotNull(result.session);
        platform.close();
    }

    @Implements(BiometricPrompt.class)
    public static class PromptShadow {
        @RealObject BiometricPrompt prompt;
        static BiometricPrompt.AuthenticationCallback callback;
        static int allowed;

        @Resetter public static void reset() {
            callback = null;
            allowed = 0;
        }

        @Implementation protected void authenticate(CancellationSignal signal, Executor executor,
                                                     BiometricPrompt.AuthenticationCallback callback) {
            allowed = prompt.getAllowedAuthenticators();
            PromptShadow.callback = callback;
        }
    }

    private DesktopCredentialLease unlock() throws GeneralSecurityException {
        gate.begin(owner, ID, result);
        assertEquals(0, result.calls);
        challenge.complete(null);
        assertNotNull(result.session);
        return result.session.open(owner, ID, MAC, secret, "sealed");
    }

    private static void assertWiped(DesktopCredentialLease lease, char[] owned) {
        assertArrayEquals(new char[2], owned);
        assertThrows(IllegalStateException.class, lease::copy);
    }

    private static final class Result implements DesktopCredentialUnlock.Callback {
        int calls;
        Session session;
        Failure failure;

        @Override public void onResult(Session session, Failure failure) {
            this.session = session;
            this.failure = failure;
            calls++;
        }
    }

    private static final class Challenge implements DesktopCredentialUnlock.Authenticator {
        int calls;
        boolean legacy;
        DesktopCredentialUnlock.Prompt host;
        CancellationSignal signal;
        DesktopCredentialUnlock.Completion completion;

        @Override public void authenticate(DesktopCredentialUnlock.Prompt host, CancellationSignal signal,
                                           DesktopCredentialUnlock.Completion completion) {
            calls++;
            this.host = host;
            this.signal = signal;
            this.completion = completion;
            if (legacy) host.confirmCredential(new Intent("confirm"));
        }

        void complete(Failure failure) { completion.finish(failure); }
    }

    private static final class Secret implements CredentialCipher {
        int reads;
        char[] owned;
        Runnable duringDecrypt;

        @Override public String encrypt(DesktopCredentialScope scope, char[] password) {
            throw new AssertionError();
        }

        @Override public char[] decrypt(DesktopCredentialScope scope, String ciphertext) {
            reads++;
            owned = new char[] {'p', 'w'};
            if (duringDecrypt != null) duringDecrypt.run();
            return owned;
        }
    }
}
