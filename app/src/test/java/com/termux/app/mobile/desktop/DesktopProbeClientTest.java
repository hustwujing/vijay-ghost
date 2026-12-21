package com.termux.app.mobile.desktop;

import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.sshkey.DeviceKeyRecoveryRequiredException;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.termux.app.mobile.desktop.DesktopRoutePlanner.ProbeResult;
import static org.junit.Assert.*;

public class DesktopProbeClientTest {
    @Test public void distinguishesSshHandshakeTimeoutFromGenericFailure() throws Exception {
        assertEquals(ProbeResult.TIMEOUT,run("echo 'Connection timed out during banner exchange' >&2; exit 255"));
        assertEquals(ProbeResult.UNAVAILABLE,run("echo 'SSH unavailable' >&2; exit 255"));
        assertEquals(ProbeResult.HOST_KEY_REJECTED,run("echo 'Connection timed out' >&2; echo 'Host key verification failed' >&2; exit 255"));
    }
    @Test public void explicitRefusalIsDistinctFromUnknownWithoutChangingRouting() {
        try (DesktopProbeClient c = new DesktopProbeClient(
                new Ssh("echo 'channel 0: open failed: connect failed: Connection refused' >&2; exit 255"),2000)) {
            assertEquals(ProbeResult.UNAVAILABLE, c.probe(false));
            assertTrue(c.serviceRefused());
        }
    }
    private static final class Ssh implements DesktopProbeClient.Connection {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch cleared = new CountDownLatch(1);
        final String script;
        volatile Process child;
        Ssh(String script) { this.script = script; }
        @Override public Process start(boolean control) throws Exception {
            child = new ProcessBuilder("/bin/sh", "-c", script).start();
            started.countDown();
            return child;
        }
        @Override public void close() { cleared.countDown(); }
    }

    private static ProbeResult run(String script) throws Exception {
        Ssh ssh = new Ssh(script);
        try (DesktopProbeClient client = new DesktopProbeClient(ssh, 2000)) {
            ProbeResult result = client.probe(false);
            assertTrue(ssh.cleared.await(1, TimeUnit.SECONDS));
            assertTrue(ssh.child.waitFor(1, TimeUnit.SECONDS));
            return result;
        }
    }

    @Test public void strictSshUsesTargetConfigAndOnlyPassesRequestedMode() {
        ConnectionShortcut target = new ConnectionShortcut("test-id", "work", "host.local", "me");
        for (boolean control : new boolean[] {true, false}) {
            ProcessBuilder builder = DesktopProbeClient.command(target, control);
            List<String> args = builder.command();
            assertFalse(builder.redirectErrorStream());
            assertTrue(args.get(0).endsWith("/timeout"));
            assertEquals(Arrays.asList("-k", "0.2s", "4.45s"), args.subList(1, 4));
            List<String> upgrade = DesktopProbeClient.command(target,control,true).command();
            assertEquals("11.45s",upgrade.get(3));
            assertTrue(upgrade.contains("ConnectTimeout=8"));
            assertTrue(upgrade.contains("StrictHostKeyChecking=yes"));
            assertTrue(upgrade.contains("BatchMode=yes"));
            assertTrue(args.get(4).endsWith("/python3"));
            assertEquals(Arrays.asList("-I", "-S", "-c"), args.subList(5, 8));
            assertEquals("--", args.get(9));
            assertTrue(args.get(10).endsWith("/ssh"));
            ConnectionShortcut other = new ConnectionShortcut("other-id", "other", "elsewhere.local", "somebody");
            assertEquals(DesktopProbeClient.command(other, !control).command().get(8), args.get(8));
            assertTrue(args.get(args.indexOf("-F") + 1).endsWith("/targets/test-id.conf"));
            assertTrue(args.contains("StrictHostKeyChecking=yes") && args.contains("BatchMode=yes")
                && args.contains("IdentitiesOnly=yes") && args.contains("ControlMaster=no"));
            assertTrue(args.contains("ControlPath=none"));
            assertEquals("target", args.get(args.size()-2));
            assertEquals("echo VG-REMOTE-START >&2; exec ~/.local/bin/vijay-desktop --probe-" + (control ? "control" : "view"),
                args.get(args.size()-1));
        }
    }

