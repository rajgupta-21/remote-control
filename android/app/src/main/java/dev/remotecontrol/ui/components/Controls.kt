package dev.remotecontrol.ui.components

import androidx.compose.runtime.remember
import dev.remotecontrol.ui.theme.Haptics
import dev.remotecontrol.ui.theme.pressScale
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

enum class ButtonKind { Primary, Ghost, Danger }

@Composable
fun RcButton(
    text: String,
    kind: ButtonKind = ButtonKind.Primary,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @androidx.annotation.DrawableRes icon: Int? = null,
    onClick: () -> Unit,
) {
    val bg = when (kind) { ButtonKind.Primary -> Rc.accent; ButtonKind.Ghost -> Rc.raised2; ButtonKind.Danger -> Rc.coralWash }
    val fg = when (kind) { ButtonKind.Primary -> Rc.onAccent; ButtonKind.Ghost -> Rc.text; ButtonKind.Danger -> Rc.coral }
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val view = androidx.compose.ui.platform.LocalView.current
    Row(
        modifier.pressScale(press).heightIn(min = 40.dp).alpha(if (enabled) 1f else 0.45f).clip(RoundedCornerShape(Rc.controlRadius)).background(bg) // alpha first: it only fades what comes after it
            .clickable(press, androidx.compose.material3.ripple(), enabled = enabled) { if (kind == ButtonKind.Danger) Haptics.reject(view) else Haptics.confirm(view); onClick() }.padding(vertical = 10.dp, horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { RcIcon(it, tint = fg, size = 14.dp) }
        Text(text, style = RcType.label13.copy(color = fg), textAlign = TextAlign.Center, maxLines = 1)
    }
}

@Composable
fun Chip(
    text: String,
    modifier: Modifier = Modifier,
    @androidx.annotation.DrawableRes icon: Int? = null,
    selected: Boolean = false,
    dropdown: Boolean = false,
    /** On a card, which has a chip's own colour: one step lighter, or the chip can't be seen and its text looks misplaced. */
    onCard: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val fg = if (selected) Rc.accentHi else Rc.soft
    Row(
        modifier.clip(RoundedCornerShape(999.dp)).background(if (selected) Rc.accentWash else if (onCard) Rc.raised2 else Rc.raised)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        icon?.let { RcIcon(it, tint = fg, size = 12.dp) }
        Text(text, style = RcType.tiny11.copy(color = fg), maxLines = 1)
        if (dropdown) RcIcon(R.drawable.ic_down, tint = fg, size = 11.dp)
    }
}

@Composable
fun Segmented(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    // Equal widths when they fit; when labels are too long for the screen, the row scrolls sideways instead of cutting them off.
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken)) {
        val cell = ((maxWidth - 4.dp - 2.dp * (options.size - 1)) / options.size.coerceAtLeast(1))
        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            options.forEachIndexed { i, o ->
                val on = i == selected
                Box(
                    Modifier.widthIn(min = cell).clip(RoundedCornerShape(8.dp)).background(if (on) Rc.chosen else Rc.sunken)
                        .clickable { if (i != selected) Haptics.tick(view); onSelect(i) }.padding(vertical = 6.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(o, style = RcType.small11_5.copy(color = if (on) Rc.text else Rc.soft, fontWeight = androidx.compose.ui.text.font.FontWeight(if (on) 500 else 400)), maxLines = 1, softWrap = false) }
            }
        }
    }
}

@Composable
fun RcSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val track by animateColorAsState(if (checked) Rc.accent else Rc.raised2, label = "track")
    val x by animateDpAsState(if (checked) 15.dp else 2.dp, label = "knob")
    val view = androidx.compose.ui.platform.LocalView.current
    Box(Modifier.width(32.dp).height(19.dp).clip(CircleShape).background(track).clickable { Haptics.tick(view); onChange(!checked) }) {
        Box(Modifier.offset(x = x, y = 2.dp).size(15.dp).clip(CircleShape).background(if (checked) Rc.onAccent else Rc.soft))
    }
}

@Composable
fun Field(text: String, modifier: Modifier = Modifier, placeholder: Boolean = false, mono: Boolean = false, onClick: (() -> Unit)? = null, trailingDown: Boolean = true) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = (if (mono) RcType.mono11 else RcType.body13).copy(color = if (placeholder) Rc.faint else Rc.text), modifier = Modifier.weight(1f), maxLines = 1)
        if (trailingDown) RcIcon(R.drawable.ic_down, tint = Rc.faint)
    }
}
