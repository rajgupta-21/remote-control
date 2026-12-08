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
            ServiceCompat.startForeground(this, Constants.NOTIFY_ID_LIVE, Notifier(this).live(count), type)
        } catch (e: Exception) {
            // Android 12+ can refuse (app in background, or Android 15's daily dataSync budget used up). Without the
            // foreground promise the system would kill the app, so give up quietly instead.
            dev.remotecontrol.data.CrashLog.record(e, "keep-alive service refused")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 gives dataSync services a daily time budget; stop promptly when it runs out instead of crashing. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    companion object {
        private const val COUNT = "count"
        fun update(ctx: Context, active: Int) {
            val i = Intent(ctx, LiveService::class.java).putExtra(COUNT, active)
            if (active > 0) runCatching { ContextCompat.startForegroundService(ctx, i) }
            else ctx.stopService(i)
        }
    }
}
