package com.termux.app.mobile.terminal;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/** Bridges the simple settings editor to Termux's native extra-keys property. */
public final class NativeTerminalKeys {
    public static final int MAX_COLUMNS = 9;
    public static final String DEFAULT_CONFIG = toConfig(TerminalSettingsData.DEFAULT_KEYS);

    private NativeTerminalKeys() {}

    public static String toConfig(String keys) {
        String[] names = keys.split(",");
        StringBuilder result = new StringBuilder("[[");
        for (int i = 0; i < names.length; i++) {
            if (i > 0) result.append(i % MAX_COLUMNS == 0 ? "],[" : ",");
            result.append('"').append(names[i].replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return result.append("]]").toString();
    }

    /** Uses Java properties parsing, including native multiline continuations. */
    public static String readConfiguredKeys(File file) throws IOException {
        if (!file.exists()) return null;
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties.getProperty("extra-keys");
    }

    /** Replaces only extra-keys, retaining unrelated properties and comments verbatim. */
    public static String updateExtraKeys(String original, String config) throws IOException {
        String newline = original.contains("\r\n") ? "\r\n" : "\n";
        String replacement = "extra-keys = " + config.replace("\\", "\\\\") + newline;
        String[] lines = original.split("(?<=\n)");
        StringBuilder result = new StringBuilder();
        boolean replaced = false;
        for (int i = 0; i < lines.length; i++) {
            StringBuilder entry = new StringBuilder(lines[i]);
            String trimmed = lines[i].trim();
            if (!trimmed.startsWith("#") && !trimmed.startsWith("!")) {
                while (continued(lines[i]) && i + 1 < lines.length) entry.append(lines[++i]);
            }
            Properties property = new Properties();
            property.load(new StringReader(entry.toString()));
            if (property.containsKey("extra-keys")) {
                if (!replaced) result.append(replacement);
                replaced = true;
            } else result.append(entry);
        }
        if (!replaced) {
            if (result.length() > 0 && result.charAt(result.length() - 1) != '\n') result.append(newline);
            result.append(replacement);
        }
        return result.toString();
    }

    private static boolean continued(String line) {
        int end = line.length();
        while (end > 0 && (line.charAt(end - 1) == '\n' || line.charAt(end - 1) == '\r')) end--;
        int slashes = 0;
        while (end > 0 && line.charAt(--end) == '\\') slashes++;
        return slashes % 2 == 1;
    }

    /** Atomic replacement in the same private directory; never rewrites other properties. */
    public static void write(File file, String keys) throws IOException {
        File directory = file.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create Termux configuration directory");
        StringBuilder original = new StringBuilder();
        if (file.exists()) {
            try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                char[] buffer = new char[4096];
                int count;
                while ((count = reader.read(buffer)) != -1) original.append(buffer, 0, count);
            }
        }
        String updated = updateExtraKeys(original.toString(), toConfig(keys));
        File temporary = File.createTempFile("termux-properties-", ".tmp", directory);
        try {
            if (!temporary.setReadable(false, false) || !temporary.setWritable(false, false)
                || !temporary.setReadable(true, true) || !temporary.setWritable(true, true))
                throw new IOException("Cannot protect Termux configuration");
            try (FileOutputStream stream = new FileOutputStream(temporary)) {
                stream.write(updated.getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
            if (!temporary.renameTo(file)) throw new IOException("Cannot replace Termux configuration");
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }
}
