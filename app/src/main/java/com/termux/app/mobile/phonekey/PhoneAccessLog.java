package com.termux.app.mobile.phonekey;

import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;

/** Accepted SSH authentication metadata from the managed listener only. */
public final class PhoneAccessLog {
    private static final Pattern ACCEPTED = Pattern.compile(
        "^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z) Accepted publickey for [A-Za-z0-9._-]+ from " +
        "([0-9a-fA-F:.]+) port [0-9]{1,5} ssh2(?:: [A-Za-z0-9_-]+ (SHA256:[A-Za-z0-9+/]+={0,2}))?$");

    public static List<String> parse(String content) {
        List<String> entries = new ArrayList<>();
        for (String line : content.split("\\r?\\n")) {
            if (line.length() > 2048) continue;
            Matcher match = ACCEPTED.matcher(line);
            if (!match.matches()) continue;
            String ip = match.group(2);
            if (!ip.contains(":") && !validIpv4(ip)) continue;
            if (ip.contains(":")) {
                // A colon and the strict numeric character allowlist ensure no DNS lookup.
                try { InetAddress.getByName(ip); }
                catch (Exception invalid) { continue; }
            }
            entries.add(match.group(1) + " · 来源 " + ip + "\n密钥指纹 " +
                (match.group(3) == null ? "未提供" : match.group(3)));
            if (entries.size() > 20) entries.remove(0);
        }
        Collections.reverse(entries);
        return entries;
    }

    private static boolean validIpv4(String ip) {
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            try { if (part.isEmpty() || part.length() > 3 || Integer.parseInt(part) > 255) return false; }
            catch (NumberFormatException invalid) { return false; }
        }
        return true;
    }

    public static List<String> read(File stateDirectory) {
        return parse(tail(new File(stateDirectory, "sshd-access.log.1")) +
            tail(new File(stateDirectory, "sshd-access.log")));
    }

    private static String tail(File file) {
        if (!file.isFile()) return "";
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long start = Math.max(0, input.length() - 131072);
            input.seek(start);
            if (start > 0) input.readLine(); // Discard a partial record.
            byte[] bytes = new byte[(int) Math.min(131072, input.length() - input.getFilePointer())];
            input.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8) + "\n";
        } catch (Exception unavailable) { return ""; }
    }
}
