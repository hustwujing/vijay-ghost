package com.termux.app.mobile.runtime;

import com.termux.app.mobile.phonekey.ManagedPhoneKey;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class PhoneSshAuthorizer {

    private static final String SSHD_POLICY =
        "PasswordAuthentication no\n" +
        "KbdInteractiveAuthentication no\n" +
        "PubkeyAuthentication yes\n" +
        "PermitEmptyPasswords no\n";

    public void authorize(String publicKey) {
        String normalized = AuthorizedSshKey.normalize(publicKey);
        File sshDirectory = new File(TermuxConstants.TERMUX_HOME_DIR, ".ssh");
        ensurePrivateDirectory(sshDirectory);
        File authorizedKeys = new File(sshDirectory, "authorized_keys");
        List<String> keys = readLines(authorizedKeys);
        String identity = identity(normalized);
        for (String existing : keys) {
            try {
                if (identity(AuthorizedSshKey.normalize(existing)).equals(identity)) {
                    installSshdPolicy();
                    return;
                }
            } catch (IllegalArgumentException ignored) { }
        }
        keys.add(normalized);
        writePrivateFile(authorizedKeys, String.join("\n", keys) + "\n");
        installSshdPolicy();
    }

    public void sync(List<ManagedPhoneKey> managedKeys) {
        File sshDirectory = new File(TermuxConstants.TERMUX_HOME_DIR, ".ssh");
        ensurePrivateDirectory(sshDirectory);
        File authorizedKeys = new File(sshDirectory, "authorized_keys");
        StringBuilder existing = new StringBuilder();
        for (String line : readLines(authorizedKeys)) existing.append(line).append('\n');
        List<String> managedLines = new ArrayList<>();
        for (ManagedPhoneKey key : managedKeys) managedLines.add(key.getAuthorizedLine());
        writePrivateFile(authorizedKeys, mergeManagedKeys(existing.toString(), managedLines));
        installSshdPolicy();
    }

    public static String mergeManagedKeys(String existing, List<String> managedLines) {
        StringBuilder result = new StringBuilder();
        if (existing != null) {
            for (String line : existing.split("\\r?\\n")) {
                if (!line.trim().isEmpty() && !line.matches(".*(?:^| )mobile-relay:[A-Za-z0-9._-]+$")) {
                    result.append(line).append('\n');
                }
            }
        }
        for (String line : managedLines) result.append(line).append('\n');
        return result.toString();
    }

    public void ensurePolicy() {
        installSshdPolicy();
    }

    private static String identity(String key) {
        String[] parts = key.split(" ", 3);
        return parts[0] + " " + parts[1];
    }

    private static void installSshdPolicy() {
        File directory = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/ssh/sshd_config.d");
        ensurePrivateDirectory(directory);
        writePrivateFile(new File(directory, "mobile-relay.conf"), SSHD_POLICY);
    }

    private static List<String> readLines(File file) {
        List<String> lines = new ArrayList<>();
        if (!file.isFile()) return lines;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
            return lines;
        } catch (Exception error) {
            throw new IllegalStateException("Unable to read authorized SSH keys", error);
        }
    }

    private static void ensurePrivateDirectory(File directory) {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("Unable to create SSH directory");
        }
        directory.setReadable(false, false);
        directory.setWritable(false, false);
        directory.setExecutable(false, false);
        directory.setReadable(true, true);
        directory.setWritable(true, true);
        directory.setExecutable(true, true);
    }

    private static void writePrivateFile(File target, String value) {
        File temporary = new File(target.getParentFile(), target.getName() + ".new");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to write SSH configuration", error);
        }
        temporary.setReadable(false, false);
        temporary.setWritable(false, false);
        temporary.setExecutable(false, false);
        temporary.setReadable(true, true);
        temporary.setWritable(true, true);
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IllegalStateException("Unable to install SSH configuration");
        }
    }
}
