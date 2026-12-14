package dev.remotecontrol.state

import dev.remotecontrol.model.ComposeProblem
import dev.remotecontrol.model.ComposeProject
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerJob
import dev.remotecontrol.model.ContainerListReply
import dev.remotecontrol.model.ContainerPort
import dev.remotecontrol.model.LogLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Pure helpers for the Containers screens (feature `containers`): rows, words, filters, logs, jobs, validation, request bodies.

// ---- list ----

/** Running, restarting and paused containers count as "Running" in the filter chips (the mockup counts a restarting one). */
fun Container.up(): Boolean = state == "running" || state == "restarting" || state == "paused"

enum class ContainerFilter(val label: String) { All("All"), Running("Running"), Stopped("Stopped") }

/** One row of the Containers list: a compose project (its services show on its own screen) or a lone container. */
sealed interface ListRow {
    val up: Boolean
    data class Project(val p: ComposeProject, val services: List<Container>) : ListRow { override val up get() = p.running > 0 || services.any { it.up() } }
    data class Box(val c: Container) : ListRow { override val up get() = c.up() }
}

/**
 * The list: compose projects and lone containers in one list, running first, then the most recently used. A container that
 * belongs to a listed project is not repeated: it is one of the project's services.
 */
fun listRows(r: ContainerListReply): List<ListRow> {
    val names = r.projects.map { it.name }.toSet()
    val boxes = r.containers.filter { it.project == null || it.project !in names }.map { ListRow.Box(it) to lastUsed(it) }
    val projects = r.projects.map { p -> val mine = servicesOf(p.name, r.containers); ListRow.Project(p, mine) to mine.mapNotNull { lastUsed(it) }.maxOrNull() }
    return (projects + boxes).sortedWith(compareByDescending<Pair<ListRow, Instant?>> { it.first.up }.thenByDescending { it.second ?: Instant.EPOCH }).map { it.first }
}

fun List<ListRow>.filterBy(f: ContainerFilter): List<ListRow> = when (f) {
    ContainerFilter.All -> this
    ContainerFilter.Running -> filter { it.up }
    ContainerFilter.Stopped -> filterNot { it.up }
}

fun filterCounts(rows: List<ListRow>): Map<ContainerFilter, Int> = ContainerFilter.entries.associateWith { rows.filterBy(it).size }

/** "Docker 27.3 · 4 running" — the list header's second line. */
fun dockerHeadline(r: ContainerListReply): String =
    listOfNotNull(r.docker.version?.let { "Docker ${shortVersion(it)}" }, "${r.containers.count { it.up() }} running").joinToString(" · ")

/** "27.3.1" → "27.3". */
fun shortVersion(v: String): String = v.split('.').take(2).joinToString(".")

/** The time a container was last used: the later of its start and finish (ISO), or its creation. */
fun lastUsed(c: Container): Instant? =
    listOfNotNull(c.startedAt, c.finishedAt, c.createdAt).mapNotNull { runCatching { Instant.parse(it) }.getOrNull() }.maxOrNull()

/** "3 h", "10 days", "2 min" — how long ago [iso] was; null when unknown. */
fun ago(iso: String?, now: Instant = Instant.now()): String? {
    val t = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    if (t.isBefore(Instant.parse("1971-01-01T00:00:00Z"))) return null // docker's zero time = never
    val d = Duration.between(t, now).coerceAtLeast(Duration.ZERO)
    return when {
        d.toMinutes() < 1 -> "just now"
        d.toHours() < 1 -> "${d.toMinutes()} min"
        d.toDays() < 1 -> "${d.toHours()} h"
        d.toDays() < 2 -> "1 day"
        d.toDays() < 60 -> "${d.toDays()} days"
        else -> "${d.toDays() / 30} months"
    }
}

private fun Duration.coerceAtLeast(min: Duration) = if (this < min) min else this

/** "up 10 days", "restarting (3×)", "stopped 2 h ago", "exited (1) 3 days ago". */
fun stateWords(c: Container, now: Instant = Instant.now()): String = when (c.state) {
    "running" -> ago(c.startedAt, now)?.let { "up $it" } ?: "running"
    "restarting" -> if (c.restarts > 0) "restarting (${c.restarts}×)" else "restarting"
    "paused" -> "paused"
    "created" -> "created, never started"
    "dead" -> "dead"
    "removing" -> "being removed"
    else -> {
        val code = c.exitCode ?: 0
        val whenText = ago(c.finishedAt, now)?.let { if (it == "just now") it else "$it ago" }
        if (code != 0) listOfNotNull("exited ($code)", whenText).joinToString(" ") else listOfNotNull("stopped", whenText).joinToString(" ")
    }
}

