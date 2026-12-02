package com.pierreebba.sharedlists

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

class LivePushService : Service() {

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationHelper.buildLiveSyncNotification(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.LIVE_SYNC_NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
                )
            } else {
                startForeground(NotificationHelper.LIVE_SYNC_NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!AppPrefs.isLivePushEnabled(this) || !NotificationHelper.hasPostPermission(this)) {
            isServiceRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        isServiceRunning = true
        PartnerStreamManager.startIfAllowed(applicationContext)
        PushWatchdogReceiver.schedule(applicationContext)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (AppPrefs.isLivePushEnabled(this) && NotificationHelper.hasPostPermission(this)) {
            PushWatchdogReceiver.schedule(applicationContext, 30_000L)
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        unregisterNetworkCallback()
        if (AppPrefs.isLivePushEnabled(this) && NotificationHelper.hasPostPermission(this)) {
            PushWatchdogReceiver.schedule(applicationContext, 30_000L)
        }
        super.onDestroy()
    }

    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    PartnerStreamManager.triggerImmediateReconnect(applicationContext)
                }
            }
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        var isServiceRunning: Boolean = false
            private set

        fun startIfAllowed(context: Context) {
            val appCtx = context.applicationContext
            if (!AppPrefs.isLivePushEnabled(appCtx) || !NotificationHelper.hasPostPermission(appCtx)) {
                stop(appCtx)
                return
            }
            PushWatchdogReceiver.schedule(appCtx)
            try {
                val intent = Intent(appCtx, LivePushService::class.java)
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (_: Exception) {
                // Fallback on Android 12-15 if background FGS launch is restricted
                PartnerStreamManager.startIfAllowed(appCtx)
            }
        }

        fun restartIfAllowed(context: Context) {
            val appCtx = context.applicationContext
            PartnerStreamManager.restartIfAllowed(appCtx)
            startIfAllowed(appCtx)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            PartnerStreamManager.stop()
            PushWatchdogReceiver.cancel(appCtx)
            try {
                appCtx.stopService(Intent(appCtx, LivePushService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
