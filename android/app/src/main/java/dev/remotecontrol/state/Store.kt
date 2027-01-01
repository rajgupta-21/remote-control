package dev.remotecontrol.state

import dev.remotecontrol.net.isCancelled
import dev.remotecontrol.net.errorText
import android.content.Context
import dev.remotecontrol.data.Prefs
import dev.remotecontrol.model.AgentInfoReply
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.ChangesReply
import dev.remotecontrol.model.CommitReply
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.DiffReply
import dev.remotecontrol.model.DirsReply
import dev.remotecontrol.model.FilesReply
import dev.remotecontrol.model.HelloOk
import dev.remotecontrol.model.Inbound
import dev.remotecontrol.model.OutAttachment
import dev.remotecontrol.model.attachmentsJson
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.ProjectsReply
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.ReadReply
import dev.remotecontrol.model.SavedReply
import dev.remotecontrol.model.SessionReply
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.model.UsageReply
import dev.remotecontrol.net.RcClient
import dev.remotecontrol.net.RcException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient

/** Process-wide state holder. The UI reads [state]; actions call the daemon and the reducer applies events. */
object Store {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + dev.remotecontrol.data.CrashLog.handler)
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state
    lateinit var prefs: Prefs
        private set
    private lateinit var client: RcClient
    private var started = false

    fun init(ctx: Context) {
        if (started) return
        started = true
        prefs = Prefs(ctx.applicationContext)
        val cm = ctx.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        client = RcClient(scope, OkHttpClient(), device = dev.remotecontrol.data.KeystoreDevice, networkUp = {
            cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        })
        dev.remotecontrol.data.CrashLog.onCaught = { t -> fail("Something in the app stopped working", t) }
        watchNetwork(cm)
        scope.launch { prefs.computers.collect { _computers.value = it } }
        // The tunnel's address changes; whichever way we are connected, the computer says its current one. Next time it is right.
        scope.launch {
            _state.map { it.machine?.let { m -> m.id to m.tunnel } }.distinctUntilChanged().collect { t -> t?.let { (id, tunnel) -> learnRoutes(id, tunnel.url, null) } }
        }
        // Connect only to the computer the user chose this launch (never automatically to the last one).
        scope.launch {
            var lastId: String? = null
            var lastToken: String? = null
            _active.collect { p ->
                // Under the frame lock, so no frame from the old connection lands between the reset and the new connection.
                frameLock.withLock {
                    dev.remotecontrol.data.CrashLog.guard("switch computer") {
                        if (p == null) { client.disconnect(); _state.update { AppState(conn = Conn.Unpaired) }; lastId = null; update.value = null }
                        else {
                            // The computer told us a new address for itself: keep the open connection, use it next time.
                            // A new one-time code has to be used, so then we do connect again.
                            if (p.id == lastId && p.token == lastToken && p.code == null && client.status.value is Conn.Online) { client.setRoutes(p); return@withLock }
                            if (p.id != lastId) { _state.update { AppState(conn = Conn.Connecting) }; update.value = null } // another computer: drop the old one's sessions
                            lastId = p.id; lastToken = p.token
                            client.connect(p) { _state.value.sessions.mapValues { it.value.lastSeq } }
                        }
                    }
                }
            }
        }
        scope.launch {
            client.status.collect { c ->
                _state.update { it.copy(conn = c) }
                // After the update's restart step a dropped connection is expected (rc is restarting on the new code).
                if (c !is Conn.Online) update.update { it?.onDisconnect() }
            }
        }
        scope.launch {
            client.hellos.collect { t ->
                val fresh = frameLock.withLock {
                    if (t.gen != client.generation) false else { dev.remotecontrol.data.CrashLog.guard("hello") { onHello(t.value) }; true }
                }
                if (fresh) refreshUsage()
            }
        }
        scope.launch {
            client.inbound.collect { t ->
                val f = t.value
                if (f !is Inbound.EventIn) return@collect
                frameLock.withLock { if (t.gen == client.generation) dev.remotecontrol.data.CrashLog.guard("event ${f.frame.event::class.simpleName}") { handleEvent(f) } }
            }
        }
    }

    /** Serialises frame handling with computer switches (see [frameLock]). */
    private val frameLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun handleEvent(f: Inbound.EventIn) {
        when (val e = f.frame.event) {
            // the buffers are read by the UI: mutate them on the main thread
            is dev.remotecontrol.model.Event.Term -> kotlinx.coroutines.withContext(Dispatchers.Main) { terminals.onData(e.termId, e.offset, e.data) }
            is dev.remotecontrol.model.Event.PreviewNet -> { previewNet.tryEmit(e.previewId to e.entry); kotlinx.coroutines.withContext(Dispatchers.Main) { previews.addNet(e.previewId, e.entry) } }
            is dev.remotecontrol.model.Event.TermExit -> kotlinx.coroutines.withContext(Dispatchers.Main) { terminals.onExit(e.termId, e.code) }
            is dev.remotecontrol.model.Event.Notice -> notices.tryEmit(e)
            is dev.remotecontrol.model.Event.ScheduleRunEv -> { e.run?.let { scheduleRuns.tryEmit(it) }; boardEvents.tryEmit(BoardBridge.scheduleRunEvent(e)) }
            is dev.remotecontrol.model.Event.BoardEv -> boardEvents.tryEmit(e.raw)
            is dev.remotecontrol.model.Event.ContainerJobEv -> containerJobs.update { it.withJob(e.job) }
            is dev.remotecontrol.model.Event.ContainerLogs, is dev.remotecontrol.model.Event.ContainerLogsEnd -> containerLogs.tryEmit(e)
            is dev.remotecontrol.model.Event.UpdateProgress -> {
                val now = System.currentTimeMillis()
                update.update { it.withProgress(e, now, ignoreNewRun = now - updateRefusedAt < UPDATE_REFUSED_GRACE_MS) }
            }
            else -> _state.update { reduce(it, f.frame) }
        }
    }

    /** Reconnect as soon as Android switches the phone to another network, instead of waiting for pings to time out. */
    private fun watchNetwork(cm: android.net.ConnectivityManager?) {
        cm ?: return
        var last: android.net.Network? = runCatching { cm.activeNetwork }.getOrNull()
        runCatching {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    if (network == last) return
                    val hadOne = last != null
                    last = network
                    if (hadOne || _state.value.conn !is Conn.Online) client.networkChanged()
                }
                override fun onLost(network: android.net.Network) { if (network == last) last = null }
            })
        }.onFailure { dev.remotecontrol.data.CrashLog.record(it, "network watch") }
    }

    private fun onHello(h: HelloOk) {
        val chosen = _active.value ?: return
        if (h.machine.id != chosen.id) return // a reply from a computer we already switched away from
        _state.update { mergeHello(it, h) }
        update.update { it?.onHello(h.machine.version?.commit) }
        scope.launch {
            saveComputers(dev.remotecontrol.data.Computers.touch(_computers.value, h.machine.id, System.currentTimeMillis(), h.machine.os))
            learnRoutes(h.machine.id, null, h.relay, h.machine.has(dev.remotecontrol.model.Feature.SEALED_TUNNEL), known = true)
        }
        scope.launch(Dispatchers.Main) { terminals.onHello(h.terminals); h.terminals.forEach { t -> terminals.requestReplay(t.termId) } }
    }

    suspend fun searchSessions(q: String) = call("searchSessions", dev.remotecontrol.ui.palette.SessionHitsReply.serializer(), obj("query" to q)).hits

    /** A palette pick for the open session screen (switch tab, open a file). */
    val paletteRequest = MutableStateFlow<dev.remotecontrol.ui.palette.PaletteAction?>(null)

    // ---- preview ----
    val previews = dev.remotecontrol.preview.PreviewState()
    /** Starting a quick tunnel can take up to the daemon's 30 s limit; wait a little longer than that. */
    /** Notices from the daemon (schedules, boards, updates), for notifications. */
    val notices = kotlinx.coroutines.flow.MutableSharedFlow<dev.remotecontrol.model.Event.Notice>(extraBufferCapacity = 16)
    /** previewId → dev port, for notifications. */
    val previewPorts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Every preview request the daemon reports: (previewId, entry). */
    val previewNet = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, dev.remotecontrol.model.NetSummary>>(extraBufferCapacity = 64)
    suspend fun previewOpen(port: Int) = RcJson.decodeFromJsonElement(dev.remotecontrol.model.PreviewInfo.serializer(), client.request("previewOpen", obj("port" to port), timeoutMs = 60_000))
        .also { previewPorts[it.previewId] = it.port }
    suspend fun previewNetDetail(previewId: String, requestId: String) = call("previewNetDetail", dev.remotecontrol.model.NetEntryReply.serializer(), obj("previewId" to previewId, "requestId" to requestId)).entry
    suspend fun previewReplay(previewId: String, requestId: String) = call("previewReplay", dev.remotecontrol.model.NetEntryReply.serializer(), obj("previewId" to previewId, "requestId" to requestId)).entry

    // ---- update rc itself (Feature.UPDATE) ----
    /** The current or last update run (progress events and the expected restart); null = none this connection. */
    val update = MutableStateFlow<UpdateRun?>(null)
    @Volatile private var updateRefusedAt = 0L
    /** `updateCheck` runs `git fetch` on the computer first: give it longer than a normal request. */
    suspend fun updateCheck() = call("updateCheck", dev.remotecontrol.model.UpdateInfo.serializer(), timeoutMs = 60_000)
    /** Starts an update; progress arrives as events in [update]. [force]: update even though an agent is working. */
    suspend fun updateApply(force: Boolean): dev.remotecontrol.model.UpdateStarted {
        val now = System.currentTimeMillis()
        update.value = UpdateRun(startedAt = now, lastAt = now)
        return try {
            call("updateApply", dev.remotecontrol.model.UpdateStarted.serializer(), obj("force" to (if (force) true else null)), timeoutMs = 60_000)
                .also { r -> update.update { it?.copy(from = r.from, to = r.to) } }
        } catch (e: RcException) { // refused or offline; a cancelled wait (sheet closed) leaves the run to its events
            updateRefusedAt = System.currentTimeMillis()
            update.value = null
            throw e
        }
    }
    /** The sheet closed: forget a finished run so the next open checks again. */
    fun clearFinishedUpdate() = update.update { r -> if (r == null || r.finished || updateStage(r) is UpdateStage.Done || updateStage(r) is UpdateStage.StillOld) null else r }

    // ---- schedules (Feature.SCHEDULES) ----
    /** Every run change the daemon reports (`schedule_run` events), for the open schedules and runs screens. */
    val scheduleRuns = kotlinx.coroutines.flow.MutableSharedFlow<dev.remotecontrol.model.ScheduleRun>(extraBufferCapacity = 64)
    /** A raw request for [dev.remotecontrol.ui.screens.RequestSchedules] (which builds the bodies and decodes the replies). */
    suspend fun request(type: String, body: JsonObject, timeoutMs: Long? = null): JsonObject =
        if (timeoutMs == null) client.request(type, body) else client.request(type, body, timeoutMs = timeoutMs)

    // ---- recap (Feature.RECAP) ----
    /** "While you were away" for Home; AppNav tells it when the app returns and when the computer connects. */
    val recap = RecapController { since ->
        dev.remotecontrol.model.RcJson.decodeFromJsonElement(dev.remotecontrol.model.RecapReply.serializer(), request("recap", recapBody(since))).items
    }

    // ---- phones with a key (Feature.PHONES) ----
    suspend fun phoneList() = call("phoneList", dev.remotecontrol.model.PhonesReply.serializer()).phones
    suspend fun phoneRemove(phoneId: String) = fire("phoneRemove", obj("phoneId" to phoneId))

    // ---- the agent's browser (Feature.BROWSER) ----
    /** Live pictures of the connection in use. */
    val pictures: kotlinx.coroutines.flow.Flow<dev.remotecontrol.net.LinkEv.Blob> get() = kotlinx.coroutines.flow.flow { client.pictures.collect { if (it.gen == client.generation) emit(it.value) } }
    suspend fun browserWatch(id: String, on: Boolean, ratio: Float?) = fire("browserWatch", obj("sessionId" to id, "on" to on, "ratio" to ratio))
    suspend fun browserFit(ratio: Float) = fire("browserFit", obj("ratio" to ratio))
    suspend fun browserGot() = fire("browserGot", obj())
    suspend fun browserControl(id: String, take: Boolean) = fire("browserControl", obj("sessionId" to id, "take" to take))
    suspend fun browserInput(id: String, vararg what: Pair<String, Any?>) = call("browserInput", dev.remotecontrol.model.BrowserFieldReply.serializer(), obj("sessionId" to id, *what)).field
    suspend fun browserSteps(id: String) = call("browserSteps", dev.remotecontrol.model.BrowserStepsReply.serializer(), obj("sessionId" to id)).steps
    suspend fun browserStepPic(id: String, n: Int) = call("browserStepPic", dev.remotecontrol.model.BrowserPicReply.serializer(), obj("sessionId" to id, "n" to n)).pic
    suspend fun browserClose(id: String) = fire("browserClose", obj("sessionId" to id))
    suspend fun browserClear() = fire("browserClear", obj())
    /** For clean-up after a page was left: nobody is there to read an error. */
    fun quietly(block: suspend () -> Unit) { scope.launch { runCatching { block() } } }

    // ---- boards (Feature.BOARDS) ----
    /** Board events (`board_*` kinds and `schedule_run`) as the daemon sent them, for the open board page and the Boards list. */
    val boardEvents = kotlinx.coroutines.flow.MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)

    // ---- containers (Feature.CONTAINERS) ----
    /** Container jobs this connection has heard of (`container_job` events and `containerJob` polls), by job id. */
    val containerJobs = MutableStateFlow<Map<String, dev.remotecontrol.model.ContainerJob>>(emptyMap())
    /** `container_logs` / `container_logs_end` events, for the open logs view (it keeps only its own stream's). */
    val containerLogs = kotlinx.coroutines.flow.MutableSharedFlow<dev.remotecontrol.model.Event>(extraBufferCapacity = 256)

    // ---- terminals ----
    val terminals: dev.remotecontrol.term.Terminals = dev.remotecontrol.term.Terminals(onGap = { id, from -> replayTerm(id, from) })
    private fun replayTerm(id: String, from: Long): kotlinx.coroutines.Job = scope.launch {
        runCatching { call("termReplay", dev.remotecontrol.model.TermReplayReply.serializer(), obj("termId" to id, "fromOffset" to from)) }
            .onSuccess { r -> kotlinx.coroutines.withContext(Dispatchers.Main) { terminals.applyReplay(id, r) } }
            .onFailure { kotlinx.coroutines.withContext(Dispatchers.Main) { terminals.replayFailed(id) } }
    }
    suspend fun termOpen(cwd: String?, sessionId: String?, cmd: String?, cols: Int, rows: Int) =
        call("termOpen", dev.remotecontrol.model.TermOpenReply.serializer(), obj("cwd" to cwd, "sessionId" to sessionId, "cmd" to cmd, "cols" to cols, "rows" to rows)).terminal
            .also { kotlinx.coroutines.withContext(Dispatchers.Main) { terminals.opened(it) } }
    suspend fun termInput(id: String, data: String) = fire("termInput", obj("termId" to id, "data" to data))
    suspend fun termResize(id: String, cols: Int, rows: Int) = fire("termResize", obj("termId" to id, "cols" to cols, "rows" to rows))
    suspend fun termKill(id: String) { fire("termKill", obj("termId" to id)); terminals.get(id)?.let { if (!it.running) terminals.remove(id) } }
    suspend fun listScripts(sessionId: String) = call("listScripts", dev.remotecontrol.model.ScriptsReply.serializer(), obj("sessionId" to sessionId))

    /** Attachments picked but not sent yet, per session, and for the new-session sheet. Kept here so rotation can't drop them. */
    private val outgoingBySession = mutableMapOf<String, androidx.compose.runtime.snapshots.SnapshotStateList<Pair<dev.remotecontrol.ui.components.AttachmentPreview, OutAttachment>>>()
    fun outgoing(sessionId: String) = outgoingBySession.getOrPut(sessionId) { androidx.compose.runtime.mutableStateListOf() }
    val newSessionPhotos = androidx.compose.runtime.mutableStateListOf<Pair<dev.remotecontrol.ui.components.AttachmentPreview, OutAttachment>>()

    /** Drop the current attempt and dial again now (Reconnect → Try again). */
    fun reconnect() = scope.launch { _active.value?.let { p -> client.connect(p) { _state.value.sessions.mapValues { it.value.lastSeq } } } }

    // ---- computers ----
    private val _computers = MutableStateFlow<List<dev.remotecontrol.data.SavedComputer>>(emptyList())
    /** Every paired computer, most recently used first. */
    val computers: StateFlow<List<dev.remotecontrol.data.SavedComputer>> = _computers
    private val _active = MutableStateFlow<Pairing?>(null)
    /** The computer chosen this launch; null = not connected. */
    val active: StateFlow<Pairing?> = _active
    /** The "Choose a computer" sheet is offered once per app launch. */
    var pickerOffered = false

    private suspend fun saveComputers(list: List<dev.remotecontrol.data.SavedComputer>) { _computers.value = list; prefs.saveComputers(list) }

    private val routesLock = kotlinx.coroutines.sync.Mutex()
    /** Keep the addresses the computer reports, so no new code has to be scanned when they change. */
    private suspend fun learnRoutes(id: String, tunnelUrl: String?, relay: dev.remotecontrol.model.RelayRoute?, seals: Boolean = false, known: Boolean = false) = routesLock.withLock {
        val old = _computers.value.firstOrNull { it.pairing.id == id }?.pairing ?: return@withLock
        val new = dev.remotecontrol.data.Computers.withRoutes(old, tunnelUrl, relay, seals, known)
        if (new == old) return@withLock
        saveComputers(_computers.value.map { if (it.pairing.id == id) it.copy(pairing = new) else it })
        if (_active.value?.id == id && _active.value?.token == new.token) _active.value = new
    }

    /** Connect to a saved computer. */
    suspend fun choose(id: String) {
        if (_computers.value.isEmpty()) _computers.value = prefs.computers.first() // startup: the collector may not have run yet
        val c = _computers.value.firstOrNull { it.pairing.id == id } ?: return
        saveComputers(dev.remotecontrol.data.Computers.touch(_computers.value, id, System.currentTimeMillis()))
        if (_active.value == c.pairing) reconnect() else _active.value = c.pairing
    }
    /** A freshly scanned code: remember it (replacing that computer's old address) and connect. */
    suspend fun pair(p: Pairing) {
        saveComputers(dev.remotecontrol.data.Computers.upsert(_computers.value, p, System.currentTimeMillis()))
        _active.value = p
    }
    suspend fun forget(id: String) {
        saveComputers(dev.remotecontrol.data.Computers.forget(_computers.value, id))
        if (_active.value?.id == id) _active.value = null
    }
    /** A nickname for a saved computer, kept on this phone only; null or blank removes it. */
    suspend fun renameComputer(id: String, name: String?) = saveComputers(dev.remotecontrol.data.Computers.rename(_computers.value, id, name))
    fun disconnect() { _active.value = null }
    suspend fun unpair() { _active.value?.id?.let { forget(it) } }
    suspend fun currentPairing(): Pairing? = _active.value

    // ---- requests ----
    private suspend fun <T> call(type: String, s: KSerializer<T>, body: JsonObject = JsonObject(emptyMap()), timeoutMs: Long? = null): T =
        RcJson.decodeFromJsonElement(s, if (timeoutMs == null) client.request(type, body) else client.request(type, body, timeoutMs = timeoutMs))

    private suspend fun fire(type: String, body: JsonObject) { client.request(type, body) }

    private fun obj(vararg pairs: Pair<String, Any?>) = buildJsonObject {
        pairs.forEach { (k, v) ->
            when (v) {
                null -> Unit
                is String -> put(k, v)
                is Number -> put(k, v)
                is Boolean -> put(k, v)
                is List<*> -> putJsonArray(k) { v.forEach { add(JsonPrimitive(it.toString())) } }
                else -> put(k, v.toString())
            }
        }
    }

    suspend fun newSession(cwd: String, prompt: String?, askBefore: AskBefore = AskBefore.risky, model: String? = null, agent: String? = null, cli: String = "kiro", attachments: List<OutAttachment> = emptyList(), worktree: Boolean = false, title: String? = null): SessionSummary {
        val plan = titlePlan(title, _state.value.machine?.has(dev.remotecontrol.model.Feature.NEW_SESSION_TITLE) == true)
        val body = obj("cwd" to cwd, "cli" to cli, "askBefore" to askBefore.name, "prompt" to prompt?.takeIf { it.isNotBlank() }, "model" to model, "agent" to agent, "worktree" to (if (worktree) true else null),
            "title" to (plan as? TitlePlan.InRequest)?.title)
        val full = if (attachments.isEmpty()) body else JsonObject(body + ("attachments" to attachmentsJson(attachments)))
        val r = retryIds.run("new session", full) { reqId -> call("newSession", SessionReply.serializer(), JsonObject(full + ("reqId" to JsonPrimitive(reqId)))) }
        prefs.setLastProject(cwd)
        prefs.setLastTool(cli)
        _state.update { s -> if (r.session.id in s.sessions) s else s.copy(sessions = s.sessions + (r.session.id to SessionUi(r.session))) }
        if (plan is TitlePlan.RenameAfter) {
            // The session exists either way; a failed rename only costs the name.
            return runCatching { renameSession(r.session.id, plan.title) }
                .onFailure { fail("The session started, but its name couldn't be set", it) }
                .getOrDefault(r.session)
        }
        return r.session
    }
    suspend fun prompt(id: String, text: String, attachments: List<OutAttachment> = emptyList()) {
        retryIds.run("prompt $id", text to attachments) { reqId -> sendPrompt(id, text, attachments, reqId) }
    }
    private val retryIds = dev.remotecontrol.net.RetryIds()
    private suspend fun sendPrompt(id: String, text: String, attachments: List<OutAttachment>, reqId: String) {
        val body = obj("sessionId" to id, "text" to text, "reqId" to reqId)
        fire("prompt", if (attachments.isEmpty()) body else JsonObject(body + ("attachments" to attachmentsJson(attachments))))
    }
    suspend fun cancel(id: String) = fire("cancel", obj("sessionId" to id))
    /** Answer an agent question; [values] null = skip (decline). */
    suspend fun answerQuestion(id: String, requestId: String, values: JsonObject?) = fire("answerQuestion", buildJsonObject {
        put("sessionId", id); put("requestId", requestId); put("action", if (values == null) "decline" else "accept")
        if (values != null) put("values", values)
    })
    /** Stop the current turn and send this queued follow-up next; the rest of the queue keeps its order. */
    suspend fun sendNow(id: String, queueId: String) = fire("sendNow", obj("sessionId" to id, "queueId" to queueId))
    suspend fun listAllSessions(cursor: String? = null, cli: String? = null, state: String? = null) =
        call("listAllSessions", dev.remotecontrol.model.AllSessionsReply.serializer(), obj("cursor" to cursor, "cli" to cli, "state" to state, "limit" to 50))
    suspend fun renameSession(id: String, title: String) = call("renameSession", SessionReply.serializer(), obj("sessionId" to id, "title" to title)).session
        .also { s -> _state.update { st -> st.sessions[s.id]?.let { st.copy(sessions = st.sessions + (s.id to it.copy(summary = s))) } ?: st } }
    /** Most-recently-opened sessions (newest first), for the in-session switcher. */
    val recent = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
    fun touchRecent(id: String) { recent.value = (listOf(id) + recent.value.filter { it != id }).take(8) }
    /** The tab each session was last on, so switching back lands where you were. */
    val lastTab = mutableMapOf<String, String>()
    // ---- design studio ----
    suspend fun designList(cwd: String) = call("designList", dev.remotecontrol.model.ArtifactsReply.serializer(), obj("cwd" to cwd)).artifacts
    /** Designs of every project on the computer, each with its [dev.remotecontrol.model.ArtifactInfo.cwd] (feature `globalLists`). */
    suspend fun designListAll() = call("designList", dev.remotecontrol.model.ArtifactsReply.serializer(), obj("all" to true)).artifacts
    suspend fun designStart(cwd: String, request: String, kind: String, cli: String, device: String, theme: String, variations: Int, artifactId: String? = null, notes: List<String> = emptyList()) =
        call("designStart", dev.remotecontrol.model.DesignStartReply.serializer(), obj("cwd" to cwd, "request" to request, "kind" to kind, "cli" to cli, "device" to device, "theme" to theme, "variations" to variations, "artifactId" to artifactId, "notes" to notes.ifEmpty { null }))
    suspend fun designGet(cwd: String, id: String, version: Int) = call("designGet", dev.remotecontrol.model.VersionFilesReply.serializer(), obj("cwd" to cwd, "artifactId" to id, "version" to version), timeoutMs = 60_000)
    suspend fun designDelete(cwd: String, id: String) = fire("designDelete", obj("cwd" to cwd, "artifactId" to id))
    suspend fun designShare(cwd: String, id: String, version: Int, hours: Int = 24) = call("designShare", dev.remotecontrol.model.ShareReply.serializer(), obj("cwd" to cwd, "artifactId" to id, "version" to version, "hours" to hours), timeoutMs = 60_000)
    suspend fun designUnshare(shareId: String) = fire("designUnshare", obj("shareId" to shareId))
    suspend fun setLidProtection(on: Boolean) = fire("setLidProtection", obj("on" to on))
    /** [minutes]: 0 = always keep awake; else pause lid protection after that long with no phone and nothing running. */
    suspend fun setLidTimeout(minutes: Int) = fire("setLidTimeout", obj("minutes" to minutes))
    suspend fun listWorktrees() = call("listWorktrees", dev.remotecontrol.model.WorktreesReply.serializer(), obj()).worktrees
    suspend fun finishWorktree(path: String, action: String) = fire("finishWorktree", obj("path" to path, "action" to action))
    suspend fun endSession(id: String, worktree: String? = null) = fire("endSession", obj("sessionId" to id, "worktree" to worktree))
    suspend fun answer(id: String, requestId: String, optionId: String) {
        try {
            fire("permission", obj("sessionId" to id, "requestId" to requestId, "optionId" to optionId))
        } catch (e: RcException) {
            if (e.code != "conflict") throw e // already answered elsewhere: fine
        }
        _state.update { s -> s.sessions[id]?.let { u -> s.copy(sessions = s.sessions + (id to u.copy(pending = u.pending.filterNot { it.requestId == requestId }))) } ?: s }
    }
    suspend fun setModel(id: String, v: String) = fire("setModel", obj("sessionId" to id, "value" to v))
    suspend fun setAgent(id: String, v: String) = fire("setAgent", obj("sessionId" to id, "value" to v))
    suspend fun agentInfo(id: String) = call("agentInfo", AgentInfoReply.serializer(), obj("sessionId" to id)).info
    suspend fun getChanges(id: String) = call("getChanges", ChangesReply.serializer(), obj("sessionId" to id)).also { r ->
        _state.update { s -> s.sessions[id]?.let { s.copy(sessions = s.sessions + (id to it.copy(changes = r.files))) } ?: s }
    }
    suspend fun getDiff(id: String, path: String) = call("getDiff", DiffReply.serializer(), obj("sessionId" to id, "path" to path))
    suspend fun listFiles(id: String, path: String) = call("listFiles", FilesReply.serializer(), obj("sessionId" to id, "path" to path)).entries
    suspend fun readFile(id: String, path: String) = call("readFile", ReadReply.serializer(), obj("sessionId" to id, "path" to path))
    suspend fun commit(id: String, message: String) = call("commit", CommitReply.serializer(), obj("sessionId" to id, "message" to message)).commit
    suspend fun discard(id: String, paths: List<String>, confirmPrior: Boolean) = fire("discard", obj("sessionId" to id, "paths" to paths, "confirmPrior" to confirmPrior))
    suspend fun listProjects() = call("listProjects", ProjectsReply.serializer()).projects
    suspend fun listDirs(path: String) = call("listDirs", DirsReply.serializer(), obj("path" to path)).dirs
    suspend fun listSaved() = call("listSaved", SavedReply.serializer()).saved.also { saved -> _state.update { it.copy(saved = saved) } }
    suspend fun resume(savedId: String) = call("resume", SessionReply.serializer(), obj("savedSessionId" to savedId)).session
    suspend fun refreshUsage() {
        runCatching { call("getUsage", UsageReply.serializer(), obj("days" to dev.remotecontrol.constants.Constants.USAGE_DAYS)) }
            .onSuccess { r -> _state.update { it.copy(usage = r.days) } }
    }

    suspend fun searchFiles(id: String, q: String) = call("searchFiles", dev.remotecontrol.model.SearchReply.serializer(), obj("sessionId" to id, "query" to q)).files.map { it.path }
    suspend fun grep(id: String, q: String) = call("grep", dev.remotecontrol.model.GrepReply.serializer(), obj("sessionId" to id, "query" to q))
    suspend fun blame(id: String, path: String) = call("gitBlame", dev.remotecontrol.model.BlameReply.serializer(), obj("sessionId" to id, "path" to path)).lines
    suspend fun fileLog(id: String, path: String) = call("gitFileLog", dev.remotecontrol.model.FileLogReply.serializer(), obj("sessionId" to id, "path" to path)).commits
    // ---- git (whole repo, run in the session folder) ----
    private fun sid(id: String, vararg more: Pair<String, Any?>) = obj("sessionId" to id, *more)
    suspend fun gitStatus(id: String) = call("gitStatus", dev.remotecontrol.model.RepoStatus.serializer(), sid(id))
    suspend fun gitStage(id: String, paths: List<String>) = fire("gitStage", sid(id, "paths" to paths))
    suspend fun gitUnstage(id: String, paths: List<String>) = fire("gitUnstage", sid(id, "paths" to paths))
    suspend fun gitCommit(id: String, message: String, amend: Boolean, push: Boolean) =
        call("gitCommit", dev.remotecontrol.model.ShaReply.serializer(), sid(id, "message" to message, "amend" to amend, "push" to push)).sha
    suspend fun gitPush(id: String) = call("gitPush", dev.remotecontrol.model.PushReply.serializer(), sid(id))
    suspend fun gitPull(id: String) = call("gitPull", dev.remotecontrol.model.PullReply.serializer(), sid(id))
    suspend fun gitFetch(id: String) = fire("gitFetch", sid(id))
    suspend fun gitStash(id: String, action: String, ref: String? = null, message: String? = null) =
        call("gitStash", dev.remotecontrol.model.StashReply.serializer(), sid(id, "action" to action, "ref" to ref, "message" to message)).stashes
    suspend fun gitBranches(id: String) = call("gitBranches", dev.remotecontrol.model.BranchesReply.serializer(), sid(id))
    suspend fun gitBranchCreate(id: String, name: String) = fire("gitBranchCreate", sid(id, "name" to name))
    suspend fun gitSwitch(id: String, name: String) = fire("gitSwitch", sid(id, "name" to name))
    suspend fun gitLog(id: String, cursor: String?) = call("gitLog", dev.remotecontrol.model.LogReply.serializer(), sid(id, "cursor" to cursor))
    suspend fun gitShow(id: String, sha: String) = call("gitShow", dev.remotecontrol.model.ShowReply.serializer(), sid(id, "sha" to sha))
    suspend fun gitRevertCommit(id: String, sha: String) = call("gitRevertCommit", dev.remotecontrol.model.ShaReply.serializer(), sid(id, "sha" to sha)).sha
    suspend fun gitCherryPick(id: String, sha: String) = call("gitCherryPick", dev.remotecontrol.model.ShaReply.serializer(), sid(id, "sha" to sha)).sha
    suspend fun gitCreatePr(id: String) = call("gitCreatePr", dev.remotecontrol.model.UrlReply.serializer(), sid(id)).url
    suspend fun suggestCommitMessage(id: String) = call("suggestCommitMessage", dev.remotecontrol.model.MessageReply.serializer(), sid(id)).message

    suspend fun revertHunk(id: String, path: String, index: Int, hash: String) =
        fire("revertHunk", obj("sessionId" to id, "path" to path, "hunk" to index, "hunkHash" to hash))

    // ---- review (kept for the app's lifetime, per session) ----
    private val _reviewed = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val reviewed: StateFlow<Map<String, Set<String>>> = _reviewed
    fun toggleReviewed(id: String, path: String) = _reviewed.update { m ->
        val cur = m[id].orEmpty()
        m + (id to if (path in cur) cur - path else cur + path)
    }
    private val _comments = MutableStateFlow<Map<String, List<ReviewComment>>>(emptyMap())
    val comments: StateFlow<Map<String, List<ReviewComment>>> = _comments
    fun addComment(id: String, c: ReviewComment) = _comments.update { it + (id to it[id].orEmpty() + c) }
    fun removeComment(id: String, c: ReviewComment) = _comments.update { it + (id to it[id].orEmpty() - c) }
    fun clearComments(id: String) = _comments.update { it - id }

    /** Fire-and-forget helper for UI callbacks; errors go to [errors]. */
    val errors = MutableStateFlow<String?>(null)
    /** [failed] names the action for the person: "Couldn't send your message". */
    fun launch(failed: String = "Couldn't do that", block: suspend () -> Unit) = scope.launch {
        try { block() } catch (e: Exception) { fail(failed, e) }
    }
    /** Say what failed and why, in plain words (see `errorText`). Leaving a page while it loads is not a failure. */
    fun fail(failed: String, e: Throwable) { if (!isCancelled(e)) errors.value = errorText(failed, e) }
}
