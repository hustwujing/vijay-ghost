package com.termux.app.mobile.sshkey;

import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class SshKeygenDeviceKeyGenerator implements DeviceSshKeyManager.Generator {

    @Override
    public DeviceSshKeyMaterial generate() {
        File parent = new File(TermuxConstants.TERMUX_HOME_DIR, ".local/state/mobile-relay/keygen");
        File temporary = new File(parent, UUID.randomUUID().toString());
        File privateKey = new File(temporary, "id_ed25519");
        File publicKey = new File(temporary, "id_ed25519.pub");
        try {
            if (!temporary.mkdirs() || !temporary.setReadable(true, true) ||
                !temporary.setWritable(true, true) || !temporary.setExecutable(true, true)) {
                throw new IllegalStateException("Unable to create SSH key generation directory");
            }
            ProcessBuilder builder = new ProcessBuilder(
                new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "ssh-keygen").getAbsolutePath(),
                "-q", "-t", "ed25519", "-N", "", "-C", "mobile-relay-device",
                "-f", privateKey.getAbsolutePath())
                .directory(temporary)
                .redirectErrorStream(true);
            builder.environment().put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
            builder.environment().put("PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
            builder.environment().put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH);
            builder.environment().put("TMPDIR", TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
            Process process = builder.start();
            try (InputStream output = process.getInputStream()) {
                byte[] buffer = new byte[512];
                while (output.read(buffer) >= 0) { /* Drain without exposing key material. */ }
            }
            if (process.waitFor() != 0) throw new IllegalStateException("ssh-keygen failed");
            return new DeviceSshKeyMaterial(read(privateKey),
                new String(read(publicKey), StandardCharsets.UTF_8));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SSH key generation interrupted", interrupted);
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("Unable to generate device SSH key", error);
        } finally {
            privateKey.delete();
            publicKey.delete();
            temporary.delete();
        }
    }

    private static byte[] read(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }
}
