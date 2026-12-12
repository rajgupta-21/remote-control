package dev.remotecontrol.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("fixtures/$name")!!.readText()

    @Test fun helloReplyParsesWithPendingPermission() {
        val r = parseFrame(fixture("hello_ok.json")) as Inbound.Reply
        assertEquals(1L, r.replyTo)
        assertTrue(r.ok)
        val hello = RcJson.decodeFromJsonElement(HelloOk.serializer(), r.body)
        assertEquals("MacBook Pro", hello.machine.name)
        assertEquals("wsl", hello.machine.os)
        assertEquals(true, hello.machine.awake.lidProtected)
        assertEquals("powercfg", hello.machine.awake.method)
        assertEquals("https://calm-river-1832.trycloudflare.com", hello.machine.tunnel.url)
        assertEquals(true, hello.machine.tunnel.healthy)
        val s = hello.sessions.single()
        assertEquals(SessionState.needs_you, s.state)
        assertEquals(AskBefore.risky, s.askBefore)
        assertEquals(3, s.pendingPermission!!.options.size)
        assertEquals("allow_always", s.pendingPermission!!.options[1].kind)
    }

    @Test fun everyEventLineParses() {
        val frames = fixture("events.jsonl").lines().filter { it.isNotBlank() }.map { parseFrame(it) as Inbound.EventIn }
        val kinds = frames.map { it.frame.event::class.simpleName }
        assertEquals(
            listOf("State", "User", "Acp", "Acp", "Acp", "Permission", "PermissionResolved", "Changes", "TurnEnd", "Error", "MachineEv", "PermissionResolved", "Unknown"),
            kinds,
        )
        val machine = frames[10].frame
        assertNull(machine.sessionId)
        assertEquals(0L, machine.seq)
        val cancelled = frames[11].frame.event as Event.PermissionResolved
        assertNull(cancelled.optionId)
        assertEquals("cancel", cancelled.by)
    }

    @Test fun permissionResolvedDecodesAnOptionalReason() {
        fun ev(extra: String) = (parseFrame("""{"type":"event","sessionId":"s1","seq":3,"event":{"kind":"permission_resolved","requestId":"r","optionId":null,"by":"rc"$extra}}""") as Inbound.EventIn).frame.event as Event.PermissionResolved
        assertEquals("Blocked: personal notes are read-only for the AI", ev(""","reason":"Blocked: personal notes are read-only for the AI"""").reason)
        assertNull(ev("").reason)
        assertNull(ev(""","reason":null""").reason)
    }

    @Test fun errorReplyCarriesCodeAndPaths() {
        val r = parseFrame("""{"replyTo":7,"ok":false,"error":{"code":"conflict","message":"x","paths":["a.txt"]}}""") as Inbound.Reply
        assertEquals("conflict", r.error!!.code)
        assertEquals(listOf("a.txt"), r.error!!.paths)
    }
}

class ToolChoiceTest {
    @Test fun onlyInstalledAndLoggedInToolsAreReady() {
        val clis = listOf(
            CliInfo("kiro", "kiro-cli", installed = true, version = "3.8.1", loggedIn = false),
            CliInfo("claude", "Claude Code", installed = true, version = "2.1.335", loggedIn = true),
            CliInfo("x", "Other", installed = false),
        )
        assertEquals(listOf("kiro", "claude"), installedTools(clis).map { it.id })
        assertEquals("claude", defaultTool(clis, last = null)?.id)
        assertEquals("claude", defaultTool(clis, last = "kiro")?.id)
        assertEquals("kiro", defaultTool(clis.map { it.copy(loggedIn = true) }, last = "kiro")?.id)
    }

    @Test fun summaryWithPendingListAndQueueParses() {
        val json = """{"id":"s1","title":"t","cwd":"/p","project":"p","cli":"claude","state":"needs_you","createdAt":"x","updatedAt":"x","queued":2,
            "pending":[{"requestId":"r1","toolCallId":"a","title":"one","kind":"execute"},{"requestId":"r2","toolCallId":"b","title":"two","kind":"execute"}]}"""
        val s = RcJson.decodeFromString(SessionSummary.serializer(), json)
        assertEquals(listOf("r1", "r2"), s.allPending.map { it.requestId })
        assertEquals(2, s.queued)
    }

    @Test fun outgoingAttachmentsSerializeWithoutNulls() {
        val arr = attachmentsJson(listOf(OutAttachment("image", mime = "image/png", dataB64 = "AAA", name = "s.png"), OutAttachment("file", path = "src/a.ts")))
        assertEquals("""[{"kind":"image","mime":"image/png","dataB64":"AAA","name":"s.png"},{"kind":"file","path":"src/a.ts"}]""", arr.toString())
    }

    @Test fun machineWithoutFeaturesHasNone() {
        val m = RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac"}""")
        assertEquals(emptyList<String>(), m.features)
        val n = RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac","features":["sendNow","questions"]}""")
        assertTrue(n.has(Feature.SEND_NOW))
        assertTrue(!n.has(Feature.LID_TIMEOUT))
    }

    @Test fun machineVersionIsOptional() {
        assertNull(RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac"}""").version)
        val v = RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac","version":{"package":"0.1.0","commit":"f94c789"}}""").version
        assertEquals(DaemonVersion("0.1.0", "f94c789"), v)
        assertNull(RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac","version":{"package":"0.1.0"}}""").version?.commit)
    }

    @Test fun noticeEventDecodes() {
        val f = parseFrame("""{"type":"event","sessionId":null,"seq":0,"event":{"kind":"notice","topic":"schedule_run","title":"Nightly","text":"Passed","ref":"s1"}}""") as Inbound.EventIn
        assertEquals(Event.Notice("schedule_run", "Nightly", "Passed", "s1"), f.frame.event)
        val g = parseFrame("""{"type":"event","sessionId":null,"seq":0,"event":{"kind":"notice","topic":"update_available"}}""") as Inbound.EventIn
        assertEquals(Event.Notice("update_available"), g.frame.event)
    }

    @Test fun plannedFeatureNamesMatchTheDaemon() {
        assertEquals(listOf("update", "schedules", "boards", "boardShare"), listOf(Feature.UPDATE, Feature.SCHEDULES, Feature.BOARDS, Feature.BOARD_SHARE))
    }
}
