package io.github.bogdanr.polyorama.core.gamepad

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class Ds4LinesTest {
    private val mesh = Ds4Mesh(File("../agent/src/main/assets/models/ds4.mesh").readBytes())
    private val lines = Ds4Lines(mesh)
    private val parts = Array(mesh.parts.size) { FloatArray(12).also { Ds4Mesh.identity(it) } }

    @Test
    fun creasesAndBordersAreAFewThousandSegments() {
        println("fixed ${lines.fixedCount}")
        assertTrue(lines.fixedCount in 2_000..40_000, "fixed ${lines.fixedCount}")
    }

    @Test
    fun theOutlineIsFoundFromAnyAngleAndEachSegmentLiesOnItsPart() {
        val cam = PadCamera()
        val out = FloatArray(7 * 40_000)
        for (pitch in intArrayOf(0, 40, 90, 180)) {
            val a = Math.toRadians(pitch.toDouble()).toFloat()
            val r = floatArrayOf(1f, 0f, 0f, 0f, kotlin.math.cos(a), -kotlin.math.sin(a), 0f, kotlin.math.sin(a), kotlin.math.cos(a))
            cam.pose(r)
            val t0 = System.nanoTime()
            val n = lines.contours(cam.m, parts, out)
            println("pitch $pitch: $n contour segments in ${(System.nanoTime() - t0) / 1000} us")
            assertTrue(n in 300..20_000, "pitch $pitch: $n")
            for (s in 0 until n) {
                val p = mesh.parts[out[7 * s].toInt()]
                for (e in 0..1) for (ax in 0..2) {
                    val v = out[7 * s + 1 + 3 * e + ax]
                    assertTrue(v >= p.min[ax] - 1e-3f && v <= p.max[ax] + 1e-3f)
                }
            }
        }
    }
}
