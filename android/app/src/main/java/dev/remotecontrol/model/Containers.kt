package dev.remotecontrol.model

import kotlinx.serialization.Serializable

// Containers wire types (feature `containers`). Mirrors docs/protocol.md "Containers" — change that first.

/** [state]: ok · not_running · not_installed. [version] = Docker server version when ok; [compose] = compose plugin present. */
@Serializable data class DockerState(val state: String = DockerStates.NOT_INSTALLED, val version: String? = null, val message: String? = null, val compose: Boolean = false) {
    val ok: Boolean get() = state == DockerStates.OK
}

object DockerStates {
    const val OK = "ok"
    const val NOT_RUNNING = "not_running"
    const val NOT_INSTALLED = "not_installed"
}

/** A published port: [ip] is "127.0.0.1", "0.0.0.0" or "::". */
@Serializable data class ContainerPort(val ip: String = "", val hostPort: Int = 0, val containerPort: Int = 0, val proto: String = "tcp")

/**
 * One container. [state]: running · restarting · paused · exited · created · dead · removing. [status] is docker's own text.
 * [project]/[service] come from compose labels; [kind] (postgres · redis · mysql · mongo) means Connect and a connection string work.
 */
@Serializable data class Container(
    val id: String,
    val name: String = "",
    val image: String = "",
    val state: String = "exited",
    val status: String = "",
    val health: String? = null,
    val exitCode: Int? = null,
    val restarts: Int = 0,
    val ports: List<ContainerPort> = emptyList(),
    val createdAt: String = "",
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val project: String? = null,
    val service: String? = null,
    val rcProject: String? = null,
    val rcMade: Boolean = false,
    val kind: String? = null,
) {
    val running: Boolean get() = state == "running"
}

/** A compose project as `docker compose ls` reports it; its services are the containers whose [Container.project] is [name]. */
@Serializable data class ComposeProject(
    val name: String,
    val status: String = "",
    val configFiles: List<String> = emptyList(),
    val workingDir: String? = null,
    val running: Int = 0,
    val total: Int = 0,
)

/** A slow piece of work (create, pull, compose action). [state]: running · done · failed; [line] = last progress line. */
@Serializable data class ContainerJob(
    val jobId: String,
    val kind: String = "",
    val title: String = "",
    val state: String = "running",
    val line: String? = null,
    val message: String? = null,
    val containerId: String? = null,
    val project: String? = null,
    val startedAt: String = "",
    val endedAt: String? = null,
) {
    val running: Boolean get() = state == "running"
}

@Serializable data class ContainerMount(val type: String = "volume", val name: String? = null, val source: String? = null, val destination: String = "", val sizeBytes: Long? = null)

/** One env var; [masked] values (PASSWORD, SECRET, TOKEN, KEY in the name) come without [value] until revealed. */
@Serializable data class ContainerEnv(val name: String, val value: String? = null, val masked: Boolean = false)

/** `containerInspect`: the container plus command, restart policy, mounts and env. */
@Serializable data class ContainerInfo(
    val id: String,
    val name: String = "",
    val image: String = "",
    val state: String = "exited",
    val status: String = "",
    val health: String? = null,
    val exitCode: Int? = null,
    val restarts: Int = 0,
    val ports: List<ContainerPort> = emptyList(),
    val createdAt: String = "",
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val project: String? = null,
    val service: String? = null,
    val rcProject: String? = null,
    val rcMade: Boolean = false,
    val kind: String? = null,
    val cmd: String? = null,
    val restartPolicy: String = "no",
    val mounts: List<ContainerMount> = emptyList(),
    val env: List<ContainerEnv> = emptyList(),
) {
    fun asContainer() = Container(id, name, image, state, status, health, exitCode, restarts, ports, createdAt, startedAt, finishedAt, project, service, rcProject, rcMade, kind)
    /** Named volumes, the data that "Also delete its data" removes. */
    val volumes: List<ContainerMount> get() = mounts.filter { it.type == "volume" }
}

@Serializable data class ContainerStats(
    val cpu: Double = 0.0,
    val memBytes: Long = 0,
    val memLimitBytes: Long = 0,
    val netInBytes: Long = 0,
    val netOutBytes: Long = 0,
    val volumeBytes: Long? = null,
)

/** A New container starting point. [id]: postgres · redis · mysql · mongo · custom · compose. */
@Serializable data class ContainerTemplate(val id: String, val label: String = "", val image: String? = null, val port: Int? = null, val dataPath: String? = null, val password: Boolean = false)

/** A compose service that needs attention, with up to 3 error-looking log lines. */
@Serializable data class ComposeProblem(val service: String = "", val containerId: String = "", val state: String = "", val restarts: Int = 0, val exitCode: Int? = null, val lines: List<String> = emptyList())

/** One log line: [t] = docker's ISO time, [src] = compose service, [err] = from stderr. */
@Serializable data class LogLine(val t: String? = null, val src: String? = null, val text: String = "", val err: Boolean = false)

@Serializable data class KeptVolume(val name: String, val reason: String = "")

// ---- replies ----
@Serializable data class ContainerListReply(val docker: DockerState = DockerState(), val containers: List<Container> = emptyList(), val projects: List<ComposeProject> = emptyList())
@Serializable data class ContainerRemoveReply(
    val volumesRemoved: List<String> = emptyList(),
    val volumesKept: List<KeptVolume> = emptyList(),
    val docker: DockerState = DockerState(),
    val containers: List<Container> = emptyList(),
    val projects: List<ComposeProject> = emptyList(),
) { fun list() = ContainerListReply(docker, containers, projects) }
@Serializable data class ContainerInfoReply(val info: ContainerInfo)
@Serializable data class ValueReply(val value: String = "")
@Serializable data class ContainerStatsReply(val stats: ContainerStats = ContainerStats())
@Serializable data class JobIdReply(val jobId: String)
@Serializable data class ContainerJobReply(val job: ContainerJob)
@Serializable data class TemplatesReply(val templates: List<ContainerTemplate> = emptyList())
@Serializable data class PortFreeReply(val free: Boolean = false, val suggestion: Int? = null)
@Serializable data class ComposeFilesReply(val files: List<String> = emptyList())
@Serializable data class CommandReply(val command: String = "")
@Serializable data class ComposeInfoReply(val project: ComposeProject, val problems: List<ComposeProblem> = emptyList())
@Serializable data class StreamReply(val streamId: String)
@Serializable data class DockerStartReply(val terminal: TermInfo? = null)
