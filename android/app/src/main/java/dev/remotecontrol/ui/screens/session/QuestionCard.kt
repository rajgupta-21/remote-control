package dev.remotecontrol.ui.screens.session

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.remotecontrol.model.QField
import dev.remotecontrol.model.Question
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.theme.Motion
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The pick that stands for "Type something…". */
const val CUSTOM = "\u0000custom"

/** What the user chose for one question so far. */
data class QAnswer(val picks: Set<String> = emptySet(), val custom: String = "")

fun answered(f: QField, a: QAnswer?): Boolean {
    a ?: return false
    val real = a.picks.any { it != CUSTOM }
    val typed = CUSTOM in a.picks && a.custom.isNotBlank()
    return real || typed
}

/** The form values the daemon hands back to the agent: option values, plus typed text in the companion field. */
fun answerValues(fields: List<QField>, answers: Map<String, QAnswer>): JsonObject {
    val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
    for (f in fields) {
        val a = answers[f.key] ?: continue
        val picks = f.options.map { it.value }.filter { it in a.picks }
        val typed = a.custom.trim().takeIf { CUSTOM in a.picks && it.isNotEmpty() }
        if (f.multi) { if (picks.isNotEmpty()) out[f.key] = JsonArray(picks.map { JsonPrimitive(it) }) }
        else picks.firstOrNull()?.let { out[f.key] = JsonPrimitive(it) }
        if (typed != null) out[f.customKey ?: f.key] = JsonPrimitive(typed)
    }
    return JsonObject(out)
}

/** A lone single-choice question is answered by tapping an option (no extra Submit). */
fun sendsOnTap(fields: List<QField>) = fields.size == 1 && !fields[0].multi

/** The agent's closing paragraph when it is a question (plain-text questions from any agent); else null. */
fun trailingQuestion(text: String): String? {
    if (text.trimEnd().endsWith("```")) return null
    val last = text.trim().split(Regex("\n\\s*\n")).lastOrNull()?.trim() ?: return null
    if (!last.endsWith("?") || last.startsWith("```")) return null
    // Keep only the sentence(s) that ask: from the last sentence end before the question.
    val cut = Regex("(?<=[.!])\\s+").split(last).lastOrNull { it.isNotBlank() }?.trim() ?: last
    return cut.takeIf { it.endsWith("?") }
}

/**
 * Claude-style question picker: numbered options with descriptions, a `❯` marker on the choice, "Type something…"
 * for a free answer, `[ ]`/`[✓]` for pick-any questions, tabs + a review step when there are several questions.
 * [onAnswer] null = skipped.
 */
