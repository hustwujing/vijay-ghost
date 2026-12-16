package com.termux.app.mobile.runtime;

import android.content.Context;
import com.termux.app.TermuxInstaller;
import com.termux.shared.termux.TermuxConstants;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Blocking worker operation; account completion and authentication must wait for it. */
public final class RuntimeSetup {
    private final Context context;
    public RuntimeSetup(Context context) { this.context = context.getApplicationContext(); }

    public void prepare(String account) {
        synchronized (TermuxInstaller.class) {
            if (!RuntimeReadiness.isReady()) initialize();
            RuntimeProvisioner provisioner = new RuntimeProvisioner(context);
            provisioner.provision();
            new PhoneSshAuthorizer().ensurePolicy();
            provisioner.configureRelay(account);
        }
    }

    private void initialize() {
            try {
                BootstrapInstallTransaction.recover(TermuxConstants.TERMUX_PREFIX_DIR);
                TermuxInstaller.installBootstrap(context,
                    RuntimeReadiness.hasIncompleteInitialization(TermuxConstants.TERMUX_PREFIX_DIR));
                RuntimeReadiness.beginInitialization(TermuxConstants.TERMUX_PREFIX_DIR);
                File home = TermuxConstants.TERMUX_HOME_DIR;
                if (!home.isDirectory() && !home.mkdirs()) throw new IOException("Cannot create runtime home");
                String prefix = TermuxConstants.TERMUX_PREFIX_DIR_PATH;
                // Finish package configuration without requiring a user terminal session.
                // The bundled second stage has its own one-time lock for existing installs.
                String command = "set -e\n" +
                    "bash \"$PREFIX/etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh\"\n" +
                    "ssh-keygen -A\n" +
                    "ssh -V\nexpect -v\ntmux -V\n" +
                    "python3 -c 'import ssl, sqlite3, subprocess; subprocess.run([\"ssh\", \"-V\"], check=True)'\n";
                // GNU timeout owns the child process group; TERM is followed by KILL.
                ProcessBuilder builder = new ProcessBuilder(prefix + "/bin/timeout", "-k", "5s", "150s",
                    prefix + "/bin/bash", "-c", command)
                    .directory(home).redirectErrorStream(true);
                Map<String, String> env = builder.environment();
                env.putAll(RuntimeProvisioner.termuxCommandEnvironment());
                env.put("TERMUX_VERSION", com.termux.BuildConfig.VERSION_NAME);
                env.put("TERMUX__USER_ID", "0");
                File preload = new File(prefix, "lib/libtermux-exec-ld-preload.so");
                if (preload.isFile()) env.put("LD_PRELOAD", preload.getAbsolutePath());
                run(builder);
                if (!RuntimeReadiness.hasExecutables(TermuxConstants.TERMUX_PREFIX_DIR))
                    throw new IOException("Required runtime tools are missing");
                RuntimeReadiness.markReady(TermuxConstants.TERMUX_PREFIX_DIR);
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IllegalStateException("Runtime initialization failed", failure);
            }
    }

    private static void run(ProcessBuilder builder) throws IOException, InterruptedException {
        Process process = builder.start();
        process.getOutputStream().close();
        Thread drain = new Thread(() -> {
            try (InputStream output = process.getInputStream()) {
                byte[] buffer = new byte[2048];
                while (output.read(buffer) != -1) { /* No account or key material in diagnostics. */ }
            } catch (IOException ignored) { }
        }, "runtime-setup-output");
        drain.setDaemon(true);
        drain.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
            while (System.nanoTime() < deadline) {
                try {
                    if (process.exitValue() != 0) throw new IOException("Runtime initialization command failed");
                    return;
                } catch (IllegalThreadStateException running) { Thread.sleep(100); }
            }
            throw new IOException("Runtime initialization timed out");
        } finally {
            process.destroy();
            // Let timeout forward termination and reap its process group before unlocking setup.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            boolean interrupted = false;
            while (System.nanoTime() < deadline) {
                try { process.exitValue(); break; }
                catch (IllegalThreadStateException running) {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) { interrupted = true; }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
