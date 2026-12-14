package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import dev.remotecontrol.knowledge.ForceSim
import dev.remotecontrol.knowledge.GraphCamera
import dev.remotecontrol.knowledge.showLabel
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KType
import dev.remotecontrol.ui.components.animationsOff
import dev.remotecontrol.ui.theme.InstrumentSans
import dev.remotecontrol.ui.theme.Rc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Dot colours: chat = accent, code = mint, decision = amber, topic = violet, design = coral, written note = light blue, repo = sky (bigger, ringed). */
fun typeColor(type: String): Color = when (type) {
    KType.CHAT -> Rc.accent
    KType.CODE -> Rc.mint
    KType.DECISION -> Rc.amber
    KType.TOPIC -> Rc.violet
    KType.DESIGN -> Rc.coral
    KType.NOTE -> Color(0xFF7CC4F5)
    KType.REPO -> Rc.sky
    else -> Rc.soft
}

/**
 * Everything one drawn graph needs: the layout ([sim]), the view ([camera]) and a [frame] counter the canvas reads so a
 * physics step or a pan redraws it. Made by [rememberGraphViewState]; hoist it to drive zoom buttons or focus a note.
 * Camera units are dp: [GraphCamera.k] is the zoom the user sees (1 = the design's scale).
 */
@Stable
class GraphViewState(val graph: KGraph, val small: Boolean = false) {
    val index: Map<String, Int> = graph.nodes.withIndex().associate { it.value.id to it.index }
    val sim = ForceSim(
        graph.nodes.size,
        graph.edges.mapNotNull { e -> index[e.from]?.let { a -> index[e.to]?.let { b -> a to b } } },
        small,
    )
    val camera = GraphCamera()
    var frame by mutableIntStateOf(0)
        private set
    /** The physics loop runs while true; it sets it false when the layout settles. */
    var running by mutableStateOf(true)
        internal set
    /** Once the user pans or zooms we stop re-fitting the view for them. */
    internal var cameraTouched = false
    private var fitted = false
    /** Biggest zoom an automatic fit may pick. */
    var fitMaxZoom = if (small) 1f else 1.3f

    fun redraw() { frame++ }
    fun zoomBy(f: Float) { camera.zoomBy(f); cameraTouched = true; redraw() }
    /** Fit every dot in the view. */
    fun recenter() { camera.fit(sim.bounds(), FIT_PADDING_DP, fitMaxZoom); redraw() }
    /** Put the note [id] in the middle of the view. */
    fun focus(id: String) { index[id]?.let { camera.centerOn(sim.x[it], sim.y[it]); cameraTouched = true; redraw() } }
    fun wake() { sim.reheat(); running = true }

    /** Screen position (dp from the view's top-left) of a note, e.g. for tests. */
    fun screenOf(id: String): Offset? = index[id]?.let { Offset(camera.screenX(sim.x[it]), camera.screenY(sim.y[it])) }

    internal fun onSize(wDp: Float, hDp: Float) {
        if (camera.width == wDp && camera.height == hDp) return
        camera.width = wDp; camera.height = hDp
        if (!fitted || !cameraTouched) { fitted = true; recenter() }
    }

    internal fun onSettled() { if (!cameraTouched) recenter() }

    companion object {
        const val FIT_PADDING_DP = 28f
        /** Touch reach around a dot, in dp. */
        const val HIT_DP = 18f
        /** Steps run before the first frame: about half the cooling for small graphs, less for big ones (O(n²) each). */
        fun warmSteps(n: Int): Int = (3_000_000 / max(n * n, 1)).coerceIn(15, 150)
    }
}

@Composable
fun rememberGraphViewState(graph: KGraph, small: Boolean = false): GraphViewState =
    remember(graph, small) { GraphViewState(graph, small).also { it.sim.warmUp(GraphViewState.warmSteps(graph.nodes.size)) } }

/**
 * An Obsidian-style force-directed graph on a Compose canvas: dots sized by links, thin lines, labels when zoomed in,
 * for well-linked dots and around the selection. Drag a dot to move it, drag empty space to pan, pinch or scroll to zoom,
 * tap a dot to select it (everything not linked to it dims), tap empty space to clear.
 *
 * [hot] lights up some notes (new ones in the "Add to graph" sheet) and dims the rest. [interactive] false = a picture.
 */
