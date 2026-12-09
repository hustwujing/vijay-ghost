package com.termux.app.mobile.runtime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.termux.app.TermuxService;

public final class MobileRelayBootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        Intent service = new Intent(context, TermuxService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(service);
        else context.startService(service);
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                RuntimeProvisioner provisioner = new RuntimeProvisioner(context.getApplicationContext());
                provisioner.provision();
                provisioner.start();
            } catch (RuntimeException ignored) {
                // The status screen reports incomplete onboarding or provisioning errors.
            } finally {
                pending.finish();
            }
        }, "mobile-relay-boot").start();
    }
}
