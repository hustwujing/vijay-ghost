package com.termux.app.mobile.desktop;

import android.content.Context;

import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import com.termux.app.mobile.runtime.RelayAuthenticator;
import com.termux.app.mobile.runtime.RelayConnectionLock;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One probe per instance. Call probe off the UI thread and close on lifecycle cancellation. */
public final class DesktopProbeClient implements AutoCloseable {
    private static final int MAX_FRAME = 128;
    private static final ProbeResult[] WIRE_STATES = { ProbeResult.READY, ProbeResult.LOCKED,
        ProbeResult.LOGIN_WINDOW, ProbeResult.CLIENT_UNAVAILABLE, ProbeResult.RUNTIME_UNAVAILABLE,
        ProbeResult.PERMISSION_UNAVAILABLE };

    interface Connection extends AutoCloseable {
        Process start(boolean control) throws Exception;
        @Override default void close() {}
    }

    private final Connection connection;
    private final long timeoutMillis;
    private volatile boolean closed;
    private volatile Process child;
    private FutureTask<ProbeResult> running;

    public DesktopProbeClient(Context context, ConnectionShortcut machine) {
        this(new Target(context.getApplicationContext(), machine), 5000);
    }

    DesktopProbeClient(Connection connection, long timeoutMillis) {
        this.connection = connection;
        this.timeoutMillis = timeoutMillis;
    }

    static ProcessBuilder command(ConnectionShortcut machine, boolean control) {
        File config = new File(TermuxConstants.TERMUX_HOME_DIR,
            ".local/config/mobile-relay/targets/" + machine.getId() + ".conf");
        ProcessBuilder builder = new ProcessBuilder(new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "ssh").getPath(),
            "-T", "-F", config.getPath(), "-o", "BatchMode=yes", "-o", "ConnectTimeout=5",
            "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ControlMaster=no",
            "target", "exec ~/.local/bin/vijay-desktop --probe-" + (control ? "control" : "view"));
        builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
        return builder;
    }

    private static final class Target implements Connection {
        private final Context context;
        private final ConnectionShortcut machine;
        private DeviceSshKeyManager staged;

        Target(Context context, ConnectionShortcut machine) {
            this.context = context;
            this.machine = machine;
        }

        @Override public Process start(boolean control) throws IOException {
            OnboardingState state = new OnboardingStateRepository(context).load();
            if (!state.isComplete() || machine.getType() != ConnectionShortcut.Type.SSH) throw new IOException();
            new RuntimeProvisioner(context).configureConnection(state.getAccount(), machine);
            if (!new RelayAuthenticator(context).isConnected() || Thread.currentThread().isInterrupted())
                throw new IOException();
            staged = new DeviceSshKeyManager(context);
            staged.prepareForConnection();
            if (Thread.currentThread().isInterrupted()) throw new IOException();
            return command(machine, control).start();
        }

        @Override public void close() {
            if (staged != null) staged.clearStagedPrivateKey();
        }
    }

    public ProbeResult probe(boolean control) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        FutureTask<ProbeResult> task = new FutureTask<>(() -> exchange(control));
        synchronized (this) {
            if (closed || running != null) return ProbeResult.CANCELLED;
            running = task;
            new Thread(task, "desktop-probe").start();
        }
        try {
            return task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException timeout) {
            close();
            return ProbeResult.TIMEOUT;
        } catch (InterruptedException interrupted) {
            close();
            Thread.currentThread().interrupt();
            return ProbeResult.CANCELLED;
        } catch (CancellationException cancelled) {
            return ProbeResult.CANCELLED;
        } catch (ExecutionException unavailable) {
            return ProbeResult.UNAVAILABLE;
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (running != null) running.cancel(true);
        Process process = child;
        if (process != null) process.destroy();
    }

    private ProbeResult exchange(boolean control) throws Exception {
        // The staged SSH key is shared. Always retire it before releasing the connection lock.
        synchronized (RelayConnectionLock.INSTANCE) {
            if (closed) return ProbeResult.CANCELLED;
            try (Connection ssh = connection) {
                Process process = ssh.start(control);
                child = process;
                try {
                    if (closed) return ProbeResult.CANCELLED;
                    process.getOutputStream().close();
                    FutureTask<ProbeResult> errors = new FutureTask<>(() -> diagnostics(process.getErrorStream()));
                    new Thread(errors, "desktop-probe-stderr").start();
                    ProbeResult result;
                    try (InputStream input = process.getInputStream()) {
                        result = read(input);
                    }
                    if (result == ProbeResult.UPDATE_REQUIRED) return result;
                    int exit = process.waitFor();
                    ProbeResult diagnostic = errors.get();
                    if (diagnostic != null) return diagnostic;
                    if (exit == 65) return ProbeResult.UPDATE_REQUIRED;
                    if (exit == 126 || exit == 127) return ProbeResult.CLIENT_UNAVAILABLE;
                    if (exit == 255) return ProbeResult.UNAVAILABLE;
                    if (exit != 0) return ProbeResult.RUNTIME_UNAVAILABLE;
                    return result;
                } finally {
                    process.destroy();
                    child = null;
                }
            }
        }
    }

    private static ProbeResult read(InputStream stream) throws IOException {
        byte[] bytes = new byte[MAX_FRAME];
        int size = 0;
        for (int next; (next = stream.read()) != -1;) {
            if (size == bytes.length || next > 127 || (size > 0 && bytes[size-1] == '\n'))
                return ProbeResult.UPDATE_REQUIRED;
            bytes[size++] = (byte) next;
        }
        if (size == 0) return ProbeResult.UNAVAILABLE;
        String frame = new String(bytes, 0, size, StandardCharsets.US_ASCII);
        for (ProbeResult state : WIRE_STATES)
            if (frame.equals("VG-PROBE 1 " + state.name() + "\n")) return state;
        return ProbeResult.UPDATE_REQUIRED;
    }

    private static ProbeResult diagnostics(InputStream stream) throws IOException {
        ProbeResult problem = null;
        try (InputStream input = stream) {
            byte[] buffer = new byte[4096];
            StringBuilder line = new StringBuilder();
            for (int count; (count = input.read(buffer)) != -1;) {
                for (int i = 0; i < count; i++) {
                    if (buffer[i] == '\n') {
                        if (problem == null) problem = classify(line.toString());
                        line.setLength(0);
                    } else if (line.length() < 4096) line.append((char) buffer[i]);
                }
            }
            return problem == null ? classify(line.toString()) : problem;
        }
    }

    private static ProbeResult classify(String line) {
        if (line.contains("Host key verification failed") || line.contains("REMOTE HOST IDENTIFICATION HAS CHANGED"))
            return ProbeResult.HOST_KEY_REJECTED;
        if (line.contains("Permission denied (")) return ProbeResult.SSH_KEY_REJECTED;
        return null;
    }
}
