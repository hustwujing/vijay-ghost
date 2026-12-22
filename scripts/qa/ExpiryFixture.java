package com.termux.app.mobile.files;

import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import org.json.JSONObject;

/**
 * For the isolated com.vgtest build only. Call seed(queue) immediately before
 * restore() and observe(queue) after it on the file screen's background worker.
 * No change to the production expiry clock or any pre-existing record.
 */
final class ExpiryFixture {
    private static final String NAME = "VGQA2319.txt";
    private static final String FOLDER = "Vijay-Transfer/VGQA-2319/";
    private static final String TAG = "VGExpiryQA";
    private static final String ID = "4a69092a-883a-4c32-b226-03649df47d77";
    private static final byte[] TEXT = "VGQA 2319 file\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private static boolean valid(File file) throws Exception {
        if (file.length() != TEXT.length) return false;
        try (FileInputStream in = new FileInputStream(file)) {
            for (byte b : TEXT) if (in.read() != (b & 255)) return false;
            return in.read() == -1;
        }
    }

    private static TransferQueue.Job source(TransferQueue q) throws Exception {
        for (TransferQueue.Job j : q.indexed()) {
            if (!j.upload() && !ID.equals(j.value("id")) && q.owner.equals(j.value("owner"))
                    && NAME.equals(j.value("name")) && FOLDER.equals(j.value("folder"))
                    && j.data.has("done") && !q.expired(j) && valid(q.result(j))) return j;
        }
        return null;
    }

    static synchronized void seed(TransferQueue q) {
        if (!"com.vgtest".equals(q.context.getPackageName())) return;
        try {
            File once = new File(q.context.getNoBackupFilesDir(), "qa-expiry-" + ID);
            if (once.exists()) return;
            TransferQueue.Job original = source(q);
            if (original == null) return;
            JSONObject data = new JSONObject(original.data.toString());
            data.put("id", ID).put("start", System.currentTimeMillis() - TransferQueue.TTL + 90000L);
            data.remove("downloadUri");
            TransferQueue.Job clone = new TransferQueue.Job(data);
            File copy = q.result(clone);
            if (q.record(clone).getBaseFile().exists() || copy.exists() || !once.createNewFile()) return;
            if (!copy.getParentFile().mkdir() || !copy.createNewFile()) throw new java.io.IOException();
            try (FileOutputStream out = new FileOutputStream(copy)) { out.write(TEXT); }
            q.save(clone);
            Log.i(TAG, "seeded 90s");
        } catch (Exception e) { Log.w(TAG, "seed failed: " + e.getClass().getSimpleName()); }
    }

    static void observe(TransferQueue q) {
        if (!"com.vgtest".equals(q.context.getPackageName())) return;
        try {
            TransferQueue.Job clone = new TransferQueue.Job(new JSONObject().put("id", ID).put("name", NAME));
            Log.i(TAG, "record=" + q.record(clone).getBaseFile().exists()
                + " copy=" + q.result(clone).exists() + " original=" + (source(q) != null));
        } catch (Exception e) { Log.w(TAG, "observe failed: " + e.getClass().getSimpleName()); }
    }
}
