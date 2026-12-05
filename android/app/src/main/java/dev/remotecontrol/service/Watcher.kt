package dev.remotecontrol.service

import android.content.Context
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.state.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Process-level observer: posts notifications on state changes and starts/stops [LiveService]. */
object Watcher {
    private var started = false
    private val ACTIVE = setOf(SessionState.working, SessionState.needs_you, SessionState.starting)

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        val notifier = Notifier(app).also { it.ensureChannels() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var prefs = NotifyPrefs()
        scope.launch { Store.prefs.notify.collect { prefs = it } }
        scope.launch {
            var prev: AppState? = null
            Store.state.collect { next ->
                prev?.let { p -> notificationFor(p, next, prefs).forEach(notifier::post) }
                prev = next
            }
        }
        scope.launch {
            val last = HashMap<String, Long>()
            Store.previewNet.collect { (pid, entry) ->
                if (!prefs.previewErrors) return@collect
                val port = Store.previewPorts[pid] ?: return@collect
                val now = System.currentTimeMillis()
                previewErrorNotice(entry, port, last[pid], now)?.let { last[pid] = now; notifier.previewError(pid, it) }
            }
        }
        scope.launch {
            Store.state.map { s -> s.sessions.values.count { it.summary.state in ACTIVE } }.distinctUntilChanged().collect { LiveService.update(app, it) }
        }
    }
}
