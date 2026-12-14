package dev.remotecontrol.ui.screens.containers

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.remotecontrol.model.ContainerJob
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.LogLine
import dev.remotecontrol.state.LogLevel
import dev.remotecontrol.state.Pill
import dev.remotecontrol.state.PillTone
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.appendCapped
import dev.remotecontrol.state.logLevel
import dev.remotecontrol.state.logTime
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Small pieces shared by the Containers screens, drawn after the approved mockups (pills, port tags, mini buttons, logs).

@Composable
fun toneColors(t: PillTone): Pair<Color, Color> = when (t) {
    PillTone.Run -> Rc.mintWash to Rc.mint
    PillTone.Off -> Rc.raised2 to Rc.soft
    PillTone.Warn -> Rc.amberWash to Rc.amber
    PillTone.Bad -> Rc.coralWash to Rc.coral
}

@Composable
fun PillView(p: Pill, modifier: Modifier = Modifier) {
    val (bg, fg) = toneColors(p.tone)
    Text(p.text, style = RcType.tiny11.copy(color = fg), maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 9.dp, vertical = 3.dp))
}

/** A container's status as a coloured dot: mint running, amber restarting / unhealthy, coral failed, faint stopped. */
@Composable
fun ToneDot(t: PillTone, modifier: Modifier = Modifier) {
    val c = when (t) { PillTone.Run -> Rc.mint; PillTone.Warn -> Rc.amber; PillTone.Bad -> Rc.coral; PillTone.Off -> Rc.faint }
    Box(modifier.size(8.dp).clip(CircleShape).background(c))
}

/** ":5432" in sky on a sunken tag. */
@Composable
fun PortTag(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RcType.mono10.copy(color = Rc.sky), maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(Rc.sunken).padding(horizontal = 6.dp, vertical = 2.dp))
}

/** The mockups' small row button ("Start", "Up", "Open logs"); [ghost] = neutral instead of accent. */
@Composable
fun MiniButton(text: String, modifier: Modifier = Modifier, ghost: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Text(text, style = RcType.body12_5.copy(color = if (ghost) Rc.text else Rc.accentHi), maxLines = 1,
        modifier = modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(10.dp)).background(if (ghost) Rc.raised2 else Rc.accentWash)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 11.dp, vertical = 7.dp))
}

/** A rounded square with an icon, leading compose-project and Home rows. */
@Composable
fun IcoBox(@DrawableRes res: Int) {
    Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Rc.raised2), contentAlignment = Alignment.Center) { RcIcon(res, tint = Rc.soft, size = 17.dp) }
}

/** One of the four big action tiles (Restart · Stop · Shell · Connect, Up · Down · Restart · Pull). */
@Composable
fun ActTile(label: String, @DrawableRes icon: Int, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Rc.raised).border(1.dp, Rc.hair, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        RcIcon(icon, tint = if (!enabled) Rc.faint else if (danger) Rc.coral else Rc.text, size = 20.dp)
        Text(label, style = RcType.small11_5.copy(color = if (enabled) Rc.soft else Rc.faint), maxLines = 1)
    }
}

