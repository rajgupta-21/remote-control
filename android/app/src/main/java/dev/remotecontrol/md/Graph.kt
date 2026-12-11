package dev.remotecontrol.md

/**
 * Turns a fenced code block that describes a graph (boxes joined by arrows) into nodes and edges, and lays them out.
 *
 * Three kinds of text are understood:
 *  - Mermaid flowcharts: ```` ```mermaid ```` with `graph TD` / `flowchart LR` and lines such as `A[Start] -->|yes| B{Ok?}`.
 *  - Graphviz DOT: ```` ```dot ```` with `digraph { a -> b [label="x"] }`.
 *  - Plain arrow lines in a ```` ```graph ```` or unlabelled block: `A -> B`, `A --> B: label`, `A → B → C`.
 *
 * Everything here is plain Kotlin with no Android types, so it is unit-tested. [GraphBlock] measures the text and draws.
 * When the text is not a graph (or has fewer than 2 nodes or no edges) [parseGraph] returns null and the block
 * is shown as normal code.
 */
enum class GraphDir {
    TD, BT, LR, RL;
    val horizontal: Boolean get() = this == LR || this == RL
}

enum class NodeShape { Box, Round, Diamond, Circle, Flag }

enum class EdgeLine { Solid, Dotted, Thick }

data class GraphNode(val id: String, val label: String, val shape: NodeShape = NodeShape.Box)

/** [from] and [to] are indexes into [Graph.nodes]. [arrow] is false for a plain line (`---`, DOT `graph`). */
data class GraphEdge(
    val from: Int,
    val to: Int,
    val label: String? = null,
    val line: EdgeLine = EdgeLine.Solid,
    val arrow: Boolean = true,
    val bothEnds: Boolean = false,
)

data class Graph(val dir: GraphDir, val nodes: List<GraphNode>, val edges: List<GraphEdge>)

/** Above this a drawing stops being readable on a phone; the code block is more useful. */
internal const val MAX_GRAPH_NODES = 80
private const val MAX_GRAPH_SOURCE = 20_000

private val MERMAID_LANGS = setOf("mermaid", "flowchart")
private val DOT_LANGS = setOf("dot", "graphviz", "gv")
/** Blocks that are tried as plain arrow lines. "" is a fence with no language. */
private val PLAIN_LANGS = setOf("", "graph", "flow", "text", "txt", "plain", "plaintext")
/** Languages that may hold a graph at all. Used to skip work for ordinary code. */
internal val GRAPH_LANGS = MERMAID_LANGS + DOT_LANGS + PLAIN_LANGS

private val MERMAID_HEAD = Regex("^(?:graph|flowchart)(?:\\s+(TD|TB|BT|LR|RL))?$", RegexOption.IGNORE_CASE)
private val DOT_HEAD = Regex("^\\s*(strict\\s+)?(di)?graph\\b[^{\\n]*\\{", RegexOption.IGNORE_CASE)

/** The graph in a fenced block with language [lang], or null if the block is not a graph. */
fun parseGraph(lang: String, text: String): Graph? {
    val l = lang.trim().lowercase().substringBefore(' ').substringBefore('{')
    if (l !in GRAPH_LANGS || text.isBlank() || text.length > MAX_GRAPH_SOURCE) return null
    val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("%%") }.orEmpty()
    val firstStatement = first.substringBefore(';').trim()
    return when {
        l in DOT_LANGS -> parseDot(text)
        l in MERMAID_LANGS -> parseMermaid(text, headerRequired = l == "mermaid")
        MERMAID_HEAD.matches(firstStatement) -> parseMermaid(text, headerRequired = true)
        DOT_HEAD.containsMatchIn(first) -> parseDot(text)
        else -> parsePlainArrows(text)
    }
}

// ---------------------------------------------------------------- shared helpers

private class GraphBuilder {
    private val ids = HashMap<String, Int>()
    val nodes = ArrayList<GraphNode>()
    val edges = ArrayList<GraphEdge>()

    /** The index of node [id], adding it the first time. A later label or shape replaces the earlier one. */
    fun node(id: String, label: String? = null, shape: NodeShape? = null): Int {
        val i = ids[id]
        if (i == null) {
            ids[id] = nodes.size
            nodes += GraphNode(id, label?.takeIf { it.isNotBlank() } ?: id, shape ?: NodeShape.Box)
            return nodes.size - 1
        }
        if (!label.isNullOrBlank() || shape != null) nodes[i] = nodes[i].copy(label = label?.takeIf { it.isNotBlank() } ?: nodes[i].label, shape = shape ?: nodes[i].shape)
        return i
    }

