package com.mondeo.synclauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts VehicleTelemetryService automatically on head-unit boot and after OTA update
 * so background OBD2 monitoring and the CarPlay Performance HUD work immediately even
 * when Ossuret S6 boots straight into ZLink.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            VehicleTelemetryService.ensureStarted(context);
        }
    }
}
