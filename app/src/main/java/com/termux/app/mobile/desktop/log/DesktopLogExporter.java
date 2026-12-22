package com.termux.app.mobile.desktop.log;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.termux.app.mobile.desktop.log.DesktopLogEvent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Export a fresh archive on a worker thread. No raw content or source filenames cross this boundary. */
public final class DesktopLogExporter {
    private static final DateTimeFormatter UTC = new DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT);

    private DesktopLogExporter() {}

    /** Inclusive Unix millisecond range. Null session selects all sessions. The caller owns the destination. */
    public static void export(DesktopLogStore store, OutputStream destination, long from, long to, String session)
        throws IOException {
        export(store,destination,from,to,session,null);
    }

    public static void export(DesktopLogStore store, OutputStream destination, long from, long to, String session,
                              org.json.JSONArray peer) throws IOException {
        if (from < 0 || to < from || (session != null && !DesktopLogPolicy.isSessionId(session)))
            throw new IllegalArgumentException();
        List<DesktopLogStore.Snapshot> files = store.snapshot();
        try (ZipOutputStream zip = new ZipOutputStream(new FilterOutputStream(destination) {
            @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); }
            @Override public void close() throws IOException { flush(); }
        })) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write("{\"v\":1,\"platform\":\"android\"}\n".getBytes(UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("events.jsonl"));
            for (DesktopLogStore.Snapshot file : files) rewrite(file, zip, from, to, session);
            zip.closeEntry();
            if(session!=null && peer!=null){
                zip.putNextEntry(new ZipEntry("mac-events.txt"));
                zip.write(("session "+session+"\n").getBytes(UTF_8));
                for(int i=0;i<Math.min(80,peer.length());i++){
                    String[] parts=peer.optString(i).split(" ");
                    if(parts.length!=5||!parts[0].matches("[0-9]{13}"))continue;
                    try {
                        Component.valueOf(parts[1]); Event.valueOf(parts[2]);
                        if(!parts[3].equals("-"))Outcome.valueOf(parts[3]);
                        if(!parts[4].equals("-"))Code.valueOf(parts[4]);
                        zip.write((String.join(" ",parts)+"\n").getBytes(UTF_8));
                    }catch(IllegalArgumentException invalid){ /* Never copy free-form text. */ }
                }
                zip.closeEntry();
            }
        } finally {
            for (DesktopLogStore.Snapshot file : files) file.close();
        }
    }

    private static void rewrite(DesktopLogStore.Snapshot file, OutputStream out, long from, long to, String session)
        throws IOException {
        byte[] buffer = new byte[8192];
        byte[] line = new byte[DesktopLogPolicy.MAX_LINE_BYTES];
        int length = 0;
        long remaining = file.length;
        while (remaining > 0) {
            int n = file.stream.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (n < 0) break;
            remaining -= n;
            for (int i = 0; i < n; ++i) {
                if (buffer[i] != '\n') {
                    if (length < line.length) line[length++] = buffer[i];
                    continue;
                }
                // Include the LF in the size budget. Skip oversize and unterminated records entirely.
                if (length > 0 && length < line.length) {
                    DesktopLogEvent event = parse(new String(line, 0, length, UTF_8));
                    if (event != null && event.timeMs >= from && event.timeMs <= to
                        && (session == null || session.equals(event.sessionId))) {
                        String encoded = DesktopLogPolicy.encode(event);
                        if (encoded != null) out.write(encoded.getBytes(UTF_8));
                    }
                }
                length = 0;
            }
        }
    }

    private static DesktopLogEvent parse(String line) {
        // The v1 encoder never escapes strings. Refuse escapes, duplicate names and scalar coercions.
        if (line.indexOf('\\') >= 0) return null;
        try (JsonReader in = new JsonReader(new StringReader(line))) {
            Map<String, String> text = new HashMap<>();
            Map<String, Long> numbers = new HashMap<>();
            in.beginObject();
            while (in.hasNext()) {
                String name = in.nextName();
                if (text.containsKey(name) || numbers.containsKey(name)) return null;
                if (in.peek() == JsonToken.STRING) text.put(name, in.nextString());
                else if (in.peek() == JsonToken.NUMBER) {
                    String token = in.nextString();
                    long value = Long.parseLong(token);
                    if (!Long.toString(value).equals(token)) return null;
                    numbers.put(name, value);
                } else return null;
            }
            in.endObject();
            if (in.peek() != JsonToken.END_DOCUMENT || !Long.valueOf(1).equals(numbers.remove("v"))) return null;
            String time = text.remove("time");
            Instant instant = Instant.parse(time);
            if (!UTC.format(instant).equals(time)) return null;
            Builder builder = builder(instant.toEpochMilli(), numbers.remove("monoMs"),
                Level.valueOf(text.remove("level")), Component.valueOf(text.remove("component")),
                Event.valueOf(text.remove("event")), text.remove("sessionId"));
            builder.targetTag(text.remove("targetTag"));
            if (text.containsKey("stage")) builder.stage(Stage.valueOf(text.remove("stage")));
            if (text.containsKey("outcome")) builder.outcome(Outcome.valueOf(text.remove("outcome")));
            if (text.containsKey("code")) builder.code(Code.valueOf(text.remove("code")));
            if (numbers.containsKey("durationMs")) builder.durationMs(numbers.remove("durationMs"));
            if (numbers.containsKey("bytesIn")) builder.bytesIn(numbers.remove("bytesIn"));
            if (numbers.containsKey("bytesOut")) builder.bytesOut(numbers.remove("bytesOut"));
            if (numbers.containsKey("frames")) builder.frames(numbers.remove("frames"));
            if (numbers.containsKey("width")) builder.width(numbers.remove("width"));
            if (numbers.containsKey("height")) builder.height(numbers.remove("height"));
            if (numbers.containsKey("count")) builder.count(numbers.remove("count"));
            return text.isEmpty() && numbers.isEmpty() ? builder.build() : null;
        } catch (IOException | RuntimeException malformed) {
            return null;
        }
    }
}
