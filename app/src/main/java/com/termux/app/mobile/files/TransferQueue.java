package com.termux.app.mobile.files;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract.Document;
import android.security.keystore.*;
import android.util.AtomicFile;

import org.json.JSONObject;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** One serial worker owns all mutable checkpoints. The UI only sets stop flags. */
final class TransferQueue {
    static final long TTL = 86400000L;
    static final String ALIAS = "relay.file.queue.v1";
    static final int BLOCK = 32768;
    final Context context;
    final String owner;
    final SecretKey key;
    final File dir;

    static class Changed extends IOException {}

    static class MissingGrant extends IOException {}

    static class Job {
        final JSONObject data;
        volatile boolean stopped;

        Job(JSONObject d) {
            data = d;
        }

        String value(String k) {
            return data.optString(k);
        }

        boolean upload() {
            return data.has("uri");
        }

        String temp() {
            return value("folder") + ".relay-" + value("id") + ".part";
        }
    }

    TransferQueue(Context c, String owner) throws Exception {
        this(c, owner, loadKey());
    }

    TransferQueue(Context c, String owner, SecretKey key) {
        this.key = key;
        context = c;
        this.owner = owner;
        dir = new File(c.getNoBackupFilesDir(), "transfers");
        dir.mkdirs();
    }

