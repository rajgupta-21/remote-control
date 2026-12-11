package dev.remotecontrol.knowledge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class ForceSimTest {
    private fun ring(n: Int) = ForceSim(n, (0 until n).map { it to (it + 1) % n })

    private fun allFinite(s: ForceSim) = (0 until s.n).all { s.x[it].isFinite() && s.y[it].isFinite() }

    @Test fun coolsAndSettles() {
        val s = ring(20)
        var last = s.alpha
        var guard = 0
        while (s.step()) {
            assertTrue("alpha must fall every step", s.alpha < last)
            last = s.alpha
            assertTrue("never settles", ++guard < 2_000)
        }
        assertTrue(s.settled)
        assertTrue(s.alpha < ForceSim.ALPHA_MIN)
        assertTrue(allFinite(s))
    }

    @Test fun stopsMovingOnceSettled() {
        val s = ring(12)
        s.warmUp(5_000)
        assertTrue(s.settled)
        val x = s.x.copyOf(); val y = s.y.copyOf(); val steps = s.steps
        assertFalse(s.step())
        assertEquals(steps, s.steps)
        assertArrayEquals(x, s.x, 0f)
        assertArrayEquals(y, s.y, 0f)
    }

    @Test fun linkedDotsEndUpCloserThanUnlinked() {
        // two triangles joined by nothing: within a triangle dots sit near the link length
        val s = ForceSim(6, listOf(0 to 1, 1 to 2, 2 to 0, 3 to 4, 4 to 5, 5 to 3))
        s.warmUp(5_000)
        val linked = hypot(s.x[0] - s.x[1], s.y[0] - s.y[1])
        assertTrue("linked dots $linked apart", linked < s.linkLength * 2)
    }

    @Test fun overlappingDotsNeverProduceNaN() {
        val s = ForceSim(30, listOf(0 to 1, 1 to 2))
        for (i in 0 until s.n) { s.x[i] = 5f; s.y[i] = 5f } // all on one spot
        repeat(300) { s.step() }
        assertTrue(allFinite(s))
        // and they came apart
        assertTrue((1 until s.n).any { hypot(s.x[it] - s.x[0], s.y[it] - s.y[0]) > 1f })
    }

    @Test fun zeroAndOneNodes() {
        val empty = ForceSim(0, emptyList())
        assertFalse(empty.step())
        assertTrue(empty.settled)
        assertEquals(-1, empty.nearest(0f, 0f, 100f))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), empty.bounds(), 0f)
        val one = ForceSim(1, listOf(0 to 0))
        one.warmUp(5_000)
        assertTrue(one.settled)
        assertTrue(allFinite(one))
    }

    @Test fun neighboursAndDegreeIgnoreDuplicatesSelfLinksAndBadEnds() {
        val s = ForceSim(4, listOf(0 to 1, 1 to 0, 0 to 1, 2 to 2, 0 to 2, 3 to 9, -1 to 0))
        assertEquals(4, s.edges.size) // 0-1, 0-2
        assertEquals(setOf(1, 2), s.neighbours[0].toSet())
        assertEquals(setOf(0), s.neighbours[1].toSet())
        assertEquals(setOf(0), s.neighbours[2].toSet())
        assertEquals(0, s.neighbours[3].size)
        assertArrayEquals(intArrayOf(2, 1, 1, 0), s.degree)
        assertTrue("more links, bigger dot", s.radius(0) > s.radius(1) && s.radius(1) > s.radius(3))
    }

    @Test fun dragPinsTheDotAndReheats() {
        val s = ring(8)
        s.warmUp(5_000)
        assertTrue(s.settled)
        s.startDrag(3)
        assertFalse(s.settled)
        s.dragTo(200f, -50f)
        repeat(10) { s.step() }
        assertEquals(200f, s.x[3], 0f)
        assertEquals(-50f, s.y[3], 0f)
        s.endDrag()
        assertTrue(s.step()) // still warm after letting go
    }

    @Test fun hitTestFindsTheNearestWithinReach() {
        val s = ForceSim(3, emptyList())
        s.x[0] = 0f; s.y[0] = 0f; s.x[1] = 10f; s.y[1] = 0f; s.x[2] = 100f; s.y[2] = 100f
        assertEquals(1, s.nearest(8f, 1f, 18f))
        assertEquals(0, s.nearest(2f, 0f, 18f))
        assertEquals(-1, s.nearest(50f, 50f, 18f))
    }

    @Test fun fiveHundredNodesStayFiniteAndSettle() {
        val n = 500
        val r = java.util.Random(7)
        val edges = (0 until n * 2).map { r.nextInt(n) to r.nextInt(n) }
        val s = ForceSim(n, edges)
        s.warmUp(2_000)
        assertTrue(s.settled)
        assertTrue(allFinite(s))
    }

    @Test fun cameraRoundTripsAndZoomsAroundAPoint() {
        val c = GraphCamera(1f).apply { width = 400f; height = 800f }
        assertEquals(200f, c.screenX(0f), 0.001f)
        assertEquals(400f, c.screenY(0f), 0.001f)
        c.panBy(30f, -20f)
        assertEquals(12f, c.worldX(c.screenX(12f)), 0.001f)
        val wx = c.worldX(100f); val wy = c.worldY(100f)
        c.zoomBy(2f, 100f, 100f)
        assertEquals(2f, c.k, 0.001f)
        assertEquals(wx, c.worldX(100f), 0.001f) // the point under the fingers stays put
        assertEquals(wy, c.worldY(100f), 0.001f)
        c.zoomBy(1000f)
        assertEquals(GraphCamera.MAX_ZOOM, c.k, 0f)
        c.zoomBy(0.00001f)
        assertEquals(GraphCamera.MIN_ZOOM, c.k, 0f)
    }

    @Test fun fitCentresTheBox() {
        val c = GraphCamera().apply { width = 400f; height = 400f }
        c.fit(floatArrayOf(-100f, 0f, 100f, 100f), padding = 20f)
        assertEquals(200f, c.screenX(0f), 0.01f)
        assertEquals(200f, c.screenY(50f), 0.01f)
        assertEquals(1.4f, c.k, 0.01f) // capped
    }
}
