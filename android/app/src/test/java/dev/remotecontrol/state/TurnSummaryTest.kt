package dev.remotecontrol.state

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.EventFrame
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnSummaryTest {
    private val summary = SessionSummary(
        id = "s1", title = "t", cwd = "/p", project = "p", cli = "kiro", askBefore = AskBefore.risky,
        state = SessionState.working, createdAt = "x", updatedAt = "x",
    )
    private var seq = 0L
    private fun f(e: Event) = EventFrame("s1", ++seq, e)
    private fun acp(json: String) = Event.Acp(Json.parseToJsonElement(json).jsonObject)
    private fun run(vararg events: Event): AppState = events.fold(reduce(AppState(), f(Event.State(SessionState.working, summary)))) { st, e -> reduce(st, f(e)) }
    private fun AppState.timeline() = sessions.getValue("s1").timeline

    private val edit = acp("""{"sessionUpdate":"tool_call","toolCallId":"t1","title":"Edit login.ts","kind":"edit","status":"completed","locations":[{"path":"/p/src/login.ts"}],"content":[{"type":"diff","path":"/p/src/login.ts","oldText":"a\nb","newText":"a\nB\nc"}]}""")
    private val edit2 = acp("""{"sessionUpdate":"tool_call","toolCallId":"t2","title":"Edit api.ts","kind":"edit","status":"completed","locations":[{"path":"/p/src/api.ts"}],"content":[{"type":"diff","path":"/p/src/api.ts","oldText":"x","newText":"y\nz"}]}""")
    private val read = acp("""{"sessionUpdate":"tool_call","toolCallId":"t3","title":"Read README.md","kind":"read","status":"completed"}""")
    private fun tests(status: String) = acp("""{"sessionUpdate":"tool_call","toolCallId":"t4-$status","title":"`npm test`","kind":"execute","status":"$status"}""")
    private fun cost(amount: Double) = acp("""{"sessionUpdate":"usage_update","used":10,"size":100,"cost":{"amount":$amount,"currency":"USD"}}""")
    private fun chunk(t: String) = acp("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"$t"}}""")

    @Test fun aTurnWithToolsEndsWithASummaryCard() {
        val st = run(cost(0.10), Event.User("fix login"), read, edit, edit2, tests("failed"), cost(0.35), chunk("Done."), Event.TurnEnd("end_turn"))
        val card = st.timeline().last() as Item.TurnSummary
        assertEquals("end_turn", card.stopReason)
        assertEquals(4, card.tools)
        assertEquals(1, card.failedTools)
        assertEquals(listOf("src/login.ts", "src/api.ts"), card.files)
        val tools = st.timeline().filterIsInstance<Item.Tool>()
        assertEquals(tools.sumOf { it.added ?: 0 }, card.added) // the card adds up this turn's edits
        assertEquals(tools.sumOf { it.removed ?: 0 }, card.removed)
        assertTrue(card.added > 0 && card.removed > 0)
        assertEquals(false, card.testsPassed)
        assertEquals(0.25, card.costUsd!!, 1e-9)
    }

    @Test fun passingTestsAndNoCostReported() {
        val st = run(Event.User("run tests"), tests("completed"), Event.TurnEnd("end_turn"))
        val card = st.timeline().last() as Item.TurnSummary
        assertEquals(true, card.testsPassed)
        assertTrue(card.files.isEmpty())
        assertEquals(null, card.costUsd)
    }

    @Test fun aTextOnlyTurnGetsNoCard() {
        val st = run(Event.User("what is a monad?"), chunk("A monad is…"), Event.TurnEnd("end_turn"))
        assertFalse(st.timeline().any { it is Item.TurnSummary })
    }

    @Test fun onlyThisTurnsToolsCount() {
        val st = run(Event.User("one"), edit, Event.TurnEnd("end_turn"), Event.User("two"), read, Event.TurnEnd("cancelled"))
        val cards = st.timeline().filterIsInstance<Item.TurnSummary>()
        assertEquals(2, cards.size)
        assertEquals(listOf("src/login.ts"), cards[0].files)
        assertEquals(1, cards[1].tools)
        assertTrue(cards[1].files.isEmpty())
        assertEquals("cancelled", cards[1].stopReason)
    }

    @Test fun cardWordsForEachEnding() {
        assertEquals("Done", turnHeadline("end_turn"))
        assertEquals("Stopped", turnHeadline("cancelled"))
        assertEquals("Stopped: the reply got too long", turnHeadline("max_tokens"))
        assertEquals("Stopped: too many steps", turnHeadline("max_turn_requests"))
        assertEquals("The agent declined", turnHeadline("refusal"))
        assertEquals("Ended", turnHeadline("something_new"))
    }

    @Test fun recognisesCommonTestCommands() {
        for (t in listOf("`npm test`", "npm run test -- --watch=false", "pnpm test", "yarn test", "npx vitest run", "jest", "pytest -q", "python -m pytest", "./gradlew testDebugUnitTest", "gradle test", "go test ./...", "cargo test", "node --test test/a.test.ts", "mvn test", "bun test")) {
            assertTrue(t, isTestCommand(t))
        }
        for (t in listOf("npm install", "git status", "cat test.txt", "ls tests/", "echo testing")) assertFalse(t, isTestCommand(t))
    }
}
