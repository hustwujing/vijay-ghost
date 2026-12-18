package com.termux.app.mobile.desktop;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** SSH stderr never enters the desktop protocol or UI. Retain only a bounded overlap across reads. */
enum DesktopSshDiagnostic {
    HOST, KEY, POLICY, SERVICE;

    static DesktopSshDiagnostic classify(String text) {
        if (text.contains("Host key verification failed") || text.contains("HOST IDENTIFICATION HAS CHANGED")) return HOST;
        if (text.contains("Permission denied (")) return KEY;
        if (text.contains("administratively prohibited")) return POLICY;
        if (text.contains("Connection refused") || text.contains("stdio forwarding failed")) return SERVICE;
        return null;
    }

    static void drain(InputStream stream, Consumer<DesktopSshDiagnostic> receive) {
        // Each token is ASCII and shorter than 64 bytes.
        byte[] window = new byte[4096 + 64];
        int tail = 0;
        try (InputStream input = stream) {
            for (int n; (n = input.read(window, tail, 4096)) != -1;) {
                int length = tail + n;
                DesktopSshDiagnostic code = classify(new String(window, 0, length, StandardCharsets.US_ASCII));
                if (code != null) receive.accept(code);
                tail = Math.min(64, length);
                System.arraycopy(window, length - tail, window, 0, tail);
            }
        } catch (IOException ignored) { }
    }
}
