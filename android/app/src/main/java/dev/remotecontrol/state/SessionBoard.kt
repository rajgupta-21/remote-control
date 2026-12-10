package dev.remotecontrol.state

import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary

// The Sessions tab's board view: which column each session sits in. Pure, so it is tested without a screen.

/** The board's columns, left to right. */
enum class BoardColumn(val label: String) {
    /** The agent is busy (working or starting). */
    Working("Working"),
    /** Waiting for an approval or an answer. */
    NeedsYou("Needs you"),
    /** Stopped with changes to look at (files changed, or it has its own worktree). */
    Review("Review"),
    /** Ended, or stopped without changes. */
    Finished("Finished"),
}

/**
 * Working ← working/starting; Needs you ← needs_you; Ended → Finished. A stopped session (done, idle, or error)
 * goes to Review when it changed files or has a worktree (a branch to merge), else to Finished.
 */
fun boardColumn(s: SessionSummary): BoardColumn = when (s.state) {
    SessionState.working, SessionState.starting -> BoardColumn.Working
    SessionState.needs_you -> BoardColumn.NeedsYou
    SessionState.ended -> BoardColumn.Finished
    SessionState.done, SessionState.idle, SessionState.error ->
        if (s.filesChanged > 0 || s.added + s.removed > 0 || s.worktree != null) BoardColumn.Review else BoardColumn.Finished
}

/** Every column (empty ones too, in order), each newest first. */
fun boardColumns(sessions: Collection<SessionSummary>): Map<BoardColumn, List<SessionSummary>> {
    val by = sessions.groupBy(::boardColumn)
    return BoardColumn.entries.associateWith { c -> by[c].orEmpty().sortedByDescending { it.updatedAt } }
}
