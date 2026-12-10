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

    @Test fun tableOnSeparateLines() {
        val t = parseMarkdown("| Name | Role |\n|:--|--:|\n| Ann | **Lead** |\n| Bo | Dev |").single() as MdBlock.Table
        assertEquals(listOf(Span.Plain("Name")), t.header[0])
        assertEquals(listOf(Align.Start, Align.End), t.aligns)
        assertEquals(2, t.rows.size)
        assertEquals(listOf(Span.Bold("Lead")), t.rows[0][1])
    }

    @Test fun tableSquashedOntoOneLineIsRepaired() {
        val src = "| Screen | Behaviour | |---|---| | Sign in | Email and password fields, a Show/Hide button | | Forgot | Email form |"
        val t = parseMarkdown(src).single() as MdBlock.Table
        assertEquals(2, t.header.size)
        assertEquals(2, t.rows.size)
        assertEquals(listOf(Span.Plain("Sign in")), t.rows[0][0])
        assertEquals(listOf(Span.Plain("Email form")), t.rows[1][1])
    }

    @Test fun tableWithAnEmptyCellKeepsItsColumns() {
        val t = parseMarkdown("| A | B | |---|---| | 1 |  | | 2 | 3 |").single() as MdBlock.Table
        assertEquals(2, t.rows.size)
        assertEquals(emptyList<Span>(), t.rows[0][1])
        assertEquals(listOf(Span.Plain("3")), t.rows[1][1])
    }

    @Test fun pipesInOrdinaryTextAreNotATable() {
        val b = parseMarkdown("Use a | b to pipe output.\n\nrun | grep x")
        assertEquals(2, b.size)
        assertTrue(b.all { it is MdBlock.Para })
    }

    @Test fun mismatchedFlatTableIsLeftAlone() {
        val src = "| A | B | |---|---| | 1 | 2 | | 3 |"
        assertTrue(parseMarkdown(src).single() is MdBlock.Para)
    }

    @Test fun escapedPipeStaysInsideItsCell() {
        val t = parseMarkdown("| Cmd | Use |\n|---|---|\n| `a \\| b` | pipe |").single() as MdBlock.Table
        assertEquals(2, t.rows[0].size)
    }

    @Test fun labelledParagraphBecomesCallout() {
        val c = parseMarkdown("**Warning:** this deletes the branch.").single() as MdBlock.Callout
        assertEquals(CalloutKind.Warning, c.kind)
        assertEquals(listOf(Span.Plain("this deletes the branch.")), (c.body.single() as MdBlock.Para).spans)
    }

    @Test fun githubAlertAndPlainQuote() {
        val a = parseMarkdown("> [!TIP]\n> Press and hold to copy.").single() as MdBlock.Callout
        assertEquals(CalloutKind.Tip, a.kind)
        val q = parseMarkdown("> just a quote").single() as MdBlock.Callout
        assertEquals(CalloutKind.Quote, q.kind)
    }

    @Test fun notesWithoutTheColonAreNotCallouts() {
        assertTrue(parseMarkdown("Notes on the design are below.").single() is MdBlock.Para)
        assertTrue(parseMarkdown("Warning signs include rain.").single() is MdBlock.Para)
    }

    @Test fun bareUrlBecomesLinkWithoutTrailingPunctuation() {
        val s = parseInline("See https://example.com/a_b_c, then stop.")
        assertEquals(listOf(Span.Plain("See "), Span.Link("https://example.com/a_b_c", "https://example.com/a_b_c"), Span.Plain(", then stop.")), s)
    }

    @Test fun strikethroughAndRule() {
        assertEquals(listOf(Span.Strike("old")), parseInline("~~old~~"))
        assertEquals(listOf(MdBlock.Rule), parseMarkdown("---"))
    }

    @Test fun bulletsStillWorkAroundATable() {
        val b = parseMarkdown("- a\n- b\n\n| X | Y |\n|---|---|\n| 1 | 2 |\n\nafter")
        assertEquals(listOf("Bullet", "Table", "Para"), b.map { it::class.simpleName })
    }

    private val tick = "\u2705"
    private val cross = "\u274C"
    private val warn = "\u26A0\uFE0F"

    @Test fun checklistBecomesTasks() {
        val t = parseMarkdown("- [x] write parser\n- [ ] ship it").single() as MdBlock.Tasks
        assertEquals(listOf(true, false), t.items.map { it.done })
        assertEquals(listOf(Span.Plain("ship it")), t.items[1].spans)
    }

    @Test fun mixedListWithOneCheckboxStaysABulletList() {
        assertTrue(parseMarkdown("- [x] a\n- plain").single() is MdBlock.Bullet)
    }

    @Test fun statusLinesBecomeToneRowsAndDropTheMark() {
        val s = parseMarkdown("$tick Tests pass\n$cross Lint failed\n$warn Two warnings").single() as MdBlock.Status
        assertEquals(listOf(Tone.Ok, Tone.Fail, Tone.Warn), s.items.map { it.tone })
        assertEquals(listOf(Span.Plain("Tests pass")), s.items[0].spans)
    }

    @Test fun bulletsThatAllStartWithAStatusMarkBecomeStatusRows() {
        val s = parseMarkdown("- $tick one\n- $cross two").single() as MdBlock.Status
        assertEquals(listOf(Tone.Ok, Tone.Fail), s.items.map { it.tone })
    }

    @Test fun labelValueBulletsBecomeFacts() {
        val f = parseMarkdown("- **Status:** running\n- **Branch**: main").single() as MdBlock.Facts
        assertEquals(listOf(Span.Plain("Status")), f.items[0].label)
        assertEquals(listOf(Span.Plain("main")), f.items[1].value)
    }

    @Test fun singleLabelledBulletIsNotAFactCard() {
        assertTrue(parseMarkdown("- **Status:** running").single() is MdBlock.Bullet)
    }

    @Test fun tableStatusCellsBecomeBadges() {
        val t = parseMarkdown("| Step | State |\n|---|---|\n| Build | Done |\n| Lint | $cross Failed |\n| Docs | Soon |").single() as MdBlock.Table
        assertEquals(listOf(Span.Badge("Done", Tone.Ok)), t.rows[0][1])
        assertEquals(listOf(Span.Badge("Failed", Tone.Fail)), t.rows[1][1])
        assertEquals(listOf(Span.Plain("Soon")), t.rows[2][1])
        assertEquals(listOf(Span.Plain("Build")), t.rows[0][0])
    }

    @Test fun detailsKeepSummaryAndBody() {
        val d = parseMarkdown("<details>\n<summary>Full log</summary>\n\nline one\n\n- a\n- b\n</details>\nafter").first() as MdBlock.Details
        assertEquals(listOf(Span.Plain("Full log")), d.summary)
        assertEquals(listOf("Para", "Bullet"), d.body.map { it::class.simpleName })
    }

    @Test fun unterminatedDetailsRunToTheEndWhileStreaming() {
        val d = parseMarkdown("<details><summary>More</summary>\ntext so far").single() as MdBlock.Details
        assertEquals(1, d.body.size)
    }

    @Test fun highlightAndImage() {
        assertEquals(listOf(Span.Mark("key point")), parseInline("==key point=="))
        assertEquals(listOf(Span.Link("logo", "https://x.io/a.png")), parseInline("![logo](https://x.io/a.png)"))
    }

    @Test fun comparisonIsNotAHighlight() {
        assertEquals(listOf(Span.Plain("if a == b and c == d")), parseInline("if a == b and c == d"))
    }

    @Test fun repairedTableStillGetsBadges() {
        val t = parseMarkdown("| Item | State | |---|---| | API | Done | | UI | Pending |").single() as MdBlock.Table
        assertEquals(listOf(Span.Badge("Done", Tone.Ok), ), t.rows[0].drop(1))
        assertEquals(listOf(Span.Badge("Pending", Tone.Warn)), t.rows[1].drop(1))
    }

    @Test fun statusMarksInsideASentenceAreFoundByTheMarkPattern() {
        assertEquals(2, STATUS_MARK.findAll("Build $tick and lint $warn").count())
        assertEquals(Tone.Warn, toneOf(warn))
    }
}
