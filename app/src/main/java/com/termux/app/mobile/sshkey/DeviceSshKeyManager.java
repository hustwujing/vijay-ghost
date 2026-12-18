package com.termux.app.mobile.sshkey;

import android.content.Context;

import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public final class DeviceSshKeyManager {

    static final String PRIVATE_KEY_PATH = "state/mobile-relay/device-id_ed25519";
    static final String PUBLIC_KEY_PATH = PRIVATE_KEY_PATH + ".pub";

    public interface Generator { DeviceSshKeyMaterial generate(); }
    public interface StagingFiles {
        void delete(String path);
        void writeAtomic(String path, byte[] value);
        void setOwnerOnly(String path);
    }

    private final DeviceSshKeyStore store;
    private final Generator generator;
    private final StagingFiles files;

    public DeviceSshKeyManager(Context context) {
        this(new AndroidKeystoreDeviceSshKeyStore(context), new SshKeygenDeviceKeyGenerator(),
            new HomeStagingFiles(new File(TermuxConstants.TERMUX_HOME_DIR, ".local")));
    }

    public DeviceSshKeyManager(DeviceSshKeyStore store, Generator generator, StagingFiles files) {
        this.store = store;
        this.generator = generator;
        this.files = files;
    }

    public String prepareForConnection() { return prepare(false); }

    /** Read-only probes may stage a temporary private key, never enroll or replace an identity. */
    public void stageExistingPrivateKey() { prepare(true); }

    private String prepare(boolean existingOnly) {
        clearStagedPrivateKey();
        DeviceSshKeyMaterial material = existingOnly ? store.getExisting() : store.get();
        if (material == null) {
            if (existingOnly) throw new IllegalStateException("Device SSH key unavailable");
            material = generator.generate();
            store.put(material);
        }
        boolean staged = false;
        try {
            files.writeAtomic(PRIVATE_KEY_PATH, material.getPrivateKey());
            files.setOwnerOnly(PRIVATE_KEY_PATH);
            if (!existingOnly) {
                files.writeAtomic(PUBLIC_KEY_PATH,
                    (material.getPublicKey() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            staged = true;
            return material.getPublicKey();
        } finally {
            if (!staged) {
                files.delete(PRIVATE_KEY_PATH);
                if (!existingOnly) files.delete(PUBLIC_KEY_PATH);
            }
        }
    }

    public void clearStagedPrivateKey() {
        files.delete(PRIVATE_KEY_PATH);
    }

    public void resetAfterConfirmation() {
        clearStagedPrivateKey();
        files.delete(PUBLIC_KEY_PATH);
        store.delete();
    }

    private static final class HomeStagingFiles implements StagingFiles {
        private final File root;
        private HomeStagingFiles(File root) { this.root = root; }

        @Override public void delete(String path) {
            File file = resolve(path);
            if (file.exists() && !file.delete()) {
                throw new IllegalStateException("Unable to delete staged SSH key");
            }
        }

        @Override public void writeAtomic(String path, byte[] value) {
            File target = resolve(path);
            File parent = target.getParentFile();
            if (parent == null || !parent.isDirectory() && !parent.mkdirs()) {
                throw new IllegalStateException("Unable to create SSH key staging directory");
            }
            File temporary = new File(parent, target.getName() + ".new");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(value);
                output.getFD().sync();
            } catch (Exception error) {
                temporary.delete();
                throw new IllegalStateException("Unable to stage SSH key", error);
            }
            if (!temporary.renameTo(target)) {
                temporary.delete();
                throw new IllegalStateException("Unable to install staged SSH key");
            }
        }

        @Override public void setOwnerOnly(String path) {
            File file = resolve(path);
            if (!file.setReadable(false, false) || !file.setWritable(false, false) ||
                !file.setExecutable(false, false) || !file.setReadable(true, true) ||
                !file.setWritable(true, true)) {
                throw new IllegalStateException("Unable to protect staged SSH key");
            }
        }

        private File resolve(String path) {
            try {
                File resolved = new File(root, path).getCanonicalFile();
                if (!resolved.getPath().startsWith(root.getCanonicalPath() + File.separator)) {
                    throw new IllegalArgumentException("Unsafe SSH key path");
                }
                return resolved;
            } catch (Exception error) {
                throw new IllegalStateException("Unable to resolve SSH key path", error);
            }
        }
    }
}
