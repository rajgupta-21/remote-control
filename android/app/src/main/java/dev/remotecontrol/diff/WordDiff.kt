package dev.remotecontrol.diff

private const val MAX_CHARS = 500
private const val MAX_TOKENS = 200

private fun tokenize(s: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        var j = i + 1
        when {
            c.isLetterOrDigit() || c == '_' -> while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '_')) j++
            c.isWhitespace() -> while (j < s.length && s[j].isWhitespace()) j++
        }
        out += i until j
        i = j
    }
    return out
}

private fun merge(rs: List<IntRange>): List<IntRange> {
    val out = ArrayList<IntRange>()
    for (r in rs) {
        val last = out.lastOrNull()
        if (last != null && last.last + 1 >= r.first) out[out.lastIndex] = last.first..maxOf(last.last, r.last) else out += r
    }
    return out
}

/**
 * Which characters changed between a removed and an added line: token-level LCS (words, punctuation, spaces).
 * Very long lines are marked whole rather than spending time on them.
 */
fun wordDiff(old: String, new: String): Pair<List<IntRange>, List<IntRange>> {
    if (old == new) return emptyList<IntRange>() to emptyList()
    val a = tokenize(old); val b = tokenize(new)
    if (old.length > MAX_CHARS || new.length > MAX_CHARS || a.size > MAX_TOKENS || b.size > MAX_TOKENS) {
        return listOf(old.indices).filter { !it.isEmpty() } to listOf(new.indices).filter { !it.isEmpty() }
    }
    val ta = a.map { old.substring(it) }; val tb = b.map { new.substring(it) }
    val dp = Array(ta.size + 1) { IntArray(tb.size + 1) }
    for (i in ta.indices.reversed()) for (j in tb.indices.reversed()) {
        dp[i][j] = if (ta[i] == tb[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
    }
    val ka = BooleanArray(ta.size); val kb = BooleanArray(tb.size)
    var i = 0; var j = 0
    while (i < ta.size && j < tb.size) {
        when {
            ta[i] == tb[j] -> { ka[i] = true; kb[j] = true; i++; j++ }
            dp[i + 1][j] >= dp[i][j + 1] -> i++
            else -> j++
        }
    }
    val changedA = a.filterIndexed { k, _ -> !ka[k] }
    val changedB = b.filterIndexed { k, _ -> !kb[k] }
    return merge(changedA) to merge(changedB)
}
