package com.termux.app.mobile.files;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.termux.BuildConfig;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

public final class UpdateController {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private final Activity a;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable auto = () -> check(false);
    private Future<?> task;
    private int generation;
    private AlertDialog dialog;
    private boolean active;
    private Runnable afterPermission;

    public UpdateController(Activity activity) {
        a = activity;
        prefs = a.getSharedPreferences("private_updates", Context.MODE_PRIVATE);
    }

    private List<ConnectionShortcut> machines() {
        List<ConnectionShortcut> list = new ArrayList<>();
        for (ConnectionShortcut m : new ConnectionShortcutRepository(a).list())
            if (m.getType() == ConnectionShortcut.Type.SSH) list.add(m);
        return list;
    }

    static String identity(String account, ConnectionShortcut m) {
        String key = account + "\n" + m.getId() + "\n" + m.endpoint() + "\n" + m.getUser();
        try {
            return AppUpdate.hex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private String key(ConnectionShortcut m) {
        return identity(new OnboardingStateRepository(a).load().getAccount(), m);
    }

    private ConnectionShortcut source() {
        String saved = prefs.getString("source", "");
        for (ConnectionShortcut m : machines()) if (key(m).equals(saved)) return m;
        return null;
    }

    public void resume() {
        active = true;
        if (afterPermission != null) {
            Runnable next = afterPermission;
            afterPermission = null;
            if (allowed()) next.run();
            else toast("未允许安装，已保留当前版本");
        } else if (!attach() && prefs.contains("source")) main.postDelayed(auto, 5000);
    }

    public void pause() {
        active = false;
        stop();
    }

    private void stop() {
        if (download != null && download.observer == this) download.observer = null;
        main.removeCallbacks(auto);
        generation++;
        if (task != null) task.cancel(true);
        task = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    private void toast(String message) {
        Toast.makeText(a, message, Toast.LENGTH_LONG).show();
    }

    private void show(AlertDialog.Builder b) {
        if (dialog != null) dialog.dismiss();
        dialog = b.setOnCancelListener(d -> stop()).create();
        com.termux.app.mobile.ui.RelayUi.sheet(dialog);
    }

    public void settings() {
        stop();
        if (attach()) return;
        ConnectionShortcut m = source();
        AlertDialog.Builder b =
                new RelaySheet(a)
                        .setTitle(
                                "应用更新 · "
                                        + BuildConfig.VERSION_NAME
                                        + " ("
                                        + BuildConfig.VERSION_CODE
                                        + ")")
                        .setMessage(
                                m == null
                                        ? "选择一台有文件访问权限的 Mac，回到首页时自动检查更新。"
                                        : "更新来源为 " + m + "。每 6 小时自动检查一次，仅在你确认后下载。")
                        .setNeutralButton(m == null ? "选择 Mac" : "更换 Mac", (d, i) -> choose());
        android.widget.Button desktop=com.termux.app.mobile.ui.RelayUi.button(a,"查看 Mac 版本和更新状态",false);
        desktop.setOnClickListener(v->com.termux.app.mobile.desktop.DesktopInsights.versions(a));
        android.widget.LinearLayout footer=com.termux.app.mobile.ui.RelayUi.column(a);
        int pad=com.termux.app.mobile.ui.RelayUi.dp(a,20);
        footer.setPadding(pad,0,pad,0);footer.addView(desktop);
        b.setView(footer);
        if (m != null) b.setPositiveButton("检查更新", (d, i) -> check(true));
        if (prefs.contains("source"))
            b.setNegativeButton("关闭更新", (d, i) -> prefs.edit().clear().apply());
        show(b);
    }

    private void choose() {
        List<ConnectionShortcut> list = machines();
        if (list.isEmpty()) {
            toast("请先添加 Mac 的 SSH 连接");
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = list.get(i).toString();
        show(
                new RelaySheet(a)
                        .setTitle("选择更新来源")
                        .setItems(
                                names,
                                (d, i) -> {
                                    prefs.edit()
                                            .clear()
                                            .putString("source", key(list.get(i)))
                                            .apply();
                                    check(true);
                                }));
    }

    static boolean due(long now, long last, long interval) {
        return last == 0 || now < last || now - last >= interval;
    }

    private void check(boolean manual) {
        ConnectionShortcut m = source();
        if (m == null || !active) return;
        long now = System.currentTimeMillis();
        if (!manual
                && (!due(now, prefs.getLong("checked", 0), 21600000L)
                        || !due(now, prefs.getLong("attempt", 0), 60000L))) return;
        prefs.edit().putLong("attempt", now).apply();
        run(m, manual);
    }

    private boolean allowed() {
        return Build.VERSION.SDK_INT < 26 || a.getPackageManager().canRequestPackageInstalls();
    }

    private void offer(ConnectionShortcut m, AppUpdate u) {
        String size = String.format(Locale.ROOT, "%.1f MB", u.size / 1048576.0);
        show(
                new RelaySheet(a)
                        .setTitle("发现新版本 " + u.versionLabel() + " · " + size)
                        .setMessage("来自 " + m.getName() + "\n\n" + u.notes + "\n\n校验通过后由系统确认安装。")
                        .setNegativeButton("稍后", null)
                        .setPositiveButton(
                                "下载更新",
                                (d, i) -> {
                                    if (allowed()) {
                                        start(m, u);
                                        return;
                                    }
                                    afterPermission = () -> start(m, u);
                                    try {
                                        a.startActivity(
                                                new Intent(
                                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                        Uri.parse(
                                                                "package:" + a.getPackageName())));
                                    } catch (RuntimeException e) {
                                        afterPermission = null;
                                        toast("请在系统设置中允许本应用安装更新");
                                    }
                                }));
    }

    private boolean valid(int id) {
        return active && generation == id && !a.isFinishing() && !a.isDestroyed();
    }

    private void run(ConnectionShortcut m, boolean manual) {
        stop();
        if (!active || !m.equals(source())) return;
        int id = generation;
        if (manual)
            show(
                    new RelaySheet(a).progress()
                            .setTitle(m.getName())
                            .setMessage("正在检查更新…")
                            .setNegativeButton("取消", (d, i) -> stop()));
        String expected = key(m);
        task = WORK.submit(() -> fetch(m, expected, manual, id));
    }

    private void fetch(ConnectionShortcut m, String expected, boolean manual, int id) {
        try (SftpClient s = SftpClient.connect(a.getApplicationContext(), m, expected)) {

            AppUpdate item = AppUpdate.check(s);
            main.post(
                    () -> {
                        if (!finish(id, m)) return;
                        prefs.edit().putLong("checked", System.currentTimeMillis()).apply();
                        if (item.newer(BuildConfig.VERSION_CODE)) offer(m, item);
                        else if (manual) toast("已是最新版本");
                    });
        } catch (Exception e) {
            main.post(
                    () -> {
                        if (finish(id, m) && manual) failure(e);
                    });
        }
    }

    private boolean finish(int id, ConnectionShortcut m) {
        if (!valid(id)) return false;
        stop();
        return m.equals(source());
    }

    // State is main-thread only. Neither the worker nor a detached download retains an Activity.
    private static Download download;

    private static final class Download {
        final ConnectionShortcut machine;
        final String owner;
        final AppUpdate item;
        final TransferService.Lease lease;
        final Handler main = new Handler(Looper.getMainLooper());
        UpdateController observer;
        Future<?> task;
        int percent;
        File ready;
        Exception error;

        Download(Context context, ConnectionShortcut m, String owner, AppUpdate u) {
            this.machine = m;
            this.owner = owner;
            this.item = u;
            lease = TransferService.begin(context, "正在下载应用更新");
            task =
                    WORK.submit(
                            () -> {
                                try (SftpClient s = SftpClient.connect(context, m, owner)) {
                                    File apk =
                                            u.download(
                                                    context,
                                                    s,
                                                    owner,
                                                    p ->
                                                            main.post(
                                                                    () -> {
                                                                        percent = p;
                                                                        lease.progress(p);
                                                                        if (observer != null)
                                                                            observer.progress(p);
                                                                    }));
                                    main.post(() -> complete(apk, null));
                                } catch (Exception e) {
                                    main.post(() -> complete(null, e));
                                }
                            });
        }

        void complete(File apk, Exception e) {
            lease.close();
            if (download != this) return;
            ready = apk;
            error = e;
            if (observer != null) observer.attach();
        }

        void pause() {
            if (download != this) return;
            observer = null;
            download = null;
            task.cancel(true);
            lease.close();
        }
    }

    private void start(ConnectionShortcut m, AppUpdate item) {
        stop();
        if (!active || !m.equals(source()) || attach()) return;
        try {
            download = new Download(a.getApplicationContext(), m, key(m), item);
        } catch (RuntimeException unavailable) {
            toast("无法启动后台下载，请返回首页重试");
            return;
        }
        attach();
    }

    private boolean attach() {
        Download d = download;
        if (d == null || !valid(generation)) return false;
        if (!d.machine.equals(source()) || !d.owner.equals(key(d.machine))) {
            d.pause();
            return false;
        }
        stop();
        if (d.ready != null || d.error != null) {
            download = null;
            if (d.error != null) failure(d.error);
            else
                show(
                        new RelaySheet(a)
                                .setTitle("更新已就绪 · " + d.item.versionLabel())
                                .setMessage("已校验安装包，由系统确认安装。")
                                .setNegativeButton("稍后", null)
                                .setPositiveButton(
                                        "安装",
                                        (dialog, which) -> {
                                            if (valid(generation)
                                                    && d.machine.equals(source())
                                                    && d.owner.equals(key(d.machine)))
                                                install(d.ready);
                                        }));
            return true;
        }
        d.observer = this;
        show(
                new RelaySheet(a).progress()
                        .setTitle(d.machine.getName())
                        .setMessage("正在下载…")
                        .setNegativeButton("暂停", (dialog, which) -> d.pause())
                        .setPositiveButton("后台下载", (dialog, which) -> stop()));
        progress(d.percent);
        return true;
    }

    private void progress(int percent) {
        if (!active || dialog == null) return;
        android.widget.ProgressBar bar = dialog.getWindow().getDecorView().findViewWithTag("sheet_progress");
        if (bar != null) {
            bar.setIndeterminate(percent >= 100 || percent < 0);
            bar.setProgress(percent);
        }
        dialog.setMessage(percent == 100 ? "正在校验安装包…" : "正在下载 " + percent + "%");
    }

    private void install(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".received", apk);
            a.startActivity(RemoteFilesActivity.view(uri, true));
        } catch (RuntimeException e) {
            toast("无法打开系统安装器，请检查安装权限");
        }
    }

    private void failure(Exception e) {
        String reason;
        if (e instanceof SecurityException) reason = "签名、版本或文件校验未通过。请保留当前应用，联系发布者检查正式安装包。";
        else if (e instanceof SftpClient.Status && ((SftpClient.Status) e).code == 2)
            reason = "Mac 尚未提供更新文件，请检查发布目录。";
        else reason = "无法获取更新，请检查 Relay、Mac 文件访问权限和手机剩余空间。";
        show(
                new RelaySheet(a)
                        .setTitle("更新未完成")
                        .setMessage(reason)
                        .setPositiveButton("重新检查", (d, i) -> check(true))
                        .setNegativeButton("关闭", null));
    }
}
