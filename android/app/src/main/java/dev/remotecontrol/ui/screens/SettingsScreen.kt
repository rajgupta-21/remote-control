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
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.homeSubline
import dev.remotecontrol.ui.theme.TextSize
import dev.remotecontrol.ui.theme.ThemePref

private val ASK_LABELS = listOf(AskBefore.everything to "Everything", AskBefore.risky to "Risky actions", AskBefore.nothing to "Nothing")
internal val OS_NAMES = mapOf("mac" to "macOS", "linux" to "Linux", "wsl" to "Windows (WSL)", "windows" to "Windows")
internal fun wantedLid(m: dev.remotecontrol.model.Machine?) = m?.awake?.lidWanted ?: true

/** First line (time · where) and the exception line of the newest crash report. */
internal fun crashSummary(report: String): String = report.lineSequence().take(2).joinToString(" — ").take(160)

@SuppressLint("BatteryLife")
private val VOICE_LANGS = listOf<Pair<String?, String>>(null to "System", "en-US" to "English (US)", "en-GB" to "English (UK)", "en-IN" to "English (India)", "hi-IN" to "Hindi", "es-ES" to "Spanish", "fr-FR" to "French", "de-DE" to "German")

@Composable
fun SettingsScreen(
    state: AppState,
    notify: NotifyPrefs,
    appearance: Appearance,
    askDefault: AskBefore,
    onPair: () -> Unit,
    /** Settings is pushed from the Computer tab's gear. */
    onBack: () -> Unit,
    onNotify: (NotifyPrefs) -> Unit,
    onAppearance: (Appearance) -> Unit,
    onAskDefault: (AskBefore) -> Unit,
    voice: dev.remotecontrol.voice.VoiceSettings = dev.remotecontrol.voice.VoiceSettings(),
    onVoice: (dev.remotecontrol.voice.VoiceSettings) -> Unit = {},
    computers: List<dev.remotecontrol.data.SavedComputer> = emptyList(),
    activeId: String? = null,
    onSwitch: (String) -> Unit = {},
    onForget: (String) -> Unit = {},
    /** Settings → Knowledge graph (shown when the computer has [dev.remotecontrol.model.Feature.KNOWLEDGE]). */
    onKnowledge: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var forgetting by remember { mutableStateOf<dev.remotecontrol.data.SavedComputer?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    var phones by remember { mutableStateOf(false) }
    val m = state.machine
    val pm = ctx.getSystemService(PowerManager::class.java)
    val exempt = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    RcScreen(header = { TopBar("Settings", onBack = onBack) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionTitle("Notify me when")
            Group {
                GroupItem("A session needs approval", trailing = { RcSwitch(notify.approval) { onNotify(notify.copy(approval = it)) } })
                GroupItem("A task finishes", divider = true, trailing = { RcSwitch(notify.done) { onNotify(notify.copy(done = it)) } })
                GroupItem("Something fails", divider = true, trailing = { RcSwitch(notify.fail) { onNotify(notify.copy(fail = it)) } })
                GroupItem("Preview errors", subtitle = "Something fails on a page you preview", subtitleLines = 2, divider = true, trailing = { RcSwitch(notify.previewErrors) { onNotify(notify.copy(previewErrors = it)) } })
                if (!exempt) GroupItem(
                    "Stay connected in the background", divider = true, titleColor = Rc.accentHi,
                    subtitle = "Notifications keep coming while your phone is idle", subtitleLines = 2,
                    onClick = { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) },
                )
            }
            SectionTitle("Look & feel")
            Group {
                GroupItem("Theme", trailing = { Value(appearance.theme.label()) }, onClick = { picker = "theme" })
                GroupItem("Text size", divider = true, trailing = { Value(appearance.textSize.label()) }, onClick = { picker = "text" })
                GroupItem("Code font size", divider = true, trailing = { Value(listOf("Small", "Default", "Large")[(appearance.codeSp - 10).coerceIn(0, 2)]) }, onClick = { picker = "code" })
                GroupItem("Haptics", divider = true, trailing = { RcSwitch(appearance.haptics) { onAppearance(appearance.copy(haptics = it)) } })
            }
            SectionTitle("Voice input")
            Group {
                GroupItem("Language", trailing = { Value(VOICE_LANGS.firstOrNull { it.first == voice.language }?.second ?: voice.language ?: "System") }, onClick = {
                    val i = VOICE_LANGS.indexOfFirst { it.first == voice.language }
                    onVoice(voice.copy(language = VOICE_LANGS[(i + 1).mod(VOICE_LANGS.size)].first))
                })
                GroupItem("On-device only", subtitle = "Nothing you say leaves the phone. Needs a downloaded language.", subtitleLines = 2, divider = true, trailing = { RcSwitch(voice.onDeviceOnly) { onVoice(voice.copy(onDeviceOnly = it)) } })
            }
            SectionTitle("Agent defaults")
            Group {
                GroupItem("Ask before", trailing = { Value(ASK_LABELS.first { it.first == askDefault }.second) }, onClick = { picker = "ask" })
            }
            if (m?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true) {
                Spacer(Modifier.height(Rc.space.s))
                val ks by dev.remotecontrol.knowledge.KnowledgeCache.settings.collectAsState()
                val on = ks?.takeIf { it.first == m.id }?.second?.enabled
                Group {
                    GroupItem(
                        "Knowledge graph", subtitle = when (on) { true -> "On · notes from chats, code and designs"; false -> "Off"; null -> "Notes from your chats, code and designs" },
                        leading = { RcIcon(R.drawable.ic_graph) }, trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint) },
                        modifier = Modifier.testTag("knowledge-settings"), onClick = onKnowledge,
                    )
                }
            }
            SectionTitle("Computers")
            Group {
                val dot = when (val c = state.conn) { is Conn.Online -> SessionState.done; is Conn.Rejected -> SessionState.error; is Conn.Unreachable -> if (c.addressGone) SessionState.error else SessionState.idle; else -> SessionState.idle }
                val current = computers.firstOrNull { it.pairing.id == activeId }
                if (activeId != null) GroupItem(current?.label ?: m?.name ?: "Your computer", subtitle = listOfNotNull(m?.os?.let { OS_NAMES[it] ?: it }, homeSubline(m, state.conn).takeIf { state.conn !is Conn.Online }).joinToString(" · ").ifEmpty { null },
                    leading = { RcIcon(R.drawable.ic_laptop) }, trailing = { StatusDot(dot) }, onLongClick = current?.let { c -> { forgetting = c } })
                computers.filter { it.pairing.id != activeId }.forEachIndexed { i, c ->
                    GroupItem(
                        c.label, subtitle = listOfNotNull(c.os?.let { OS_NAMES[it] ?: it }, dev.remotecontrol.data.Computers.lastUsed(c.lastUsedAt, System.currentTimeMillis())).joinToString(" · "),
                        divider = activeId != null || i > 0, leading = { RcIcon(R.drawable.ic_laptop) },
                        modifier = Modifier.testTag("computer-row-${c.pairing.id}"),
                        trailing = { TextButton({ onSwitch(c.pairing.id) }) { Text(if (activeId == null) "Connect" else "Switch", style = RcType.label13.copy(color = Rc.accentHi)) } },
                        onClick = { onSwitch(c.pairing.id) }, onLongClick = { forgetting = c },
                    )
                }
                GroupItem("Scan a new pairing code", divider = activeId != null || computers.isNotEmpty(), titleColor = Rc.accentHi, leading = { RcIcon(R.drawable.ic_qr, tint = Rc.accentHi) }, onClick = onPair)
            }
            if (m?.has(dev.remotecontrol.model.Feature.PHONES) == true && state.conn is Conn.Online) {
                Spacer(Modifier.height(Rc.space.s))
                Group {
                    GroupItem("Phones of ${computers.firstOrNull { it.pairing.id == activeId }?.label ?: m.name}", subtitle = "Who can use this computer", leading = { RcIcon(R.drawable.ic_phone) },
                        trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint) }, modifier = Modifier.testTag("phones"), onClick = { phones = true })
                }
            }
            Caption(if (computers.size > 1) "Long-press a computer to forget it. If one can't connect, run rc pair on it and scan again." else "The address changes when the computer restarts. If the app can't connect, run rc pair and scan again.")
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
    if (phones) PhonesSheet({ phones = false })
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

@Composable internal fun Value(text: String) = Text(text, style = RcType.small11_5)

@Composable internal fun Caption(text: String) =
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
