package com.pierreebba.sharedlists

import android.content.Context
import android.os.PowerManager
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object PartnerStreamManager {

    @Volatile
    private var running = false

    @Volatile
    private var currentTopic: String? = null

    @Volatile
    private var activeConn: HttpURLConnection? = null

    @Volatile
    private var reconnectRequested = false

    private var workerThread: Thread? = null

    fun isRunning(): Boolean = running && workerThread?.isAlive == true

    @Synchronized
    fun startIfAllowed(context: Context) {
        val appCtx = context.applicationContext
        if (!AppPrefs.isLivePushEnabled(appCtx) || !NotificationHelper.hasPostPermission(appCtx)) {
            stop()
            return
        }
        val targetTopic = AppPrefs.getMyNotifTopic(appCtx)
        if (running && currentTopic == targetTopic && workerThread?.isAlive == true) {
            return
        }
        stop()
        running = true
        currentTopic = targetTopic
        workerThread = Thread({ streamLoop(appCtx, targetTopic) }, "pe-live-ntfy").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun restartIfAllowed(context: Context) {
        stop()
        startIfAllowed(context)
    }

    fun triggerImmediateReconnect(context: Context) {
        val appCtx = context.applicationContext
        if (!AppPrefs.isLivePushEnabled(appCtx) || !NotificationHelper.hasPostPermission(appCtx)) {
            return
        }
        if (!isRunning()) {
            startIfAllowed(appCtx)
            return
        }
        reconnectRequested = true
        try { activeConn?.disconnect() } catch (_: Exception) {}
        workerThread?.interrupt()
    }

    @Synchronized
    fun stop() {
        running = false
        currentTopic = null
        reconnectRequested = false
        try { activeConn?.disconnect() } catch (_: Exception) {}
        activeConn = null
        workerThread?.interrupt()
        workerThread = null
    }

    private fun streamLoop(appCtx: Context, myTopic: String) {
        var backoffMs = 1500L
        while (running && currentTopic == myTopic) {
            var conn: HttpURLConnection? = null
            reconnectRequested = false
            try {
                if (AppPrefs.isLivePushEnabled(appCtx)) {
                    NoteFetcher.pollMissedNotifications(appCtx)
                }
                if (NoteFetcher.refreshLatestNote(appCtx)) {
                    NoteWidgetProvider.updateAllWidgets(appCtx)
                }

                if (!running || currentTopic != myTopic) break

                val lastTime = AppPrefs.getLastNtfyEventTime(appCtx)
                val sinceParam = if (lastTime > 0L) (lastTime - 5L).coerceAtLeast(0L).toString() else "12h"
                val streamUrl = "https://ntfy.sh/$myTopic,${AppPrefs.NTFY_WIDGET_TOPIC}/json?since=$sinceParam"
                conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    // ntfy.sh sends keepalive events every ~45-60s; 75s readTimeout detects dead/zombie sockets promptly
                    readTimeout = 75000
                    requestMethod = "GET"
                }
                activeConn = conn

                if (conn.responseCode in 200..299) {
                    backoffMs = 1500L
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                        while (running && currentTopic == myTopic) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isEmpty()) continue
                            handleStreamLine(appCtx, trimmed, myTopic)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
                if (activeConn === conn) {
                    activeConn = null
                }
            }

            if (!running || currentTopic != myTopic) break
            if (reconnectRequested) {
                backoffMs = 1500L
                continue
            }
            try {
                Thread.sleep(backoffMs)
            } catch (_: InterruptedException) {
                if (!running || currentTopic != myTopic) break
                backoffMs = 1500L
                continue
            }
            backoffMs = (backoffMs * 2).coerceAtMost(15000L)
        }
    }

    private fun handleStreamLine(context: Context, line: String, myNotifTopic: String) {
        try {
            val evt = JSONObject(line)
            if (evt.optString("event") != "message") return
            val topic = evt.optString("topic")
            if (topic == myNotifTopic) {
                if (!AppPrefs.isLivePushEnabled(context)) return
                val evtTime = evt.optLong("time", 0L)
                if (evtTime > 0L) {
                    AppPrefs.updateLastNtfyEventTime(context, evtTime)
                }
                val id = evt.optString("id")
                val title = evt.optString("title", "Pierre & Ebba")
                val msg = evt.optString("message", "")
                val tab = NoteFetcher.extractTabFromClickUrl(evt.optString("click"))
                if (msg.isNotBlank()) {
                    var wakeLock: PowerManager.WakeLock? = null
                    try {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PierreEbba:LiveStreamMsg")
                        wakeLock?.acquire(10_000L)
                        NotificationHelper.showPartnerNotification(
                            context = context,
                            notifId = id,
                            title = title,
                            body = msg,
                            tab = tab,
                            deduplicate = true
                        )
                    } finally {
                        try {
                            if (wakeLock?.isHeld == true) wakeLock.release()
                        } catch (_: Exception) {
                        }
                    }
                }
            } else if (topic == AppPrefs.NTFY_WIDGET_TOPIC) {
                if (NoteFetcher.applyWidgetSnapshotJson(context, evt.optString("message"))) {
                    NoteWidgetProvider.updateAllWidgets(context)
                }
            }
        } catch (_: Exception) {
        }
    }
}
