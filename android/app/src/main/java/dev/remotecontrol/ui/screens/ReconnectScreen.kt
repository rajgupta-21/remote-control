package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.ui.age
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

enum class ReconnectReason { AddressGone, Rejected }

/** Shown instead of the app when the tunnel address changed or the pairing was rejected: say why, and how to fix it here. */
@Composable
fun ReconnectScreen(name: String, lastSeenMs: Long?, reason: ReconnectReason, onScan: () -> Unit, onRetry: () -> Unit) {
    RcScreen(bottom = {
        Column(Modifier.padding(horizontal = 30.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RcButton("Scan new code", modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_qr, onClick = onScan)
            if (reason == ReconnectReason.AddressGone) RcButton("Try again", ButtonKind.Ghost, Modifier.fillMaxWidth(), onClick = onRetry)
            Text("Tasks keep running on the computer while you're away.", style = RcType.small11_5.copy(color = Rc.faint), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 30.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Rc.coral))
            Text("Can't reach $name", style = RcType.title22)
            Text(
                when (reason) {
                    ReconnectReason.AddressGone -> "Its tunnel address changed — usually because the computer restarted." + (lastSeenMs?.let { " Last seen ${age(it)} ago." } ?: "")
                    ReconnectReason.Rejected -> "This phone isn't paired with $name anymore. Run rc pair on the computer and scan the code."
                },
                style = RcType.body13.copy(color = Rc.soft),
            )
            Column(Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.raised).padding(horizontal = 14.dp, vertical = 10.dp)) {
                listOf("On the computer, run rc pair", "Scan the code it shows").forEachIndexed { i, t ->
                    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("${i + 1}", style = RcType.label13, modifier = Modifier.widthIn(min = 10.dp)) // a 1 is narrower than a 2
                        Text(t, style = RcType.body12_5.copy(color = Rc.soft))
                    }
                }
            }
        }
    }
}
