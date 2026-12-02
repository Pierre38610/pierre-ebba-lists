package com.pierreebba.sharedlists

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class PushWatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        if (!AppPrefs.isLivePushEnabled(appCtx) || !NotificationHelper.hasPostPermission(appCtx)) {
            return
        }

        val pendingResult = goAsync()
        Thread({
            try {
                NoteFetcher.pollMissedNotifications(appCtx)
                if (NoteFetcher.refreshLatestNote(appCtx)) {
                    NoteWidgetProvider.updateAllWidgets(appCtx)
                }
                if (!LivePushService.isServiceRunning) {
                    LivePushService.startIfAllowed(appCtx)
                }
                PartnerSyncWorker.checkSundayQuizReminder(appCtx)
                PartnerSyncWorker.checkDailyWordReminder(appCtx)
            } catch (_: Exception) {
            } finally {
                schedule(appCtx, DEFAULT_INTERVAL_MS)
                try {
                    pendingResult.finish()
                } catch (_: Exception) {
                }
            }
        }, "pe-push-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    companion object {
        private const val REQ_CODE = 4401
        private const val DEFAULT_INTERVAL_MS = 5 * 60 * 1000L

        private fun buildPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context.applicationContext, PushWatchdogReceiver::class.java)
            return PendingIntent.getBroadcast(
                context.applicationContext,
                REQ_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun schedule(context: Context, delayMs: Long = DEFAULT_INTERVAL_MS) {
            val appCtx = context.applicationContext
            if (!AppPrefs.isLivePushEnabled(appCtx)) return
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val triggerAt = System.currentTimeMillis() + delayMs.coerceAtLeast(10_000L)
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, buildPendingIntent(appCtx))
            } catch (_: Exception) {
            }
        }

        fun cancel(context: Context) {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            try {
                am.cancel(buildPendingIntent(appCtx))
            } catch (_: Exception) {
            }
        }
    }
}
