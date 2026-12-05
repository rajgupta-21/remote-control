package dev.remotecontrol.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/**
 * Bottom sheet: scrim, grab handle, optional title, a scrolling body and [actions] pinned underneath it.
 * Drawn in its own edge-to-edge window and padded for the keyboard, so the actions are always above it.
 */
@Composable
fun RcSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    maxHeightFraction: Float = 0.92f,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val off = animationsOff()
        val slide = remember { Animatable(if (off) 0f else 1f) }
        LaunchedEffect(Unit) { if (!off) slide.animateTo(0f, tween(220)) }
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            Box(Modifier.fillMaxSize().background(Rc.scrim).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss))
            Column(
                // Never taller than the visible screen (some phones report a window taller than what's shown).
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .heightIn(max = minOf(maxHeight, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp) * maxHeightFraction)
                    .graphicsLayer { translationY = slide.value * size.height }
                    // Uniform corners: a top-only rounded clip hit-tests as a path, and taps fell through to the scrim.
                    .clip(RoundedCornerShape(Rc.sheetRadius)).background(Rc.raised)
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .navigationBarsPadding(),
            ) {
                Box(Modifier.fillMaxWidth().padding(top = 9.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(4.dp)).background(Rc.hair))
                }
                if (title != null) Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, end = 8.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = RcType.sheet16, modifier = Modifier.weight(1f))
                    IconBtn(R.drawable.ic_close, "Close", onDismiss)
                }
                // Body and buttons scroll together, so every field and the action buttons can always be reached.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Column(Modifier.padding(horizontal = Rc.gutter).padding(bottom = 14.dp)) { content() }
                    if (actions != null) ActionBar(content = actions)
                }
            }
        }
    }
}

/** Fixed bottom row of buttons, separated from content by a hairline. */
@Composable
fun ActionBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().size(width = 0.dp, height = 1.dp).background(Rc.hair))
        Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}
