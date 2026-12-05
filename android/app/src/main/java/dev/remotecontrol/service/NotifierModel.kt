package dev.remotecontrol.service

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionState

sealed interface Note {
    val sessionId: String
    data class Approval(override val sessionId: String, val title: String, val req: PermissionRequest) : Note
    data class Finished(override val sessionId: String, val title: String, val added: Int, val removed: Int) : Note
    data class Failed(override val sessionId: String, val title: String, val message: String) : Note
    data class Cancel(override val sessionId: String) : Note
}

private val ACTIVE = setOf(SessionState.working, SessionState.needs_you, SessionState.starting)

/** Pure: which notifications to post or cancel when state goes from [prev] to [next]. */
fun notificationFor(prev: AppState, next: AppState, prefs: NotifyPrefs): List<Note> {
    val out = ArrayList<Note>()
    for ((id, n) in next.sessions) {
        val p = prev.sessions[id]
        if (!n.caughtUp || (p != null && !p.caughtUp)) continue // replaying history: don't re-announce old events
        val title = n.summary.title
        val seen = p?.pending?.map { it.requestId }?.toSet() ?: emptySet()
        val newReq = n.pending.firstOrNull { it.requestId !in seen }
        if (newReq != null) {
            if (prefs.approval) out += Note.Approval(id, title, newReq)
        } else if (n.pending.isEmpty() && p?.pending?.isNotEmpty() == true) {
            out += Note.Cancel(id)
        }
        val was = p?.summary?.state
        val now = n.summary.state
        if (was != now && was in ACTIVE) {
            if (now == SessionState.done && prefs.done) out += Note.Finished(id, title, n.summary.added, n.summary.removed)
            if (now == SessionState.error && prefs.fail) out += Note.Failed(id, title, n.lastError ?: "The coding agent stopped unexpectedly.")
        }
    }
    return out
}
