package com.termux.app.mobile.desktop.credential;

import android.app.Activity;
import android.security.keystore.UserNotAuthenticatedException;

import com.termux.app.mobile.desktop.log.DesktopLogPolicy;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.desktop.credential.DesktopCredentialScope.MacAuth;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.termux.app.mobile.desktop.credential.DesktopCredentialStatus.*;
import static com.termux.app.mobile.desktop.credential.DesktopCredentialType.MAC_LOGIN;

/** One protocol attempt per Activity. All public methods and callbacks run on the UI thread. */
public final class DesktopCredentialController implements AutoCloseable {
    public enum Failure {
        CANCELLED("已取消密码输入或手机认证。"),
        INSECURE_DEVICE("请先设置安全锁屏，再保存或使用 Mac 登录密码或独立屏幕共享密码。"),
        EXPIRED("手机认证已超时，请重新连接并验证身份。"),
        LOCKED("手机认证暂时锁定，请稍后重试。"),
        UNAVAILABLE("手机认证或密钥库暂不可用，请稍后重试。"),
        RECOVERY("密码密钥或密文不可用，需要恢复。原记录已保留。"),
        STORAGE("密码记录无法读取或更新，请检查存储空间并重启应用。");

        public final String message;
        Failure(String message) { this.message = message; }
    }

    public interface Prompt {
        void show(DesktopCredentialStatus status, Entry entry);
    }

    public interface Entry {
        /** Transfers ownership of the input. A null input means cancellation. */
        void submit(char[] password, boolean save);
    }

    public interface Callback {
        void ready(DesktopCredentialLease lease, boolean saveRequested, Failure failure);
    }

    // Queue protocol results ahead of a subsequent user-initiated retry, even across recreation.
    static final Executor IO = Executors.newSingleThreadExecutor();
    private final Activity owner;
    private final DesktopCredentialRepository vault;
    private final DesktopCredentialUnlock gate;
    private final Executor io;
    private final Consumer<Failure> writeFailure;
    private DesktopCredentialScope scope;
    private BooleanSupplier attempt;
    private DesktopCredentialRepository.Snapshot snapshot;
    private DesktopCredentialLease active;
    private Callback pending;
    private boolean save, entered;
    private volatile boolean closed;

    public DesktopCredentialController(Activity owner, Consumer<Failure> writeFailure) {
        this(owner, new DesktopCredentialRepository(owner), new DesktopCredentialUnlock(), IO, writeFailure);
    }

    DesktopCredentialController(Activity owner, DesktopCredentialRepository vault, DesktopCredentialUnlock gate,
                                Executor io, Consumer<Failure> writeFailure) {
        this.owner = owner;
        this.vault = vault;
        this.gate = gate;
        this.io = io;
        this.writeFailure = writeFailure;
    }

    /** Metadata only. The server still determines the exact scope and request() checks it again. */
    public static void hasSavedMacPassword(Activity owner, ConnectionShortcut machine, Consumer<Boolean> result) {
        IO.execute(() -> {
            boolean saved;
            try {
                DesktopCredentialRepository vault = new DesktopCredentialRepository(owner);
                saved = vault.status(DesktopCredentialScope.from(machine, MAC_LOGIN, MacAuth.ARD)) == VALID
                    || vault.status(DesktopCredentialScope.from(machine, MAC_LOGIN, MacAuth.VNC)) == VALID;
            } catch (RuntimeException unavailable) {
                saved = false;
            }
            boolean valid = saved;
            owner.runOnUiThread(() -> result.accept(valid));
        });
    }

    public void request(DesktopCredentialScope target, String sessionId, Prompt prompt, Callback callback) {
        request(target, sessionId, false, prompt, callback);
    }

    public void request(DesktopCredentialScope target, String sessionId, boolean forcePrompt,
                        Prompt prompt, Callback callback) {
        if (closed || scope != null || !DesktopLogPolicy.isSessionId(sessionId)) {
            callback.ready(null, false, Failure.CANCELLED);
            return;
        }
        attempt = vault.attempt(target);
        scope = target;
        pending = callback;
        io.execute(() -> {
            if (closed) return;
            DesktopCredentialRepository.Snapshot state;
            try {
                state = vault.snapshot(target);
                if (!attempt.getAsBoolean() || (state != null && !vault.currentGeneration(target, state))) {
                    owner.runOnUiThread(() -> fail(Failure.CANCELLED));
                    return;
                }
            } catch (RuntimeException unavailable) {
                owner.runOnUiThread(() -> fail(Failure.STORAGE));
                return;
            }
            owner.runOnUiThread(() -> {
                if (!waiting()) return;
                if (state == null) { fail(Failure.STORAGE); return; }
                snapshot = state;
                if (!current()) { fail(Failure.CANCELLED); return; }
                // An insecure phone can still supply a one-time Mac password, even when
                // its previous key is unavailable. Never open or modify that slot here.
                boolean once = forcePrompt && target.type() == MAC_LOGIN && !DesktopCredentialUnlock.secure(owner);
                if (state.status == RECOVERY_REQUIRED && !once) { fail(Failure.RECOVERY); return; }
                if (state.status == VALID && !forcePrompt) {
                    authorize(sessionId);
                } else {
                    prompt.show(once ? MISSING : state.status, (password, requested) -> {
                        if (!waiting() || active != null) {
                            if (password != null) Arrays.fill(password, '\0');
                            return;
                        }
                        if (password == null || password.length == 0) { fail(Failure.CANCELLED); return; }
                        active = new DesktopCredentialLease(password);
                        entered = true;
                        save = requested && !once;
                        authorize(sessionId);
                    });
                }
            });
        });
    }

