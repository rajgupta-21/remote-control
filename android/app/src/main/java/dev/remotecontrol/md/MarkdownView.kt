package dev.remotecontrol.md

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.knowledge.noteLinkTarget
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.rememberCopy
import dev.remotecontrol.ui.theme.JetBrainsMono
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** Only web addresses are tappable. Anything else (javascript:, intent:, file:) is shown as plain coloured text. */
private fun isWebUrl(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)

fun toneColor(t: Tone): Color = when (t) { Tone.Ok -> Rc.mint; Tone.Fail -> Rc.coral; Tone.Warn -> Rc.amber; Tone.Info -> Rc.sky }

private val PATH = Regex("^(?:[\\w@.~-]+(?:/[\\w@.~+-]+)+/?|[\\w-]+\\.(?:kt|kts|ts|tsx|js|jsx|json|md|py|go|rs|java|html|css|sql|yml|yaml|toml|sh|xml|gradle|lock))(?::\\d+(?:-\\d+)?)?$")

/** Plain text, with every status mark (tick, cross, warning, info) swapped for a coloured dot. */
private fun AnnotatedString.Builder.appendPlain(text: String) {
    var last = 0
    for (m in STATUS_MARK.findAll(text)) {
        append(text.substring(last, m.range.first))
        withStyle(SpanStyle(color = toneColor(toneOf(m.value)), fontWeight = FontWeight(600))) { append("\u25CF") }
        last = m.range.last + 1
    }
    append(text.substring(last))
}

/**
 * Spans as styled text. With [onPath], code spans that name a file in the project ([chatPath] against [cwd]) become
 * tappable links; everything else is unchanged.
 */
fun spansToAnnotated(spans: List<Span>, cwd: String = "", onNote: ((String) -> Unit)? = null, onPath: ((ChatPath) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    spans.forEach { s ->
        when (s) {
            is Span.Plain -> appendPlain(s.text)
            is Span.Bold -> withStyle(SpanStyle(fontWeight = FontWeight(600))) { appendPlain(s.text) }
            is Span.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendPlain(s.text) }
            is Span.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = Rc.faint)) { append(s.text) }
            is Span.Mark -> withStyle(SpanStyle(background = Rc.amber.copy(alpha = 0.28f))) { append(s.text) }
            is Span.Badge -> withStyle(SpanStyle(color = toneColor(s.tone), background = toneColor(s.tone).copy(alpha = 0.16f), fontWeight = FontWeight(600))) { append("\u00A0${s.text}\u00A0") }
            is Span.Code -> {
                val style = SpanStyle(fontFamily = JetBrainsMono, color = if (PATH.matches(s.text)) Rc.sky else Rc.accentHi, background = Rc.sunken, fontSize = RcType.mono11.fontSize)
                val ref = onPath?.let { chatPath(s.text, cwd) }
                if (ref != null) withLink(LinkAnnotation.Clickable("path", TextLinkStyles(style.copy(color = Rc.sky, textDecoration = TextDecoration.Underline))) { onPath(ref) }) { append(s.text) }
                else withStyle(style) { append(s.text) }
            }
            is Span.Link ->
                if (onNote != null && noteLinkTarget(s.url) != null) {
                    val target = noteLinkTarget(s.url)!!
                    withLink(LinkAnnotation.Clickable("note", TextLinkStyles(SpanStyle(color = Rc.accentHi, textDecoration = TextDecoration.Underline))) { onNote(target) }) { append(s.text) }
                } else if (isWebUrl(s.url)) withLink(LinkAnnotation.Url(s.url, TextLinkStyles(SpanStyle(color = Rc.accentHi, textDecoration = TextDecoration.Underline)))) { append(s.text) }
                else withStyle(SpanStyle(color = Rc.accentHi)) { append(s.text) }
        }
    }
}

/** [spansToAnnotated] with the chat's path opener, if this text is inside the chat. */
@Composable
private fun ann(spans: List<Span>): AnnotatedString {
    val o = LocalPathOpener.current
    return spansToAnnotated(spans, o?.cwd ?: "", LocalNoteOpener.current, o?.open)
}

@Composable
fun MarkdownView(text: String, modifier: Modifier = Modifier, color: Color = Rc.text) {
    val blocks = remember(text) { parseMarkdown(text) }
    Blocks(blocks, RcType.body12_5.copy(color = color), modifier)
}

