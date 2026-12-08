package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.data.Computers
import dev.remotecontrol.data.SavedComputer
import dev.remotecontrol.model.Conn
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay

/** How long a tapped computer may take before its row says it can't be reached. */
internal const val PICK_TIMEOUT_MS = 8_000L

/** One row's look while choosing. */
internal enum class PickRow { Idle, Connecting, Failed }

internal fun pickRow(id: String, trying: String?, failed: String?): PickRow = when (id) {
    trying -> PickRow.Connecting
    failed -> PickRow.Failed
    else -> PickRow.Idle
}

/**
 * "Choose a computer": offered on every fresh launch and from the "Not connected" banner. Nothing connects until a
 * row is tapped; the sheet closes once that computer is online, or the row says it can't be reached.
 */
@Composable
fun ComputerPicker(
    computers: List<SavedComputer>,
    conn: Conn,
    activeId: String?,
    onChoose: (String) -> Unit,
    onPairNew: () -> Unit,
    onDismiss: () -> Unit,
    now: () -> Long = System::currentTimeMillis,
) {
    var trying by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    /** Whether this attempt has reached "Connecting" — before that, an Unreachable is the previous attempt's. */
    var sawConnecting by remember { mutableStateOf(false) }
    val t = trying
    LaunchedEffect(t, conn, activeId) {
        if (t == null || activeId != t) return@LaunchedEffect
        when (conn) {
            is Conn.Connecting -> sawConnecting = true
            is Conn.Online -> { trying = null; onDismiss() }
            is Conn.Unreachable, is Conn.Rejected -> if (sawConnecting) { failed = t; trying = null }
            else -> Unit
        }
    }
    LaunchedEffect(t) { if (t != null) { delay(PICK_TIMEOUT_MS); if (trying == t) { failed = t; trying = null } } }
    RcSheet(onDismiss = onDismiss, title = "Choose a computer") {
        Text("Pick which one to connect to", style = RcType.small11_5, modifier = Modifier.padding(bottom = 4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            computers.forEach { c ->
                val id = c.pairing.id
                val row = pickRow(id, trying, failed)
                val shape = RoundedCornerShape(16.dp)
                Row(
                    Modifier.fillMaxWidth().testTag("computer-$id").clip(shape)
                        .background(if (row == PickRow.Connecting) Rc.accentWash else Rc.raised2)
                        .border(1.dp, when (row) { PickRow.Connecting -> Rc.accent; PickRow.Failed -> Rc.amber; else -> Rc.raised2 }, shape)
                        .clickable(enabled = row != PickRow.Connecting) { failed = null; sawConnecting = false; trying = id; onChoose(id) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Rc.sunken), contentAlignment = Alignment.Center) { RcIcon(R.drawable.ic_laptop) }
                    Column(Modifier.weight(1f)) {
                        Text(c.pairing.name, style = RcType.label13)
                        Text(
                            when (row) {
                                PickRow.Connecting -> "Connecting…"
                                PickRow.Failed -> "Can't reach it — is it asleep?"
                                PickRow.Idle -> listOfNotNull(c.os?.let { OS_LABEL[it] ?: it }, Computers.lastUsed(c.lastUsedAt, now())).joinToString(" · ")
                            },
                            style = RcType.small11_5.copy(color = if (row == PickRow.Failed) Rc.amber else Rc.soft),
                        )
                    }
                    when (row) {
                        PickRow.Connecting -> CircularProgressIndicator(Modifier.size(16.dp), color = Rc.accentHi, strokeWidth = 2.dp)
                        PickRow.Failed -> Text("Retry", style = RcType.label13.copy(color = Rc.text))
                        PickRow.Idle -> Text("›", style = RcType.label13.copy(color = Rc.faint))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onPairNew).padding(vertical = 12.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RcIcon(R.drawable.ic_plus, tint = Rc.accentHi)
                Text("Pair a new computer", style = RcType.label13.copy(color = Rc.accentHi))
            }
            Text("Not now", style = RcType.label13.copy(color = Rc.soft),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onDismiss).padding(12.dp).testTag("picker-not-now"),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

private val OS_LABEL = mapOf("mac" to "macOS", "windows" to "Windows", "wsl" to "Windows (WSL)", "linux" to "Linux")
