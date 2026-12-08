package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkingLineTest {
    private fun ui(state: SessionState, vararg items: Item, tool: String? = null) = SessionUi(
        SessionSummary(id = "s", title = "t", cwd = "/p", project = "p", cli = "claude", askBefore = AskBefore.risky, state = state, createdAt = "x", updatedAt = "x"),
        timeline = items.toList(), activeToolId = tool,
    )
    private val user = Item.UserMsg("u", "fix it")

    @Test fun hiddenUnlessWorking() {
        assertNull(workingLine(ui(SessionState.idle, user)))
        assertNull(workingLine(ui(SessionState.done, user)))
        assertNull(workingLine(ui(SessionState.needs_you, user))) // the approval dock shows instead
    }

    @Test fun justSentHasNoPhase() = assertEquals(Working(null), workingLine(ui(SessionState.working, user)))
    @Test fun startingCounts() = assertEquals(Working(null), workingLine(ui(SessionState.starting, user)))

    @Test fun thoughtsReadAsThinking() =
        assertEquals("thinking", workingLine(ui(SessionState.working, user, Item.AgentText.of("a", "hmm", thought = true)))!!.phase)

    @Test fun answerTextReadsAsWriting() =
        assertEquals("writing", workingLine(ui(SessionState.working, user, Item.AgentText.of("a", "Fixed", thought = false)))!!.phase)

    @Test fun aRunningToolShowsItsTitle() {
        val t = Item.Tool("t1", kind = "read", title = "Read cart/tax.ts", status = "in_progress")
        assertEquals("Read cart/tax.ts", workingLine(ui(SessionState.working, user, t, tool = "t1"))!!.phase)
    }

    @Test fun verbsAreOursAndVaried() {
        assertTrue(WORKING_VERBS.size >= 30)
        assertEquals(WORKING_VERBS.size, WORKING_VERBS.toSet().size)
        val a = nextVerb("Brewing", kotlin.random.Random(1))
        assertTrue(a != "Brewing" && a in WORKING_VERBS)
    }

    @Test fun elapsedReadsShort() {
        assertEquals("0s", elapsed(0)); assertEquals("59s", elapsed(59_999)); assertEquals("1m 05s", elapsed(65_000))
    }
}
