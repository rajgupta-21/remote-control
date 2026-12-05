package dev.remotecontrol.diff

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import dev.remotecontrol.model.Tok
import dev.remotecontrol.model.TokKind
import dev.remotecontrol.ui.theme.Rc

private val C_LIKE = setOf("kt", "kts", "ts", "tsx", "js", "jsx", "mjs", "go", "rs", "java", "swift", "c", "cpp", "h", "cs", "json")
private val HASH = setOf("py", "sh", "bash", "zsh", "rb", "yml", "yaml", "toml")

private val KEYWORDS: Map<String, Set<String>> = run {
    val js = "const let var function return if else for while do switch case break continue new class extends import export from default async await try catch finally throw typeof instanceof interface type enum implements public private protected static readonly true false null undefined this super of in".split(' ').toSet()
    val kt = "val var fun return if else when for while do class object interface data sealed enum import package private public internal protected override open abstract suspend true false null this super is in as by try catch finally throw companion const lateinit".split(' ').toSet()
    val py = "def return if elif else for while class import from as with try except finally raise lambda pass break continue and or not is in None True False self async await yield global".split(' ').toSet()
    val go = "func return if else for range switch case default package import var const type struct interface map chan go defer select break continue nil true false".split(' ').toSet()
    val rs = "fn let mut return if else for while loop match struct enum impl trait use mod pub crate self Self true false as in ref move async await where const static".split(' ').toSet()
    val java = "class interface enum extends implements public private protected static final void return if else for while do switch case break continue new try catch finally throw throws import package true false null this super".split(' ').toSet()
    val sh = "if then else elif fi for in do done while case esac function return export local echo".split(' ').toSet()
    val json = "true false null".split(' ').toSet()
    mapOf("ts" to js, "tsx" to js, "js" to js, "jsx" to js, "mjs" to js, "kt" to kt, "kts" to kt, "py" to py, "go" to go, "rs" to rs, "java" to java, "sh" to sh, "bash" to sh, "zsh" to sh, "json" to json)
}

/** Pure tokenizer: keyword / number / string / comment ranges for one line. Unknown extensions → no tokens. */
fun tokens(line: String, ext: String): List<Tok> {
    val e = ext.lowercase()
    if (e !in C_LIKE && e !in HASH && e !in KEYWORDS) return emptyList()
    val kw = KEYWORDS[e] ?: emptySet()
    val out = ArrayList<Tok>()
    var i = 0
    while (i < line.length) {
        val c = line[i]
        if ((e in C_LIKE && line.startsWith("//", i)) || (e in HASH && c == '#')) { out += Tok(TokKind.Comment, i, line.length); break }
        if (c == '"' || c == '\'' || c == '`') {
            var j = i + 1
            while (j < line.length && line[j] != c) { if (line[j] == '\\') j++; j++ }
            val end = minOf(j + 1, line.length)
            out += Tok(TokKind.Str, i, end); i = end; continue
        }
        if (c.isDigit() && (i == 0 || !line[i - 1].isLetterOrDigit() && line[i - 1] != '_')) {
            var j = i
            while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '.')) j++
            out += Tok(TokKind.Number, i, j); i = j; continue
        }
        if (c.isLetter() || c == '_') {
            var j = i
            while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_')) j++
            val word = line.substring(i, j)
            var k = j
            while (k < line.length && line[k] == ' ') k++
            when {
                word in kw -> out += Tok(TokKind.Keyword, i, j)
                e in C_LIKE && k < line.length && line[k] == '(' -> out += Tok(TokKind.Function, i, j)
                e in C_LIKE && word[0].isUpperCase() && word.any { it.isLowerCase() } -> out += Tok(TokKind.Type, i, j)
            }
            i = j; continue
        }
        i++
    }
    return out
}

fun highlight(line: String, ext: String): AnnotatedString = buildAnnotatedString {
    append(line)
    tokens(line, ext).forEach { t ->
        val color = when (t.kind) {
            TokKind.Keyword -> Rc.keyword; TokKind.Number -> Rc.synNumber; TokKind.Str -> Rc.synString
            TokKind.Comment -> Rc.faint; TokKind.Function -> Rc.synFunction; TokKind.Type -> Rc.synType
        }
        addStyle(SpanStyle(color = color, fontStyle = if (t.kind == TokKind.Comment) androidx.compose.ui.text.font.FontStyle.Italic else null), t.start, t.end)
    }
}
