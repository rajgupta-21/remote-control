package dev.remotecontrol.state

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.EventFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRunTest {
    private fun p(step: String, ok: Boolean? = null, message: String? = null, to: String? = null) = Event.UpdateProgress(step, ok, message, to)
    private fun run(vararg steps: Event.UpdateProgress): UpdateRun = steps.fold(null as UpdateRun?) { r, e -> r.withProgress(e, 1_000) }!!

    @Test fun stepsInProgressShowDoneAndActive() {
        val st = updateStage(run(p("fetch"), p("pull"), p("typecheck"))) as UpdateStage.Running
        assertEquals(listOf("fetch" to StepStatus.Done, "pull" to StepStatus.Done, "typecheck" to StepStatus.Active), st.rows.map { it.step to it.status })
        assertEquals("Checking the new code", st.rows.last().label)
    }

    @Test fun failureRollsBackAndKeepsTheReason() {
        val st = updateStage(run(p("fetch"), p("pull"), p("typecheck"), p("rollback"), p("rollback", ok = true), p("done", ok = false, message = "typecheck failed: bad.ts"))) as UpdateStage.Failed
        assertEquals("Failed at: Checking the new code. Something went wrong. Try again in a moment.", st.message)
        assertEquals(true, st.rolledBack)
        assertEquals(StepStatus.Failed, st.rows.first { it.step == "typecheck" }.status)
        assertEquals(StepStatus.Done, st.rows.first { it.step == "rollback" }.status)
        assertFalse(st.rows.any { it.step == "done" })
    }

    @Test fun failedRollbackIsReported() {
        val st = updateStage(run(p("fetch"), p("pull"), p("rollback"), p("rollback", ok = false, message = "index.lock exists"), p("done", ok = false, message = "pull failed"))) as UpdateStage.Failed
        assertEquals(false, st.rolledBack)
        assertEquals("Another Git action is still running. Wait a moment, then try again.", st.rollbackError)
    }

    @Test fun restartThenReconnectOnTheNewCommitIsDone() {
        var r = run(p("fetch"), p("pull"), p("typecheck"), p("health"), p("restart", ok = true, to = "b2c3d4e"))
        assertEquals(UpdateStage.Restarting(stepRows(r.steps), "b2c3d4e", reconnecting = false), updateStage(r))
        r = r.onDisconnect()
        assertTrue((updateStage(r) as UpdateStage.Restarting).reconnecting)
        assertEquals(UpdateStage.Done("b2c3d4e"), updateStage(r.onHello("b2c3d4e")))
    }

    @Test fun reconnectOnTheOldCommitSaysSo() {
        val r = run(p("fetch"), p("restart", ok = true, to = "b2c3d4e")).onDisconnect().onHello("a1b2c3d")
        assertEquals(UpdateStage.StillOld("a1b2c3d", "b2c3d4e"), updateStage(r))
    }

    @Test fun disconnectBeforeRestartIsNotExpected() {
        val r = run(p("fetch"), p("pull"))
        assertSame(r, r.onDisconnect())
        assertSame(r, r.onHello("x"))
    }

    @Test fun notRestartableAsksToRestart() {
        val st = updateStage(run(p("fetch"), p("pull"), p("done", ok = true, to = "b2c3d4e", message = "Updated — restart rc to finish (it was started by hand).")))
        assertEquals(UpdateStage.RestartToFinish("b2c3d4e", "Updated — restart rc to finish (it was started by hand)."), st)
    }

    @Test fun fetchStartsANewRunButFillsTheOneThePhoneMade() {
        val asked = UpdateRun(startedAt = 5, lastAt = 5)
        val filled = asked.withProgress(p("fetch"), 6)!!
        assertEquals(5, filled.startedAt)
        assertEquals(1, filled.steps.size)
        val old = run(p("fetch"), p("done", ok = false, message = "x"))
        assertEquals(listOf("fetch"), old.withProgress(p("fetch"), 9)!!.steps.map { it.step })
        assertNull((null as UpdateRun?).withProgress(p("fetch"), 9, ignoreNewRun = true))
    }

    @Test fun shortShasOfDifferentLengthsMatch() {
        assertTrue(sameSha("b2c3d4e", "b2c3d4e9"))
        assertFalse(sameSha("b2c3d4e", null))
        assertFalse(sameSha("", ""))
    }

    @Test fun staleUnfinishedRunIsNotLive() {
        val r = run(p("fetch"), p("pull"))
        assertTrue(r.live(1_000 + 60_000))
        assertFalse(r.live(1_000 + UPDATE_STALE_MS))
    }

    @Test fun reducerIgnoresUpdateProgress() {
        val s = AppState()
        assertSame(s, reduce(s, EventFrame(null, 0, p("pull"))))
        assertSame(s, reduce(s, EventFrame("s1", 1, p("pull"))))
    }
}
