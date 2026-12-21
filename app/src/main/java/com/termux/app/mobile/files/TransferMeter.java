package com.termux.app.mobile.files;

import java.util.Locale;

/** A fresh sampler per transfer attempt and verification pass. Never count resumed bytes as speed. */
final class TransferMeter {
    private long lastTime = -1;
    private long lastBytes;
    private double speed;

    long sample(long bytes, long now) {
        if (lastTime < 0 || bytes < lastBytes) {
            lastTime = now;
            lastBytes = bytes;
            speed = 0;
        } else if (now - lastTime >= 750) {
            double current = (bytes - lastBytes) * 1000.0 / (now - lastTime);
            speed = speed == 0 ? current : 0.65 * speed + 0.35 * current;
            lastTime = now;
            lastBytes = bytes;
        }
        return Math.round(speed);
    }

    static int percent(long bytes, long total) {
        if (total <= 0 || bytes >= total) return 100;
        return Math.min(99, (int) (100.0 * bytes / total));
    }

    static long seconds(long pos, long total, long speed, boolean verifying) {
        // A completed transfer still needs one independent remote read for verification.
        double remaining = (total - pos) + (verifying ? 0.0 : (double) total);
        if (remaining <= 0) return 0;
        return speed <= 0 ? -1 : (long) Math.ceil(remaining / speed);
    }

    static String duration(long seconds) {
        if (seconds < 60) return seconds + " 秒";
        if (seconds < 3600) return String.format(Locale.ROOT, "%d 分 %02d 秒", seconds / 60, seconds % 60);
        return String.format(Locale.ROOT, "%d 小时 %02d 分", seconds / 3600, seconds / 60 % 60);
    }
}