/** The row's second line: compose project (if any), image, health, state words. */
fun containerSubtitle(c: Container, now: Instant = Instant.now()): String =
    listOfNotNull(c.project, c.image.ifBlank { null }, c.health?.takeIf { c.running && it != "starting" }, stateWords(c, now)).joinToString(" · ")

enum class PillTone { Run, Off, Warn, Bad }
data class Pill(val text: String, val tone: PillTone)

/** A status pill for rows that need one (problems); null = show the port or a Start button instead. */
fun problemPill(c: Container): Pill? = when {
    c.state == "restarting" -> Pill("Restarting", PillTone.Warn)
    c.state == "dead" -> Pill("Dead", PillTone.Bad)
    c.health == "unhealthy" -> Pill("Unhealthy", PillTone.Warn)
    !c.up() && (c.exitCode ?: 0) != 0 -> Pill("Exit ${c.exitCode}", PillTone.Bad)
    c.state == "paused" -> Pill("Paused", PillTone.Off)
    else -> null
}

/** The detail screen's main pill: "Running · healthy", "Restarting", "Stopped", "Exited (1)". */
fun statePill(c: Container): Pill = when {
    c.state == "running" && c.health == "unhealthy" -> Pill("Running · unhealthy", PillTone.Warn)
    c.state == "running" -> Pill(listOfNotNull("Running", c.health).joinToString(" · "), PillTone.Run)
    else -> problemPill(c) ?: Pill("Stopped", PillTone.Off)
}

/** The first published port as ":5432", for rows. */
fun mainPort(c: Container): String? = c.ports.firstOrNull { it.hostPort > 0 }?.let { ":${it.hostPort}" }

/** "127.0.0.1:5432 → 5432" (a "0.0.0.0" or "::" address means every network: shown as "all:5432"). */
fun portText(p: ContainerPort): String = "${hostOf(p)}:${p.hostPort} → ${p.containerPort}" + if (p.proto != "tcp") "/${p.proto}" else ""
fun hostAddress(p: ContainerPort): String = "${hostOf(p)}:${p.hostPort}"
private fun hostOf(p: ContainerPort) = if (p.ip == "0.0.0.0" || p.ip == "::" || p.ip.isBlank()) "all" else p.ip

/** "2 running · 1 restarting" (or "Stopped") for a compose project, and how worrying it is. */
fun composeSummary(services: List<Container>): Pill {
    if (services.isEmpty()) return Pill("Stopped", PillTone.Off)
    val running = services.count { it.state == "running" }
    val restarting = services.count { it.state == "restarting" }
    val failed = services.count { !it.up() && (it.exitCode ?: 0) != 0 }
    val stopped = services.size - running - restarting - failed
    val words = listOfNotNull(
        running.takeIf { it > 0 }?.let { "$it running" }, restarting.takeIf { it > 0 }?.let { "$it restarting" },
        failed.takeIf { it > 0 }?.let { "$it failed" }, stopped.takeIf { it > 0 }?.let { "$it stopped" },
    ).joinToString(" · ")
    val tone = when { failed > 0 -> PillTone.Bad; restarting > 0 -> PillTone.Warn; running > 0 -> PillTone.Run; else -> PillTone.Off }
    return Pill(words, tone)
}


/** "~/projects/storefront" for a path under the computer's home folder (guessed from /home/x, /Users/x, C:\Users\x). */
fun tildePath(path: String): String {
    val m = Regex("^(/home/[^/]+|/Users/[^/]+|[A-Za-z]:\\\\Users\\\\[^\\\\]+)(.*)$").find(path) ?: return path
    return "~" + m.groupValues[2]
}

/** Service names of a project, from its containers. */
fun servicesOf(project: String, all: List<Container>): List<Container> = all.filter { it.project == project }.sortedBy { it.service ?: it.name }

// ---- bytes and numbers ----

/** 61 MB, 7.6 GB, 12 KB — binary units (what docker reports), one decimal under 10. */
fun formatBytes(n: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var v = n.toDouble(); var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "$n B" else if (v < 10) String.format(Locale.ROOT, "%.1f %s", v, units[i]) else "${v.toLong()} ${units[i]}"
}

fun formatCpu(cpu: Double): String = if (cpu < 10) String.format(Locale.ROOT, "%.1f%%", cpu) else "${cpu.toLong()}%"

// ---- logs ----

const val LOG_CAP = 2000

