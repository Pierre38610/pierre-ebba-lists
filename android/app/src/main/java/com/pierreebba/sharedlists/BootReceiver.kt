package com.pierreebba.sharedlists

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // Schedule WorkManager + 5-min AlarmManager watchdog + safely attempt LivePushService
            PartnerSyncWorker.schedule(context)
            PushWatchdogReceiver.schedule(context, 15_000L)
            NoteWidgetProvider.refreshAsync(context)
            try {
                LivePushService.startIfAllowed(context)
            } catch (_: Exception) {
            }
        }
    }
}
