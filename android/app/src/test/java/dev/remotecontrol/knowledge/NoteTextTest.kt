package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