/** Appends [new] and keeps only the newest [cap] lines. */
fun List<LogLine>.appendCapped(new: List<LogLine>, cap: Int = LOG_CAP): List<LogLine> {
    val all = if (isEmpty()) new else this + new
    return if (all.size > cap) all.subList(all.size - cap, all.size).toList() else all
}

/** Lines containing [query] (any case) in their text or service; blank = all. */
fun List<LogLine>.matching(query: String): List<LogLine> =
    if (query.isBlank()) this else filter { it.text.contains(query, ignoreCase = true) || (it.src?.contains(query, ignoreCase = true) == true) }

enum class LogLevel { Normal, Warn, Error }

private val ERROR_WORDS = Regex("\\b(error|fatal|panic|exception|failed|critical)\\b", RegexOption.IGNORE_CASE)
private val WARN_WORDS = Regex("\\b(warn|warning)\\b", RegexOption.IGNORE_CASE)

fun logLevel(l: LogLine): LogLevel = when {
    ERROR_WORDS.containsMatchIn(l.text) -> LogLevel.Error
    WARN_WORDS.containsMatchIn(l.text) -> LogLevel.Warn
    else -> LogLevel.Normal
}

/** "17:21:04.118" in the phone's zone from docker's ISO time (nanoseconds allowed); null when absent or unreadable. */
fun logTime(t: String?, zone: ZoneId = ZoneId.systemDefault()): String? =
    t?.let { runCatching { Instant.parse(it) }.getOrNull() }?.atZone(zone)?.format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT))

/** Plain text of lines for the clipboard. */
fun logText(lines: List<LogLine>): String = lines.joinToString("\n") { l -> listOfNotNull(l.t, l.src, l.text).joinToString(" ") }

// ---- jobs ----

/** Adds or replaces a job. A finished job is never turned back into a running one by a late poll; keeps the newest 30. */
fun Map<String, ContainerJob>.withJob(job: ContainerJob): Map<String, ContainerJob> {
    val old = this[job.jobId]
    if (old != null && !old.running && job.running) return this
    val next = this + (job.jobId to job)
    return if (next.size <= 30) next else next.values.sortedByDescending { it.startedAt }.take(30).associateBy { it.jobId }
}

// ---- New container ----

val CONTAINER_NAME = Regex("^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$")
val ENV_NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

/** What's wrong with a container name, or null (the daemon checks the same pattern). */
fun nameProblem(name: String): String? = when {
    name.isBlank() -> "Give it a name."
    !CONTAINER_NAME.matches(name) -> "Use letters, numbers, '.', '_' or '-', starting with a letter or number."
    else -> null
}

/** The port as a number, or null when it isn't 1–65535. */
fun parsePort(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..65535 }

/** "storefront-redis": the project folder and template, made into a valid container name. */
fun defaultName(project: String?, template: String): String {
    val base = listOfNotNull(project?.substringAfterLast('/')?.substringAfterLast('\\')?.ifBlank { null }, template).joinToString("-")
    val clean = base.replace(Regex("[^a-zA-Z0-9_.-]+"), "-").trim('-', '.', '_').take(120)
    return clean.ifEmpty { template }
}

/** Everything the New container sheet sends. [env] only for custom; [composeFile] only for compose. */
data class CreateForm(
    val template: String,
    val name: String = "",
    val hostPort: Int? = null,
    val cwd: String? = null,
    val keepData: Boolean = true,
    val reachable: Boolean = false,
    val image: String = "",
    val containerPort: Int? = null,
    val dataPath: String = "",
    val env: List<Pair<String, String>> = emptyList(),
    val composeFile: String? = null,
)

/** What the sheet still needs before it can start (or preview) the container; null = ready. */
/** Details' usage line: "1.2% CPU · 61 MB of 7.6 GB · 14 MB in / 9 MB out · volume 318 MB". */
fun statsLine(s: dev.remotecontrol.model.ContainerStats): String = listOfNotNull(
    "${formatCpu(s.cpu)} CPU",
    formatBytes(s.memBytes) + if (s.memLimitBytes > 0) " of ${formatBytes(s.memLimitBytes)}" else "",
    "${formatBytes(s.netInBytes)} in / ${formatBytes(s.netOutBytes)} out",
    s.volumeBytes?.let { "volume ${formatBytes(it)}" },
).joinToString(" · ")

