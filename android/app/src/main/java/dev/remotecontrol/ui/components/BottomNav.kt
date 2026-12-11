package dev.remotecontrol.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

enum class Tab(val label: String, val icon: Int) {
    Home("Home", R.drawable.ic_home), Sessions("Sessions", R.drawable.ic_list), Design("Design", R.drawable.ic_spark),
    Knowledge("Knowledge", R.drawable.ic_graph), Settings("Settings", R.drawable.ic_sliders),
}

/** The tabs shown: Knowledge only when the computer has the knowledge graph ([dev.remotecontrol.model.Feature.KNOWLEDGE]). */
fun navTabs(knowledge: Boolean): List<Tab> = Tab.entries.filter { it != Tab.Knowledge || knowledge }

/** Home · Sessions · Design · (Knowledge) · Settings. Lives in each tab screen's bottom slot; hidden while the keyboard is up. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun BottomNav(selected: Tab, onSelect: (Tab) -> Unit, knowledge: Boolean = false) {
    if (androidx.compose.foundation.layout.WindowInsets.isImeVisible) return
    // Equal cells (weight) so every tab has the same target; labels never wrap or get cut at large font.
    Row(
        Modifier.fillMaxWidth().drawBehind { drawLine(Rc.hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(top = 3.dp, bottom = 2.dp),
    ) {
        navTabs(knowledge).forEach { t ->
            val on = t == selected
            Column(
                Modifier.weight(1f).heightIn(min = 48.dp).testTag("tab-${t.name}").clickable { onSelect(t) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                RcIcon(t.icon, tint = if (on) Rc.accentHi else Rc.faint, size = 18.dp)
                Text(t.label, style = RcType.nav10_5.copy(color = if (on) Rc.text else Rc.faint), modifier = Modifier.padding(top = 3.dp), maxLines = 1, softWrap = false)
            }
        }
    }
}
