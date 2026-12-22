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

/** Each live job has one writer. Serialize atomic record scans and URI grant changes across workers. */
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
        boolean transientCopy;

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
        this(c, owner, loadKey(new File(c.getNoBackupFilesDir(), "transfers")));
    }

    TransferQueue(Context c, String owner, SecretKey key) {
        this.key = key;
        context = c;
        this.owner = owner;
        dir = new File(c.getNoBackupFilesDir(), "transfers");
        dir.mkdirs();
    }

    private static synchronized SecretKey loadKey(File dir) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        dir.mkdirs();
        return resolveKey(dir, existing, () -> {
            KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            g.init(
                    new KeyGenParameterSpec.Builder(
                                    ALIAS,
                                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .build());
            return g.generateKey();
        });
    }

    static SecretKey resolveKey(File dir, SecretKey existing,
            java.util.concurrent.Callable<SecretKey> generate) throws Exception {
        if (existing != null) return existing;
        // A transient lookup miss must never replace a key protecting existing checkpoints.
        String[] entries = dir.list();
        if (entries == null || entries.length != 0) throw new IOException();
        return generate.call();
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
        if(j.transientCopy)return;
        synchronized(DOWNLOAD_RECORDS) { write(record(j), j.data); }
    }

    void write(AtomicFile f, JSONObject data) throws Exception {
        byte[] b = seal(key, data.toString());
        FileOutputStream out = f.startWrite();
        try {
            out.write(b);
            f.finishWrite(out);
        } catch (IOException e) {
            f.failWrite(out);
            throw e;
        }
    }

    boolean partialRecovery;

    List<Job> indexed() throws IOException {
        synchronized(DOWNLOAD_RECORDS){return records(false);}
    }
    private List<Job> records(boolean requireComplete) throws IOException {
        List<Job> all = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) throw new IOException();
        Set<String> seen = new HashSet<>();
        for (File f : files) {
            String name = f.getName().replaceFirst("\\.bak$", "");
            if (!name.matches("[a-f0-9-]+\\.job") || !seen.add(name)) continue;
            try {
                AtomicFile file = new AtomicFile(new File(dir, name));
                Job j = new Job(new JSONObject(unseal(key, file.readFully())));
                if (!name.equals(j.value("id") + ".job")) throw new IOException();
                SftpClient.leaf(j.value("name"));
                all.add(j);
            } catch (Exception unreadable) {
                if (requireComplete) throw new IOException(unreadable);
                partialRecovery = true;
            }
        }
        return all;
    }

    // Only idle downloads can be removed outside the serial transfer worker.
    // Serialize their record removal with Activity recreation and grant scans.
    private static final Object DOWNLOAD_RECORDS = new Object();

    void discardIdleDownload(Job job) throws IOException {
        if (job.upload() || !job.stopped || !owner.equals(job.value("owner")))
            throw new IOException();
        synchronized (DOWNLOAD_RECORDS) {
            deleteFiles(job);
            if (record(job).getBaseFile().exists()) throw new IOException();
        }
    }

    static final Set<String> activeIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    List<Job> restore() throws IOException {
        synchronized (DOWNLOAD_RECORDS) {
            return restoreRecords();
        }
    }

    private List<Job> restoreRecords() throws IOException {
        partialRecovery = false;
        List<Job> jobs = new ArrayList<>();
        for (Job j : records(false)) {
            try {
                if (activeIds.contains(j.value("id"))) {
                    if (owner.equals(j.value("owner"))) jobs.add(j);
                    continue;
                }
                if (expired(j)
                        && (!j.upload() || !j.data.optBoolean("owned") || j.data.has("done"))) {
                    deleteFiles(j);
                    continue;
                }
                if (!owner.equals(j.value("owner"))) continue;
                if (!j.upload() && j.data.has("pending") && result(j).exists()) recover(j);
                jobs.add(j);
            } catch (Exception failed) {
                partialRecovery = true;
                if (owner.equals(j.value("owner"))) jobs.add(j);
            }
        }
        releaseUnused();
        return jobs;
    }

    private void recover(Job j) throws Exception {
        File copy = result(j);
        if (copy.length() != j.data.getLong("size")) throw new Changed();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(copy)) {
            byte[] b = new byte[BLOCK];
            int n;
            while ((n = in.read(b)) != -1) sha.update(b, 0, n);
        }
        if (!hex(sha.digest()).equals(j.value("pending"))) throw new Changed();
        j.data.put("done", j.data.remove("pending"));
        save(j);
    }

    // Persist only grants acquired by this module. All machines share Android's URI permission set.
    private AtomicFile grants() {
        return new AtomicFile(new File(dir, "grants"));
    }

    private JSONObject ownedGrants() throws Exception {
        try {
            return new JSONObject(unseal(key, grants().readFully()));
        } catch (FileNotFoundException missing) {
            return new JSONObject();
        }
    }

    void retain(Job j, Uri uri) throws Exception {
        source(j, uri);
        retainVerified(uri);
    }

    private void retainVerified(Uri uri) throws Exception {
        synchronized(DOWNLOAD_RECORDS) { retainLocked(uri); }
    }

    private void retainLocked(Uri uri) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        for (UriPermission p : resolver.getPersistedUriPermissions())
            if (p.isReadPermission() && uri.equals(p.getUri())) return;
        JSONObject owned = ownedGrants();
        owned.put(uri.toString(), true);
        write(grants(), owned);
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException transientOnly) {
            owned.remove(uri.toString());
            write(grants(), owned);
        }
    }

    void releaseUnused() {
        synchronized(DOWNLOAD_RECORDS) { releaseLocked(); }
    }

    private void releaseLocked() {
        try {
            JSONObject owned = ownedGrants();
            if (owned.length() == 0) return;
            Set<String> used = new HashSet<>();
            List<Job> snapshot;
            synchronized (DOWNLOAD_RECORDS) { snapshot = records(true); }
            for (Job j : snapshot)
                if (j.upload()
                        && !expired(j)
                        && !j.data.has("done")
                        && !j.data.optBoolean("cancelled")) used.add(j.value("uri"));
            Iterator<String> it = owned.keys();
            while (it.hasNext()) {
                String uri = it.next();
                if (used.contains(uri)) continue;
                try {
                    context.getContentResolver()
                            .releasePersistableUriPermission(
                                    Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException revoked) {
                }
                it.remove();
            }
            write(grants(), owned);
        } catch (Exception failed) {
            partialRecovery = true;
        }
    }

    void cancelUpload(Job j) throws Exception {
        j.data.put("cancelled", true);
        save(j);
    }

    boolean expired(Job j) {
        long age = System.currentTimeMillis() - j.data.optLong("start");
        return age < 0 || age >= TTL;
    }

    void discard(Job j) throws IOException {
        synchronized(DOWNLOAD_RECORDS) { deleteFiles(j); releaseUnused(); }
    }

    private void deleteFiles(Job j) throws IOException {
        if (part(j).exists() && !part(j).delete()) throw new IOException();
        if (!j.upload() && (j.data.has("done") || j.data.has("pending"))) {
            File copy = result(j);
            if (copy.exists() && !copy.delete()) throw new IOException();
            copy.getParentFile().delete();
        }
        record(j).delete();
    }

    Job add(String folder, String name, Uri uri) throws Exception {
        return createJob(folder,name,uri,false);
    }

    Job createJob(String folder,String name,Uri uri,boolean transientCopy) throws Exception {
        JSONObject d =
                new JSONObject()
                        .put("owner", owner)
                        .put("id", UUID.randomUUID().toString())
                        .put("start", System.currentTimeMillis())
                        .put("folder", folder);
        Job j = new Job(d);
        j.transientCopy=transientCopy;
        if (uri != null) {
            d.put("uri", uri.toString());
            source(j, uri);
        } else {
            SftpClient.leaf(name);
            d.put("name", name);
        }
        save(j);
        if (uri != null && !transientCopy) retainVerified(uri);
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
        default void resuming(long bytes, long total) {}
        default void requestingDigest(long total) {}
        default void verifying(long checked, long total) {}
    }

    void active(Job j) throws IOException {
        if (j.stopped || expired(j)) throw new InterruptedIOException();
    }

    static void compare(byte[] a, byte[] b) throws Changed {
        if (!Arrays.equals(a, b)) throw new Changed();
    }

    // Read back remote bytes independently, including after close to catch delayed write failures.
    String digest(Job j, SftpClient s, String path, long length) throws Exception {
        return digest(j, s, path, length, null);
    }

    private String digest(Job j, SftpClient s, String path, long length, Progress progress) throws Exception {
        if (progress != null) progress.verifying(0, length);
        byte[] h = s.open(path, false);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (long pos = 0; pos < length; ) {
            if (j.stopped) throw new InterruptedIOException();
            byte[] b = s.read(h, pos, (int) Math.min(BLOCK, length - pos));
            sha.update(b);
            pos += b.length;
            if (progress != null) progress.verifying(pos, length);
        }
        s.closeHandle(h);
        return hex(sha.digest());
    }

    private String downloadDigest(Job j, SftpClient s, String path, long size, Progress progress) throws Exception {
        if (size >= RemoteDigest.THRESHOLD && s.digestSource != null) {
            active(j);
            progress.requestingDigest(size);
            try (RemoteDigest remote = s.digestSource.open()) {
                active(j);
                if (remote != null) return remote.read(j, path, size, progress);
            }
        }
        return digest(j, s, path, size, progress);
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

    interface Verification { void finish() throws Exception; }

    void run(Job j, SftpClient s, Progress progress) throws Exception {
        transfer(j,s,progress).finish();
    }

    Verification transfer(Job j, SftpClient s, Progress progress) throws Exception {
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
                if (offset > 0) progress.resuming(offset, size);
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
            return () -> {
                active(j);
                String hash = j.value("prefix");
                if (s.stat(temp).size != size || !digest(j, s, temp, size, progress).equals(hash))
                    throw new Changed();
                source(j, uri);
                for (int i = 0; ; i++) {
                    active(j);
                    String name = alternate(j.value("name"), i);
                    String dest = j.value("folder") + name;
                    try {
                        int policy=d.optInt("collision");
                        if(i==0&&policy!=0&&s.exists(dest)){
                            if(policy==1){s.remove(temp);d.put("skipped",true);}
                            else if(policy==2)s.replace(temp,dest);
                            else throw new IOException();
                        }else s.rename(temp, dest);
                        d.put("published", name);
                        break;
                    } catch (SftpClient.Status collision) {
                        if (d.optInt("collision")!=0 || collision.code != 4 || i >= 999) throw collision;
                        try {
                            s.stat(dest);
                        } catch (IOException absent) {
                            throw collision;
                        }
                    }
                }
                d.put("done", hash);
                save(j);
                releaseUnused();
            };
        } else {
            s.check(path);
            SftpClient.Entry e = s.stat(path);
            verify(d, j.value("name"), e.size, e.mtime);
            save(j);
            byte[] h = s.open(path, false);
            try (RandomAccessFile out = new RandomAccessFile(part(j), "rw")) {
                long offset = out.length();
                if (offset > e.size || offset < d.optLong("bytes", 0)) throw new Changed();
                // A clean pause stores the flushed length and digest in the encrypted job.
                // Rebuild the running hash locally; the first SFTP read requests the missing suffix.
                if (offset > 0) {
                    progress.resuming(offset, e.size);
                    long checkpoint = d.optLong("bytes", 0);
                    MessageDigest prefix = MessageDigest.getInstance("SHA-256");
                    byte[] block = new byte[BLOCK];
                    for (long pos = 0; pos < offset; ) {
                        active(j);
                        int len = (int) Math.min(BLOCK, (pos < checkpoint ? checkpoint : offset) - pos);
                        out.readFully(block, 0, len);
                        sha.update(block, 0, len);
                        if (pos < checkpoint) {
                            prefix.update(block, 0, len);
                            if (pos + len == checkpoint && !hex(prefix.digest()).equals(j.value("prefix")))
                                throw new Changed();
                        } else {
                            // Uncheckpointed tail after a crash: verify only this range.
                            for (int done = 0; done < len; ) {
                                active(j);
                                byte[] remote = s.read(h, pos + done, len - done);
                                compare(remote, Arrays.copyOfRange(block, done, done + remote.length));
                                done += remote.length;
                            }
                        }
                        pos += len;
                    }
                }
                long pos = offset;
                try {
                    while (pos < e.size) {
                        active(j);
                        byte[] remote = s.read(h, pos, (int) Math.min(BLOCK, e.size - pos));
                        out.write(remote);
                        sha.update(remote);
                        pos += remote.length;
                        progress.update(pos, e.size);
                    }
                } finally {
                    if (pos > offset) {
                        out.getFD().sync();
                        d.put("bytes", pos).put("prefix", hex(sha.digest()));
                        save(j);
                    }
                }
            }
            s.closeHandle(h);
            active(j);
            String hash = d.has("prefix") && d.optLong("bytes") == e.size
                    ? j.value("prefix") : hex(sha.digest());
            return () -> {
                active(j);
                if (!downloadDigest(j, s, path, e.size, progress).equals(hash)) throw new Changed();
                SftpClient.Entry after = s.stat(path);
                verify(d, j.value("name"), after.size, after.mtime);
                File dest = result(j);
                dest.getParentFile().mkdirs();
                active(j);
                d.put("pending", hash);
                save(j);
                active(j);
                if (dest.exists() || !part(j).renameTo(dest)) throw new IOException();
                d.put("done", d.remove("pending"));
                save(j);
            };
        }
    }
}
