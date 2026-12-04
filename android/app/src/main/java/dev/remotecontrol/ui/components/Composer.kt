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
        ) { RcIcon(R.drawable.ic_up, tint = Rc.text) }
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