/** The folded "More options" line: what the defaults currently are, e.g. "keeps data · this computer only · storefront". */
fun optionsSummary(keepData: Boolean, reachable: Boolean, project: String?): String = listOfNotNull(
    if (keepData) "keeps data" else "no saved data",
    if (reachable) "reachable on your network" else "this computer only",
    project?.substringAfterLast('/')?.substringAfterLast('\\')?.ifBlank { null },
).joinToString(" · ")

fun createProblem(f: CreateForm): String? = when {
    f.template == "compose" -> when { f.cwd.isNullOrBlank() -> "Choose a project."; f.composeFile.isNullOrBlank() -> "Choose a compose file."; else -> null }
    nameProblem(f.name) != null -> nameProblem(f.name)
    f.hostPort == null -> "Enter a port from 1 to 65535."
    f.template == "custom" && f.image.isBlank() -> "Enter an image, like nginx:1.27."
    f.template == "custom" && f.containerPort == null -> "Enter the port the image listens on."
    f.template == "custom" && f.keepData && !f.dataPath.startsWith("/") -> "Enter the folder inside the container to keep, like /data."
    f.env.any { (k, _) -> k.isNotBlank() && !ENV_NAME.matches(k) } -> "Env names use letters, numbers and _, not starting with a number."
    else -> null
}

/** Ask a session to fix a failing compose service: the prompt for a new session in the project's folder. */
fun fixPrompt(project: ComposeProject, p: ComposeProblem): String {
    val what = when (p.state) { "restarting" -> "keeps restarting"; else -> if ((p.exitCode ?: 0) != 0) "exited with code ${p.exitCode}" else "is unhealthy" }
    val file = project.configFiles.firstOrNull()?.let { " (compose file: $it)" } ?: ""
    return buildString {
        append("The \"${p.service}\" service of the Docker compose project \"${project.name}\"$file $what")
        if (p.restarts > 0) append(" (restarted ${p.restarts} times)")
        append(". Its latest log lines:\n```\n")
        append(p.lines.joinToString("\n").ifBlank { "(no log lines)" })
        append("\n```\nFind out why and fix it. Tell me what to run to bring it back up.")
    }
}

/** Request bodies (never a field named `id`: that is the envelope's request id). */
object ContainerBodies {
    fun id(containerId: String): JsonObject = buildJsonObject { put("containerId", containerId) }
    fun action(containerId: String, action: String): JsonObject = buildJsonObject { put("containerId", containerId); put("action", action) }
    fun reveal(containerId: String, name: String): JsonObject = buildJsonObject { put("containerId", containerId); put("name", name) }
    fun shell(containerId: String, connect: Boolean, cols: Int, rows: Int): JsonObject = buildJsonObject {
        put("containerId", containerId); if (connect) put("connect", true); put("cols", cols); put("rows", rows)
    }
    fun remove(containerId: String, confirm: String, deleteData: Boolean): JsonObject = buildJsonObject {
        put("containerId", containerId); put("confirm", confirm); put("deleteData", deleteData)
    }
    fun port(port: Int): JsonObject = buildJsonObject { put("port", port) }
    fun cwd(cwd: String): JsonObject = buildJsonObject { put("cwd", cwd) }
    fun job(jobId: String): JsonObject = buildJsonObject { put("jobId", jobId) }
    fun compose(project: String, action: String? = null): JsonObject = buildJsonObject { put("project", project); action?.let { put("action", it) } }
    fun logs(containerId: String? = null, project: String? = null): JsonObject = buildJsonObject {
        containerId?.let { put("containerId", it) }; project?.let { put("project", it) }
    }
    fun stream(streamId: String): JsonObject = buildJsonObject { put("streamId", streamId) }
    fun dockerStart(cols: Int, rows: Int): JsonObject = buildJsonObject { put("cols", cols); put("rows", rows) }
    fun create(f: CreateForm, dryRun: Boolean): JsonObject = buildJsonObject {
        put("template", f.template)
        f.cwd?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
        if (dryRun) put("dryRun", true)
        if (f.template == "compose") { f.composeFile?.let { put("composeFile", it) }; return@buildJsonObject }
        put("name", f.name.trim())
        f.hostPort?.let { put("hostPort", it) }
        put("keepData", f.keepData)
        put("reachable", f.reachable)
        if (f.template == "custom") {
            put("image", f.image.trim())
            f.containerPort?.let { put("containerPort", it) }
            if (f.keepData && f.dataPath.isNotBlank()) put("dataPath", f.dataPath.trim())
            val env = f.env.filter { it.first.isNotBlank() }
            if (env.isNotEmpty()) putJsonArray("env") { env.forEach { (k, v) -> addJsonObject { put("name", k.trim()); put("value", v) } } }
        }
    }
}
