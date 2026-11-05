package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The auto keystone on p1's real measurement (Kinect, 2026-11-05 22:10, keystone 0,0,0,0,132,1,136,0; data spike camkey ck8/k1.json). */
class AutoAlignTest {
    private val dots = listOf(
        Triple(90.0, 90.0, doubleArrayOf(-1.5312, 0.0246, 3.7008)),
        Triple(338.6, 90.0, doubleArrayOf(-1.0790, 0.0331, 3.7215)),
        Triple(587.1, 90.0, doubleArrayOf(-0.5981, 0.0319, 3.7307)),
        Triple(835.7, 90.0, doubleArrayOf(-0.1138, 0.0266, 3.7256)),
        Triple(1084.3, 90.0, doubleArrayOf(0.3648, 0.0193, 3.7009)),
        Triple(1332.9, 90.0, doubleArrayOf(0.8407, 0.0125, 3.7065)),
        Triple(1581.4, 90.0, doubleArrayOf(1.2994, -0.0007, 3.6917)),
        Triple(90.0, 315.0, doubleArrayOf(-1.5486, -0.4396, 3.6746)),
        Triple(338.6, 315.0, doubleArrayOf(-1.0884, -0.4483, 3.7240)),
        Triple(587.1, 315.0, doubleArrayOf(-0.6057, -0.4553, 3.7448)),
        Triple(835.7, 315.0, doubleArrayOf(-0.1191, -0.4591, 3.7289)),
        Triple(1084.3, 315.0, doubleArrayOf(0.3561, -0.4569, 3.6988)),
        Triple(1332.9, 315.0, doubleArrayOf(0.8292, -0.4591, 3.6815)),
        Triple(1581.4, 315.0, doubleArrayOf(1.3236, -0.4755, 3.7594)),
        Triple(1830.0, 315.0, doubleArrayOf(1.7818, -0.4904, 3.7573)),
        Triple(90.0, 540.0, doubleArrayOf(-1.5605, -0.9152, 3.6861)),
        Triple(338.6, 540.0, doubleArrayOf(-1.0827, -0.9279, 3.7021)),
        Triple(587.1, 540.0, doubleArrayOf(-0.5977, -0.9297, 3.6935)),
        Triple(835.7, 540.0, doubleArrayOf(-0.1280, -0.9524, 3.7681)),
        Triple(1084.3, 540.0, doubleArrayOf(0.3502, -0.9489, 3.7296)),
        Triple(1332.9, 540.0, doubleArrayOf(0.8252, -0.9509, 3.7254)),
        Triple(1581.4, 540.0, doubleArrayOf(1.3151, -0.9581, 3.7637)),
        Triple(1830.0, 540.0, doubleArrayOf(1.7924, -0.9679, 3.7934)),
        Triple(90.0, 765.0, doubleArrayOf(-1.5766, -1.4025, 3.7122)),
        Triple(338.6, 765.0, doubleArrayOf(-1.0802, -1.4008, 3.6812)),
        Triple(587.1, 765.0, doubleArrayOf(-0.6046, -1.4034, 3.6883)),
        Triple(835.7, 765.0, doubleArrayOf(-0.1379, -1.4481, 3.8003)),
        Triple(1084.3, 765.0, doubleArrayOf(0.3382, -1.4168, 3.7055)),
        Triple(1332.9, 765.0, doubleArrayOf(0.8203, -1.4404, 3.7651)),
        Triple(1581.4, 765.0, doubleArrayOf(1.2885, -1.4283, 3.7343)),
        Triple(1830.0, 765.0, doubleArrayOf(1.7708, -1.4517, 3.7915)),
        Triple(90.0, 990.0, doubleArrayOf(-1.5666, -1.8683, 3.6984)),
        Triple(338.6, 990.0, doubleArrayOf(-1.0834, -1.8757, 3.6837)),
        Triple(587.1, 990.0, doubleArrayOf(-0.6108, -1.8867, 3.7037)),
        Triple(835.7, 990.0, doubleArrayOf(-0.1379, -1.9042, 3.7513)),
        Triple(1084.3, 990.0, doubleArrayOf(0.3354, -1.9126, 3.7611)),
        Triple(1332.9, 990.0, doubleArrayOf(0.8160, -1.9251, 3.7896)),
        Triple(1581.4, 990.0, doubleArrayOf(1.2934, -1.9284, 3.7750)),
    )
    private val keystone = listOf(Pair(0.000000, 0.000000), Pair(1.000000, 0.000000), Pair(0.929167, 1.000000), Pair(0.068750, 0.999074))

    @Test
    fun matchesTheHostSolveAndWhatTheWallShowed() {
        val r = assertNotNull(AutoAlign.solve(dots.map { Pair(it.first, it.second) }, dots.map { it.third }, 1920, 1080, keystone, refDeg = -1.22, aspects = 1.5..1.7))
        // At least the host's analytic optimum (3.676 x 2.269 m; the first, coarse host search applied 3.636 x 2.266 and the wall
        // showed 3.652 x 2.267), and a level rectangle the panel can really light: its corners inside the panel.
        assertTrue(r.widthM * r.heightM >= 3.676 * 2.269 - 0.01, "size ${r.widthM} x ${r.heightM}")
        assertTrue(r.heightM in 2.25..2.30 && r.widthM in 3.64..3.72, "size ${r.widthM} x ${r.heightM}")
        for (c in r.quad) assertTrue(c.first in -0.001..1.001 && c.second in -0.001..1.001, "corner $c")
        // Close to what was applied by hand from the host solve (same picture, a little wider).
        val applied = listOf(Pair(0.0005, 0.0009), Pair(0.9859, 0.0177), Pair(0.9128, 0.9941), Pair(0.0629, 0.9871))
        for (k in 0 until 4) assertTrue(abs(r.quad[k].first - applied[k].first) < 0.02 && abs(r.quad[k].second - applied[k].second) < 0.02, "corner $k ${r.quad[k]}")
        // The picture before: 3.686 x 2.308 m, top edge +0.53 deg against the room's lines.
        assertTrue(abs(r.nowW - 3.686) < 0.01 && abs(r.nowH - 2.308) < 0.01, "now ${r.nowW} x ${r.nowH}")
        assertTrue(abs(r.nowEdges[0] - 0.53) < 0.05, "top ${r.nowEdges[0]}")
    }

    @Test
    fun aFixedAspect() {
        val r = assertNotNull(AutoAlign.solve(dots.map { Pair(it.first, it.second) }, dots.map { it.third }, 1920, 1080, keystone, refDeg = -1.22, aspects = 16.0 / 9..16.0 / 9))
        assertEquals(16.0 / 9, r.aspect, 1e-6)
        assertTrue(r.widthM >= 3.684 && r.heightM <= 2.30, "16:9 ${r.widthM} x ${r.heightM}")
        for (c in r.quad) assertTrue(c.first in -0.001..1.001 && c.second in -0.001..1.001, "corner $c")
    }

    @Test
    fun roomLinesIgnoreAStrayEdge() {
        // p1 2026-11-05 23:16: three lines of the light rail and the ceiling, one stray edge.
        val l = listOf(RoomLines.Line(-1.448, 3.374, 0.002, 1.30), RoomLines.Line(-1.514, 3.473, 0.002, 1.27),
            RoomLines.Line(-1.446, 3.309, 0.002, 1.36), RoomLines.Line(-2.148, 3.16, 0.002, 1.33))
        assertEquals(-1.47, RoomLines.reference(l)!!, 0.01)
        assertEquals(null, RoomLines.reference(emptyList()))
    }
}