    fun build(dir: GraphDir): Graph? =
        if (nodes.size >= 2 && edges.isNotEmpty() && nodes.size <= MAX_GRAPH_NODES) Graph(dir, nodes.toList(), edges.toList()) else null
}

private val BR = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val TAG = Regex("<[^>]+>")
private val FA_ICON = Regex("fa[bsr]?:fa-[\\w-]+\\s*")

/** Label text as a reader should see it: `<br>` becomes a new line, other HTML and quotes are dropped. */
internal fun cleanLabel(raw: String): String {
    var s = raw.trim()
    if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) s = s.substring(1, s.length - 1)
    if (s.length >= 2 && s.startsWith('`') && s.endsWith('`')) s = s.substring(1, s.length - 1)
    s = s.replace(BR, "\n").replace(TAG, "").replace(FA_ICON, "")
        .replace("#quot;", "\"").replace("&quot;", "\"").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("**", "")
    return s.lines().joinToString("\n") { it.trim() }.trim()
}

/** Splits [s] at any of [seps], except inside quotes or brackets. */
private fun splitOutside(s: String, seps: String): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var depth = 0
    var quote = false
    for (c in s) {
        when {
            c == '"' -> { quote = !quote; cur.append(c) }
            quote -> cur.append(c)
            c == '[' || c == '(' -> { depth++; cur.append(c) }
            (c == ']' || c == ')') && depth > 0 -> { depth--; cur.append(c) }
            depth == 0 && c in seps -> { out += cur.toString(); cur.setLength(0) }
            else -> cur.append(c)
        }
    }
    out += cur.toString()
    return out
}

// ---------------------------------------------------------------- Mermaid

private val MERMAID_SKIP = Regex("^(?:classDef|class|style|linkStyle|click|direction|subgraph|end|accTitle|accDescr|title)\\b", RegexOption.IGNORE_CASE)

/** `-->`, `--->`, `---`, `==>`, `===`, `-.->`, `-.-`, `~~~`, each optionally starting with `<` (arrows at both ends). */
private val LINK = Regex("^(<)?(-{2,}>|-{3,}|={2,}>|={3,}|-\\.+->|-\\.+-|~{3,})")
/** `-- text -->`, `== text ==>`, `-. text .->` */
private val LINK_TEXT = Regex("^(<)?(--|==|-\\.)\\s*([^\\s>|\\-=.][^|>]*?)\\s*(-{2,}>|-{3,}|={2,}>|={3,}|\\.+-+>|\\.+-+)")

private class Link(val label: String?, val line: EdgeLine, val arrow: Boolean, val both: Boolean, val invisible: Boolean)

private class NodeRef(val id: String, val label: String?, val shape: NodeShape?)

/** Openers longest first, so `((` wins over `(`. Each has the closers it accepts. */
private val SHAPES: List<Triple<String, List<String>, NodeShape>> = listOf(
    Triple("(((", listOf(")))"), NodeShape.Circle),
    Triple("((", listOf("))"), NodeShape.Circle),
    Triple("([", listOf("])"), NodeShape.Round),
    Triple("[[", listOf("]]"), NodeShape.Box),
    Triple("[(", listOf(")]"), NodeShape.Box),
    Triple("[/", listOf("/]", "\\]"), NodeShape.Box),
    Triple("[\\", listOf("\\]", "/]"), NodeShape.Box),
    Triple("{{", listOf("}}"), NodeShape.Round),
    Triple("(", listOf(")"), NodeShape.Round),
    Triple("[", listOf("]"), NodeShape.Box),
    Triple("{", listOf("}"), NodeShape.Diamond),
    Triple(">", listOf("]"), NodeShape.Flag),
)

private class Cursor(val s: String) {
    var i = 0
    val done get() = i >= s.length
    fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
    fun rest() = s.substring(i)
}

internal fun parseMermaid(text: String, headerRequired: Boolean): Graph? {
    val statements = text.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("%%") }
        .flatMap { splitOutside(it, ";") }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (statements.isEmpty()) return null
    var dir = GraphDir.TD
    var body = statements
    val head = MERMAID_HEAD.matchEntire(statements[0])
    if (head != null) {
        dir = when (head.groupValues[1].uppercase()) { "LR" -> GraphDir.LR; "RL" -> GraphDir.RL; "BT" -> GraphDir.BT; else -> GraphDir.TD }
        body = statements.drop(1)
    } else if (headerRequired) return null // a sequence diagram, a pie chart, ...: not something we draw
    val b = GraphBuilder()
    for (st in body) {
        if (MERMAID_SKIP.containsMatchIn(st)) continue
        mermaidStatement(st, b) // a line we cannot read is skipped; the rest of the chart still shows
    }
    return b.build(dir)
}

