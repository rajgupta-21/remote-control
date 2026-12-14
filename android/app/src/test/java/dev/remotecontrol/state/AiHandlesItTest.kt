package dev.remotecontrol.state

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.EventFrame
import dev.remotecontrol.model.Inbound
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.MemoryEntry
import dev.remotecontrol.model.parseFrame
import dev.remotecontrol.ui.screens.session.failoverLine
import dev.remotecontrol.ui.screens.session.limitLine
import dev.remotecontrol.ui.screens.session.memoryLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Memory line, context meter and usage-limit lines (daemon features memoryLine, contextMeter, failover). */
class AiHandlesItTest {
    private var seq = 0L
    private fun frame(json: String) = (parseFrame("""{"type":"event","sessionId":"s1","seq":${++seq},"event":$json}""") as Inbound.EventIn).frame
    private val summaryJson = """{"id":"s1","title":"t","cwd":"/p","project":"p","cli":"claude","state":"working","createdAt":"x","updatedAt":"x"}"""
    private fun start(summary: String = summaryJson) = reduce(AppState(), frame("""{"kind":"state","state":"working","summary":$summary}"""))
    private fun AppState.s1() = sessions.getValue("s1")

    @Test fun memoryEventBecomesOneTappableLineWithItsItems() {
        var st = start()
        st = reduce(st, frame("""{"kind":"memory","count":2,"items":[{"title":"Use tabs","from":"kiro"},{"title":"Stop rules","from":"decision"}]}"""))
        st = reduce(st, frame("""{"kind":"memory","count":1,"items":[{"title":"again","from":"note"}]}"""))
        val lines = st.s1().timeline.filterIsInstance<Item.Memory>()
        assertEquals(1, lines.size)
        assertEquals(listOf(MemoryEntry("Use tabs", "kiro"), MemoryEntry("Stop rules", "decision")), lines[0].items)
        assertEquals("Remembered 2 things about this project", memoryLine(2))
        assertEquals("Remembered 1 thing about this project", memoryLine(1))
    }

    @Test fun contextFromClaudeTokensKiroPercentAndTheSummary() {
        var st = start()
        st = reduce(st, frame("""{"kind":"acp","update":{"sessionUpdate":"usage_update","used":250000,"size":1000000}}"""))
        assertEquals(0.25f, st.s1().context!!.fraction, 0.001f)
        st = reduce(st, frame("""{"kind":"acp","update":{"sessionUpdate":"session_info_update","_meta":{"kiro":{"kind":"context_usage","contextUsage":{"usagePercentage":81.5,"summarizationThreshold":80}}}}}"""))
        assertEquals(0.815f, st.s1().context!!.fraction, 0.001f)
        // a phone that joins later starts from the summary's copy
        val joined = start(summaryJson.replace("}", ""","context":{"pct":42}}"""))
        assertEquals(0.42f, joined.s1().context!!.fraction, 0.001f)
        assertNull(start().s1().context)
    }

    @Test fun tidiedLimitAndFailoverLines() {
        var st = start()
        st = reduce(st, frame("""{"kind":"context_tidied","by":"rc"}"""))
        st = reduce(st, frame("""{"kind":"limit","cli":"claude","resetsAt":"2026-12-14T14:30:00Z"}"""))
        st = reduce(st, frame("""{"kind":"failover","from":"claude","to":"kiro","sessionId":"s2"}"""))
        val t = st.s1().timeline
        assertEquals("Tidied up memory — kept what this task needs", (t[0] as Item.Notice).text)
        assertEquals("2026-12-14T14:30:00Z", (t[1] as Item.Limit).resetsAt)
        val f = t[2] as Item.Failover
        assertEquals("s2", f.sessionId)
        assertEquals("Claude reached its limit — continued with Kiro", failoverLine(f.from, f.to))
    }

    @Test fun limitLineUsesLocalTimeAndDay() {
        val utc = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, utc) // a Monday
        assertEquals("Usage limit — resets at 14:30", limitLine("2026-12-14T14:30:00Z", utc, now))
        assertEquals("Usage limit — resets Wed 08:05", limitLine("2026-12-16T08:05:00Z", utc, now))
        assertEquals("Usage limit — resets 2 Jan", limitLine("2027-01-02T10:00:00Z", utc, now))
        assertEquals("Usage limit — resets at 20:00", limitLine("2026-12-14T14:30:00Z", ZoneId.of("Asia/Kolkata"), now.withZoneSameInstant(ZoneId.of("Asia/Kolkata"))))
        assertTrue(limitLine("soon").startsWith("Usage limit"))
    }

    @Test fun unknownEventsStillIgnoredByOlderShapes() {
        val f: EventFrame = frame("""{"kind":"failover"}""")
        assertTrue(f.event is Event.Failover)
    }
}
