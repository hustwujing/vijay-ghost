package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.app.Fragment;
import android.app.FragmentManager;
import android.app.KeyguardManager;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.RequiresApi;

import com.termux.app.mobile.desktop.log.DesktopLogPolicy;

import java.lang.ref.WeakReference;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** Activity-local gate. Begin and close on the UI thread. Nothing survives recreation. */
@SuppressWarnings("deprecation") // The desktop hosts are plain Activities, including on API 24.
public final class DesktopCredentialUnlock implements AutoCloseable {
    public enum Failure { INVALID_SESSION, INSECURE_DEVICE, CANCELLED, TIMEOUT, LOCKED_OUT, UNAVAILABLE, BUSY }

    public interface Callback {
        /** Exactly one of session and failure is non-null. */
        void onResult(Session session, Failure failure);
    }

    interface Completion {
        /** A null failure means the system confirmed authentication. */
        void finish(Failure failure);
    }

    interface Authenticator {
        void authenticate(Prompt host, CancellationSignal signal, Completion completion);
    }

    private final Authenticator authenticator;
    private Prompt active;

    public DesktopCredentialUnlock() {
        this(DesktopCredentialUnlock::authenticate);
    }

    DesktopCredentialUnlock(Authenticator authenticator) {
        this.authenticator = authenticator;
    }

    public void begin(Activity owner, String sessionId, Callback callback) {
        requireMainThread();
        if (!DesktopLogPolicy.isSessionId(sessionId)) {
            callback.onResult(null, Failure.INVALID_SESSION);
            return;
        }
        if (owner.isFinishing() || owner.isDestroyed() || !secure(owner)) {
            close();
            callback.onResult(null, owner.isFinishing() || owner.isDestroyed()
                ? Failure.CANCELLED : Failure.INSECURE_DEVICE);
            return;
        }
        if (active != null && active.getActivity() == owner && sessionId.equals(active.sessionId)) {
            if (active.session == null) callback.onResult(null, Failure.BUSY);
            else active.deliver(callback);
            return;
        }
        close();
        if (active != null) { // A cancellation callback started another attempt.
            callback.onResult(null, Failure.BUSY);
            return;
        }
        Prompt prompt = new Prompt();
        active = prompt;
        prompt.gate = this;
        prompt.sessionId = sessionId;
        prompt.pending = callback;
        try {
            owner.getFragmentManager().beginTransaction().add(prompt, null).commitNow();
        } catch (RuntimeException unavailable) {
            if (prompt.pending == null) throw unavailable; // Exception from the caller's callback.
            prompt.end(Failure.UNAVAILABLE);
        }
    }

    /** Only API 24–29 launches a separate system Activity for confirmation. */
    boolean awaitingDeviceCredential() {
        requireMainThread();
        return active != null && active.credentialRequest != 0 && active.pending != null;
    }

    @Override public void close() {
        requireMainThread();
        if (active != null) active.end(Failure.CANCELLED);
    }

