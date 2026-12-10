package dev.remotecontrol.state

import dev.remotecontrol.model.Event
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.ScheduleRun
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class BoardsTest {
    private fun obj(s: String) = RcJson.parseToJsonElement(s).jsonObject

    // ---- request bodies ----

    @Test fun listCreateDeleteBodies() {
        assertEquals(obj("""{"cwd":"/p/shop"}"""), BoardBodies.list("/p/shop"))
        assertEquals(obj("""{"cwd":"/p/shop","title":"Checkout flow"}"""), BoardBodies.create("/p/shop", "  Checkout flow "))
        assertEquals(obj("""{"cwd":"/p/shop","boardId":"b1"}"""), BoardBodies.delete("/p/shop", "b1"))
    }

    @Test fun addFrameBodyIsOneImageFrameOnAPhone() {
        val b = BoardBodies.addImageFrame("/p/shop", "b1", "Screen from :3000", "data:image/png;base64,AAA")
        assertEquals(
            obj("""{"cwd":"/p/shop","boardId":"b1","ops":[{"op":"addFrame","frame":{"title":"Screen from :3000","device":"phone","source":{"kind":"image","dataUrl":"data:image/png;base64,AAA"}}}]}"""),
            b,
        )
    }

    @Test fun titleChecks() {
        assertEquals("Give the board a name.", boardTitleProblem("  "))
        assertNull(boardTitleProblem("Checkout"))
        assertEquals("Use at most 200 characters.", boardTitleProblem("x".repeat(201)))
    }

    // ---- bridge ----

    @Test fun bridgeAddsCwdAndBoardIdAndKeepsIdAndType() {
        val p = BoardBridge.parse("""{"id":7,"type":"commentAdd","frameId":"f1","anchor":{"x":0.5,"y":0.2},"text":"Bigger"}""", "/p/shop", "b1") as BoardBridge.Parsed.Send
        assertEquals(JsonPrimitive(7), p.id)
        assertEquals("commentAdd", p.type)
        assertEquals(obj("""{"frameId":"f1","anchor":{"x":0.5,"y":0.2},"text":"Bigger","cwd":"/p/shop","boardId":"b1"}"""), p.body)
        assertFalse("id" in p.body); assertFalse("type" in p.body)
        assertNull(p.timeoutMs)
    }

    @Test fun bridgePinsCwdAndBoardIdEvenWhenThePageSendsOthers() {
        val p = BoardBridge.parse("""{"id":1,"type":"boardGet","boardId":"other","cwd":"/etc"}""", "/p/shop", "b1") as BoardBridge.Parsed.Send
        assertEquals("b1", p.body["boardId"]!!.jsonPrimitive.content)
        assertEquals("/p/shop", p.body["cwd"]!!.jsonPrimitive.content)
    }

    @Test fun bridgeOnlyPassesBoardRequests() {
        for (t in listOf("termOpen", "termInput", "readFile", "gitPush", "endSession", "updateApply", "saveSchedule", "listDirs", "prompt", "permission")) {
            val r = BoardBridge.parse("""{"id":2,"type":"$t"}""", "/p", "b")
            assertTrue(t, r is BoardBridge.Parsed.Reject)
            assertEquals(t, "unauthorized", obj((r as BoardBridge.Parsed.Reject).reply)["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
        }
        for (t in listOf("boardGet", "boardApply", "commentAdd", "designGet", "designList", "boardShare", "boardAi", "newSession")) {
            assertTrue(t, BoardBridge.parse("""{"id":2,"type":"$t"}""", "/p", "b") is BoardBridge.Parsed.Send)
        }
    }

    @Test fun bridgeMessagesOnlyFromTheMainFrame() {
        assertEquals(BoardBridge.Msg.Ready, BoardBridge.message("""{"t":"ready"}""", isMainFrame = true))
        assertEquals(BoardBridge.Msg.Request("""{"id":1}"""), BoardBridge.message("""{"t":"request","json":"{\"id\":1}"}""", isMainFrame = true))
        assertEquals(BoardBridge.Msg.Copy("hi"), BoardBridge.message("""{"t":"copy","text":"hi"}""", isMainFrame = true))
        assertEquals(BoardBridge.Msg.OpenHtml("a.html", "<p>"), BoardBridge.message("""{"t":"openHtml","name":"a.html","html":"<p>"}""", isMainFrame = true))
        assertNull(BoardBridge.message("""{"t":"request","json":"{}"}""", isMainFrame = false)) // a design or live-app frame
        assertNull(BoardBridge.message("junk", isMainFrame = true))
        assertEquals("""{"reply":{"replyTo":1}}""", BoardBridge.toPage(reply = """{"replyTo":1}"""))
        assertEquals("""{"event":{"kind":"board_changed"}}""", BoardBridge.toPage(event = """{"kind":"board_changed"}"""))
    }

    @Test fun bridgeUsesLongTimeoutsForSlowRequests() {
        for (t in listOf("boardAi", "boardBuild", "boardShare", "commentsSend", "commentToTask")) {
            val p = BoardBridge.parse("""{"id":1,"type":"$t"}""", "/p", "b") as BoardBridge.Parsed.Send
            assertEquals(t, 60_000L, p.timeoutMs)
        }
        assertNull(BoardBridge.timeoutFor("boardGet"))
    }

    @Test fun bridgeRejectsAMissingTypeAndIgnoresJunk() {
        val r = BoardBridge.parse("""{"id":3}""", "/p", "b") as BoardBridge.Parsed.Reject
        val o = obj(r.reply)
        assertEquals(3, o["replyTo"]!!.jsonPrimitive.content.toInt())
        assertEquals("false", o["ok"]!!.jsonPrimitive.content)
        assertNull(BoardBridge.parse("not json", "/p", "b"))
        assertNull(BoardBridge.parse("""{"type":"boardGet"}""", "/p", "b")) // no id: nothing to answer
        assertNull(BoardBridge.parse("[1]", "/p", "b"))
    }

    @Test fun okReplyUsesThePagesId() {
        val r = obj(BoardBridge.okReply(JsonPrimitive(5), obj("""{"replyTo":912,"ok":true,"board":{"id":"b1"}}""")))
        assertEquals(5, r["replyTo"]!!.jsonPrimitive.content.toInt())
        assertEquals("true", r["ok"]!!.jsonPrimitive.content)
        assertEquals("b1", r["board"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("true", obj(BoardBridge.okReply(JsonPrimitive(1), JsonObject(emptyMap())))["ok"]!!.jsonPrimitive.content)
    }

    @Test fun errorReplyShape() {
        assertEquals(
            obj("""{"replyTo":9,"ok":false,"error":{"code":"internal","message":"Your computer didn't answer in time"}}"""),
            obj(BoardBridge.errorReply(JsonPrimitive(9), BoardBridge.errorCode("timeout"), "Your computer didn't answer in time")),
        )
        assertEquals("internal", BoardBridge.errorCode("offline"))
        assertEquals("internal", BoardBridge.errorCode(null))
        assertEquals("not_found", BoardBridge.errorCode("not_found"))
        assertEquals("Something went wrong", obj(BoardBridge.errorReply(JsonPrimitive(1), "", null))["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
    }

    @Test fun jsCallIsAGuardedStringLiteral() {
        val js = BoardBridge.jsCall("window.__rcReply", "{\"a\":\"x\\\"y \"}")
        assertTrue(js.startsWith("window.__rcReply && window.__rcReply(\""))
        assertFalse(' ' in js)
        assertTrue("\\u2028" in js)
        // the argument is a JSON string that decodes back to the original
        val lit = js.removePrefix("window.__rcReply && window.__rcReply(").removeSuffix(")").replace("\\u2028", " ")
        assertEquals("{\"a\":\"x\\\"y \"}", RcJson.parseToJsonElement(lit).jsonPrimitive.content)
    }

    @Test fun forwardedEventKinds() {
        for (k in listOf("board_changed", "board_ai", "board_visitor", "board_comment", "board_approval", "board_suggestion", "schedule_run"))
            assertTrue(k, BoardBridge.forwards(obj("""{"kind":"$k"}""")))
        assertFalse(BoardBridge.forwards(obj("""{"kind":"state"}""")))
        assertTrue(BoardBridge.refreshesList(obj("""{"kind":"board_changed","boardId":"b1"}""")))
        assertFalse(BoardBridge.refreshesList(obj("""{"kind":"board_visitor"}""")))
    }

    @Test fun scheduleRunEventIsRebuilt() {
        val e = Event.ScheduleRunEv("board:b1:f1", "r1", "running", ScheduleRun("r1", "board:b1:f1", state = "running"))
        val o = BoardBridge.scheduleRunEvent(e)
        assertEquals("schedule_run", o["kind"]!!.jsonPrimitive.content)
        assertEquals("board:b1:f1", o["scheduleId"]!!.jsonPrimitive.content)
        assertEquals("r1", o["run"]!!.jsonObject["id"]!!.jsonPrimitive.content)
    }

    @Test fun exportFileNamesAreSafe() {
        assertEquals("Shop sign-off.html", BoardBridge.htmlFileName("Shop sign-off.html"))
        assertEquals("passwd.html", BoardBridge.htmlFileName("../../etc/passwd"))
        assertEquals("board.html", BoardBridge.htmlFileName("..."))
        assertEquals("a_b.html", BoardBridge.htmlFileName("a<b"))
    }

    // ---- words and capture ----

    @Test fun updatedText() {
        val now = Instant.parse("2026-12-10T12:00:00Z")
        val z = ZoneId.of("UTC")
        assertEquals("just now", boardUpdatedText("2026-12-10T11:59:40Z", now, z))
        assertEquals("5 min ago", boardUpdatedText("2026-12-10T11:55:00Z", now, z))
        assertEquals("3 h ago", boardUpdatedText("2026-12-10T09:00:00Z", now, z))
        assertEquals("Yesterday", boardUpdatedText("2026-12-09T10:00:00Z", now, z))
        assertEquals("1 Dec", boardUpdatedText("2026-12-01T10:00:00Z", now, z))
        assertNull(boardUpdatedText("", now, z))
        assertEquals("1 frame · 2 open comments · 5 min ago", boardSubtitle(1, 2, "2026-12-10T11:55:00Z", now, z))
        assertEquals("3 frames · no open comments", boardSubtitle(3, 0, "", now, z))
    }

    @Test fun captureScaleShrinks() {
        val s = nextCaptureScale(1f, 4 * CAPTURE_MAX_BYTES)
        assertTrue(s in 0.4f..0.5f)
        assertTrue(nextCaptureScale(1f, CAPTURE_MAX_BYTES + 1) <= 0.9f) // always smaller
        assertEquals(0.1f, nextCaptureScale(0.2f, 100 * CAPTURE_MAX_BYTES), 0.0001f)
        assertEquals("data:image/png;base64,AQID", pngDataUrl(byteArrayOf(1, 2, 3)))
    }
}
