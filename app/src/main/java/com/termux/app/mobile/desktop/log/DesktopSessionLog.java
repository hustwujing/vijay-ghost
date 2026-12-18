package com.termux.app.mobile.desktop.log;

import java.security.SecureRandom;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.termux.app.mobile.desktop.log.DesktopLogEvent.*;

/** One correlation ID across transports. The owner closes the log after the final disconnect. */
public final class DesktopSessionLog implements AutoCloseable {
    private static final long WINDOW_MS = 5000;
    private final DesktopLogStore store;
    public final String sessionId;
    private String tag; // Confined to the serial writer.
    private long detailUntil, lastFlush;
    private final Runnable cancel;
    private boolean closed;
    private final EnumMap<Event, Long> input = new EnumMap<>(Event.class);
    private final EnumMap<Component, Traffic> media = new EnumMap<>(Component.class);

    private static final class Traffic {
        long in, out, frames;
    }

    public static DesktopSessionLog start(DesktopLogStore store, String shortcutId) {
        return new DesktopSessionLog(store, shortcutId);
    }

    private DesktopSessionLog(DesktopLogStore store, String shortcutId) {
        this.store = store;
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        StringBuilder id = new StringBuilder(32);
        for (byte b : random) id.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        sessionId = id.toString();
        if (shortcutId != null) store.enqueue(() -> tag = store.targetTag(shortcutId));
        lastFlush = store.mono.getAsLong();
        emit(Level.INFO, Component.SESSION, Event.START, b -> {});
        cancel = store.schedule(this::flushDue, WINDOW_MS);
    }

    public synchronized void enableDetail() {
        detailUntil = store.mono.getAsLong() + TimeUnit.MINUTES.toMillis(30);
    }

    public synchronized void record(Level level, Component component, Event event, Consumer<Builder> metadata) {
        if (closed || component == Component.INPUT || event == Event.STATS) return;
        if (level == Level.DEBUG && store.mono.getAsLong() >= detailUntil) return;
        emit(level, component, event, metadata);
    }

    private void emit(Level level, Component component, Event event, Consumer<Builder> metadata) {
        Builder builder = builder(store.wall.getAsLong(), store.mono.getAsLong(), level, component, event, sessionId);
        try {
            metadata.accept(builder);
        } catch (RuntimeException invalidMetadata) {
            store.drop();
            return;
        }
        DesktopLogEvent frozen = builder.targetTag(null).build();
        store.enqueue(() -> store.append(tag == null ? frozen : frozen.withTargetTag(tag)));
    }

    public void input(Event event) { input(event, 1); }

    public synchronized void input(Event event, int delta) {
        if (!closed && delta > 0 && delta <= 65535 && (event == Event.KEY_COUNT || event == Event.TAP_COUNT || event == Event.SCROLL_COUNT))
            input.merge(event, (long) delta, Long::sum);
    }

    /** Add deltas only. No frame or input callback performs filesystem work. */
    public synchronized void media(Component component, long bytesIn, long bytesOut, long frames) {
        if (closed || bytesIn < 0 || bytesOut < 0 || frames < 0) return;
        if (component != Component.VNC && component != Component.WEBRTC && component != Component.CAPTURE) return;
        Traffic traffic = media.computeIfAbsent(component, ignored -> new Traffic());
        traffic.in += bytesIn;
        traffic.out += bytesOut;
        traffic.frames += frames;
    }

    private synchronized void flushDue() {
        long now = store.mono.getAsLong();
        if (closed || now - lastFlush < WINDOW_MS) return;
        lastFlush = now;
        for (Map.Entry<Event, Long> sample : input.entrySet()) {
            emit(Level.INFO, Component.INPUT, sample.getKey(), b -> b.count(sample.getValue()));
        }
        for (Map.Entry<Component, Traffic> sample : media.entrySet()) {
            Traffic t = sample.getValue();
            emit(Level.INFO, sample.getKey(), Event.STATS, b -> b.bytesIn(t.in).bytesOut(t.out).frames(t.frames));
        }
        input.clear();
        media.clear();
    }

    @Override public synchronized void close() {
        if (closed) return;
        if (cancel != null) cancel.run();
        flushDue();
        closed = true;
        emit(Level.INFO, Component.SESSION, Event.END, b -> {});
        store.enqueue(store::cleanup);
    }
}
