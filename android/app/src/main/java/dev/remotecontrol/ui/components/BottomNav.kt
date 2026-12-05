package dev.remotecontrol.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

enum class Tab(val label: String, val icon: Int) { Home("Home", R.drawable.ic_home), Sessions("Sessions", R.drawable.ic_list), Settings("Settings", R.drawable.ic_sliders) }

@Composable
fun BottomNav(selected: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().drawBehind { drawLine(Rc.hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .navigationBarsPadding().padding(top = 7.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        Tab.entries.forEach { t ->
            val on = t == selected
            Column(Modifier.clickable { onSelect(t) }.padding(horizontal = 18.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                RcIcon(t.icon, tint = if (on) Rc.accentHi else Rc.faint, size = 18.dp)
                Text(t.label, style = RcType.nav10_5.copy(color = if (on) Rc.text else Rc.faint), modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}
