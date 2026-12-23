package com.termux.app.mobile.desktop;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.PowerManager;
import android.text.Spanned;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** One outstanding compare-and-set. Only the foreground Activity drives this object. */
final class DesktopClipboard {
    interface Board {
        String read();
        void write(String value);
        boolean active();
        default void start() {}
        default void stop() {}
        default long version() { return 0; }
        default boolean changed() { return true; }
    }

    static Board system(Activity activity) {
        ClipboardManager manager = activity.getSystemService(ClipboardManager.class);
        return new Board() {
            private boolean dirty;
            private long changes;
            private final ClipboardManager.OnPrimaryClipChangedListener listener = () -> {
                changes++;
                dirty = true;
            };
            public long version() {
                if (android.os.Build.VERSION.SDK_INT < 26) return changes;
                ClipDescription d = manager.getPrimaryClipDescription();
                return d == null ? -1 : d.getTimestamp();
            }
            public void start() {
                dirty = false;
                manager.addPrimaryClipChangedListener(listener);
            }
            public void stop() { manager.removePrimaryClipChangedListener(listener); }
            public boolean changed() { return dirty; }
            public boolean active() {
                return activity.hasWindowFocus() && !activity.isFinishing() &&
                    activity.getSystemService(PowerManager.class).isInteractive() &&
                    !activity.getSystemService(KeyguardManager.class).isDeviceLocked();
            }
            public String read() {
                dirty = false;
                ClipData data = manager.getPrimaryClip();
                return plain(data);
            }
            public void write(String text) {
                manager.setPrimaryClip(ClipData.newPlainText("远程桌面", text));
            }
        };
    }

    static String plain(ClipData data) {
        if (data == null || data.getItemCount() != 1) return null;
        ClipDescription description = data.getDescription();
        ClipData.Item item = data.getItemAt(0);
        if (description.getMimeTypeCount() != 1 ||
            !"text/plain".equals(description.getMimeType(0)) ||
            (description.getExtras() != null &&
            description.getExtras().getBoolean("android.content.extra.IS_SENSITIVE")) ||
            item.getHtmlText() != null || item.getIntent() != null || item.getUri() != null ||
            item.getText() instanceof Spanned || item.getText() == null) return null;
        String text = item.getText().toString();
        return safe(text) ? text : null;
    }

    private static final Pattern SECRET = Pattern.compile(
        "(?i)^\\s*[a-z][a-z0-9+.\\-]*:\\S+\\s*$|\\x00|(?:content|file)://|^\\s*[0-9]{4,8}\\s*$|验证码|verification code|one.time (?:code|password)|otp\\b|password|secret|token|private key|api[_ -]?key|sk-[a-z0-9_-]{8}|gh[pousr]_|github_pat_|AKIA|Bearer |https?://[^/\\s]*@|[?&](?:key|auth|code|signature)=");
    static boolean safe(String text) {
        return text != null && !text.isEmpty() && text.length() <= 65536 &&
            text.getBytes(StandardCharsets.UTF_8).length <= 65536 && !SECRET.matcher(text).find();
    }

