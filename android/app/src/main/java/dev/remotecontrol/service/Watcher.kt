package dev.remotecontrol.service

import android.content.Context
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.state.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Process-level observer: posts notifications on state changes and starts/stops [LiveService]. */
object Watcher {
    private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        val notifier = Notifier(app).also { it.ensureChannels() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + dev.remotecontrol.data.CrashLog.handler)
        var prefs = NotifyPrefs()
        scope.launch { Store.prefs.notify.collect { prefs = it } }
        scope.launch {
            var prev: AppState? = null
            Store.state.collect { next ->
                prev?.let { p -> notificationFor(p, next, prefs).forEach { n -> dev.remotecontrol.data.CrashLog.guard("notify") { notifier.post(n) } } }
                prev = next
            }
        }
        scope.launch {
            val last = HashMap<String, Long>()
            Store.previewNet.collect { (pid, entry) ->
                if (!prefs.previewErrors) return@collect
                val port = Store.previewPorts[pid] ?: return@collect
                val now = System.currentTimeMillis()
                previewErrorNotice(entry, port, last[pid], now)?.let { last[pid] = now; dev.remotecontrol.data.CrashLog.guard("preview notice") { notifier.previewError(pid, it) } }
            }
        }
        scope.launch {
            Store.notices.collect { e -> noticeText(e)?.let { t -> dev.remotecontrol.data.CrashLog.guard("notice") { notifier.notice(e.topic, e.ref, t) } } }
        }
        scope.launch {
            keepAliveCount(Store.state).collect { n -> dev.remotecontrol.data.CrashLog.guard("keep-alive") { LiveService.update(app, n) } }
        }
    }
}

/**
 * Active-session count for the keep-alive service, settled: it only changes after staying the same for [settleMs].
 * On reconnect the daemon replays every missed state change at once (working → idle → working …); without settling,
 * each flip started and stopped the foreground service within milliseconds.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
internal fun keepAliveCount(states: kotlinx.coroutines.flow.Flow<AppState>, settleMs: Long = 1_500): kotlinx.coroutines.flow.Flow<Int> =
    states.map { s -> s.sessions.values.count { it.summary.state in KEEP_ALIVE } }.distinctUntilChanged().debounce(settleMs).distinctUntilChanged()

private val KEEP_ALIVE = setOf(SessionState.working, SessionState.needs_you, SessionState.starting)