    @Test public void measuresOnlyFixedMilestonesWithoutTrustingStderr() throws Exception {
        try (DesktopProbeClient c = new DesktopProbeClient(new Ssh(
                "echo private-host >&2; echo VG-REMOTE-START >&2; sleep .1; echo VG-PROBE 1 READY"),2000)) {
            assertEquals(ProbeResult.READY,c.probe(false));
            assertFalse(c.timings().contains("—"));
            assertFalse(c.timings().contains("private-host"));
        }
        assertEquals(ProbeResult.UNAVAILABLE,run("echo VG-REMOTE-START >&2; exit 255"));
    }

    @Test public void requiresOneAllowlistedStdoutFrameAndClosedStdin() throws Exception {
        for (String state : new String[]{"READY","LOCKED","LOGIN_WINDOW","CLIENT_UNAVAILABLE",
                "RUNTIME_UNAVAILABLE","PERMISSION_UNAVAILABLE"}) {
            assertEquals(ProbeResult.valueOf(state),
                run("if read secret; then exit 9; fi; echo VG-PROBE 1 " + state));
        }
        for (String record : new String[]{"VG-PROBE 2 READY\\n", "VG-PROBE 1 TIMEOUT\\n", "VG-PROBE 1 ????\\n",
                "VG-PROBE 1 READY", "VG-PROBE 1 READY\\r\\n", "VG-PROBE 1 READY\\nVG-PROBE 1 READY\\n",
                "VG-PROBE 1 READY\\nextra", "VG-PROBE 1 READY\\n\\377", "x".repeat(129)}) {
            assertEquals(record, ProbeResult.UPDATE_REQUIRED, run("printf '" + record + "'"));
        }
        assertEquals(ProbeResult.UPDATE_REQUIRED, run("echo VG-PROBE 1 CLIENT_UNAVAILABLE; exit 65"));
        assertEquals(ProbeResult.CLIENT_UNAVAILABLE, run("exit 127"));
        assertEquals(ProbeResult.RUNTIME_UNAVAILABLE, run("exit 1"));
        assertEquals(ProbeResult.UNAVAILABLE, run("echo VG-PROBE 1 READY; exit 255"));
    }

    @Test public void stderrCannotForgeReadinessOrHideHostKeyRejection() throws Exception {
        assertEquals(ProbeResult.UNAVAILABLE, run("echo VG-PROBE 1 READY >&2; exit 255"));
        assertEquals(ProbeResult.LOCKED, run("echo VG-PROBE 1 READY >&2; echo VG-PROBE 1 LOCKED"));
        assertEquals(ProbeResult.HOST_KEY_REJECTED,
            run("echo VG-PROBE 1 READY; echo 'Host key verification failed.' >&2; exit 255"));
        assertEquals(ProbeResult.SSH_KEY_REJECTED, run("echo 'Permission denied (publickey).' >&2; exit 255"));
        assertEquals(ProbeResult.READY,
            run("head -c 131072 /dev/zero >&2; echo VG-PROBE 1 READY"));
    }

    @Test public void sshSecurityDiagnosticsSurviveLongPrefixesAndChunkSplits() throws Exception {
        assertEquals(ProbeResult.HOST_KEY_REJECTED, run(
            "head -c 65536 /dev/zero >&2; echo 'Host key verification failed.' >&2; exit 255"));
        assertEquals(ProbeResult.SSH_KEY_REJECTED, run(
            "head -c 4090 /dev/zero >&2; printf 'Permis' >&2; sleep 0.05; printf 'sion denied (publickey)' >&2; exec sleep 20"));
        assertEquals(ProbeResult.HOST_KEY_REJECTED, run(
            "head -c 8190 /dev/zero >&2; printf 'REMOTE HOST IDENTIFICATION HAS CHANGED' >&2; exec sleep 20"));
    }

