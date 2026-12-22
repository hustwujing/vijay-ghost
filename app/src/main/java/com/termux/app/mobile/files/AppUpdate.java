package com.termux.app.mobile.files;

import android.content.Context;
import android.content.pm.*;
import android.os.Build;

import org.json.JSONObject;

import java.io.*;
import java.security.*;
import java.util.function.IntConsumer;

final class AppUpdate {
    static final String PIN = "a8fc6776c9788084249fef8a87a093a98a57bc9390c9d96048de70c908eb66a2";
    static final String ROOT = ".local/share/vijay-ghost/updates/android/";
    final String name, notes, hash;
    final int code;
    final long size;

    AppUpdate(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        name = o.getString("name");
        notes = o.getString("notes");
        hash = o.getString("sha256");
        code = Integer.parseInt(o.getString("code"));
        size = Long.parseLong(o.getString("size"));
        if (code < 1
                || size < 1
                || size > 512L * 1024 * 1024
                || !hash.matches("[a-f0-9]{64}")
                || !name.matches("[0-9][a-zA-Z0-9.+-]{0,79}")
                || notes.length() > 2000) throw new IOException();
    }

    boolean newer(long installed) {
        return code > installed;
    }

    String versionLabel() {
        return name + " (" + code + ")";
    }

    String path() {
        return ROOT + hash + ".apk";
    }

    boolean matches(
            String pkg,
            long actual,
            String version,
            String installed,
            String signer,
            String digest) {
        return "com.vghost".equals(pkg)
                && code == actual
                && name.equals(version)
                && PIN.equals(installed)
                && PIN.equals(signer)
                && hash.equals(digest);
    }

    static AppUpdate check(SftpClient s) throws Exception {
        String path = ROOT + "latest.json";
        s.check(path);
        long length = s.stat(path).size;
        if (length < 1 || length > 16384) throw new IOException();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(s, path, 0, length, out, p -> {});
        return new AppUpdate(out.toString("UTF-8"));
    }

    private static void copy(
            SftpClient s,
            String path,
            long offset,
            long size,
            OutputStream out,
            IntConsumer progress)
            throws IOException {
        byte[] handle = s.open(path, false);
        int last = -1;
        for (long pos = offset; pos < size; ) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            byte[] chunk = s.read(handle, pos, (int) Math.min(32768, size - pos));
            out.write(chunk);
            pos += chunk.length;
            int percent = (int) (pos * 100 / size);
            if (percent != last) progress.accept(last = percent);
        }
        s.closeHandle(handle);
    }

    static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder();
        for (byte v : bytes) b.append(Integer.toHexString((v & 255) + 256).substring(1));
        return b.toString();
    }

    private static String signer(PackageInfo info) throws Exception {
        if (info == null || (Build.VERSION.SDK_INT >= 28 && info.signingInfo == null))
            throw new SecurityException();
        android.content.pm.Signature[] signatures =
                Build.VERSION.SDK_INT >= 28
                        ? info.signingInfo.getApkContentsSigners()
                        : info.signatures;
        if (signatures == null || signatures.length != 1) throw new SecurityException();
        return hex(MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray()));
    }

    private static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static File directory(Context c, String name) throws IOException {
        File dir = new File(c.getCacheDir(), name);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException();
        File[] old = dir.listFiles();
        if (old != null)
            for (File f : old)
                if (f.lastModified() < System.currentTimeMillis() - 86400000L) f.delete();
        return dir;
    }

    // The complete local file (including any retained prefix) must match the manifest.
    String resume(SftpClient s, File part, IntConsumer progress) throws Exception {
        try {
            s.check(path());
            if (s.stat(path()).size != size || part.length() > size) throw new SecurityException();
            long offset = part.length();
            progress.accept((int) (offset * 100 / size));
            if (offset < size) {
                try (FileOutputStream out = new FileOutputStream(part, true)) {
                    copy(s, path(), offset, size, out, progress);
                    out.getFD().sync();
                }
            }
            return digest(part);
        } catch (SecurityException invalid) {
            part.delete();
            throw invalid;
        }
    }

    private String digest(File file) throws Exception {
        if (file.length() != size) throw new SecurityException();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                sha.update(buffer, 0, n);
            }
        }
        String actual = hex(sha.digest());
        if (!hash.equals(actual)) throw new SecurityException();
        return actual;
    }

    File download(Context c, SftpClient s, String owner, IntConsumer progress) throws Exception {
        PackageManager pm = c.getPackageManager();
        int flags =
                Build.VERSION.SDK_INT >= 28
                        ? PackageManager.GET_SIGNING_CERTIFICATES
                        : PackageManager.GET_SIGNATURES;
        PackageInfo installed = pm.getPackageInfo(c.getPackageName(), flags);
        String current = signer(installed);
        if (!PIN.equals(current) || !newer(version(installed))) throw new SecurityException();

        File verified = new File(directory(c, "verified-updates"), hash + ".apk");
        File part = new File(directory(c, "pending-updates"), owner + "-" + hash + ".apk");
        File candidate = verified.isFile() ? verified : part;
        try {
            String actual = candidate == part ? resume(s, part, progress) : digest(verified);
            PackageInfo apk = pm.getPackageArchiveInfo(candidate.getAbsolutePath(), flags);
            if (apk == null
                    || !matches(
                            apk.packageName,
                            version(apk),
                            apk.versionName,
                            current,
                            signer(apk),
                            actual)) throw new SecurityException();
            if (candidate == part && !part.renameTo(verified)) throw new IOException();
            return verified;
        } catch (SecurityException invalid) {
            candidate.delete();
            throw invalid;
        }
    }
}
