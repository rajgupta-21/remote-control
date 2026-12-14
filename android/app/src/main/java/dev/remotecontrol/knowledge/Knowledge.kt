package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KEdge
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KProposal
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.RcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Pure helpers for the knowledge graph (feature `knowledge`): request bodies, filtering, the Note screen's groups, words.

/** The documented request bodies (design spec, "Protocol"). */
object KnowledgeBodies {
    val EMPTY = JsonObject(emptyMap())
    fun graph(project: String?, notes: Boolean = false, repos: Boolean = false) =
        buildJsonObject { project?.let { put("project", it) }; if (notes) put("notes", true); if (repos) put("repos", true) }
    fun createProject(name: String) = buildJsonObject { put("name", name) }
    fun noteId(id: String) = buildJsonObject { put("noteId", id) }
    fun rename(id: String, title: String) = buildJsonObject { put("noteId", id); put("title", title) }
    fun saveNote(project: String, title: String, body: String, id: String?, baseMtime: Long?, baseHash: String?) = buildJsonObject {
        put("project", project); put("title", title); put("body", body)
        id?.let { put("noteId", it) }; baseMtime?.let { put("baseMtime", it) }; baseHash?.let { put("baseHash", it) }
    }
    fun keepNote(nodeId: String, project: String?) = buildJsonObject { put("nodeId", nodeId); project?.let { put("project", it) } }
    fun draft(project: String, title: String, body: String, prompt: String) =
        buildJsonObject { put("project", project); put("title", title); put("body", body); put("prompt", prompt) }
    fun setSettings(patch: JsonObject) = buildJsonObject { put("patch", patch) }
    fun addSession(sessionId: String, commit: Boolean = false) = buildJsonObject { put("sessionId", sessionId); if (commit) put("commit", true) }
    fun job(jobId: String) = buildJsonObject { put("jobId", jobId) }
}

/** Only the top-level settings that changed (`knowledgeSetSettings` takes a partial); `vault` goes whole when it changed. */
fun settingsPatch(old: KSettings, new: KSettings): JsonObject {
    val a = RcJson.encodeToJsonElement(KSettings.serializer(), old).jsonObject
    val b = RcJson.encodeToJsonElement(KSettings.serializer(), new).jsonObject
    return JsonObject(b.filter { (k, v) -> a[k] != v })
}

fun typeLabel(type: String): String = when (type) {
    KType.CHAT -> "Chat"; KType.CODE -> "Code"; KType.DECISION -> "Decision"; KType.TOPIC -> "Topic"; KType.DESIGN -> "Design"; KType.NOTE -> "Note"; KType.REPO -> "Repo"
    else -> type.replaceFirstChar { it.uppercase() }
}

/** Chip text: "Chats", "Code", "Decisions" … */
fun typePlural(type: String): String = if (type == KType.CODE) "Code" else if (type == KType.NOTE) "My notes" else typeLabel(type) + "s"

/**
 * The project scope: that project's notes plus the topics and decisions linked to them (what the daemon's
 * `knowledgeGraph {project}` returns), so the app can switch scope without asking again. Null = everything.
 */
fun scopeGraph(g: KGraph, project: String?): KGraph {
    if (project == null) return g
    val own = g.nodes.filter { it.project == project }.map { it.id }.toHashSet()
    val shared = setOf(KType.TOPIC, KType.DECISION)
    val byId = g.nodes.associateBy { it.id }
    val keep = HashSet(own)
    g.edges.forEach { e ->
        if (e.from in own && byId[e.to]?.type in shared) keep += e.to
        if (e.to in own && byId[e.from]?.type in shared) keep += e.from
    }
    return subgraph(g, keep)
}

/** Only notes of the chosen [types]. */
fun filterTypes(g: KGraph, types: Set<String>): KGraph =
    if (types.containsAll(KType.ALL) && g.nodes.all { it.type in types }) g else subgraph(g, g.nodes.filter { it.type in types }.map { it.id }.toHashSet())

/** The note [focus] and everything up to [depth] links away. */
fun around(g: KGraph, focus: String, depth: Int = 2): KGraph {
    if (g.nodes.none { it.id == focus }) return KGraph()
    val adj = adjacency(g)
    var set = hashSetOf(focus)
    repeat(depth) { val next = HashSet(set); set.forEach { id -> adj[id]?.let(next::addAll) }; set = next }
    return subgraph(g, set)
}

fun subgraph(g: KGraph, keep: Set<String>): KGraph =
    KGraph(g.nodes.filter { it.id in keep }, g.edges.filter { it.from in keep && it.to in keep }, g.builtAt)

fun adjacency(g: KGraph): Map<String, Set<String>> {
    val m = HashMap<String, MutableSet<String>>()
    g.edges.forEach { e -> if (e.from != e.to) { m.getOrPut(e.from) { LinkedHashSet() } += e.to; m.getOrPut(e.to) { LinkedHashSet() } += e.from } }
    return m
}

