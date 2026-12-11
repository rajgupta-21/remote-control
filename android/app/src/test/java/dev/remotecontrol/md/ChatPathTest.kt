package dev.remotecontrol.md

import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPathTest {
    private val cwd = "/home/me/shop"

    @Test fun relativePathsWithAndWithoutLines() {
        assertEquals(ChatPath("src/auth/login.ts", 42, bare = false), chatPath("src/auth/login.ts:42", cwd))
        assertEquals(ChatPath("src/auth/login.ts", 42, bare = false), chatPath("src/auth/login.ts:42-50", cwd))
        assertEquals(ChatPath("src/auth/login.ts", null, bare = false), chatPath("src/auth/login.ts", cwd))
        assertEquals(ChatPath("src/a.ts", null, bare = false), chatPath("./src/a.ts", cwd))
    }

    @Test fun absolutePathsInsideTheProjectBecomeRelative() {
        assertEquals(ChatPath("src/a.ts", 7, bare = false), chatPath("/home/me/shop/src/a.ts:7", cwd))
        assertEquals(ChatPath("src/a.ts", null, bare = false), chatPath("/home/me/shop/src/a.ts", "/home/me/shop/"))
    }

    @Test fun thingsThatCannotBeOpenedAreNotLinks() {
        for (t in listOf("/etc/passwd", "/home/me/shop", "/home/me/shopping/a.ts", "~/notes/a.md", "../other/a.ts", "src/../../x.ts", "src/components/", "https://x.dev/a.ts", "npm run test", "", "a")) {
            assertNull(t, chatPath(t, cwd))
        }
    }

    @Test fun bareFileNamesAreFoundBySearch() {
        assertEquals(ChatPath("Graph.kt", null, bare = true), chatPath("Graph.kt", cwd))
        assertEquals(ChatPath("Graph.kt", 12, bare = true), chatPath("Graph.kt:12", cwd))
    }

    @Test fun pickFromSearchKeepsExactNameMatchesOnly() {
        val found = listOf("app/src/main/md/Graph.kt", "app/src/main/md/GraphBlock.kt", "tools/Graph.kt", "docs/graph.kt.md")
        assertEquals(listOf("app/src/main/md/Graph.kt", "tools/Graph.kt"), sameName("Graph.kt", found))
        assertEquals(emptyList<String>(), sameName("Nope.kt", found))
    }

    @Test fun codeSpansBecomeClickableOnlyWithAnOpener() {
        var opened: ChatPath? = null
        val spans = listOf(Span.Plain("See "), Span.Code("src/a.ts:3"), Span.Plain(" and "), Span.Code("npm test"))
        val withOpener = spansToAnnotated(spans) { opened = it }
        val links = withOpener.getLinkAnnotations(0, withOpener.length)
        assertEquals(1, links.size) // only the path, not the command
        val link = links.single().item as LinkAnnotation.Clickable
        link.linkInteractionListener!!.onClick(link)
        assertEquals("src/a.ts", opened!!.path)
        assertEquals(3, opened!!.line)
        val without = spansToAnnotated(spans)
        assertTrue(without.getLinkAnnotations(0, without.length).isEmpty())
    }
}
