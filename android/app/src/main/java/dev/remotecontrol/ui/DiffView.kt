package dev.remotecontrol.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.diff.Row as PairRow
import dev.remotecontrol.diff.highlight
import dev.remotecontrol.diff.hunkHash
import dev.remotecontrol.diff.pairLines
import dev.remotecontrol.diff.parseDiff
import dev.remotecontrol.diff.wordDiff
import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.LineType
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.util.IdentityHashMap

/** A diff line plus the character ranges that changed against its paired line. */
data class LineUi(val line: DLine, val words: List<IntRange>)

/** One hunk, ready to draw: both layouts precomputed so switching is instant. */
data class HunkUi(
    val index: Int,
    val header: String,
    val context: String,
    val hash: String,
    val firstNew: Int,
    val lines: List<LineUi>,
    val rows: List<Pair<LineUi?, LineUi?>>,
)

/** Parse, pair and word-diff. Pure and potentially slow on huge diffs — call it off the main thread. */
fun prepareDiff(diff: String): List<HunkUi> = parseDiff(diff).mapIndexed { i, h ->
    val rows: List<PairRow> = pairLines(h)
    val words = IdentityHashMap<DLine, List<IntRange>>()
    rows.forEach { r ->
        val l = r.left; val rt = r.right
        if (l != null && rt != null && l !== rt) {
            val (a, b) = wordDiff(l.text, rt.text)
            words[l] = a; words[rt] = b
        }
    }
    fun ui(d: DLine?) = d?.let { LineUi(it, words[it].orEmpty()) }
    val range = h.header.substringAfter("@@").substringBefore("@@").trim()
    HunkUi(
        index = i,
        header = range,
        context = h.header.substringAfter("@@").substringAfter("@@").trim(),
        hash = hunkHash(h),
        firstNew = h.lines.firstNotNullOfOrNull { it.newNo } ?: 1,
        lines = h.lines.map { LineUi(it, words[it].orEmpty()) },
        rows = rows.map { ui(it.left) to ui(it.right) },
    )
}

/** What the person can do from a diff. Line numbers are new-file numbers (old for removed lines). */
class DiffActions(
    /** Null hides the Revert link (e.g. in the file viewer). */
    val onRevert: ((HunkUi) -> Unit)?,
    val onAskHunk: (HunkUi) -> Unit,
    val onAskLine: (Int) -> Unit,
    val onComment: (Int) -> Unit,
    val onCopy: (String) -> Unit,
)

/** Draws [hunks] into a LazyColumn — unified (one column, wrapped) or split (old | new). */
fun LazyListScope.diffItems(hunks: List<HunkUi>, ext: String, split: Boolean, actions: DiffActions) {
    hunks.forEach { h ->
        item(key = "h${h.index}") { HunkHeader(h, actions) }
        if (split) items(h.rows.size, key = { "s${h.index}-$it" }) { k -> SplitRow(h.rows[k], ext, actions) }
        else items(h.lines, key = null) { l -> UnifiedLine(l, ext, actions) }
    }
}

@Composable
private fun HunkHeader(h: HunkUi, a: DiffActions) {
    Row(Modifier.fillMaxWidth().background(Rc.raised2).padding(start = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            listOf(h.header, h.context).filter { it.isNotEmpty() }.joinToString("  "),
            style = RcType.mono10.copy(color = Rc.faint), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = 6.dp),
        )
        a.onRevert?.let { r -> HeaderLink("Revert") { r(h) } }
        HeaderLink("Ask") { a.onAskHunk(h) }
    }
}

@Composable
private fun HeaderLink(text: String, onClick: () -> Unit) =
    Text(text, style = RcType.small11_5.copy(color = Rc.accent), modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp))

private fun washFor(t: LineType): Color = when (t) { LineType.Add -> Rc.mintWash; LineType.Del -> Rc.coralWash; LineType.Ctx -> Color.Transparent }

@Composable
private fun code(l: LineUi, ext: String): AnnotatedString {
    val strong = when (l.line.type) { LineType.Add -> Rc.mint.copy(alpha = 0.28f); LineType.Del -> Rc.coral.copy(alpha = 0.30f); LineType.Ctx -> Color.Transparent }
    val base = highlight(l.line.text, ext)
    if (l.words.isEmpty()) return base
    return buildAnnotatedString {
        append(base)
        l.words.forEach { r -> if (r.first < l.line.text.length) addStyle(SpanStyle(background = strong), r.first, minOf(r.last + 1, l.line.text.length)) }
    }
}

private fun numberOf(l: DLine) = l.newNo ?: l.oldNo ?: 0

/** Long-press menu shared by both layouts. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LineBox(l: DLine, a: DiffActions, modifier: Modifier, content: @Composable () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val n = numberOf(l)
    Box(modifier.combinedClickable(onClick = {}, onLongClick = { menu = true })) {
        content()
        DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
            DropdownMenuItem({ Text("Ask about line $n", style = RcType.body13) }, { menu = false; a.onAskLine(n) })
            DropdownMenuItem({ Text("Comment", style = RcType.body13) }, { menu = false; a.onComment(n) })
            DropdownMenuItem({ Text("Copy", style = RcType.body13) }, { menu = false; a.onCopy(l.text) })
        }
    }
}

@Composable
private fun UnifiedLine(l: LineUi, ext: String, a: DiffActions) {
    val d = l.line
    val (mark, markColor) = when (d.type) { LineType.Add -> "+" to Rc.mint; LineType.Del -> "−" to Rc.coral; LineType.Ctx -> " " to Rc.faint }
    LineBox(d, a, Modifier.fillMaxWidth().background(washFor(d.type))) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp)) {
            Num(d.oldNo); Num(d.newNo)
            Text(mark, style = RcType.mono10.copy(color = markColor), modifier = Modifier.width(12.dp))
            Text(code(l, ext), style = RcType.mono10.copy(color = if (d.type == LineType.Ctx) Rc.soft else Rc.text), modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun Num(n: Int?) =
    Text(n?.toString() ?: "", style = RcType.mono10.copy(color = Rc.faint), textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(30.dp).padding(end = 4.dp))

@Composable
private fun SplitRow(r: Pair<LineUi?, LineUi?>, ext: String, a: DiffActions) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        SplitSide(r.first, isLeft = true, ext, a, Modifier.weight(1f))
        Spacer(Modifier.width(1.dp).fillMaxHeight().background(Rc.hair))
        SplitSide(r.second, isLeft = false, ext, a, Modifier.weight(1f))
    }
}

@Composable
private fun SplitSide(l: LineUi?, isLeft: Boolean, ext: String, a: DiffActions, modifier: Modifier) {
    if (l == null) { Box(modifier.fillMaxHeight().background(Rc.raised)); return }
    val d = l.line
    LineBox(d, a, modifier.fillMaxHeight().background(washFor(d.type))) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp)) {
            Num(if (isLeft) d.oldNo else d.newNo)
            Text(code(l, ext), style = RcType.mono10.copy(color = if (d.type == LineType.Ctx) Rc.soft else Rc.text), modifier = Modifier.weight(1f))
        }
    }
}
