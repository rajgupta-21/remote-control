package dev.remotecontrol.ui.screens.session

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.collectAsState
import dev.remotecontrol.R
import dev.remotecontrol.model.AgentOptions
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.OutAttachment
import dev.remotecontrol.model.Picker
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.model.agentOptions
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.screens.EndSessionSheet
import dev.remotecontrol.ui.components.AttachmentPreview
import dev.remotecontrol.ui.components.ChatComposer
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.ContextRing
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.ScrollTabs
import dev.remotecontrol.ui.components.TabSpec
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

private val KNOWN_TOOLS = mapOf("claude" to "Claude Code", "kiro" to "kiro-cli")

/** "storefront · feat/checkout · Claude Code" */
fun sessionSubtitle(s: SessionSummary, clis: List<CliInfo>): String {
    val tool = clis.firstOrNull { it.id == s.cli }?.name ?: KNOWN_TOOLS[s.cli] ?: s.cli
    return listOfNotNull(s.project, s.branch, tool).joinToString(" · ")
}

/** The session's tab strip: Chat · Changes · Files. Sub-agents open from the chat; Preview, Terminal and the repository from the header. */
fun sessionTabs(u: SessionUi): List<TabSpec> = listOf(
    TabSpec("chat", "Chat"),
    TabSpec("changes", "Changes", count = u.changes.count { it.fromSession }),
    TabSpec("files", "Files"),
)

/** Tools that open full-screen on top of a tab and close back to it. */
enum class SessionTool(val title: String) { Preview("Preview"), Terminal("Terminal"), Repository("Repository"), Browser("Browser") }

/**
 * Where an older tab key lands now (saved `lastTab`, palette "Open …", Home's preview row): the tab to show and the
 * tool to open over it. Unknown keys fall back to the chat.
 */
fun routeTab(key: String): Pair<String, SessionTool?> = when (key) {
    "chat", "changes", "files" -> key to null
    "preview" -> "chat" to SessionTool.Preview
    "terminal" -> "chat" to SessionTool.Terminal
    "browser" -> "chat" to SessionTool.Browser
    "git" -> "changes" to SessionTool.Repository
    else -> "chat" to null
}

/** Short name of the agent for copy like "Tell Claude what to do instead". */
fun agentName(cli: String): String = when (cli) { "claude" -> "Claude"; "kiro" -> "kiro"; else -> "the agent" }

