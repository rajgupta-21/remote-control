package dev.remotecontrol.ui.components

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.WindowInsets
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
    // Android 15+ doesn't hand the sheet's own window the system-bar sizes, so read them from the screen behind it too.
    val dens = androidx.compose.ui.platform.LocalDensity.current
    val outerView = androidx.compose.ui.platform.LocalView.current
    fun platformInsets() = androidx.core.view.ViewCompat.getRootWindowInsets(outerView)
        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.ime() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
    val outer = WindowInsets.systemBars.union(WindowInsets.ime)
    val outerTop = maxOf(outer.getTop(dens), platformInsets()?.top ?: 0)
    val outerBottom = maxOf(outer.getBottom(dens), platformInsets()?.bottom ?: 0)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Where this window really is on screen: on Android 15 it can sit below the status bar yet keep full-screen height,
        // so its bottom hangs off the screen. Pad by the actual overlap with the system bars (and keyboard).
        // Shrink the sheet's window above the keyboard instead of panning it (which left the buttons under the keyboard).
        val dialogWindow = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect {
            dialogWindow?.let { w ->
                w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                // Cover the whole screen (Android 15 otherwise shifts the window below the status bar at full height);
                // the padding below then keeps the sheet clear of the bars and the keyboard.
                if (android.os.Build.VERSION.SDK_INT >= 30) w.attributes = w.attributes.apply { fitInsetsTypes = 0 }
                w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            }
        }
        var winY by remember { mutableIntStateOf(0) }
        var winH by remember { mutableIntStateOf(0) }
        val screenH = outerView.rootView.height
        val inner = WindowInsets.systemBars.union(WindowInsets.ime)
        val topPx = maxOf(outerTop - winY, inner.getTop(dens), 0)
        val bottomPx = if (winH == 0) maxOf(outerBottom, inner.getBottom(dens)) else maxOf((winY + winH) - (screenH - outerBottom), inner.getBottom(dens), 0)
        val top = with(dens) { topPx.toDp() }
        val bottom = with(dens) { bottomPx.toDp() }
        val off = animationsOff()
        val slide = remember { Animatable(if (off) 0f else 1f) }
        LaunchedEffect(Unit) { if (!off) slide.animateTo(0f, tween(220)) }
        BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { c -> winY = c.positionOnScreen().y.toInt(); winH = c.size.height }.padding(top = top, bottom = bottom)) {
            Box(Modifier.fillMaxSize().background(Rc.scrim).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss))
            Column(
                // Never taller than the visible screen (some phones report a window taller than what's shown).
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .heightIn(max = maxHeight * maxHeightFraction)
                    .graphicsLayer { translationY = slide.value * size.height }
                    // Uniform corners: a top-only rounded clip hit-tests as a path, and taps fell through to the scrim.
                    .clip(RoundedCornerShape(Rc.sheetRadius)).background(Rc.raised)
                    .clickable(remember { MutableInteractionSource() }, null) {},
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
