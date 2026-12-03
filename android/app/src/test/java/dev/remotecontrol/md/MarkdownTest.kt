package dev.remotecontrol.md

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test fun fencedCodeBlockWithLanguage() {
        val b = parseMarkdown("Fix:\n```ts\nconst a = 1\n```\nDone")
        assertEquals(3, b.size)
        val code = b[1] as MdBlock.Code
        assertEquals("ts", code.lang)
        assertEquals("const a = 1", code.text)
    }

    @Test fun unterminatedFenceWhileStreamingRunsToEnd() {
        val b = parseMarkdown("```kotlin\nval x = 1\nval y")
        assertEquals("val x = 1\nval y", (b.single() as MdBlock.Code).text)
    }

    @Test fun inlineSpans() {
        val p = parseMarkdown("**a** and `b` and *c* and [d](http://x)").single() as MdBlock.Para
        assertEquals(
            listOf(Span.Bold("a"), Span.Plain(" and "), Span.Code("b"), Span.Plain(" and "), Span.Italic("c"), Span.Plain(" and "), Span.Link("d", "http://x")),
            p.spans,
        )
    }

    @Test fun listsAndHeadings() {
        val b = parseMarkdown("## Plan\n- one\n  - nested\n- two\n1. first\n2. second")
        assertEquals(2, (b[0] as MdBlock.Heading).level)
        assertEquals(3, (b[1] as MdBlock.Bullet).items.size)
        assertEquals(2, (b[2] as MdBlock.Numbered).items.size)
    }

    @Test fun largeInputParsesQuickly() {
        val src = buildString { repeat(4000) { append("Line $it with **bold** and `code` here.\n\n") } }
        val t0 = System.nanoTime()
        val b = parseMarkdown(src)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(4000, b.size)
        assertTrue("took $ms ms", ms < 300)
    }
}
