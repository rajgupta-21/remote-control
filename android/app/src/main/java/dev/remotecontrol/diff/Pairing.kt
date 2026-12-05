package dev.remotecontrol.diff

import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.Hunk
import dev.remotecontrol.model.LineType

/** One row of a side-by-side diff. */
data class Row(val left: DLine?, val right: DLine?)

/** Context pairs with itself; each run of removed lines pairs in order with the added lines that follow it. */
fun pairLines(h: Hunk): List<Row> {
    val out = ArrayList<Row>()
    var i = 0
    val ls = h.lines
    while (i < ls.size) {
        val l = ls[i]
        if (l.type == LineType.Ctx) { out += Row(l, l); i++; continue }
        val dels = ArrayList<DLine>(); val adds = ArrayList<DLine>()
        while (i < ls.size && ls[i].type == LineType.Del) dels += ls[i++]
        while (i < ls.size && ls[i].type == LineType.Add) adds += ls[i++]
        for (k in 0 until maxOf(dels.size, adds.size)) out += Row(dels.getOrNull(k), adds.getOrNull(k))
    }
    return out
}
