package dev.offlineengine.spike

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/**
 * Foreground service that owns the running [Session], so tests keep going with the screen
 * locked. Types: connectedDevice, plus microphone when headset load is on (Android 14+
 * requires the microphone type for capture in the background).
 */
class SpikeService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSession()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val config = pendingConfig ?: return START_NOT_STICKY
        pendingConfig = null
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (config.headsetLoad && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        startForeground(NOTIFICATION_ID, notification(config), types)
        stopSession() // a previous run, if any (also releases its wake lock)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "oe-spike:session")
            .apply { acquire(6 * 60 * 60 * 1000L) }
        val session = Session(applicationContext, config, onFinished = { stop(applicationContext) })
        current = session
        try {
            session.start()
        } catch (e: Exception) {
            session.event("error", "start failed: ${e.message}")
            lastError = e.message ?: e.javaClass.simpleName
        }
        return START_NOT_STICKY
    }

    private fun notification(config: SpikeConfig): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Spike session", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("OE spike running")
            .setContentText("${config.transport} ${config.role} — ${config.label}")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun stopSession() {
        current?.let { s ->
            s.stop()
            lastResult = s.result
        }
        current = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        stopSession()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "session"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "stop"

        // Holds only the application context, so this is not an Activity leak.
        @Volatile var current: Session? = null
            private set
        @Volatile var lastError: String? = null
        /** Verdict of the last finished quick test or range test (kept after the session stops). */
        @Volatile var lastResult: String? = null
        @Volatile private var pendingConfig: SpikeConfig? = null

        fun start(context: Context, config: SpikeConfig) {
            lastError = null
            lastResult = null
            pendingConfig = config
            context.startForegroundService(Intent(context, SpikeService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SpikeService::class.java).setAction(ACTION_STOP))
        }
    }
}
