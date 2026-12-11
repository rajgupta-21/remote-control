package dev.remotecontrol.ui.screens.knowledge

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.knowledge.typePlural
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

// Small pieces shared by the knowledge screens (graph, note, sheet, settings), styled like the approved mockup.

@Composable
fun TypeDot(type: String, size: Dp = 8.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).clip(CircleShape).background(typeColor(type)))

/** A type filter chip: coloured dot + "Chats"; on = filled, off = outlined. */
@Composable
internal fun TypeChip(type: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.testTag("kchip-$type").semantics { selected = on; role = Role.Checkbox }
            .clip(RoundedCornerShape(999.dp))
            .then(if (on) Modifier.background(Rc.raised2) else Modifier.border(1.dp, Rc.hair, RoundedCornerShape(999.dp)))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TypeDot(type)
        Text(typePlural(type), style = RcType.body12_5.copy(color = if (on) Rc.text else Rc.soft), maxLines = 1)
    }
}

/** An outlined pill (the project scope picker): text + a small down arrow. */
@Composable
internal fun ScopePill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(999.dp)).border(1.dp, Rc.hair, RoundedCornerShape(999.dp)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text, style = RcType.body12_5.copy(color = Rc.soft), maxLines = 1)
        RcIcon(R.drawable.ic_down, tint = Rc.soft, size = 13.dp)
    }
}

/** The small "Everything | Around a note" switch floating over the graph. */
@Composable
internal fun OverlaySwitch(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(Rc.raised).border(1.dp, Rc.hair, RoundedCornerShape(10.dp)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            Box(
                Modifier.semantics { this.selected = on; role = Role.Tab }.clip(RoundedCornerShape(7.dp)).background(if (on) Rc.raised2 else Rc.raised)
                    .clickable { onSelect(i) }.padding(horizontal = 12.dp, vertical = 5.dp),
            ) { Text(o, style = RcType.body12_5.copy(color = if (on) Rc.text else Rc.soft, fontSize = RcType.body12_5.fontSize * 0.96f), maxLines = 1) }
        }
    }
}

/** A square floating map button (zoom in / out / recenter). */
@Composable
internal fun MapButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Rc.raised).border(1.dp, Rc.hair, RoundedCornerShape(12.dp))
            .semantics { contentDescription = description }.clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { RcIcon(icon, tint = Rc.soft, size = 20.dp) }
}

/** Uppercase small label over a group ("DECISIONS MADE HERE", "WHAT GOES IN"). */
@Composable
internal fun SmallCaps(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), style = RcType.small11_5.copy(color = Rc.faint, letterSpacing = androidx.compose.ui.unit.TextUnit(0.07f, androidx.compose.ui.unit.TextUnitType.Em), fontWeight = FontWeight(500)), modifier = modifier)
