package dev.remotecontrol.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import dev.remotecontrol.state.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Conn

/** Handles Deny / Allow / Always allow tapped on an approval notification, without opening the app. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val session = intent.getStringExtra(SESSION) ?: return
        val request = intent.getStringExtra(REQUEST) ?: return
        val option = intent.getStringExtra(OPTION) ?: return
        val nm = NotificationManagerCompat.from(ctx)
        val notificationId = intent.getIntExtra(NOTIFICATION, 0)
        val done = goAsync()
        Store.init(ctx)
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // The process may have just been started by this tap, or the socket may be reconnecting.
                withTimeout(Constants.ACTION_CONNECT_WAIT_MS) { Store.state.first { it.conn is Conn.Online } }
                Store.answer(session, request, option)
                // Only clear it when nothing else waits; otherwise the watcher re-posts it with the next request.
                if (Store.state.value.sessions[session]?.pending.isNullOrEmpty()) nm.cancel(notificationId)
            } catch (_: Exception) {
                Notifier(ctx).failedAnswer(session)
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val SESSION = "session"
        const val REQUEST = "request"
        const val OPTION = "option"
        const val NOTIFICATION = "notification"
    }
}