    private static byte[] hash(String text) {
        if (text == null) return null;
        try { return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private final Board board;
    private final Consumer<String> send;
    private final Runnable conflict;
    private final Consumer<Boolean> syncedToMac;
    private boolean uploading;
    private long id, revision = -1, deadline;
    private byte[] local, sent;
    private String incoming;
    private StringBuilder response;
    private boolean running, excludedChange;
    private long observedVersion;
    private boolean suspended;
    private int choice;
    private long conflictDeadline, conflictVersion;
    private byte[] conflictHash;

    DesktopClipboard(Board board, Consumer<String> send, Runnable conflict) {
        this(board, send, conflict, ignored -> {});
    }

    DesktopClipboard(Board board, Consumer<String> send, Runnable conflict, Consumer<Boolean> syncedToMac) {
        this.syncedToMac = syncedToMac;
        this.board = board;
        this.send = send;
        this.conflict = conflict;
    }

    // Only keep change metadata across focus loss on the same live connection.
    void suspend() {
        if (!running) return;
        if (revision < 0 || incoming != null) { stop(); return; }
        running = false;
        suspended = true;
        response = null;
        sent = null;
        board.stop();
    }

    void stop() {
        suspended = false;
        boolean wasRunning = running;
        running = false;
        choice = 0;
        conflictHash = null;
        local = sent = null;
        incoming = null;
        revision = -1;
        response = null;
        if (wasRunning) {
            board.stop();
            send.accept(++id + ":-2:0:1:");
        }
    }

    boolean baselineTimedOut(long now) {
        return revision < 0 && response != null && now >= deadline;
    }

    void poll(long now) {
        if (!board.active()) { stop(); return; }
        if (incoming != null) {
            if (now >= conflictDeadline || (response != null && now >= deadline) ||
                    board.version() != conflictVersion) stop();
            return;
        }
        if (response != null) {
            if (now < deadline) return;
            stop();
        }
        if (!running) {
            board.start();
            running = true;
        }
        long version = board.version();
        boolean changed = board.changed() || ((suspended || revision >= 0) && version != observedVersion);
        observedVersion = version;
        suspended = false;
        String text = changed ? board.read() : null;
        excludedChange = changed && text == null;
        sent = changed ? hash(text) : local;
        if (revision < 0) local = sent;
        String data = revision >= 0 && !Arrays.equals(local, sent) && safe(text)
            ? Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP) : "";
        request(data, now);
    }

    private void request(String data, long now) {
        uploading = !data.isEmpty();
        response = new StringBuilder();
        deadline = now + 3000;
        id++;
        for (int i = 0; i <= data.length(); i += 3000) {
            int end = Math.min(i + 3000, data.length());
            boolean last = end == data.length();
            send.accept(id + ":" + revision + ":" + i/3000 + ":" + (last ? "1:" : "0:") +
                data.substring(i, end));
            if (last) break;
        }
    }

    void receive(String part, long now) {
        if (!board.active()) { stop(); return; }
        if ("1:0:0:-".equals(part)) { stop(); return; }
        if (!running || response == null || now >= deadline || part.length() > 3002 ||
            !part.matches("[01]:[A-Za-z0-9+/=:-]*")) return;
        response.append(part.substring(2));
        if (response.length() > 87500) { stop(); return; }
        if (part.startsWith("0:")) return;
        String[] fields = response.toString().split(":", -1);
        response.setLength(0);
        if (fields.length != 3 || !fields[0].equals(Long.toString(id))) return;
        response = null;
        try {
            long next = Long.parseLong(fields[1]);
            if (next < 0 || (revision < 0 && !fields[2].isEmpty())) { stop(); return; }
            if (incoming != null) {
                if (choice == 0 || now >= conflictDeadline || !fields[2].isEmpty() ||
                        (choice == 1 && next != revision) || !unchanged()) {
                    stop();
                    return;
                }
                if (choice == 1) board.write(incoming);
                if (choice == 1 || next != revision) syncedToMac.accept(choice == 2);
                stop();
                return;
            }
            boolean uploaded = uploading && next != revision;
            revision = next;
            if (fields[2].isEmpty()) {
                local = sent;
                if (uploaded) syncedToMac.accept(true);
                return;
            }
            if (fields[2].equals("-")) { local = sent; return; }
            String text = StandardCharsets.UTF_8.newDecoder().decode(
                ByteBuffer.wrap(Base64.decode(fields[2], Base64.NO_WRAP))).toString();
            if (!safe(text)) return;
            long version = board.version();
            boolean changed = board.changed() || version != observedVersion;
            observedVersion = version;
            String current = changed ? board.read() : null;
            if (text.equals(current)) { local = hash(current); return; }
            byte[] latest = changed ? hash(current) : sent;
            if (!Arrays.equals(local, latest) || (changed ? current == null : excludedChange)) {
                incoming = text;
                conflictVersion = board.version();
                conflictHash = latest;
                conflictDeadline = now + 30000;
                conflict.run();
            } else {
                board.write(text);
                observedVersion = board.version();
                local = hash(text);
                syncedToMac.accept(false);
            }
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException malformed) {
            stop();
        }
    }

    boolean hasConflict() { return incoming != null; }

    boolean canUsePhone() { return hasConflict() && conflictHash != null; }

    private boolean unchanged() {
        return board.active() && conflictVersion == board.version() &&
            Arrays.equals(conflictHash, hash(board.read())) && conflictVersion == board.version();
    }

    void resolve(int selection, long now) {
        if (!running || incoming == null || now >= conflictDeadline || !board.active()) {
            stop();
            return;
        }
        if (selection == 0) {
            local = hash(board.read());
            incoming = null;
            conflictHash = null;
            return;
        }
        if (!unchanged()) { stop(); return; }
        choice = selection;
        String data = "";
        if (selection == 2) {
            String text = board.read();
            if (!safe(text) || !Arrays.equals(hash(text), conflictHash)) { stop(); return; }
            data = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }
        // A read-only poll validates the Mac revision. Uploads use the same compare-and-set.
        request(data, now);
    }
}
