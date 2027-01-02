/*
 * Copyright (C) 2026 Alexandru and the InnerDesk contributors.
 * Adapted for DeX Unified: foreground service keeping the virtual desktop
 * alive while the host Activity is in the background, with a persistent
 * notification and its explicit Stop action. The floating control bubble is
 * drawn by the accessibility overlay service. No log sharing.
 * Licensed under AGPL-3.0-or-later; see innerdesk/LICENSE-AGPL-3.0.
 */
package com.dexadvanced.innerdesk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

class HudService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIF_ID, notification())
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) {
            closeSession()
            return START_NOT_STICKY
        }
        if (intent == null && !InnerDeskSession.dexRunning) {
            // A sticky restart cannot resume a lost in-memory session safely.
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIF_ID, notification())
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!InnerDeskSession.dexRunning) {
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun closeSession() {
        InnerDeskSession.stop(this)
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "innerdesk:session")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.innerdesk_notif_title), NotificationManager.IMPORTANCE_LOW)
                .apply {
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    setShowBadge(false)
                },
        )
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(
            this,
            1,
            (packageManager.getLaunchIntentForPackage(packageName) ?: Intent()).putExtra(
                InnerDeskSession.OPEN_PAGE,
                true,
            ),
            flags,
        )
        val stop = PendingIntent.getService(
            this,
            3,
            Intent(this, HudService::class.java).setAction(ACTION_CLOSE),
            flags,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.innerdesk_notif_title))
            .setContentText(getString(R.string.innerdesk_notif_body))
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.innerdesk_notif_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val ACTION_CLOSE = "com.dexadvanced.innerdesk.CLOSE"
        private const val CHANNEL = "innerdesk_session_quiet"
        private const val NOTIF_ID = 41

        fun showSession(context: Context) {
            context.startForegroundService(Intent(context, HudService::class.java))
        }

        fun stopQuiet(context: Context) {
            try {
                context.stopService(Intent(context, HudService::class.java))
            } catch (_: Exception) {}
        }
    }
}
