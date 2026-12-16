package com.termux.app.mobile.runtime;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/** A deterministic pending backup survives process death between directory renames. */
public final class BootstrapInstallTransaction {
    private BootstrapInstallTransaction() { }

    public static void recover(File prefix) throws IOException {
        File pending = new File(prefix.getPath() + ".pending-repair");
        if (!pending.exists()) return;
        if (!prefix.exists()) {
            if (!pending.renameTo(prefix)) throw new IOException("Cannot restore interrupted runtime install");
        } else {
            archive(prefix, pending);
        }
    }

    public static void commit(File staging, File prefix) throws IOException {
        recover(prefix);
        File pending = new File(prefix.getPath() + ".pending-repair");
        if (prefix.exists() && !prefix.renameTo(pending))
            throw new IOException("Cannot preserve incomplete runtime");
        if (!staging.renameTo(prefix)) {
            recover(prefix);
            throw new IOException("Cannot promote staged runtime");
        }
        if (pending.exists()) archive(prefix, pending);
    }

    private static void archive(File prefix, File pending) throws IOException {
        File backup = new File(prefix.getPath() + ".before-repair-" + UUID.randomUUID());
        if (!pending.renameTo(backup)) throw new IOException("Cannot archive preserved runtime");
    }
}
