package com.obdreader.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Keeps the adapter connection, live polling, recording and the Wi-Fi bridge running while the
 * screen is off or another app is in front. Shows an ongoing notification with live figures.
 *
 * It holds no OBD logic itself: the work happens in ObdController / Session.worker. This service
 * only keeps the process in the foreground and the CPU awake (partial wake lock).
 * Started by ObdController when a real adapter connects; stopped when it disconnects.
 */
class ObdService : Service() {

    companion object {
        private const val CHANNEL = "obd_connection"
        private const val NOTIF_ID = 1
        // Two channels, because a channel's importance can't be changed once it exists on a phone:
        // urgent ones (overheating, check-engine light, stored code) pop up with sound; warnings
        // (pending code, battery) only sound and sit in the shade.
        private const val ALERT_CHANNEL_URGENT = "driving_alerts"
        private const val ALERT_CHANNEL_WARNING = "driving_warnings"
        /** One notification per alert kind, so a repeat replaces the old one instead of stacking. */
        private const val ALERT_ID_BASE = 100
        /** Below this the trip distance is left out of the notification (it reads "0.0"). */
        private const val MIN_DISTANCE_KM = 0.1

        /**
         * True if driving alerts can show as phone notifications: the app's notifications are on, and
         * neither alert channel was switched off on its own (a channel exists only after its first alert).
         */
        fun alertsCanShow(ctx: Context): Boolean {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.areNotificationsEnabled()) return false
            return listOf(ALERT_CHANNEL_URGENT, ALERT_CHANNEL_WARNING)
                .none { nm.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE }
        }

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, ObdService::class.java))
            } catch (e: Exception) {
                // e.g. Android 12+ refuses to start foreground services from the background
                Session.log("Background service not started: ${e.message}")
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, ObdService::class.java))
        }

        /**
         * Heads-up notification for a driving alert (works with the screen off, and in the demo).
         * Needs the notification permission on Android 13+; without it the alert is only in the app.
         */
        fun showAlert(ctx: Context, alert: Alert) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val channel = if (alert.critical) {
                NotificationChannel(ALERT_CHANNEL_URGENT, "Urgent driving alerts", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Overheating, check-engine light, new stored fault codes" }
            } else {
                NotificationChannel(ALERT_CHANNEL_WARNING, "Driving warnings", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "12V battery charging problems, new pending fault codes" }
            }
            nm.createNotificationChannel(channel)
            if (!nm.areNotificationsEnabled()) {
                Session.log("Alert not shown as a notification: notifications are off for this app")
                return
            }
            val n = Notification.Builder(ctx, channel.id)
                .setSmallIcon(R.drawable.ic_warning)
                .setColor(ctx.getColor(if (alert.critical) R.color.red else R.color.amber))
                .setContentTitle(alert.title)
                .setContentText(alert.message.lineSequence().first())
                .setStyle(Notification.BigTextStyle().bigText(alert.message))
                .setWhen(alert.raisedAtMs).setShowWhen(true)
                .setContentIntent(openApp(ctx))
                .setAutoCancel(true)
                .build()
            nm.notify(ALERT_ID_BASE + alert.kind.ordinal, n)
        }

        fun cancelAlert(ctx: Context, kind: AlertKind) {
            ctx.getSystemService(NotificationManager::class.java)?.cancel(ALERT_ID_BASE + kind.ordinal)
        }

        private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 0,
            ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            } ?: Intent(), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private val main = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private val refresh = object : Runnable {
        override fun run() {
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, build())
            main.postDelayed(this, 5_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(NotificationChannel(CHANNEL, "Adapter connection",
            NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while the app is connected to the car" })
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ObdReader:connection")
            ?.apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) } // safety cap: 6 h
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, build())
            }
        } catch (e: Exception) {
            Session.log("Could not keep running in background: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, 5_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(refresh)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun build(): Notification {
        val rpm = History.latest(Pids.RPM)
        val speed = History.latest(Pids.SPEED)
        val trip = Trip.snapshot()
        val parts = mutableListOf<String>()
        if (rpm != null) parts += "${Units.number(rpm)} rpm"
        if (speed != null) parts += Units.speed(speed).text
        if (trip.distanceKm >= MIN_DISTANCE_KM) parts += Units.distance(trip.distanceKm).text
        if (Recorder.isRecording) parts += "● recording"
        if (Session.bridgeBusy) parts += "laptop connected"
        val text = parts.joinToString("  ·  ").ifEmpty { "Connected" }

        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_engine)
            .setContentTitle("mobilemek · ${Session.link?.elmVersion ?: "connected"}")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(this))
            .build()
    }
}
