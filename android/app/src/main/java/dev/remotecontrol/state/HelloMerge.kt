package dev.remotecontrol.state

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.HelloOk
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionUi

/**
 * Pure: folds a hello snapshot into local state. A snapshot older than what we already reduced (it can arrive after
 * replayed or live events) never overwrites newer state; it only records where replay will catch up to.
 */
fun mergeHello(s: AppState, h: HelloOk): AppState {
    val known = h.sessions.associateBy { it.id }
    val merged = s.sessions.mapValues { (id, ui) ->
        val snap = known[id] ?: return@mapValues ui.copy(summary = ui.summary.copy(state = SessionState.ended), pending = emptyList(), questions = emptyList(), queued = 0) // daemon restarted
        if (ui.lastSeq >= snap.lastSeq) ui.copy(syncedSeq = snap.lastSeq)
        else ui.copy(summary = snap, pending = snap.allPending, questions = snap.questions, queued = snap.queued, syncedSeq = snap.lastSeq)
    } + h.sessions.filter { it.id !in s.sessions }.associate { it.id to SessionUi(it, pending = it.allPending, questions = it.questions, queued = it.queued, syncedSeq = it.lastSeq) }
    return s.copy(machine = h.machine, sessions = merged)
}
