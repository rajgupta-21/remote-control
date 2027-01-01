package dev.remotecontrol.ui.screens.session.browser

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import dev.remotecontrol.ui.theme.Rc

/** The picture as large as it fits in [view], in the middle. */
fun fitted(view: Size, w: Float, h: Float): Rect {
    val k = minOf(view.width / w, view.height / h)
    return Rect(Offset((view.width - w * k) / 2, (view.height - h * k) / 2), Size(w * k, h * k))
}
/** Zoom and position: a point p of the unzoomed view is drawn at p * scale + offset. */
data class Zoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /** The view never shows a strip beside the picture that wasn't there before. */
    fun by(view: Size, centroid: Offset, zoom: Float, pan: Offset): Zoom {
        val s = (scale * zoom).coerceIn(1f, 5f)
        val o = centroid - (centroid - offset) * (s / scale) + pan
        return Zoom(s, Offset(o.x.coerceIn(view.width * (1 - s), 0f), o.y.coerceIn(view.height * (1 - s), 0f)))
    }
    /** Where [p] on the glass lies on the picture, as shares of it; null beside the picture. */
    fun share(p: Offset, at: Rect): Offset? {
        val q = (p - offset) / scale
        return if (at.contains(q)) Offset((q.x - at.left) / at.width, (q.y - at.top) / at.height) else null
    }
}

private const val SCROLL_EVERY_MS = 120L

/**
 * The page's picture. Two fingers always zoom and move the picture. One finger does what [hands] says: on, it taps and
 * scrolls the page itself; off (watching, or locked), it only moves the zoomed picture.
 */
@Composable
fun LivePicture(image: ImageBitmap, w: Float, h: Float, mark: Mark?, hands: Boolean, onTap: (Offset) -> Unit, onScroll: (at: Offset, pages: Float) -> Unit, modifier: Modifier = Modifier) {
    var zoom by remember(w > h) { mutableStateOf(Zoom()) }
    val touch by rememberUpdatedState(hands)
    val tap by rememberUpdatedState(onTap)
    val scroll by rememberUpdatedState(onScroll)
    val shape by rememberUpdatedState(w to h)
    val ring = remember { Animatable(0f) }
    LaunchedEffect(mark?.n) { if (mark != null) { ring.snapTo(1f); ring.animateTo(0f, tween(1_200)) } }
    val accent = Rc.accent
    Canvas(modifier.clipToBounds().pointerInput(Unit) {
        awaitEachGesture {
            val view = size.toSize()
            val down = awaitFirstDown()
            var fingers = 1
            var moved = false
            var rest = 0f
            var sentAt = 0L
            val at = { fitted(view, shape.first, shape.second) }
            val start = zoom.share(down.position, at())
            fun send() { if (start != null && rest != 0f) scroll(start, -rest / (at().height * zoom.scale)); rest = 0f }
            while (true) {
                val ev = awaitPointerEvent()
                val on = ev.changes.filter { it.pressed }
                if (on.isEmpty()) break
                if (on.size > 1) {
                    fingers = on.size
                    zoom = zoom.by(view, ev.calculateCentroid(), ev.calculateZoom(), ev.calculatePan())
                    ev.changes.forEach { it.consume() }
                } else if (fingers == 1) {
                    val c = on[0]
                    if (!moved && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    if (!moved) continue
                    if (touch) {
                        rest += c.positionChange().y
                        if (c.uptimeMillis - sentAt > SCROLL_EVERY_MS) { sentAt = c.uptimeMillis; send() }
                    } else zoom = zoom.by(view, c.position, 1f, c.positionChange())
                    c.consume()
                }
            }
            if (fingers == 1 && !moved) { if (touch && start != null) tap(start) } else if (touch) send()
        }
    }) {
        val r = fitted(size, w, h)
        fun Offset.shown() = this * zoom.scale + zoom.offset
        val tl = r.topLeft.shown()
        drawImage(image, dstOffset = IntOffset(tl.x.toInt(), tl.y.toInt()), dstSize = IntSize((r.width * zoom.scale).toInt(), (r.height * zoom.scale).toInt()))
        if (mark != null && ring.value > 0f) {
            val c = Offset(r.left + mark.x * r.width, r.top + mark.y * r.height).shown()
            drawCircle(accent.copy(alpha = 0.25f * ring.value), 26.dp.toPx(), c)
            drawCircle(accent.copy(alpha = ring.value), 14.dp.toPx() + 12.dp.toPx() * (1 - ring.value), c, style = Stroke(2.5.dp.toPx()))
        }
    }
}
