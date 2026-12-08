package dev.remotecontrol.service

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeepAliveCountTest {
    private fun state(vararg st: SessionState) = AppState(sessions = st.mapIndexed { i, s ->
        "s$i" to SessionUi(SessionSummary(id = "s$i", title = "t", cwd = "/p", project = "p", cli = "claude", askBefore = AskBefore.risky, state = s, createdAt = "", updatedAt = ""))
    }.toMap())

    @Test fun aReplayBurstBecomesOneDecision() = runTest {
        val states = MutableSharedFlow<AppState>(extraBufferCapacity = 64)
        val out = mutableListOf<Int>()
        val job = launch { keepAliveCount(states, settleMs = 1_500).toList(out) }
        runCurrent()
        // reconnect replay: working → idle → working → done → working, all at once
        listOf(SessionState.working, SessionState.idle, SessionState.working, SessionState.done, SessionState.working)
            .forEach { states.emit(state(it)) }
        advanceTimeBy(1_600)
        assertEquals(listOf(1), out)
        job.cancel()
    }

    @Test fun stableChangesStillGetThrough() = runTest {
        val states = MutableSharedFlow<AppState>(extraBufferCapacity = 64)
        val out = mutableListOf<Int>()
        val job = launch { keepAliveCount(states, settleMs = 1_500).toList(out) }
        runCurrent()
        states.emit(state(SessionState.working)); advanceTimeBy(2_000)
        states.emit(state(SessionState.idle)); advanceTimeBy(2_000)
        assertEquals(listOf(1, 0), out)
        job.cancel()
    }
}
