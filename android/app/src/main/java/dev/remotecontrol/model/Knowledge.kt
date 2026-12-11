package dev.remotecontrol.model

import kotlinx.serialization.Serializable

// Knowledge graph wire types (feature `knowledge`). Mirrors docs/superpowers/specs/2026-12-11-knowledge-graph-design.md.

/** Node types. Kept as strings on the wire so a newer daemon's type never breaks decoding. */
object KType {
    const val CHAT = "chat"
    const val CODE = "code"
    const val DECISION = "decision"
    const val TOPIC = "topic"
    const val DESIGN = "design"
    /** In the order the filter chips show them. */
    val ALL = listOf(CHAT, CODE, DECISION, TOPIC, DESIGN)
}

/** One note. [id] is deterministic (`chat:<sessionId>`, `code:<absPath>`, …); [summary] may contain `[[Other label]]` links. */
@Serializable data class KNode(
    val id: String,
    val type: String = KType.TOPIC,
    val label: String = "",
    val summary: String? = null,
    val project: String? = null,
    val cwd: String? = null,
    val path: String? = null,
    val symbols: List<String> = emptyList(),
    /** Chat notes: a live or saved session id the app can open or resume. */
    val sessionId: String? = null,
    val artifactId: String? = null,
    val boardId: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
)

/** Undirected for drawing; [kind] (touched · decided · about · imports · made · contains · related) is for grouping. */
@Serializable data class KEdge(val from: String, val to: String, val kind: String = "related")

/** `knowledgeGraph` reply. */
@Serializable data class KGraph(val nodes: List<KNode> = emptyList(), val edges: List<KEdge> = emptyList(), val builtAt: String? = null)

@Serializable data class KVault(val enabled: Boolean = false, val path: String = "~/rc-knowledge")

/** Update modes of [KSettings.update]. */
object KUpdate {
    const val MANUAL = "manual"
    const val AFTER_CHAT = "after_chat"
    const val DAILY = "daily"
}

@Serializable data class KSettings(
    val enabled: Boolean = false,
    val chats: Boolean = true,
    val code: Boolean = true,
    val designs: Boolean = true,
    val projectNotes: Boolean = false,
    val update: String = KUpdate.MANUAL,
    val memory: Boolean = false,
    val vault: KVault = KVault(),
)

@Serializable data class KSettingsReply(val settings: KSettings = KSettings())

/** One step of a job as shown to the user; [state]: done · running · skipped · failed. */
@Serializable data class KStep(val label: String = "", val state: String = "running", val detail: String? = null)

@Serializable data class KProposal(
    val nodes: List<KNode> = emptyList(),
    val edges: List<KEdge> = emptyList(),
    val newNodes: Int = 0,
    val newEdges: Int = 0,
    val updatedNodes: Int = 0,
)

/** Job states of [KJob.state]. */
object KJobState {
    const val RUNNING = "running"
    const val READY = "ready"
    const val COMMITTED = "committed"
    const val DISCARDED = "discarded"
    const val FAILED = "failed"
}

/** `knowledgeJob` reply. */
@Serializable data class KJob(
    val state: String = KJobState.RUNNING,
    val steps: List<KStep> = emptyList(),
    val proposal: KProposal? = null,
    val error: String? = null,
)

@Serializable data class KJobId(val jobId: String)

/** `knowledgeCommit` reply. */
@Serializable data class KCommitReply(val newNodes: Int = 0, val newEdges: Int = 0, val updatedNodes: Int = 0)
