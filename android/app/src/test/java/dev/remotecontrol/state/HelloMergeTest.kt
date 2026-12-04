package dev.remotecontrol.state

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.HelloOk
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import org.junit.Assert.assertEquals
import org.junit.Test

class HelloMergeTest {
    private fun sum(st: SessionState, seq: Long, id: String = "s1") = SessionSummary(id, "t", "/p", "p", cli = "kiro", state = st, createdAt = "", updatedAt = "", lastSeq = seq)
    private val mac = Machine("m", "Mac")

    @Test fun staleSnapshotDoesNotOverwriteNewerLocalState() {
        val local = AppState(sessions = mapOf("s1" to SessionUi(sum(SessionState.done, 50), lastSeq = 50)))
        val merged = mergeHello(local, HelloOk(mac, listOf(sum(SessionState.working, 45))))
        assertEquals(SessionState.done, merged.sessions.getValue("s1").summary.state)
        assertEquals(45L, merged.sessions.getValue("s1").syncedSeq)
    }

    @Test fun newerSnapshotIsTaken() {
        val local = AppState(sessions = mapOf("s1" to SessionUi(sum(SessionState.working, 10), lastSeq = 10)))
        val merged = mergeHello(local, HelloOk(mac, listOf(sum(SessionState.done, 20))))
        assertEquals(SessionState.done, merged.sessions.getValue("s1").summary.state)
    }

    @Test fun unknownSessionsAreAddedAndMissingOnesEnded() {
        val local = AppState(sessions = mapOf("gone" to SessionUi(sum(SessionState.working, 5, "gone"), lastSeq = 5)))
        val merged = mergeHello(local, HelloOk(mac, listOf(sum(SessionState.idle, 7, "new"))))
        assertEquals(SessionState.ended, merged.sessions.getValue("gone").summary.state)
        assertEquals(0L, merged.sessions.getValue("new").lastSeq)
        assertEquals(7L, merged.sessions.getValue("new").syncedSeq)
        assertEquals("Mac", merged.machine!!.name)
    }
}
