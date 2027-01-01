package dev.remotecontrol.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.provider.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** The bottom input used on Home ("New task in …") and in sessions. */
@Composable
fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes leadingIcon: Int? = null,
    onLeading: (() -> Unit)? = null,
    sendEnabled: Boolean = value.isNotBlank(),
) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rc.raised).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leadingIcon != null) Box(Modifier.clickable(enabled = onLeading != null) { onLeading?.invoke() }) { RcIcon(leadingIcon, tint = Rc.faint) }
        Box(Modifier.weight(1f).heightIn(min = 22.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = RcType.body13.copy(color = Rc.faint), maxLines = 1)
            BasicTextField(value, onValueChange, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), maxLines = 6, modifier = Modifier.fillMaxWidth())
        }
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(11.dp)).background(Rc.accent).alpha(if (sendEnabled) 1f else 0.4f)
                .clickable(enabled = sendEnabled, onClick = onSend),
            contentAlignment = Alignment.Center,
        ) { RcIcon(R.drawable.ic_up, tint = Rc.onAccent) }
    }
}

/** True when the user turned animations off in system settings. */
@Composable
fun animationsOff(): Boolean {
    val ctx = LocalContext.current
    return Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

/** The only ambient motion in the app: a soft accent sweep across text that is happening right now. */
fun Modifier.shimmer(enabled: Boolean): Modifier = composed {
    if (!enabled || animationsOff()) return@composed this
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "x")
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = size.width
            drawRect(
                Brush.linearGradient(listOf(Rc.soft.copy(alpha = 0f), Rc.accentHi, Rc.soft.copy(alpha = 0f)), Offset(w * (x - 0.3f), 0f), Offset(w * (x + 0.3f), 0f)),
                blendMode = BlendMode.SrcAtop,
            )
        }
}

/** An attachment waiting to be sent, as the composer shows it. */
data class AttachmentPreview(val label: String, val image: Boolean)

/** Context-window use as a tiny ring (accent fill on a hairline track). */
@Composable
fun ContextRing(fraction: Float, modifier: Modifier = Modifier) {
    val track = Rc.hair
    val fill = if (fraction > 0.85f) Rc.amber else Rc.soft
    androidx.compose.foundation.Canvas(modifier.size(12.dp)) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
        drawArc(track, 0f, 360f, false, style = stroke)
        drawArc(fill, -90f, 360f * fraction.coerceIn(0f, 1f), false, style = stroke)
    }
}

/**
 * The session composer: chips row (model, mode, context, stop), attachment chips, and the input row
 * (attach · text up to 6 lines, then it scrolls · send). It always sits in the screen's bottom slot.
 */
@Composable
fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    sendEnabled: Boolean,
    onSend: () -> Unit,
    attachments: List<AttachmentPreview>,
    onRemoveAttachment: (Int) -> Unit,
    onAttach: () -> Unit,
    modifier: Modifier = Modifier,
    above: (@Composable () -> Unit)? = null,
    chips: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    val engine = dev.remotecontrol.voice.LocalVoice.current?.takeIf { it.available }
    val voice = androidx.compose.runtime.remember { VoiceSession() }
    val latest = androidx.compose.runtime.rememberUpdatedState(value)
    val canSend = androidx.compose.runtime.rememberUpdatedState(sendEnabled)
    val send = androidx.compose.runtime.rememberUpdatedState(onSend)
    // a long-press voice message: send after the inserted text has been composed, and only if sending is allowed
    androidx.compose.runtime.LaunchedEffect(voice.sendPending) {
        if (!voice.sendPending) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        voice.sendPending = false
        if (canSend.value) send.value()
    }
    if (engine != null) androidx.compose.runtime.DisposableEffect(engine) { onDispose { engine.cancel() } }
    androidx.compose.foundation.layout.Column(modifier.fillMaxWidth().background(Rc.base).padding(horizontal = Rc.gutter).padding(top = 6.dp, bottom = 8.dp)) {
        above?.invoke()
        if (engine != null) VoiceStrip(engine, voice, { latest.value }, onValueChange)
        if (chips != null) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = chips,
        )
        if (attachments.isNotEmpty()) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            attachments.forEachIndexed { i, a ->
                Row(
                    Modifier.clip(RoundedCornerShape(9.dp)).background(Rc.raised2).padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RcIcon(if (a.image) R.drawable.ic_image else R.drawable.ic_file, size = 13.dp)
                    Text(a.label, style = if (a.image) RcType.tiny11 else RcType.mono10.copy(color = Rc.soft), maxLines = 1)
                    IconBtn(R.drawable.ic_x, "Remove ${a.label}", { onRemoveAttachment(i) }, modifier = Modifier.size(28.dp), tint = Rc.faint)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rc.raised).padding(end = 6.dp),
            verticalAlignment = Alignment.Bottom, // the buttons stay on the last line while the text grows; each part is 48 dp, so one line is level
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconBtn(R.drawable.ic_plus, "Attach", onAttach)
            Box(Modifier.weight(1f).heightIn(min = 48.dp).padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = RcType.body13.copy(color = Rc.faint), maxLines = 1)
                BasicTextField(value, onValueChange, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), maxLines = 6, modifier = Modifier.fillMaxWidth())
            }
            if (engine != null) Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) { VoiceMic(engine, voice, { latest.value }, onValueChange, onSend) }
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(if (sendEnabled) Rc.accent else Rc.raised2)
                        .clickable(enabled = sendEnabled, onClick = onSend)
                        .semantics { contentDescription = "Send" },
                    contentAlignment = Alignment.Center,
                ) { RcIcon(R.drawable.ic_up, tint = if (sendEnabled) Rc.onAccent else Rc.faint) }
            }
        }
    }
}
