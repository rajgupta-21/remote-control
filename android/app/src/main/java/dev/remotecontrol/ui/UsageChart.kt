package dev.remotecontrol.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** Seven quiet bars; only today's is in accent. */
@Composable
fun UsageChart(bars: List<Float>, labels: List<String>, modifier: Modifier = Modifier) {
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(58.dp)) {
            if (bars.isEmpty()) return@Canvas
            val gap = 6.dp.toPx()
            val w = (size.width - gap * (bars.size - 1)) / bars.size
            bars.forEachIndexed { i, v ->
                val h = (size.height * v.coerceIn(0.04f, 1f))
                val x = i * (w + gap)
                val last = i == bars.lastIndex
                if (last) drawRoundRect(Brush.verticalGradient(listOf(Rc.accentHi, Rc.accent)), Offset(x, size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
                else drawRoundRect(Rc.hair, Offset(x, size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            labels.forEachIndexed { i, l ->
                Text(l, style = RcType.tiny11.copy(color = if (i == labels.lastIndex) Rc.text else Rc.faint), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            }
        }
    }
}
