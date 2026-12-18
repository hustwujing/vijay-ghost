package com.termux.app.mobile.desktop.log;

import android.content.Context;
import java.io.IOException;

/** Synchronous fault injection for the host test. */
public final class FailingWriter {
    public static DesktopLogStore store(Context context) {
        return new DesktopLogStore(context, System::currentTimeMillis, () -> 1L,
            (file, bytes) -> { throw new IOException("ENOSPC"); }, Runnable::run, (task, period) -> () -> {});
    }
}
