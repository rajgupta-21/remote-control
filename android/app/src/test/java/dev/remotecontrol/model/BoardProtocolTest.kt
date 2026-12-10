package dev.remotecontrol.model

import dev.remotecontrol.state.reduce
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardProtocolTest {
    private fun event(json: String) = (parseFrame("""{"type":"event","sessionId":null,"seq":0,"event":$json}""") as Inbound.EventIn).frame
    private fun <T> reply(json: String, s: kotlinx.serialization.KSerializer<T>) = (parseFrame("""{"replyTo":1,"ok":true,$json}""") as Inbound.Reply).decode(s)

    @Test fun featureNames() {
        assertEquals("boards", Feature.BOARDS)
        assertEquals("boardShare", Feature.BOARD_SHARE)
        assertEquals("boardAi", Feature.BOARD_AI)
    }

    @Test fun everyBoardKindDecodesAsARawBoardEvent() {
        val samples = mapOf(
            "board_changed" to """{"kind":"board_changed","boardId":"b1","version":4}""",
            "board_ai" to """{"kind":"board_ai","jobId":"j1","boardId":"b1","action":"review","ok":true,"frameIds":["f1"]}""",
            "board_visitor" to """{"kind":"board_visitor","shareId":"s1","boardId":"b1","name":"Ana","joined":true}""",
            "board_comment" to """{"kind":"board_comment","boardId":"b1","frameId":"f1","commentId":"c1","name":"Ana"}""",
            "board_approval" to """{"kind":"board_approval","boardId":"b1","frameId":"f1","decision":"approved","name":"Ana"}""",
            "board_suggestion" to """{"kind":"board_suggestion","boardId":"b1","suggestionId":"g1","name":"Ana"}""",
        )
        for ((kind, json) in samples) {
            val e = event(json).event
            assertTrue(kind, e is Event.BoardEv)
            e as Event.BoardEv
            assertEquals(kind, e.kind)
            assertEquals("b1", e.raw["boardId"]!!.jsonPrimitive.content)
            assertEquals(RcJson.parseToJsonElement(json), e.raw) // forwarded to the page exactly as sent
        }
    }

    @Test fun boardEventsLeaveTheAppStateAlone() {
        val s = AppState(machine = Machine("m", "mac", features = listOf(Feature.BOARDS)))
        assertSame(s, reduce(s, event("""{"kind":"board_changed","boardId":"b1","version":2}""")))
        // even if a daemon tagged one with a session, the reducer ignores it
        val sum = SessionSummary("a", "t", "/p", "p", cli = "claude", state = SessionState.idle, createdAt = "x", updatedAt = "x")
        val withSession = reduce(s, EventFrame("a", 1, Event.State(SessionState.idle, sum)))
        val after = reduce(withSession, EventFrame("a", 2, Event.BoardEv("board_ai", kotlinx.serialization.json.JsonObject(emptyMap()))))
        assertEquals(withSession.sessions["a"]!!.timeline, after.sessions["a"]!!.timeline)
    }

    @Test fun unknownKindsStayUnknown() {
        assertTrue(event("""{"kind":"board_future_thing","boardId":"b1"}""").event is Event.Unknown)
    }

    @Test fun boardListAndReplies() {
        val r = reply(""""boards":[{"id":"b1","title":"Checkout","updatedAt":"2026-12-10T10:00:00Z","frames":3,"openComments":2},{"id":"b2"}]""", BoardsReply.serializer())
        assertEquals(BoardSummary("b1", "Checkout", "2026-12-10T10:00:00Z", 3, 2), r.boards[0])
        assertEquals(BoardSummary("b2"), r.boards[1])
        val c = reply(""""board":{"id":"b3","title":"New","createdAt":"x","updatedAt":"y","version":1,"frames":[],"links":[]}""", BoardReply.serializer())
        assertEquals("b3", c.board.id)
        assertEquals("<html>", reply(""""html":"<html>"""", BoardPageReply.serializer()).html)
    }
}
