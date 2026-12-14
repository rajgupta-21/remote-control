package dev.remotecontrol.ui.screens.containers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.remotecontrol.model.ScriptsReply
import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.screens.session.term.TermSource
import dev.remotecontrol.ui.screens.session.term.TerminalTab

/** A terminal the daemon opened outside any session (container shell, database client, starting Docker), full screen. */
@Composable
fun TerminalScreen(termId: String, onBack: () -> Unit) {
    val t = Store.terminals.get(termId)
    val source = remember { PinnedTerm() }
    RcScreen(header = { TopBar(t?.info?.title ?: "Terminal", subtitle = "On this computer", onBack = onBack) }) {
        TerminalTab(sessionId = "", onAsk = {}, source = source, pinned = termId)
    }
}

/** Input and kill go to the computer; it has no scripts and never opens another shell. */
private class PinnedTerm : TermSource {
    override val terminals get() = Store.terminals
    override suspend fun scripts() = ScriptsReply()
    override suspend fun open(cmd: String?): TermInfo = error("not available here")
    override suspend fun input(termId: String, data: String) = Store.termInput(termId, data)
    override suspend fun kill(termId: String) = Store.termKill(termId)
}
