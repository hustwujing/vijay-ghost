package com.termux.app.mobile.desktop.log;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.util.Base64;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static com.termux.app.mobile.desktop.log.DesktopLogEvent.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class DesktopLogStoreTest {
    static final String ID = "0123456789abcdef0123456789abcdef";
    static final long DAY = 86_400_000L;
    static final long MAX = 2 * 1024 * 1024;
    final Context context = RuntimeEnvironment.getApplication();
    final File root = new File(context.getFilesDir(), "diagnostics/remote-desktop");
    long now = 1704067200000L;
    long elapsed = 10;
    final List<Runnable> tasks = new ArrayList<>();
    DesktopLogStore store;

    DesktopLogStore create() {
        return new DesktopLogStore(context, () -> now, () -> elapsed, DesktopLogStore::write, Runnable::run,
            (task, period) -> {
                tasks.add(task);
                return () -> tasks.remove(task);
            });
    }

    @Before public void setup() {
        store = create();
    }

    DesktopLogEvent event(long seq) {
        return builder(now, seq, Level.INFO, Component.SESSION, Event.READY, ID).build();
    }

    File onlyFile() {
        assertEquals(1, root.listFiles().length);
        return root.listFiles()[0];
    }

    String read() throws Exception {
        return new String(Files.readAllBytes(onlyFile().toPath()), UTF_8);
    }

    @Test public void privateStorageNoBackupAndStableInstallationPseudonym() throws Exception {
        assertEquals(0, context.getApplicationInfo().flags & ApplicationInfo.FLAG_ALLOW_BACKUP);
        String tag = store.targetTag("machine-1");
        assertTrue(tag.matches("[0-9a-f]{16}"));
        assertEquals(tag, create().targetTag("machine-1"));
        String salt = context.getSharedPreferences("remote_desktop_diagnostics", Context.MODE_PRIVATE)
            .getString("salt", null);
        assertEquals(32, Base64.decode(salt, Base64.NO_WRAP).length);
        assertEquals(tag, DesktopLogPolicy.targetTag(Base64.decode(salt, Base64.NO_WRAP), "machine-1"));
        assertFalse(salt.contains("machine-1"));
        assertNotEquals(tag, store.targetTag("machine-2"));
        assertNull(store.targetTag("alice@host"));
        store.append(builder(now, 1, Level.INFO, Component.SESSION, Event.START, "invalid").build());
        store.append(event(1));
        assertEquals(DesktopLogPolicy.encode(event(1)), read());
        assertEquals(1, store.dropped());
        assertFalse(store.clearAll(false));
        assertTrue(onlyFile().exists());
        assertTrue(store.clearAll(true));
        assertEquals(0, root.listFiles().length);
    }

    @Test public void clearPreservesWritesImmediatelyAfterItsQueuePosition() throws Exception {
        store.append(event(1));
        DesktopLogStore ordered = new DesktopLogStore(context, () -> now, () -> elapsed, DesktopLogStore::write,
            task -> { task.run(); store.append(event(2)); }, (task, period) -> () -> {});
        assertTrue(ordered.clearAll(true));
        assertEquals(DesktopLogPolicy.encode(event(2)), read());
    }

    @Test public void interruptedCallerCancelsPendingClearWithoutTouchingFiles() throws Exception {
        store.append(event(1));
        List<Runnable> pending = new ArrayList<>();
        DesktopLogStore paused = new DesktopLogStore(context, () -> now, () -> elapsed,
            DesktopLogStore::write, pending::add, (task, period) -> () -> {});
        Thread.currentThread().interrupt();
        try {
            assertFalse(paused.clearAll(true));
        } finally {
            assertTrue(Thread.interrupted());
        }
        assertEquals(1, paused.dropped());
        pending.forEach(Runnable::run);
        assertEquals(DesktopLogPolicy.encode(event(1)), read());
    }

    @Test public void reservesCountAndSizeBeforeAnInterruptedWrite() throws Exception {
        for (int i = 0; i < 5; i++) {
            store.append(event(i));
            for (File file : root.listFiles()) {
                try (RandomAccessFile out = new RandomAccessFile(file, "rw")) { out.setLength(MAX); }
            }
        }
        assertEquals(5, root.listFiles().length);
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DesktopLogStore interrupted = new DesktopLogStore(context, () -> now, () -> elapsed, (file, bytes) -> {
            DesktopLogStore.write(file, bytes);
            writing.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            throw new IOException();
        }, Runnable::run, (task, period) -> () -> {});
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> attempt = pool.submit(() -> interrupted.append(event(9)));
        try {
            assertTrue(writing.await(3, TimeUnit.SECONDS));
            assertEquals(5, root.listFiles().length);
            assertTrue(Arrays.stream(root.listFiles()).mapToLong(File::length).sum() <= 10 * 1024 * 1024);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        attempt.get(3, TimeUnit.SECONDS);
        assertEquals(1, interrupted.dropped());
        assertEquals(5, root.listFiles().length);
    }

    @Test public void failedClockPersistenceStillCleansAndRetriesAtSameTime() throws Exception {
        store.append(event(1));
        File expired = onlyFile();
        now += DAY * 8;
        for (int i = 0; i < 7; i++) {
            File file = new File(root, "unknown-" + i);
            assertTrue(file.createNewFile());
            assertTrue(file.setLastModified(now - 1000 + i));
        }
        int[] commits = {0};
        Context broken = new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                SharedPreferences prefs = super.getSharedPreferences(name, mode);
                return (SharedPreferences) Proxy.newProxyInstance(getClassLoader(), new Class[]{SharedPreferences.class},
                    (proxy, method, args) -> {
                        if (!method.getName().equals("edit")) return method.invoke(prefs, args);
                        SharedPreferences.Editor editor = prefs.edit();
                        return Proxy.newProxyInstance(getClassLoader(), new Class[]{SharedPreferences.Editor.class},
                            (wrapper, action, values) -> {
                                Object result = action.invoke(editor, values);
                                // Android changes the in-memory values even when the disk commit fails.
                                if (action.getName().equals("commit")) return ++commits[0] > 1;
                                return result == editor ? wrapper : result;
                            });
                    });
            }
        };
        DesktopLogStore failing = new DesktopLogStore(broken, () -> now, () -> elapsed,
            DesktopLogStore::write, Runnable::run, (task, period) -> () -> {});
        failing.cleanup();
        assertEquals(1, failing.dropped());
        assertFalse(expired.exists());
        assertEquals(5, root.listFiles().length);
        assertFalse(new File(root, "unknown-1").exists());
        failing.cleanup();
        assertEquals(2, commits[0]);
        assertEquals(1, failing.dropped());
    }

    @Test public void rotatesBeforeOverflowAllowsExactFitAndEvictsOldest() throws Exception {
        store.append(event(1));
        File first = onlyFile();
        try (RandomAccessFile out = new RandomAccessFile(first, "rw")) {
            out.setLength(MAX - DesktopLogPolicy.encode(event(2)).getBytes(UTF_8).length);
        }
        store.append(event(2));
        assertEquals(MAX, onlyFile().length());
        store.append(event(3));
        assertEquals(2, root.listFiles().length);
        assertEquals(MAX, first.length());
        for (int i = 0; i < 4; i++) {
            for (File file : root.listFiles()) {
                try (RandomAccessFile out = new RandomAccessFile(file, "rw")) { out.setLength(MAX); }
            }
            store.append(event(i));
        }
        assertFalse(first.exists());
        assertEquals(5, root.listFiles().length);
        assertTrue(Arrays.stream(root.listFiles()).mapToLong(File::length).sum() <= 10 * 1024 * 1024);
    }

    @Test public void malformedFilesRespectAgeAndSizeAndNeverEscapeRoot() throws Exception {
        assertTrue(root.mkdirs());
        File old = new File(root, "old");
        Files.write(old.toPath(), "bad line".getBytes(UTF_8));
        assertTrue(old.setLastModified(now - DAY * 8));
        File outside = new File(context.getFilesDir(), "outside");
        Files.write(outside.toPath(), "private".getBytes(UTF_8));
        Files.createSymbolicLink(new File(root, "link").toPath(), outside.toPath());
        for (int i = 0; i < 4; i++) {
            File file = new File(root, "unrecognized-" + i);
            try (RandomAccessFile out = new RandomAccessFile(file, "rw")) { out.setLength(3 * 1024 * 1024); }
            assertTrue(file.setLastModified(now - 1000 + i));
        }
        store.cleanup();
        assertFalse(old.exists());
        assertFalse(new File(root, "unrecognized-0").exists());
        assertTrue(Arrays.stream(root.listFiles()).mapToLong(File::length).sum() <= 10 * 1024 * 1024);
        assertTrue(store.clearAll(true));
        assertEquals("private", new String(Files.readAllBytes(outside.toPath()), UTF_8));
    }

    @Test public void rollbackAfterRestartStillExpiresOldestEvenWhenAppendedRecently() {
        store.append(event(0));
        File first = onlyFile();
        now += 6 * DAY;
        store.append(event(1));
        now -= 100 * DAY;
        elapsed += DAY + 1;
        create().cleanup();
        assertFalse(first.exists());
    }

    @Test public void startupAndDailyCleanupCoalesceAndSchedulingRejectionIsHarmless() throws Exception {
        store.append(event(1));
        File stale = onlyFile();
        now += 8 * DAY;
        store.startMaintenance();
        store.startMaintenance();
        assertEquals(1, tasks.size());
        tasks.get(0).run();
        assertFalse(stale.exists());
        store.append(event(2));
        now += DAY * 8;
        tasks.get(0).run();
        assertEquals(0, root.listFiles().length);
        DesktopLogStore broken = new DesktopLogStore(context, () -> now, () -> elapsed, DesktopLogStore::write, Runnable::run,
            (task, period) -> { throw new RejectedExecutionException(); });
        broken.startMaintenance();
        assertEquals(1, broken.dropped());
        broken.append(event(3));
        assertTrue(read().contains(ID));
    }

    @Test public void serializedAppendAndEndCleanupPreserveCompleteRecords() throws Exception {
        store.append(event(999));
        File full = onlyFile();
        try (RandomAccessFile out = new RandomAccessFile(full, "rw")) { out.setLength(MAX); }
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Future<?>> writes = new ArrayList<>();
        try {
            for (int i = 0; i < 100; i++) {
                int seq = i;
                writes.add(pool.submit(() -> { store.append(event(seq)); store.cleanup(); }));
            }
            for (Future<?> write : writes) write.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(MAX, full.length());
        assertEquals(2, root.listFiles().length);
        File active = Arrays.stream(root.listFiles()).filter(f -> !f.equals(full)).findFirst().get();
        String data = new String(Files.readAllBytes(active.toPath()), UTF_8);
        assertEquals(100, data.split("\n").length);
        for (int i = 0; i < 100; ++i) assertTrue(data.contains(DesktopLogPolicy.encode(event(i))));
        assertEquals(0, store.dropped());
    }

    @Test public void diskFullAndPermissionFailuresDoNotEscapeOrDisableFutureWrites() throws Exception {
        DesktopLogStore failing = new DesktopLogStore(context, () -> now, () -> elapsed,
            (file, bytes) -> {
                if (elapsed == 10) {
                    DesktopLogStore.write(file, Arrays.copyOf(bytes, 10));
                    throw new IOException("ENOSPC");
                }
                if (elapsed == 11) throw new SecurityException();
                DesktopLogStore.write(file, bytes);
            }, Runnable::run, (task, period) -> () -> {});
        elapsed = 20;
        failing.append(event(0));
        elapsed = 10;
        failing.append(event(1));
        elapsed++;
        failing.append(event(2));
        elapsed++;
        failing.append(event(3));
        assertEquals(2, failing.dropped());
        assertEquals(DesktopLogPolicy.encode(event(0)) + DesktopLogPolicy.encode(event(3)), read());
    }

    @Test public void blockedFilesystemCannotStallSessionOrGrowQueueWithoutLimit() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ThreadPoolExecutor writer = DesktopLogStore.newWriter();
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            DesktopLogStore slow = new DesktopLogStore(context, () -> now, () -> elapsed, (file, bytes) -> {
                blocked.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) throw new IOException();
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
                DesktopLogStore.write(file, bytes);
            }, writer, (task, period) -> () -> {});
            DesktopSessionLog session = caller.submit(() -> DesktopSessionLog.start(slow, "machine-1"))
                .get(2, TimeUnit.SECONDS);
            assertTrue(blocked.await(2, TimeUnit.SECONDS));
            caller.submit(() -> {
                for (int i = 0; i < 1000; ++i) session.record(Level.INFO, Component.SSH, Event.STATUS, b -> {});
                session.close();
                DesktopSessionLog.start(slow, "machine-2").close();
                assertTrue(slow.dropped() > 0);
            }).get(2, TimeUnit.SECONDS);
            assertTrue(writer.getQueue().size() <= 256);
            release.countDown();
            writer.shutdown();
            assertTrue(writer.awaitTermination(15, TimeUnit.SECONDS));
            assertTrue(read().contains(session.sessionId));
            assertTrue(read().contains("\"targetTag\""));
        } finally {
            release.countDown();
            writer.shutdownNow();
            caller.shutdownNow();
        }
    }

    @Test public void tagCopyPreservesAllMetadataAndOriginalAndUsesExistingValidation() {
        DesktopLogEvent original = builder(now, 42, Level.WARN, Component.WEBRTC, Event.STATS, ID)
            .stage(Stage.MEDIA_CONNECTING).outcome(Outcome.FAILURE).code(Code.ICE_DIRECT_FAILED)
            .targetTag("abcdef0123456789").durationMs(99).frames(1).bytesIn(7).bytesOut(8)
            .count(10).width(1920).height(1080).build();
        String saved = DesktopLogPolicy.encode(original);
        DesktopLogEvent copy = original.withTargetTag("1111111111111111");
        assertNotSame(original, copy);
        assertEquals(saved.replace("\"abcdef0123456789\"", "\"1111111111111111\""), DesktopLogPolicy.encode(copy));
        assertNull(DesktopLogPolicy.encode(original.withTargetTag("private-host")));
        assertEquals(saved, DesktopLogPolicy.encode(original));
    }

    @Test public void metadataExceptionDropsOnlyThatEvent() throws Exception {
        DesktopSessionLog session = DesktopSessionLog.start(store, null);
        session.record(Level.INFO, Component.SSH, Event.ROUTE, b -> { throw new IllegalStateException(); });
        session.record(Level.INFO, Component.SSH, Event.READY, b -> b.durationMs(9));
        assertEquals(1, store.dropped());
        assertEquals(2, read().split("\n").length);
        assertTrue(read().contains("\"durationMs\":9"));
    }

    @Test public void retainingBuilderCannotChangeQueuedMetadata() throws Exception {
        List<Runnable> pending = new ArrayList<>();
        DesktopLogStore queued = new DesktopLogStore(context, () -> now, () -> elapsed,
            DesktopLogStore::write, pending::add, (task, period) -> () -> {});
        DesktopSessionLog session = DesktopSessionLog.start(queued, "machine");
        Builder[] captured = new Builder[1];
        session.record(Level.INFO, Component.SSH, Event.ROUTE, b -> captured[0] = b.durationMs(7));
        captured[0].durationMs(999).targetTag("untrusted");
        pending.forEach(Runnable::run);
        assertTrue(read().contains("\"durationMs\":7"));
        assertFalse(read().contains("\"durationMs\":999"));
        assertTrue(read().contains(queued.targetTag("machine")));
    }

    @Test public void monotonicDetailDeadlineDoesNotRelaxPolicyAndEndIsFinal() throws Exception {
        DesktopSessionLog session = DesktopSessionLog.start(store, "secret-shortcut");
        assertTrue(session.sessionId.matches("[0-9a-f]{32}"));
        assertFalse(read().contains("secret-shortcut"));
        session.record(Level.DEBUG, Component.SSH, Event.ROUTE, b -> b.durationMs(1));
        session.enableDetail();
        elapsed += 1_799_999;
        session.record(Level.DEBUG, Component.SSH, Event.ROUTE, b -> b.durationMs(2));
        session.record(Level.DEBUG, Component.SSH, Event.ROUTE, b -> b.count(1));
        now -= DAY;
        elapsed++;
        session.record(Level.DEBUG, Component.SSH, Event.ROUTE, b -> b.durationMs(3));
        session.close();
        session.close();
        session.record(Level.INFO, Component.SESSION, Event.READY, b -> {});
        assertEquals(3, read().split("\n").length);
        assertTrue(read().contains("\"durationMs\":2"));
        assertTrue(read().contains("\"event\":\"END\""));
        assertNotEquals(session.sessionId, DesktopSessionLog.start(store, null).sessionId);
    }

    @Test public void mediaAndInputAccumulateInMemoryUntilFiveSecondsAndReset() throws Exception {
        DesktopSessionLog session = DesktopSessionLog.start(store, null);
        for (int i = 0; i < 200; ++i) {
            session.input(Event.TAP_COUNT);
            session.media(Component.VNC, 3, 1, 1);
        }
        session.input(Event.TAP_COUNT, 9);
        session.input(Event.TAP_COUNT, -1);
        session.input(Event.TAP_COUNT, 65536);
        session.record(Level.INFO, Component.INPUT, Event.KEY_COUNT, b -> b.count(1));
        session.record(Level.INFO, Component.VNC, Event.STATS, b -> b.frames(1));
        elapsed += 4999;
        tasks.get(0).run();
        assertEquals(1, read().split("\n").length);
        elapsed++;
        tasks.get(0).run();
        assertTrue(read().contains("\"count\":209"));
        assertTrue(read().contains("\"bytesIn\":600,\"bytesOut\":200,\"frames\":200"));
        assertEquals(3, read().split("\n").length);
        session.input(Event.TAP_COUNT);
        session.media(Component.VNC, 1, 1, 1);
        elapsed += 4999;
        tasks.get(0).run();
        assertEquals(3, read().split("\n").length);
        elapsed++;
        tasks.get(0).run();
        assertEquals(5, read().split("\n").length);
        assertTrue(read().contains("\"count\":1}"));
        session.close();
        assertTrue(tasks.isEmpty());
    }
}
