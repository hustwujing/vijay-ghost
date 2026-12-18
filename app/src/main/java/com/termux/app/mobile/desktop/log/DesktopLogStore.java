package com.termux.app.mobile.desktop.log;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One private store per application. A segment's name records its creation, never its last append. */
public final class DesktopLogStore {
    private static final long DAY = TimeUnit.DAYS.toMillis(1);
    private static final long MAX_FILE = 2 * 1024 * 1024;
    private static final long MAX_TOTAL = 10 * 1024 * 1024;
    private static final Pattern NAME = Pattern.compile("events-([0-9]{1,15})-([0-9]{9})\\.jsonl");
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor();
    private static DesktopLogStore instance;

    interface Writer { void append(File file, byte[] bytes) throws IOException; }
    interface Scheduler { Runnable schedule(Runnable task, long periodMs); }

    private final Context context;
    final LongSupplier wall, mono;
    private final Writer writer;
    private final Executor worker;
    private final Scheduler scheduler;
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private long highWater;
    private long elapsedAnchor = -1;
    private boolean clockDirty;

    static ThreadPoolExecutor newWriter() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(128));
    }

    public static synchronized DesktopLogStore get(Context context) {
        if (instance == null) {
            instance = new DesktopLogStore(context.getApplicationContext(), System::currentTimeMillis,
                SystemClock::elapsedRealtime, DesktopLogStore::write, newWriter(), (task, period) -> {
                    ScheduledFuture<?> future = TIMER.scheduleWithFixedDelay(task, 0, period, TimeUnit.MILLISECONDS);
                    return () -> future.cancel(false);
                });
        }
        return instance;
    }

    DesktopLogStore(Context context, LongSupplier wall, LongSupplier mono, Writer writer, Executor worker, Scheduler scheduler) {
        this.context = context;
        this.wall = wall;
        this.mono = mono;
        this.writer = writer;
        this.worker = worker;
        this.scheduler = scheduler;
    }

    public void startMaintenance() {
        if (scheduled.compareAndSet(false, true) && schedule(() -> enqueue(this::cleanup), DAY) == null)
            scheduled.set(false);
    }

    // Never acquire the filesystem monitor from connection callbacks, even when the queue is full.
    boolean enqueue(Runnable task) {
        try {
            worker.execute(task);
            return true;
        } catch (RuntimeException unavailable) {
            drop();
            return false;
        }
    }

    // The operation itself takes its place in the queue. Only its background caller waits.
    private <T> T ordered(Callable<T> operation, Consumer<T> discard) throws IOException {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (!enqueue(() -> {
            if (result.isCancelled()) return;
            try {
                T value = operation.call();
                if (!result.complete(value)) discard.accept(value);
            } catch (Exception failure) {
                result.completeExceptionally(failure);
            }
        })) throw new IOException();
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException | TimeoutException abandoned) {
            // Close descriptors even if completion raced cancellation.
            if (!result.cancel(false)) result.thenAccept(discard);
            if (abandoned instanceof InterruptedException) Thread.currentThread().interrupt();
            drop();
            throw new IOException();
        } catch (ExecutionException failed) {
            drop();
            throw new IOException();
        }
    }

    Runnable schedule(Runnable task, long period) {
        try {
            return scheduler.schedule(task, period);
        } catch (RuntimeException unavailable) {
            drop();
            return null;
        }
    }

    void drop() { dropped.incrementAndGet(); }

    public long dropped() { return dropped.get(); }

    private SharedPreferences preferences() {
        return context.getSharedPreferences("remote_desktop_diagnostics", Context.MODE_PRIVATE);
    }

    synchronized String targetTag(String shortcutId) {
        if (shortcutId == null) return null;
        try {
            SharedPreferences prefs = preferences();
            String encoded = prefs.getString("salt", null);
            byte[] salt;
            if (encoded == null) {
                salt = new byte[32];
                new SecureRandom().nextBytes(salt);
                if (!prefs.edit().putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP)).commit()) {
                    drop();
                    return null;
                }
            } else {
                salt = Base64.decode(encoded, Base64.NO_WRAP);
            }
            return DesktopLogPolicy.targetTag(salt, shortcutId);
        } catch (RuntimeException unavailable) {
            drop();
            return null;
        }
    }

    // Persist the elapsed-time anchor as well. A rolled-back wall clock must not freeze the cutoff.
    private long cleanupTime() {
        long elapsed = mono.getAsLong();
        SharedPreferences prefs;
        try {
            prefs = preferences();
            long saved = prefs.getLong("highWater", 0);
            if (elapsedAnchor < 0 || saved > highWater) {
                elapsedAnchor = prefs.getLong("elapsed", elapsed);
                highWater = saved;
            }
        } catch (RuntimeException unavailable) {
            prefs = null;
            drop();
        }
        long delta = elapsedAnchor < 0 ? 0 : Math.max(0, elapsed - elapsedAnchor);
        long now = Math.max(wall.getAsLong(), highWater + delta);
        clockDirty |= now != highWater || elapsed != elapsedAnchor;
        highWater = now;
        elapsedAnchor = elapsed;
        // A failed commit can still change Android's memory cache. Keep the cutoff and retry.
        if (clockDirty && prefs != null) {
            try {
                clockDirty = !prefs.edit().putLong("highWater", now).putLong("elapsed", elapsed).commit();
            } catch (RuntimeException unavailable) {
                clockDirty = true;
            }
            if (clockDirty) drop();
        }
        return now;
    }

    private File directory() throws IOException {
        File files = context.getFilesDir();
        if (files == null) throw new IOException();
        File root = new File(files.getCanonicalFile(), "diagnostics/remote-desktop");
        if (!root.equals(root.getCanonicalFile()) || (!root.isDirectory() && !root.mkdirs()))
            throw new IOException();
        return root;
    }

    private static File[] entries(File root) throws IOException {
        File[] files = root.listFiles();
        if (files == null) throw new IOException();
        return files;
    }

    private static void delete(File file) throws IOException {
        if (!file.delete()) throw new IOException();
    }

    private static final class Segment {
        final File file;
        final long created;
        final int sequence;

        Segment(File file) {
            this.file = file;
            Matcher match = NAME.matcher(file.getName());
            if (match.matches()) {
                created = Long.parseLong(match.group(1));
                sequence = Integer.parseInt(match.group(2));
            } else {
                created = file.lastModified();
                sequence = -1;
            }
        }
    }

    private static List<Segment> retained(File root, long now) throws IOException {
        List<Segment> result = new ArrayList<>();
        for (File file : entries(root)) {
            if (!file.equals(file.getCanonicalFile()) || !file.isFile()) {
                delete(file);
                continue;
            }
            Segment segment = new Segment(file);
            if (segment.created <= now - 7 * DAY || segment.created > now) delete(file);
            else result.add(segment);
        }
        result.sort(Comparator.comparingLong((Segment s) -> s.created).thenComparing(s -> s.file.getName()));
        reserve(result, 0, 0);
        return result;
    }

    private static void reserve(List<Segment> segments, int extraFiles, long bytes) throws IOException {
        long total = bytes;
        for (Segment segment : segments) total += segment.file.length();
        while (segments.size() + extraFiles > 5 || total > MAX_TOTAL) {
            File oldest = segments.remove(0).file;
            total -= oldest.length();
            delete(oldest);
        }
    }

    static void write(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(bytes);
        }
    }

    synchronized void append(DesktopLogEvent event) {
        String line = DesktopLogPolicy.encode(event);
        if (line == null) {
            drop();
            return;
        }
        try {
            byte[] bytes = line.getBytes(UTF_8);
            File root = directory();
            long now = cleanupTime();
            List<Segment> segments = retained(root, now);
            reserve(segments, 0, bytes.length);
            Segment active = null;
            for (Segment segment : segments) if (segment.sequence >= 0) active = segment;
            if (active == null || active.file.length() + bytes.length > MAX_FILE) {
                reserve(segments, 1, bytes.length);
                // Atomic exclusive creation in the final location. Never rename or truncate a live segment.
                int sequence = active != null && active.created == now ? active.sequence + 1 : 0;
                String name = String.format(Locale.ROOT, "events-%d-%09d.jsonl", now, sequence);
                File file = new File(root, name);
                if (!file.createNewFile()) throw new IOException();
                active = new Segment(file);
            }
            long originalLength = active.file.length();
            try {
                writer.append(active.file, bytes);
            } catch (IOException | RuntimeException partial) {
                // Avoid joining an interrupted write to the next valid JSON line.
                if (active.file.length() > originalLength) {
                    try (RandomAccessFile file = new RandomAccessFile(active.file, "rw")) {
                        file.setLength(originalLength);
                    }
                }
                throw partial;
            }
        } catch (IOException | RuntimeException unavailable) {
            drop();
        }
    }

    synchronized void cleanup() {
        try {
            retained(directory(), cleanupTime());
        } catch (IOException | RuntimeException unavailable) {
            drop();
        }
    }

    /** Call from a background thread only, after user confirmation. */
    public boolean clearAll(boolean confirmed) {
        if (!confirmed) return false;
        try {
            return ordered(this::clearNow, ignored -> {});
        } catch (IOException unavailable) {
            return false;
        }
    }

    private synchronized boolean clearNow() throws IOException {
        for (File file : entries(directory())) delete(file);
        return true;
    }

    static final class Snapshot {
        final FileInputStream stream;
        final long length;

        Snapshot(File file) throws IOException {
            length = file.length();
            stream = new FileInputStream(file);
        }

        void close() {
            try { stream.close(); } catch (IOException ignored) {}
        }
    }

    // Open bounded snapshots under the lock. Slow archive destinations must not block writers.
    List<Snapshot> snapshot() throws IOException {
        return ordered(this::openSnapshots, files -> files.forEach(Snapshot::close));
    }

    private synchronized List<Snapshot> openSnapshots() throws IOException {
        List<Snapshot> files = new ArrayList<>();
        try {
            for (Segment segment : retained(directory(), cleanupTime())) {
                if (segment.sequence >= 0) files.add(new Snapshot(segment.file));
            }
            return files;
        } catch (IOException | RuntimeException unavailable) {
            for (Snapshot file : files) file.close();
            throw new IOException();
        }
    }
}