    /** Generation remains checkable after successful verification wipes the password. */
    public boolean attemptCurrent() { return attempt != null && attempt.getAsBoolean(); }

    private boolean waiting() {
        if (owner.isFinishing() || owner.isDestroyed()) close();
        return pending != null;
    }

    private boolean current() {
        return !closed && attempt.getAsBoolean() && vault.currentGeneration(scope, snapshot);
    }

    private void authorize(String id) {
        if (!current()) { fail(Failure.CANCELLED); return; }
        // A new Mac credential also requires a fresh device authentication to encrypt.
        if (scope.type() == MAC_LOGIN && (!entered || save)) {
            gate.begin(owner, id, (session, failure) -> {
                if (!waiting()) return;
                if (failure == null) { open(id, session); return; }
                switch (failure) {
                    case CANCELLED: fail(Failure.CANCELLED); break;
                    case INSECURE_DEVICE: fail(Failure.INSECURE_DEVICE); break;
                    case TIMEOUT: fail(Failure.EXPIRED); break;
                    case LOCKED_OUT: fail(Failure.LOCKED); break;
                    default: fail(Failure.UNAVAILABLE);
                }
            });
        } else open(id, null);
    }

    private void open(String id, DesktopCredentialUnlock.Session session) {
        if (active != null) { deliver(active); return; }
        io.execute(() -> {
            if (closed) return;
            if (!current()) { owner.runOnUiThread(() -> fail(Failure.CANCELLED)); return; }
            DesktopCredentialLease lease;
            try {
                lease = vault.open(owner, id, scope, session, snapshot);
                if (lease == null) {
                    Failure failure = vault.recoveryRequired() ? Failure.STORAGE : Failure.CANCELLED;
                    owner.runOnUiThread(() -> fail(failure));
                    return;
                }
            } catch (GeneralSecurityException | RuntimeException problem) {
                Failure failure = classify(problem);
                owner.runOnUiThread(() -> fail(failure));
                return;
            }
            // Give close() ownership before posting. A paused Activity must not have
            // to drain the UI queue before it can zero a decrypted password.
            synchronized (this) {
                if (closed) { lease.close(); return; }
                active = lease;
            }
            owner.runOnUiThread(() -> deliver(lease));
        });
    }

    private static Failure classify(Exception problem) {
        if (problem instanceof DesktopCredentialCrypto.RecoveryRequiredException) return Failure.RECOVERY;
        if (problem instanceof DesktopCredentialCrypto.InsecureDeviceException) return Failure.INSECURE_DEVICE;
        if (problem instanceof UserNotAuthenticatedException) return Failure.EXPIRED;
        return Failure.UNAVAILABLE;
    }

    private void deliver(DesktopCredentialLease lease) {
        if (!waiting()) { lease.close(); return; }
        lease.restrict(this::current);
        if (!lease.isCurrent()) {
            fail(Failure.CANCELLED);
            return;
        }
        active = lease;
        Callback callback = pending;
        pending = null;
        try {
            callback.ready(lease, save, null);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void fail(Failure failure) {
        if (!waiting()) return;
        Callback callback = pending;
        close();
        callback.ready(null, false, failure);
    }

    private boolean verifying(DesktopCredentialScope target, DesktopCredentialLease lease) {
        if (owner.isFinishing() || owner.isDestroyed()) close();
        if (closed || pending != null || lease == null || active != lease || !scope.id().equals(target.id())) return false;
        if (lease.isCurrent()) return true;
        close();
        return false;
    }

    /** True only if this controller consumed this attempt's verified result. */
    public boolean authenticationSucceeded(DesktopCredentialScope target, DesktopCredentialLease lease,
                                        boolean saveRequested) {
        if (!verifying(target, lease)) return false;
        try {
            if (entered && save && saveRequested) {
                char[] verified;
                try { verified = lease.copy(); }
                catch (IllegalStateException revoked) { return false; }
                io.execute(() -> {
                    try {
                        if (!vault.saveVerified(scope, verified, snapshot)) report(Failure.STORAGE);
                    } catch (GeneralSecurityException | RuntimeException problem) {
                        report(classify(problem));
                    } finally {
                        Arrays.fill(verified, '\0');
                    }
                });
            }
            return true;
        } finally {
            close();
        }
    }

    public boolean authenticationRejected(DesktopCredentialScope target, DesktopCredentialLease lease) {
        if (!verifying(target, lease)) return false;
        close();
        if (!entered && snapshot.status == VALID) io.execute(() -> {
            try {
                if (!vault.markRejected(scope, snapshot)) report(Failure.STORAGE);
            } catch (RuntimeException unavailable) {
                report(Failure.STORAGE);
            }
        });
        return true;
    }

    private void report(Failure failure) {
        owner.runOnUiThread(() -> {
            if (!owner.isFinishing() && !owner.isDestroyed()) writeFailure.accept(failure);
        });
    }

    public boolean awaitingDeviceCredential() {
        return gate.awaitingDeviceCredential();
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        pending = null;
        if (active != null) active.close();
        active = null;
        gate.close();
    }
}
