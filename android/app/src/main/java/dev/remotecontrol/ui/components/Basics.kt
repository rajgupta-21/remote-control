package dev.remotecontrol.ui.components

import dev.remotecontrol.ui.theme.pressScale
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

@Composable
fun RcIcon(@DrawableRes res: Int, tint: Color = Rc.soft, size: Dp = Rc.icon, modifier: Modifier = Modifier) {
    Icon(painterResource(res), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

/** The one status language: accent + halo working, amber + halo needs you, mint done, faint idle, coral failed. Live ones pulse. */
@Composable
fun StatusDot(state: SessionState, modifier: Modifier = Modifier, pulse: Boolean = state == SessionState.working || state == SessionState.starting, label: Boolean = false) {
    // Colour alone fails colour-blind users: the states that ask for attention also say so in a word.
    if (label && statusWord(state) != null) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.xs)) {
            StatusDot(state, pulse = pulse)
            StatusWord(state)
        }
        return
    }
    val (color, halo) = when (state) {
        SessionState.working, SessionState.starting -> Rc.accent to Rc.accentWash
        SessionState.needs_you -> Rc.amber to Rc.amberWash
        SessionState.done -> Rc.mint to null
        SessionState.error -> Rc.coral to null
        SessionState.idle, SessionState.ended -> Rc.faint to null
    }
    val animate = pulse && halo != null && !animationsOff()
    val scale = if (animate) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
        t.animateFloat(0.7f, 1.15f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900), androidx.compose.animation.core.RepeatMode.Reverse), label = "s").value
    } else 1f
    Box(modifier.size(12.dp), contentAlignment = Alignment.Center) {
        if (halo != null) Box(Modifier.size(12.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape).background(halo))
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
    }
}

/** The word for a state that asks for attention ("needs you", "failed"); null for the others. */
fun statusWord(state: SessionState): String? = when (state) { SessionState.needs_you -> "needs you"; SessionState.error -> "failed"; else -> null }

/** [statusWord] in its status colour, for a row's trailing slot; nothing for calm states. */
@Composable
fun StatusWord(state: SessionState) {
    statusWord(state)?.let { Text(it, style = RcType.tiny11.copy(color = if (state == SessionState.error) Rc.coral else Rc.amber), maxLines = 1) }
}

/** Icon button for headers and toolbars: the icon stays small, the touch target is the 48 dp Android minimum. */
@Composable
fun IconBtn(@DrawableRes res: Int, contentDescription: String?, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Rc.soft) {
    Box(
        modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.Center,
    ) { RcIcon(res, tint) }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RcType.section13, modifier = modifier.padding(start = Rc.gutter, end = Rc.gutter, top = 18.dp, bottom = 8.dp))
}

/** One raised surface per group; items separated by hairlines. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.padding(horizontal = Rc.gutter).fillMaxWidth().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.raised), content = content)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun GroupItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleMono: Boolean = false,
    subtitleLines: Int = 1,
    divider: Boolean = false,
    titleColor: Color = Rc.text,
    mono: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val press = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        modifier
            .fillMaxWidth()
            .then(
                if (onLongClick != null) Modifier.pressScale(press, 0.985f).combinedClickable(press, androidx.compose.material3.ripple(), onLongClick = onLongClick, onClick = onClick ?: {})
                else if (onClick != null) Modifier.pressScale(press, 0.985f).clickable(press, androidx.compose.material3.ripple(), onClick = onClick) else Modifier,
            )
            .drawBehind { if (divider) drawLine(Rc.hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Rc.space.m),
    ) {
        // A dot is narrower than an icon: both stand in the middle of one column, so titles start on one line.
        leading?.let { Box(Modifier.widthIn(min = Rc.icon), contentAlignment = Alignment.Center) { it() } }
        Column(Modifier.weight(1f)) {
            Text(title, style = (if (mono) RcType.mono11 else RcType.label13).copy(color = titleColor), maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = if (subtitleMono) RcType.mono10.copy(color = Rc.soft) else RcType.small11_5, maxLines = subtitleLines, overflow = TextOverflow.Ellipsis) }
        }
        trailing?.invoke(this)
    }
}

/** The shape of a list that is still loading. It stands still and says nothing, so it can't be taken for data. */
@Composable
fun SkeletonRows(modifier: Modifier = Modifier, rows: Int = 4) {
    Group(modifier.semantics { contentDescription = "Loading" }) {
        repeat(rows) { i ->
            Row(
                Modifier.fillMaxWidth().drawBehind { if (i > 0) drawLine(Rc.hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.m),
            ) {
                Box(Modifier.size(Rc.icon).clip(CircleShape).background(Rc.raised2))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(if (i % 2 == 0) 0.6f else 0.45f).height(10.dp).clip(CircleShape).background(Rc.raised2))
                    Box(Modifier.fillMaxWidth(0.35f).height(8.dp).clip(CircleShape).background(Rc.raised2))
                }
            }
        }
    }
}

