package dev.remotecontrol.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.remotecontrol.constants.Constants

/**
 * Keeps the process (and so the WebSocket) alive while any session is working or waiting for you.
 * Stops itself as soon as nothing is active, so there is no idle battery cost.
 */
class LiveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val count = intent?.getIntExtra(COUNT, 1) ?: 1
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            // Every startForegroundService() is a promise to call startForeground() — keep it even when asked to stop.
            ServiceCompat.startForeground(this, Constants.NOTIFY_ID_LIVE, Notifier(this).live(count.coerceAtLeast(1)), type)
        } catch (e: Exception) {
            // Android 12+ can refuse (app in background, or Android 15's daily dataSync budget used up). Without the
            // foreground promise the system would kill the app, so give up quietly instead.
            dev.remotecontrol.data.CrashLog.record(e, "keep-alive service refused")
            stopSelf()
            return START_NOT_STICKY
        }
        if (count <= 0) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        requested = false
        super.onDestroy()
    }

    /** Android 15 gives dataSync services a daily time budget; stop promptly when it runs out instead of crashing. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    companion object {
        private const val COUNT = "count"
        /** True from our first startForegroundService() until the service is destroyed. */
        @Volatile private var requested = false

        internal fun resetForTest() { requested = false }

        /**
         * Start, update or stop the keep-alive service. Stopping is sent to the service as count 0 rather than
         * stopService(): stopService() before the service has called startForeground() makes Android kill the app
         * (ForegroundServiceDidNotStartInTimeException) — which a reconnect's burst of replayed states used to do.
         */
        fun update(ctx: Context, active: Int) {
            if (active <= 0 && !requested) return
            val i = Intent(ctx, LiveService::class.java).putExtra(COUNT, active.coerceAtLeast(0))
            runCatching { ContextCompat.startForegroundService(ctx, i) }.onSuccess { requested = true }
        }
    }
}