/** One statement: `A`, `A[x] --> B`, `A & B --> C --> D`. Nothing is added unless the whole statement reads cleanly. */
private fun mermaidStatement(st: String, b: GraphBuilder): Boolean {
    val c = Cursor(st)
    val groups = ArrayList<List<NodeRef>>()
    val links = ArrayList<Link>()
    groups += readGroup(c) ?: return false
    while (true) {
        c.ws()
        if (c.done) break
        links += readLink(c) ?: return false
        c.ws()
        groups += readGroup(c) ?: return false
    }
    val idx = groups.map { g -> g.map { b.node(it.id, it.label, it.shape) } }
    links.forEachIndexed { k, link ->
        if (link.invisible) return@forEachIndexed
        for (f in idx[k]) for (t in idx[k + 1]) b.edges += GraphEdge(f, t, link.label, link.line, link.arrow, link.both)
    }
    return true
}

private fun readGroup(c: Cursor): List<NodeRef>? {
    val out = ArrayList<NodeRef>()
    while (true) {
        out += readNode(c) ?: return null
        c.ws()
        if (!c.done && c.s[c.i] == '&') { c.i++; continue }
        return out
    }
}

private fun isIdChar(ch: Char) = ch.isLetterOrDigit() || ch == '_'

private fun readNode(c: Cursor): NodeRef? {
    c.ws()
    val start = c.i
    while (!c.done) {
        val ch = c.s[c.i]
        if (isIdChar(ch)) { c.i++; continue }
        // a hyphen or dot inside a name ("api-gateway"), but not the start of a link ("A-->B", "A-.->B")
        if ((ch == '-' || ch == '.') && c.i > start && c.i + 1 < c.s.length && isIdChar(c.s[c.i + 1])) { c.i++; continue }
        break
    }
    if (c.i == start) return null
    val id = c.s.substring(start, c.i)
    var label: String? = null
    var shape: NodeShape? = null
    for ((open, closers, sh) in SHAPES) {
        if (!c.s.startsWith(open, c.i)) continue
        val from = c.i + open.length
        var k = from
        while (k < c.s.length && c.s[k] == ' ') k++
        val searchFrom = if (k < c.s.length && c.s[k] == '"') { // a quoted label may hold brackets
            val q = c.s.indexOf('"', k + 1)
            if (q < 0) return null
            q + 1
        } else from
        val hit = closers.map { it to c.s.indexOf(it, searchFrom) }.filter { it.second >= 0 }.minByOrNull { it.second } ?: return null
        label = cleanLabel(c.s.substring(from, hit.second))
        shape = sh
        c.i = hit.second + hit.first.length
        break
    }
    if (c.s.startsWith(":::", c.i)) { // a class name: drop it
        c.i += 3
        while (!c.done && (isIdChar(c.s[c.i]) || c.s[c.i] == '-')) c.i++
    }
    return NodeRef(id, label, shape)
}

private fun readLink(c: Cursor): Link? {
    val rest = c.rest()
    var label: String? = null
    val token: String
    val both: Boolean
    val plain = LINK.find(rest)
    if (plain != null) {
        token = plain.groupValues[2]
        both = plain.groupValues[1].isNotEmpty()
        c.i += plain.value.length
    } else {
        val withText = LINK_TEXT.find(rest) ?: return null
        token = withText.groupValues[2] + withText.groupValues[4]
        both = withText.groupValues[1].isNotEmpty()
        label = cleanLabel(withText.groupValues[3])
        c.i += withText.value.length
    }
    c.ws()
    if (!c.done && c.s[c.i] == '|') {
        val end = c.s.indexOf('|', c.i + 1)
        if (end < 0) return null
        label = cleanLabel(c.s.substring(c.i + 1, end))
        c.i = end + 1
    }
    val line = when { token.contains('.') -> EdgeLine.Dotted; token.contains('=') -> EdgeLine.Thick; else -> EdgeLine.Solid }
    return Link(label?.takeIf { it.isNotEmpty() }, line, token.endsWith('>'), both && token.endsWith('>'), token.startsWith('~'))
}

// ---------------------------------------------------------------- Graphviz DOT

private val DOT_LINE_COMMENT = Regex("(?m)^\\s*#.*$|//[^\\n\"]*$", RegexOption.MULTILINE)
private val DOT_BLOCK_COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
private val DOT_ATTR = Regex("([\\w.]+)\\s*=\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|<[^>]*>|[^,;\\s\\]]+)")
private val DOT_SETTING = Regex("^([\\w.]+)\\s*=\\s*\"?([^\"]*)\"?$")
private val DOT_SKIP = Regex("^(?:node|edge|graph)\\s*(\\[|$)|^subgraph\\b|^strict\\b", RegexOption.IGNORE_CASE)

