package com.termux.app.mobile.files;

import android.app.*;
import android.content.*;
import android.os.*;

import java.util.*;

/** Main-thread leases cover queued work too. A process restart requires explicit resume. */
public final class TransferService extends Service {
    private static final String CHANNEL = "mobile_transfers";
    private static final int ID = 10042;
    private static final Set<Lease> active = new LinkedHashSet<>();
    private static TransferService service;
    private int startId;

    static final class Lease implements AutoCloseable {
        private String title;
        private int percent = -1;
        private boolean verifying;

        private Lease(String title) {
            this.title = title;
        }

        void progress(int value) {
            progress(value, title, false);
        }

        void progress(int value, String label, boolean checking) {
            if (!active.contains(this) || (percent == value && title.equals(label))) return;
            verifying = checking;
            title = label;
            percent = value;
            if (service != null) service.refresh();
        }

        @Override
        public void close() {
            if (active.remove(this) && service != null) service.refresh();
        }
    }

    static Lease begin(Context context, String title) {
        if (active.isEmpty()) {
            Intent intent = new Intent(context, TransferService.class);
            ComponentName result =
                    Build.VERSION.SDK_INT >= 26
                            ? context.startForegroundService(intent)
                            : context.startService(intent);
            if (result == null) throw new IllegalStateException();
        }
        Lease lease = new Lease(title);
        active.add(lease);
        return lease;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26)
            getSystemService(NotificationManager.class)
                    .createNotificationChannel(
                            new NotificationChannel(
                                    CHANNEL, "文件传输和应用更新", NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        service = this;
        startId = id;
        refresh();
        return START_NOT_STICKY;
    }

    private void refresh() {
        // Even a job already finished before onStartCommand must satisfy startForegroundService.
        Notification.Builder b =
                Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(this, CHANNEL)
                        : new Notification.Builder(this);
        Lease first = active.isEmpty() ? null : active.iterator().next();
        int progress = first == null ? -1 : first.percent;
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null)
            b.setContentIntent(
                    PendingIntent.getActivity(this, ID, launch, PendingIntent.FLAG_IMMUTABLE));
        startForeground(
                ID,
                b.setSmallIcon(android.R.drawable.stat_sys_download)
                        .setContentTitle(first == null ? "传输已结束" : first.title)
                        .setContentText(
                                "传输任务 "
                                        + active.size()
                                        + " 项"
                                        + (progress < 0 || first.verifying ? "" : " · " + progress + "%"))
                        .setProgress(100, Math.max(0, progress), progress < 0)
                        .setOnlyAlertOnce(true)
                        .setOngoing(true)
                        .build());
        if (first == null && stopSelfResult(startId)) {
            service = null;
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
    }

    @Override
    public void onDestroy() {
        if (service == this) service = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
