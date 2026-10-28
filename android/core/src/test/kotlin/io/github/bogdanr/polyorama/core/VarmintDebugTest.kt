package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.varmints.PoseBuf
import io.github.bogdanr.polyorama.core.scene.varmints.Rig
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign
import kotlin.test.Test

class VarmintDebugTest {

    private fun sdfCap(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double,
                       ra: Double, rb: Double): Double {
        val pax = px - ax; val pay = py - ay
        val bax = bx - ax; val bay = by - ay
        val dd = bax * bax + bay * bay
        val h = if (dd < 1e-12) 0.0 else ((pax * bax + pay * bay) / dd).coerceIn(0.0, 1.0)
        return hypot(pax - bax * h, pay - bay * h) - (ra + (rb - ra) * h)
    }

    private fun sdfEll(px: Double, py: Double, cx: Double, cy: Double, rx: Double, ry: Double,
                       rot: Double): Double {
        val c = kotlin.math.cos(rot); val s = kotlin.math.sin(rot)
        val dx = px - cx; val dy = py - cy
        val lx = c * dx + s * dy; val ly = -s * dx + c * dy
        return (hypot(lx / rx, ly / ry) - 1.0) * min(rx, ry)
    }

    private fun sdfTri(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double,
                       cx: Double, cy: Double): Double {
        val e0x = bx - ax; val e0y = by - ay
        val e1x = cx - bx; val e1y = cy - by
        val e2x = ax - cx; val e2y = ay - cy
        val v0x = px - ax; val v0y = py - ay
        val v1x = px - bx; val v1y = py - by
        val v2x = px - cx; val v2y = py - cy
        fun proj(vx: Double, vy: Double, ex: Double, ey: Double): Double {
            val dd = ex * ex + ey * ey
            val h = if (dd < 1e-12) 0.0 else ((vx * ex + vy * ey) / dd).coerceIn(0.0, 1.0)
            val qx = vx - ex * h; val qy = vy - ey * h
            return qx * qx + qy * qy
        }
        val q0 = proj(v0x, v0y, e0x, e0y)
        val q1 = proj(v1x, v1y, e1x, e1y)
        val q2 = proj(v2x, v2y, e2x, e2y)
        // Inside/outside from ALL three half-planes (see VarmintSheetTest): the closest-edge
        // test alone misreports a point in a vertex's Voronoi region as inside.
        val s = sign(e0x * e2y - e0y * e2x)
        val c0 = s * (v0x * e0y - v0y * e0x)
        val c1 = s * (v1x * e1y - v1y * e1x)
        val c2 = s * (v2x * e2y - v2y * e2x)
        val dist = kotlin.math.sqrt(min(q0, min(q1, q2)))
        return if (c0 > 0 && c1 > 0 && c2 > 0) -dist else dist
    }

    private fun sdf(kind: Byte, p: DoubleArray, o: Int, x: Double, y: Double): Double = when (kind) {
        PoseBuf.CAP -> sdfCap(x, y, p[o], p[o + 1], p[o + 2], p[o + 3], p[o + 4], p[o + 5])
        PoseBuf.ELL -> sdfEll(x, y, p[o], p[o + 1], p[o + 2], p[o + 3], p[o + 4])
        else -> sdfTri(x, y, p[o], p[o + 1], p[o + 2], p[o + 3], p[o + 4], p[o + 5])
    }

    @Test
    fun dumpBatAndPigeon() {
        for (id in listOf("moth")) {
            val sp = Varmints.byId(id)!!
            val buf = PoseBuf()
            Rig.pose(sp, 0.0, 1.0, buf)
            println("=== $id: ${buf.white} white, ${buf.dark} dark")
            for (i in 0 until buf.white) {
                val o = i * 6
                println("  W$i kind=${buf.kindW[i]} " +
                    (0 until 6).joinToString(" ") { "%.4f".format(buf.pW[o + it]) })
            }
            for (i in 0 until buf.dark) {
                val o = i * 6
                println("  D$i kind=${buf.kindD[i]} " +
                    (0 until 6).joinToString(" ") { "%.4f".format(buf.pD[o + it]) })
            }
            // ASCII map of the SDF over the bbox
            var minX = 1e9; var maxX = -1e9; var minY = 1e9; var maxY = -1e9
            for (i in 0 until buf.white) {
                val o = i * 6
                for (k in 0 until 3) {
                    val x = buf.pW[o + k * 2]; val y = buf.pW[o + k * 2 + 1]
                    minX = min(minX, x); maxX = kotlin.math.max(maxX, x)
                    minY = min(minY, y); maxY = kotlin.math.max(maxY, y)
                }
            }
            val pad = 0.1
            minX -= pad; maxX += pad; minY -= pad; maxY += pad
            println("  bbox x[$minX, $maxX] y[$minY, $maxY]")
            val cols = 78
            val rows = 30
            for (r in 0 until rows) {
                val y = maxY - (r + 0.5) / rows * (maxY - minY)
                val sb = StringBuilder()
                for (c in 0 until cols) {
                    val x = minX + (c + 0.5) / cols * (maxX - minX)
                    var dw = Double.MAX_VALUE
                    for (i in 0 until buf.white) dw = min(dw, sdf(buf.kindW[i], buf.pW, i * 6, x, y))
                    var dd = Double.MAX_VALUE
                    for (i in 0 until buf.dark) dd = min(dd, sdf(buf.kindD[i], buf.pD, i * 6, x, y))
                    sb.append(
                        when {
                            dw > 0.0 -> '.'
                            dd <= 0.0 -> ' '
                            else -> '#'
                        }
                    )
                }
                println("  |$sb|")
            }
        }
    }
}
