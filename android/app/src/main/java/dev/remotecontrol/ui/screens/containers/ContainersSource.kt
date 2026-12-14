package dev.remotecontrol.ui.screens.containers

import dev.remotecontrol.model.ComposeFilesReply
import dev.remotecontrol.model.ComposeInfoReply
import dev.remotecontrol.model.CommandReply
import dev.remotecontrol.model.ContainerInfo
import dev.remotecontrol.model.ContainerInfoReply
import dev.remotecontrol.model.ContainerJob
import dev.remotecontrol.model.ContainerJobReply
import dev.remotecontrol.model.ContainerListReply
import dev.remotecontrol.model.ContainerRemoveReply
import dev.remotecontrol.model.ContainerStats
import dev.remotecontrol.model.ContainerStatsReply
import dev.remotecontrol.model.ContainerTemplate
import dev.remotecontrol.model.DockerStartReply
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.JobIdReply
import dev.remotecontrol.model.PortFreeReply
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.ProjectsReply
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.StreamReply
import dev.remotecontrol.model.TemplatesReply
import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.model.TermOpenReply
import dev.remotecontrol.model.UrlReply
import dev.remotecontrol.model.ValueReply
import dev.remotecontrol.state.ContainerBodies
import dev.remotecontrol.state.CreateForm
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.withJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject

/** Everything the Containers screens ask the computer (feature `containers`). Tests pass a fake. */
interface ContainersSource {
    /** Jobs this connection knows about, by id (events and polls). */
    val jobs: StateFlow<Map<String, ContainerJob>>
    /** `container_logs` and `container_logs_end` events. */
    val logEvents: Flow<Event>
    suspend fun list(): ContainerListReply
    suspend fun action(containerId: String, action: String): ContainerListReply
    suspend fun inspect(containerId: String): ContainerInfo
    suspend fun reveal(containerId: String, name: String): String
    suspend fun connection(containerId: String): String
    suspend fun stats(containerId: String): ContainerStats
    /** Opens an rc terminal with a shell (or the database client when [connect]) inside the container. */
    suspend fun shell(containerId: String, connect: Boolean): TermInfo
    suspend fun remove(containerId: String, confirm: String, deleteData: Boolean): ContainerRemoveReply
    suspend fun pull(containerId: String): String
    suspend fun templates(): List<ContainerTemplate>
    suspend fun portFree(port: Int): PortFreeReply
    suspend fun composeFiles(cwd: String): List<String>
    /** Starts the container (a job); returns the job id. */
    suspend fun create(f: CreateForm): String
    /** The exact command the daemon would run for [f] (secrets dotted out). */
    suspend fun preview(f: CreateForm): String
    /** Polls one job (fallback when no event arrives) and records it in [jobs]. */
    suspend fun job(jobId: String): ContainerJob
    suspend fun composeAction(project: String, action: String): String
    suspend fun composeInfo(project: String): ComposeInfoReply
    suspend fun logs(containerId: String? = null, project: String? = null): String
    suspend fun stopLogs(streamId: String)
    /** Starts Docker; a terminal when the computer needs a password typed (Linux). */
    suspend fun dockerStart(): TermInfo?
    suspend fun projects(): List<Project>
}

