package dev.remotecontrol.md

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.rememberCopy
import dev.remotecontrol.ui.theme.JetBrainsMono
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

fun spansToAnnotated(spans: List<Span>): AnnotatedString = buildAnnotatedString {
    spans.forEach { s ->
        when (s) {
            is Span.Plain -> append(s.text)
            is Span.Bold -> withStyle(SpanStyle(fontWeight = FontWeight(600))) { append(s.text) }
            is Span.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.text) }
            is Span.Code -> withStyle(SpanStyle(fontFamily = JetBrainsMono, color = Rc.accentHi, fontSize = RcType.mono11.fontSize)) { append(s.text) }
            is Span.Link -> withStyle(SpanStyle(color = Rc.accentHi)) { append(s.text) }
        }
    }
}

@Composable
fun MarkdownView(text: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = Rc.text) {
    val blocks = remember(text) { parseMarkdown(text) }
    val style = RcType.body12_5.copy(color = color)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Para -> Text(spansToAnnotated(b.spans), style = style)
                is MdBlock.Heading -> Text(spansToAnnotated(b.spans), style = style.copy(fontWeight = FontWeight(600)))
                is MdBlock.Code -> CodeBlock(b.text)
                is MdBlock.Bullet -> Column { b.items.forEach { Row { Text("•  ", style = style.copy(color = Rc.faint)); Text(spansToAnnotated(it), style = style) } } }
                is MdBlock.Numbered -> Column { b.items.forEachIndexed { i, it -> Row { Text("${i + 1}.  ", style = style.copy(color = Rc.faint)); Text(spansToAnnotated(it), style = style) } } }
            }
        }
    }
}

/** A code block: scrolls sideways, with a copy icon that copies the exact code. */
@Composable
private fun CodeBlock(code: String) {
    val copy = rememberCopy()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken)) {
        Text(
            code, style = RcType.mono11, softWrap = false,
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(10.dp),
        )
        IconBtn(R.drawable.ic_copy, "Copy code", { copy(code) }, Modifier.testTag("code-copy"), tint = Rc.faint)
    }
}
