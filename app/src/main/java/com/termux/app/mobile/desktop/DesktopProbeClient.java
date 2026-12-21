package com.termux.app.mobile.desktop;

import static com.termux.app.mobile.desktop.log.DesktopLogEvent.*;

import android.content.Context;
import android.os.Build;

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
    private static final byte[] HOST_FAILED = ascii("Host key verification failed");
    private static final byte[] HOST_CHANGED = ascii("REMOTE HOST IDENTIFICATION HAS CHANGED");
    private static final byte[] KEY_DENIED = ascii("Permission denied (");
    private static final byte[] REFUSED = ascii("connect failed: Connection refused");
    private static final byte[] MAC_STARTED = ascii("VG-REMOTE-START");
    private static final byte[] TIMED_OUT = ascii("timed out");
    private volatile boolean handshakeTimeout;
    private volatile long startedAt, acquiredAt, launchedAt, remoteAt, replyAt, finishedAt;

    private String elapsed(long start, long end) {
        if (start == 0) return "—";
        if (end == 0) return "未完成（"+TimeUnit.NANOSECONDS.toMillis(Math.max(0,finishedAt-start))+" ms）";
        return end < start ? "—" : TimeUnit.NANOSECONDS.toMillis(end-start)+" ms";
    }

    String timings() {
        return "排队 " + elapsed(startedAt,acquiredAt) + " · 准备 " + elapsed(acquiredAt,launchedAt)
            + "\nSSH 建连 " + elapsed(launchedAt,remoteAt) + " · Mac 响应 " + elapsed(remoteAt,replyAt)
            + "\n总计 " + elapsed(startedAt,finishedAt);
    }

    void recordTimings(com.termux.app.mobile.desktop.log.DesktopSessionLog log) {
        if (log == null) return;
        recordPhase(log, Component.ROUTER, Stage.ROUTING, startedAt, acquiredAt);
        recordPhase(log, Component.CREDENTIALS, Stage.ROUTING, acquiredAt, launchedAt);
        recordPhase(log, Component.SSH, Stage.SSH_CONNECTING, launchedAt, remoteAt);
        recordPhase(log, Component.LAUNCHER, Stage.ROUTING, remoteAt, replyAt);
    }

    private void recordPhase(com.termux.app.mobile.desktop.log.DesktopSessionLog log,
                             Component component, Stage stage, long start, long end) {
        if (start == 0) return;
        long duration = TimeUnit.NANOSECONDS.toMillis(Math.max(0,(end==0 ? finishedAt : end)-start));
        log.record(Level.INFO, component, Event.STATUS, b -> b.stage(stage).durationMs(duration)
            .outcome(end==0 ? Outcome.FAILURE : Outcome.SUCCESS));
    }
    private static final int OVERLAP = Math.max(REFUSED.length,
        Math.max(HOST_CHANGED.length, Math.max(HOST_FAILED.length, KEY_DENIED.length))) - 1;
    private volatile boolean serviceRefused;

    public boolean serviceRefused() { return serviceRefused; }

    // GNU timeout bounds the supervisor. The separate SSH group also contains ProxyCommand
    // descendants, even if ssh exits first. No host, account or path enters the script.
    private static final String SUPERVISOR =
        "import os, signal, subprocess, sys, time\n" +
        "stopping = False\n" +
        "def stop(*_):\n" +
        "    global stopping\n" +
        "    stopping = True\n" +
        "signal.signal(signal.SIGTERM, stop)\n" +
        "signal.signal(signal.SIGINT, stop)\n" +
        "child = subprocess.Popen(sys.argv[2:], stdin=subprocess.DEVNULL, start_new_session=True)\n" +
        "try:\n" +
        "    while not stopping and child.poll() is None:\n" +
        "        time.sleep(0.01)\n" +
        "finally:\n" +
        "    try:\n" +
        "        os.killpg(child.pid, signal.SIGTERM)\n" +
        "        time.sleep(0.05)\n" +
        "        os.killpg(child.pid, signal.SIGKILL)\n" +
        "    except ProcessLookupError:\n" +
        "        pass\n" +
        "    child.wait()\n" +
        "sys.exit(124 if stopping else child.returncode)\n";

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
    private final Object cleanupLock = new Object();
    private volatile long deadline;
    private volatile ProbeResult terminal;
    private FutureTask<ProbeResult> running;

    public DesktopProbeClient(Context context, ConnectionShortcut machine) {
        this(context, machine, false);
    }

    // A live VNC session remains usable while a fresh SSH connection and Mac probe run.
    DesktopProbeClient(Context context, ConnectionShortcut machine, boolean upgrading) {
        this(new Target(context.getApplicationContext(), machine, upgrading), upgrading ? 12000 : 5000);
    }

    DesktopProbeClient(Connection connection, long timeoutMillis) {
        this.connection = connection;
        this.timeoutMillis = timeoutMillis;
    }

    static ProcessBuilder command(ConnectionShortcut machine, boolean control) {
        return command(machine, control, false);
    }

    static ProcessBuilder command(ConnectionShortcut machine, boolean control, boolean upgrading) {
        File config = new File(TermuxConstants.TERMUX_HOME_DIR,
            ".local/config/mobile-relay/targets/" + machine.getId() + ".conf");
        String bin = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH;
        ProcessBuilder builder = new ProcessBuilder(new File(bin, "timeout").getPath(), "-k", "0.2s", upgrading ? "11.45s" : "4.45s",
            new File(bin, "python3").getPath(), "-I", "-S", "-c", SUPERVISOR, "--", new File(bin, "ssh").getPath(),
            "-T", "-F", config.getPath(), "-o", "BatchMode=yes", "-o", upgrading ? "ConnectTimeout=8" : "ConnectTimeout=5",
            "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ControlMaster=no", "-o", "ControlPath=none",
            "target", "echo VG-REMOTE-START >&2; exec ~/.local/bin/vijay-desktop --probe-" + (control ? "control" : "view"));
        builder.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
        return builder;
    }

    private static final class Target implements Connection {
        private final Context context;
        private final ConnectionShortcut machine;
        private volatile DeviceSshKeyManager staged;

        private final boolean upgrading;
        Target(Context context, ConnectionShortcut machine, boolean upgrading) {
            this.context = context;
            this.machine = machine;
            this.upgrading = upgrading;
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
            return command(machine, control, upgrading).start();
        }

        @Override public boolean keyPending() { return staged != null; }

        @Override public void close() {
            if (staged != null) staged.clearStagedPrivateKey();
            staged = null;
        }
    }

    public ProbeResult probe(boolean control) {
        startedAt = System.nanoTime();
        ProbeResult result = runProbe(control);
        finishedAt = System.nanoTime();
        return result;
    }

    private ProbeResult runProbe(boolean control) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        FutureTask<ProbeResult> task = new FutureTask<>(() -> exchange(control));
        synchronized (this) {
            if (closed || running != null) return ProbeResult.CANCELLED;
            deadline = end;
            running = task;
            new Thread(task, "desktop-probe").start();
        }
        boolean stopping = false;
        try {
            // Include destruction and key cleanup in the same total budget.
            long cleanup = TimeUnit.MILLISECONDS.toNanos(Math.min(350, timeoutMillis / 4));
            try {
                return task.get(deadline - System.nanoTime() - cleanup, TimeUnit.NANOSECONDS);
            } catch (TimeoutException elapsed) {
                stopping = true;
                Process process = child;
                if (process != null) {
                    terminate(process);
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
        if (process != null) terminate(process);
    }

    private void terminate(Process process) {
        synchronized (cleanupLock) {
            if (exited(process)) return;
            process.destroy(); // GNU timeout forwards TERM to the fixed supervisor.
            if (waitForExit(process, 240)) return;
            if (Build.VERSION.SDK_INT >= 26) process.destroyForcibly();
            waitForExit(process, 60);
        }
    }

    // Timed Process.waitFor is unavailable on API 24 and 25.
    private boolean waitForExit(Process process, long millis) {
        long end = Math.min(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis));
        boolean interrupted = false;
        try {
            while (System.nanoTime() < end) {
                if (exited(process)) return true;
                try { Thread.sleep(5); }
                catch (InterruptedException cancelled) { interrupted = true; }
            }
            return exited(process);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static boolean exited(Process process) {
        try {
            process.exitValue();
            return true;
        } catch (IllegalThreadStateException running) {
            return false;
        }
    }

    private ProbeResult exchange(boolean control) throws Exception {
        // The staged SSH key is shared. Always retire it before releasing the connection lock.
        synchronized (RelayConnectionLock.INSTANCE) {
            if (closed) return ProbeResult.CANCELLED;
            acquiredAt = System.nanoTime();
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
                launchedAt = System.nanoTime();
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
                        if (result != null) replyAt = System.nanoTime();
                    }
                    if (result == ProbeResult.UPDATE_REQUIRED) return reject(process, result);
                    int exit = process.waitFor();
                    ProbeResult diagnostic = errors.get();
                    if (diagnostic != null) return diagnostic;
                    if (exit == 65 || (exit == 0 && result == null)) return reject(process, ProbeResult.UPDATE_REQUIRED);
                    if (exit == 126 || exit == 127) return ProbeResult.CLIENT_UNAVAILABLE;
                    if (exit == 124 || exit == 137) return ProbeResult.TIMEOUT;
                    if (exit == 255) return handshakeTimeout ? ProbeResult.TIMEOUT : ProbeResult.UNAVAILABLE;
                    if (exit != 0) return ProbeResult.RUNTIME_UNAVAILABLE;
                    return result;
                } finally {
                    terminate(process);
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
            // Keep just enough tail for any token crossing a read boundary. Never retain a line.
            byte[] window = new byte[4096 + OVERLAP];
            int tail = 0;
            for (int count; (count = input.read(window, tail, 4096)) != -1;) {
                int length = tail + count;
                // Timing only. The marker is never used to authenticate or accept a frame.
                if (remoteAt == 0 && contains(window, length, MAC_STARTED)) remoteAt = System.nanoTime();
                if (contains(window, length, TIMED_OUT)) handshakeTimeout = true;
                if (contains(window, length, HOST_FAILED) || contains(window, length, HOST_CHANGED))
                    return reject(process, ProbeResult.HOST_KEY_REJECTED);
                if (contains(window, length, KEY_DENIED)) return reject(process, ProbeResult.SSH_KEY_REJECTED);
                if (contains(window, length, REFUSED)) serviceRefused = true;
                tail = Math.min(OVERLAP, length);
                System.arraycopy(window, length - tail, window, 0, tail);
            }
            return null;
        }
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static boolean contains(byte[] window, int length, byte[] token) {
        for (int i = 0; i <= length - token.length; i++) {
            int j = 0;
            while (j < token.length && window[i+j] == token[j]) j++;
            if (j == token.length) return true;
        }
        return false;
    }

    private ProbeResult reject(Process process, ProbeResult problem) {
        terminal = problem;
        terminate(process);
        return problem;
    }
}
