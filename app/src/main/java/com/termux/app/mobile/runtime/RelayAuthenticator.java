package com.termux.app.mobile.runtime;

import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.OutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class RelayAuthenticator {

    public enum Result { CONNECTED, REJECTED, VERIFICATION_REQUIRED, ERROR }

    public interface Runner {
        boolean isConnected();
        Result authenticate(char[] password);
        default void disconnect() { }
    }

    private final Runner runner;

    public RelayAuthenticator() {
        this(new ProcessRunner(
            new File(TermuxConstants.TERMUX_HOME_DIR, ".local/bin/relay"),
            new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR, "ssh"),
            new File(TermuxConstants.TERMUX_HOME_DIR, ".local/config/mobile-relay/ssh_config"),
            RuntimeProvisioner.termuxCommandEnvironment()));
    }

    public RelayAuthenticator(Runner runner) { this.runner = runner; }

    public boolean isConnected() { return runner.isConnected(); }
    public void disconnect() { runner.disconnect(); }

    public Result ensureConnected(char[] password) {
        if (runner.isConnected()) return Result.CONNECTED;
        return authenticateProvided(password);
    }

    public Result authenticateProvided(char[] password) {
        if (password == null || password.length == 0) return Result.REJECTED;
        for (char c : password) if (c == '\n' || c == '\r' || c == '\0') return Result.ERROR;
        char[] working = password.clone();
        try {
            return runner.authenticate(working);
        } finally {
            Arrays.fill(working, '\0');
        }
    }

    static final class ProcessRunner implements Runner {
        private final File relay;
        private final File ssh;
        private final File config;
        private final Map<String, String> environment;

        ProcessRunner(File relay, File ssh, File config, Map<String, String> environment) {
            this.relay = relay;
            this.ssh = ssh;
            this.config = config;
            this.environment = environment;
        }

        @Override public boolean isConnected() {
            return check(null);
        }

        private boolean check(File socket) {
            Process process = null;
            try {
                ProcessBuilder builder = socket == null ?
                    process(ssh.getAbsolutePath(), "-F", config.getAbsolutePath(), "-O", "check", "relay") :
                    process(ssh.getAbsolutePath(), "-F", config.getAbsolutePath(), "-S", socket.getAbsolutePath(),
                        "-O", "check", "relay");
                process = start(builder);
                process.getOutputStream().close();
                return waitForExit(process, 10) && process.exitValue() == 0;
            } catch (Exception unavailable) {
                if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
                return false;
            } finally {
                if (process != null) process.destroy();
            }
        }

        @Override public Result authenticate(char[] password) {
            byte[] encoded = encode(password);
            Process process = null;
            File verificationSocket = null;
            try {
                // Updating a password must not reuse an already authenticated master.
                if (isConnected()) {
                    verificationSocket = new File(config.getParentFile(), "verify-" + UUID.randomUUID().toString().substring(0, 8));
                }
                ProcessBuilder builder = verificationSocket == null ?
                    process(relay.getAbsolutePath(), "--", "-MNf", "relay") :
                    process(relay.getAbsolutePath(), "--", "-S", verificationSocket.getAbsolutePath(),
                        "-o", "ControlMaster=yes", "-o", "ControlPersist=30", "-MNf", "relay");
                process = start(builder);
                try (OutputStream input = process.getOutputStream()) {
                    input.write(encoded);
                    input.write('\n');
                }
                if (!waitForExit(process, 90)) {
                    process.destroy();
                    return Result.ERROR;
                }
                if (process.exitValue() == 77) return Result.REJECTED;
                if (process.exitValue() == 78) return Result.VERIFICATION_REQUIRED;
                return process.exitValue() == 0 && check(verificationSocket) ? Result.CONNECTED : Result.ERROR;
            } catch (Exception error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                return Result.ERROR;
            } finally {
                if (process != null) process.destroy();
                if (verificationSocket != null) closeVerificationMaster(verificationSocket);
                Arrays.fill(encoded, (byte) 0);
            }
        }

        private void closeVerificationMaster(File socket) {
            Process cleanup = null;
            try {
                cleanup = start(socket == null ? process(ssh.getAbsolutePath(), "-F", config.getAbsolutePath(), "-O", "exit", "relay") :
                    process(ssh.getAbsolutePath(), "-F", config.getAbsolutePath(),
                    "-S", socket.getAbsolutePath(), "-O", "exit", "relay"));
                cleanup.getOutputStream().close();
                waitForExit(cleanup, 5);
            } catch (Exception ignored) {
                if (ignored instanceof InterruptedException) Thread.currentThread().interrupt();
            } finally {
                if (cleanup != null) cleanup.destroy();
            }
        }

        @Override public void disconnect() { closeVerificationMaster(null); }

        private ProcessBuilder process(String... command) {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.environment().putAll(environment);
            builder.redirectErrorStream(true);
            return builder;
        }

        private static Process start(ProcessBuilder builder) throws IOException {
            Process process = builder.start();
            // File redirection requires API 26. Drain the pipe on Android 7 too,
            // without retaining authentication output or blocking a full pipe.
            Thread drain = new Thread(() -> {
                byte[] buffer = new byte[1024];
                try (InputStream output = process.getInputStream()) {
                    while (output.read(buffer) != -1) Arrays.fill(buffer, (byte) 0);
                } catch (IOException ignored) {
                    // The process may be destroyed at the authentication deadline.
                } finally {
                    Arrays.fill(buffer, (byte) 0);
                }
            }, "relay-auth-output");
            drain.setDaemon(true);
            drain.start();
            return process;
        }

        private static boolean waitForExit(Process process, int seconds) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                try { process.exitValue(); return true; }
                catch (IllegalThreadStateException running) { Thread.sleep(100); }
            }
            return false;
        }

        private static byte[] encode(char[] value) {
            ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(value));
            byte[] result = new byte[encoded.remaining()];
            encoded.get(result);
            if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
            return result;
        }
    }
}