@Composable
fun SessionScreen(
    state: AppState, id: String, onBack: () -> Unit, onSearch: (String) -> Unit = {}, onSwitch: (String) -> Unit = {},
    knowledge: dev.remotecontrol.knowledge.KnowledgeSource = dev.remotecontrol.knowledge.StoreKnowledge,
) {
    androidx.compose.runtime.LaunchedEffect(id) { Store.touchRecent(id) }
    val s = state.sessions[id]
    if (s == null) {
        RcScreen(header = { TopBar("Session", onBack = onBack) }) {
            dev.remotecontrol.ui.components.ErrorState(
                "Session not found",
                "This session is no longer on your computer — it ended, or the computer restarted. Past sessions can be resumed from Sessions → All.",
                icon = dev.remotecontrol.R.drawable.ic_history,
                primary = dev.remotecontrol.ui.components.ErrorAction("Back to sessions", onBack),
            )
        }
        return
    }
    val sum = s.summary
    // A usage limit moved this task to another CLI while the chat was open: follow it there.
    val lastFailover = s.timeline.lastOrNull { it is Item.Failover } as? Item.Failover
    val failoverAtOpen = remember(id) { lastFailover?.id }
    LaunchedEffect(lastFailover?.id) {
        if (lastFailover != null && lastFailover.id != failoverAtOpen && s.caughtUp && state.sessions.containsKey(lastFailover.sessionId)) onSwitch(lastFailover.sessionId)
    }
    val contextMeter = state.machine?.has(dev.remotecontrol.model.Feature.CONTEXT_METER) == true
    val opening = remember(id) { routeTab(Store.lastTab[id] ?: "chat") }
    var tab by rememberSaveable(id) { mutableStateOf(opening.first) }
    var tool by rememberSaveable(id) { mutableStateOf(opening.second) }
    /** Preview is turned on its side. */
    var turned by rememberSaveable(id) { mutableStateOf(false) }
    /** The browser's card asked to take over at once. */
    var takeOver by remember { mutableStateOf(false) }
    androidx.compose.runtime.SideEffect { Store.lastTab[id] = tab }
    var switching by remember { mutableStateOf(false) }
    if (switching) dev.remotecontrol.ui.screens.SessionSwitcherSheet(id, onPick = { switching = false; onSwitch(it) }, onDismiss = { switching = false })
    var draft by rememberSaveable { mutableStateOf("") }
    var diffAt by rememberSaveable { mutableStateOf<String?>(null) }
    var fileAt by rememberSaveable { mutableStateOf<String?>(null) }
    var fileLine by rememberSaveable { mutableStateOf<Int?>(null) }
    /** A bare file name from the chat that matched several files: pick one. */
    var pathChoices by remember { mutableStateOf<Pair<dev.remotecontrol.md.ChatPath, List<String>>?>(null) }
    val pathScope = androidx.compose.runtime.rememberCoroutineScope()
    val openPath: (dev.remotecontrol.md.ChatPath) -> Unit = { p ->
        if (!p.bare) { fileAt = p.path; fileLine = p.line }
        else pathScope.launch {
            val hits = runCatching { dev.remotecontrol.md.sameName(p.path, Store.searchFiles(id, p.path)) }.getOrElse { emptyList() }
            when (hits.size) {
                0 -> Store.errors.value = "Couldn't find ${p.path} in this project."
                1 -> { fileAt = hits[0]; fileLine = p.line }
                else -> pathChoices = p to hits.take(10)
            }
        }
    }
    var commitAt by rememberSaveable { mutableStateOf<String?>(null) }
    var agentAt by rememberSaveable { mutableStateOf<String?>(null) }
    val chatList = androidx.compose.foundation.lazy.rememberLazyListState() // kept here so the chat keeps its place while an agent is open
    val outgoing = remember(id) { Store.outgoing(id) }
    var attaching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var endChoice by remember { mutableStateOf(false) }
    // "Add to graph" (feature `knowledge`): only when the computer has it and it is turned on.
    val machineId = state.machine?.id
    val hasKnowledge = state.machine?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true
    val knowledgeSettings by dev.remotecontrol.knowledge.KnowledgeCache.settings.collectAsState()
    LaunchedEffect(machineId, hasKnowledge) {
        if (hasKnowledge && machineId != null) try { dev.remotecontrol.knowledge.KnowledgeCache.put(machineId, knowledge.settings()) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { /* keep what we knew */ }
    }
    val canAddToGraph = hasKnowledge && knowledgeSettings?.takeIf { it.first == machineId }?.second?.enabled == true
    var addingToGraph by remember { mutableStateOf(false) }
    sum.worktree?.let { w -> if (endChoice) EndSessionSheet(w, onPick = { pick -> endChoice = false; Store.launch("Couldn't end the session") { Store.endSession(id, pick) } }, onDismiss = { endChoice = false }) }
    var options by remember { mutableStateOf(AgentOptions(null, null)) }
    var picking by remember { mutableStateOf<Pair<String, Picker>?>(null) }
    val notifyAsk = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (android.os.Build.VERSION.SDK_INT >= 33) notifyAsk.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    LaunchedEffect(id, sum.state == SessionState.ended) { Store.launch("Couldn't load the agent's options") { options = agentOptions(Store.agentInfo(id)) } }

    val working = sum.state == SessionState.working || sum.state == SessionState.needs_you || sum.state == SessionState.starting
    val ended = sum.state == SessionState.ended
    val canSend = !ended && (draft.isNotBlank() || outgoing.isNotEmpty())
    val send: () -> Unit = {
        val t = draft
        val atts = outgoing.toList()
        draft = ""
        outgoing.clear()
        Store.launch("Couldn't send your message") {
            try { Store.prompt(id, t, atts.map { it.second }) } catch (e: Exception) {
                // Not sent: put it back in the box, unless something new was typed meanwhile.
                if (draft.isBlank() && outgoing.isEmpty()) { draft = t; outgoing.addAll(atts) }
                throw e
            }
        }
        Unit
    }
    LaunchedEffect(id) {
        Store.paletteRequest.collect { a ->
            when (a) {
                is dev.remotecontrol.ui.palette.PaletteAction.OpenTab -> if (a.sessionId == id) { diffAt = null; fileAt = null; commitAt = null; agentAt = null; routeTab(a.tab).let { (t, tl) -> tab = t; tool = tl }; Store.paletteRequest.value = null }
                is dev.remotecontrol.ui.palette.PaletteAction.OpenFile -> if (a.sessionId == id) { fileAt = a.path; fileLine = null; Store.paletteRequest.value = null }
                else -> Unit
            }
        }
    }
    val toChat: (String) -> Unit = { text -> draft = text; diffAt = null; fileAt = null; tool = null; tab = "chat" }
    val mention: (String) -> Unit = { ref -> draft = (draft.trimEnd() + " @" + ref + " ").trimStart(); fileAt = null; tab = "chat" }
    val dock: (@Composable () -> Unit)? = when {
        s.pending.isNotEmpty() -> ({
            ApprovalDock(s.pending, sum.project, agentName(sum.cli),
                onAnswer = { rid, opt -> Store.launch("Couldn't send your answer") { Store.answer(id, rid, opt) } },
                onReplyInstead = { rid, reject, text -> Store.launch("Couldn't send your answer") { Store.answer(id, rid, reject); if (text.isNotBlank()) Store.prompt(id, text) } })
        })
        s.questions.isNotEmpty() -> ({
            val q = s.questions.first()
            androidx.compose.runtime.key(q.requestId) { QuestionCard(q, agentName(sum.cli)) { v -> Store.launch("Couldn't send your answer") { Store.answerQuestion(id, q.requestId, v) } } }
        })
        else -> null
    }
    // A plain-text question at the end of a finished turn: the composer invites the answer.
    val asksInProse = !working && !ended && (s.timeline.lastOrNull() as? Item.AgentText)?.takeIf { !it.thought }?.let { trailingQuestion(it.text) } != null
    diffAt?.let { path ->
        androidx.activity.compose.BackHandler { diffAt = null }
        DiffScreen(id, if (s.changes.any { it.path == path }) s.changes else listOf(dev.remotecontrol.model.ChangeFile(path, "M")), path, onClose = { diffAt = null }, onAsk = toChat, dock = dock)
        return
    }
    agentAt?.let { agent ->
        androidx.activity.compose.BackHandler { agentAt = null } // Back returns to the chat, where the agent was started
        AgentScreen(s, agent, onClose = { agentAt = null }, dock = dock)
        return
    }
    commitAt?.let { sha ->
        androidx.activity.compose.BackHandler { commitAt = null }
        dev.remotecontrol.ui.screens.session.git.CommitScreen(id, sha, onClose = { commitAt = null }, onAsk = { commitAt = null; toChat(it) }, dock = dock)
        return
    }
    fileAt?.let { path ->
        androidx.activity.compose.BackHandler { fileAt = null }
        FileViewScreen(id, path, fileLine, onClose = { fileAt = null }, onAsk = toChat, onAttach = mention, dock = dock)
        return
    }
    if (tool == SessionTool.Browser) {
        dev.remotecontrol.ui.screens.session.browser.BrowserScreen(id, s.browser, (s.timeline.lastOrNull { it is Item.Browser } as? Item.Browser)?.view, agentName(sum.cli),
            online = state.conn is dev.remotecontrol.model.Conn.Online, onBack = { tool = null }, takeOver = takeOver, dock = dock)
        return
    }
    // Preview, Terminal and the full repository: full screen over the tab they were opened from; Back returns to it.
    tool?.let { t ->
        androidx.activity.compose.BackHandler { if (turned) turned = false else tool = null }
        val wide = dev.remotecontrol.ui.components.landscapeMode(turned && t == SessionTool.Preview) && t == SessionTool.Preview
        RcScreen(header = { if (!wide) TopBar(t.title, subtitle = sum.title, onBack = { tool = null }) }, bottom = { dock?.invoke() }) {
            Box(Modifier.fillMaxSize().testTag("tool-${t.name.lowercase()}")) {
                when (t) {
                    SessionTool.Browser -> Unit // its own page, above
                    SessionTool.Preview -> dev.remotecontrol.ui.screens.session.preview.PreviewTab(id, agentName(sum.cli), state.machine?.devServers.orEmpty(), onAsk = toChat,
                        onScreenshot = { pv, att -> outgoing += pv to att; tool = null; tab = "chat" },
                        boardCwd = sum.cwd.takeIf { state.machine?.has(dev.remotecontrol.model.Feature.BOARDS) == true },
                        wide = wide, turned = turned, onTurn = { turned = it })
                    SessionTool.Terminal -> dev.remotecontrol.ui.screens.session.term.TerminalTab(id, onAsk = toChat, onOpenFile = { p, n -> fileAt = p; fileLine = n })
                    SessionTool.Repository -> {
                        val uri = androidx.compose.ui.platform.LocalUriHandler.current
                        dev.remotecontrol.ui.screens.session.git.GitTab(id, agentName(sum.cli), onOpenDiff = { diffAt = it }, onAsk = toChat, onOpenCommit = { commitAt = it }, onOpenUrl = { runCatching { uri.openUri(it) } })
                    }
                }
            }
        }
        return
    }

    RcScreen(
        maxBottomFraction = if (s.pending.isNotEmpty() || s.questions.isNotEmpty()) APPROVAL_BOTTOM_FRACTION else 0.45f,
        header = {
            Column {
                TopBar(sum.title, subtitle = sessionSubtitle(sum, state.machine?.clis.orEmpty()), onBack = onBack, onTitleClick = { switching = true }) {
                    if (contextMeter) s.context?.let { c -> ContextMeter(c.fraction) }
                    if (canAddToGraph) IconBtn(R.drawable.ic_graph, "Add chat to knowledge graph", { addingToGraph = true },
                        Modifier.testTag("add-to-graph"), tint = if (addingToGraph) Rc.accent else Rc.soft)
                    IconBtn(R.drawable.ic_search, "Search", { onSearch(id) })
                    Box {
                        IconBtn(R.drawable.ic_more, "More", { menu = true })
                        DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                            DropdownMenuItem({ Text("Switch session", style = RcType.body13) }, { menu = false; switching = true })
                            if (working) DropdownMenuItem({ Text("Stop", style = RcType.body13) }, { menu = false; Store.launch("Couldn't stop the agent") { Store.cancel(id) } })
                            if (!ended) DropdownMenuItem({ Text("End session", style = RcType.body13.copy(color = Rc.coral)) }, { menu = false; if (sum.worktree == null) Store.launch("Couldn't end the session") { Store.endSession(id) } else endChoice = true })
                        }
                    }
                }
                // Beside the tabs there is room for these two; next to the title they cut it down to a few letters.
                ScrollTabs(sessionTabs(s), tab, trailing = {
                    if (s.browser != null) IconBtn(R.drawable.ic_eye, "Watch the browser live", { takeOver = false; tool = SessionTool.Browser }, Modifier.testTag("open-browser"), tint = if (s.browser.ask != null && s.browser.control != "you") Rc.amber else Rc.accentHi)
                    IconBtn(R.drawable.ic_globe, "Preview", { tool = SessionTool.Preview }, Modifier.testTag("open-preview"))
                    IconBtn(R.drawable.ic_term, "Terminal", { tool = SessionTool.Terminal }, Modifier.testTag("open-terminal"))
                }, onSelect = { tab = it })
            }
        },
        bottom = {
          when {
            dock != null -> dock()
            tab == "chat" || tab == "changes" ->
                ChatComposer(
                    value = draft, onValueChange = { draft = it },
                    placeholder = when { ended -> "This session has ended"; working -> "Queue a follow-up…"; asksInProse -> "Answer…"; else -> "Reply, @ a file, / for commands" },
                    sendEnabled = canSend, onSend = send,
                    attachments = outgoing.map { it.first }, onRemoveAttachment = { outgoing.removeAt(it) }, onAttach = { attaching = true },
                    above = { if (draft.startsWith("/")) SlashMenu(s.commands, draft) { c -> draft = "/${c.name} " } },
                    chips = {
                        options.models?.let { p -> Chip(p.choices.firstOrNull { it.id == (sum.model ?: p.current) }?.name ?: "Model", icon = R.drawable.ic_spark, dropdown = true) { picking = "model" to p } }
                        options.agents?.let { p -> Chip(p.choices.firstOrNull { it.id == (sum.agent ?: p.current) }?.name ?: "Mode", icon = R.drawable.ic_lock, dropdown = true) { picking = "agent" to p } }
                        if (!contextMeter) s.context?.let { c ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                ContextRing(c.fraction)
                                Text("${(c.fraction * 100).toInt()}% context", style = RcType.tiny11.copy(color = Rc.faint))
                            }
                        }
                        s.costUsd?.let { c -> Text("$" + "%.2f".format(c), style = RcType.tiny11.copy(color = Rc.faint)) }
                        if (s.queued > 0) Text("${s.queued} queued", style = RcType.tiny11.copy(color = Rc.faint))
                        if (working) Chip("Stop", icon = R.drawable.ic_stop) { Store.launch("Couldn't stop the agent") { Store.cancel(id) } }
                    },
                )
          }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            when (tab) {
                "chat" -> ChatTab(s, sendNow = if (state.machine?.has(dev.remotecontrol.model.Feature.SEND_NOW) == true) { q -> Store.launch("Couldn't send your message") { Store.sendNow(id, q) } } else null, onOpenAgent = { agentAt = it }, listState = chatList,
                    onOpenPath = openPath, onReviewChanges = { tab = "changes" }, onOpenSession = onSwitch, onBrowser = { now -> takeOver = now; tool = SessionTool.Browser })
                "changes" -> ChangesTab(
                    s, onAsk = { text -> draft = text; tab = "chat" }, onOpen = { diffAt = it },
                    onSendReview = { text -> tab = "chat"; Store.launch("Couldn't send the review") { Store.prompt(id, text); Store.clearComments(id) } },
                    onOpenRepository = { tool = SessionTool.Repository },
                )
                "files" -> FilesTab(id, s.changes, onOpenFile = { p, l -> fileAt = p; fileLine = l }, onAsk = toChat, onAttach = mention)
            }
        }
    }

    if (addingToGraph) dev.remotecontrol.ui.screens.knowledge.AddToGraphSheet(
        id, onDismiss = { addingToGraph = false }, source = knowledge,
        onAdded = { r ->
            addingToGraph = false
            Store.errors.value = "Added to your knowledge graph: ${r.newNodes} new note${if (r.newNodes == 1) "" else "s"}, ${r.newEdges} link${if (r.newEdges == 1) "" else "s"}"
        },
    )
    if (attaching) AttachSheet(sessionId = id, onDismiss = { attaching = false }, onPicked = { preview, att -> outgoing += preview to att; attaching = false })

    pathChoices?.let { (ref, hits) ->
        RcSheet(onDismiss = { pathChoices = null }, title = "Which ${ref.path}?") {
            Column(Modifier.fillMaxWidth()) {
                hits.forEachIndexed { i, h ->
                    GroupItem(h, divider = i > 0, onClick = { pathChoices = null; fileAt = h; fileLine = ref.line })
                }
            }
        }
    }

    picking?.let { (what, p) ->
        RcSheet(onDismiss = { picking = null }, title = if (what == "model") "Model" else "Mode") {
            Column(Modifier.fillMaxWidth()) {
                p.choices.forEachIndexed { i, c ->
                    GroupItem(c.name, divider = i > 0, titleColor = if (c.id == p.current) Rc.accentHi else Rc.text, onClick = {
                        picking = null
                        Store.launch(if (what == "model") "Couldn't change the model" else "Couldn't change the agent") { if (what == "model") Store.setModel(id, c.id) else Store.setAgent(id, c.id) }
                    })
                }
            }
        }
    }
}