@Composable
fun ActRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** Label on the left, value on the right; a row of the Info card. */
@Composable
fun KvRow(label: String, value: String, mono: Boolean = false, divider: Boolean = true, labelMono: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    val hair = Rc.hair
    Row(
        Modifier.fillMaxWidth()
            .drawBehind { if (divider) drawLine(hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(horizontal = Rc.itemPadH, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = (if (labelMono) RcType.mono10 else RcType.body13).copy(color = Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            Text(value, style = (if (mono) RcType.mono10 else RcType.label13).copy(color = Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** Faint footnote under a card. */
@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RcType.small11_5.copy(color = Rc.faint), modifier = modifier.padding(horizontal = Rc.gutter + 2.dp, vertical = 8.dp))
}

/** "Live" with a mint dot, or why the stream stopped. */
@Composable
fun LiveBadge(ended: String?, onRestart: () -> Unit) {
    if (ended == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(Rc.mint))
        Text("Live", style = RcType.small11_5.copy(color = Rc.mint))
    } else Text(ended, style = RcType.small11_5.copy(color = Rc.accentHi), maxLines = 1, modifier = Modifier.clickable(onClick = onRestart).padding(4.dp))
}

/** Per-service colours for combined compose logs, stable by name. */
@Composable
fun serviceColor(name: String): Color = listOf(Rc.sky, Rc.violet, Rc.amber, Rc.mint, Rc.accentHi)[(name.hashCode() and 0x7fffffff) % 5]

/** Log lines in mono on the sunken surface: faint time, coloured service tag, warnings amber, errors coral; follows the end. */
@Composable
fun LogList(lines: List<LogLine>, modifier: Modifier = Modifier, showTime: Boolean = true, empty: String = "No log lines yet.") {
    val list = rememberLazyListState()
    val atEnd = !list.canScrollForward
    LaunchedEffect(lines.size, lines.lastOrNull()) { if (atEnd && lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }
    if (lines.isEmpty()) Box(modifier.fillMaxWidth().background(Rc.sunken).padding(12.dp)) { Text(empty, style = RcType.mono10.copy(color = Rc.faint)) }
    else LazyColumn(modifier.fillMaxWidth().background(Rc.sunken).padding(horizontal = 12.dp, vertical = 6.dp), state = list) {
        items(lines.size) { i ->
            val l = lines[i]
            val level = logLevel(l)
            val tagColor = l.src?.let { serviceColor(it) }
            val text = buildAnnotatedString {
                if (showTime) logTime(l.t)?.let { withStyle(SpanStyle(color = Rc.faint)) { append(it); append("  ") } }
                if (l.src != null && tagColor != null) withStyle(SpanStyle(color = tagColor)) { append(l.src); append("  ") }
                withStyle(SpanStyle(color = when (level) { LogLevel.Error -> Rc.coral; LogLevel.Warn -> Rc.amber; LogLevel.Normal -> if (l.err) Rc.soft else Rc.text.copy(alpha = 0.82f) })) { append(l.text) }
            }
            Text(text, style = RcType.mono10, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp))
        }
    }
}

/** A running or finished job, as a slim card: title, last progress line or result. */
@Composable
fun JobCard(job: ContainerJob, onDismiss: (() -> Unit)? = null) {
    val (bg, fg) = when (job.state) { "done" -> Rc.mintWash to Rc.mint; "failed" -> Rc.coralWash to Rc.coral; else -> Rc.accentWash to Rc.accentHi }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (job.running) androidx.compose.material3.CircularProgressIndicator(Modifier.size(14.dp), color = fg, strokeWidth = 2.dp)
        Column(Modifier.weight(1f)) {
            Text(job.title.ifBlank { "Working…" }, style = RcType.label13.copy(color = fg), maxLines = 1, overflow = TextOverflow.Ellipsis)
            (if (job.running) job.line else job.message ?: job.line)?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = RcType.mono10.copy(color = Rc.soft), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!job.running && onDismiss != null) Text("OK", style = RcType.tiny11.copy(color = fg), modifier = Modifier.clickable(onClick = onDismiss).padding(6.dp))
    }
}

/** Runs [block] now and every [everyMs] while the screen is visible (stops when the app goes to the background). */
@Composable
fun PollWhileVisible(key: Any?, everyMs: Long, block: suspend () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(block)
    LaunchedEffect(key, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { runCatching { current() }; delay(everyMs) }
        }
    }
}

/** Follows a job: the event-fed value from [source], polled every 3 s while it runs in case events are missed. */
@Composable
fun rememberJob(source: ContainersSource, jobId: String?): ContainerJob? {
    val jobs by source.jobs.collectAsState()
    val job = jobId?.let { jobs[it] }
    LaunchedEffect(jobId, job?.running) {
        if (jobId == null || job?.running == false) return@LaunchedEffect
        while (true) { delay(3_000); runCatching { source.job(jobId) }; if (source.jobs.value[jobId]?.running == false) break }
    }
    return job
}

/** A live log stream's state on the phone. */
class LogStream {
    var lines by mutableStateOf<List<LogLine>>(emptyList())
    /** Null while live; else a short "Stopped · tap to resume"-style text. */
    var ended by mutableStateOf<String?>(null)
    /** Bumped to start a new stream after one ended. */
    var generation by mutableStateOf(0)
}

/**
 * Opens a log stream for a container or a compose project while [active], and stops it (`containerLogsStop`) when the view
 * goes away or [active] turns false. Events for other streams are ignored.
 */
@Composable
fun rememberLogStream(source: ContainersSource, containerId: String? = null, project: String? = null, active: Boolean = true): LogStream {
    val s = remember(containerId, project) { LogStream() }
    LaunchedEffect(containerId, project, active, s.generation) {
        // not connected: the computer has already stopped this phone's streams; a new one starts when it reconnects
        if (!active) { s.ended = "Not connected · waiting to reconnect"; return@LaunchedEffect }
        s.ended = null
        s.lines = emptyList()
        var sid: String? = null
        val early = mutableListOf<Event>()
        fun apply(e: Event) = when (e) {
            is Event.ContainerLogs -> s.lines = s.lines.appendCapped(e.lines)
            is Event.ContainerLogsEnd -> s.ended = endWords(e.reason, e.message)
            else -> Unit
        }
        fun idOf(e: Event) = (e as? Event.ContainerLogs)?.streamId ?: (e as? Event.ContainerLogsEnd)?.streamId
        // Subscribe before asking: the first lines can arrive before the reply with the stream id.
        launch(start = CoroutineStart.UNDISPATCHED) { source.logEvents.collect { e -> val id = sid; if (id == null) early += e else if (idOf(e) == id) apply(e) } }
        try {
            val id = source.logs(containerId, project)
            sid = id
            early.filter { idOf(it) == id }.forEach { apply(it) }
            early.clear()
            awaitCancellation()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            s.ended = "Couldn't read logs: ${e.message ?: "error"} · Retry"
        } finally {
            val id = sid
            if (id != null && s.ended == null) Store.launch { runCatching { source.stopLogs(id) } }
        }
    }
    return s
}

private fun endWords(reason: String, message: String?): String = when (reason) {
    "idle" -> "Paused after 10 quiet minutes · Resume"
    "exited" -> "The container stopped · Resume"
    "error" -> "Stopped: ${message ?: "error"} · Retry"
    else -> "Stopped · Resume"
}