    @Test public void realSupervisorCleansTermIgnoringSshAndProxyOnEveryExit() throws Exception {
        for (String mode : new String[]{"timeout", "malformed", "close", "ssh-exited"}) {
            Path pids = Files.createTempFile("probe-child-", ".txt");
            try {
                ConnectionShortcut target = new ConnectionShortcut("test", "work", "host.local", "me");
                List<String> args = DesktopProbeClient.command(target, false).command();
                // GNU timeout is bundled on Android. Run its exact inner command with the host Python.
                List<String> local = new ArrayList<>(args.subList(4, 10));
                local.set(0, "python3");
                String script = "trap '' TERM; sleep 10 & echo $$ $! > \"$1\"; ";
                if (mode.equals("malformed")) script += "echo VG-PROBE 2 READY; ";
                script += mode.equals("ssh-exited") ? "exit 255" : "wait";
                local.addAll(Arrays.asList("/bin/sh", "-c", script, "child", pids.toString()));
                DesktopProbeClient.Connection ssh = control -> new ProcessBuilder(local).start();
                try (DesktopProbeClient client = new DesktopProbeClient(ssh, mode.equals("timeout") ? 1200 : 3000)) {
                    FutureTask<ProbeResult> result = new FutureTask<>(() -> client.probe(false));
                    new Thread(result).start();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                    while (Files.size(pids) == 0 && System.nanoTime() < deadline) Thread.sleep(10);
                    assertTrue(mode, Files.size(pids) > 0);
                    if (mode.equals("close")) client.close();
                    ProbeResult expected = mode.equals("close") ? ProbeResult.CANCELLED :
                        mode.equals("malformed") ? ProbeResult.UPDATE_REQUIRED :
                        mode.equals("timeout") ? ProbeResult.TIMEOUT : ProbeResult.UNAVAILABLE;
                    assertEquals(mode, expected, result.get(2, TimeUnit.SECONDS));
                    for (String pid : new String(Files.readAllBytes(pids)).trim().split(" ")) {
                        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
                        while (alive(pid) && System.nanoTime() < end) Thread.sleep(10);
                        assertFalse(mode + " left child " + pid, alive(pid));
                    }
                }
            } finally {
                Files.deleteIfExists(pids);
            }
        }
    }

    private static boolean alive(String pid) throws Exception {
        Process check = new ProcessBuilder("ps", "-o", "stat=", "-p", pid).start();
        String state = new String(check.getInputStream().readAllBytes()).trim();
        check.waitFor();
        return !state.isEmpty() && !state.startsWith("Z");
    }