internal fun parseDot(text: String): Graph? {
    var s = text.replace(DOT_BLOCK_COMMENT, " ").replace(DOT_LINE_COMMENT, "")
    val head = DOT_HEAD.find(s)
    val directed: Boolean
    if (head != null) {
        directed = head.groupValues[2].isNotEmpty()
        s = s.substring(head.range.last + 1)
        val end = s.lastIndexOf('}')
        if (end >= 0) s = s.substring(0, end)
    } else directed = s.contains("->")
    val b = GraphBuilder()
    var dir = GraphDir.TD
    for (raw in splitOutside(s, ";\n{}")) {
        val st = raw.trim()
        if (st.isEmpty()) continue
        if (st.startsWith("graph", ignoreCase = true) || st.startsWith("[")) {
            Regex("rankdir\\s*=\\s*\"?(\\w+)", RegexOption.IGNORE_CASE).find(st)?.let { dir = dotDir(it.groupValues[1], dir) }
        }
        if (DOT_SKIP.containsMatchIn(st)) continue
        if (!st.contains("->") && !st.contains("--")) {
            val m = DOT_SETTING.matchEntire(st)
            if (m != null) {
                if (m.groupValues[1].equals("rankdir", true)) dir = dotDir(m.groupValues[2], dir)
                continue
            }
        }
        val bracket = indexOutsideQuotes(st, '[')
        val attrs = if (bracket >= 0) dotAttrs(st.substring(bracket + 1, st.lastIndexOf(']').takeIf { it > bracket } ?: st.length)) else emptyMap()
        val body = if (bracket >= 0) st.substring(0, bracket) else st
        val parts = splitDotEdge(body).map { dotId(it) }
        if (parts.any { it.isEmpty() }) continue
        if (parts.size == 1) {
            b.node(parts[0], attrs["label"]?.let { cleanLabel(it) }, dotShape(attrs["shape"]))
            continue
        }
        val idx = parts.map { b.node(it) }
        val style = attrs["style"].orEmpty().lowercase()
        val line = when { "dash" in style || "dot" in style -> EdgeLine.Dotted; "bold" in style -> EdgeLine.Thick; else -> EdgeLine.Solid }
        val dirAttr = attrs["dir"]?.lowercase()
        val arrow = if (dirAttr == "none") false else directed || dirAttr == "forward" || dirAttr == "both"
        val label = (attrs["label"] ?: attrs["xlabel"])?.let { cleanLabel(it) }?.takeIf { it.isNotEmpty() }
        for (k in 0 until idx.size - 1) b.edges += GraphEdge(idx[k], idx[k + 1], label, line, arrow, dirAttr == "both")
    }
    return b.build(dir)
}

private fun dotDir(v: String, fallback: GraphDir) = when (v.uppercase()) {
    "LR" -> GraphDir.LR; "RL" -> GraphDir.RL; "BT" -> GraphDir.BT; "TB", "TD" -> GraphDir.TD; else -> fallback
}

private fun dotShape(v: String?): NodeShape? = when (v?.lowercase()) {
    null -> null
    "diamond", "mdiamond" -> NodeShape.Diamond
    "circle", "doublecircle", "point" -> NodeShape.Circle
    "ellipse", "oval", "egg" -> NodeShape.Round
    else -> NodeShape.Box
}

private fun indexOutsideQuotes(s: String, ch: Char): Int {
    var quote = false
    s.forEachIndexed { i, c -> if (c == '"') quote = !quote else if (!quote && c == ch) return i }
    return -1
}

private fun splitDotEdge(s: String): List<String> {
    val out = ArrayList<String>()
    var quote = false
    var last = 0
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '"') quote = !quote
        else if (!quote && i + 1 < s.length && c == '-' && (s[i + 1] == '>' || s[i + 1] == '-')) {
            out += s.substring(last, i); i += 2; last = i; continue
        }
        i++
    }
    out += s.substring(last)
    return out
}

/** A node name: quotes removed, `:port` dropped. */
private fun dotId(raw: String): String {
    val t = raw.trim()
    if (t.startsWith('"')) {
        val end = t.indexOf('"', 1)
        return if (end > 0) t.substring(1, end).replace("\\n", " ") else t.drop(1)
    }
    return t.substringBefore(':').trim()
}

private fun dotAttrs(s: String): Map<String, String> = DOT_ATTR.findAll(s).associate { m ->
    val v = m.groupValues[3].ifEmpty { m.groupValues[2].removeSurrounding("\"") }
    m.groupValues[1].lowercase() to v.replace("\\n", "\n").replace("\\l", "\n").replace("\\r", "\n").replace("\\\"", "\"")
}

