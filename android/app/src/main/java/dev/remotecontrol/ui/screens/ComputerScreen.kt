package dev.remotecontrol.ui.screens

import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.drawBehind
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
import dev.remotecontrol.ui.components.RowAction
import dev.remotecontrol.ui.components.TabHeader
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import dev.remotecontrol.data.Appearance
import androidx.compose.foundation.layout.padding
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.homeSubline
import dev.remotecontrol.ui.theme.TextSize
import dev.remotecontrol.ui.theme.ThemePref
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import dev.remotecontrol.ui.UsageChart
import dev.remotecontrol.ui.homeModel
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.IconBtn
import androidx.compose.ui.text.style.TextOverflow

/** Lid-timeout choices in minutes; 0 = always. */
internal val LID_TIMEOUTS = listOf(0 to "Always", 15 to "15m", 30 to "30m", 60 to "1h", 120 to "2h")
internal fun timeoutLabel(min: Int): String = if (min % 60 == 0) "${min / 60} h" else "$min min"

/** "0.4.0 · a1b2c3d" from the daemon's version; null when it sends nothing useful. */
internal fun versionText(v: dev.remotecontrol.model.DaemonVersion): String? =
    listOfNotNull(v.`package`.ifBlank { null }, v.commit?.ifBlank { null }).joinToString(" · ").ifEmpty { null }

/** The close-lid row's subtitle: the daemon's reason when it sends one, else the older yes/no wording. */
internal fun lidSubtitle(a: dev.remotecontrol.model.AwakeStatus?, wanted: Boolean): String = when {
    !wanted -> "Off — sleeps when the lid closes; runs only while it's open"
    a?.reason == "timed_out" -> "Paused · no phone for ${a.lidTimeoutMin?.let { timeoutLabel(it) } ?: "a while"}. Resumes when you connect."
    a?.reason == "protected" -> "On · stays reachable with the lid closed"
    a?.reason == "refused" -> "On, but not protected: ${a.detail ?: "this computer doesn't allow it — keep the lid open"}"
    a?.reason == "idle" -> "On · starting…"
    a?.holding != true -> a?.method?.let { "On · uses ${LID_METHOD[it] ?: it} while tasks run" } ?: "On"
    a.lidProtected -> "On · keeps running with the lid closed"
    else -> "On, but this computer doesn't allow it — keep the lid open"
}

private val LID_METHOD = mapOf("pmset" to "pmset", "systemd-inhibit" to "systemd-inhibit", "powercfg" to "powercfg")

/**
 * The Computer tab (board "App restructure + branding", screen 7): everything about the machine your sessions run on —
 * status and health, today's usage, containers, schedules, keeping it awake, installed tools and rc itself.
 * App preferences live in Settings, opened from the gear.
 */
