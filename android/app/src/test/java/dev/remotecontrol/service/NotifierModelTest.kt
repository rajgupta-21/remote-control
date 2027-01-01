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

class NotifierModelTest {
    private val req = PermissionRequest("r1", "t", "npm test", "execute", "npm test", listOf(PermOption("a", "Allow", "allow_once")))
    private fun st(state: SessionState, pending: PermissionRequest? = null, error: String? = null) = AppState(
        sessions = mapOf("s1" to SessionUi(SessionSummary("s1", "Fix bug", "/p", "p", cli = "kiro", state = state, createdAt = "", updatedAt = "", added = 4, removed = 1), pending = listOfNotNull(pending), lastError = error)),
    )
    private val all = NotifyPrefs(approval = true, done = true, fail = true)

    @Test fun newQuestionNotifiesWithItsText() {
        val q = dev.remotecontrol.model.Question("r9", "Which database?", listOf(dev.remotecontrol.model.QField("q0", "Which database should the cache use?")))
        val before = st(SessionState.working)
        val after = before.copy(sessions = before.sessions.mapValues { it.value.copy(questions = listOf(q), summary = it.value.summary.copy(state = SessionState.needs_you)) })
        assertEquals(listOf(Note.Asking("s1", "Fix bug", "Which database should the cache use?")), notificationFor(before, after, all))
        assertEquals(listOf(Note.Cancel("s1")), notificationFor(after, before, all))
    }

    @Test fun newPendingNotifiesApproval() {
        val n = notificationFor(st(SessionState.working), st(SessionState.needs_you, req), all)
        assertEquals(listOf(Note.Approval("s1", "Fix bug", req)), n)
    }

    @Test fun clearedPendingCancels() {
        assertEquals(listOf(Note.Cancel("s1")), notificationFor(st(SessionState.needs_you, req), st(SessionState.working), all))
    }

    @Test fun workingToDoneNotifiesFinishedOnlyWhenEnabled() {
        assertEquals(listOf(Note.Finished("s1", "Fix bug", 4, 1)), notificationFor(st(SessionState.working), st(SessionState.done), all))
        assertTrue(notificationFor(st(SessionState.working), st(SessionState.done), all.copy(done = false)).isEmpty())
    }

    @Test fun errorNotifiesOnlyWhenEnabled() {
        assertEquals(listOf(Note.Failed("s1", "Fix bug", "boom")), notificationFor(st(SessionState.working), st(SessionState.error, error = "boom"), all))
        assertTrue(notificationFor(st(SessionState.working), st(SessionState.error, error = "boom"), all.copy(fail = false)).isEmpty())
    }

    @Test fun identicalStateProducesNothing() {
        val s = st(SessionState.needs_you, req)
        assertTrue(notificationFor(s, s, all).isEmpty())
    }

    @Test fun approvalDisabledStillCancelsButDoesNotPost() {
        assertTrue(notificationFor(st(SessionState.working), st(SessionState.needs_you, req), all.copy(approval = false)).isEmpty())
    }
}

class NotifierReplayTest {
    private fun ui(state: SessionState, lastSeq: Long, synced: Long) = AppState(
        sessions = mapOf("s1" to SessionUi(SessionSummary("s1", "Old task", "/p", "p", cli = "kiro", state = state, createdAt = "", updatedAt = ""), lastSeq = lastSeq, syncedSeq = synced)),
    )

    @Test fun replayingHistoryAfterColdStartPostsNothing() {
        val n = notificationFor(ui(SessionState.working, 10, 42), ui(SessionState.done, 11, 42), NotifyPrefs(true, true, true))
        assertTrue(n.isEmpty())
    }

    @Test fun liveEventsAfterCatchUpStillNotify() {
        val n = notificationFor(ui(SessionState.working, 42, 42), ui(SessionState.done, 43, 42), NotifyPrefs(true, true, true))
        assertEquals(1, n.size)
    }

    @Test fun knownNoticeTopicsBecomeNotificationText() {
        val e = dev.remotecontrol.model.Event.Notice("board_comment", "Login screen", "Ana: make the button bigger", "b1")
        assertEquals(NoticeText("Login screen", "Ana: make the button bigger"), noticeText(e))
        assertEquals(NoticeText("Update available", ""), noticeText(dev.remotecontrol.model.Event.Notice("update_available")))
    }

    @Test fun unknownNoticeTopicFromANewerDaemonIsIgnored() {
        assertEquals(null, noticeText(dev.remotecontrol.model.Event.Notice("something_new", "t", "x")))
    }

    @Test fun aBrowserThatNeedsThePersonSaysSo() {
        assertEquals(NoticeText("Book tickets", "Log in, please"), noticeText(dev.remotecontrol.model.Event.Notice("browser", "Book tickets", "Log in, please", "s1")))
        assertEquals("The browser needs you", noticeText(dev.remotecontrol.model.Event.Notice("browser"))!!.title)
    }
}