/** Projects that have notes, for the scope picker. */
fun projectsIn(g: KGraph): List<String> = g.nodes.mapNotNull { it.project?.ifBlank { null } }.distinct().sortedBy { it.lowercase() }

/** Every linked note of [id] (each once), with the link. */
fun linksOf(g: KGraph, id: String): List<Pair<KNode, KEdge>> {
    val byId = g.nodes.associateBy { it.id }
    val seen = HashSet<String>()
    return g.edges.mapNotNull { e ->
        val other = when (id) { e.from -> e.to; e.to -> e.from; else -> return@mapNotNull null }
        if (other == id || !seen.add(other)) null else byId[other]?.let { it to e }
    }
}

data class NoteGroup(val title: String, val nodes: List<KNode>)

/** What the Note screen can do with a note of the user's own, or turn an extracted one into one. */
enum class NoteAction { Edit, Rename, Delete, KeepAsMine, CreateThis }

/** The Note screen's note actions: written notes are edited, renamed and deleted; a ghost is created; decisions and topics can be kept. */
fun noteActions(n: KNode, notes: Boolean): List<NoteAction> = when {
    !notes -> emptyList()
    n.type == KType.NOTE && n.ghost -> listOf(NoteAction.CreateThis)
    n.type == KType.NOTE -> listOf(NoteAction.Edit, NoteAction.Rename, NoteAction.Delete)
    n.type == KType.DECISION || n.type == KType.TOPIC -> listOf(NoteAction.KeepAsMine)
    else -> emptyList()
}

const val EDGE_LINKS = "links"

/**
 * The Note screen's connections: linked notes grouped by type (wording depends on what the note is); written notes
 * this one links to under "Notes" and the ones linking here under "Backlinks"; then "Linked from" — notes that mention
 * this one as `[[label]]` in their summary without being linked to it.
 */
fun noteGroups(g: KGraph, note: KNode): List<NoteGroup> {
    val linked = linksOf(g, note.id).map { it.first }
    val byId = g.nodes.associateBy { it.id }
    val chat = note.type == KType.CHAT
    val titles = listOf(
        KType.DECISION to if (chat) "Decisions made here" else "Decisions",
        KType.CODE to if (chat) "Code it touched" else "Code",
        KType.CHAT to "Chats",
        KType.TOPIC to "Topics",
        KType.DESIGN to if (chat) "Designs made here" else "Designs",
        KType.REPO to if (note.type == KType.REPO) "Connected repos" else "Repos",
    )
    val groups = titles.mapNotNull { (t, title) -> linked.filter { it.type == t }.takeIf { it.isNotEmpty() }?.let { NoteGroup(title, it) } }
    val backlinks = g.edges.filter { it.kind == EDGE_LINKS && it.to == note.id && it.from != note.id }.mapNotNull { byId[it.from] }.distinctBy { it.id }
    val outgoing = g.edges.filter { it.kind == EDGE_LINKS && it.from == note.id }.map { it.to }.toHashSet()
    val backOnly = backlinks.map { it.id }.filter { it !in outgoing }.toHashSet()
    // a note is "Notes" unless it only links here (then it is a backlink)
    val notes = linked.filter { it.type == KType.NOTE && it.id !in backOnly }
    val other = linked.filter { it.type !in KType.ALL }
    val ids = linked.map { it.id }.toHashSet() + note.id
    val from = g.nodes.filter { it.id !in ids && wikiTargets(it.summary).any { l -> l.equals(note.label, ignoreCase = true) } }
    return groups + listOfNotNull(
        notes.takeIf { it.isNotEmpty() }?.let { NoteGroup("Notes", it) },
        backlinks.takeIf { it.isNotEmpty() }?.let { NoteGroup("Backlinks", it) },
        other.takeIf { it.isNotEmpty() }?.let { NoteGroup("Other", it) },
        from.takeIf { it.isNotEmpty() }?.let { NoteGroup("Linked from", it) },
    )
}

/** A piece of summary text: plain, or a `[[link]]` to the note with that label. */
data class Segment(val text: String, val link: Boolean)

private val WIKI = Regex("""\[\[([^\[\]|]+)(?:\|([^\[\]]+))?]]""")

/** Splits [text] into plain and `[[link]]` parts (`[[target|shown]]` shows "shown", links to "target"). */
fun wikiSegments(text: String): List<Segment> {
    val out = ArrayList<Segment>()
    var at = 0
    WIKI.findAll(text).forEach { m ->
        if (m.range.first > at) out += Segment(text.substring(at, m.range.first), false)
        out += Segment(m.groupValues[1].trim(), true)
        at = m.range.last + 1
    }
    if (at < text.length) out += Segment(text.substring(at), false)
    return out
}

