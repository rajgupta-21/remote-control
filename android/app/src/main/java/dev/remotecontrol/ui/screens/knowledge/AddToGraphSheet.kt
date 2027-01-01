package dev.remotecontrol.ui.screens.knowledge

import dev.remotecontrol.net.plainText
import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.knowledge.StoreKnowledge
import dev.remotecontrol.knowledge.newNodeIds
import dev.remotecontrol.knowledge.previewGraph
import dev.remotecontrol.knowledge.proposalCounts
import dev.remotecontrol.knowledge.typeLabel
import dev.remotecontrol.model.KCommitReply
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KJobState
import dev.remotecontrol.model.KStep
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.animationsOff
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How often the sheet asks how the job is going. */
const val JOB_POLL_MS = 1_000L

/**
 * "Add this chat to your knowledge" (mockup screen 2). Starts `knowledgeAddSession` for [sessionId], polls the job
 * about once a second while open and shows its steps live; when the proposal is ready it shows a small graph with the
 * new notes lit up, chips for them and the counts, with **Add to graph** (commit) and **Review first** (the full list).
 * Closing the sheet before adding discards the proposal.
 */
@Composable
fun AddToGraphSheet(
    sessionId: String,
    onDismiss: () -> Unit,
    onAdded: (KCommitReply) -> Unit,
    source: KnowledgeSource = StoreKnowledge,
    pollMs: Long = JOB_POLL_MS,
    /** Runs work that must outlive the sheet (the discard after it closes). */
    background: (suspend () -> Unit) -> Unit = { block -> dev.remotecontrol.state.Store.launch(block = block) },
) {
    var jobId by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<KJob?>(null) }
    var existing by remember { mutableStateOf<KGraph?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // The job as the closing code must see it. Plain fields, written where the change happens: snapshot state read
    // through rememberUpdatedState would lag a frame, and "Add to graph" closes the sheet in the same frame.
    val track = remember { JobTrack() }
    fun discardOpenJob() {
        val id = track.id ?: return
        if (track.live) { track.live = false; background { runCatching { source.discard(id) } } } // outlives the sheet's scope
    }

    LaunchedEffect(attempt) {
        discardOpenJob() // "Try again" after a failure: drop the old proposal if there was one
        error = null; job = null; jobId = null; track.id = null
        try {
            existing = runCatching { source.graph() }.getOrNull() ?: KGraph()
            val id = source.addSession(sessionId)
            jobId = id; track.id = id; track.live = true
            while (true) {
                val j = source.job(id)
                job = j
                if (j.state == KJobState.COMMITTED || j.state == KJobState.FAILED || j.state == KJobState.DISCARDED) track.live = false
                if (j.state != KJobState.RUNNING) break
                delay(pollMs)
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { error = errorText("Couldn't read the chat", e) }
    }
    // Closing before adding throws the proposal away (it would expire on its own after 30 minutes anyway).
    DisposableEffect(Unit) { onDispose { discardOpenJob() } }

    val j = job
    val p = j?.proposal?.takeIf { j.state == KJobState.READY } // shown only once the job is ready
    val ready = p != null
    RcSheet(
        onDismiss, title = "Add this chat to your knowledge",
        actions = {
            when {
                error != null || j?.state == KJobState.FAILED || j?.state == KJobState.DISCARDED -> {
                    RcButton("Close", ButtonKind.Ghost, Modifier.weight(1f), onClick = onDismiss)
                    RcButton("Try again", modifier = Modifier.weight(1f).testTag("kjob-retry")) { attempt++ }
                }
                else -> {
                    RcButton(if (review) "Hide list" else "Review first", ButtonKind.Ghost, Modifier.weight(1f).testTag("kjob-review"), enabled = ready) { review = !review }
                    RcButton(if (committing) "Adding…" else "Add to graph", modifier = Modifier.weight(1f).testTag("kjob-add"), enabled = ready && !committing) {
                        val id = jobId ?: return@RcButton
                        committing = true
                        track.live = false // closing while it's being added must not discard it
                        scope.launch {
                            try { val r = source.commit(id); onAdded(r) }
                            catch (e: CancellationException) { throw e } catch (e: Exception) { track.live = true; error = errorText("Couldn't add it", e) }
                            finally { committing = false }
                        }
                    }
                }
            }
        },
    ) {
        Text("Pulls out ideas, decisions and the code it touched, then links them to what's already there.", style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(bottom = 8.dp))
        if (j == null && error == null) StepRow(KStep("Starting…", "running"))
        j?.steps?.forEach { StepRow(it) }
        val err = error ?: if (j?.state == KJobState.FAILED) "Couldn't read the chat. ${plainText(j.error)}" else null
        err?.let { Text(it, style = RcType.body13.copy(color = Rc.coral), modifier = Modifier.padding(top = 8.dp).testTag("kjob-error")) }
        if (j?.state == KJobState.DISCARDED) Text("This proposal was discarded. Try again to make a new one.", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.padding(top = 8.dp))
        if (j?.state == KJobState.COMMITTED) Text("Already added to your knowledge graph.", style = RcType.body13.copy(color = Rc.mint), modifier = Modifier.padding(top = 8.dp))
        if (p != null) {
            val g = existing ?: KGraph()
            val fresh = remember(g, p) { newNodeIds(g, p) }
            val pv = remember(g, p) { previewGraph(g, p) }
            val view = rememberGraphViewState(pv, small = true)
            Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(150.dp).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).testTag("kjob-preview")) {
                GraphView(view, hot = fresh.ifEmpty { p.nodes.map { it.id }.toSet() }, interactive = false, description = "Preview of the new notes")
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                p.nodes.filter { it.id in fresh }.forEach { n ->
                    Row(
                        Modifier.border(1.dp, Rc.hair, RoundedCornerShape(999.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TypeDot(n.type)
                        Text(n.label, style = RcType.body12_5.copy(color = Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text(proposalCounts(p), style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(top = 8.dp).testTag("kjob-counts"))
            if (review) ReviewList(p, fresh)
        }
    }
}

/** The sheet's job for the close handler: [live] = started and not yet committed, failed or discarded. */
private class JobTrack {
    @Volatile var id: String? = null
    @Volatile var live = false
}

@Composable
private fun StepRow(s: KStep) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).testTag("kstep"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            when (s.state) {
                "done" -> Box(Modifier.size(18.dp).clip(CircleShape).background(Rc.mintWash), contentAlignment = Alignment.Center) { Text("✓", style = RcType.tiny11.copy(color = Rc.mint)) }
                "failed" -> Box(Modifier.size(18.dp).clip(CircleShape).background(Rc.coralWash), contentAlignment = Alignment.Center) { Text("!", style = RcType.tiny11.copy(color = Rc.coral)) }
                "skipped" -> Box(Modifier.size(18.dp).clip(CircleShape).background(Rc.raised2), contentAlignment = Alignment.Center) { Text("–", style = RcType.tiny11.copy(color = Rc.faint)) }
                else -> if (animationsOff()) Box(Modifier.size(14.dp).clip(CircleShape).border(2.dp, Rc.accent, CircleShape))
                else CircularProgressIndicator(Modifier.size(14.dp), color = Rc.accent, strokeWidth = 2.dp, trackColor = Rc.raised)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(s.label + if (s.state == "running" && !s.label.endsWith("…")) "…" else "", style = RcType.body13.copy(color = if (s.state == "skipped") Rc.soft else Rc.text))
            s.detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = RcType.small11_5) }
        }
    }
}

/** "Review first": every proposed note (new or updated) and link. */
@Composable
private fun ReviewList(p: dev.remotecontrol.model.KProposal, fresh: Set<String>) {
    val byId = p.nodes.associateBy { it.id }
    Column(Modifier.padding(top = 6.dp).testTag("kjob-list")) {
        SmallCaps("Notes", Modifier.padding(top = 10.dp, bottom = 2.dp))
        p.nodes.forEach { n ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TypeDot(n.type)
                Column(Modifier.weight(1f)) {
                    Text(n.label, style = RcType.label13, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(typeLabel(n.type), if (n.id in fresh) "new" else "updated").joinToString(" · "), style = RcType.small11_5)
                }
            }
        }
        if (p.edges.isNotEmpty()) {
            SmallCaps("Links", Modifier.padding(top = 10.dp, bottom = 2.dp))
            p.edges.forEach { e ->
                val a = byId[e.from]?.label ?: e.from.substringAfter(':')
                val b = byId[e.to]?.label ?: e.to.substringAfter(':')
                Text("$a — ${e.kind} — $b", style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(vertical = 3.dp))
            }
        }
    }
}
