package dev.remotecontrol.state

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.EventFrame
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.PermOption
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReducerTest {
    private val summary = SessionSummary(
        id = "s1", title = "t", cwd = "/p", project = "p", cli = "kiro", askBefore = AskBefore.risky,
        state = SessionState.working, createdAt = "x", updatedAt = "x",
    )
    private var seq = 0L
    private fun f(e: Event, s: Long = ++seq) = EventFrame("s1", s, e)
    private fun acp(json: String) = Event.Acp(Json.parseToJsonElement(json).jsonObject)
    private fun chunk(t: String) = acp("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"$t"}}""")
    private fun start() = reduce(AppState(), f(Event.State(SessionState.working, summary)))
    private fun AppState.s1() = sessions.getValue("s1")

    @Test fun consecutiveChunksMergeIntoOneAgentText() {
        var st = start()
        listOf("a", "b", "c").forEach { st = reduce(st, f(chunk(it))) }
        val items = st.s1().timeline
        assertEquals(1, items.size)
        assertEquals("abc", (items[0] as Item.AgentText).text)
    }

    @Test fun replayedFrameIsIgnored() {
        var st = start()
        st = reduce(st, f(Event.User("hi"), 2))
        st = reduce(st, f(Event.User("hi"), 2))
        assertEquals(1, st.s1().timeline.size)
        assertEquals(2L, st.s1().lastSeq)
    }

    @Test fun toolCallUpdateMutatesByIdAndCountsDiffLines() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call","toolCallId":"t1","title":"Edit refresh.ts","kind":"edit","status":"in_progress","locations":[{"path":"/p/src/refresh.ts"}]}""")))
        assertEquals("t1", st.s1().activeToolId)
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call_update","toolCallId":"t1","status":"completed","content":[{"type":"diff","path":"/p/src/refresh.ts","oldText":"a\nb\nc\nd","newText":"a\nB\nc\nd\ne\nf\ng\nh\ni"}]}""")))
        val tool = st.s1().timeline.single() as Item.Tool
        assertEquals("completed", tool.status)
        assertEquals(6, tool.added)
        assertEquals(1, tool.removed)
        assertEquals(listOf("src/refresh.ts"), tool.paths)
        assertNull(st.s1().activeToolId)
    }

    @Test fun permissionThenResolvedClearsPending() {
        var st = start()
        val req = PermissionRequest("r1", "t2", "npm test", "execute", options = listOf(PermOption("a", "Allow", "allow_once")))
        st = reduce(st, f(Event.Permission(req)))
        assertEquals(1, st.s1().pending.size)
        st = reduce(st, f(Event.PermissionResolved("other", "a", "phone")))
        assertEquals(1, st.s1().pending.size)
        st = reduce(st, f(Event.PermissionResolved("r1", "a", "phone")))
        assertTrue(st.s1().pending.isEmpty())
    }

    @Test fun resolvedWithAReasonAddsAMutedLine() {
        var st = start()
        st = reduce(st, f(Event.PermissionResolved("r1", null, "rc", reason = "Blocked: personal notes are read-only for the AI")))
        val n = st.s1().timeline.single() as Item.Notice
        assertEquals("Blocked: personal notes are read-only for the AI", n.text)
        assertEquals(false, n.error)
        st = reduce(st, f(Event.PermissionResolved("r2", "a", "phone")))
        assertEquals(1, st.s1().timeline.size)
    }

    @Test fun commandsAndChangesAreReplaced() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"compact","description":"Summarise"},{"name":"model","description":"Pick model"}]}""")))
        assertEquals(listOf("compact", "model"), st.s1().commands.map { it.name })
        st = reduce(st, f(Event.Changes(listOf(ChangeFile("a.kt", "M", 1, 0, true, false)))))
        assertEquals("a.kt", st.s1().changes.single().path)
    }

    @Test fun subAgentToolCallsBecomeAgentNodes() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call","toolCallId":"sa1","title":"Sub-agent: test-writer","kind":"other","status":"in_progress","rawInput":{"agent":"test-writer","task":"Write refresh.spec.ts"}}""")))
        val node = st.s1().agents.single()
        assertEquals("test-writer", node.name)
        assertEquals(SessionState.working, node.state)
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call_update","toolCallId":"sa1","status":"completed"}""")))
        assertEquals(SessionState.done, st.s1().agents.single().state)
    }

    /** Claude Code's Task/Agent tool: no "agent" key and a title that may not say "agent"; named by its description. */
    @Test fun claudeTaskToolIsASubAgentNamedByItsDescriptionNotItsPrompt() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call","toolCallId":"t1","title":"Find auth bugs","kind":"think","status":"in_progress","_meta":{"claudeCode":{"toolName":"Task"}},"rawInput":{"description":"Find auth bugs","prompt":"Read every file under src/auth and list...","subagent_type":"Explore"}}""")))
        val node = st.s1().agents.single()
        assertEquals("Find auth bugs", node.name)
        assertEquals("Read every file under src/auth and list...", node.activity)
        assertEquals("Find auth bugs", (st.s1().timeline.single() as Item.Tool).subAgent)
    }

    @Test fun ordinaryToolIsNotASubAgent() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call","toolCallId":"r1","title":"Read file","kind":"read","status":"in_progress","_meta":{"claudeCode":{"toolName":"Read"}},"rawInput":{"file_path":"a.kt"}}""")))
        assertTrue(st.s1().agents.isEmpty())
    }

    @Test fun tenThousandChunksReduceQuickly() {
        var st = start()
        val t0 = System.nanoTime()
        repeat(10_000) { st = reduce(st, f(chunk("word "))) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(50_000, (st.s1().timeline.single() as Item.AgentText).text.length)
        assertTrue("took $ms ms", ms < 400)
    }

    private fun perm(id: String) = PermissionRequest(id, "t-$id", "cmd $id", "execute", "cmd $id", listOf(PermOption("a", "Allow", "allow_once")))

    @Test fun twoApprovalsAreBothPendingAndResolveIndependently() {
        var st = start()
        st = reduce(st, f(Event.Permission(perm("r1"))))
        st = reduce(st, f(Event.Permission(perm("r2"))))
        assertEquals(listOf("r1", "r2"), st.s1().pending.map { it.requestId })
        st = reduce(st, f(Event.PermissionResolved("r1", "a", "phone")))
        assertEquals(listOf("r2"), st.s1().pending.map { it.requestId })
    }

    @Test fun queuedPromptShowsOnceWhenItStarts() {
        var st = start()
        st = reduce(st, f(Event.Queued("echo next", 1)))
        assertEquals(1, st.s1().queued)
        assertTrue(st.s1().timeline.last() is Item.Queued)
        st = reduce(st, f(Event.User("echo next")))
        val tl = st.s1().timeline
        assertEquals(1, tl.count { it is Item.UserMsg && it.text == "echo next" })
        assertEquals(0, tl.count { it is Item.Queued })
    }

    @Test fun clearedQueueRemovesQueuedItems() {
        var st = start()
        st = reduce(st, f(Event.Queued("a", 1)))
        st = reduce(st, f(Event.Queued("b", 2)))
        st = reduce(st, f(Event.QueueCleared(2)))
        assertEquals(0, st.s1().queued)
        assertEquals(0, st.s1().timeline.count { it is Item.Queued })
    }

    @Test fun userMessageKeepsAttachmentChips() {
        var st = start()
        st = reduce(st, f(Event.User("look", listOf(dev.remotecontrol.model.AttachmentChip("image", name = "shot.png")))))
        assertEquals("shot.png", (st.s1().timeline.last() as Item.UserMsg).attachments.single().name)
    }

    @Test fun usageUpdateTracksContextAndCost() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"usage_update","used":29314,"size":1000000}""")))
        assertEquals(29314L, st.s1().context!!.used)
        assertEquals(1000000L, st.s1().context!!.size)
        st = reduce(st, f(acp("""{"sessionUpdate":"usage_update","used":30000,"size":1000000,"cost":{"amount":0.25,"currency":"USD"}}""")))
        assertEquals(0.25, st.s1().costUsd!!, 1e-9)
    }

    @Test fun queuedItemKeepsItsQueueIdForSendNow() {
        var st = start()
        st = reduce(st, f(Event.Queued("also add tests", 1, queueId = "q7")))
        assertEquals("q7", (st.s1().timeline.last() as Item.Queued).queueId)
    }

    @Test fun questionsArriveAndLeave() {
        val q = dev.remotecontrol.model.Question("r1", "Which database?", listOf(dev.remotecontrol.model.QField("q0", "Which database?", options = listOf(dev.remotecontrol.model.QOption("Redis", "Redis")))))
        var st = start()
        st = reduce(st, f(Event.Question(q)))
        st = reduce(st, f(Event.Question(q))) // replayed: no duplicate
        assertEquals(listOf("r1"), st.s1().questions.map { it.requestId })
        st = reduce(st, f(Event.QuestionResolved("r1")))
        assertEquals(0, st.s1().questions.size)
    }

    @Test fun toolKeepsTheShellCommandFromRawInput() {
        var st = start()
        st = reduce(st, f(acp("""{"sessionUpdate":"tool_call","toolCallId":"c1","title":"Run Command","kind":"execute","status":"in_progress","rawInput":{"command":"ls android/app"}}""")))
        assertEquals("ls android/app", (st.s1().timeline.single() as Item.Tool).command)
    }

    private fun browser(json: String) = dev.remotecontrol.model.RcJson.decodeFromString(dev.remotecontrol.model.EventSerializer, "{\"kind\":\"browser\",${json.replace('\'', '"')}}")
    @Test fun theBrowserIsOneCardThatChangesInPlace() {
        var st = reduce(start(), f(browser("'open':true,'control':'agent','site':'','title':''")))
        st = reduce(st, f(Event.User("go on")))
        st = reduce(st, f(browser("'open':true,'control':'agent','site':'shop.test','title':'Shop','step':{'n':2,'text':'Tapped “Buy”','at':5}")))
        assertEquals(2, st.s1().timeline.size)
        assertEquals("shop.test", (st.s1().timeline[0] as Item.Browser).view.site)
        assertEquals(2, st.s1().browser!!.step!!.n)
        st = reduce(st, f(browser("'open':false,'control':'agent','site':'shop.test','title':'Shop','why':'Nobody used it'")))
        assertNull(st.s1().browser)
        assertEquals("Nobody used it", (st.s1().timeline[0] as Item.Browser).view.why)
        st = reduce(st, f(browser("'open':true,'control':'agent','site':'b.test','title':''")))
        assertEquals("a browser opened later is a new card", 3, st.s1().timeline.size)
    }

    @Test fun closingABrowserThatWasNeverShownAddsNothing() {
        assertEquals(0, reduce(start(), f(browser("'open':false,'control':'agent','site':'','title':''"))).s1().timeline.size)
    }
}
