package dev.remotecontrol.service

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.PermOption
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifierQueueTest {
    private val req = PermissionRequest("r1", "t", "npm test", "execute", "npm test", listOf(PermOption("a", "Allow", "allow_once")))
    private val all = NotifyPrefs(approval = true, done = true, fail = true)
    private fun st(state: SessionState) = AppState(
        sessions = mapOf("s1" to SessionUi(SessionSummary("s1", "Fix bug", "/p", "p", cli = "kiro", state = state, createdAt = "", updatedAt = ""))),
    )
    private val req2 = PermissionRequest("r2", "t2", "rm -rf build", "execute", "rm -rf build", listOf(PermOption("a", "Allow", "allow_once")))
    private fun st2(vararg p: PermissionRequest) = AppState(
        sessions = mapOf("s1" to SessionUi(SessionSummary("s1", "Fix bug", "/p", "p", cli = "kiro", state = SessionState.needs_you, createdAt = "", updatedAt = ""), pending = p.toList())),
    )

    @Test fun twoAtOnceShowsTheOldestWithACount() {
        val n = notificationFor(st(SessionState.working), st2(req, req2), all)
        assertEquals(listOf(Note.Approval("s1", "Fix bug", req, more = 1)), n)
    }

    @Test fun answeringTheFirstAnnouncesTheSecond() {
        val n = notificationFor(st2(req, req2), st2(req2), all)
        assertEquals(listOf(Note.Approval("s1", "Fix bug", req2, more = 0)), n)
    }

    @Test fun aSecondArrivingUpdatesTheCountButKeepsTheOldest() {
        val n = notificationFor(st2(req), st2(req, req2), all)
        assertEquals(listOf(Note.Approval("s1", "Fix bug", req, more = 1)), n)
    }
}
