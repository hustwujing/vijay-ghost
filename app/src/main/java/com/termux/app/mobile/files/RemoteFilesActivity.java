package com.termux.app.mobile.files;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

import androidx.core.content.FileProvider;

import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.files.TransferQueue.Job;
import com.termux.app.mobile.shortcut.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class RemoteFilesActivity extends Activity {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private ConnectionShortcut machine;
    private TransferQueue queue;
    private LinearLayout entries, jobs;
    private TextView location;
    private Button download, upload;
    private final Set<String> selected = new LinkedHashSet<>();
    private String folder = "";
    private String retryId, exportId;
    private volatile boolean foreground;
    private volatile SftpClient current;
    private final Map<String, Job> tasks = new LinkedHashMap<>();
    private final Set<Job> running = new HashSet<>();
    private volatile int generation;

    private Button button(LinearLayout row, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(v -> action.run());
        row.addView(b);
        return b;
    }

    private LinearLayout column(LinearLayout root) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        if (root != null) root.addView(v);
        return v;
    }

    private TextView text(LinearLayout parent, String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(16);
        t.setPadding(12, 14, 12, 14);
        parent.addView(t);
        return t;
    }

    private String owner() {
        return machine.getId()
                + "\0"
                + machine.getHost()
                + "\0"
                + machine.getUser()
                + "\0"
                + new OnboardingStateRepository(this).load().getAccount();
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        for (ConnectionShortcut m : new ConnectionShortcutRepository(this).list())
            if (m.getId().equals(getIntent().getStringExtra("shortcut"))
                    && m.getType() == ConnectionShortcut.Type.SSH) machine = m;
        if (machine == null) {
            finish();
            return;
        }
        if (saved != null) {
            folder = saved.getString("folder", "");
            retryId = saved.getString("retry");
            exportId = saved.getString("export");
        }
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = column(null);
        scroll.addView(root);
        setContentView(scroll);
        text(root, "文件 · " + machine.getName());
        location = text(root, "正在连接…");
        LinearLayout bar = new LinearLayout(this);
        root.addView(bar);
        button(bar, "返回", this::onBackPressed);
        button(bar, "刷新", () -> browse(folder));
        upload = button(bar, "上传", () -> pick(null));
        download =
                button(
                        bar,
                        "下载",
                        () -> {
                            for (String name : selected) add(folder, name, null);
                            selected.clear();
                            browse(folder);
                        });
        download.setEnabled(false);
        text(root, "下载保存在应用内，任务自创建起保留 24 小时。请及时另存为。");
        jobs = column(root);
        entries = column(root);
        WORK.execute(
                () -> {
                    try {
                        queue = new TransferQueue(getApplicationContext(), owner());
                        List<Job> restored = queue.restore();
                        runOnUiThread(
                                () -> {
                                    if (queue.partialRecovery) message("部分传输记录无法恢复，其余任务仍可继续");
                                    for (Job j : restored) {
                                        tasks.put(j.value("id"), j);
                                        if (queue.expired(j)) cancel(j);
                                    }
                                    render();
                                });
                    } catch (Exception e) {
                        error(e);
                    }
                });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("folder", folder);
        out.putString("retry", retryId);
        out.putString("export", exportId);
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        if (machine != null) browse(folder);
    }

    @Override
    protected void onStop() {
        foreground = false;
        generation++;
        for (Job j : running) j.stopped = true;
        SftpClient c = current;
        if (c != null) c.close();
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (folder.isEmpty()) super.onBackPressed();
        else browse(folder.substring(0, folder.lastIndexOf('/', folder.length() - 2) + 1));
    }

    private SftpClient connect() throws IOException {
        if (!foreground || queue == null || !queue.owner.equals(owner())) throw new IOException();
        SftpClient c = SftpClient.connect(getApplicationContext(), machine);
        current = c;
        if (!foreground) {
            c.close();
            throw new InterruptedIOException();
        }
        return c;
    }

    private void browse(String path) {
        int n = ++generation;
        location.setText("正在读取 ~/" + path);
        entries.removeAllViews();
        selected.clear();
        upload.setEnabled(false);
        download.setText("下载");
        download.setEnabled(false);
        WORK.execute(
                () -> {
                    if (n != generation) return;
                    try (SftpClient c = connect()) {
                        List<SftpClient.Entry> files =
                                c.list(path.isEmpty() ? "." : path.substring(0, path.length() - 1));
                        runOnUiThread(
                                () -> {
                                    if (n != generation) return;
                                    folder = path;
                                    upload.setEnabled(true);
                                    location.setText("~/" + folder);
                                    for (SftpClient.Entry e : files) {
                                        if (e.dir())
                                            button(
                                                    entries,
                                                    "📁 " + e.name,
                                                    () -> browse(path + e.name + "/"));
                                        else {
                                            CheckBox b = new CheckBox(this);
                                            b.setText(e.name + "   " + e.size + " B");
                                            entries.addView(b);
                                            b.setOnCheckedChangeListener(
                                                    (v, yes) -> {
                                                        if (yes) selected.add(e.name);
                                                        else selected.remove(e.name);
                                                        download.setEnabled(!selected.isEmpty());
                                                        download.setText("下载 " + selected.size());
                                                    });
                                        }
                                    }
                                });
                    } catch (Exception e) {
                        runOnUiThread(
                                () -> {
                                    if (n == generation) location.setText(reason(e));
                                });
                    }
                });
    }

    private void pick(Job j) {
        retryId = j == null ? null : j.value("id");
        Intent i =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, j == null)
                        .addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, 17);
        } catch (ActivityNotFoundException e) {
            message("系统文件选择器不可用");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (request == 18 && result == RESULT_OK && intent != null && intent.getData() != null) {
            String id = exportId;
            exportId = null;
            WORK.execute(
                    () ->
                            runOnUiThread(
                                    () -> {
                                        Job j = tasks.get(id);
                                        if (j != null) export(j, intent.getData());
                                    }));
            return;
        }
        if (request != 17 || result != RESULT_OK || intent == null) return;
        ClipData clip = intent.getClipData();
        for (int i = 0; i < (clip == null ? 1 : clip.getItemCount()); i++) {
            Uri uri = clip == null ? intent.getData() : clip.getItemAt(i).getUri();
            if (uri == null || !"content".equals(uri.getScheme())) continue;
            if (retryId == null) add(folder, null, uri);
            else {
                String id = retryId;
                WORK.execute(
                        () ->
                                runOnUiThread(
                                        () -> {
                                            Job j = tasks.get(id);
                                            if (j != null && uri.toString().equals(j.value("uri")))
                                                WORK.execute(
                                                        () -> {
                                                            try {
                                                                queue.retain(j, uri);
                                                                runOnUiThread(() -> start(j));
                                                            } catch (Exception e) {
                                                                error(e);
                                                            }
                                                        });
                                            else message("请选择原文件，或重新上传");
                                        }));
                break;
            }
        }
        retryId = null;
    }

    private void add(String path, String name, Uri uri) {
        WORK.execute(
                () -> {
                    try {
                        Job j = queue.add(path, name, uri);
                        runOnUiThread(
                                () -> {
                                    tasks.put(j.value("id"), j);
                                    if (foreground) start(j);
                                    else render();
                                });
                    } catch (Exception e) {
                        error(e);
                    }
                });
    }

    private final Map<Job, String> status = new HashMap<>();
    private final Map<Job, TextView> labels = new HashMap<>();

    private void render() {
        jobs.removeAllViews();
        labels.clear();
        for (Job j : tasks.values()) {
            boolean done = j.data.has("done");
            text(jobs, (j.upload() ? "↑ " : "↓ ") + j.data.optString("published", j.value("name")));
            labels.put(
                    j,
                    text(
                            jobs,
                            done
                                    ? "已完成 · " + j.value("size") + " B"
                                    : status.getOrDefault(j, "已暂停")));
            LinearLayout bar = new LinearLayout(this);
            jobs.addView(bar);
            if (done) {
                if (!j.upload()) {
                    button(bar, "打开", () -> confirm(j));
                    button(bar, "另存为", () -> saveAs(j));
                }
                button(bar, j.upload() ? "移除记录" : "删除应用内副本", () -> cancel(j));
            } else if (running.contains(j)) {
                button(bar, "暂停", () -> j.stopped = true);
                button(bar, "取消", () -> cancel(j));
            } else {
                if (!queue.expired(j) && !j.data.optBoolean("cancelled")) {
                    button(bar, "继续", () -> start(j));
                    if (j.upload()) button(bar, "重选", () -> pick(j));
                }
                button(bar, "取消", () -> cancel(j));
            }
        }
    }

    private final Set<Job> removing = new HashSet<>();

    private void cancel(Job j) {
        if (!removing.add(j)) return;
        j.stopped = true;
        WORK.execute(
                () -> {
                    try {
                        if (j.upload() && !j.data.has("done") && j.data.optBoolean("owned")) {
                            queue.cancelUpload(j);
                            j.stopped = false;
                            try (SftpClient s = connect()) {
                                queue.cleanup(j, s);
                            } finally {
                                queue.releaseUnused();
                            }
                        } else queue.discard(j);
                        runOnUiThread(
                                () -> {
                                    tasks.remove(j.value("id"));
                                    status.remove(j);
                                    removing.remove(j);
                                    render();
                                });
                    } catch (Exception e) {
                        runOnUiThread(
                                () -> {
                                    removing.remove(j);
                                    status.put(j, "无法确认远端临时文件归属，未删除。请核对 " + j.temp());
                                    render();
                                });
                    }
                });
    }

    private void start(Job j) {
        if (!foreground || removing.contains(j) || !running.add(j)) return;
        j.stopped = false;
        status.put(j, "排队中");
        render();
        WORK.execute(
                () -> {
                    long[] last = {0};
                    try {
                        if (j.stopped) throw new InterruptedIOException();
                        try (SftpClient c = connect()) {
                            queue.run(
                                    j,
                                    c,
                                    (pos, total) -> {
                                        long now = android.os.SystemClock.elapsedRealtime();
                                        if (pos != total && now - last[0] < 200) return;
                                        last[0] = now;
                                        runOnUiThread(
                                                () -> {
                                                    String progress = pos + " / " + total + " B";
                                                    status.put(j, progress);
                                                    TextView label = labels.get(j);
                                                    if (label != null) label.setText(progress);
                                                });
                                    });
                        }
                        runOnUiThread(
                                () -> {
                                    if (j.upload() && foreground) browse(folder);
                                });
                    } catch (Exception e) {
                        runOnUiThread(() -> status.put(j, j.stopped ? "已暂停" : reason(e)));
                    } finally {
                        runOnUiThread(
                                () -> {
                                    running.remove(j);
                                    render();
                                });
                    }
                });
    }

    private String reason(Exception e) {
        if (e instanceof TransferQueue.Changed) return "来源、时间或临时文件无法核验，请取消后重新开始";
        if (e instanceof SecurityException
                || e instanceof TransferQueue.MissingGrant
                || e instanceof FileNotFoundException) return "文件授权失效或文件不可用，请重选原文件";
        if (e instanceof SftpClient.Status) {
            switch (((SftpClient.Status) e).code) {
                case 2:
                    return "远端文件已不存在";
                case 3:
                    return "远端拒绝访问";
                case 4:
                    return "远端操作失败，请检查空间和写权限";
                case 8:
                    return "服务器不支持此 SFTP 操作";
            }
        }
        if (e.getMessage() != null && e.getMessage().contains("ENOSPC")) return "手机可用空间不足";
        return "操作失败，请检查 Relay、主机信任、设备密钥和 SFTP 服务";
    }

    private void error(Exception e) {
        runOnUiThread(() -> message(reason(e)));
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    static Intent view(Uri uri, boolean apk) {
        return new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, apk ? "application/vnd.android.package-archive" : "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private void saveAs(Job j) {
        exportId = j.value("id");
        Intent i =
                new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream")
                        .putExtra(Intent.EXTRA_TITLE, j.value("name"));
        try {
            startActivityForResult(i, 18);
        } catch (ActivityNotFoundException e) {
            message("系统文件选择器不可用");
        }
    }

    private void export(Job j, Uri destination) {
        if (!"content".equals(destination.getScheme())) return;
        WORK.execute(
                () -> {
                    try {
                        try (InputStream in = new FileInputStream(queue.result(j));
                                OutputStream out =
                                        getContentResolver().openOutputStream(destination, "w")) {
                            if (out == null) throw new IOException();
                            byte[] buffer = new byte[32768];
                            int n;
                            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                        }
                        runOnUiThread(() -> message("文件已保存"));
                    } catch (Exception e) {
                        error(e);
                    }
                });
    }

    private void confirm(Job j) {
        boolean apk = j.value("name").toLowerCase(Locale.ROOT).endsWith(".apk");
        new AlertDialog.Builder(this)
                .setTitle(apk ? "交给系统安装器？" : "打开文件？")
                .setMessage(
                        machine.getUser()
                                + "@"
                                + machine.getHost()
                                + "\n~/"
                                + j.value("folder")
                                + j.value("name")
                                + "\n"
                                + j.value("size")
                                + " B\nSHA-256\n"
                                + j.value("done")
                                + (apk ? "\n签名不匹配时请保留旧版，不要卸载。" : ""))
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "打开",
                        (d, w) -> {
                            try {
                                Uri uri =
                                        FileProvider.getUriForFile(
                                                this,
                                                getPackageName() + ".received",
                                                queue.result(j));
                                startActivity(view(uri, apk));
                            } catch (RuntimeException e) {
                                message("系统无法打开此文件");
                            }
                        })
                .show();
    }
}