/** The one look for a row's action on the right ("Review", "Resume", "Switch"). */
@Composable
fun RowAction(text: String) = Text(text, style = RcType.label13.copy(color = Rc.accentHi), maxLines = 1)

@Composable
fun DeltaText(added: Int?, removed: Int?, modifier: Modifier = Modifier) {
    if ((added ?: 0) <= 0 && (removed ?: 0) <= 0) return // an empty row would still push its neighbour off the edge
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (added != null && added > 0) Text("+$added", style = RcType.small11_5.copy(color = Rc.mint))
        if (removed != null && removed > 0) Text("−$removed", style = RcType.small11_5.copy(color = Rc.coral))
    }
}

/** Tiny add/remove ratio bar used in the Changes list. */
@Composable
fun RatioBar(added: Int, removed: Int, modifier: Modifier = Modifier) {
    val total = (added + removed).coerceAtLeast(1)
    Row(modifier.width(46.dp).height(3.dp).clip(RoundedCornerShape(3.dp)).background(Rc.hair)) {
        if (added > 0) Box(Modifier.weight(added.toFloat() / total).height(3.dp).background(Rc.mint))
        if (removed > 0) Box(Modifier.weight(removed.toFloat() / total).height(3.dp).background(Rc.coral))
    }
}

/** An empty view that says what's missing and, when there is one, offers the next step as a button. A whole page also gets a picture ([icon]). */
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null, @DrawableRes icon: Int? = null) {
    if (icon != null) return Column(
        modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Rc.space.m),
    ) {
        IconCircle(icon)
        Text(text, style = RcType.body13.copy(color = Rc.soft, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        if (action != null && onAction != null) RcButton(action, ButtonKind.Primary, onClick = onAction)
    }
    Column(modifier.padding(Rc.gutter), verticalArrangement = Arrangement.spacedBy(Rc.space.m)) {
        Text(text, style = RcType.body13.copy(color = Rc.soft))
        if (action != null && onAction != null) RcButton(action, ButtonKind.Primary, onClick = onAction)
    }
}

/** The picture of an empty or failed page. */
@Composable
fun IconCircle(@DrawableRes icon: Int) =
    Box(Modifier.size(52.dp).clip(CircleShape).background(Rc.raised), contentAlignment = Alignment.Center) { RcIcon(icon, tint = Rc.soft, size = 22.dp) }

/** The first line of a tab screen: the title on the gutter, buttons whose icons end on the other gutter. */
@Composable
fun TabHeader(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, top = Rc.space.s).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = RcType.title22, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun TopBar(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null, onTitleClick: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = Rc.space.xs), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconBox(R.drawable.ic_back, onBack) else Spacer(Modifier.width(Rc.gutter))
        Column(Modifier.weight(1f).then(if (onTitleClick != null) Modifier.clickable(onClick = onTitleClick) else Modifier).padding(end = 4.dp)) {
            Text(title, style = RcType.head14, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        actions()
    }
}

@Composable
fun IconBox(@DrawableRes res: Int, onClick: () -> Unit, tint: Color = Rc.soft) = IconBtn(res, null, onClick, tint = tint)

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RcType.title22, modifier = modifier.padding(horizontal = Rc.gutter).padding(top = 8.dp))
}
