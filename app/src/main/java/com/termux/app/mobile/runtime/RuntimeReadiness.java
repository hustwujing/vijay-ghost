package com.termux.app.mobile.runtime;

import com.termux.shared.termux.TermuxConstants;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Files created by account setup alone do not establish a usable runtime. */
public final class RuntimeReadiness {
    private static final String MARKER = "etc/vijay-ghost-initialized-v1";
    private static final String ATTEMPT = "etc/vijay-ghost-initializing-v1";
    private RuntimeReadiness() { }

    public static boolean isReady() { return isReady(TermuxConstants.TERMUX_PREFIX_DIR); }

    public static boolean hasExecutables(File prefix) {
        for (String tool : new String[]{"bash", "sh", "ssh", "sshd", "ssh-keygen", "expect", "python3", "tmux", "autossh", "timeout"}) {
            File file = new File(prefix, "bin/" + tool);
            if (!file.isFile() || !file.canExecute()) return false;
        }
        return true;
    }

    public static boolean isReady(File prefix) {
        return new File(prefix, MARKER).isFile() && hasExecutables(prefix);
    }

    static void markReady(File prefix) throws IOException {
        writeMarker(prefix, MARKER);
        new File(prefix, ATTEMPT).delete();
    }

    static boolean hasIncompleteInitialization(File prefix) {
        return new File(prefix, ATTEMPT).isFile() && !new File(prefix, MARKER).isFile();
    }

    static void beginInitialization(File prefix) throws IOException {
        writeMarker(prefix, ATTEMPT);
    }

    private static void writeMarker(File prefix, String name) throws IOException {
        File marker = new File(prefix, name);
        if (!marker.getParentFile().isDirectory() && !marker.getParentFile().mkdirs())
            throw new IOException("Cannot create runtime initialization marker directory");
        File staged = new File(marker.getPath() + ".new");
        try (FileOutputStream output = new FileOutputStream(staged)) {
            output.write('1');
            output.getFD().sync();
        }
        if (!staged.renameTo(marker)) throw new IOException("Cannot save runtime initialization marker");
    }
}