    @Test public void protocolErrorsAndSecurityRejectionsDoNotBecomeTimeouts() throws Exception {
        assertEquals(ProbeResult.UPDATE_REQUIRED, run("exit 0"));
        for (String bad : new String[]{"VG-PROBE 2 READY", "VG-PROBE 1 INVALID", "junk"}) {
            assertEquals(ProbeResult.UPDATE_REQUIRED, run("echo '" + bad + "'; exec sleep 20"));
        }
        assertEquals(ProbeResult.HOST_KEY_REJECTED, run("echo 'Host key verification failed.' >&2; exec sleep 20"));
        assertEquals(ProbeResult.SSH_KEY_REJECTED, run("echo 'Permission denied (publickey).' >&2; exec sleep 20"));
        long start = System.nanoTime();
        assertEquals(ProbeResult.HOST_KEY_REJECTED,
            run("printf 'Host key verification failed.' >&2; exec sleep 20"));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1));
    }

    @Test public void failedKeyPreparationAndCleanupStopRouting() {
        for (boolean cleanup : new boolean[]{false, true}) {
            DesktopProbeClient.Connection connection = new DesktopProbeClient.Connection() {
                @Override public void prepare() {
                    if (!cleanup) throw new IllegalStateException("key unavailable");
                }
                @Override public Process start(boolean control) throws Exception {
                    return new ProcessBuilder("/bin/sh", "-c", "echo VG-PROBE 1 READY").start();
                }
                @Override public void close() {
                    if (cleanup) throw new IllegalStateException("key cleanup failed");
                }
            };
            try (DesktopProbeClient client = new DesktopProbeClient(connection, 2000)) {
                assertEquals(DesktopRoutePlanner.Route.STOP, DesktopRoutePlanner.initial(client.probe(false)));
            }
        }
    }

    @Test public void stagingIoErrorsAndRecoveryErrorsAreSecurityStops() {
        for (Exception failure : new Exception[]{new IOException("stage failed"),
                new DeviceKeyRecoveryRequiredException("restore failed", null)}) {
            DesktopProbeClient.Connection connection = new DesktopProbeClient.Connection() {
                @Override public void prepare() throws IOException {
                    if (failure instanceof IOException) throw (IOException) failure;
                    throw (RuntimeException) failure;
                }
                @Override public Process start(boolean control) {
                    throw new AssertionError("failed staging must not start ssh");
                }
            };
            try (DesktopProbeClient client = new DesktopProbeClient(connection, 2000)) {
                assertEquals(ProbeResult.SSH_KEY_REJECTED, client.probe(false));
            }
        }
    }

    @Test public void keyCleanupFailureAlsoStopsATimedOutProbe() {
        DesktopProbeClient.Connection connection = new DesktopProbeClient.Connection() {
            @Override public Process start(boolean control) throws Exception {
                return new ProcessBuilder("/bin/sh", "-c", "exec sleep 20").start();
            }
            @Override public void close() { throw new IllegalStateException("key cleanup failed"); }
        };
        try (DesktopProbeClient client = new DesktopProbeClient(connection, 300)) {
            assertEquals(DesktopRoutePlanner.Route.STOP, DesktopRoutePlanner.initial(client.probe(false)));
        }
    }

    @Test public void deadlineIncludesStartupAndEof() throws Exception {
        for (String script : new String[]{"echo VG-PROBE 1 READY; exec sleep 20", "exec sleep 20"}) {
            Ssh ssh = new Ssh(script);
            try (DesktopProbeClient client = new DesktopProbeClient(ssh, 150)) {
                long start = System.nanoTime();
                assertEquals(ProbeResult.TIMEOUT, client.probe(false));
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1));
                assertTrue(ssh.cleared.await(1, TimeUnit.SECONDS));
                assertTrue(ssh.child.waitFor(1, TimeUnit.SECONDS));
            }
        }
        try (DesktopProbeClient client = new DesktopProbeClient(control -> {
            Thread.sleep(20000);
            throw new AssertionError();
        }, 100)) {
            assertEquals(ProbeResult.TIMEOUT, client.probe(true));
        }
    }

    @Test public void cancellationKillsChildAndPreventsLaterProbes() throws Exception {
        Ssh ssh = new Ssh("exec sleep 20");
        DesktopProbeClient client = new DesktopProbeClient(ssh, 5000);
        FutureTask<ProbeResult> result = new FutureTask<>(() -> client.probe(false));
        new Thread(result).start();
        assertTrue(ssh.started.await(1, TimeUnit.SECONDS));
        client.close();
        assertEquals(ProbeResult.CANCELLED, result.get(1, TimeUnit.SECONDS));
        assertTrue(ssh.cleared.await(1, TimeUnit.SECONDS));
        assertTrue(ssh.child.waitFor(1, TimeUnit.SECONDS));
        assertEquals(ProbeResult.CANCELLED, client.probe(true));
    }
}
