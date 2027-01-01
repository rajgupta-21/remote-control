package dev.remotecontrol.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.remotecontrol.model.Conn
import dev.remotecontrol.pairing.ManualPairScreen
import dev.remotecontrol.pairing.ScanScreen
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.screens.FolderPicker
import dev.remotecontrol.ui.screens.HomeScreen
import dev.remotecontrol.ui.screens.NewSessionSheet
import dev.remotecontrol.ui.screens.SessionsScreen
import dev.remotecontrol.ui.screens.SettingsScreen
import dev.remotecontrol.ui.screens.session.SessionScreen
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Optional

object Routes {
    const val HOME = "home"
    const val SESSIONS = "sessions"
    const val DESIGN = "design"
    /** Pushed from the Computer tab's gear (not a tab). */
    const val SETTINGS = "settings"
    const val COMPUTER = "computer"
    /** Library → Rules (feature `rules`): the list, one rules file's editor, one remembered thing. */
    const val RULES = "rules"
    const val RULES_EDIT = "rules/edit?scope={scope}&project={project}"
    const val RULES_MEMORY = "rules/memory?project={project}&file={file}"
    fun rulesEdit(scope: String, project: String) = "rules/edit?scope=${android.net.Uri.encode(scope)}&project=${android.net.Uri.encode(project)}"
    fun rulesMemory(project: String, file: String) = "rules/memory?project=${android.net.Uri.encode(project)}&file=${android.net.Uri.encode(file)}"
    /** Schedules, reached from the Computer tab and Home's next-run row. */
    const val SCHEDULES = "schedules"
    const val SESSION = "session/{id}"
    const val PAIR = "pair"
    const val PAIR_MANUAL = "pair/manual"
    const val FOLDERS = "folders"
    const val KNOWLEDGE = "knowledge"
    const val KNOWLEDGE_SETTINGS = "knowledge/settings"
    const val NOTE_EDIT = "knowledge/edit?project={project}&id={id}&title={title}"
    fun noteEdit(project: String, id: String?, title: String?) =
        "knowledge/edit?project=${android.net.Uri.encode(project)}" + (id?.let { "&id=${android.net.Uri.encode(it)}" } ?: "") + (title?.let { "&title=${android.net.Uri.encode(it)}" } ?: "")
    fun session(id: String) = "session/$id"
    // Containers (feature `containers`): reached from the Computer tab, not a bottom tab.
    const val CONTAINERS = "containers"
    const val CONTAINER = "container/{id}"
    const val COMPOSE = "compose/{name}"
    const val TERMINAL = "terminal/{id}"
    fun container(id: String) = "container/${android.net.Uri.encode(id)}"
    fun compose(name: String) = "compose/${android.net.Uri.encode(name)}"
    fun terminal(id: String) = "terminal/${android.net.Uri.encode(id)}"
}