// ---------------------------------------------------------------- plain arrows

/** `->`, `-->`, `=>`, `==>`, `→` (and friends), each with an optional `|label|` after it. */
private val PLAIN_ARROW = Regex("\\s*(?:<-+>|-+>|=+>|\u2192|\u27F6|\u2794|\u21D2|\u279C)(?:\\|([^|]*)\\|)?\\s*")
private val LIST_MARK = Regex("^(?:[-*+]|\\d+[.)])\\s+")
private val PLAIN_BAD = Regex("[{}();=`<>\"']")
private val PLAIN_WITH_LABEL = Regex("^([\\w.-]+)\\[([^\\]]+)]$")

/**
 * Every non-blank line must be `name -> name [-> name …]` with an optional `: label` (or `|label|`) for the last arrow.
 * Names are short and free of code characters, so a block of real code is never mistaken for a graph.
 */
internal fun parsePlainArrows(text: String): Graph? {
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
    if (lines.isEmpty() || lines.size > 200) return null
    val b = GraphBuilder()
    for (raw in lines) {
        val line = raw.replace(LIST_MARK, "")
        val arrows = PLAIN_ARROW.findAll(line).toList()
        if (arrows.isEmpty()) return null
        val parts = ArrayList<String>()
        val labels = ArrayList<String?>()
        var last = 0
        for (a in arrows) {
            parts += line.substring(last, a.range.first)
            labels += a.groupValues[1].trim().takeIf { it.isNotEmpty() }
            last = a.range.last + 1
        }
        var tail = line.substring(last)
        val colon = tail.indexOf(':')
        if (colon >= 0) {
            tail.substring(colon + 1).trim().takeIf { it.isNotEmpty() }?.let { labels[labels.size - 1] = it }
            tail = tail.substring(0, colon)
        }
        parts += tail
        val refs = parts.map { plainNode(it) ?: return null }
        val idx = refs.map { (id, label) -> b.node(id, label) }
        for (k in 0 until idx.size - 1) b.edges += GraphEdge(idx[k], idx[k + 1], labels[k])
    }
    return b.build(GraphDir.TD)
}

/** A plain node name, or null if it does not look like one. `A[Some label]` gives an id and a label. */
private fun plainNode(raw: String): Pair<String, String?>? {
    val t = raw.trim()
    PLAIN_WITH_LABEL.matchEntire(t)?.let { return it.groupValues[1] to cleanLabel(it.groupValues[2]) }
    if (t.isEmpty() || t.length > 48 || PLAIN_BAD.containsMatchIn(t) || t.endsWith(',')) return null
    if (t.split(Regex("\\s+")).size > 6) return null
    return t to null
}

// ================================================================ layout

data class GSize(val w: Float, val h: Float)
data class GPoint(val x: Float, val y: Float)
data class GBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right get() = x + w
    val bottom get() = y + h
    val cx get() = x + w / 2
    val cy get() = y + h / 2
}

/**
 * The drawn path of edge [edge]: a polyline through [points], first point at the source node, last at the target
 * (where the arrowhead goes). [label] is the centre of the edge label, if any. A [selfLoop] is drawn as one
 * cubic curve with points[1] and points[2] as its control points.
 */
data class GRoute(val edge: Int, val points: List<GPoint>, val label: GPoint?, val selfLoop: Boolean = false)

/** [layers] lists the real node indexes in each layer, in their final order (handy for tests and debugging). */
data class GLayout(val boxes: List<GBox>, val routes: List<GRoute>, val width: Float, val height: Float, val layers: List<List<Int>>)

/**
 * A layered ("Sugiyama-lite") layout:
 *  1. Cycles are broken by reversing back edges found by a depth-first search (they are drawn pointing back up).
 *  2. Longest-path layering: a node sits one layer below its lowest parent. A source with children is pulled down
 *     next to them, so its edge stays short.
 *  3. An edge that spans several layers gets an invisible "dummy" node in each layer it crosses, so it bends
 *     around nodes instead of through them.
 *  4. Nodes in each layer are ordered by the average position of their neighbours (barycenter), sweeping down and
 *     up a few times and keeping the order with the fewest crossings.
 *  5. Each node is pulled toward its neighbours while keeping a minimum gap (isotonic regression, so no overlap).
 *
 * Sizes and gaps are in pixels; the result is too. Pure and deterministic.
 */
