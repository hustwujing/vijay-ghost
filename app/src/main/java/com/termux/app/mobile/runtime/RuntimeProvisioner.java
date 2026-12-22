package com.termux.app.mobile.runtime;

import android.content.Context;
import android.content.res.AssetManager;

import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public final class RuntimeProvisioner {

    private static final String ASSET_ROOT = "mobile-relay/";
    private static final String MANIFEST_PATH = ASSET_ROOT + "runtime-manifest.json";

    public enum Status { NOT_PROVISIONED, STOPPED, RUNNING }

    public interface AssetSource { byte[] read(String path); }
    public interface RuntimeFiles {
        byte[] read(String path);
        void writeAtomic(String path, byte[] value);
        void setExecutable(String path, boolean executable);
    }
    public interface CompletionGate { boolean isComplete(); }
    public interface CommandRunner {
        boolean start();
        default int applyPort(int port) { return 1; }
        void stop();
        Status status();
    }

    private final AssetSource assets;
    private final RuntimeFiles files;
    private final CompletionGate completionGate;
    private final CommandRunner commandRunner;
    private OnboardingStateRepository stateRepository;

    public RuntimeProvisioner(Context context) {
        this(new AndroidAssetSource(context.getAssets()),
            new HomeRuntimeFiles(new File(TermuxConstants.TERMUX_HOME_DIR, ".local")),
            new OnboardingStateRepository(context)::isComplete,
            new ProcessCommandRunner(new File(TermuxConstants.TERMUX_HOME_DIR, ".local/bin/phone-tunnel")));
        stateRepository = new OnboardingStateRepository(context);
    }

    public RuntimeProvisioner(AssetSource assets, RuntimeFiles files,
                              CompletionGate completionGate, CommandRunner commandRunner) {
        this.assets = assets;
        this.files = files;
        this.completionGate = completionGate;
        this.commandRunner = commandRunner;
    }

    public void provision() {
        RuntimeManifest manifest = RuntimeManifest.parse(new String(assets.read(MANIFEST_PATH), StandardCharsets.UTF_8));
        for (RuntimeManifest.RuntimeFile file : manifest.getFiles()) {
            byte[] bundled = assets.read(ASSET_ROOT + file.getPath());
            if (!file.getSha256().equals(sha256(bundled))) {
                throw new IllegalStateException("Runtime asset checksum mismatch: " + file.getPath());
            }
            byte[] installed = files.read(file.getPath());
            if (installed == null || !Arrays.equals(installed, bundled)) {
                files.writeAtomic(file.getPath(), bundled);
            }
            files.setExecutable(file.getPath(), file.isExecutable());
        }
    }

    public void configure(String account, int relayPort) {
        if (account == null || !account.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("Invalid account");
        }
        if (relayPort < 0 || relayPort > 65535) {
            throw new IllegalArgumentException("Invalid relay port");
        }
        String configuration = "AD_ACCOUNT='" + account + "'\n" +
            "PHONE_RELAY_PORT='" + relayPort + "'\n";
        files.writeAtomic("config/mobile-relay/config.env", configuration.getBytes(StandardCharsets.UTF_8));
        files.setExecutable("config/mobile-relay/config.env", false);
    }

    public void configureConnection(String relayAccount, ConnectionShortcut shortcut) {
        if (!shortcut.directAddressAvailable()) throw new IllegalArgumentException("Target outside current LAN");
        configureRelay(relayAccount);
        if (shortcut.getType() == ConnectionShortcut.Type.BASTION) return;
        String connectionIdentity = relayAccount + "\n" + shortcut.getId() + "\n" +
            shortcut.endpoint() + "\n" + shortcut.getUser();
        String socketId = sha256(connectionIdentity.getBytes(StandardCharsets.UTF_8)).substring(0, 32);
        String targetConfiguration = "Include ~/.local/config/mobile-relay/ssh_config\n\n" +
            "Host target\n" +
            "  HostName " + shortcut.getHost() + "\n" +
            "  User " + shortcut.getUser() + "\n" +
            "  IdentityFile ~/.local/state/mobile-relay/device-id_ed25519\n" +
            "  ControlMaster auto\n" +
            "  ControlPersist 10m\n" +
            "  ControlPath ~/.ssh/sockets/t-" + socketId + "\n" +
            (shortcut.isDirect()
                ? "  HostKeyAlias vg-lan-" + shortcut.getHost() + "\n  StrictHostKeyChecking ask\n"
                : "  ProxyCommand ~/.local/bin/relay-proxy %h %p\n  StrictHostKeyChecking accept-new\n");
        String targetPath = targetConfigPath(shortcut);
        files.writeAtomic(targetPath, targetConfiguration.getBytes(StandardCharsets.UTF_8));
        files.setExecutable(targetPath, false);
    }

    public void configureRelay(String relayAccount) {
        com.termux.app.mobile.OnboardingState state = stateRepository == null ? null : stateRepository.load();
        configure(relayAccount, state != null && state.getAccount().equals(relayAccount) ? state.getRelayPort() : 0);
        if (relayAccount == null || !relayAccount.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("Invalid relay account");
        }
        String relayConfiguration = "Host relay\n" +
            "  HostName relay.bilibili.co\n" +
            "  User " + relayAccount + "\n" +
            "  ControlMaster auto\n" +
            "  ControlPersist 8h\n" +
            "  ServerAliveInterval 15\n" +
            "  ServerAliveCountMax 3\n" +
            "  TCPKeepAlive yes\n" +
            "  ControlPath ~/.ssh/sockets/%r@%h:%p\n" +
            "  IdentityFile ~/.ssh/id_ed25519\n" +
            "  StrictHostKeyChecking accept-new\n";
        files.writeAtomic("config/mobile-relay/ssh_config", relayConfiguration.getBytes(StandardCharsets.UTF_8));
        files.setExecutable("config/mobile-relay/ssh_config", false);
    }

    public String getConnectionCommand(ConnectionShortcut shortcut) {
        requireConfiguredShortcut(shortcut);
        return new File(TermuxConstants.TERMUX_HOME_DIR, shortcut.getType() == ConnectionShortcut.Type.BASTION ?
            ".local/bin/connect-bastion" : ".local/bin/connect-target").getAbsolutePath();
    }

    public String[] getConnectionArguments(ConnectionShortcut shortcut) {
        requireConfiguredShortcut(shortcut);
        return new String[]{shortcut.getType() == ConnectionShortcut.Type.BASTION ?
            shortcut.getHost() : shortcut.getId()};
    }

    private void requireConfiguredShortcut(ConnectionShortcut shortcut) {
        if (files.read(shortcut.getType() == ConnectionShortcut.Type.BASTION ?
                "config/mobile-relay/ssh_config" : targetConfigPath(shortcut)) == null) {
            throw new IllegalStateException("Target shortcut is not configured");
        }
    }

    private static String targetConfigPath(ConnectionShortcut shortcut) {
        return "config/mobile-relay/targets/" + shortcut.getId() + ".conf";
    }

    public void writeEphemeralTotpCodes(String codeWindow) {
        if (codeWindow == null || !codeWindow.matches("(?:[0-9]+=[0-9]{6,8}\\n){1,4}")) {
            throw new IllegalArgumentException("Invalid TOTP code window");
        }
        files.writeAtomic("state/mobile-relay/totp-codes", codeWindow.getBytes(StandardCharsets.US_ASCII));
        files.setExecutable("state/mobile-relay/totp-codes", false);
    }

    public int getAllocatedPort() {
        byte[] value = files.read("state/mobile-relay/allocated-port");
        if (value == null) return 0;
        try {
            String text = new String(value, StandardCharsets.US_ASCII).trim();
            if (!text.matches("[0-9]+")) return 0;
            int port = Integer.parseInt(text);
            return port >= 1 && port <= 65535 ? port : 0;
        } catch (RuntimeException invalid) {
            return 0;
        }
    }

    public int getActiveAllocatedPort() {
        int port = getAllocatedPort();
        return port != 0 && status() == Status.RUNNING ? port : 0;
    }

    int applyPort(int port) {
        if (port < 0 || port > 65535 || !completionGate.isComplete()) return 64;
        return commandRunner.applyPort(port);
    }

    public boolean start() {
        return completionGate.isComplete() && commandRunner.start();
    }

    public void stop() {
        commandRunner.stop();
    }

    public Status status() {
        return commandRunner.status();
    }

    public static Map<String, String> termuxCommandEnvironment() {
        Map<String, String> environment = new HashMap<>();
        environment.put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
        environment.put("PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        environment.put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH);
        environment.put("TMPDIR", TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
        return environment;
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            return result.toString();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to calculate runtime checksum", error);
        }
    }

    private static final class AndroidAssetSource implements AssetSource {
        private final AssetManager assetManager;

        private AndroidAssetSource(AssetManager assetManager) { this.assetManager = assetManager; }

        @Override
        public byte[] read(String path) {
            try (InputStream input = assetManager.open(path);
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
                return output.toByteArray();
            } catch (Exception error) {
                throw new IllegalStateException("Unable to read runtime asset: " + path, error);
            }
        }
    }

    private static final class HomeRuntimeFiles implements RuntimeFiles {
        private final File root;

        private HomeRuntimeFiles(File root) { this.root = root; }

        @Override
        public byte[] read(String path) {
            File file = resolve(path);
            if (!file.isFile()) return null;
            try (FileInputStream input = new FileInputStream(file);
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
                return output.toByteArray();
            } catch (Exception error) {
                throw new IllegalStateException("Unable to read installed runtime file", error);
            }
        }

        @Override
        public void writeAtomic(String path, byte[] value) {
            File target = resolve(path);
            File parent = target.getParentFile();
            if (parent == null || !parent.isDirectory() && !parent.mkdirs()) {
                throw new IllegalStateException("Unable to create runtime directory");
            }
            File temporary = new File(parent, target.getName() + ".new");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(value);
                output.getFD().sync();
            } catch (Exception error) {
                throw new IllegalStateException("Unable to stage runtime file", error);
            }
            if (!temporary.renameTo(target)) {
                temporary.delete();
                throw new IllegalStateException("Unable to atomically install runtime file");
            }
        }

        @Override
        public void setExecutable(String path, boolean executable) {
            if (executable && !resolve(path).setExecutable(true, true)) {
                throw new IllegalStateException("Unable to mark runtime file executable");
            }
        }

        private File resolve(String path) {
            try {
                File resolved = new File(root, path).getCanonicalFile();
                String rootPath = root.getCanonicalPath() + File.separator;
                if (!resolved.getPath().startsWith(rootPath)) throw new IllegalArgumentException("Unsafe runtime path");
                return resolved;
            } catch (Exception error) {
                throw new IllegalStateException("Unable to resolve runtime path", error);
            }
        }
    }

    private static final class ProcessCommandRunner implements CommandRunner {
        private final File command;

        private ProcessCommandRunner(File command) { this.command = command; }

        @Override
        public boolean start() { return run("start") == 0; }
        @Override public int applyPort(int port) { return run("apply",Integer.toString(port)); }
        @Override
        public void stop() { run("stop"); }
        @Override
        public Status status() {
            if (!command.isFile()) return Status.NOT_PROVISIONED;
            return run("status") == 0 ? Status.RUNNING : Status.STOPPED;
        }

        private int run(String... args) {
            if (!command.isFile()) return 127;
            try {
                ProcessBuilder builder = new ProcessBuilder(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/timeout",
                    "-k", "3s", "20s", command.getAbsolutePath())
                    .directory(TermuxConstants.TERMUX_HOME_DIR)
                    .redirectErrorStream(true);
                builder.command().addAll(Arrays.asList(args));
                builder.environment().putAll(termuxCommandEnvironment());
                Process process = builder.start();
                try (InputStream input = process.getInputStream()) {
                    byte[] buffer = new byte[512];
                    while (input.read(buffer) >= 0) { /* Drain without logging secrets. */ }
                }
                return process.waitFor();
            } catch (Exception error) {
                return 1;
            }
        }
    }
}