@Composable
fun QuestionCard(q: Question, agent: String, onAnswer: (JsonObject?) -> Unit) {
    val fields = q.fields
    var step by remember(q.requestId) { mutableIntStateOf(0) }
    var answers by remember(q.requestId) { mutableStateOf(mapOf<String, QAnswer>()) }
    var done by remember(q.requestId) { mutableStateOf(false) }
    val noAnim = dev.remotecontrol.ui.components.animationsOff()
    val review = fields.size > 1 && step >= fields.size
    fun finish(v: JsonObject?) { if (!done) { done = true; onAnswer(v) } }
    fun set(f: QField, a: QAnswer) { answers = answers + (f.key to a) }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("question-card")
            .clip(RoundedCornerShape(18.dp)).background(Rc.raised)
            .drawBehind { drawRect(Rc.accent, Offset.Zero, androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(Rc.accentWash), contentAlignment = Alignment.Center) {
                Text("?", style = RcType.tiny11.copy(color = Rc.accentHi, fontWeight = FontWeight.Bold))
            }
            Text("$agent is asking", style = RcType.tiny11.copy(color = Rc.accentHi, fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
            Text("Skip", style = RcType.tiny11.copy(color = Rc.soft), modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { finish(null) }.padding(horizontal = 8.dp, vertical = 4.dp))
        }
        if (fields.size > 1) {
            Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fields.forEachIndexed { i, f ->
                    QTab((if (answered(f, answers[f.key])) "☑ " else "☐ ") + (f.header ?: "Question ${i + 1}"), on = step == i) { step = i }
                }
                QTab("✓ Submit", on = review, enabled = fields.all { answered(it, answers[it.key]) }) { step = fields.size }
            }
        }
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                if (noAnim) fadeIn(snap()) togetherWith fadeOut(snap())
                else {
                    val dir = if (targetState > initialState) 1 else -1
                    (fadeIn(tween(Motion.SLOW, easing = FastOutSlowInEasing)) + slideInHorizontally(tween(Motion.SLOW, easing = FastOutSlowInEasing)) { dir * it / 8 }) togetherWith
                        (fadeOut(tween(Motion.MED, easing = FastOutSlowInEasing)) + slideOutHorizontally(tween(Motion.MED, easing = FastOutSlowInEasing)) { -dir * it / 8 })
                }
            },
            label = "question-step",
        ) { s ->
            Column(Modifier.padding(top = 10.dp).verticalScroll(rememberScrollState())) {
                if (fields.size > 1 && s >= fields.size) {
                    Text("Review your answers", style = RcType.body13.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
                    fields.forEach { f ->
                        val a = answers[f.key]
                        val shown = listOfNotNull(
                            f.options.filter { a?.picks?.contains(it.value) == true }.joinToString(", ") { it.label }.ifEmpty { null },
                            a?.custom?.trim()?.takeIf { CUSTOM in a.picks && it.isNotEmpty() },
                        ).joinToString(", ")
                        Text(f.header ?: f.question, style = RcType.tiny11.copy(color = Rc.soft), modifier = Modifier.padding(top = 10.dp))
                        Text(shown, style = RcType.body13.copy(color = Rc.text))
                    }
                    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Cancel", style = RcType.label13.copy(color = Rc.soft), modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Rc.raised2).clickable { finish(null) }.padding(horizontal = 16.dp, vertical = 11.dp))
                        RcButton("Submit answers", modifier = Modifier.weight(1f)) { finish(answerValues(fields, answers)) }
                    }
                } else {
                    val f = fields.getOrNull(s) ?: return@Column
                    val a = answers[f.key] ?: QAnswer()
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(f.question, style = RcType.body13.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f, fill = false))
                        if (f.multi) Text("  Pick any", style = RcType.tiny11.copy(color = Rc.soft))
                    }
                    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        f.options.forEachIndexed { i, o ->
                            val on = o.value in a.picks
                            QOptionRow(f.multi, on, "${i + 1}. ${o.label}", o.description) {
                                if (f.multi) set(f, a.copy(picks = if (on) a.picks - o.value else a.picks + o.value))
                                else {
                                    val next = QAnswer(setOf(o.value))
                                    set(f, next)
                                    when {
                                        sendsOnTap(fields) -> finish(answerValues(fields, mapOf(f.key to next)))
                                        fields.size > 1 -> step = s + 1
                                    }
                                }
                            }
                        }
                        val customOn = CUSTOM in a.picks
                        QOptionRow(f.multi, customOn, "${f.options.size + 1}. Type something…", null) {
                            set(f, if (f.multi) a.copy(picks = if (customOn) a.picks - CUSTOM else a.picks + CUSTOM) else a.copy(picks = setOf(CUSTOM)))
                        }
                        if (customOn) {
                            BasicTextField(
                                a.custom, { set(f, a.copy(custom = it)) }, textStyle = RcType.body13.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent),
                                modifier = Modifier.fillMaxWidth().padding(start = 28.dp, top = 4.dp).testTag("q-custom-${f.key}")
                                    .clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(10.dp),
                                decorationBox = { inner -> if (a.custom.isEmpty()) Text("Your answer", style = RcType.body13.copy(color = Rc.faint)); inner() },
                            )
                        }
                    }
                    val ok = answered(f, answers[f.key])
                    when {
                        fields.size > 1 -> RcButton("Next", modifier = Modifier.fillMaxWidth().padding(top = 12.dp), enabled = ok) { step = s + 1 }
                        f.multi -> RcButton("Submit", modifier = Modifier.fillMaxWidth().padding(top = 12.dp), enabled = ok) { finish(answerValues(fields, answers)) }
                        CUSTOM in a.picks -> RcButton("Send", modifier = Modifier.fillMaxWidth().padding(top = 12.dp), enabled = ok) { finish(answerValues(fields, answers)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun QTab(label: String, on: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val bg by animateColorAsState(if (on) Rc.accentWash else Rc.raised2, tween(Motion.MED), label = "tab")
    Text(
        label, style = RcType.tiny11.copy(color = when { on -> Rc.accentHi; enabled -> Rc.soft; else -> Rc.faint }),
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** `❯ 1. Redis` / `  2. SQLite` (single) or `[✓] 1. Unit tests` (multi), with the description indented below. */
@Composable
private fun QOptionRow(multi: Boolean, on: Boolean, label: String, description: String?, onClick: () -> Unit) {
    val bg by animateColorAsState(if (on) Rc.accentWash else Rc.raised, tween(Motion.MED), label = "opt-bg")
    val fg by animateColorAsState(if (on) Rc.accentHi else Rc.text, tween(Motion.MED), label = "opt-fg")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg)
            .clickable(role = if (multi) Role.Checkbox else Role.RadioButton, onClick = onClick).padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Text(if (!multi && on) "❯" else "", style = RcType.body13.copy(color = Rc.accentHi, fontWeight = FontWeight.Bold), modifier = Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(if (multi) (if (on) "[✓] " else "[ ] ") + label else label, style = RcType.body13.copy(color = fg, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal))
            description?.let { Text(it, style = RcType.small11_5.copy(color = Rc.soft), modifier = Modifier.padding(start = if (multi) 28.dp else 16.dp, top = 1.dp)) }
        }
    }
}