@Composable
private fun Blocks(blocks: List<MdBlock>, style: TextStyle, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEachIndexed { idx, b ->
            when (b) {
                is MdBlock.Para -> Text(ann(b.spans), style = style)
                is MdBlock.Heading -> Text(
                    ann(b.spans),
                    style = when (b.level) { 1 -> RcType.sheet16; 2 -> RcType.head14; else -> RcType.label13 }.copy(color = style.color),
                    modifier = Modifier.padding(top = if (idx == 0) 0.dp else 6.dp),
                )
                // mermaid / dot / plain "A -> B" blocks are drawn as a diagram; anything else stays code
                is MdBlock.Code -> CodeOrGraph(b.lang, b.text) { CodeBlock(b.lang, b.text) }
                is MdBlock.Bullet -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    b.items.forEach { Row { Text("•  ", style = style.copy(color = Rc.faint)); Text(ann(it), style = style, modifier = Modifier.weight(1f)) } }
                }
                is MdBlock.Numbered -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    b.items.forEachIndexed { i, it ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.size(20.dp).clip(CircleShape).background(Rc.accentWash), contentAlignment = Alignment.Center) {
                                Text("${i + 1}", style = RcType.tiny11.copy(color = Rc.accentHi, fontWeight = FontWeight(600)))
                            }
                            Text(ann(it), style = style, modifier = Modifier.weight(1f).padding(top = 1.dp))
                        }
                    }
                }
                is MdBlock.Tasks -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { b.items.forEach { TaskRow(it, style) } }
                is MdBlock.Status -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    b.items.forEach { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Dot(toneColor(it.tone)); Text(ann(it.spans), style = style, modifier = Modifier.weight(1f)) } }
                }
                is MdBlock.Facts -> FactsView(b, style)
                is MdBlock.Details -> DetailsView(b, style)
                is MdBlock.Table -> TableView(b, style)
                is MdBlock.Callout -> CalloutView(b, style)
                MdBlock.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(Rc.hair))
            }
        }
    }
}

/** The small coloured bullet that stands in for a tick, cross or warning sign. */
@Composable
private fun Dot(color: Color) = Box(Modifier.padding(top = 5.dp).size(8.dp).clip(CircleShape).background(color))

@Composable
private fun TaskRow(t: TaskItem, style: TextStyle) {
    val shape = RoundedCornerShape(4.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.padding(top = 2.dp).size(15.dp).clip(shape).background(if (t.done) Rc.mint else Color.Transparent).border(1.5.dp, if (t.done) Rc.mint else Rc.faint, shape),
            contentAlignment = Alignment.Center,
        ) { if (t.done) Text("\u2713", style = RcType.tiny11.copy(color = Rc.base, fontWeight = FontWeight(700))) }
        Text(ann(t.spans), style = if (t.done) style.copy(color = Rc.soft) else style, modifier = Modifier.weight(1f))
    }
}

/** `**Label:** value` lines as a small card: the label on the left, its value on the right. */
@Composable
private fun FactsView(f: MdBlock.Facts, style: TextStyle) {
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, Rc.hair, shape).testTag("md-facts")) {
        f.items.forEachIndexed { i, fact ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Rc.hair))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(ann(fact.label), style = style.copy(color = Rc.soft, fontWeight = FontWeight(600)), modifier = Modifier.weight(0.34f))
                Text(ann(fact.value), style = style, modifier = Modifier.weight(0.66f))
            }
        }
    }
}

/** A section that starts closed: tap the title to open it. Good for long logs and side details. */
@Composable
private fun DetailsView(d: MdBlock.Details, style: TextStyle) {
    var open by remember(d) { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, Rc.hair, shape).testTag("md-details")) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (open) "\u25BE" else "\u25B8", style = style.copy(color = Rc.faint))
            Text(ann(d.summary), style = style.copy(fontWeight = FontWeight(600)), modifier = Modifier.weight(1f))
        }
        if (open) Blocks(d.body, style, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
    }
}

private class CalloutLook(val bar: Color, val wash: Color, val label: String?)

private fun lookOf(kind: CalloutKind) = when (kind) {
    CalloutKind.Note -> CalloutLook(Rc.sky, Rc.sky.copy(alpha = 0.12f), "Note")
    CalloutKind.Tip -> CalloutLook(Rc.mint, Rc.mintWash, "Tip")
    CalloutKind.Important -> CalloutLook(Rc.accent, Rc.accentWash, "Important")
    CalloutKind.Warning -> CalloutLook(Rc.amber, Rc.amberWash, "Warning")
    CalloutKind.Caution -> CalloutLook(Rc.coral, Rc.coralWash, "Caution")
    CalloutKind.Quote -> CalloutLook(Rc.faint, Rc.sunken, null)
}