/** [ContainersSource] over raw requests to the connected computer. */
class RequestContainers(
    override val jobs: MutableStateFlow<Map<String, ContainerJob>>,
    override val logEvents: Flow<Event>,
    private val request: suspend (type: String, body: JsonObject, timeoutMs: Long?) -> JsonObject,
    /** A terminal the daemon opened for us: the app's terminal list must know it before its screen shows. */
    private val opened: suspend (TermInfo) -> Unit = {},
) : ContainersSource {
    private suspend fun <T> call(type: String, s: KSerializer<T>, body: JsonObject = JsonObject(emptyMap()), timeoutMs: Long? = null): T =
        RcJson.decodeFromJsonElement(s, request(type, body, timeoutMs))

    override suspend fun list() = call("containerList", ContainerListReply.serializer(), timeoutMs = 30_000)
    /** `docker stop` waits up to 10 s per container before killing it. */
    override suspend fun action(containerId: String, action: String) = call("containerAction", ContainerListReply.serializer(), ContainerBodies.action(containerId, action), SLOW_MS)
    override suspend fun inspect(containerId: String) = call("containerInspect", ContainerInfoReply.serializer(), ContainerBodies.id(containerId), 30_000).info
    override suspend fun reveal(containerId: String, name: String) = call("containerReveal", ValueReply.serializer(), ContainerBodies.reveal(containerId, name)).value
    override suspend fun connection(containerId: String) = call("containerConnection", UrlReply.serializer(), ContainerBodies.id(containerId)).url
    override suspend fun stats(containerId: String) = call("containerStats", ContainerStatsReply.serializer(), ContainerBodies.id(containerId), 30_000).stats
    override suspend fun shell(containerId: String, connect: Boolean) =
        call("containerShell", TermOpenReply.serializer(), ContainerBodies.shell(containerId, connect, 80, 30)).terminal.also { opened(it) }
    override suspend fun remove(containerId: String, confirm: String, deleteData: Boolean) =
        call("containerRemove", ContainerRemoveReply.serializer(), ContainerBodies.remove(containerId, confirm, deleteData), SLOW_MS)
    override suspend fun pull(containerId: String) = call("containerPull", JobIdReply.serializer(), ContainerBodies.id(containerId)).jobId.also { remember(it) }
    override suspend fun templates() = call("containerTemplates", TemplatesReply.serializer()).templates
    override suspend fun portFree(port: Int) = call("containerPortFree", PortFreeReply.serializer(), ContainerBodies.port(port))
    override suspend fun composeFiles(cwd: String) = call("composeFiles", ComposeFilesReply.serializer(), ContainerBodies.cwd(cwd)).files
    override suspend fun create(f: CreateForm) = call("containerCreate", JobIdReply.serializer(), ContainerBodies.create(f, dryRun = false), 30_000).jobId.also { remember(it) }
    override suspend fun preview(f: CreateForm) = call("containerCreate", CommandReply.serializer(), ContainerBodies.create(f, dryRun = true)).command
    override suspend fun job(jobId: String) = call("containerJob", ContainerJobReply.serializer(), ContainerBodies.job(jobId)).job.also { j -> jobs.update { it.withJob(j) } }
    override suspend fun composeAction(project: String, action: String) =
        call("composeAction", JobIdReply.serializer(), ContainerBodies.compose(project, action), 30_000).jobId.also { remember(it) }
    override suspend fun composeInfo(project: String) = call("composeInfo", ComposeInfoReply.serializer(), ContainerBodies.compose(project), 30_000)
    override suspend fun logs(containerId: String?, project: String?) = call("containerLogs", StreamReply.serializer(), ContainerBodies.logs(containerId, project)).streamId
    override suspend fun stopLogs(streamId: String) { request("containerLogsStop", ContainerBodies.stream(streamId), null) }
    override suspend fun dockerStart() = call("dockerStart", DockerStartReply.serializer(), ContainerBodies.dockerStart(80, 30), 30_000).terminal?.also { opened(it) }
    override suspend fun projects() = call("listProjects", ProjectsReply.serializer()).projects

    /** A job we started: known (as running) at once, so its progress shows even before the first event. */
    private fun remember(jobId: String) = jobs.update { if (jobId in it) it else it.withJob(ContainerJob(jobId, startedAt = java.time.Instant.now().toString())) }

    private companion object { const val SLOW_MS = 130_000L }
}

/** The last `containerList` reply per computer, shared by Home, the list and the detail screens (shown while a fresh one loads). */
object ContainersCache {
    val last = MutableStateFlow<Pair<String, ContainerListReply>?>(null)
    fun get(machineId: String?): ContainerListReply? = last.value?.takeIf { it.first == machineId }?.second
    fun put(machineId: String?, r: ContainerListReply) { if (machineId != null) last.value = machineId to r }
}

val StoreContainers: ContainersSource by lazy {
    RequestContainers(Store.containerJobs, Store.containerLogs, { t, b, ms -> Store.request(t, b, ms) }) { t ->
        withContext(Dispatchers.Main) { Store.terminals.opened(t) }
    }
}
