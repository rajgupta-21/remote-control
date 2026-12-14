package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteTextTest {
    @Test fun linkQueryFindsOpenLink() {
        assertEquals("Disp", linkQuery("see [[Disp", 10))
        assertEquals("", linkQuery("see [[", 6))
    }

    @Test fun linkQueryNullWhenClosedOrMultiline() {
        assertNull(linkQuery("[[A]] b", 7))
        assertNull(linkQuery("[[a\nb", 5))
        assertNull(linkQuery("plain text", 5))
    }

    @Test fun insertLinkReplacesOpenQuery() {
        assertEquals("see [[Dispatchers]]" to 19, insertLink("see [[Disp", 10, "Dispatchers"))
        assertEquals("a [[X]] tail" to 7, insertLink("a [[x tail", 5, "X"))
    }

    @Test fun safeTitleMatchesDaemon() {
        assertEquals("a-b", safeTitle(" a/b "))
        assertEquals("note", safeTitle(""))
        assertEquals("note", safeTitle(" ... "))
        assertEquals(100, safeTitle("x".repeat(150)).length)
    }

    @Test fun safeTitleCollapsesUnicodeSpacesLikeJs() {
        // JS `\s` covers these; the app must agree with the daemon's file names.
        assertEquals("a b c d", safeTitle("a\u2003b\u3000\u3000c\ufeffd"))
        assertEquals("a", safeTitle("\u00a0\u2028a\u202f."))
    }

    @Test fun noRegexUsesFlagsAndroidRejects() {
        // Android's ICU regex engine throws on `(?U)` (UNICODE_CHARACTER_CLASS) though the JVM accepts it, so a
        // JVM test passes while the app crashes on first use. Keep it out of the source.
        val src = java.io.File("src/main/java/dev/remotecontrol/knowledge/NoteText.kt").readText()
        assertFalse(src.contains("(?U)") || src.contains("UNICODE_CHARACTER_CLASS"))
    }

    @Test fun noteLinksInOrder() {
        assertEquals(listOf("A", "B"), noteLinks("[[A]] and [[B|bee]]"))
        assertEquals(emptyList<String>(), noteLinks("nothing"))
    }

    @Test fun suggestionsOrderAndGhosts() {
        val g = KGraph(nodes = listOf(
            KNode(id = "1", label = "Zeta disp", project = "p1"),
            KNode(id = "2", label = "Dispatchers", project = "p2"),
            KNode(id = "3", label = "A disp", project = "p1"),
            KNode(id = "4", label = "Disposal", project = "p1"),
            KNode(id = "5", label = "Dispenser", ghost = true),
            KNode(id = "6", label = "Dispatchers", project = "p1"),
            KNode(id = "7", label = "Other", project = "p1"),
        ))
        assertEquals(listOf("Dispatchers", "Disposal", "A disp", "Zeta disp"), linkSuggestions(g, "disp", "p1"))
        assertEquals(listOf("Dispatchers", "Disposal", "A disp", "Zeta disp"), linkSuggestions(g, "disp", "p1", 8))
        assertEquals(2, linkSuggestions(g, "disp", "p1", 2).size)
    }

    private fun note(id: String, label: String, project: String, ghost: Boolean = false) = dev.remotecontrol.model.KNode(id, dev.remotecontrol.model.KType.NOTE, label, null, project, ghost = ghost)

    @Test fun resolveNoteLinkPrefersOwnProjectAndIgnoresCase() {
        val a = note("written:a/Setup.md", "Setup", "a"); val b = note("written:b/Setup.md", "Setup", "b")
        val g = dev.remotecontrol.model.KGraph(listOf(b, a))
        assertEquals("written:a/Setup.md", resolveNoteLink(g, "setup", "a")!!.id)
        assertEquals("written:b/Setup.md", resolveNoteLink(g, " SETUP ", "b")!!.id)
        assertEquals("written:b/Setup.md", resolveNoteLink(g, "Setup", "c")!!.id) // other project: first match
        assertEquals(null, resolveNoteLink(g, "Nope", "a"))
    }

    @Test fun resolveNoteLinkFindsGhosts() {
        val ghost = note("ghost:a/todo", "Todo", "a", ghost = true)
        assertEquals(ghost, resolveNoteLink(dev.remotecontrol.model.KGraph(listOf(ghost)), "todo", "a"))
    }

    @Test fun wikiToMarkdownKeepsAliasAndRoundTripsTitles() {
        assertEquals("see [shown](rcnote:Plain)", wikiToMarkdown("see [[Plain|shown]]"))
        for (t in listOf("My note", "C++ tips", "100% done", "a (b) c")) {
            val md = wikiToMarkdown("[[$t]]")
            val url = md.substringAfter("](").removeSuffix(")")
            assertEquals(t, noteLinkTarget(url))
            assertTrue(md, md.startsWith("[$t]("))
        }
        assertEquals(null, noteLinkTarget("https://x.dev"))
    }

    @Test fun wikiToMarkdownLeavesCodeAlone() {
        assertEquals("use `[[x]]` and [y](rcnote:y)", wikiToMarkdown("use `[[x]]` and [[y]]"))
        assertEquals("```\n[[x]]\n```\n[y](rcnote:y)", wikiToMarkdown("```\n[[x]]\n```\n[[y]]"))
        assertEquals("```\n[[x]]", wikiToMarkdown("```\n[[x]]")) // unclosed fence runs to the end
    }

    @Test fun stripFrontMatterDropsOnlyALeadingBlock() {
        assertEquals("Body\n", stripFrontMatter("---\ncreated: 2026-12-01\nupdated: 2026-12-02\n---\nBody\n"))
        assertEquals("Body", stripFrontMatter("---\r\ncreated: x\r\n---\r\nBody"))
        assertEquals("", stripFrontMatter("---\ntags: [a]\n---"))
        assertEquals("Intro\n---\nx\n---\n", stripFrontMatter("Intro\n---\nx\n---\n"))
        assertEquals("\n---\na: b\n---\nBody", stripFrontMatter("\n---\na: b\n---\nBody"))
        assertEquals("---\nno end\nBody", stripFrontMatter("---\nno end\nBody"))
        assertEquals("plain", stripFrontMatter("plain"))
    }

    @Test fun resolveNoteLinkFallsBackToDecisionsThenPrefersSameProject() {
        val dec = KNode("decision:1", dev.remotecontrol.model.KType.DECISION, "Use WAL", null, "b")
        val dec2 = KNode("decision:2", dev.remotecontrol.model.KType.DECISION, "use wal", null, "a")
        val g = dev.remotecontrol.model.KGraph(listOf(dec, dec2))
        assertEquals("decision:2", resolveNoteLink(g, "Use WAL", "a")!!.id)
        assertEquals("decision:1", resolveNoteLink(g, "Use WAL", "b")!!.id)
        // a note with the same title still wins over a decision
        val n = note("written:c/Use WAL.md", "Use WAL", "c")
        assertEquals(n.id, resolveNoteLink(dev.remotecontrol.model.KGraph(listOf(dec, n)), "Use WAL", "b")!!.id)
    }
}
