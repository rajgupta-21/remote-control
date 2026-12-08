package dev.remotecontrol.ui.screens.session

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.theme.Motion
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay
import kotlin.random.Random

/** The live line at the bottom of the chat while a turn runs; [phase] is what is actually happening, if known. */
data class Working(val phase: String?)

/** Our own playful verbs (not taken from any other product). */
val WORKING_VERBS = listOf(
    "Tinkering", "Untangling", "Sketching", "Brewing", "Rummaging", "Pondering", "Whittling", "Mulling", "Noodling", "Sifting",
    "Piecing together", "Tracing", "Weighing", "Polishing", "Stitching", "Mapping", "Spelunking", "Wrangling", "Distilling", "Assembling",
    "Combing through", "Calibrating", "Hatching", "Simmering", "Puzzling", "Shuffling", "Sorting", "Tuning", "Kneading", "Scribbling",
    "Fiddling", "Charting", "Unravelling", "Percolating", "Juggling", "Drafting", "Lining up", "Gathering", "Sharpening", "Composing",
)

const val VERB_SWAP_MS = 3_000L

/** Null when no line should show: not working, or waiting on an approval (the dock shows instead). */
fun workingLine(s: SessionUi): Working? {
    if (s.summary.state != SessionState.working && s.summary.state != SessionState.starting) return null
    s.activeToolId?.let { id -> s.timeline.lastOrNull { it.id == id && it is Item.Tool }?.let { return Working((it as Item.Tool).title) } }
    return when (val last = s.timeline.lastOrNull()) {
        is Item.AgentText -> Working(if (last.thought) "thinking" else "writing")
        else -> Working(null)
    }
}

fun nextVerb(prev: String?, r: Random = Random.Default): String {
    var v: String
    do { v = WORKING_VERBS[r.nextInt(WORKING_VERBS.size)] } while (v == prev && WORKING_VERBS.size > 1)
    return v
}

fun elapsed(ms: Long): String {
    val s = ms / 1000
    return if (s < 60) "${s}s" else "${s / 60}m ${(s % 60).toString().padStart(2, '0')}s"
}

/**
 * `✻ Untangling… · Read cart/tax.ts · 14s`. The glyph breathes, the verb changes every 3 s (old word fades up,
 * new one rises in), the phase cross-fades; with animations off everything simply swaps.
 */
@Composable
fun WorkingLine(w: Working, startedAt: Long, animationsOff: Boolean, modifier: Modifier = Modifier) {
    var verb by remember { mutableStateOf(nextVerb(null)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(VERB_SWAP_MS); verb = nextVerb(verb) } }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }

    val glyph = rememberInfiniteTransition(label = "glyph")
    val t by glyph.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    val k = if (animationsOff) 1f else t

    Row(
        modifier.padding(top = 4.dp, bottom = 2.dp).testTag("working-line").semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "✻", style = RcType.body13.copy(color = Rc.accentHi),
            modifier = Modifier.graphicsLayer {
                alpha = if (animationsOff) 1f else 0.45f + 0.55f * k
                val sc = if (animationsOff) 1f else 0.9f + 0.15f * k
                scaleX = sc; scaleY = sc
                rotationZ = if (animationsOff) 0f else 90f * k
            },
        )
        AnimatedContent(
            targetState = verb,
            transitionSpec = {
                if (animationsOff) fadeIn(snap()) togetherWith fadeOut(snap())
                else (fadeIn(tween(Motion.SLOW, delayMillis = Motion.MED / 2, easing = FastOutSlowInEasing)) + slideInVertically(tween(Motion.SLOW, easing = FastOutSlowInEasing)) { it / 2 }) togetherWith
                    (fadeOut(tween(Motion.MED, easing = FastOutSlowInEasing)) + slideOutVertically(tween(Motion.MED, easing = FastOutSlowInEasing)) { -it / 2 }) using
                    SizeTransform(clip = false) { _, _ -> tween(Motion.SLOW, easing = FastOutSlowInEasing) }
            },
            label = "verb",
        ) { v -> Text("$v…", style = RcType.body13.copy(color = Rc.accentHi, fontWeight = FontWeight.SemiBold)) }
        Crossfade(w.phase, Modifier.weight(1f, fill = false), animationSpec = if (animationsOff) snap() else tween(Motion.MED, easing = FastOutSlowInEasing), label = "phase") { p ->
            if (p != null) Text("· $p", style = RcType.body13.copy(color = Rc.soft), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Text("· ${elapsed((now - startedAt).coerceAtLeast(0))}", style = RcType.body13.copy(color = Rc.faint))
    }
}
