package dev.remotecontrol.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** One tab in a [ScrollTabs] strip. `count` shows faint after the label; `alert` adds a coral dot (e.g. console errors). */
data class TabSpec(val id: String, val label: String, val count: Int? = null, val alert: Boolean = false)

/** Horizontally scrolling tab strip with an accent underline — the session's Chat · Changes · Git · Preview … row. */
@Composable
fun ScrollTabs(tabs: List<TabSpec>, selected: String, modifier: Modifier = Modifier,
    /** Buttons at the right end of the strip, where there is room, instead of in the title's row. */
    trailing: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    onSelect: (String) -> Unit,
) {
  Row(
    modifier.fillMaxWidth()
        .drawBehind { drawLine(Rc.hair, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx()) },
    verticalAlignment = Alignment.Bottom,
  ) {
    Row(
        Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        tabs.forEach { t ->
            val on = t.id == selected
            Row(
                Modifier.clickable { onSelect(t.id) }
                    .drawBehind { if (on) drawLine(Rc.accent, Offset(0f, size.height - 1.dp.toPx()), Offset(size.width, size.height - 1.dp.toPx()), 2.dp.toPx()) }
                    .heightIn(min = 48.dp), // as high as the buttons beside it, so names and icons stand on one line
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(t.label, style = RcType.body12_5.copy(color = if (on) Rc.text else Rc.soft, fontWeight = FontWeight(if (on) 500 else 400)))
                t.count?.takeIf { it > 0 }?.let { Text("$it", style = RcType.tiny11.copy(color = Rc.faint)) }
                if (t.alert) Box(Modifier.testTag("tab-alert-${t.id}").size(5.dp).clip(CircleShape).background(Rc.coral))
            }
        }
    }
    trailing?.invoke(this)
  }
}
