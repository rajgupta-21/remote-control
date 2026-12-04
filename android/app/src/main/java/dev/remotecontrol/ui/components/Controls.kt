package dev.remotecontrol.ui.components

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
fun RcButton(text: String, kind: ButtonKind = ButtonKind.Primary, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val bg = when (kind) { ButtonKind.Primary -> Rc.accent; ButtonKind.Ghost -> Rc.sunken; ButtonKind.Danger -> Rc.coralWash }
    val fg = when (kind) { ButtonKind.Primary -> Rc.text; ButtonKind.Ghost -> Rc.text; ButtonKind.Danger -> Rc.coral }
    Box(
        modifier.clip(RoundedCornerShape(Rc.controlRadius)).background(bg).alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 11.dp, horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = RcType.label13.copy(color = fg, fontWeight = androidx.compose.ui.text.font.FontWeight(600)), textAlign = TextAlign.Center) }
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, dropdown: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        modifier.clip(RoundedCornerShape(8.dp)).background(Rc.sunken)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text, style = RcType.tiny11)
        if (dropdown) RcIcon(R.drawable.ic_down, size = 11.dp)
    }
}

@Composable
fun Segmented(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Rc.sunken).padding(3.dp)) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(if (on) Rc.raised else Rc.sunken)
                    .clickable { onSelect(i) }.padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) { Text(o, style = RcType.body12_5.copy(color = if (on) Rc.text else Rc.soft)) }
        }
    }
}

@Composable
fun RcSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val track by animateColorAsState(if (checked) Rc.accent else Rc.hair, label = "track")
    val x by animateDpAsState(if (checked) 15.dp else 2.dp, label = "knob")
    Box(Modifier.width(32.dp).height(19.dp).clip(CircleShape).background(track).clickable { onChange(!checked) }) {
        Box(Modifier.offset(x = x, y = 2.dp).size(15.dp).clip(CircleShape).background(if (checked) Rc.text else Rc.soft))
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
