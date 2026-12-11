package dev.remotecontrol.knowledge

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A force-directed layout (Obsidian-style graph view), in plain Kotlin so it is unit-testable and has no Android types.
 *
 * Every [step] applies three forces and then moves the dots:
 * - **repulsion** between every pair of dots (like charges: closer = stronger push), so dots spread out;
 * - **springs** along each link, pulling linked dots towards [linkLength] apart;
 * - **centering**, a weak pull towards (0, 0) so unlinked groups don't drift away.
 *
 * All forces are multiplied by [alpha] ("temperature"), which cools by [DECAY] each step. When it falls below
 * [ALPHA_MIN] the layout is [settled] and [step] does nothing, so a still graph costs no CPU. Dragging a dot reheats it.
 *
 * Cost: repulsion is O(n²) per step (≈125k pair updates at 500 dots, a few ms), done once per frame at most; velocity
 * is clamped so overlapping dots (distance 0) can never produce huge or NaN positions.
 */
class ForceSim(val n: Int, edgeList: List<Pair<Int, Int>>, val small: Boolean = false) {
    val x = FloatArray(n)
    val y = FloatArray(n)
    private val vx = FloatArray(n)
    private val vy = FloatArray(n)

    /** Links as flat pairs (a0, b0, a1, b1, …): no self-links, no duplicates, no out-of-range ends. */
    val edges: IntArray
    val degree = IntArray(n)
    /** Each dot's linked dots (not including itself). */
    val neighbours: Array<IntArray>

    var alpha = 1f
        private set
    /** The dot being dragged, or -1. A dragged dot follows the finger and keeps the layout warm. */
    var dragged = -1
        private set
    val settled: Boolean get() = dragged < 0 && alpha < ALPHA_MIN
    var steps = 0
        private set

    private val repulsion = if (small) 500f else 1400f
    val linkLength = if (small) 34f else 62f

    init {
        val seen = HashSet<Long>()
        val flat = ArrayList<Int>(edgeList.size * 2)
        for ((a, b) in edgeList) {
            if (a == b || a !in 0 until n || b !in 0 until n) continue
            val key = (min(a, b).toLong() shl 32) or max(a, b).toLong()
            if (seen.add(key)) { flat += a; flat += b }
        }
        edges = flat.toIntArray()
        val lists = Array(n) { ArrayList<Int>() }
        var k = 0
        while (k < edges.size) {
            val a = edges[k]; val b = edges[k + 1]
            degree[a]++; degree[b]++
            lists[a] += b; lists[b] += a
            k += 2
        }
        neighbours = Array(n) { lists[it].toIntArray() }
        // Deterministic sunflower spiral: no two dots start on top of each other and every run looks the same.
        for (i in 0 until n) {
            val r = SPIRAL * sqrt(i + 0.5f)
            val t = i * GOLDEN_ANGLE
            x[i] = cos(t) * r
            y[i] = sin(t) * r
        }
    }

    /** One tick. Returns true while the layout is still moving. */
    fun step(): Boolean {
        if (n == 0) { alpha = 0f; return false }
        if (settled) return false
        val a = alpha
        for (i in 0 until n) {
            val xi = x[i]; val yi = y[i]
            var fx = 0f; var fy = 0f
            for (j in i + 1 until n) {
                var dx = x[j] - xi
                var dy = y[j] - yi
                var d2 = dx * dx + dy * dy
                if (d2 < 1e-4f) {
                    // Exactly overlapping: push apart along a fixed direction picked from the pair, never divide by 0.
                    val ang = (i * 31 + j * 17) * GOLDEN_ANGLE
                    dx = cos(ang) * 0.01f; dy = sin(ang) * 0.01f; d2 = 1e-4f
                }
                val d = sqrt(d2)
                val f = repulsion / max(d2, MIN_D2) * a
                val ux = dx / d * f
                val uy = dy / d * f
                fx -= ux; fy -= uy
                vx[j] += ux; vy[j] += uy
            }
            vx[i] += fx; vy[i] += fy
        }
        var k = 0
        while (k < edges.size) {
            val p = edges[k]; val q = edges[k + 1]
            val dx = x[q] - x[p]
            val dy = y[q] - y[p]
            val d = max(sqrt(dx * dx + dy * dy), 0.01f)
            val f = (d - linkLength) * SPRING * a
            val ux = dx / d * f
            val uy = dy / d * f
            vx[p] += ux; vy[p] += uy
            vx[q] -= ux; vy[q] -= uy
            k += 2
        }
        for (i in 0 until n) {
            if (i == dragged) { vx[i] = 0f; vy[i] = 0f; continue }
            vx[i] = (vx[i] - x[i] * CENTER * a) * DAMPING
            vy[i] = (vy[i] - y[i] * CENTER * a) * DAMPING
            val v2 = vx[i] * vx[i] + vy[i] * vy[i]
            if (v2 > MAX_V * MAX_V) { val s = MAX_V / sqrt(v2); vx[i] *= s; vy[i] *= s }
            x[i] += vx[i]; y[i] += vy[i]
        }
        alpha *= DECAY
        steps++
        return !settled
    }