@Composable
fun ComputerScreen(
    state: AppState,
    onNavigate: (Tab) -> Unit,
    onSettings: () -> Unit = {},
    onContainers: () -> Unit = {},
    onSchedules: () -> Unit = {},
    onPair: () -> Unit = {},
    onSwitchComputer: () -> Unit = {},
    /** Your name for this computer (kept on the phone); null = its own name. */
    nickname: String? = null,
    onLid: (Boolean) -> Unit = { on -> Store.launch("Couldn't change close-lid protection") { Store.setLidProtection(on) } },
    onLidTimeout: (Int) -> Unit = { m -> Store.launch("Couldn't change the lid time") { Store.setLidTimeout(m) } },
    /** The update sheet (tests swap it); [onUpdateClosed] runs after it closes. */
    updateSheet: @Composable (onDismiss: () -> Unit) -> Unit = { UpdateSheet(it) },
    onUpdateClosed: () -> Unit = { Store.clearFinishedUpdate() },
    /** "Next scheduled run" text for the Schedules row. */
    scheduleTimeZone: String? = null,
) {
    var updateOpen by remember { mutableStateOf(false) }
    val m = state.machine
    RcScreen(bottom = { BottomNav(Tab.Computer, onNavigate) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            TabHeader("Computer") { IconBtn(R.drawable.ic_gear, "Settings", onSettings, Modifier.testTag("open-settings")) }
            Spacer(Modifier.height(Rc.space.s))
            if (m == null) {
                Group {
                    GroupItem("Not connected", subtitle = homeSubline(null, state.conn), leading = { RcIcon(R.drawable.ic_laptop) }, trailing = { StatusDot(connDot(state.conn)) })
                    GroupItem("Pair a computer", divider = true, titleColor = Rc.accentHi, leading = { RcIcon(R.drawable.ic_qr, tint = Rc.accentHi) }, onClick = onPair)
                }
                return@Column
            }
            Group {
                GroupItem(
                    nickname ?: m.name, // Connected: facts this page doesn't show below. Otherwise: why not.
                    subtitle = listOfNotNull(OS_NAMES[m.os] ?: m.os, if (state.conn is Conn.Online) m.stats?.let { "on for ${uptime(it.uptimeS)}" } else homeSubline(m, state.conn)).joinToString(" · "),
                    subtitleLines = 2,
                    onClick = onSwitchComputer,
                    leading = { RcIcon(R.drawable.ic_laptop) },
                    trailing = { StatusDot(connDot(state.conn)); RowAction("Switch") },
                )
                val online = state.conn as? Conn.Online
                val overRelay = online != null && online.via != dev.remotecontrol.model.Route.Tunnel
                if (overRelay) GroupItem("Relay", subtitle = listOfNotNull("In use now", online?.latencyMs?.let { "$it ms" }).joinToString(" · "), divider = true, leading = { RcIcon(R.drawable.ic_signal) })
                m?.tunnel?.url?.let { url ->
                    val host = url.removePrefix("https://")
                    val lat = online?.latencyMs?.takeIf { !overRelay }
                    GroupItem("Cloudflare tunnel", subtitle = listOfNotNull(host, lat?.let { "$it ms" }, if (!m.tunnel.healthy) "not reachable" else null).joinToString(" · "),
                        subtitleMono = true, subtitleLines = 2, divider = true, leading = { RcIcon(R.drawable.ic_cloud) })
                }
            }
            m.stats?.let { st -> Spacer(Modifier.height(Rc.space.s)); ComputerHealth(st) }
            SectionTitle("Today")
            TodayUsage(state)
            val hasContainers = m.has(dev.remotecontrol.model.Feature.CONTAINERS)
            val hasSchedules = m.has(dev.remotecontrol.model.Feature.SCHEDULES)
            if (hasContainers || hasSchedules) {
                SectionTitle("Running on this computer")
                Group {
                // the one way into Containers: it belongs to this computer, and Home stays about sessions
                if (m?.has(dev.remotecontrol.model.Feature.CONTAINERS) == true)
                    GroupItem("Containers", subtitle = "Docker on this computer", divider = false, leading = { RcIcon(R.drawable.ic_box) },
                        trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 14.dp) }, modifier = Modifier.testTag("containers-entry"), onClick = onContainers)
                    if (hasSchedules)
                        GroupItem("Schedules", subtitle = nextRunText(m.nextRun, scheduleTimeZone)?.let { "Next run $it" } ?: "Run tasks on a timer or when something happens",
                            divider = hasContainers, leading = { RcIcon(R.drawable.ic_clock) },
                            trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 14.dp) }, modifier = Modifier.testTag("schedules-entry"), onClick = onSchedules)
                }
            }
            SectionTitle("Keep awake")
            Group {
                GroupItem("While tasks are running", subtitle = if (m?.awake?.holding == true) "Staying awake now" else "Sleeps normally when nothing is running")
                val wanted = m?.awake?.lidWanted ?: true
                GroupItem(
                    "Close-lid protection",
                    subtitle = lidSubtitle(m?.awake, wanted),
                    subtitleLines = 3,
                    divider = true,
                    modifier = Modifier.testTag("lid-switch"),
                    onClick = { onLid(!wanted) },
                    trailing = { RcSwitch(wanted, onLid) },
                )
                androidx.compose.animation.AnimatedVisibility(
                    wanted && m?.has(dev.remotecontrol.model.Feature.LID_TIMEOUT) == true,
                    enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.SLOW)) + androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.SLOW, easing = androidx.compose.animation.core.FastOutSlowInEasing)),
                    exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED)) + androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED, easing = androidx.compose.animation.core.FastOutSlowInEasing)),
                ) {
                    val cur = m?.awake?.lidTimeoutMin ?: 0
                    Column(Modifier.fillMaxWidth().drawBehind { drawLine(Rc.hair, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(size.width, 0f), 1.dp.toPx()) }
                        .padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV)) {
                        Text("Keep awake after you leave", style = RcType.label13)
                        Text("No phone connected and nothing running", style = RcType.small11_5, modifier = Modifier.padding(bottom = 8.dp))
                        dev.remotecontrol.ui.components.Segmented(LID_TIMEOUTS.map { it.second }, LID_TIMEOUTS.indexOfFirst { it.first == cur }.coerceAtLeast(0)) { onLidTimeout(LID_TIMEOUTS[it].first) }
                    }
                }
            }
            if (wantedLid(m) && m?.has(dev.remotecontrol.model.Feature.LID_TIMEOUT) == true && (m.awake.lidTimeoutMin ?: 0) > 0)
                Caption("After ${timeoutLabel(m.awake.lidTimeoutMin!!)} with no phone connected and nothing running, the laptop can sleep. Open the lid to reach it again.")
            SectionTitle("Installed")
            Group {
                val clis = m?.clis.orEmpty()
                if (clis.isEmpty()) GroupItem("Coding tools", subtitle = "Connect to your computer to check", leading = { RcIcon(R.drawable.ic_term) })
                clis.forEachIndexed { i, c ->
                    GroupItem(
                        c.name, divider = i > 0, leading = { RcIcon(R.drawable.ic_term) },
                        subtitle = when {
                            !c.installed -> "Not installed on your computer"
                            c.loggedIn == false -> if (c.id == "claude") "Not logged in — run claude auth login" else "Not logged in — run ${c.name} login"
                            else -> listOfNotNull(c.version, "logged in").joinToString(" · ")
                        },
                        trailing = { StatusDot(if (c.installed && c.loggedIn != false) SessionState.done else SessionState.needs_you) },
                    )
                }
            }
            val softwareVersion = m?.version?.let(::versionText)
            val canUpdate = m?.has(dev.remotecontrol.model.Feature.UPDATE) == true
            if (canUpdate || softwareVersion != null) {
                Spacer(Modifier.height(Rc.space.s))
                Group {
                    GroupItem("rc on this computer", subtitle = softwareVersion ?: "Version unknown", subtitleMono = softwareVersion != null,
                        leading = { RcIcon(R.drawable.ic_box) }, modifier = Modifier.testTag("rc-version"))
                    if (canUpdate) GroupItem("Check for updates", divider = true, titleColor = Rc.accentHi, leading = { RcIcon(R.drawable.ic_refresh, tint = Rc.accentHi) },
                        modifier = Modifier.testTag("check-updates"), onClick = { updateOpen = true })
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (updateOpen) updateSheet { updateOpen = false; onUpdateClosed() }
}

/** What the seven days in the chart add up to: "$28.90 in 7 days"; null without costs. */
internal fun weekText(usage: List<dev.remotecontrol.model.UsageDay>): String? {
    val days = usage.takeLast(dev.remotecontrol.constants.Constants.USAGE_DAYS)
    val sum = days.mapNotNull { it.costUsd }.takeIf { it.isNotEmpty() }?.sum() ?: return null
    return "$" + "%.2f".format(sum) + " in ${days.size} ${if (days.size == 1) "day" else "days"}"
}

/** Today's cost, tokens and sessions, over the last days as bars. On the Computer page, and on Home while there are no sessions to list. */
@Composable
internal fun TodayUsage(state: AppState) {
    val m = homeModel(state)
    Group(Modifier.testTag("computer-usage")) {
        Column(Modifier.padding(horizontal = Rc.itemPadH, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val big = when {
                    m.costToday != null -> "$" + "%.2f".format(m.costToday)
                    m.creditsToday != null -> "%.1f".format(m.creditsToday)
                    else -> "${m.promptsToday}"
                }
                Text(big, style = RcType.title22, maxLines = 1)
                // Two short lines instead of one long one, so nothing is cut off on a small phone.
                Column(Modifier.weight(1f)) {
                    val today = listOfNotNull(
                        if (m.costToday == null && m.creditsToday != null) "credits" else if (m.costToday == null) "prompts" else null,
                        m.tokensToday?.let { tokens(it) },
                        if (m.sessionCount > 0) "${m.sessionCount} ${if (m.sessionCount == 1) "session" else "sessions"}" else null,
                    ).joinToString(" · ")
                    if (today.isNotEmpty()) Text(today, style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    weekText(state.usage)?.let { Text(it, style = RcType.small11_5, maxLines = 1) }
                }
            }
            Spacer(Modifier.height(10.dp))
            UsageChart(m.bars, m.dayLabels, Modifier.fillMaxWidth())
        }
    }
}
