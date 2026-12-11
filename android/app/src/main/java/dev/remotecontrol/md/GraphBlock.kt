package dev.remotecontrol.md

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.rememberCopy
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlin.math.hypot
import kotlin.math.max

/** A code block that is drawn as a diagram when its text is a graph (see [parseGraph]), and as code otherwise. */
@Composable
internal fun CodeOrGraph(lang: String, code: String, fallback: @Composable () -> Unit) {
    val graph = remember(lang, code) { if (lang.trim().lowercase().substringBefore(' ') in GRAPH_LANGS) parseGraph(lang, code) else null }
    if (graph == null) fallback() else GraphBlock(graph, code)
}

private class Drawn(val nodeText: List<TextLayoutResult>, val labelText: List<TextLayoutResult?>, val layout: GLayout)

private const val MIN_ZOOM = 0.4f
private const val MAX_ZOOM = 3f

/**
 * A graph drawn as rounded boxes joined by arrows. The header says "graph" and has zoom out / zoom in,
 * a toggle that shows the source text instead, and a copy button for the source.
 * The drawing fits the width when it can; a big one scrolls both ways inside a box at most 420 dp tall,
 * and two fingers pinch to zoom.
 */
@Composable
internal fun GraphBlock(graph: Graph, source: String) {
    val copy = rememberCopy()
    var showSource by remember(source) { mutableStateOf(false) }
    var userZoom by remember(graph) { mutableStateOf<Float?>(null) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val nodeStyle = RcType.body12_5.copy(color = Rc.text, textAlign = TextAlign.Center)
    val labelStyle = RcType.tiny11.copy(color = Rc.soft, textAlign = TextAlign.Center)
    val drawn = remember(graph, density, nodeStyle, labelStyle) { prepare(graph, measurer, density, nodeStyle, labelStyle) }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).testTag("md-graph")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "graph · ${graph.nodes.size} nodes",
                style = RcType.tiny11.copy(color = Rc.faint),
                modifier = Modifier.padding(start = 10.dp).weight(1f),
            )
            if (!showSource) {
                IconBtn(R.drawable.ic_minus, "Zoom out", { userZoom = ((userZoom ?: 1f) / 1.25f).coerceIn(MIN_ZOOM, MAX_ZOOM) }, tint = Rc.faint)
                IconBtn(R.drawable.ic_plus, "Zoom in", { userZoom = ((userZoom ?: 1f) * 1.25f).coerceIn(MIN_ZOOM, MAX_ZOOM) }, tint = Rc.faint)
            }
            IconBtn(
                R.drawable.ic_term, if (showSource) "Show graph" else "Show source", { showSource = !showSource },
                Modifier.testTag("graph-source"), tint = if (showSource) Rc.accentHi else Rc.faint,
            )
            IconBtn(R.drawable.ic_copy, "Copy source", { copy(source) }, Modifier.testTag("graph-copy"), tint = Rc.faint)
        }
        if (showSource) {
            Text(
                source, style = RcType.mono11, softWrap = false,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
            )
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 8.dp)) {
                val l = drawn.layout
                val fit = (constraints.maxWidth / l.width).coerceIn(MIN_ZOOM, 1f)
                val zoom = userZoom ?: fit
                val currentZoom by rememberUpdatedState(zoom)
                val boxWidth = maxWidth
                val w = with(density) { (l.width * zoom).toDp() }
                val h = with(density) { (l.height * zoom).toDp() }
                val nodeFill = Rc.raised
                val decisionFill = Rc.accentWash
                val border = Rc.accent.copy(alpha = 0.55f)
                val edgeColor = Rc.soft
                val labelBg = Rc.sunken
                val textColor = Rc.text
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        .pinchToZoom { f -> userZoom = (currentZoom * f).coerceIn(MIN_ZOOM, MAX_ZOOM) }
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState()),
                ) {
                    // a graph narrower than the block sits in the middle; a wider one starts at the left and scrolls
                    Box(Modifier.widthIn(min = boxWidth), contentAlignment = Alignment.Center) {
                        Canvas(
                            Modifier.size(w, h).semantics { contentDescription = describe(graph) },
                        ) {
                            withTransform({ scale(zoom, zoom, pivot = Offset.Zero) }) {
                                drawGraph(graph, drawn, nodeFill, decisionFill, border, edgeColor, labelBg, textColor)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Measures every label, sizes the boxes to fit, then lays the graph out (all in pixels). */
private fun prepare(graph: Graph, measurer: TextMeasurer, density: Density, nodeStyle: androidx.compose.ui.text.TextStyle, labelStyle: androidx.compose.ui.text.TextStyle): Drawn {
    with(density) {
        val maxText = Constraints(maxWidth = 168.dp.roundToPx())
        val padH = 12.dp.toPx(); val padV = 8.dp.toPx(); val minW = 44.dp.toPx()
        val nodeText = graph.nodes.map { measurer.measure(it.label, nodeStyle, constraints = maxText) }
        val sizes = graph.nodes.mapIndexed { i, node ->
            val t = nodeText[i].size
            val w = max(t.width + 2 * padH, minW)
            val h = t.height + 2 * padV
            when (node.shape) {
                NodeShape.Diamond -> GSize(w * 1.5f, h * 1.6f) // the text sits inside the diamond's middle
                NodeShape.Circle -> max(w, h * 1.1f).let { GSize(it, it) }
                NodeShape.Flag -> GSize(w + h / 2, h)
                else -> GSize(w, h)
            }
        }
        val labelText = graph.edges.map { e -> e.label?.let { measurer.measure(it, labelStyle, constraints = Constraints(maxWidth = 140.dp.roundToPx())) } }
        val labelSizes = labelText.map { t -> t?.let { GSize(it.size.width + 8.dp.toPx(), it.size.height + 4.dp.toPx()) } }
        val layout = layoutGraph(graph, sizes, labelSizes, nodeGap = 20.dp.toPx(), rankGap = 34.dp.toPx(), margin = 6.dp.toPx())
        return Drawn(nodeText, labelText, layout)
    }
}

/** What a screen reader says: the edges as "A to B" sentences. */
private fun describe(g: Graph): String = "Graph. " + g.edges.take(30).joinToString(". ") { e ->
    "${g.nodes[e.from].label} to ${g.nodes[e.to].label}" + (e.label?.let { ", $it" } ?: "")
}

private fun DrawScope.drawGraph(g: Graph, d: Drawn, nodeFill: Color, decisionFill: Color, border: Color, edge: Color, labelBg: Color, text: Color) {
    val l = d.layout
    val thin = 1.4.dp.toPx()
    val thick = 2.6.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
    val head = 7.dp.toPx()
    val hor = g.dir.horizontal

    // edges first, so boxes sit on top of their ends
    for (r in l.routes) {
        val e = g.edges[r.edge]
        val path = Path()
        val p = r.points
        path.moveTo(p[0].x, p[0].y)
        if (r.selfLoop) path.cubicTo(p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y)
        else for (i in 1 until p.size) {
            val a = p[i - 1]; val b = p[i]
            if (hor) { val mx = (a.x + b.x) / 2; path.cubicTo(mx, a.y, mx, b.y, b.x, b.y) }
            else { val my = (a.y + b.y) / 2; path.cubicTo(a.x, my, b.x, my, b.x, b.y) }
        }
        val width = if (e.line == EdgeLine.Thick) thick else thin
        drawPath(path, edge, style = Stroke(width, cap = StrokeCap.Round, pathEffect = if (e.line == EdgeLine.Dotted) dash else null))
        if (e.arrow) {
            arrowHead(p[p.size - 1], p[p.size - 2], snap = !r.selfLoop, horizontal = hor, size = head, color = edge)
            if (e.bothEnds) arrowHead(p[0], p[1], snap = !r.selfLoop, horizontal = hor, size = head, color = edge)
        }
    }
    // nodes
    l.boxes.forEachIndexed { i, b ->
        val node = g.nodes[i]
        val stroke = Stroke(1.2.dp.toPx())
        when (node.shape) {
            NodeShape.Diamond -> {
                val path = Path().apply { moveTo(b.cx, b.y); lineTo(b.right, b.cy); lineTo(b.cx, b.bottom); lineTo(b.x, b.cy); close() }
                drawPath(path, decisionFill); drawPath(path, border, style = stroke)
            }
            NodeShape.Circle -> {
                drawCircle(nodeFill, b.w / 2, Offset(b.cx, b.cy)); drawCircle(border, b.w / 2, Offset(b.cx, b.cy), style = stroke)
            }
            NodeShape.Flag -> {
                val notch = b.h / 2
                val path = Path().apply { moveTo(b.x, b.y); lineTo(b.right, b.y); lineTo(b.right, b.bottom); lineTo(b.x, b.bottom); lineTo(b.x + notch, b.cy); close() }
                drawPath(path, nodeFill); drawPath(path, border, style = stroke)
            }
            else -> {
                val radius = if (node.shape == NodeShape.Round) CornerRadius(b.h / 2, b.h / 2) else CornerRadius(8.dp.toPx(), 8.dp.toPx())
                drawRoundRect(nodeFill, Offset(b.x, b.y), Size(b.w, b.h), radius)
                drawRoundRect(border, Offset(b.x, b.y), Size(b.w, b.h), radius, style = stroke)
            }
        }
        val t = d.nodeText[i]
        val shift = if (node.shape == NodeShape.Flag) b.h / 4 else 0f
        drawText(t, color = text, topLeft = Offset(b.cx + shift - t.size.width / 2f, b.cy - t.size.height / 2f))
    }
    // edge labels last, on a small patch of background so the line does not run through the words
    for (r in l.routes) {
        val t = d.labelText.getOrNull(r.edge) ?: continue
        val at = r.label ?: continue
        val w = t.size.width + 8.dp.toPx(); val h = t.size.height + 4.dp.toPx()
        drawRoundRect(labelBg, Offset(at.x - w / 2, at.y - h / 2), Size(w, h), CornerRadius(4.dp.toPx(), 4.dp.toPx()))
        drawText(t, topLeft = Offset(at.x - t.size.width / 2f, at.y - t.size.height / 2f))
    }
}

/**
 * A filled triangle with its tip at [tip], pointing away from [from]. Ordinary edges leave and enter nodes along
 * the main axis, so [snap] makes the head point straight along it (down, up, left or right) whatever the curve's
 * last control point is. A self-loop passes snap = false and uses its real direction.
 */
private fun DrawScope.arrowHead(tip: GPoint, from: GPoint, snap: Boolean, horizontal: Boolean, size: Float, color: Color) {
    var dx = tip.x - from.x
    var dy = tip.y - from.y
    if (snap) {
        if (horizontal) { dx = if (dx < 0f) -1f else 1f; dy = 0f } else { dx = 0f; dy = if (dy < 0f) -1f else 1f }
    }
    val len = hypot(dx, dy).takeIf { it > 0f } ?: return
    val ux = dx / len; val uy = dy / len
    val bx = tip.x - ux * size; val by = tip.y - uy * size
    val half = size * 0.55f
    val path = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(bx - uy * half, by + ux * half)
        lineTo(bx + uy * half, by - ux * half)
        close()
    }
    drawPath(path, color)
}

/**
 * Two-finger pinch changes the zoom. One finger is left alone, so the scroll containers (and the chat list
 * around them) still scroll normally.
 */
private fun Modifier.pinchToZoom(onZoom: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val z = event.calculateZoom()
                if (z != 1f) onZoom(z)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}