    /** Runs up to [max] steps now (before the first frame), so the graph opens mostly laid out. */
    fun warmUp(max: Int) { var i = 0; while (i < max && step()) i++ }

    /** Wake a settled layout (after a drag, a filter change) without restarting it from scratch. */
    fun reheat(to: Float = REHEAT) { alpha = max(alpha, to) }

    fun startDrag(i: Int) { if (i in 0 until n) { dragged = i; reheat() } }
    fun dragTo(wx: Float, wy: Float) {
        val i = dragged.takeIf { it >= 0 } ?: return
        x[i] = wx; y[i] = wy; vx[i] = 0f; vy[i] = 0f
        reheat()
    }
    fun endDrag() { dragged = -1 }

    /** Dot radius in world units: grows with the number of links (Obsidian's look). */
    fun radius(i: Int): Float = (if (small) 2.2f else 3.2f) + sqrt(degree[i].toFloat()) * (if (small) 1.1f else 1.7f)

    /** The dot nearest to (wx, wy) within [maxDist] (world units), or -1. */
    fun nearest(wx: Float, wy: Float, maxDist: Float): Int {
        var best = -1
        var bd = maxDist * maxDist
        for (i in 0 until n) {
            val dx = x[i] - wx; val dy = y[i] - wy
            val d2 = dx * dx + dy * dy
            if (d2 <= bd) { bd = d2; best = i }
        }
        return best
    }

    /** (minX, minY, maxX, maxY) of the dots; all zero for an empty graph. */
    fun bounds(): FloatArray {
        if (n == 0) return floatArrayOf(0f, 0f, 0f, 0f)
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until n) { x0 = min(x0, x[i]); y0 = min(y0, y[i]); x1 = max(x1, x[i]); y1 = max(y1, y[i]) }
        return floatArrayOf(x0, y0, x1, y1)
    }

    companion object {
        const val DECAY = 0.985f
        const val ALPHA_MIN = 0.005f
        const val REHEAT = 0.3f
        const val SPRING = 0.035f
        const val CENTER = 0.006f
        const val DAMPING = 0.82f
        /** Fastest a dot may move in one step (world units). */
        const val MAX_V = 40f
        /** Repulsion is capped below this squared distance so close dots don't fling each other away. */
        const val MIN_D2 = 1f
        const val GOLDEN_ANGLE = 2.39996f
        const val SPIRAL = 14f
    }
}

/**
 * The view onto the world: zoom [k] and pan ([panX], [panY]) in screen pixels, with the world origin at the centre of a
 * [width] × [height] view. Pure, so hit-testing and zoom maths are testable.
 */
class GraphCamera(var k: Float = 1f, var panX: Float = 0f, var panY: Float = 0f) {
    var width = 0f
    var height = 0f

    fun screenX(wx: Float) = wx * k + width / 2f + panX
    fun screenY(wy: Float) = wy * k + height / 2f + panY
    fun worldX(sx: Float) = (sx - width / 2f - panX) / k
    fun worldY(sy: Float) = (sy - height / 2f - panY) / k

    /** Zoom by [factor] keeping the world point under (sx, sy) still (pinch centre, or the view centre for buttons). */
    fun zoomBy(factor: Float, sx: Float = width / 2f, sy: Float = height / 2f) {
        val wx = worldX(sx); val wy = worldY(sy)
        k = (k * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        panX = sx - width / 2f - wx * k
        panY = sy - height / 2f - wy * k
    }

    fun panBy(dx: Float, dy: Float) { panX += dx; panY += dy }

    /** Fit the box (x0, y0, x1, y1) in the view with [padding] pixels around it, zoom capped at [maxK]. */
    fun fit(b: FloatArray, padding: Float, maxK: Float = 1.4f) {
        if (width <= 0f || height <= 0f) return
        val bw = max(b[2] - b[0], 1f); val bh = max(b[3] - b[1], 1f)
        k = min(min((width - 2 * padding) / bw, (height - 2 * padding) / bh), maxK).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val cx = (b[0] + b[2]) / 2f; val cy = (b[1] + b[3]) / 2f
        panX = -cx * k; panY = -cy * k
    }

    /** Move so world (wx, wy) is at the view centre. */
    fun centerOn(wx: Float, wy: Float) { panX = -wx * k; panY = -wy * k }

    companion object {
        const val MIN_ZOOM = 0.15f
        const val MAX_ZOOM = 4f
    }
}
