package dev.remotecontrol.ui.screens.session.git

import dev.remotecontrol.model.LogCommit

/** One history row: the commit's [lane], how many lanes are drawn, and line segments from this row to the next. */
data class GraphRow(val lane: Int, val lanes: Int, val edges: List<Pair<Int, Int>>, val ends: List<Int> = emptyList())

/**
 * Lane assignment for a topo-ordered page: a commit takes the lane waiting for it (else the first free one), its first
 * parent inherits that lane, other parents get lanes of their own; lanes that waited for the same commit end here.
 */
fun layoutGraph(commits: List<LogCommit>): List<GraphRow> {
    val lanes = ArrayList<String?>()
    fun free(): Int = lanes.indexOf(null).takeIf { it >= 0 } ?: run { lanes += null; lanes.lastIndex }
    return commits.map { c ->
        var lane = lanes.indexOf(c.sha)
        if (lane < 0) lane = free()
        val ends = lanes.indices.filter { j -> j != lane && lanes[j] == c.sha }
        ends.forEach { lanes[it] = null }
        val width = lanes.size
        lanes[lane] = c.parents.firstOrNull()
        val edges = ArrayList<Pair<Int, Int>>()
        for (j in lanes.indices) if (j != lane && lanes[j] != null) edges += j to j
        if (lanes[lane] != null) edges += lane to lane
        for (p in c.parents.drop(1)) {
            val k = lanes.indexOf(p).takeIf { it >= 0 } ?: free().also { lanes[it] = p }
            edges += lane to k
        }
        while (lanes.isNotEmpty() && lanes.last() == null) lanes.removeAt(lanes.lastIndex)
        GraphRow(lane, maxOf(width, lanes.size, lane + 1), edges.sortedBy { it.first * 100 + it.second }, ends)
    }
}
