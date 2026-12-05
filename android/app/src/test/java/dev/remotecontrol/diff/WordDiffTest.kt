package dev.remotecontrol.diff

import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.Hunk
import dev.remotecontrol.model.LineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordDiffTest {
    @Test fun marksOnlyTheChangedWords() {
        val old = "return sum.toFixed(3);"
        val new = "return formatCents(cents);"
        val (a, b) = wordDiff(old, new)
        val oldMarked = a.joinToString("") { old.substring(it) }
        val newMarked = b.joinToString("") { new.substring(it) }
        assertTrue(oldMarked, oldMarked.contains("sum") && oldMarked.contains("toFixed") && !oldMarked.contains("return"))
        assertTrue(newMarked, newMarked.contains("formatCents") && !newMarked.contains("return") && !newMarked.endsWith(";"))
    }

    @Test fun identicalLinesHaveNoMarks() = assertEquals(Pair(emptyList<IntRange>(), emptyList<IntRange>()), wordDiff("same", "same"))

    @Test fun veryLongLinesAreMarkedWhole() {
        val old = "x".repeat(600); val new = "y".repeat(600)
        assertEquals(listOf(0 until 600), wordDiff(old, new).first)
    }

    @Test fun pairsDeletionsWithAdditionsInOrder() {
        val h = Hunk("@@", listOf(DLine(LineType.Del, 1, null, "a"), DLine(LineType.Del, 2, null, "b"), DLine(LineType.Add, null, 1, "c"), DLine(LineType.Ctx, 3, 2, "d")))
        val rows = pairLines(h)
        assertEquals(listOf("a" to "c", "b" to null, "d" to "d"), rows.map { it.left?.text to it.right?.text })
    }

    @Test fun hunkHashMatchesTheDaemon() {
        val h = parseDiff("diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@ fun\n-a\n+b\n ctx\n").single()
        assertEquals("8a3500f1adc1d65db9d6f2d11da0c9f52b32f61f", hunkHash(h))
    }

    @Test fun crlfHunkHashMatchesTheDaemon() {
        // daemon splitHunks keeps the \r in the hashed text; the text shown to the person has it stripped
        val h = parseDiff("diff --git a/x b/x\r\n--- a/x\r\n+++ b/x\r\n@@ -1,3 +1,3 @@ f\r\n a\r\n-b\r\n+B\r\n c\r\n").single()
        assertEquals("f7a08614b70cf0d6a4baba03256e1e2ce3e27311", hunkHash(h))
        assertEquals(listOf("a", "b", "B", "c"), h.lines.map { it.text })
    }

    @Test fun crlfIsStripped() {
        val h = parseDiff("@@ -1,2 +1,2 @@\r\n-a\r\n+b\r\n c\r\n").single()
        assertEquals(listOf("a", "b", "c"), h.lines.map { it.text })
        assertEquals(listOf(1, null, 2), h.lines.map { it.oldNo })
    }
}