@Composable
fun AppNav(startSession: String? = null) {
    val nav = rememberNavController()
    val state by Store.state.collectAsState()
    val lastProject by Store.prefs.lastProject.collectAsState(initial = null)
    val lastTool by Store.prefs.lastTool.collectAsState(initial = null)
    val askDefault by remember { Store.prefs.askBefore.map { v -> runCatching { dev.remotecontrol.model.AskBefore.valueOf(v) }.getOrDefault(dev.remotecontrol.model.AskBefore.risky) } }
        .collectAsState(initial = dev.remotecontrol.model.AskBefore.risky)
    val error by Store.errors.collectAsState()
    val look by Store.prefs.appearance.collectAsState(initial = dev.remotecontrol.data.Appearance())
    androidx.compose.runtime.SideEffect { dev.remotecontrol.ui.theme.Haptics.enabled = look.haptics }
    var sheet by remember { mutableStateOf(false) }
    /** Command palette: null = closed, "" = from Home, else the session it was opened from. */
    var palette by remember { mutableStateOf<String?>(null) }
    var pickedProject by remember { mutableStateOf<String?>(null) }
    /** "Ask about this" from a knowledge note: the new-session sheet opens in the note's folder with this prompt. */
    var askProject by remember { mutableStateOf<String?>(null) }
    var askTask by remember { mutableStateOf("") }
    /** A note the knowledge tab should open on arrival (e.g. after saving it in the editor). */
    var knowledgeOpen by remember { mutableStateOf<String?>(null) }
    /** A design or board a knowledge note asked the Design tab to open. */
    var designOpen by remember { mutableStateOf<dev.remotecontrol.ui.screens.design.DesignOpen?>(null) }
    val scope = rememberCoroutineScope()
    val back by nav.currentBackStackEntryAsState()
    val route = back?.destination?.route

    // "While you were away": remember when the app leaves the screen; on return after ≥ 10 min, ask for a recap.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> Store.launch {
                    Store.recap.onForeground(Store.prefs.lastForeground.first())
                    val st = Store.state.value
                    Store.recap.maybeFetch(st.machine, st.conn is Conn.Online)
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> Store.launch { Store.prefs.setLastForeground(java.time.Instant.now().toString()) }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val online = state.conn is Conn.Online
    LaunchedEffect(state.machine?.id, state.machine?.features, online) { Store.recap.maybeFetch(state.machine, online) }
    val recapItems by Store.recap.items.collectAsState()
    val sessionsBoard by Store.prefs.sessionsBoard.collectAsState(initial = false)
    /** The computer's time zone for Home's "Next scheduled run", asked once per computer when it has a next run. */
    var scheduleZone by remember(state.machine?.id) { mutableStateOf<String?>(null) }
    val hasNextRun = state.machine?.nextRun != null
    LaunchedEffect(state.machine?.id, hasNextRun, online) {
        if (hasNextRun && online && scheduleZone == null) scheduleZone = try { dev.remotecontrol.ui.screens.StoreSchedules.list().timeZone.ifBlank { null } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
    }
    LaunchedEffect(error) { error?.let { delay(messageTime(it)); Store.errors.value = null } }

    // Wait for the saved computers before the first screen, so the picker decision is made once, with real data.
    val loaded by remember { Store.prefs.computers.map { Optional.of(it) } }.collectAsState(initial = null)
    loaded ?: run { Box(Modifier.fillMaxSize().background(Rc.base)); return }
    // Opened from a notification. This must stay below the return above: NavHost sets the navigation graph, and navigating
    // before that crashes. Saved, so turning the phone doesn't open the same session a second time.
    var startOpened by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(startSession) {
        if (startSession != null && !startOpened) { startOpened = true; nav.navigate(Routes.session(startSession)) }
    }
    val computers by Store.computers.collectAsState()
    val active by Store.active.collectAsState()
    /** "Choose a computer": offered once per launch, and from the banner / new-session when not connected. */
    var picker by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Decide from the list just read above (Store.computers may not have caught up yet).
        if (!Store.pickerOffered) { Store.pickerOffered = true; if (loaded!!.get().isNotEmpty() && Store.active.value == null) picker = true }
    }
    /** Not connected: choose a saved computer, or pair one if there are none. */
    val connect: () -> Unit = { if (computers.isEmpty()) nav.navigate(Routes.PAIR) else picker = true }
    // Always open on Home: the app can be explored before (or without) pairing; connect when you choose.
    val start = Routes.HOME
    val open: (String) -> Unit = { id -> scope.launch { nav.navigate(Routes.session(id)) } }
    val go: (Tab) -> Unit = { t ->
        val r = when (t) { Tab.Home -> Routes.HOME; Tab.Sessions -> Routes.SESSIONS; Tab.Library -> Routes.DESIGN; Tab.Computer -> Routes.COMPUTER }
        nav.navigate(r) { popUpTo(Routes.HOME) { saveState = true }; launchSingleTop = true; restoreState = true }
    }
    /** Library's Boards ⇄ Knowledge switch: two routes under one tab, each keeping its scroll and state. */
    val librarySection: (dev.remotecontrol.ui.screens.LibrarySection) -> Unit = { sec ->
        val r = when (sec) {
            dev.remotecontrol.ui.screens.LibrarySection.Knowledge -> Routes.KNOWLEDGE
            dev.remotecontrol.ui.screens.LibrarySection.Rules -> Routes.RULES
            dev.remotecontrol.ui.screens.LibrarySection.Boards -> Routes.DESIGN
        }
        nav.navigate(r) { popUpTo(Routes.HOME) { saveState = true }; launchSingleTop = true; restoreState = true }
    }
    // Knowledge note actions: open the chat (live, or resume the saved one), a file in a session's Files tab, a design,
    // or start a new session about the note through the usual new-session sheet.
    val noteActions = dev.remotecontrol.ui.screens.knowledge.NoteActions(
        openChat = { n ->
            n.sessionId?.let { sid -> if (sid in state.sessions) open(sid) else Store.launch("Couldn't resume the session") { open(Store.resume(sid).id) } }
        },
        openFile = { n, sid ->
            n.path?.let { p ->
                Store.lastTab[sid] = "files"
                Store.paletteRequest.value = dev.remotecontrol.ui.palette.PaletteAction.OpenFile(sid, dev.remotecontrol.knowledge.relativeTo(p, n.cwd.orEmpty()))
                open(sid)
            }
        },
        openDesign = { n ->
            val cwd = n.cwd ?: n.id.substringAfter(':').substringBefore('#')
            designOpen = dev.remotecontrol.ui.screens.design.DesignOpen(cwd, n.artifactId, n.boardId, n.label)
            go(Tab.Library)
        },
        ask = { n, prompt ->
            askProject = n.cwd; askTask = prompt
            if (state.conn is Conn.Unpaired) connect() else sheet = true
        },
    )

    Box(Modifier.fillMaxSize().background(Rc.base)) {
        Column(Modifier.fillMaxSize()) {
            val conn0 = state.conn
            val mainRoute = route != Routes.PAIR && route != Routes.PAIR_MANUAL
            val bannerShown = mainRoute && (conn0 is Conn.Unpaired || (conn0 is Conn.Unreachable && !conn0.addressGone))
            if (mainRoute) when {
                conn0 is Conn.Unpaired -> dev.remotecontrol.ui.components.ConnBanner("Not connected", if (computers.isEmpty()) "Connect a computer" else "Choose", connect, Modifier.statusBarsPadding())
                conn0 is Conn.Unreachable && !conn0.addressGone -> dev.remotecontrol.ui.components.ConnBanner(if (conn0.offline) "${state.machine?.name ?: "Your computer"} is offline" else "Can't reach ${state.machine?.name ?: "your computer"}", "Retry", { Store.reconnect() }, Modifier.statusBarsPadding())
            }
            NavHost(
                nav, startDestination = start,
                modifier = Modifier.weight(1f).then(if (bannerShown) Modifier.consumeWindowInsets(androidx.compose.foundation.layout.WindowInsets.statusBars) else Modifier),
                // Fade-through with a slight rise: calm, quick, and off when animations are removed.
                enterTransition = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED, delayMillis = 60)) + androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.SLOW)) { it / 24 } },
                exitTransition = { androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.FAST)) },
                popEnterTransition = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED, delayMillis = 60)) },
                popExitTransition = { androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.FAST)) + androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED)) { it / 24 } },
            ) {
                composable(Routes.HOME) { HomeScreen(state, pickedProject ?: lastProject, lastTool, onOpen = open, onNewSession = { if (state.conn is Conn.Unpaired) connect() else sheet = true }, onNavigate = go, onSearch = { palette = "" },
                    recap = recapItems, onDismissRecap = { Store.recap.dismiss() }, scheduleTimeZone = scheduleZone,
                    onOpenSchedules = { nav.navigate(Routes.SCHEDULES) },
                    nickname = computers.firstOrNull { it.pairing.id == active?.id }?.nickname,
                    onRename = active?.id?.let { id -> { name: String? -> Store.launch("Couldn't rename the computer") { Store.renameComputer(id, name) } } }) }
                composable(Routes.CONTAINERS) {
                    dev.remotecontrol.ui.screens.containers.ContainersScreen(state, onBack = { nav.popBackStack() },
                        onOpenContainer = { nav.navigate(Routes.container(it)) }, onOpenProject = { nav.navigate(Routes.compose(it)) },
                        onOpenTerminal = { nav.navigate(Routes.terminal(it)) }, lastProject = pickedProject ?: lastProject)
                }
                // one detail screen for a container and a compose project
                for ((route, arg) in listOf(Routes.CONTAINER to "id", Routes.COMPOSE to "name")) composable(route) { e ->
                    val v = e.arguments?.getString(arg) ?: ""
                    val target = if (arg == "id") dev.remotecontrol.ui.screens.containers.DetailTarget.Box(v) else dev.remotecontrol.ui.screens.containers.DetailTarget.Project(v)
                    dev.remotecontrol.ui.screens.containers.DetailScreen(state, target, onBack = { nav.popBackStack() },
                        onOpenContainer = { nav.navigate(Routes.container(it)) }, onOpenTerminal = { nav.navigate(Routes.terminal(it)) },
                        // the usual new-session sheet, in the project's folder, with the error lines as the task
                        onAskFix = { cwd, prompt -> askProject = cwd; askTask = prompt; sheet = true })
                }
                composable(Routes.TERMINAL) { e -> dev.remotecontrol.ui.screens.containers.TerminalScreen(e.arguments?.getString("id") ?: "", onBack = { nav.popBackStack() }) }
                composable(Routes.DESIGN) { dev.remotecontrol.ui.screens.design.DesignScreen(state, pickedProject ?: lastProject, onNavigate = go, onOpenSession = open,
                    openRequest = designOpen, onOpenRequestDone = { designOpen = null }, onSection = librarySection) }
                composable(Routes.KNOWLEDGE) {
                    dev.remotecontrol.ui.screens.knowledge.KnowledgeScreen(state, onNavigate = go, onOpenSettings = { nav.navigate(Routes.KNOWLEDGE_SETTINGS) }, actions = noteActions,
                        openNote = knowledgeOpen, onOpenNoteDone = { knowledgeOpen = null },
                        onEditNote = { project, id, title -> nav.navigate(Routes.noteEdit(project, id, title)) }, onSection = librarySection)
                }
                composable(
                    Routes.NOTE_EDIT,
                    arguments = listOf("project", "id", "title").map { k ->
                        androidx.navigation.navArgument(k) { type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null }
                    },
                ) { e ->
                    dev.remotecontrol.ui.screens.knowledge.NoteEditorScreen(
                        state, e.arguments?.getString("project") ?: "", e.arguments?.getString("id"), e.arguments?.getString("title"),
                        onDone = { saved -> if (saved != null) knowledgeOpen = saved; nav.popBackStack() },
                    )
                }
                composable(Routes.KNOWLEDGE_SETTINGS) { dev.remotecontrol.ui.screens.knowledge.KnowledgeSettingsScreen(state, onBack = { if (!nav.popBackStack()) go(Tab.Computer) }) }
                composable(Routes.SESSIONS) { SessionsScreen(state, onOpen = open, onNew = { if (state.conn is Conn.Unpaired) connect() else sheet = true }, onNavigate = go,
                    board = sessionsBoard, onBoardChange = { on -> Store.launch("Couldn't save the setting") { Store.prefs.setSessionsBoard(on) } },
                ) }
                composable(Routes.RULES) {
                    dev.remotecontrol.ui.screens.rules.RulesScreen(state, pickedProject ?: lastProject, onNavigate = go, onSection = librarySection,
                        onOpenRules = { scope, project -> nav.navigate(Routes.rulesEdit(scope, project)) },
                        onOpenMemory = { project, file -> nav.navigate(Routes.rulesMemory(project, file)) })
                }
                composable(Routes.RULES_EDIT, arguments = listOf("scope", "project").map { k -> androidx.navigation.navArgument(k) { type = androidx.navigation.NavType.StringType; defaultValue = "" } }) { e ->
                    val tools = state.machine?.clis.orEmpty().filter { it.installed }.map { it.name }
                    dev.remotecontrol.ui.screens.rules.RuleEditorScreen(e.arguments?.getString("scope") ?: "global", e.arguments?.getString("project") ?: "",
                        dev.remotecontrol.rules.StoreRules, followedBy = tools, onBack = { nav.popBackStack() })
                }
                composable(Routes.RULES_MEMORY, arguments = listOf("project", "file").map { k -> androidx.navigation.navArgument(k) { type = androidx.navigation.NavType.StringType; defaultValue = "" } }) { e ->
                    dev.remotecontrol.ui.screens.rules.MemoryScreen(e.arguments?.getString("project") ?: "", e.arguments?.getString("file") ?: "",
                        dev.remotecontrol.rules.StoreRules, onBack = { nav.popBackStack() })
                }
                composable(Routes.COMPUTER) {
                    dev.remotecontrol.ui.screens.ComputerScreen(
                        state, onNavigate = go,
                        onSettings = { nav.navigate(Routes.SETTINGS) },
                        onContainers = { nav.navigate(Routes.CONTAINERS) },
                        onSchedules = { nav.navigate(Routes.SCHEDULES) },
                        onPair = { nav.navigate(Routes.PAIR) },
                        onSwitchComputer = { if (computers.isEmpty()) nav.navigate(Routes.PAIR) else picker = true },
                        nickname = computers.firstOrNull { it.pairing.id == active?.id }?.nickname,
                        scheduleTimeZone = scheduleZone,
                    )
                }
                composable(Routes.SCHEDULES) {
                    dev.remotecontrol.ui.components.RcScreen(header = { dev.remotecontrol.ui.components.TopBar("Schedules", onBack = { nav.popBackStack() }) }) {
                        dev.remotecontrol.ui.screens.SchedulesPane(state.machine?.clis.orEmpty(), open,
                            webhooks = state.machine?.has(dev.remotecontrol.model.Feature.WEBHOOKS) == true, tunnelUrl = state.machine?.tunnel?.url)
                    }
                }
                composable(Routes.SETTINGS) {
                    val notify by Store.prefs.notify.collectAsState(initial = dev.remotecontrol.model.NotifyPrefs())
                    val voiceSettings by Store.prefs.voice.collectAsState(initial = dev.remotecontrol.voice.VoiceSettings())
                    val look by Store.prefs.appearance.collectAsState(initial = dev.remotecontrol.data.Appearance())
                    SettingsScreen(
                        state, notify, look, askDefault,
                        onPair = { nav.navigate(Routes.PAIR) }, onBack = { nav.popBackStack() },
                        onNotify = { n -> Store.launch("Couldn't save the setting") { Store.prefs.setNotify(n) } },
                        onAppearance = { a -> Store.launch("Couldn't save the setting") { Store.prefs.setTheme(a.theme); Store.prefs.setTextSize(a.textSize); Store.prefs.setCodeSize(a.codeSp); Store.prefs.setHaptics(a.haptics) } },
                        onAskDefault = { v -> Store.launch("Couldn't save the setting") { Store.prefs.setAskBefore(v.name) } },
                        voice = voiceSettings,
                        onVoice = { v -> Store.launch("Couldn't save the setting") { Store.prefs.setVoice(v) } },
                        computers = computers, activeId = active?.id,
                        onSwitch = { id -> Store.launch { Store.choose(id) } },
                        onForget = { id -> Store.launch("Couldn't remove the computer") { Store.forget(id) } },
                        onKnowledge = { nav.navigate(Routes.KNOWLEDGE_SETTINGS) },
                    )
                }
                composable(Routes.SESSION) { e -> SessionScreen(state, e.arguments?.getString("id") ?: "", onBack = { nav.popBackStack() }, onSearch = { palette = it },
                    onSwitch = { other -> nav.navigate(Routes.session(other)) { popUpTo(Routes.SESSION) { inclusive = true } } }) }
                composable(Routes.PAIR) {
                    ScanScreen(
                        onPaired = { p -> scope.launch { Store.pair(p); nav.goHome() } },
                        onManual = { nav.navigate(Routes.PAIR_MANUAL) },
                        onBack = { if (!nav.popBackStack()) nav.goHome() },
                    )
                }
                composable(Routes.PAIR_MANUAL) { ManualPairScreen(onPaired = { p -> scope.launch { Store.pair(p); nav.goHome() } }, onBack = { nav.popBackStack() }) }
                composable(Routes.FOLDERS) { FolderPicker(onPick = { p -> pickedProject = p; nav.popBackStack(); sheet = true }, onBack = { nav.popBackStack() }) }
            }
        }
        val conn = state.conn
        val blocked = (conn is Conn.Rejected || (conn is Conn.Unreachable && conn.addressGone)) && route != Routes.PAIR && route != Routes.PAIR_MANUAL
        if (blocked) dev.remotecontrol.ui.screens.ReconnectScreen(
            name = state.machine?.name ?: "your computer",
            lastSeenMs = (conn as? Conn.Unreachable)?.let { System.currentTimeMillis() - it.since },
            reason = if (conn is Conn.Rejected) dev.remotecontrol.ui.screens.ReconnectReason.Rejected else dev.remotecontrol.ui.screens.ReconnectReason.AddressGone,
            onScan = { nav.navigate(Routes.PAIR) },
            onRetry = { Store.reconnect() },
        )
        palette?.let { from ->
            dev.remotecontrol.ui.palette.CommandPalette(state, from.ifEmpty { null }, onDismiss = { palette = null }, onAction = { a ->
                when (a) {
                    dev.remotecontrol.ui.palette.PaletteAction.NewSession -> sheet = true
                    dev.remotecontrol.ui.palette.PaletteAction.Sessions -> go(Tab.Sessions)
                    dev.remotecontrol.ui.palette.PaletteAction.Settings -> nav.navigate(Routes.SETTINGS)
                    is dev.remotecontrol.ui.palette.PaletteAction.OpenSession -> when {
                        a.id == from -> Unit
                        a.id in state.sessions || a.savedId == null -> open(a.id)
                        else -> Store.launch("Couldn't resume the session") { open(Store.resume(a.savedId).id) } // gone from the computer: resume it
                    }
                    else -> Store.paletteRequest.value = a
                }
            })
        }
        val pickList = computers.ifEmpty { loaded?.get().orEmpty() }
        if (picker && pickList.isNotEmpty()) dev.remotecontrol.ui.screens.ComputerPicker(
            computers = pickList, conn = state.conn, activeId = active?.id,
            onChoose = { id -> Store.launch { Store.choose(id) } },
            onPairNew = { picker = false; nav.navigate(Routes.PAIR) },
            onDismiss = { picker = false },
        )
        if (sheet) NewSessionSheet(
            initialProject = askProject ?: pickedProject ?: lastProject,
            clis = state.machine?.clis.orEmpty(),
            lastTool = lastTool,
            defaultAsk = askDefault,
            onDismiss = { sheet = false; askTask = ""; askProject = null },
            onBrowse = { sheet = false; askProject = null; nav.navigate(Routes.FOLDERS) },
            onStarted = { id -> sheet = false; askTask = ""; askProject = null; open(id) },
            initialTask = askTask,
        )
        AnimatedVisibility(error != null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Text(
                error ?: "", style = RcType.body12_5,
                modifier = Modifier.navigationBarsPadding().padding(16.dp).padding(bottom = 64.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.raised).clickable { Store.errors.value = null }.padding(14.dp),
            )
        }
    }
}

/** How long a message stays: long enough to read it (about 60 ms a letter), at least 3.5 s and at most 10 s. */
internal fun messageTime(text: String): Long = (text.length * 60L).coerceIn(3_500, 10_000)

private fun NavHostController.goHome() = navigate(Routes.HOME) { popUpTo(0) { inclusive = true } }