/** The labels a summary links to. */
fun wikiTargets(text: String?): List<String> = if (text == null) emptyList() else WIKI.findAll(text).map { it.groupValues[1].trim() }.toList()

fun findByLabel(g: KGraph, label: String): KNode? = g.nodes.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) }

/** Notes matching [query]: label starts with it first, then label contains it, then summary/path contains it. */
fun searchNotes(g: KGraph, query: String, limit: Int = 30): List<KNode> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emptyList()
    fun rank(n: KNode): Int? {
        val l = n.label.lowercase()
        return when {
            l.startsWith(q) -> 0
            l.contains(q) -> 1
            n.summary?.lowercase()?.contains(q) == true || n.path?.lowercase()?.contains(q) == true -> 2
            else -> null
        }
    }
    return g.nodes.mapNotNull { n -> rank(n)?.let { it to n } }.sortedWith(compareBy({ it.first }, { it.second.label.length })).take(limit).map { it.second }
}

/** "Dec 10" for the Note screen, or null when the date is missing. */
fun noteDate(iso: String, zone: ZoneId = ZoneId.systemDefault()): String? =
    runCatching { Instant.parse(iso) }.getOrNull()?.atZone(zone)?.format(DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH))

/** Label rules: everything when zoomed in, well-linked notes always, and the selection's neighbourhood or new notes. */
fun showLabel(zoom: Float, degree: Int, near: Boolean, hot: Boolean): Boolean =
    near || hot || zoom > LABEL_ZOOM || degree >= LABEL_DEGREE

const val LABEL_ZOOM = 1.15f
const val LABEL_DEGREE = 6

/** The first prompt of "Ask about this": names the note, its summary and its neighbours, then leaves room for the question. */
fun askPrompt(note: KNode, neighbours: List<KNode>): String {
    val head = "About \"${note.label}\" (${typeLabel(note.type).lowercase()}) from my knowledge graph"
    val summary = note.summary?.let { s -> wikiSegments(s).joinToString("") { it.text }.trim() }?.takeIf { it.isNotEmpty() }
    val related = neighbours.take(8).joinToString(", ") { "${it.label} (${typeLabel(it.type).lowercase()})" }
    return buildString {
        append(head).append('.')
        summary?.let { append(' ').append(it) }
        if (related.isNotEmpty()) append(" Related notes: ").append(related).append('.')
        append("\n\n")
    }
}

/** The filter chips to show: written notes only with the `notes` feature, repos only with `codeMap`. */
fun chipTypes(notes: Boolean, repos: Boolean): List<String> = KType.ALL.filter { (it != KType.NOTE || notes) && (it != KType.REPO || repos) }

/** Notes in the proposal the graph doesn't have yet. */
fun newNodeIds(existing: KGraph, p: KProposal): Set<String> {
    val have = existing.nodes.map { it.id }.toHashSet()
    return p.nodes.map { it.id }.filter { it !in have }.toCollection(LinkedHashSet())
}

/**
 * The small preview graph of the "Add to graph" sheet: the proposal merged into the graph, cut down to the proposed
 * notes and their direct neighbours (at most [cap] notes) so it stays readable.
 */
fun previewGraph(existing: KGraph, p: KProposal, cap: Int = 120): KGraph {
    val byId = LinkedHashMap<String, KNode>()
    existing.nodes.forEach { byId[it.id] = it }
    p.nodes.forEach { byId[it.id] = it }
    val edges = (existing.edges + p.edges).distinctBy { listOf(minOf(it.from, it.to), maxOf(it.from, it.to), it.kind) }
    val merged = KGraph(byId.values.toList(), edges)
    val core = p.nodes.map { it.id }.toCollection(LinkedHashSet())
    val keep = LinkedHashSet(core)
    val adj = adjacency(merged)
    core.forEach { id -> adj[id]?.forEach { if (keep.size < cap) keep += it } }
    return subgraph(merged, keep)
}

/** [path] relative to [cwd] when it is inside it (the session's Files tab takes relative paths). */
fun relativeTo(path: String, cwd: String): String {
    val base = cwd.trimEnd('/')
    return if (path.startsWith("$base/")) path.removePrefix("$base/") else path
}

/** "38 notes · 63 links · tap a dot" */
fun graphHint(notes: Int, links: Int): String =
    "$notes note${if (notes == 1) "" else "s"} · $links link${if (links == 1) "" else "s"} · tap a dot"

/** "6 new notes · 9 new links · 2 notes updated" */
fun proposalCounts(p: KProposal): String = listOf(
    "${p.newNodes} new note${if (p.newNodes == 1) "" else "s"}",
    "${p.newEdges} new link${if (p.newEdges == 1) "" else "s"}",
    "${p.updatedNodes} note${if (p.updatedNodes == 1) "" else "s"} updated",
).joinToString(" · ")
