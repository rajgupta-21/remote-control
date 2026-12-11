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
import org.junit.Assert.assertTrue
import org.junit.Test

/** A resumed session: the daemon sends a state event, then the replayed history, then idle (daemon `resume`). */
class ResumeHistoryTest {
    private val summary = SessionSummary(
        id = "s1", title = "Fix login", cwd = "/p", project = "p", cli = "claude", askBefore = AskBefore.risky,
        state = SessionState.starting, createdAt = "x", updatedAt = "x",
    )
    private fun acp(json: String) = Event.Acp(Json.parseToJsonElement(json).jsonObject)

    @Test fun resumedHistoryShowsBothSidesOfTheConversation() {
        val events = listOf(
            Event.State(SessionState.starting, summary),
            Event.User("Fix the login bug"),
            acp("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Fixed it."}}"""),
            acp("""{"sessionUpdate":"tool_call","toolCallId":"old-edit","title":"Edit old.ts","kind":"edit","status":"completed","locations":[{"path":"/p/old.ts"}]}"""),
            Event.State(SessionState.idle, summary.copy(state = SessionState.idle)),
        )
        val st = events.foldIndexed(AppState()) { i, s, e -> reduce(s, EventFrame("s1", i + 1L, e)) }
        val tl = st.sessions.getValue("s1").timeline
        assertEquals("Fix the login bug", (tl[0] as Item.UserMsg).text)
        assertEquals("Fixed it.", (tl[1] as Item.AgentText).text)
        assertEquals("Edit old.ts", (tl[2] as Item.Tool).title)
        assertTrue(tl.none { it is Item.TurnSummary }) // history has no turn_end, so no summary cards
    }
}
