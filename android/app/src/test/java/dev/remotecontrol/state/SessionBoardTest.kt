package dev.remotecontrol.state

import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.WorktreeInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionBoardTest {
    private fun s(id: String, st: SessionState, files: Int = 0, wt: Boolean = false, at: String = "2026-12-10T10:00:00Z") = SessionSummary(
        id, "t-$id", "/p/x", "x", cli = "claude", state = st, createdAt = at, updatedAt = at, filesChanged = files,
        worktree = if (wt) WorktreeInfo(path = "/w/$id", cwd = "/w/$id", branch = "rc/$id", base = "main", repo = "/p/x") else null,
    )

    @Test fun busySessionsAreWorking() {
        assertEquals(BoardColumn.Working, boardColumn(s("a", SessionState.working)))
        assertEquals(BoardColumn.Working, boardColumn(s("a", SessionState.starting)))
    }

    @Test fun waitingSessionsNeedYou() = assertEquals(BoardColumn.NeedsYou, boardColumn(s("a", SessionState.needs_you, files = 3)))

    @Test fun stoppedWithChangesOrAWorktreeIsReview() {
        assertEquals(BoardColumn.Review, boardColumn(s("a", SessionState.done, files = 2)))
        assertEquals(BoardColumn.Review, boardColumn(s("a", SessionState.idle, files = 1)))
        assertEquals(BoardColumn.Review, boardColumn(s("a", SessionState.idle, wt = true)))
        assertEquals(BoardColumn.Review, boardColumn(s("a", SessionState.error, files = 1)))
    }

    @Test fun endedOrStoppedWithoutChangesIsFinished() {
        assertEquals(BoardColumn.Finished, boardColumn(s("a", SessionState.ended, files = 5, wt = true)))
        assertEquals(BoardColumn.Finished, boardColumn(s("a", SessionState.idle)))
        assertEquals(BoardColumn.Finished, boardColumn(s("a", SessionState.done)))
    }

    @Test fun columnsKeepTheirOrderAndSortNewestFirst() {
        val cols = boardColumns(listOf(
            s("old", SessionState.working, at = "2026-12-10T09:00:00Z"),
            s("new", SessionState.working, at = "2026-12-10T11:00:00Z"),
            s("ask", SessionState.needs_you),
        ))
        assertEquals(BoardColumn.entries.toList(), cols.keys.toList())
        assertEquals(listOf("new", "old"), cols.getValue(BoardColumn.Working).map { it.id })
        assertEquals(listOf("ask"), cols.getValue(BoardColumn.NeedsYou).map { it.id })
        assertEquals(emptyList<SessionSummary>(), cols.getValue(BoardColumn.Review))
    }
}
