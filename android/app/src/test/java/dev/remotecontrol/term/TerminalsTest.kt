package dev.remotecontrol.term

import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.model.TermReplayReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TerminalsTest {
    private fun info(id: String, offset: Long = 0, running: Boolean = true) = TermInfo(id, "/p", "npm run dev", "npm run dev", null, false, running, null, offset, 1)

    @Test fun chunksApplyInOrderAndRepeatsAreIgnored() {
        val t = Terminals()
        t.opened(info("a"))
        t.onData("a", 6, "hello ")
        t.onData("a", 6, "hello ")       // duplicate (replayed after reconnect)
        t.onData("a", 11, "world")
        assertEquals("hello world", t.get("a")!!.buffer.lines[0].text)
        assertEquals(11L, t.get("a")!!.offset)
    }

    @Test fun anOverlappingChunkAppliesOnlyTheNewPart() {
        val t = Terminals(); t.opened(info("a"))
        t.onData("a", 3, "abc")
        t.onData("a", 6, "cdef") // starts at 2: "c" already seen, "def" is new
        assertEquals("abcdef", t.get("a")!!.buffer.lines[0].text)
    }

    @Test fun aGapAsksForAReplayAndDroppedOutputIsMarked() {
        val asked = mutableListOf<Pair<String, Long>>()
        val t = Terminals(onGap = { id, from -> asked += id to from })
        t.opened(info("a"))
        t.onData("a", 3, "abc")
        t.onData("a", 20, "zzz")
        assertEquals(listOf("a" to 3L), asked)
        assertEquals("abc", t.get("a")!!.buffer.lines[0].text)
        t.applyReplay("a", TermReplayReply(offset = 20, data = "later output", dropped = true))
        assertEquals(listOf("abc", "… earlier output dropped", "later output"), t.get("a")!!.buffer.lines.map { it.text })
        assertEquals(20L, t.get("a")!!.offset)
    }

    @Test fun helloAddsAndRemovesTerminalsAndExitMarksThem() {
        val t = Terminals()
        t.opened(info("gone"))
        t.onHello(listOf(info("a", offset = 5), info("b", running = false)))
        assertEquals(setOf("a", "b"), t.all().map { it.info.termId }.toSet())
        assertFalse(t.get("b")!!.running)
        t.onExit("a", 130)
        assertFalse(t.get("a")!!.running); assertEquals(130, t.get("a")!!.exitCode)
    }

    @Test fun fixTheSameDroppedReplayTwiceAppliesOnce() {
        val t = Terminals(); t.opened(info("a"))
        val r = TermReplayReply(offset = 300, data = "tail of the ring", dropped = true)
        t.applyReplay("a", r); t.applyReplay("a", r)
        assertEquals(listOf("… earlier output dropped", "tail of the ring"), t.get("a")!!.buffer.lines.map { it.text })
    }

    @Test fun fixOnlyOneReplayIsInFlightPerTerminal() {
        val asked = mutableListOf<Pair<String, Long>>()
        val t = Terminals(onGap = { id, from -> asked += id to from })
        t.opened(info("a"))
        t.requestReplay("a")
        t.onData("a", 50, "x"); t.onData("a", 60, "y")
        assertEquals(1, asked.size)
        t.applyReplay("a", TermReplayReply(offset = 60, data = "y".repeat(60)))
        t.onData("a", 100, "z")
        assertEquals(2, asked.size)
    }
}
