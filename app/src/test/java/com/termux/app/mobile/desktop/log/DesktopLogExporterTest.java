package com.termux.app.mobile.desktop.log;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;

import static com.termux.app.mobile.desktop.log.DesktopLogEvent.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class DesktopLogExporterTest {
    private final Context context = RuntimeEnvironment.getApplication();
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final long NOW = 1704067200000L;
    private final DesktopLogStore store = new DesktopLogStore(context, () -> NOW, () -> 42,
        DesktopLogStore::write, Runnable::run, (task, period) -> () -> {});

    @Test public void correlatedExportOnlyAcceptsTypedMacEvents() throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        org.json.JSONArray peer=new org.json.JSONArray()
            .put(NOW+" CAPTURE FIRST_FRAME - -").put(NOW+" CAPTURE READY - private-title")
            .put("secret").put(NOW+" INPUT text - -");
        DesktopLogExporter.export(store,bytes,0,Long.MAX_VALUE,ID,peer);
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))){
            zip.getNextEntry();zip.getNextEntry();
            assertEquals("mac-events.txt",zip.getNextEntry().getName());
            assertEquals("session "+ID+"\n"+NOW+" CAPTURE FIRST_FRAME - -\n",entry(zip));
        }
    }

    private String export(long from, long to, String session) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DesktopLogExporter.export(store, output, from, to, session);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(output.toByteArray()))) {
            assertEquals("manifest.json", zip.getNextEntry().getName());
            assertEquals("{\"v\":1,\"platform\":\"android\"}\n", entry(zip));
            assertEquals("events.jsonl", zip.getNextEntry().getName());
            String events = entry(zip);
            assertNull(zip.getNextEntry());
            return events;
        }
    }

    private String entry(ZipInputStream zip) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int n;
        while ((n = zip.read(buffer)) != -1) out.write(buffer, 0, n);
        return new String(out.toByteArray(), UTF_8);
    }

    @Test public void reconstructsAllFieldsAndDropsMalformedUnknownAndExtraData() throws Exception {
        DesktopLogEvent event = builder(NOW, 42, Level.INFO, Component.WEBRTC, Event.STATS, ID)
            .stage(Stage.MEDIA_CONNECTING).outcome(Outcome.FAILURE).code(Code.ICE_DIRECT_FAILED)
            .targetTag("abcdef0123456789").durationMs(99).frames(1).bytesIn(7).bytesOut(8)
            .count(10).width(1920).height(1080).build();
        store.append(event);
        File file = new File(context.getFilesDir(), "diagnostics/remote-desktop").listFiles()[0];
        String valid = DesktopLogPolicy.encode(event);
        String dirty = valid.replace("{", "{ \"password\":\"secret\",")
            + valid.replace("{", "{\"v\":1,")
            + valid.replace("INFO", "TRACE")
            + valid.replace("STATS", "START")
            + valid.replace("2024-01-01", "2024-02-31")
            + valid.replace("000Z", "0000Z")
            + valid.replace("\"v\":1", "\"v\":2")
            + valid.replace("42", "\"42\"")
            + valid.replace("42", "42.0")
            + valid.replace("42", "9223372036854775808")
            + valid.replace("42", "null")
            + valid.replace("}", "} {}")
            + new String(new char[4096]).replace('\0', ' ') + valid
            + "broken\n"
            + valid.replace("{", "{   ")
            + valid.trim();
        Files.write(file.toPath(), dirty.getBytes(UTF_8));
        assertEquals(valid, export(0, Long.MAX_VALUE, null));
    }

    @Test public void snapshotExcludesWriteImmediatelyAfterItsQueuePosition() throws Exception {
        DesktopLogEvent first = builder(NOW, 1, Level.INFO, Component.SESSION, Event.START, ID).build();
        DesktopLogEvent later = builder(NOW, 2, Level.INFO, Component.SESSION, Event.END, ID).build();
        store.append(first);
        DesktopLogStore ordered = new DesktopLogStore(context, () -> NOW, () -> 42, DesktopLogStore::write,
            task -> { task.run(); store.append(later); }, (task, period) -> () -> {});
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DesktopLogExporter.export(ordered, output, 0, NOW, null);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(output.toByteArray()))) {
            zip.getNextEntry();
            zip.getNextEntry();
            assertEquals(DesktopLogPolicy.encode(first), entry(zip));
        }
        assertEquals(DesktopLogPolicy.encode(first) + DesktopLogPolicy.encode(later), export(0, NOW, null));
    }

    @Test public void slowDestinationDoesNotBlockWritersOrExportLaterAppends() throws Exception {
        DesktopLogEvent first = builder(NOW, 1, Level.INFO, Component.SESSION, Event.START, ID).build();
        DesktopLogEvent later = builder(NOW, 2, Level.INFO, Component.SESSION, Event.END, ID).build();
        store.append(first);
        ExecutorService writer = Executors.newSingleThreadExecutor();
        ByteArrayOutputStream destination = new ByteArrayOutputStream() {
            private boolean started;
            @Override public void write(byte[] bytes, int offset, int length) {
                if (!started) {
                    started = true;
                    try {
                        writer.submit(() -> store.append(later)).get(5, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                super.write(bytes, offset, length);
            }
        };
        try {
            DesktopLogExporter.export(store, destination, 0, NOW, null);
        } finally {
            writer.shutdownNow();
        }
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(destination.toByteArray()))) {
            zip.getNextEntry();
            zip.getNextEntry();
            assertEquals(DesktopLogPolicy.encode(first), entry(zip));
        }
        assertEquals(DesktopLogPolicy.encode(first) + DesktopLogPolicy.encode(later), export(0, NOW, null));
    }

    @Test public void filtersTimeAndSessionAndRejectsInvalidRange() throws Exception {
        DesktopLogEvent first = builder(NOW - 1, 1, Level.INFO, Component.SESSION, Event.START, ID).build();
        DesktopLogEvent other = builder(NOW, 2, Level.INFO, Component.SESSION, Event.START, ID.replace('1', '0')).build();
        store.append(first);
        store.append(other);
        assertEquals(DesktopLogPolicy.encode(first), export(0, Long.MAX_VALUE, ID));
        assertEquals(DesktopLogPolicy.encode(other), export(NOW, NOW, null));
        assertThrows(IllegalArgumentException.class, () -> export(NOW, 0, null));
        assertThrows(IllegalArgumentException.class, () -> export(0, NOW, "raw-host"));
    }
}
