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
        default void configure() throws IOException {}
        default void prepare() throws IOException {}
        Process start(boolean control) throws Exception;
        default boolean keyPending() { return false; }
        @Override default void close() {}
    }

    private final Connection connection;
    private final long timeoutMillis;
    private volatile boolean closed;
    private volatile Process child;
    private volatile ProbeResult terminal;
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
            "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ControlMaster=no", "-o", "ControlPath=none",
            "target", "exec ~/.local/bin/vijay-desktop --probe-" + (control ? "control" : "view"));
        builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
        return builder;
    }

    private static final class Target implements Connection {
        private final Context context;
        private final ConnectionShortcut machine;
        private volatile DeviceSshKeyManager staged;

        Target(Context context, ConnectionShortcut machine) {
            this.context = context;
            this.machine = machine;
        }

        @Override public void configure() throws IOException {
            OnboardingState state = new OnboardingStateRepository(context).load();
            if (!state.isComplete() || machine.getType() != ConnectionShortcut.Type.SSH) throw new IOException();
            new RuntimeProvisioner(context).configureConnection(state.getAccount(), machine);
            if (!new RelayAuthenticator(context).isConnected() || Thread.currentThread().isInterrupted())
                throw new IOException();
        }

        @Override public void prepare() {
            staged = new DeviceSshKeyManager(context);
            staged.stageExistingPrivateKey();
        }

        @Override public Process start(boolean control) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new IOException();
            return command(machine, control).start();
        }

        @Override public boolean keyPending() { return staged != null; }

        @Override public void close() {
            if (staged != null) staged.clearStagedPrivateKey();
            staged = null;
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
        boolean stopping = false;
        try {
            // Include destruction and key cleanup in the same total budget.
            long cleanup = TimeUnit.MILLISECONDS.toNanos(Math.min(100, timeoutMillis / 5));
            try {
                return task.get(deadline - System.nanoTime() - cleanup, TimeUnit.NANOSECONDS);
            } catch (TimeoutException elapsed) {
                stopping = true;
                Process process = child;
                if (process != null) {
                    process.destroy();
                    task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                }
                return timeoutResult();
            }
        } catch (TimeoutException timeout) {
            return timeoutResult();
        } catch (InterruptedException interrupted) {
            close();
            Thread.currentThread().interrupt();
            return ProbeResult.CANCELLED;
        } catch (CancellationException cancelled) {
            return ProbeResult.CANCELLED;
        } catch (ExecutionException unavailable) {
            if (unavailable.getCause() instanceof RuntimeException) return ProbeResult.SSH_KEY_REJECTED;
            if (terminal != null) return terminal;
            return stopping ? timeoutResult() : ProbeResult.UNAVAILABLE;
        }
    }

    private ProbeResult timeoutResult() {
        close();
        if (terminal != null) return terminal;
        return connection.keyPending() ? ProbeResult.SSH_KEY_REJECTED : ProbeResult.TIMEOUT;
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
            try {
                connection.configure();
                if (closed) return ProbeResult.CANCELLED;
                try {
                    connection.prepare();
                } catch (IOException | RuntimeException keyError) {
                    terminal = ProbeResult.SSH_KEY_REJECTED;
                    return terminal;
                }
                if (closed) return ProbeResult.CANCELLED;
                Process process = connection.start(control);
                child = process;
                try {
                    if (closed) return ProbeResult.CANCELLED;
                    process.getOutputStream().close();
                    FutureTask<ProbeResult> errors = new FutureTask<>(() -> diagnostics(process));
                    new Thread(errors, "desktop-probe-stderr").start();
                    ProbeResult result;
                    try (InputStream input = process.getInputStream()) {
                        result = read(input);
                    }
                    if (result == ProbeResult.UPDATE_REQUIRED) return reject(process, result);
                    int exit = process.waitFor();
                    ProbeResult diagnostic = errors.get();
                    if (diagnostic != null) return diagnostic;
                    if (exit == 65 || (exit == 0 && result == null)) return reject(process, ProbeResult.UPDATE_REQUIRED);
                    if (exit == 126 || exit == 127) return ProbeResult.CLIENT_UNAVAILABLE;
                    if (exit == 255) return ProbeResult.UNAVAILABLE;
                    if (exit != 0) return ProbeResult.RUNTIME_UNAVAILABLE;
                    return result;
                } finally {
                    process.destroy();
                }
            } finally {
                // A cleanup failure must supersede every transport result, including a timeout.
                connection.close();
                child = null;
            }
        }
    }

    private static ProbeResult read(InputStream stream) throws IOException {
        byte[] bytes = new byte[MAX_FRAME];
        int size = 0;
        for (int next; (next = stream.read()) != -1;) {
            if (size == bytes.length || next > 127) return ProbeResult.UPDATE_REQUIRED;
            bytes[size++] = (byte) next;
            if (next != '\n') {
                if (size == bytes.length) return ProbeResult.UPDATE_REQUIRED;
                continue;
            }
            String frame = new String(bytes, 0, size, StandardCharsets.US_ASCII);
            for (ProbeResult state : WIRE_STATES) {
                if (frame.equals("VG-PROBE 1 " + state.name() + "\n"))
                    return stream.read() == -1 ? state : ProbeResult.UPDATE_REQUIRED;
            }
            return ProbeResult.UPDATE_REQUIRED;
        }
        return size == 0 ? null : ProbeResult.UPDATE_REQUIRED;
    }

    private ProbeResult diagnostics(Process process) throws IOException {
        try (InputStream input = process.getErrorStream()) {
            byte[] buffer = new byte[4096];
            StringBuilder line = new StringBuilder();
            for (int count; (count = input.read(buffer)) != -1;) {
                for (int i = 0; i < count; i++) {
                    if (buffer[i] == '\n') {
                        ProbeResult problem = classify(line.toString());
                        if (problem != null) return reject(process, problem);
                        line.setLength(0);
                    } else if (line.length() < 4096) line.append((char) buffer[i]);
                }
                // OpenSSH may not flush a line terminator before blocking.
                ProbeResult problem = classify(line.toString());
                if (problem != null) return reject(process, problem);
            }
            return null;
        }
    }

    private ProbeResult reject(Process process, ProbeResult problem) {
        terminal = problem;
        process.destroy();
        return problem;
    }

    private static ProbeResult classify(String line) {
        if (line.contains("Host key verification failed") || line.contains("REMOTE HOST IDENTIFICATION HAS CHANGED"))
            return ProbeResult.HOST_KEY_REJECTED;
        if (line.contains("Permission denied (")) return ProbeResult.SSH_KEY_REJECTED;
        return null;
    }
}
