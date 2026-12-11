package dev.remotecontrol.md

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphTest {
    /** Edges as "from>to" ids, or "from>to:label" when labelled, for short assertions. */
    private fun Graph.edgeIds() = edges.map { e -> "${nodes[e.from].id}>${nodes[e.to].id}" + (e.label?.let { ":$it" } ?: "") }
    private fun Graph.node(id: String) = nodes.single { it.id == id }

    // ---------------------------------------------------------------- Mermaid

    @Test fun mermaidShapesLabelsAndLinks() {
        val g = parseGraph(
            "mermaid",
            """
            flowchart LR
              A[Start] --> B{Is it ok?}
              B -->|Yes| C(Round)
              B -- No --> D((Circle))
              C -.-> E>Flag]
              D ==> E
              E --- A
            """.trimIndent(),
        )!!
        assertEquals(GraphDir.LR, g.dir)
        assertEquals(listOf("A", "B", "C", "D", "E"), g.nodes.map { it.id })
        assertEquals("Start", g.node("A").label)
        assertEquals(NodeShape.Diamond, g.node("B").shape)
        assertEquals("Is it ok?", g.node("B").label)
        assertEquals(NodeShape.Round, g.node("C").shape)
        assertEquals(NodeShape.Circle, g.node("D").shape)
        assertEquals(NodeShape.Flag, g.node("E").shape)
        assertEquals(listOf("A>B", "B>C:Yes", "B>D:No", "C>E", "D>E", "E>A"), g.edgeIds())
        assertEquals(EdgeLine.Dotted, g.edges[3].line)
        assertEquals(EdgeLine.Thick, g.edges[4].line)
        assertFalse(g.edges[5].arrow)
        assertTrue(g.edges[0].arrow)
    }

    @Test fun mermaidChainsFanOutAndSemicolons() {
        val g = parseGraph("mermaid", "graph TD; A --> B --> C; A & B --> D & E")!!
        assertEquals(GraphDir.TD, g.dir)
        assertEquals(listOf("A>B", "B>C", "A>D", "A>E", "B>D", "B>E"), g.edgeIds())
    }

    @Test fun mermaidIgnoresStylingSubgraphsAndComments() {
        val g = parseGraph(
            "mermaid",
            """
            graph TB
              %% a comment
              classDef hot fill:#f96
              subgraph backend [Backend]
                api-gateway["API (v2)"]:::hot --> db[(Postgres)]
              end
              style db fill:#bbf
              click db "https://example.com"
              api-gateway --> cache
            """.trimIndent(),
        )!!
        assertEquals(listOf("api-gateway", "db", "cache"), g.nodes.map { it.id })
        assertEquals("API (v2)", g.node("api-gateway").label)
        assertEquals("Postgres", g.node("db").label)
        assertEquals(listOf("api-gateway>db", "api-gateway>cache"), g.edgeIds())
    }

    @Test fun mermaidBrLabelsBecomeNewLines() {
        val g = parseGraph("mermaid", "graph TD\nA[\"one<br/>two\"] --> B")!!
        assertEquals("one\ntwo", g.node("A").label)
    }

    @Test fun mermaidDirections() {
        assertEquals(GraphDir.BT, parseGraph("mermaid", "graph BT\nA-->B")!!.dir)
        assertEquals(GraphDir.RL, parseGraph("mermaid", "flowchart RL\nA-->B")!!.dir)
        assertEquals(GraphDir.TD, parseGraph("mermaid", "flowchart\nA-->B")!!.dir)
    }

    @Test fun mermaidThatIsNotAFlowchartIsNotAGraph() {
        assertNull(parseGraph("mermaid", "sequenceDiagram\nAlice->>Bob: Hi"))
        assertNull(parseGraph("mermaid", "pie title Pets\n\"Dogs\" : 386"))
    }

    @Test fun flowchartLangWithoutHeaderStillParses() {
        val g = parseGraph("flowchart", "A --> B\nB --> C")!!
        assertEquals(3, g.nodes.size)
    }

    @Test fun graphLangWithMermaidHeader() {
        val g = parseGraph("graph", "graph LR\nX --> Y")!!
        assertEquals(GraphDir.LR, g.dir)
        assertEquals(listOf("X>Y"), g.edgeIds())
    }

    @Test fun unterminatedNodeWhileStreamingSkipsOnlyThatLine() {
        val g = parseGraph("mermaid", "graph TD\nA --> B\nB --> C[Half writ")!!
        assertEquals(listOf("A>B"), g.edgeIds())
    }

    // ---------------------------------------------------------------- DOT

    @Test fun dotDigraphWithLabelsAndRankdir() {
        val g = parseGraph(
            "dot",
            """
            digraph G {
              rankdir=LR;
              node [shape=box];
              // a comment
              a [label="Load config"];
              b [shape=diamond, label="Valid?"]
              a -> b -> c;
              b -> d [label="no", style=dashed];
            }
            """.trimIndent(),
        )!!
        assertEquals(GraphDir.LR, g.dir)
        assertEquals("Load config", g.node("a").label)
        assertEquals(NodeShape.Diamond, g.node("b").shape)
        assertEquals(listOf("a>b", "b>c", "b>d:no"), g.edgeIds())
        assertEquals(EdgeLine.Dotted, g.edges[2].line)
        assertTrue(g.edges.all { it.arrow })
    }

    @Test fun dotUndirectedGraphHasNoArrows() {
        val g = parseGraph("graphviz", "graph { \"New York\" -- Boston; Boston -- Albany }")!!
        assertEquals(listOf("New York>Boston", "Boston>Albany"), g.edgeIds())
        assertTrue(g.edges.none { it.arrow })
    }

    @Test fun unlabelledBlockWithDigraphIsDot() {
        val g = parseGraph("", "digraph {\n x -> y\n}")!!
        assertEquals(listOf("x>y"), g.edgeIds())
    }

    // ---------------------------------------------------------------- plain arrows

    @Test fun plainArrowLines() {
        val g = parseGraph("graph", "Client -> API\nAPI --> Database: SQL\nAPI → Cache")!!
        assertEquals(listOf("Client>API", "API>Database:SQL", "API>Cache"), g.edgeIds())
    }

    @Test fun plainChainsInAnUnlabelledBlock() {
        val g = parseGraph("", "Request → Router → Handler → Response")!!
        assertEquals(4, g.nodes.size)
        assertEquals(3, g.edges.size)
    }

    @Test fun plainPipeLabelAndBullets() {
        val g = parseGraph("", "- A -->|ok| B\n- B -> C")!!
        assertEquals(listOf("A>B:ok", "B>C"), g.edgeIds())
    }

    @Test fun codeIsNotMistakenForAGraph() {
        assertNull(parseGraph("", "fn main() -> i32 {\n  0\n}"))
        assertNull(parseGraph("", "val f = { x: Int -> x + 1 }"))
        assertNull(parseGraph("", "a -> b\nthis line has no arrow"))
        assertNull(parseGraph("kotlin", "A -> B"))
        assertNull(parseGraph("", "lrwxrwxrwx 1 root root 7 Jan 1 bin -> usr/bin"))
    }

    @Test fun tooSmallFallsBack() {
        assertNull(parseGraph("mermaid", "graph TD\nA"))
        assertNull(parseGraph("graph", "just words"))
        assertNull(parseGraph("dot", "digraph { a }"))
    }

    @Test fun selfLoopCountsAsAnEdge() {
        val g = parseGraph("mermaid", "graph TD\nA --> A\nA --> B")!!
        assertEquals(listOf("A>A", "A>B"), g.edgeIds())
    }

    // ---------------------------------------------------------------- layout

    private fun sizes(g: Graph) = g.nodes.map { GSize(40f + it.label.length * 6f, 28f) }

    private fun assertNoOverlap(l: GLayout) {
        for (i in l.boxes.indices) for (j in i + 1 until l.boxes.size) {
            val a = l.boxes[i]; val b = l.boxes[j]
            val apart = a.right <= b.x || b.right <= a.x || a.bottom <= b.y || b.bottom <= a.y
            assertTrue("boxes $i and $j overlap: $a $b", apart)
        }
    }

    private fun assertInside(l: GLayout) {
        for (b in l.boxes) assertTrue("$b outside ${l.width}x${l.height}", b.x >= 0 && b.y >= 0 && b.right <= l.width + 0.01f && b.bottom <= l.height + 0.01f)
    }

    @Test fun chainTopDownIsOneNodePerLayer() {
        val g = parseGraph("graph", "A -> B -> C -> D")!!
        val l = layoutGraph(g, sizes(g))
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(3)), l.layers)
        for (i in 0 until 3) assertTrue(l.boxes[i].bottom < l.boxes[i + 1].y)
        assertNoOverlap(l)
        assertInside(l)
    }

    @Test fun leftToRightRunsSideways() {
        val g = parseGraph("mermaid", "graph LR\nA --> B --> C")!!
        val l = layoutGraph(g, sizes(g))
        assertTrue(l.boxes[0].right < l.boxes[1].x)
        assertTrue(l.boxes[1].right < l.boxes[2].x)
        assertTrue(l.width > l.height)
    }

    @Test fun bottomToTopIsFlipped() {
        val g = parseGraph("mermaid", "graph BT\nA --> B")!!
        val l = layoutGraph(g, sizes(g))
        assertTrue(l.boxes[0].y > l.boxes[1].bottom)
        // the arrow ends at B, pointing up
        val r = l.routes.single()
        assertTrue(r.points.first().y > r.points.last().y)
    }

    @Test fun cyclesAreBrokenAndEveryNodePlaced() {
        val g = parseGraph("graph", "A -> B\nB -> C\nC -> A\nC -> D")!!
        val l = layoutGraph(g, sizes(g))
        assertEquals(4, l.layers.flatten().sorted().size)
        assertEquals((0 until 4).toList(), l.layers.flatten().sorted())
        assertNoOverlap(l)
        // the back edge C -> A still starts at C and ends at A
        val back = l.routes.single { it.edge == 2 }
        val c = l.boxes[2]; val a = l.boxes[0]
        assertTrue(back.points.first().y >= c.y && back.points.first().y <= c.bottom)
        assertTrue(back.points.last().y >= a.y && back.points.last().y <= a.bottom)
    }

    @Test fun longEdgesBendAroundNodes() {
        // A -> D skips two layers, so it gets dummies and more than two points
        val g = parseGraph("graph", "A -> B -> C -> D\nA -> D")!!
        val l = layoutGraph(g, sizes(g))
        val long = l.routes.single { it.edge == 3 }
        assertEquals(6, long.points.size)
        assertNoOverlap(l)
    }

    @Test fun lateSourceIsPulledNextToItsChild() {
        val g = parseGraph("graph", "A -> B -> C -> D\nX -> D")!!
        val l = layoutGraph(g, sizes(g))
        val x = g.nodes.indexOfFirst { it.id == "X" }
        assertTrue(x in l.layers[2])
    }

    @Test fun barycenterRemovesAvoidableCrossings() {
        // drawn in input order, a1->b2 and a2->b1 would cross
        val g = parseGraph("graph", "r -> a1\nr -> a2\na1 -> b2\na2 -> b1\nr -> b1\nr -> b2")!!
        val l = layoutGraph(g, sizes(g))
        val ids = g.nodes.map { it.id }
        fun x(id: String) = l.boxes[ids.indexOf(id)].cx
        assertEquals(x("a1") < x("a2"), x("b2") < x("b1"))
        assertNoOverlap(l)
    }

    @Test fun wideFanOutHasNoOverlapAndIsDeterministic() {
        val src = (1..12).joinToString("\n") { "root -> child$it" } + "\n" + (1..12).joinToString("\n") { "child$it -> leaf${it % 4}" }
        val g = parseGraph("graph", src)!!
        val l1 = layoutGraph(g, sizes(g))
        val l2 = layoutGraph(g, sizes(g))
        assertEquals(l1, l2)
        assertNoOverlap(l1)
        assertInside(l1)
    }

    @Test fun edgeLabelsGetRoomAndAPosition() {
        val g = parseGraph("mermaid", "graph TD\nA -->|a long label| B")!!
        val plain = layoutGraph(g, sizes(g))
        val labelled = layoutGraph(g, sizes(g), listOf(GSize(90f, 18f)))
        assertTrue(labelled.height > plain.height)
        val p = labelled.routes.single().label
        assertNotNull(p)
        assertTrue(p!!.y > labelled.boxes[0].bottom && p.y < labelled.boxes[1].y)
    }

    @Test fun selfLoopHasACurveBesideTheNode() {
        val g = parseGraph("mermaid", "graph TD\nA --> A\nA --> B")!!
        val l = layoutGraph(g, sizes(g))
        val loop = l.routes.single { it.selfLoop }
        assertEquals(4, loop.points.size)
        assertTrue(loop.points[1].x > l.boxes[0].right)
        assertTrue(l.width >= loop.points[1].x)
    }

    @Test fun selfLoopInLeftToRightSitsAboveWithItsLabelInside() {
        val g = parseGraph("mermaid", "graph LR\nA -->|retry| A\nA --> B")!!
        val l = layoutGraph(g, sizes(g), listOf(GSize(40f, 16f), null))
        val loop = l.routes.single { it.selfLoop }
        assertTrue(loop.points[1].y < l.boxes[0].y)
        assertTrue(loop.points[1].y >= 0f)
        assertTrue(loop.label!!.y - 8f >= 0f)
        assertInside(l)
    }

    @Test fun disconnectedPartsAreAllPlaced() {
        val g = parseGraph("graph", "A -> B\nC -> D\nE -> F")!!
        val l = layoutGraph(g, sizes(g))
        assertEquals(6, l.layers.flatten().size)
        assertNoOverlap(l)
        assertInside(l)
    }

    @Test fun eightyNodeGraphLaysOutQuickly() {
        val src = (0 until 79).joinToString("\n") { "n$it -> n${it + 1}" } + "\n" + (0 until 70 step 3).joinToString("\n") { "n$it -> n${it + 7}" }
        val g = parseGraph("graph", src)!!
        val t0 = System.nanoTime()
        val l = layoutGraph(g, sizes(g))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertNoOverlap(l)
        assertTrue("took $ms ms", ms < 500)
    }
}
