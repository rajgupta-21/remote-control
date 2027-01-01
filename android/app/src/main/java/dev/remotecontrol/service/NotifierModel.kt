package dev.remotecontrol.service

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionState

sealed interface Note {
    val sessionId: String
    /** The oldest waiting approval, plus how many more are queued behind it. */
    data class Approval(override val sessionId: String, val title: String, val req: PermissionRequest, val more: Int = 0) : Note
    data class Finished(override val sessionId: String, val title: String, val added: Int, val removed: Int) : Note
    data class Failed(override val sessionId: String, val title: String, val message: String) : Note
    /** The agent asked a question with choices. */
    data class Asking(override val sessionId: String, val title: String, val question: String) : Note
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
        // Always show the oldest waiting approval (the one the dock shows first); re-post when it or the count changes.
        val head = n.pending.firstOrNull()
        val prevHead = p?.pending?.firstOrNull()
        if (head != null && (head.requestId != prevHead?.requestId || n.pending.size != p?.pending?.size)) {
            if (prefs.approval) out += Note.Approval(id, title, head, more = n.pending.size - 1)
        } else if (head == null && prevHead != null) {
            out += Note.Cancel(id)
        }
        // Questions use the same slot, after approvals.
        val q = n.questions.firstOrNull()
        val prevQ = p?.questions?.firstOrNull()
        if (head == null && q != null && q.requestId != prevQ?.requestId) {
            if (prefs.approval) out += Note.Asking(id, title, q.fields.firstOrNull()?.question ?: q.message)
        } else if (head == null && q == null && prevQ != null && prevHead == null) {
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

const val PREVIEW_NOTICE_GAP_MS = 30_000L

/** Pure: notification text for a failed preview request (5xx or network error), at most once per [PREVIEW_NOTICE_GAP_MS] per preview. */
fun previewErrorNotice(entry: dev.remotecontrol.model.NetSummary, port: Int, lastAt: Long?, now: Long): String? {
    val what = when {
        entry.error != null -> "failed: ${entry.error}"
        entry.status >= 500 -> "returned ${entry.status}"
        else -> return null
    }
    if (lastAt != null && now - lastAt < PREVIEW_NOTICE_GAP_MS) return null
    return "Preview :$port — ${entry.method} ${entry.url} $what"
}

/** What a notice notification says. */
data class NoticeText(val title: String, val text: String)

/** Pure: notification text for a daemon notice, or null for a topic this app version does not know. */
fun noticeText(e: dev.remotecontrol.model.Event.Notice): NoticeText? {
    val fallback = when (e.topic) {
        dev.remotecontrol.model.NoticeTopic.SCHEDULE_RUN -> "Scheduled task"
        dev.remotecontrol.model.NoticeTopic.BOARD_COMMENT -> "New comment"
        dev.remotecontrol.model.NoticeTopic.UPDATE_AVAILABLE -> "Update available"
        dev.remotecontrol.model.NoticeTopic.BROWSER -> "The browser needs you"
        else -> return null
    }
    return NoticeText(e.title.ifBlank { fallback }, e.text)
}
