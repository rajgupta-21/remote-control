package dev.remotecontrol.md

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * Property and fuzz tests for the graph parser and layout. Instead of hand-picked examples, these generate many
 * random graphs and messy inputs (with a fixed seed, so a failure always reproduces) and check rules that must
 * hold for every one of them.
 */
class GraphFuzzTest {
    private val eps = 0.5f

    // ---------------------------------------------------------------- invariants

    /** Every rule a layout must follow, whatever the graph. [what] names the case in failure messages. */
    private fun checkLayout(what: String, g: Graph, sizes: List<GSize>, labels: List<GSize?>, l: GLayout) {
        val n = g.nodes.size
        assertEquals("$what: one box per node", n, l.boxes.size)
        assertTrue("$what: finite size ${l.width}x${l.height}", l.width.isFinite() && l.height.isFinite() && l.width > 0 && l.height > 0)
        l.boxes.forEachIndexed { i, b ->
            assertTrue("$what: box $i finite $b", listOf(b.x, b.y, b.w, b.h).all { it.isFinite() })
            assertEquals("$what: box $i keeps its width", sizes[i].w, b.w, eps)
            assertEquals("$what: box $i keeps its height", sizes[i].h, b.h, eps)
            assertTrue("$what: box $i inside the drawing $b in ${l.width}x${l.height}", b.x >= -eps && b.y >= -eps && b.right <= l.width + eps && b.bottom <= l.height + eps)
        }
        for (i in 0 until n) for (j in i + 1 until n) {
            val a = l.boxes[i]; val b = l.boxes[j]
            val overlap = a.x < b.right - eps && b.x < a.right - eps && a.y < b.bottom - eps && b.y < a.bottom - eps
            if (overlap) fail("$what: boxes $i and $j overlap: $a / $b")
        }
        // each node in exactly one layer
        val placed = l.layers.flatten()
        assertEquals("$what: every node in one layer", (0 until n).toList(), placed.sorted())
        // one route per edge, starting at its source box and ending at its target box
        assertEquals("$what: one route per edge", g.edges.indices.toList(), l.routes.map { it.edge }.sorted())
        for (r in l.routes) {
            val e = g.edges[r.edge]
            assertTrue("$what: route ${r.edge} has points", r.points.size >= 2)
            r.points.forEach { p -> assertTrue("$what: route ${r.edge} finite $p", p.x.isFinite() && p.y.isFinite()) }
            if (e.from == e.to) { assertTrue("$what: self-loop ${r.edge} marked", r.selfLoop); continue }
            fun near(p: GPoint, b: GBox) = p.x >= b.x - 2 && p.x <= b.right + 2 && p.y >= b.y - 2 && p.y <= b.bottom + 2
            assertTrue("$what: route ${r.edge} starts at node ${e.from}: ${r.points.first()} vs ${l.boxes[e.from]}", near(r.points.first(), l.boxes[e.from]))
            assertTrue("$what: route ${r.edge} ends at node ${e.to}: ${r.points.last()} vs ${l.boxes[e.to]}", near(r.points.last(), l.boxes[e.to]))
            if (labels.getOrNull(r.edge) != null) assertNotNull("$what: labelled edge ${r.edge} has a label position", r.label)
        }
    }

    /** A parsed graph must be well-formed: unique ids, edges pointing at real nodes, within the node limit. */
    private fun checkParsed(what: String, g: Graph) {
        assertTrue("$what: at most $MAX_GRAPH_NODES nodes", g.nodes.size <= MAX_GRAPH_NODES)
        assertEquals("$what: unique ids", g.nodes.size, g.nodes.map { it.id }.toSet().size)
        g.edges.forEach { e -> assertTrue("$what: edge $e in range", e.from in g.nodes.indices && e.to in g.nodes.indices) }
    }

    private fun sizesFor(g: Graph, rnd: Random? = null) = g.nodes.map { n ->
        if (rnd == null) GSize(40f + 7f * n.label.length.coerceAtMost(30), 32f) else GSize(20f + rnd.nextInt(200), 20f + rnd.nextInt(80))
    }
    private fun labelSizesFor(g: Graph) = g.edges.map { e -> e.label?.let { GSize(8f * it.length.coerceAtMost(30) + 8f, 18f) } }

    // ---------------------------------------------------------------- 1. random graphs

