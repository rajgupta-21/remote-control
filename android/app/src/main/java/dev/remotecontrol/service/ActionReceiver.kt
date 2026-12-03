package dev.remotecontrol.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import dev.remotecontrol.state.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Handles Deny / Allow / Always allow tapped on an approval notification, without opening the app. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val session = intent.getStringExtra(SESSION) ?: return
        val request = intent.getStringExtra(REQUEST) ?: return
        val option = intent.getStringExtra(OPTION) ?: return
        NotificationManagerCompat.from(ctx).cancel(intent.getIntExtra(NOTIFICATION, 0))
        val done = goAsync()
        Store.init(ctx)
        CoroutineScope(Dispatchers.Default).launch {
            try { Store.answer(session, request, option) } catch (_: Exception) { Store.errors.value = "Couldn't send your answer — open the app to retry" } finally { done.finish() }
        }
    }

    companion object {
        const val SESSION = "session"
        const val REQUEST = "request"
        const val OPTION = "option"
        const val NOTIFICATION = "notification"
    }
}
