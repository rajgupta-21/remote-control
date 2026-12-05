package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AgentOptions
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Picker
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.agentOptions
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.Composer
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBox
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

enum class SessionTab { Chat, Agents, Changes, Files }

@Composable
fun SessionScreen(state: AppState, id: String, onBack: () -> Unit) {
    val s = state.sessions[id]
    if (s == null) {
        Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) { TopBar("Session", onBack = onBack); EmptyState("This session is no longer on your computer.") }
        return
    }
    val sum = s.summary
    var tab by remember { mutableStateOf(SessionTab.Chat) }
    var draft by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(AgentOptions(null, null)) }
    var picking by remember { mutableStateOf<Pair<String, Picker>?>(null) }
    var composerPrefill by remember { mutableIntStateOf(0) }
    val notifyAsk = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (android.os.Build.VERSION.SDK_INT >= 33) notifyAsk.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    LaunchedEffect(id, sum.state == SessionState.ended) { Store.launch { options = agentOptions(Store.agentInfo(id)) } }

    val working = sum.state == SessionState.working || sum.state == SessionState.needs_you || sum.state == SessionState.starting
    val canSend = !working && sum.state != SessionState.ended

    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding().imePadding()) {
        TopBar(sum.title, subtitle = sum.project + (sum.branch?.let { " on $it" } ?: ""), onBack = onBack) {
            Box {
                IconBox(R.drawable.ic_more, { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = Rc.raised) {
                    if (working) DropdownMenuItem({ Text("Stop", style = RcType.body13) }, { menu = false; Store.launch { Store.cancel(id) } })
                    if (sum.state != SessionState.ended) DropdownMenuItem({ Text("End session", style = RcType.body13.copy(color = Rc.coral)) }, { menu = false; Store.launch { Store.endSession(id) } })
                }
            }
        }
        Tabs(tab, s.agents.size, s.changes.count { it.fromSession }) { tab = it }
        Box(Modifier.weight(1f)) {
            when (tab) {
                SessionTab.Chat -> ChatTab(s)
                SessionTab.Agents -> AgentsTab(s)
                SessionTab.Changes -> ChangesTab(s, onAsk = { text -> draft = text; tab = SessionTab.Chat; composerPrefill++ })
                SessionTab.Files -> FilesTab(id)
            }
        }
        val pending = s.pending.firstOrNull()
        if (pending != null) {
            ApprovalDock(pending, onAnswer = { optionId -> Store.launch { Store.answer(id, pending.requestId, optionId) } })
        } else if (tab == SessionTab.Chat || tab == SessionTab.Changes) {
            Column(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp, bottom = 10.dp).navigationBarsPadding()) {
                if (draft.startsWith("/")) SlashMenu(s.commands, draft) { c -> draft = "/${c.name} " }
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    options.models?.let { p -> Chip(p.choices.firstOrNull { it.id == (sum.model ?: p.current) }?.name ?: "Model", dropdown = true) { picking = "model" to p } }
                    options.agents?.let { p -> Chip(p.choices.firstOrNull { it.id == (sum.agent ?: p.current) }?.name ?: "Agent", dropdown = true) { picking = "agent" to p } }
                    Spacer(Modifier.weight(1f))
                    if (working) Row(Modifier.clickable { Store.launch { Store.cancel(id) } }.padding(4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RcIcon(R.drawable.ic_stop, size = 13.dp); Text("Stop", style = RcType.tiny11)
                    }
                }
                Composer(
                    value = draft, onValueChange = { draft = it },
                    placeholder = when { sum.state == SessionState.ended -> "This session has ended"; working -> "kiro is working…"; else -> "Reply, or type / for commands" },
                    sendEnabled = canSend && draft.isNotBlank(),
                    onSend = { val t = draft; draft = ""; Store.launch { Store.prompt(id, t) } },
                )
            }
        }
    }
    picking?.let { (what, p) ->
        RcSheet({ picking = null }) {
            Text(if (what == "model") "Model" else "Agent", style = RcType.sheet16, modifier = Modifier.padding(bottom = 10.dp))
            p.choices.forEachIndexed { i, c ->
                GroupItem(c.name, divider = i > 0, titleColor = if (c.id == p.current) Rc.accentHi else Rc.text, onClick = {
                    picking = null
                    Store.launch { if (what == "model") Store.setModel(id, c.id) else Store.setAgent(id, c.id) }
                })
            }
        }
    }
}

@Composable
private fun Tabs(selected: SessionTab, agents: Int, changes: Int, onSelect: (SessionTab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().drawBehind { drawLine(Rc.hair, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }.padding(horizontal = Rc.gutter),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        SessionTab.entries.forEach { t ->
            val on = t == selected
            val count = when (t) { SessionTab.Agents -> agents; SessionTab.Changes -> changes; else -> 0 }
            Row(
                Modifier.clickable { onSelect(t) }
                    .drawBehind { if (on) drawLine(Rc.accent, Offset(0f, size.height - 1.dp.toPx()), Offset(size.width, size.height - 1.dp.toPx()), 2.dp.toPx()) }
                    .padding(top = 10.dp, bottom = 9.dp),
            ) {
                Text(t.name, style = RcType.body12_5.copy(color = if (on) Rc.text else Rc.faint))
                if (count > 0) Text(" $count", style = RcType.tiny11.copy(color = Rc.soft))
            }
        }
    }
}
