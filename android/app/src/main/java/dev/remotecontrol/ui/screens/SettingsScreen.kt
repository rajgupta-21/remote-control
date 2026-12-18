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
import dev.remotecontrol.ui.components.ScreenTitle
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import dev.remotecontrol.data.Appearance
import androidx.compose.foundation.layout.padding
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.homeSubline
import dev.remotecontrol.ui.theme.TextSize
import dev.remotecontrol.ui.theme.ThemePref

private val ASK_LABELS = listOf(AskBefore.everything to "Everything", AskBefore.risky to "Risky actions", AskBefore.nothing to "Nothing")
private val OS_NAMES = mapOf("mac" to "macOS", "linux" to "Linux", "wsl" to "Windows (WSL)", "windows" to "Windows")
private fun wantedLid(m: dev.remotecontrol.model.Machine?) = m?.awake?.lidWanted ?: true

/** Lid-timeout choices in minutes; 0 = always. */
internal val LID_TIMEOUTS = listOf(0 to "Always", 15 to "15m", 30 to "30m", 60 to "1h", 120 to "2h")
internal fun timeoutLabel(min: Int): String = if (min % 60 == 0) "${min / 60} h" else "$min min"

/** "0.4.0 · a1b2c3d" from the daemon's version; null when it sends nothing useful. */
internal fun versionText(v: dev.remotecontrol.model.DaemonVersion): String? =
    listOfNotNull(v.`package`.ifBlank { null }, v.commit?.ifBlank { null }).joinToString(" · ").ifEmpty { null }

/** First line (time · where) and the exception line of the newest crash report. */
internal fun crashSummary(report: String): String = report.lineSequence().take(2).joinToString(" — ").take(160)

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

@SuppressLint("BatteryLife")
private val VOICE_LANGS = listOf<Pair<String?, String>>(null to "System", "en-US" to "English (US)", "en-GB" to "English (UK)", "en-IN" to "English (India)", "hi-IN" to "Hindi", "es-ES" to "Spanish", "fr-FR" to "French", "de-DE" to "German")

