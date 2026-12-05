package dev.remotecontrol.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermBufferTest {
    private fun texts(b: TermBuffer) = b.lines.map { it.text }

    @Test fun plainLines() {
        val b = TermBuffer(); b.append("one\r\ntwo\r\nthree")
        assertEquals(listOf("one", "two", "three"), texts(b))
    }

    @Test fun sgrColoursBoldAndReset() {
        val b = TermBuffer(); b.append("a\u001b[1;31mred\u001b[0m b \u001b[38;5;46mg\u001b[39m")
        val s = b.lines[0].spans
        assertEquals(listOf("a", "red", " b ", "g"), s.map { it.text })
        assertNull(s[0].fg); assertEquals(ANSI16[1], s[1].fg); assertTrue(s[1].bold)
        assertNull(s[2].fg); assertEquals(false, s[2].bold); assertEquals(xterm256(46), s[3].fg)
    }

    @Test fun carriageReturnOverwritesForProgressBars() {
        val b = TermBuffer(); b.append("[==   ] 40%\r[==== ] 80%\r[=====] done\r\n")
        assertEquals(listOf("[=====] done"), texts(b).filter { it.isNotEmpty() })
    }

    @Test fun backspaceAndEraseLine() {
        val b = TermBuffer(); b.append("abc\bX\r\nhello world\r\u001b[Kbye")
        assertEquals(listOf("abX", "bye"), texts(b))
    }

    @Test fun cursorUpRewritesEarlierLines() {
        val b = TermBuffer(); b.append("a 1\r\nb 1\r\n\u001b[2Aa 2\r\nb 2\r\n")
        assertEquals(listOf("a 2", "b 2"), texts(b).filter { it.isNotEmpty() })
    }

    @Test fun unknownSequencesAreDroppedAndOscSkipped() {
        val b = TermBuffer(); b.append("x\u001b[?25ly\u001b]0;title\u0007z\u001b(Bw")
        assertEquals(listOf("xyzw"), texts(b))
    }

    @Test fun anEscapeSplitAcrossChunksStillWorks() {
        val b = TermBuffer(); b.append("a\u001b["); b.append("3"); b.append("2mgreen\u001b"); b.append("[0m.")
        assertEquals(listOf("a", "green", "."), b.lines[0].spans.map { it.text })
        assertEquals(ANSI16[2], b.lines[0].spans[1].fg)
    }

    @Test fun keepsOnlyTheLastLines() {
        val b = TermBuffer(maxLines = 3); b.append((1..10).joinToString("\r\n") { "l$it" })
        assertEquals(listOf("l8", "l9", "l10"), texts(b))
    }
}