fun layoutGraph(
    g: Graph,
    nodeSizes: List<GSize>,
    labelSizes: List<GSize?> = emptyList(),
    nodeGap: Float = 24f,
    rankGap: Float = 40f,
    margin: Float = 8f,
): GLayout {
    val n = g.nodes.size
    require(nodeSizes.size == n) { "one size per node" }
    val hor = g.dir.horizontal
    fun mainOf(s: GSize) = if (hor) s.w else s.h
    fun crossOf(s: GSize) = if (hor) s.h else s.w
    fun labelOf(e: Int) = labelSizes.getOrNull(e)

    // ---- 1. break cycles
    val out = List(n) { ArrayList<Int>() } // edge indexes leaving each node (self-loops left out)
    val inDeg = IntArray(n)
    g.edges.forEachIndexed { k, e -> if (e.from != e.to) { out[e.from] += k; inDeg[e.to]++ } }
    val reversed = BooleanArray(g.edges.size)
    val state = IntArray(n) // 0 new, 1 on the DFS stack, 2 done
    fun dfs(u: Int) {
        state[u] = 1
        for (k in out[u]) {
            val v = g.edges[k].to
            when (state[v]) { 1 -> reversed[k] = true; 0 -> dfs(v) }
        }
        state[u] = 2
    }
    (0 until n).filter { inDeg[it] == 0 }.forEach { if (state[it] == 0) dfs(it) }
    (0 until n).forEach { if (state[it] == 0) dfs(it) }

    // DAG edges: (upper, lower, original edge index)
    class DEdge(val a: Int, val b: Int, val e: Int)
    val dag = g.edges.indices.filter { g.edges[it].from != g.edges[it].to }.map { k ->
        val e = g.edges[k]
        if (reversed[k]) DEdge(e.to, e.from, k) else DEdge(e.from, e.to, k)
    }

    // ---- 2. longest-path layering (Kahn's order, lowest index first, so it is deterministic)
    val preds = List(n) { ArrayList<Int>() }
    val succs = List(n) { ArrayList<Int>() }
    dag.forEach { preds[it.b] += it.a; succs[it.a] += it.b }
    val layer = IntArray(n)
    val indeg = IntArray(n) { preds[it].size }
    val ready = java.util.PriorityQueue<Int>()
    (0 until n).filter { indeg[it] == 0 }.forEach { ready += it }
    val topo = ArrayList<Int>()
    while (ready.isNotEmpty()) {
        val u = ready.poll()!!
        topo += u
        for (v in succs[u]) { layer[v] = maxOf(layer[v], layer[u] + 1); if (--indeg[v] == 0) ready += v }
    }
    // a source sits just above its highest child, so "X -> D" does not stretch from the top of a deep chart
    for (u in topo.reversed()) if (preds[u].isEmpty() && succs[u].isNotEmpty()) layer[u] = succs[u].minOf { layer[it] } - 1
    val layerCount = (layer.maxOrNull() ?: 0) + 1

    // ---- 3. virtual nodes: 0 until n are real, the rest are dummies on long edges
    val vLayer = ArrayList<Int>(layer.toList())
    val vCross = ArrayList<Float>(nodeSizes.map { crossOf(it) })
    val chains = ArrayList<List<Int>>() // per dag edge: virtual nodes from upper to lower
    for (d in dag) {
        val chain = arrayListOf(d.a)
        val span = layer[d.b] - layer[d.a]
        val mid = (span - 2) / 2 // the same dummy the label point below picks
        for (s in 1 until span) {
            val lbl = labelOf(d.e)
            vLayer += layer[d.a] + s
            vCross += if (lbl != null && s - 1 == mid) crossOf(lbl) else 2f // the middle dummy holds the label
            chain += vLayer.size - 1
        }
        chain += d.b
        chains += chain
    }
    val vn = vLayer.size
    val up = List(vn) { ArrayList<Int>() }
    val down = List(vn) { ArrayList<Int>() }
    for (c in chains) for (k in 0 until c.size - 1) { down[c[k]] += c[k + 1]; up[c[k + 1]] += c[k] }

    // ---- 4. ordering within layers
    var layers: List<MutableList<Int>> = List(layerCount) { l -> (0 until vn).filter { vLayer[it] == l }.toMutableList() }
    val pos = IntArray(vn)
    fun index() = layers.forEach { ly -> ly.forEachIndexed { i, v -> pos[v] = i } }
    index()
    fun crossings(): Int {
        var total = 0
        for (l in 0 until layerCount - 1) {
            val segs = layers[l].flatMap { a -> down[a].map { b -> pos[a] to pos[b] } }
            for (i in segs.indices) for (j in i + 1 until segs.size) {
                val (a1, b1) = segs[i]; val (a2, b2) = segs[j]
                if ((a1 < a2 && b1 > b2) || (a1 > a2 && b1 < b2)) total++
            }
        }
        return total
    }
    fun sweep(l: Int, nbrs: List<List<Int>>) {
        val keyed = layers[l].map { v ->
            val ns = nbrs[v]
            v to if (ns.isEmpty()) pos[v].toDouble() else ns.sumOf { pos[it] }.toDouble() / ns.size
        }
        // stable sort: ties keep their current order
        layers[l].clear()
        layers[l].addAll(keyed.sortedWith(compareBy<Pair<Int, Double>> { it.second }.thenBy { pos[it.first] }).map { it.first })
        layers[l].forEachIndexed { i, v -> pos[v] = i }
    }
    var best = layers.map { it.toList() }
    var bestCross = crossings()
    repeat(6) {
        for (l in 1 until layerCount) sweep(l, up)
        for (l in layerCount - 2 downTo 0) sweep(l, down)
        val c = crossings()
        if (c < bestCross) { bestCross = c; best = layers.map { it.toList() } }
    }
    layers = best.map { it.toMutableList() }
    index()

    // ---- 5. coordinates. "main" runs along the arrows (down for TD), "cross" runs across them.
    val layerMain = FloatArray(layerCount)
    for (v in 0 until n) layerMain[layer[v]] = maxOf(layerMain[layer[v]], mainOf(nodeSizes[v]))
    // labels on one-layer edges sit in the gap between layers, so the gap grows to fit the biggest one
    val labelMain = dag.indices.filter { chains[it].size == 2 }.mapNotNull { labelOf(dag[it].e) }.maxOfOrNull { mainOf(it) } ?: 0f
    val gap = rankGap + if (labelMain > 0f) labelMain + 8f else 0f
    val layerStart = FloatArray(layerCount)
    var m = margin
    for (l in 0 until layerCount) { layerStart[l] = m; m += layerMain[l] + gap }
    val mainTotal = m - gap + margin

    val cpos = DoubleArray(vn) // centre on the cross axis
    fun sep(a: Int, b: Int): Double {
        val g2 = if (a < n && b < n) nodeGap else nodeGap / 2
        return (vCross[a] / 2 + g2 + vCross[b] / 2).toDouble()
    }
    for (ly in layers) {
        var c = 0.0
        ly.forEachIndexed { i, v -> c = if (i == 0) vCross[v] / 2.0 else c + sep(ly[i - 1], v); cpos[v] = c }
    }
    /** Places a layer as close as possible to [want] (least squares) while keeping each pair [sep] apart. */
    fun place(ly: List<Int>, want: DoubleArray) {
        if (ly.isEmpty()) return
        val off = DoubleArray(ly.size)
        for (i in 1 until ly.size) off[i] = off[i - 1] + sep(ly[i - 1], ly[i])
        // pool adjacent violators on y = want - off, which must come out non-decreasing
        val vals = ArrayList<Double>(); val counts = ArrayList<Int>()
        for (i in ly.indices) {
            vals += want[i] - off[i]; counts += 1
            while (vals.size > 1 && vals[vals.size - 2] > vals[vals.size - 1]) {
                val c2 = counts.removeAt(counts.size - 1); val v2 = vals.removeAt(vals.size - 1)
                val c1 = counts[counts.size - 1]; val v1 = vals[vals.size - 1]
                vals[vals.size - 1] = (v1 * c1 + v2 * c2) / (c1 + c2); counts[counts.size - 1] = c1 + c2
            }
        }
        var i = 0
        vals.forEachIndexed { b, v -> repeat(counts[b]) { cpos[ly[i]] = v + off[i]; i++ } }
    }
    repeat(8) { it2 ->
        val goingDown = it2 % 2 == 0
        val order = if (goingDown) (1 until layerCount) else (layerCount - 2 downTo 0)
        for (l in order) {
            val ly = layers[l]
            val want = DoubleArray(ly.size) { i ->
                val v = ly[i]
                val ns = (if (goingDown) up[v] else down[v]).ifEmpty { if (goingDown) down[v] else up[v] }
                if (ns.isEmpty()) cpos[v] else ns.sumOf { cpos[it] } / ns.size
            }
            place(ly, want)
        }
    }
    // room for self-loops and their labels: right of the nodes for TD/BT, above them for LR/RL
    // (long back edges tend to run along the bottom of a sideways chart, so the top is usually free)
    val loops = g.edges.indices.filter { g.edges[it].from == g.edges[it].to }
    val loopRoom = if (loops.isEmpty()) 0f else 28f + (loops.mapNotNull { labelOf(it) }.maxOfOrNull { crossOf(it) - 4f } ?: 0f)
    val minCross = (0 until vn).minOfOrNull { cpos[it] - vCross[it] / 2 } ?: 0.0
    for (v in 0 until vn) cpos[v] = cpos[v] - minCross + margin + (if (hor) loopRoom else 0f)
    val crossTotal = ((0 until vn).maxOfOrNull { cpos[it] + vCross[it] / 2 } ?: 0.0).toFloat() + margin + (if (hor) 0f else loopRoom)

    val width = if (hor) mainTotal else crossTotal
    val height = if (hor) crossTotal else mainTotal
    /** (cross, main) in the layout's own axes to screen x and y, flipping for BT and RL. */
    fun pt(cross: Float, main: Float): GPoint {
        val mm = if (g.dir == GraphDir.BT || g.dir == GraphDir.RL) mainTotal - main else main
        return if (hor) GPoint(mm, cross) else GPoint(cross, mm)
    }
    val boxes = (0 until n).map { v ->
        val s = nodeSizes[v]
        val mainPos = layerStart[layer[v]] + (layerMain[layer[v]] - mainOf(s)) / 2
        val crossPos = cpos[v].toFloat() - crossOf(s) / 2
        val a = pt(crossPos, mainPos)
        val b = pt(crossPos + crossOf(s), mainPos + mainOf(s))
        GBox(minOf(a.x, b.x), minOf(a.y, b.y), s.w, s.h)
    }

    // ---- 6. routes. Edges leaving (or entering) the same side of a node are spread a little so they do not stack.
    val outPort = HashMap<Int, Float>()
    val inPort = HashMap<Int, Float>()
    fun spread(v: Int, items: List<Pair<Int, Double>>, into: HashMap<Int, Float>) {
        val sorted = items.sortedWith(compareBy<Pair<Int, Double>> { it.second }.thenBy { it.first })
        val step = minOf(12f, crossOf(nodeSizes[v]) / (sorted.size + 1))
        sorted.forEachIndexed { i, (d, _) -> into[d] = (i - (sorted.size - 1) / 2f) * step }
    }
    for (v in 0 until n) {
        spread(v, dag.indices.filter { dag[it].a == v }.map { it to cpos[chains[it][1]] }, outPort)
        spread(v, dag.indices.filter { dag[it].b == v }.map { it to cpos[chains[it][chains[it].size - 2]] }, inPort)
    }
    val routes = ArrayList<GRoute>()
    val dagOf = dag.indices.associateBy { dag[it].e }
    g.edges.forEachIndexed { k, e ->
        if (e.from == e.to) {
            // a loop sits on the side away from the flow: right of the node for TD/BT, above it for LR/RL
            val b = boxes[e.from]
            if (hor) {
                val left = b.x + b.w * 0.3f
                val right = b.x + b.w * 0.7f
                val label = labelOf(k)?.let { GPoint(b.cx, b.y - 22f - it.h / 2) }
                routes += GRoute(k, listOf(GPoint(right, b.y), GPoint(right + 10f, b.y - 26f), GPoint(left - 10f, b.y - 26f), GPoint(left, b.y)), label, selfLoop = true)
            } else {
                val top = b.y + b.h * 0.3f
                val bottom = b.y + b.h * 0.7f
                val label = labelOf(k)?.let { GPoint(b.right + 22f + it.w / 2, b.cy) }
                routes += GRoute(k, listOf(GPoint(b.right, top), GPoint(b.right + 26f, top - 10f), GPoint(b.right + 26f, bottom + 10f), GPoint(b.right, bottom)), label, selfLoop = true)
            }
            return@forEachIndexed
        }
        val d = dagOf.getValue(k)
        val chain = chains[d]
        val pts = ArrayList<GPoint>()
        val a = chain.first(); val bn = chain.last()
        pts += pt(cpos[a].toFloat() + outPort.getValue(d), layerStart[layer[a]] + (layerMain[layer[a]] + mainOf(nodeSizes[a])) / 2)
        for (v in chain.subList(1, chain.size - 1)) {
            val l = vLayer[v]
            pts += pt(cpos[v].toFloat(), layerStart[l])
            pts += pt(cpos[v].toFloat(), layerStart[l] + layerMain[l])
        }
        pts += pt(cpos[bn].toFloat() + inPort.getValue(d), layerStart[layer[bn]] + (layerMain[layer[bn]] - mainOf(nodeSizes[bn])) / 2)
        val label = labelOf(k)?.let {
            val dummies = chain.size - 2
            val i = if (dummies == 0) 0 else 1 + 2 * ((dummies - 1) / 2)
            GPoint((pts[i].x + pts[i + 1].x) / 2, (pts[i].y + pts[i + 1].y) / 2)
        }
        routes += GRoute(k, if (reversed[k]) pts.reversed() else pts, label)
    }
    val realLayers = layers.map { ly -> ly.filter { it < n } }
    return GLayout(boxes, routes, width, height, realLayers)
}