@Composable
fun GraphView(
    state: GraphViewState,
    modifier: Modifier = Modifier,
    selected: String? = null,
    onTap: (String?) -> Unit = {},
    hot: Set<String> = emptySet(),
    interactive: Boolean = true,
    labels: Boolean = true,
    description: String = "Knowledge graph",
) {
    val sim = state.sim
    val reduced = animationsOff()
    // The physics loop: one step per frame while warm, then it sleeps until something wakes it (a drag).
    LaunchedEffect(state, reduced) {
        if (reduced) { // no motion: finish the layout off the main thread and show the result
            withContext(Dispatchers.Default) { sim.warmUp(2_000) }
            state.running = false; state.onSettled(); state.redraw()
        }
        while (true) {
            snapshotFlow { state.running }.first { it }
            while (true) {
                withFrameNanos { }
                val moving = sim.step()
                state.redraw()
                if (!moving) { state.running = false; state.onSettled(); break }
            }
        }
    }
    val sel = selected?.let { state.index[it] } ?: -1
    val near = remember(state, sel) { BooleanArray(sim.n).also { a -> if (sel >= 0) { a[sel] = true; sim.neighbours[sel].forEach { a[it] = true } } } }
    val hotIdx = remember(state, hot) { BooleanArray(sim.n).also { a -> hot.forEach { id -> state.index[id]?.let { a[it] = true } } } }
    val anyHot = hot.isNotEmpty()
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val labelCache = remember(state) { HashMap<Int, TextLayoutResult>() }
    val tap by rememberUpdatedState(onTap)
    val colours = KType.ALL.associateWith { typeColor(it) }
    val other = Rc.soft
    val lineOn = Rc.accentHi
    val lineIdle = Rc.soft
    val labelColor = Rc.soft
    val labelSel = Rc.text
    val halo = Rc.accent.copy(alpha = 0.22f)
    val labelStyle = TextStyle(fontFamily = InstrumentSans, fontSize = if (state.small) 10.sp else 11.sp)

    val gestures = if (!interactive) Modifier else Modifier
        .pointerInput(state) {
            val d = density
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val cam = state.camera
                val hit = sim.nearest(cam.worldX(down.position.x / d), cam.worldY(down.position.y / d), GraphViewState.HIT_DP / cam.k)
                var moved = false
                var pinched = false
                var travel = 0f
                while (true) {
                    val ev = awaitPointerEvent()
                    val pressed = ev.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {
                        pinched = true; moved = true
                        if (sim.dragged >= 0) sim.endDrag()
                        val c = ev.calculateCentroid()
                        val pan = ev.calculatePan()
                        cam.zoomBy(ev.calculateZoom(), c.x / d, c.y / d)
                        cam.panBy(pan.x / d, pan.y / d)
                        state.cameraTouched = true
                        state.redraw()
                        ev.changes.forEach { it.consume() }
                        continue
                    }
                    val ch = pressed.first()
                    val delta = ch.position - ch.previousPosition
                    travel += delta.getDistance()
                    if (!moved && travel > viewConfiguration.touchSlop) {
                        moved = true
                        if (hit >= 0 && !pinched) { sim.startDrag(hit); state.wake() }
                    }
                    if (moved && !pinched) {
                        if (sim.dragged >= 0) sim.dragTo(cam.worldX(ch.position.x / d), cam.worldY(ch.position.y / d))
                        else { cam.panBy(delta.x / d, delta.y / d); state.cameraTouched = true }
                        state.redraw()
                        ch.consume()
                    }
                }
                if (sim.dragged >= 0) { sim.endDrag(); state.wake() }
                if (!moved) tap(if (hit >= 0) state.graph.nodes[hit].id else null)
            }
        }
        .pointerInput(state) {
            // mouse wheel / trackpad: zoom around the pointer
            val d = density
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.type != PointerEventType.Scroll) continue
                    val c = e.changes.first()
                    val dy = c.scrollDelta.y
                    if (dy != 0f) { state.camera.zoomBy(if (dy < 0) 1.1f else 1 / 1.1f, c.position.x / d, c.position.y / d); state.cameraTouched = true; state.redraw(); c.consume() }
                }
            }
        }

    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    Canvas(
        modifier.fillMaxSize().semantics { contentDescription = description }
            .onSizeChanged { state.onSize(it.width / dens, it.height / dens) }.then(gestures),
    ) {
        state.frame // read: redraw on every physics step / camera change
        val d = density
        val cam = state.camera
        val k = cam.k
        val w = size.width; val h = size.height
        val e = sim.edges
        val selOn = sel >= 0
        // lines first, so dots sit on top
        var i = 0
        while (i < e.size) {
            val a = e[i]; val b = e[i + 1]; i += 2
            val x1 = cam.screenX(sim.x[a]) * d; val y1 = cam.screenY(sim.y[a]) * d
            val x2 = cam.screenX(sim.x[b]) * d; val y2 = cam.screenY(sim.y[b]) * d
            if (max(x1, x2) < 0 || min(x1, x2) > w || max(y1, y2) < 0 || min(y1, y2) > h) continue
            val on = selOn && (a == sel || b == sel)
            val isHot = anyHot && hotIdx[a] && hotIdx[b]
            val (c, alpha) = when {
                on -> lineOn to 0.85f
                isHot -> lineOn to 0.55f
                selOn -> lineIdle to 0.06f
                anyHot -> lineIdle to 0.12f
                else -> lineIdle to 0.22f
            }
            drawLine(c, Offset(x1, y1), Offset(x2, y2), strokeWidth = (if (on) 1.4f else 1f) * d, alpha = alpha)
        }
        val grow = k.coerceIn(0.7f, 1.6f)
        val ghostDash = PathEffect.dashPathEffect(floatArrayOf(4f * d, 3f * d))
        for (n in 0 until sim.n) {
            val sx = cam.screenX(sim.x[n]) * d; val sy = cam.screenY(sim.y[n]) * d
            val node = state.graph.nodes[n]
            // a repo stands for a whole codebase: a bigger dot with a ring, so it reads as a hub rather than a note
            val repo = node.type == KType.REPO
            val r = sim.radius(n) * grow * d * (if (repo) REPO_SCALE else 1f)
            if (sx < -r - 80 * d || sx > w + r + 80 * d || sy < -r - 20 * d || sy > h + r + 40 * d) continue
            val dim = (selOn && !near[n]) || (anyHot && !hotIdx[n] && !selOn)
            // a ghost is a note someone linked to but nobody wrote yet: faint, with a dashed outline
            val alpha = (if (dim) 0.18f else 1f) * (if (node.ghost) GHOST_ALPHA else 1f)
            if (n == sel) drawCircle(halo, r + 5 * d, Offset(sx, sy))
            val colour = colours[node.type] ?: other
            if (node.ghost) {
                drawCircle(colour, r, Offset(sx, sy), alpha = alpha)
                drawCircle(colour, r, Offset(sx, sy), alpha = alpha, style = Stroke(1.5f * d, pathEffect = ghostDash))
            } else drawCircle(colour, r, Offset(sx, sy), alpha = alpha)
            if (repo) drawCircle(colour, r + 3 * d, Offset(sx, sy), alpha = alpha * 0.6f, style = Stroke(1.2f * d))
            if (labels && showLabel(k, sim.degree[n], selOn && near[n], anyHot && hotIdx[n])) {
                val key = if (n == sel) -(n + 1) else n
                val t = labelCache.getOrPut(key) {
                    measurer.measure(
                        labelText(state.graph.nodes[n].label),
                        if (n == sel) labelStyle.copy(fontWeight = FontWeight(600)) else labelStyle,
                        maxLines = 1, constraints = Constraints(maxWidth = (180 * d).toInt()),
                    )
                }
                drawText(t, color = if (n == sel) labelSel else labelColor, topLeft = Offset(sx - t.size.width / 2f, sy + r + 2 * d), alpha = alpha)
            }
        }
    }
}

/** Ghost notes are drawn at this share of full opacity. */
private const val GHOST_ALPHA = 0.4f
/** How much bigger a repo dot is than a note with as many links. */
private const val REPO_SCALE = 1.5f

/** Labels longer than this are cut with an ellipsis so the graph stays readable. */
private const val LABEL_MAX = 32
private fun labelText(s: String) = if (s.length <= LABEL_MAX) s else s.take(LABEL_MAX - 1).trimEnd() + "…"
