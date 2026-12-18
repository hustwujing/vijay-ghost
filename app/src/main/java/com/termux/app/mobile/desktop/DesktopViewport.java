package com.termux.app.mobile.desktop;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ephemeral handoff only. Zoom and normalized coordinates use millionths, speed uses tenths. */
final class DesktopViewport {
    private static final Pattern WIRE = Pattern.compile(
        "\\[\"(fit|original|free)\",(\\d{7,8}),(\\d{1,7}),(\\d{1,7}),(\\d{1,7}),(\\d{1,7}),\"(trackpad|direct|pan)\",(\\d{1,2})\\]");

    private final String geometry, mode;
    private final int zoom, centerX, centerY, x, y, speed;

    private DesktopViewport(Matcher m) {
        geometry = m.group(1);
        zoom = Integer.parseInt(m.group(2));
        centerX = Integer.parseInt(m.group(3));
        centerY = Integer.parseInt(m.group(4));
        x = Integer.parseInt(m.group(5));
        y = Integer.parseInt(m.group(6));
        mode = m.group(7);
        speed = Integer.parseInt(m.group(8));
    }

    static DesktopViewport parse(String value) {
        if (value == null || value.length() > 96) return null;
        Matcher m = WIRE.matcher(value);
        if (!m.matches()) return null;
        DesktopViewport v = new DesktopViewport(m);
        if (v.zoom < 1000000 || v.zoom > 64000000 || (!v.geometry.equals("free") && v.zoom != 1000000)
                || v.centerX > 1000000 || v.centerY > 1000000 || v.x > 1000000 || v.y > 1000000
                || v.speed < 5 || v.speed > 30 || !value.equals(v.json())) return null;
        return v;
    }

    String json() {
        return "[\"" + geometry + "\"," + zoom + "," + centerX + "," + centerY + "," + x + "," + y
            + ",\"" + mode + "\"," + speed + "]";
    }
}
