package dev.remotecontrol.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.components.ScreenTitle
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(state: AppState, onPair: () -> Unit, onNavigate: (dev.remotecontrol.ui.components.Tab) -> Unit) {
    val ctx = LocalContext.current
    val notify by Store.prefs.notify.collectAsState(initial = NotifyPrefs())
    var confirmReplace by remember { mutableStateOf(false) }
    val m = state.machine
    val pm = ctx.getSystemService(PowerManager::class.java)
    val exempt = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true

    dev.remotecontrol.ui.components.RcScreen(bottom = { dev.remotecontrol.ui.components.BottomNav(dev.remotecontrol.ui.components.Tab.Settings, onNavigate) }) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("Settings")
        SectionTitle("Computers")
        Group {
            val (sub, dot) = when (val c = state.conn) {
                is Conn.Online -> "Connected · ${c.latencyMs ?: "–"} ms" to SessionState.done
                Conn.Connecting -> "Connecting…" to SessionState.idle
                is Conn.Unreachable -> (when { c.addressGone -> "Can't reach it — if the computer restarted, run rc pair and scan again"; c.asleepLikely -> "Computer asleep"; else -> "Can't reach it" }) to SessionState.idle
                is Conn.Rejected -> "Not paired anymore — pair again" to SessionState.error
                Conn.Unpaired -> "No computer paired" to SessionState.idle
            }
            GroupItem(m?.name ?: "Your computer", subtitle = sub, leading = { RcIcon(R.drawable.ic_laptop) }, trailing = { StatusDot(dot) })
            m?.tunnel?.url?.let { url ->
                GroupItem("Cloudflare tunnel", subtitle = url.removePrefix("https://") + if (m.tunnel.healthy) "" else " · not reachable", divider = true)
            }
            if (m != null) GroupItem(
                if (m.awake.lidProtected) "Keeps running with the lid closed" else "Keep the lid open while tasks run",
                subtitle = if (m.awake.holding) "Staying awake for active tasks" else "Sleeps normally when idle",
                divider = true,
            )
            GroupItem("Pair a computer", divider = true, titleColor = Rc.accentHi, leading = { RcIcon(R.drawable.ic_plus, tint = Rc.accentHi) },
                onClick = { if (state.conn is Conn.Unpaired) onPair() else confirmReplace = true })
        }
        SectionTitle("Coding tools")
        Group {
            val clis = m?.clis.orEmpty()
            if (clis.isEmpty()) GroupItem("kiro-cli", subtitle = "Connect to your computer to check", leading = { RcIcon(R.drawable.ic_term) })
            clis.forEachIndexed { i, c ->
                GroupItem(
                    c.name, divider = i > 0, leading = { RcIcon(R.drawable.ic_term) },
                    subtitle = when {
                        !c.installed -> "Not installed on your computer"
                        c.loggedIn == false -> if (c.id == "claude") "Not logged in — run claude auth login on your laptop" else "Not logged in — run ${c.name} login on your laptop"
                        else -> "Version ${c.version ?: "?"}"
                    },
                    trailing = { StatusDot(if (c.installed && c.loggedIn != false) SessionState.done else SessionState.needs_you) },
                )
            }
            GroupItem("Any tool that speaks ACP can be added", subtitle = "Ask Claude to add an adapter in the daemon", divider = true, titleColor = Rc.faint, leading = { RcIcon(R.drawable.ic_term, tint = Rc.faint) })
        }
        SectionTitle("Notify me when")
        Group {
            GroupItem("A session needs approval", trailing = { RcSwitch(notify.approval) { v -> Store.launch { Store.prefs.setNotify(notify.copy(approval = v)) } } })
            GroupItem("A task finishes", divider = true, trailing = { RcSwitch(notify.done) { v -> Store.launch { Store.prefs.setNotify(notify.copy(done = v)) } } })
            GroupItem("Something fails", divider = true, trailing = { RcSwitch(notify.fail) { v -> Store.launch { Store.prefs.setNotify(notify.copy(fail = v)) } } })
            if (!exempt) GroupItem(
                "Keep notifications working when your phone is idle", divider = true, titleColor = Rc.accentHi,
                subtitle = "Lets the app stay connected while tasks run",
                onClick = { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) },
            )
        }
        Spacer(Modifier.height(24.dp))
    }
    }
    if (confirmReplace) AlertDialog(
        onDismissRequest = { confirmReplace = false }, containerColor = Rc.raised,
        title = { Text("Pair a different computer?", style = RcType.sheet16) },
        text = { Text("This replaces ${m?.name ?: "your current computer"}.", style = RcType.body12_5.copy(color = Rc.soft)) },
        confirmButton = { TextButton({ confirmReplace = false; onPair() }) { Text("Continue", style = RcType.label13.copy(color = Rc.accentHi)) } },
        dismissButton = { TextButton({ confirmReplace = false }) { Text("Cancel", style = RcType.label13) } },
    )
}
