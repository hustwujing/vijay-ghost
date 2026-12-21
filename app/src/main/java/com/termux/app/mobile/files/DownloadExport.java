package com.termux.app.mobile.files;

import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;

/** Public copies are created only on an explicit request from the completed task. */
final class DownloadExport {
    private static final String DOWNLOADS = Environment.DIRECTORY_DOWNLOADS + "/";

    @android.annotation.TargetApi(29)
    static Uri save(ContentResolver resolver, File source, String expectedHash) throws Exception {
        String name = source.getName();
        SftpClient.leaf(name);
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime == null ? "application/octet-stream" : mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException();
        boolean published = false;
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(source);
                    OutputStream out = resolver.openOutputStream(uri, "w")) {
                if (out == null) throw new IOException();
                byte[] block = new byte[65536];
                for (int n; (n = in.read(block)) != -1;) {
                    hash.update(block, 0, n);
                    out.write(block, 0, n);
                }
            }
            if (!TransferQueue.hex(hash.digest()).equals(expectedHash)) throw new IOException();
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, values, null, null) != 1) throw new IOException();
            published = true;
            return uri;
        } finally {
            if (!published) resolver.delete(uri, null, null);
        }
    }

    @android.annotation.TargetApi(29)
    static String savedName(ContentResolver resolver, Uri uri) {
        String[] columns = {MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH};
        try (Cursor c = resolver.query(uri, columns, null, null, null)) {
            if (c != null && c.moveToFirst() && DOWNLOADS.equals(c.getString(1))) return c.getString(0);
        } catch (RuntimeException ignored) { }
        return null;
    }

    static Intent directory() {
        Uri folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:" + Environment.DIRECTORY_DOWNLOADS);
        return new Intent(Intent.ACTION_VIEW)
                .setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR);
    }

    static boolean open(Context context) {
        for (String pkg : new String[]{"com.android.documentsui","com.google.android.documentsui"}) {
            try {
                context.startActivity(directory().setPackage(pkg));
                return true;
            } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        try {
            context.startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            return true;
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
    }
}