    static SecretKey loadKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            g.init(
                    new KeyGenParameterSpec.Builder(
                                    ALIAS,
                                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .build());
            return g.generateKey();
        } else return (SecretKey) store.getKey(ALIAS, null);
    }

    static byte[] seal(SecretKey key, String text) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] encrypted = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(12 + encrypted.length).put(c.getIV()).put(encrypted).array();
    }

    static String unseal(SecretKey key, byte[] data) throws GeneralSecurityException {
        if (data.length < 28) throw new GeneralSecurityException();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
        return new String(c.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
    }

    AtomicFile record(Job j) {
        return new AtomicFile(new File(dir, j.value("id") + ".job"));
    }

    File part(Job j) {
        return new File(dir, j.value("id") + ".part");
    }

    File result(Job j) {
        return new File(
                new File(new File(context.getFilesDir(), "received"), j.value("id")),
                j.value("name"));
    }

    void save(Job j) throws Exception {
        AtomicFile f = record(j);
        byte[] b = seal(key, j.data.toString());
        FileOutputStream out = f.startWrite();
        try {
            out.write(b);
            f.finishWrite(out);
        } catch (IOException e) {
            f.failWrite(out);
            throw e;
        }
    }

    List<Job> restore() throws Exception {
        List<Job> jobs = new ArrayList<>();
        File[] records = dir.listFiles();
        if (records == null) throw new IOException();
        for (File f : records) {
            if (!f.getName().matches("[a-f0-9-]+\\.job(\\.bak)?")) continue;
            AtomicFile file = new AtomicFile(new File(dir, f.getName().replace(".bak", "")));
            Job j = new Job(new JSONObject(unseal(key, file.readFully())));
            if (expired(j) && (!j.upload() || !j.data.optBoolean("owned") || j.data.has("done"))) {
                discard(j);
                continue;
            }
            if (owner.equals(j.value("owner"))
                    && jobs.stream().noneMatch(x -> x.value("id").equals(j.value("id"))))
                jobs.add(j);
        }
        return jobs;
    }

    boolean expired(Job j) {
        long age = System.currentTimeMillis() - j.data.optLong("start");
        return age < 0 || age >= TTL;
    }

    void discard(Job j) throws IOException {
        if (part(j).exists() && !part(j).delete()) throw new IOException();
        if (!j.upload() && j.data.has("done")) {
            File copy = result(j);
            if (copy.exists() && !copy.delete()) throw new IOException();
            copy.getParentFile().delete();
        }
        record(j).delete();
    }

    Job add(String folder, String name, Uri uri) throws Exception {
        JSONObject d =
                new JSONObject()
                        .put("owner", owner)
                        .put("id", UUID.randomUUID().toString())
                        .put("start", System.currentTimeMillis())
                        .put("folder", folder);
        Job j = new Job(d);
        if (uri != null) {
            d.put("uri", uri.toString());
            source(j, uri);
        } else {
            SftpClient.leaf(name);
            d.put("name", name);
        }
        save(j);
        return j;
    }

    static void verify(JSONObject d, String name, long size, long time) throws Exception {
        SftpClient.leaf(name);
        if (size < 0
                || time <= 0
                || d.has("size")
                        && (!name.equals(d.getString("name"))
                                || size != d.getLong("size")
                                || time != d.getLong("mtime"))) throw new Changed();
        d.put("name", name).put("size", size).put("mtime", time);
    }

    void source(Job j, Uri uri) throws Exception {
        if (!"content".equals(uri.getScheme()) || !uri.toString().equals(j.value("uri")))
            throw new Changed();
        try (Cursor c =
                context.getContentResolver()
                        .query(
                                uri,
                                new String[] {
                                    Document.COLUMN_DISPLAY_NAME,
                                    Document.COLUMN_SIZE,
                                    Document.COLUMN_LAST_MODIFIED
                                },
                                null,
                                null,
                                null)) {
            if (c == null || !c.moveToFirst()) throw new MissingGrant();
            if (c.isNull(1) || c.isNull(2)) throw new Changed();
            verify(j.data, c.getString(0), c.getLong(1), c.getLong(2));
        } catch (SecurityException e) {
            throw new MissingGrant();
        }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.US, "%02x", x));
        return s.toString();
    }

    static String alternate(String name, int i) {
        if (i == 0) return name;
        int dot = name.lastIndexOf('.');
        if (dot <= 0) dot = name.length();
        return name.substring(0, dot) + " (" + i + ")" + name.substring(dot);
    }

    interface Progress {
        void update(long bytes, long total);
    }

    void active(Job j) throws IOException {
        if (j.stopped || expired(j)) throw new InterruptedIOException();
    }

    static void compare(byte[] a, byte[] b) throws Changed {
        if (!Arrays.equals(a, b)) throw new Changed();
    }

    // Read back remote bytes independently, including after close to catch delayed write failures.
    String digest(Job j, SftpClient s, String path, long length) throws Exception {
        byte[] h = s.open(path, false);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (long pos = 0; pos < length; ) {
            if (j.stopped) throw new InterruptedIOException();
            byte[] b = s.read(h, pos, (int) Math.min(BLOCK, length - pos));
            sha.update(b);
            pos += b.length;
        }
        s.closeHandle(h);
        return hex(sha.digest());
    }

    void cleanup(Job j, SftpClient s) throws Exception {
        if (j.upload() && j.data.optBoolean("owned") && !j.data.has("done")) {
            String p = j.temp();
            try {
                s.check(p);
                SftpClient.Entry e = s.stat(p);
                if (e.size < 0 || e.size > j.data.getLong("size") || (e.mode & 0777) != 0600)
                    throw new Changed();
                String actual = digest(j, s, p, e.size);
                if (e.size != j.data.optLong("bytes", -1)
                        || e.mtime != j.data.optLong("remoteTime", -1)
                        || !actual.equals(j.value("prefix"))) {
                    // A disconnect can lose an acknowledgement. Re-establish ownership from the
                    // original source.
                    Uri uri = Uri.parse(j.value("uri"));
                    source(j, uri);
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
                        if (raw == null) throw new MissingGrant();
                        DataInputStream in = new DataInputStream(raw);
                        for (long pos = 0; pos < e.size; ) {
                            byte[] b = new byte[(int) Math.min(BLOCK, e.size - pos)];
                            in.readFully(b);
                            sha.update(b);
                            pos += b.length;
                        }
                    }
                    if (!hex(sha.digest()).equals(actual)) throw new Changed();
                }
                SftpClient.Entry last = s.stat(p);
                if (e.size != last.size || e.mtime != last.mtime) throw new Changed();
                s.remove(p);
            } catch (SftpClient.Status e) {
                if (e.code != 2) throw e;
            }
        }
        discard(j);
    }

    void run(Job j, SftpClient s, Progress progress) throws Exception {
        active(j);
        JSONObject d = j.data;
        String path = j.value("folder") + j.value("name");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        if (j.upload()) {
            Uri uri = Uri.parse(j.value("uri"));
            source(j, uri);
            String temp = j.temp();
            long size = d.getLong("size");
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new MissingGrant();
                if (!d.optBoolean("owned")) {
                    s.closeHandle(s.create(temp));
                    d.put("owned", true)
                            .put("bytes", 0)
                            .put("remoteTime", s.stat(temp).mtime)
                            .put("prefix", hex(sha.digest()));
                    save(j);
                }
                s.check(temp);
                SftpClient.Entry remotePart = s.stat(temp);
                if (!remotePart.file()
                        || (remotePart.mode & 0777) != 0600
                        || remotePart.size < d.optLong("bytes")) throw new Changed();
                long offset = remotePart.size;
                if (offset < 0 || offset > size) throw new Changed();
                byte[] reader = s.open(temp, false);
                for (long pos = 0; pos < offset; ) {
                    active(j);
                    byte[] remote = s.read(reader, pos, (int) Math.min(BLOCK, offset - pos));
                    byte[] local = new byte[remote.length];
                    new DataInputStream(in).readFully(local);
                    compare(local, remote);
                    sha.update(local);
                    pos += local.length;
                }
                s.closeHandle(reader);
                byte[] h = s.open(temp, true);
                for (long pos = offset; pos < size; ) {
                    active(j);
                    byte[] local = new byte[(int) Math.min(BLOCK, size - pos)];
                    new DataInputStream(in).readFully(local);
                    s.write(h, pos, local);
                    sha.update(local);
                    pos += local.length;
                    progress.update(pos, size);
                    if (pos == size || j.stopped) {
                        d.put("bytes", pos)
                                .put("remoteTime", s.stat(temp).mtime)
                                .put("prefix", hex(sha.digest()));
                        save(j);
                        if (pos < size) throw new InterruptedIOException();
                    }
                }
                if (offset == size) d.put("prefix", hex(sha.digest()));
                s.closeHandle(h);
                if (in.read() != -1) throw new Changed();
            }
            String hash = j.value("prefix");
            if (s.stat(temp).size != size || !digest(j, s, temp, size).equals(hash))
                throw new Changed();
            source(j, uri);
            for (int i = 0; ; i++) {
                active(j);
                String name = alternate(j.value("name"), i);
                String dest = j.value("folder") + name;
                try {
                    s.rename(temp, dest);
                    d.put("published", name);
                    break;
                } catch (SftpClient.Status collision) {
                    if (collision.code != 4 || i >= 999) throw collision;
                    try {
                        s.stat(dest);
                    } catch (IOException absent) {
                        throw collision;
                    }
                }
            }
            d.put("done", hash);
        } else {
            s.check(path);
            SftpClient.Entry e = s.stat(path);
            verify(d, j.value("name"), e.size, e.mtime);
            save(j);
            byte[] h = s.open(path, false);
            try (RandomAccessFile out = new RandomAccessFile(part(j), "rw")) {
                long offset = out.length();
                if (offset > e.size) throw new Changed();
                for (long pos = 0; pos < e.size; ) {
                    active(j);
                    byte[] remote =
                            s.read(
                                    h,
                                    pos,
                                    (int) Math.min(BLOCK, (pos < offset ? offset : e.size) - pos));
                    if (pos < offset) {
                        byte[] local = new byte[remote.length];
                        out.readFully(local);
                        compare(remote, local);
                    } else out.write(remote);
                    sha.update(remote);
                    pos += remote.length;
                    progress.update(pos, e.size);
                }
                out.getFD().sync();
            }
            s.closeHandle(h);
            String hash = hex(sha.digest());
            if (!digest(j, s, path, e.size).equals(hash)) throw new Changed();
            e = s.stat(path);
            verify(d, j.value("name"), e.size, e.mtime);
            File dest = result(j);
            dest.getParentFile().mkdirs();
            active(j);
            if (dest.exists() || !part(j).renameTo(dest)) throw new IOException();
            d.put("done", hash);
        }
        save(j);
    }
}
