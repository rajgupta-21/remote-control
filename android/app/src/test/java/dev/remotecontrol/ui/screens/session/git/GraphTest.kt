package dev.remotecontrol.ui.screens.session.git

import dev.remotecontrol.model.LogCommit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphTest {
    private fun c(sha: String, vararg parents: String) = LogCommit(sha, parents.toList(), "a", 0, sha)

    @Test fun linearHistoryStaysInLaneZero() {
        val rows = layoutGraph(listOf(c("c", "b"), c("b", "a"), c("a")))
        assertEquals(listOf(0, 0, 0), rows.map { it.lane })
        assertEquals(listOf(0 to 0), rows[0].edges)
        assertTrue(rows[2].edges.isEmpty())
    }

    @Test fun aMergeOpensALaneAndClosesItAtTheForkPoint() {
        val rows = layoutGraph(listOf(c("m", "a", "b"), c("a", "r"), c("b", "r"), c("r")))
        assertEquals(listOf(0, 0, 1, 0), rows.map { it.lane })
        assertTrue((0 to 1) in rows[0].edges)
        assertEquals(2, rows[0].lanes)
        assertFalse(rows[3].edges.any { it.first == 1 || it.second == 1 })
    }

    @Test fun twoBranchTipsGetTheirOwnLanes() {
        val rows = layoutGraph(listOf(c("x", "r"), c("y", "r"), c("r")))
        assertEquals(listOf(0, 1, 0), rows.map { it.lane })
    }

    @Test fun fixALaneEndingAtAForkPointIsRecorded() {
        val rows = layoutGraph(listOf(c("x", "r"), c("y", "r"), c("r")))
        assertEquals(listOf(1), rows[2].ends)
        assertTrue(rows[0].ends.isEmpty())
    }
}
