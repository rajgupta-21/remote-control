package dev.remotecontrol.state

import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.RecapItem
import dev.remotecontrol.model.RecapReply
import dev.remotecontrol.net.RcException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RecapTest {
    private val now = Instant.parse("2026-12-10T12:00:00Z")
    private val withRecap = Machine("m", "mac", features = listOf(Feature.RECAP))
    private val items = listOf(
        RecapItem("a", "Tidy CSS", "shop", "done", prompts = 1, toolCalls = 4, filesChanged = 2),
        RecapItem("b", "Fix login", "api", "needs_you", needsYou = true, last = "Can I run the migration?"),
    )

    private class Fake(var reply: () -> List<RecapItem>) {
        val asked = mutableListOf<String>()
        val controller = RecapController { since -> asked += since; reply() }
    }

    @Test fun sinceOnlyAfterTenMinutesAway() {
        assertEquals("2026-12-10T11:50:00Z", recapSince("2026-12-10T11:50:00Z", now))
        assertEquals("2026-12-10T08:00:00Z", recapSince("2026-12-10T08:00:00Z", now))
        assertNull(recapSince("2026-12-10T11:50:01Z", now))
        assertNull(recapSince(null, now))
        assertNull(recapSince("not a time", now))
    }

    @Test fun shownAfterTenMinutesAwayNeedingYouFirst() = runBlocking {
        val f = Fake { items }
        f.controller.onForeground("2026-12-10T11:30:00Z", now)
        f.controller.maybeFetch(withRecap, online = true)
        assertEquals(listOf("2026-12-10T11:30:00Z"), f.asked)
        assertEquals(listOf("b", "a"), f.controller.items.value.map { it.sessionId })
        // Asked once per return.
        f.controller.maybeFetch(withRecap, online = true)
        assertEquals(1, f.asked.size)
    }

    @Test fun notAskedBeforeTenMinutes() = runBlocking {
        val f = Fake { items }
        f.controller.onForeground("2026-12-10T11:55:00Z", now)
        f.controller.maybeFetch(withRecap, online = true)
        assertTrue(f.asked.isEmpty())
        assertTrue(f.controller.items.value.isEmpty())
    }

    @Test fun waitsForTheConnectionThenAsks() = runBlocking {
        val f = Fake { items }
        f.controller.onForeground("2026-12-10T11:00:00Z", now)
        f.controller.maybeFetch(null, online = false)
        f.controller.maybeFetch(withRecap, online = false)
        assertTrue(f.asked.isEmpty())
        f.controller.maybeFetch(withRecap, online = true)
        assertEquals(1, f.asked.size)
    }

    @Test fun hiddenWithoutTheFeature() = runBlocking {
        val f = Fake { items }
        f.controller.onForeground("2026-12-10T11:00:00Z", now)
        f.controller.maybeFetch(Machine("m", "mac"), online = true)
        assertTrue(f.asked.isEmpty())
        assertTrue(f.controller.items.value.isEmpty())
    }

    @Test fun emptyAnswerShowsNothing() = runBlocking {
        val f = Fake { emptyList() }
        f.controller.onForeground("2026-12-10T11:00:00Z", now)
        f.controller.maybeFetch(withRecap, online = true)
        assertEquals(1, f.asked.size)
        assertTrue(f.controller.items.value.isEmpty())
    }

    @Test fun failedRequestShowsNothingAndDoesNotThrow() = runBlocking {
        val f = Fake { throw RcException("internal", "boom") }
        f.controller.onForeground("2026-12-10T11:00:00Z", now)
        f.controller.maybeFetch(withRecap, online = true)
        assertTrue(f.controller.items.value.isEmpty())
        val g = Fake { throw IllegalStateException("bad json") }
        g.controller.onForeground("2026-12-10T11:00:00Z", now)
        g.controller.maybeFetch(withRecap, online = true)
        assertTrue(g.controller.items.value.isEmpty())
    }

    @Test fun dismissHidesIt() = runBlocking {
        val f = Fake { items }
        f.controller.onForeground("2026-12-10T11:00:00Z", now)
        f.controller.maybeFetch(withRecap, online = true)
        f.controller.dismiss()
        assertTrue(f.controller.items.value.isEmpty())
    }

    @Test fun bodyAndReplyFollowTheProtocol() {
        assertEquals(JsonPrimitive("2026-12-10T11:00:00Z"), recapBody("2026-12-10T11:00:00Z")["since"])
        val r = RcJson.decodeFromString(RecapReply.serializer(),
            """{"items":[{"sessionId":"s","title":"T","project":"p","state":"idle","prompts":2,"toolCalls":5,"filesChanged":1,"needsYou":false,"last":"Done."}]}""")
        assertEquals(RecapItem("s", "T", "p", "idle", 2, 5, 1, false, "Done."), r.items.single())
    }

    @Test fun words() {
        assertEquals("1 prompt · 0 tool calls · 3 files", recapCounts(RecapItem("s", prompts = 1, filesChanged = 3)))
        assertEquals("Needs you", recapStateWords("idle", needsYou = true))
        assertEquals("Still working", recapStateWords("working"))
        assertEquals("Finished", recapStateWords("done"))
    }
}