    @Test fun randomGraphsAlwaysGiveAValidDeterministicLayout() {
        val rnd = Random(20261211)
        repeat(400) { case ->
            val n = 2 + rnd.nextInt(if (case % 10 == 0) MAX_GRAPH_NODES - 1 else 15)
            val nodes = List(n) { GraphNode("n$it", "Node $it".repeat(1 + rnd.nextInt(3)), NodeShape.entries[rnd.nextInt(NodeShape.entries.size)]) }
            val edges = List(rnd.nextInt(2 * n + 1)) {
                // includes self-loops, duplicates, back edges (cycles) and long edges
                GraphEdge(rnd.nextInt(n), rnd.nextInt(n), label = if (rnd.nextInt(4) == 0) "lbl$it" else null,
                    line = EdgeLine.entries[rnd.nextInt(EdgeLine.entries.size)], arrow = rnd.nextBoolean(), bothEnds = rnd.nextInt(6) == 0)
            }
            val g = Graph(GraphDir.entries[rnd.nextInt(GraphDir.entries.size)], nodes, edges)
            val sizes = sizesFor(g, rnd)
            val labels = labelSizesFor(g)
            val what = "case $case (n=$n, e=${edges.size}, ${g.dir})"
            val l1 = try { layoutGraph(g, sizes, labels) } catch (t: Throwable) { throw AssertionError("$what: layout threw $t", t) }
            checkLayout(what, g, sizes, labels, l1)
            assertEquals("$what: deterministic", l1, layoutGraph(g, sizes, labels))
        }
    }

    // ---------------------------------------------------------------- 2. streaming prefixes and syntax soup

    private val samples = listOf(
        "mermaid" to """
            graph TD
              A[Phone app] -->|WebSocket| B(Daemon)
              B --> C{Agent busy?}
              C -->|yes| D[Queue prompt]
              C -->|no| E[(Run turn)]
              E -.-> F>Notify]
              D ==> E
              B --- G((Tunnel))
        """.trimIndent(),
        "mermaid" to """
            flowchart LR
              subgraph Phone
                ui[UI] --> store[Store]
              end
              subgraph Computer
                d[rc daemon] --> a[agent]
              end
              store -->|"hello, token"| d
              a --> d & store
              %% a comment
              classDef hot fill:#f96
              class d hot
        """.trimIndent(),
        "dot" to """
            digraph G {
              rankdir=LR;
              node [shape=box, style=rounded];
              start [label="Start 🚀"];
              start -> build [label="push"];
              build -> test -> deploy;
              test -> build [style=dashed, label="fail"];
              deploy -> start;
            }
        """.trimIndent(),
        "" to "login -> home\nhome -> settings\nhome -> profile: tap avatar\nsettings -> home",
    )

    @Test fun everyStreamingPrefixParsesWithoutCrashingAndIsWellFormed() {
        for ((lang, text) in samples) {
            for (end in 0..text.length) {
                val prefix = text.substring(0, end)
                val what = "$lang prefix $end"
                val g = try { parseGraph(lang, prefix) } catch (t: Throwable) { throw AssertionError("$what threw $t\n---\n$prefix", t) } ?: continue
                checkParsed(what, g)
                val sizes = sizesFor(g)
                val labels = labelSizesFor(g)
                checkLayout(what, g, sizes, labels, layoutGraph(g, sizes, labels))
            }
        }
    }

    @Test fun randomSyntaxSoupNeverCrashes() {
        val rnd = Random(7)
        val parts = listOf("A", "B", "node_1", "-->", "---", "-.->", "==>", "<-->", "->", "--", "|", "|x|", "[", "]", "(", ")", "{", "}", "((", "))",
            "\"", ";", "&", "%%", "graph", "flowchart", "TD", "LR", "digraph", "subgraph", "end", "label=", "[label=\"a\"]", "\n", " ", "é", "🚀", "\\", "<br/>", ":::cls")
        val langs = listOf("mermaid", "flowchart", "dot", "graphviz", "", "graph", "text")
        repeat(3000) { i ->
            val text = buildString { repeat(1 + rnd.nextInt(40)) { append(parts[rnd.nextInt(parts.size)]) } }
            val lang = langs[rnd.nextInt(langs.size)]
            val g = try { parseGraph(lang, text) } catch (t: Throwable) { throw AssertionError("soup $i ($lang) threw $t\n---\n$text", t) } ?: return@repeat
            checkParsed("soup $i", g)
            val sizes = sizesFor(g)
            try { layoutGraph(g, sizes, labelSizesFor(g)) } catch (t: Throwable) { throw AssertionError("soup $i layout threw $t\n---\n$text", t) }
        }
    }

    // ---------------------------------------------------------------- 3. real-world shapes

    @Test fun realWorldSamplesParseAndLayOut() {
        for ((lang, text) in samples) {
            val g = parseGraph(lang, text)
            assertNotNull("sample '$lang' parses", g)
            checkParsed("sample '$lang'", g!!)
            val sizes = sizesFor(g)
            val labels = labelSizesFor(g)
            checkLayout("sample '$lang'", g, sizes, labels, layoutGraph(g, sizes, labels))
        }
    }

    @Test fun plainSampleHasExactlyItsFourScreens() {
        val g = parseGraph("", samples.last().second)!!
        assertEquals(listOf("login", "home", "settings", "profile"), g.nodes.map { it.id })
        assertEquals("tap avatar", g.edges.single { g.nodes[it.to].id == "profile" }.label)
    }

    @Test fun moreThanTheNodeLimitFallsBackToTheCodeBlock() {
        val text = "graph TD\n" + (1..MAX_GRAPH_NODES + 5).joinToString("\n") { "n$it --> n${it + 1}" }
        assertEquals(null, parseGraph("mermaid", text))
    }
}