@Composable
fun SettingsScreen(
    state: AppState,
    notify: NotifyPrefs,
    appearance: Appearance,
    askDefault: AskBefore,
    onPair: () -> Unit,
    onNavigate: (Tab) -> Unit,
    onNotify: (NotifyPrefs) -> Unit,
    onAppearance: (Appearance) -> Unit,
    onAskDefault: (AskBefore) -> Unit,
    voice: dev.remotecontrol.voice.VoiceSettings = dev.remotecontrol.voice.VoiceSettings(),
    onVoice: (dev.remotecontrol.voice.VoiceSettings) -> Unit = {},
    onLid: (Boolean) -> Unit = { on -> Store.launch { Store.setLidProtection(on) } },
    computers: List<dev.remotecontrol.data.SavedComputer> = emptyList(),
    activeId: String? = null,
    onSwitch: (String) -> Unit = {},
    onForget: (String) -> Unit = {},
    onLidTimeout: (Int) -> Unit = { m -> Store.launch { Store.setLidTimeout(m) } },
    /** The update sheet (tests swap it); [onUpdateClosed] runs after it closes. */
    updateSheet: @Composable (onDismiss: () -> Unit) -> Unit = { UpdateSheet(it) },
    onUpdateClosed: () -> Unit = { Store.clearFinishedUpdate() },
    /** Settings → Knowledge graph (shown when the computer has [dev.remotecontrol.model.Feature.KNOWLEDGE]). */
    onKnowledge: () -> Unit = {},
    /** Settings → Computer → Containers (shown when the computer has [dev.remotecontrol.model.Feature.CONTAINERS]). */
    onContainers: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var forgetting by remember { mutableStateOf<dev.remotecontrol.data.SavedComputer?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    var updateOpen by remember { mutableStateOf(false) }
    val m = state.machine
    val pm = ctx.getSystemService(PowerManager::class.java)
    val exempt = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    RcScreen(bottom = { BottomNav(Tab.Settings, onNavigate, knowledge = state.machine?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ScreenTitle("Settings")
            SectionTitle("Computer")
            Group {
                val dot = when (val c = state.conn) { is Conn.Online -> SessionState.done; is Conn.Rejected -> SessionState.error; is Conn.Unreachable -> if (c.addressGone) SessionState.error else SessionState.idle; else -> SessionState.idle }
                val current = computers.firstOrNull { it.pairing.id == activeId }
                if (activeId != null) GroupItem(m?.name ?: current?.pairing?.name ?: "Your computer", subtitle = listOfNotNull(m?.os?.let { OS_NAMES[it] ?: it }, homeSubline(m, state.conn).takeIf { state.conn !is Conn.Online }).joinToString(" · ").ifEmpty { null },
                    leading = { RcIcon(R.drawable.ic_laptop) }, trailing = { StatusDot(dot) }, onLongClick = current?.let { c -> { forgetting = c } })
                m?.tunnel?.url?.let { url ->
                    val host = url.removePrefix("https://")
                    val lat = (state.conn as? Conn.Online)?.latencyMs
                    GroupItem("Cloudflare tunnel", subtitle = listOfNotNull(host, lat?.let { "$it ms" }, if (!m.tunnel.healthy) "not reachable" else null).joinToString(" · "),
                        subtitleMono = true, divider = true, leading = { RcIcon(R.drawable.ic_cloud) })
                }
                // the one way into Containers: it belongs to this computer, and Home stays about sessions
                if (m?.has(dev.remotecontrol.model.Feature.CONTAINERS) == true)
                    GroupItem("Containers", subtitle = "Docker on this computer", divider = true, leading = { RcIcon(R.drawable.ic_box) },
                        trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 14.dp) }, modifier = Modifier.testTag("containers-entry"), onClick = onContainers)
                computers.filter { it.pairing.id != activeId }.forEachIndexed { i, c ->
                    GroupItem(
                        c.pairing.name, subtitle = listOfNotNull(c.os?.let { OS_NAMES[it] ?: it }, dev.remotecontrol.data.Computers.lastUsed(c.lastUsedAt, System.currentTimeMillis())).joinToString(" · "),
                        divider = activeId != null || i > 0, leading = { RcIcon(R.drawable.ic_laptop) },
                        modifier = Modifier.testTag("computer-row-${c.pairing.id}"),
                        trailing = { TextButton({ onSwitch(c.pairing.id) }) { Text(if (activeId == null) "Connect" else "Switch", style = RcType.label13.copy(color = Rc.accentHi)) } },
                        onClick = { onSwitch(c.pairing.id) }, onLongClick = { forgetting = c },
                    )
                }
                GroupItem("Scan a new pairing code", divider = activeId != null || computers.isNotEmpty(), titleColor = Rc.accentHi, leading = { RcIcon(R.drawable.ic_qr, tint = Rc.accentHi) }, onClick = onPair)
            }
            Caption(if (computers.size > 1) "Long-press a computer to forget it. If one can't connect, run rc pair on it and scan again." else "The address changes when the computer restarts. If the app can't connect, run rc pair and scan again.")
            val softwareVersion = m?.version?.let(::versionText)
            val canUpdate = m?.has(dev.remotecontrol.model.Feature.UPDATE) == true
            if (canUpdate || softwareVersion != null) {
                SectionTitle("Computer software")
                Group {
                    GroupItem("rc on this computer", subtitle = softwareVersion ?: "Version unknown", subtitleMono = softwareVersion != null,
                        leading = { RcIcon(R.drawable.ic_box) }, modifier = Modifier.testTag("rc-version"))
                    if (canUpdate) GroupItem("Check for updates", divider = true, titleColor = Rc.accentHi, leading = { RcIcon(R.drawable.ic_refresh, tint = Rc.accentHi) },
                        modifier = Modifier.testTag("check-updates"), onClick = { updateOpen = true })
                }
            }
            if (m?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true) {
                SectionTitle("Knowledge")
                val ks by dev.remotecontrol.knowledge.KnowledgeCache.settings.collectAsState()
                val on = ks?.takeIf { it.first == m.id }?.second?.enabled
                Group {
                    GroupItem(
                        "Knowledge graph", subtitle = when (on) { true -> "On · linked notes from your chats, code and designs"; false -> "Off"; null -> "Linked notes from your chats, code and designs" },
                        leading = { RcIcon(R.drawable.ic_graph) }, trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint) },
                        modifier = Modifier.testTag("knowledge-settings"), onClick = onKnowledge,
                    )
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
            SectionTitle("Notify me when")
            Group {
                GroupItem("A session needs approval", trailing = { RcSwitch(notify.approval) { onNotify(notify.copy(approval = it)) } })
                GroupItem("A task finishes", divider = true, trailing = { RcSwitch(notify.done) { onNotify(notify.copy(done = it)) } })
                GroupItem("Something fails", divider = true, trailing = { RcSwitch(notify.fail) { onNotify(notify.copy(fail = it)) } })
                GroupItem("Preview errors", subtitle = "A previewed page's request fails (5xx)", divider = true, trailing = { RcSwitch(notify.previewErrors) { onNotify(notify.copy(previewErrors = it)) } })
                if (!exempt) GroupItem(
                    "Keep notifications working when your phone is idle", divider = true, titleColor = Rc.accentHi,
                    subtitle = "Lets the app stay connected while tasks run",
                    onClick = { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) },
                )
            }
            SectionTitle("Appearance")
            Group {
                GroupItem("Theme", trailing = { Value(appearance.theme.label()) }, onClick = { picker = "theme" })
                GroupItem("Text size", divider = true, trailing = { Value(appearance.textSize.label()) }, onClick = { picker = "text" })
                GroupItem("Code font size", divider = true, trailing = { Value(listOf("Small", "Default", "Large")[(appearance.codeSp - 10).coerceIn(0, 2)]) }, onClick = { picker = "code" })
                GroupItem("Haptics", divider = true, trailing = { RcSwitch(appearance.haptics) { onAppearance(appearance.copy(haptics = it)) } })
            }
            SectionTitle("Coding tools")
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
            SectionTitle("Voice")
            Group {
                GroupItem("Language", trailing = { Value(VOICE_LANGS.firstOrNull { it.first == voice.language }?.second ?: voice.language ?: "System") }, onClick = {
                    val i = VOICE_LANGS.indexOfFirst { it.first == voice.language }
                    onVoice(voice.copy(language = VOICE_LANGS[(i + 1).mod(VOICE_LANGS.size)].first))
                })
                GroupItem("On-device only", subtitle = "Nothing you say leaves the phone (needs a downloaded language)", divider = true, trailing = { RcSwitch(voice.onDeviceOnly) { onVoice(voice.copy(onDeviceOnly = it)) } })
            }
            SectionTitle("Defaults")
            Group {
                GroupItem("Ask before", trailing = { Value(ASK_LABELS.first { it.first == askDefault }.second) }, onClick = { picker = "ask" })
            }
            SectionTitle("About")
            Group {
                GroupItem("rc", trailing = { Value(version) })
                val crash by dev.remotecontrol.data.CrashLog.latest.collectAsState()
                val clip = androidx.compose.ui.platform.LocalClipboardManager.current
                crash?.let { c ->
                    GroupItem(
                        "Last crash report", subtitle = crashSummary(c) + " · tap to copy", subtitleLines = 3, divider = true,
                        onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(c)); Store.errors.value = "Crash report copied" },
                        trailing = { TextButton({ dev.remotecontrol.data.CrashLog.clear() }) { Text("Clear", style = RcType.label13) } },
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    when (picker) {
        "theme" -> Choices("Theme", ThemePref.entries.map { it.label() }, ThemePref.entries.indexOf(appearance.theme), { picker = null }) { onAppearance(appearance.copy(theme = ThemePref.entries[it])) }
        "text" -> Choices("Text size", TextSize.entries.map { it.label() }, TextSize.entries.indexOf(appearance.textSize), { picker = null }) { onAppearance(appearance.copy(textSize = TextSize.entries[it])) }
        "code" -> Choices("Code font size", listOf("Small", "Default", "Large"), appearance.codeSp - 10, { picker = null }) { onAppearance(appearance.copy(codeSp = 10 + it)) }
        "ask" -> Choices("Ask before", ASK_LABELS.map { it.second }, ASK_LABELS.indexOfFirst { it.first == askDefault }, { picker = null }) { onAskDefault(ASK_LABELS[it].first) }
    }
    if (updateOpen) updateSheet { updateOpen = false; onUpdateClosed() }
    forgetting?.let { c ->
        AlertDialog(
            onDismissRequest = { forgetting = null }, containerColor = Rc.raised,
            title = { Text("Forget ${c.pairing.name}?", style = RcType.sheet16) },
            text = { Text("You'll need to scan its pairing code again to use it from this phone.", style = RcType.body12_5.copy(color = Rc.soft)) },
            confirmButton = { TextButton({ forgetting = null; onForget(c.pairing.id) }) { Text("Forget", style = RcType.label13.copy(color = Rc.coral)) } },
            dismissButton = { TextButton({ forgetting = null }) { Text("Cancel", style = RcType.label13) } },
        )
    }
}

private fun ThemePref.label() = when (this) { ThemePref.graphite -> "Graphite"; ThemePref.paper -> "Paper"; ThemePref.system -> "System" }
private fun TextSize.label() = when (this) { TextSize.small -> "Small"; TextSize.default -> "Default"; TextSize.large -> "Large" }

@Composable private fun Value(text: String) = Text(text, style = RcType.small11_5)

@Composable private fun Caption(text: String) =
    Text(text, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(horizontal = Rc.gutter + 4.dp).padding(top = 8.dp))

@Composable
private fun Choices(title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    RcSheet(onDismiss = onDismiss, title = title) {
        Group(Modifier.padding(horizontal = 0.dp)) {
            options.forEachIndexed { i, o ->
                GroupItem(o, divider = i > 0, titleColor = if (i == selected) Rc.accentHi else Rc.text,
                    trailing = { if (i == selected) RcIcon(R.drawable.ic_check, tint = Rc.accentHi) },
                    onClick = { onPick(i); onDismiss() })
            }
        }
    }
}