/** A highlighted box with a coloured edge: for notes, tips, warnings and quotes. */
@Composable
private fun CalloutView(c: MdBlock.Callout, style: TextStyle) {
    val look = lookOf(c.kind)
    val edge = 3.dp
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(look.wash).testTag("callout")
            .drawBehind { drawRect(look.bar, size = Size(edge.toPx(), size.height)) } // the coloured edge, drawn so it needs no size measuring
            .padding(start = edge + 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        look.label?.let { Text(it, style = RcType.tiny11.copy(color = look.bar, fontWeight = FontWeight(600))) }
        Blocks(c.body, style)
    }
}

private fun plainLength(spans: List<Span>) = spans.sumOf {
    when (it) { is Span.Plain -> it.text.length; is Span.Bold -> it.text.length; is Span.Italic -> it.text.length; is Span.Strike -> it.text.length; is Span.Mark -> it.text.length; is Span.Badge -> it.text.length + 2; is Span.Code -> it.text.length; is Span.Link -> it.text.length }
}

/** One width per column, from its longest cell, so every row lines up. Long text wraps inside its cell. */
private fun columnWidths(t: MdBlock.Table, scale: Float): List<Dp> = t.header.indices.map { c ->
    val longest = maxOf(plainLength(t.header[c]), t.rows.maxOfOrNull { plainLength(it[c]) } ?: 0)
    (longest * 6.8f * scale + 28f).coerceIn(76f, 240f).dp
}

/** A table: bold header, light stripes, columns sized to their content, scrolls sideways if it is wider than the screen. */
@Composable
private fun TableView(t: MdBlock.Table, style: TextStyle) {
    val scale = Rc.textScale
    val widths = remember(t, scale) { columnWidths(t, scale) }
    val total = widths.fold(0.dp) { a, w -> a + w }
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.clip(shape).border(1.dp, Rc.hair, shape).testTag("md-table")) {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            Column(Modifier.width(total)) {
                TableRow(t.header, widths, t.aligns, style.copy(fontWeight = FontWeight(600)), Rc.raised2)
                t.rows.forEachIndexed { r, row ->
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Rc.hair))
                    TableRow(row, widths, t.aligns, style, if (r % 2 == 1) Rc.raised else Color.Transparent)
                }
            }
        }
    }
}

@Composable
private fun TableRow(cells: List<List<Span>>, widths: List<Dp>, aligns: List<Align>, style: TextStyle, bg: Color) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(bg)) {
        cells.forEachIndexed { c, spans ->
            val align = when (aligns.getOrNull(c)) { Align.Center -> TextAlign.Center; Align.End -> TextAlign.End; else -> TextAlign.Start }
            Box(Modifier.width(widths[c]).fillMaxHeight().padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(ann(spans), style = style.copy(textAlign = align), modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private val DIFF_LANGS = setOf("diff", "patch")

/** Colours a diff line by line: added lines green, removed lines red, `@@` headers blue. */
private fun diffText(code: String): AnnotatedString = buildAnnotatedString {
    code.split('\n').forEachIndexed { i, line ->
        if (i > 0) append('\n')
        when {
            line.startsWith("+++") || line.startsWith("---") -> withStyle(SpanStyle(color = Rc.soft)) { append(line) }
            line.startsWith("+") -> withStyle(SpanStyle(color = Rc.mint, background = Rc.mintWash)) { append(line) }
            line.startsWith("-") -> withStyle(SpanStyle(color = Rc.coral, background = Rc.coralWash)) { append(line) }
            line.startsWith("@@") -> withStyle(SpanStyle(color = Rc.sky)) { append(line) }
            else -> append(line)
        }
    }
}

/** A code block: shows its language, scrolls sideways, colours diffs, and has a copy icon that copies the exact code. */
@Composable
private fun CodeBlock(lang: String, code: String) {
    val copy = rememberCopy()
    val shown = remember(lang, code) { if (lang.lowercase() in DIFF_LANGS) diffText(code) else AnnotatedString(code) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken)) {
        Column(Modifier.weight(1f)) {
            if (lang.isNotBlank()) Text(lang, style = RcType.tiny11.copy(color = Rc.faint), modifier = Modifier.padding(start = 10.dp, top = 8.dp))
            Text(
                shown, style = RcType.mono11, softWrap = false,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
            )
        }
        IconBtn(R.drawable.ic_copy, "Copy code", { copy(code) }, Modifier.testTag("code-copy"), tint = Rc.faint)
    }
}