    private static void requireMainThread() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("UI thread required");
    }

    static boolean secure(Activity owner) {
        KeyguardManager keyguard = owner.getSystemService(KeyguardManager.class);
        return Build.VERSION.SDK_INT >= 24 && keyguard != null && keyguard.isDeviceSecure();
    }

    /** A single Mac scope and at most one live password. The token never owns the Activity. */
    public static final class Session {
        private final WeakReference<Activity> owner;
        private final String id;
        private String scopeId;
        private DesktopCredentialLease current;
        private long generation;

        private Session(Activity activity, String id) {
            owner = new WeakReference<>(activity);
            this.id = id;
        }

        /** Call off the UI thread. A subsequent open revokes the previous lease. */
        DesktopCredentialLease open(Activity activity, String sessionId, DesktopCredentialScope scope,
                                    CredentialCipher cipher, String ciphertext) throws GeneralSecurityException {
            long request;
            synchronized (this) {
                check(activity, sessionId, scope);
                request = ++generation;
                scopeId = scope.id();
                if (current != null) current.close();
                current = null;
            }
            // Never block lifecycle cancellation on a Keystore operation.
            char[] password = cipher.decrypt(scope, ciphertext);
            try {
                synchronized (this) {
                    check(activity, sessionId, scope);
                    if (generation != request) throw new GeneralSecurityException();
                    current = new DesktopCredentialLease(password, this::ownerIsLive);
                    password = null;
                    return current;
                }
            } finally {
                if (password != null) Arrays.fill(password, '\0');
            }
        }

        private boolean ownerIsLive() {
            Activity activity = owner.get();
            return activity != null && !activity.isFinishing() && !activity.isDestroyed();
        }

        private void check(Activity activity, String sessionId, DesktopCredentialScope scope)
            throws GeneralSecurityException {
            if (owner.get() != activity || !ownerIsLive() ||
                !id.equals(sessionId) || scope.type() != DesktopCredentialType.MAC_LOGIN ||
                (scopeId != null && !scopeId.equals(scope.id()))) {
                throw new GeneralSecurityException();
            }
        }

        synchronized boolean consumeForReset(Activity activity, String sessionId) {
            if (scopeId != null || owner.get() != activity || !ownerIsLive() ||
                !id.equals(sessionId) || !secure(activity)) return false;
            revoke();
            return true;
        }

        private synchronized void revoke() {
            owner.clear();
            if (current != null) current.close();
            current = null;
        }
    }

    /** Non-retained lifecycle and activity-result owner. A restored instance has no gate or token. */
    public static final class Prompt extends Fragment {
        private static final long TIMEOUT_MS = 60_000;
        private static final AtomicInteger REQUESTS = new AtomicInteger();
        private final Handler main = new Handler(Looper.getMainLooper());
        private final Runnable timeout = () -> end(Failure.TIMEOUT);
        private final CancellationSignal signal = new CancellationSignal();

        private DesktopCredentialUnlock gate;
        private String sessionId;
        private Callback pending;
        private Session session;
        private long deadline;
        private int credentialRequest;
        private Integer credentialResult;

        @Override public void onResume() {
            super.onResume();
            if (gate == null) {
                remove();
            } else if (credentialResult != null) {
                finish(credentialResult == Activity.RESULT_OK ? null : Failure.CANCELLED);
            } else if (deadline == 0) {
                deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
                main.postDelayed(timeout, TIMEOUT_MS);
                try {
                    gate.authenticator.authenticate(this, signal, this::finish);
                } catch (RuntimeException unavailable) {
                    if (pending == null) throw unavailable;
                    end(Failure.UNAVAILABLE);
                }
            }
        }

        void confirmCredential(Intent intent) {
            // Old platform FragmentManagers can recycle a fragment index after cancellation.
            credentialRequest = 1 + (REQUESTS.getAndIncrement() & 0x7fff);
            startActivityForResult(intent, credentialRequest);
        }

        @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
            if (pending == null || credentialRequest == 0 || requestCode != credentialRequest) return;
            credentialRequest = 0;
            // A negative result is terminal even before the caller resumes. Only a
            // successful confirmation must wait for a foreground owner.
            if (resultCode != Activity.RESULT_OK) { end(Failure.CANCELLED); return; }
            credentialResult = resultCode;
            if (isResumed()) finish(null);
        }

        private void finish(Failure failure) {
            if (pending == null) return;
            Activity activity = getActivity();
            if (SystemClock.elapsedRealtime() >= deadline) failure = Failure.TIMEOUT;
            else if (!isResumed() || activity == null || activity.isFinishing() || activity.isDestroyed()) {
                failure = Failure.CANCELLED;
            } else if (!secure(activity)) failure = Failure.INSECURE_DEVICE;
            if (failure != null) {
                end(failure);
                return;
            }
            main.removeCallbacks(timeout);
            session = new Session(activity, sessionId);
            Callback callback = pending;
            pending = null;
            deliver(callback);
        }

        private void deliver(Callback callback) {
            try {
                callback.onResult(session, null);
            } catch (RuntimeException | Error failure) {
                end(Failure.CANCELLED);
                throw failure;
            }
        }

        @Override public void onPause() {
            super.onPause();
            // Only the legacy system credential Activity may pause us while awaiting its result.
            if (credentialRequest == 0 || getActivity().isFinishing()) end(Failure.CANCELLED);
        }

        @Override public void onDestroy() {
            super.onDestroy();
            end(Failure.CANCELLED);
        }

        private void end(Failure failure) {
            if (gate == null) return;
            gate.active = null;
            gate = null;
            Callback callback = pending;
            pending = null;
            main.removeCallbacks(timeout);
            if (session != null) session.revoke();
            session = null;
            signal.cancel();
            remove();
            if (callback != null) callback.onResult(null, failure);
        }

        private void remove() {
            FragmentManager manager = getFragmentManager();
            if (manager != null && !manager.isDestroyed()) {
                manager.beginTransaction().remove(this).commitAllowingStateLoss();
            }
        }
    }

    private static void authenticate(Prompt host, CancellationSignal signal, Completion completion) {
        Activity owner = host.getActivity();
        if (Build.VERSION.SDK_INT >= 30) {
            Biometrics.authenticate(owner, signal, completion);
        } else {
            KeyguardManager keyguard = owner.getSystemService(KeyguardManager.class);
            Intent intent = keyguard.createConfirmDeviceCredentialIntent("验证身份以管理桌面密码", null);
            if (intent == null) completion.finish(Failure.UNAVAILABLE);
            else host.confirmCredential(intent);
        }
    }

    @RequiresApi(30)
    private static final class Biometrics {
        static void authenticate(Activity owner, CancellationSignal signal, Completion completion) {
            new BiometricPrompt.Builder(owner)
                .setTitle("验证身份以管理桌面密码")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG |
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build().authenticate(signal, owner.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        completion.finish(null);
                    }

                    @Override public void onAuthenticationError(int error, CharSequence ignored) {
                        switch (error) {
                            case BiometricPrompt.BIOMETRIC_ERROR_CANCELED:
                            case BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED:
                                completion.finish(Failure.CANCELLED);
                                break;
                            case BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT:
                                completion.finish(Failure.TIMEOUT);
                                break;
                            case BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT:
                            case BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT:
                                completion.finish(Failure.LOCKED_OUT);
                                break;
                            case BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL:
                                completion.finish(Failure.INSECURE_DEVICE);
                                break;
                            default:
                                completion.finish(Failure.UNAVAILABLE);
                        }
                    }
                });
        }
    }
}
