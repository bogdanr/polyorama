package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.varmints.Creep
import io.github.bogdanr.polyorama.core.scene.varmints.Habitat
import io.github.bogdanr.polyorama.core.scene.varmints.Plan
import io.github.bogdanr.polyorama.core.scene.varmints.PoseBuf
import io.github.bogdanr.polyorama.core.scene.varmints.Rig
import io.github.bogdanr.polyorama.core.scene.varmints.Species
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSchedule
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 0.2 of the City Varmints plan: the **silhouette sheet**. Renders every species from the
 * same rig the projector uses, as white shapes on black, and writes a labelled PNG the owner can
 * judge without a wall or a lease. Also checks the library's invariants (no NaNs, planted feet,
 * deterministic schedule, creep/spider filters).
 */
class VarmintSheetTest {

    // --- the same signed distance fields the GL shader uses -------------------

    private fun sdfCap(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double,
                       ra: Double, rb: Double): Double {
        val pax = px - ax
        val pay = py - ay
        val bax = bx - ax
        val bay = by - ay
        val dd = bax * bax + bay * bay
        val h = if (dd < 1e-12) 0.0 else ((pax * bax + pay * bay) / dd).coerceIn(0.0, 1.0)
        return hypot(pax - bax * h, pay - bay * h) - (ra + (rb - ra) * h)
    }

    private fun sdfEll(px: Double, py: Double, cx: Double, cy: Double, rx: Double, ry: Double,
                       rot: Double): Double {
        val c = cos(rot)
        val s = sin(rot)
        val dx = px - cx
        val dy = py - cy
        val lx = c * dx + s * dy
        val ly = -s * dx + c * dy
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
            val qx = vx - ex * h
            val qy = vy - ey * h
            return qx * qx + qy * qy
        }
        val q0 = proj(v0x, v0y, e0x, e0y)
        val q1 = proj(v1x, v1y, e1x, e1y)
        val q2 = proj(v2x, v2y, e2x, e2y)
        // Inside/outside from ALL three half-planes, not just the closest edge: a point in a
        // vertex's Voronoi region can sit on the interior side of one adjacent edge's line, and
        // the closest-edge test alone then reports it as inside (the bat and the bird's beak
        // rendered as barcode garbage because of exactly that).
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

    /** Renders one creature into a [px] square, white on black, 1 px antialiasing. */
    private fun render(sp: Species, dist: Double, t: Double, px: Int, thread: Double = 0.0): BufferedImage {
        val buf = PoseBuf()
        Rig.pose(sp, dist, t, buf, thread)
        var minX = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        fun add(x: Double, y: Double) {
            minX = min(minX, x); maxX = max(maxX, x)
            minY = min(minY, y); maxY = max(maxY, y)
        }
        for (i in 0 until buf.white) {
            val o = i * 6
            when (buf.kindW[i]) {
                PoseBuf.CAP -> {
                    val r = max(buf.pW[o + 4], buf.pW[o + 5])
                    add(buf.pW[o] - r, buf.pW[o + 1] - r); add(buf.pW[o] + r, buf.pW[o + 1] + r)
                    add(buf.pW[o + 2] - r, buf.pW[o + 3] - r); add(buf.pW[o + 2] + r, buf.pW[o + 3] + r)
                }
                PoseBuf.ELL -> {
                    val r = max(buf.pW[o + 2], buf.pW[o + 3])
                    add(buf.pW[o] - r, buf.pW[o + 1] - r); add(buf.pW[o] + r, buf.pW[o + 1] + r)
                }
                else -> {
                    add(buf.pW[o], buf.pW[o + 1]); add(buf.pW[o + 2], buf.pW[o + 3])
                    add(buf.pW[o + 4], buf.pW[o + 5])
                }
            }
        }
        require(maxX > minX && maxY > minY) { "${sp.id}: empty pose" }
        val scale = px * 0.90 / max(maxX - minX, maxY - minY)
        val cx = (minX + maxX) * 0.5
        val cy = (minY + maxY) * 0.5
        val img = BufferedImage(px, px, BufferedImage.TYPE_INT_RGB)
        for (py in 0 until px) {
            for (pxi in 0 until px) {
                val x = cx + (pxi + 0.5 - px * 0.5) / scale
                val y = cy - (py + 0.5 - px * 0.5) / scale
                var dw = Double.MAX_VALUE
                for (i in 0 until buf.white) dw = min(dw, sdf(buf.kindW[i], buf.pW, i * 6, x, y))
                var v = (0.5 - dw * scale).coerceIn(0.0, 1.0)
                if (v > 0.0) {
                    var dd = Double.MAX_VALUE
                    for (i in 0 until buf.dark) dd = min(dd, sdf(buf.kindD[i], buf.pD, i * 6, x, y))
                    v *= 1.0 - (0.5 - dd * scale).coerceIn(0.0, 1.0)
                }
                val g = (v * 255.0).toInt().coerceIn(0, 255)
                img.setRGB(pxi, py, (g shl 16) or (g shl 8) or g)
            }
        }
        return img
    }

    // --- tests ----------------------------------------------------------------

    @Test
    fun everySpeciesDraws() {
        val buf = PoseBuf()
        for (sp in Varmints.SPECIES) {
            for (dist in doubleArrayOf(0.0, 0.17, 0.41)) {
                Rig.pose(sp, dist, 1.3, buf)
                assertTrue(buf.white > 0, "${sp.id}: no white parts")
                for (i in 0 until buf.white) {
                    for (k in 0 until 6) {
                        val v = buf.pW[i * 6 + k]
                        assertTrue(v.isFinite(), "${sp.id}: white part $i param $k is $v")
                    }
                }
                for (i in 0 until buf.dark) {
                    for (k in 0 until 6) {
                        val v = buf.pD[i * 6 + k]
                        assertTrue(v.isFinite(), "${sp.id}: dark part $i param $k is $v")
                    }
                }
            }
        }
    }

    /** A planted foot must not slide: its world position is body distance + its offset. */
    @Test
    fun plantedFeetDoNotSlide() {
        val stride = 0.5
        val stance = 0.6
        val amp = stride * stance * 0.5
        var prev = Double.NaN
        for (i in 0..20) {
            val c = 0.05 + i * 0.02 // inside the stance phase (0..0.6)
            val off = Rig.gait(c, stance, amp)[0]
            val world = c * stride + off
            if (!prev.isNaN()) {
                assertTrue(abs(world - prev) < 1e-9, "foot slid by ${world - prev} at cycle $c")
            }
            prev = world
        }
        // and it does move during the swing
        val a = Rig.gait(0.70, stance, amp)[0]
        val b = Rig.gait(0.90, stance, amp)[0]
        assertTrue(b > a, "the swing must carry the foot forward")
    }

    @Test
    fun scheduleIsDeterministicAndRespectsFilters() {
        val allowed = Varmints.allowed(Creep.MILD, spiders = false)
        assertTrue(allowed.none { it.creep != Creep.MILD }, "mild must not include scarier species")
        assertTrue(allowed.none { it.plan == Plan.OCTOPOD }, "spiders=off must remove every octopod")

        val a = VarmintsSchedule.appearances(42L, 1234.5, 3840.0, "busy", allowed, 1.0)
        val b = VarmintsSchedule.appearances(42L, 1234.5, 3840.0, "busy", allowed, 1.0)
        assertEquals(a.size, b.size)
        for (i in a.indices) {
            assertEquals(a[i].sp.id, b[i].sp.id)
            assertEquals(a[i].x, b[i].x, 1e-12)
            assertEquals(a[i].y, b[i].y, 1e-12)
            assertEquals(a[i].alpha, b[i].alpha, 1e-12)
        }

        // over an hour of busy time: only allowed species, and the wall is not empty all the time
        var seen = 0
        var t = 0.0
        while (t < 3600.0) {
            for (ap in VarmintsSchedule.appearances(7L, t, 3840.0, "busy", allowed, 1.0)) {
                assertTrue(ap.sp in allowed, "unexpected species ${ap.sp.id}")
                assertTrue(ap.alpha in 0.0..1.0, "alpha ${ap.alpha}")
                assertTrue(ap.size > 0.0, "size ${ap.size}")
                seen++
            }
            t += 0.5
        }
        assertTrue(seen > 100, "the busy schedule showed only $seen creature-frames in an hour")
    }

    /** Phase 0.2: the labelled sheet the owner judges. */
    @Test
    fun writesSilhouetteSheet() {
        System.setProperty("java.awt.headless", "true")
        val dir = File(System.getenv("HY300_SHEET_DIR") ?: "/mnt/nvme0n1p6/hy300/tmp/varmints")
        dir.mkdirs()
        val tile = 180
        val perRow = 2
        val frames = 4
        val rows = (Varmints.SPECIES.size + perRow - 1) / perRow
        val cellW = tile * frames + 12
        val cellH = tile + 26
        val img = BufferedImage(cellW * perRow, cellH * rows, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color.BLACK
        g.fillRect(0, 0, img.width, img.height)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 15)
        Varmints.SPECIES.forEachIndexed { i, sp ->
            val col = i % perRow
            val row = i / perRow
            for (f in 0 until frames) {
                val dist = f * 0.13
                val img1 = render(sp, dist, 1.0 + f * 0.12, tile)
                g.drawImage(img1, col * cellW + f * tile, row * cellH, null)
            }
            g.color = Color(200, 200, 200)
            val tag = "${sp.label}  (${sp.plan.name.lowercase()}, ${sp.habitat.name.lowercase()}, " +
                "${sp.creep.name.lowercase()})"
            g.drawString(tag, col * cellW + 4, row * cellH + tile + 18)
        }
        g.dispose()
        val out = File(dir, "sheet-v1.png")
        ImageIO.write(img, "png", out)
        println("varmints: silhouette sheet -> ${out.absolutePath} (${img.width}x${img.height})")
        assertTrue(out.length() > 10_000, "the sheet looks empty")
    }

    /**
     * Phase 1.3: a sheet of the **secondary motion** — the silk thread, the slime trail, the
     * tail whip and the wing blur — so they can be judged from a still without a wall.
     */
    @Test
    fun writesSecondaryMotionSheet() {
        System.setProperty("java.awt.headless", "true")
        val dir = File(System.getenv("HY300_SHEET_DIR") ?: "/mnt/nvme0n1p6/hy300/tmp/varmints")
        dir.mkdirs()
        val tile = 200
        val frames = 4
        val rows = listOf(
            "spider" to listOf(0.0, 1.5, 3.0, 4.5),   // thread lengths
            "slug" to listOf(0.0, 0.3, 0.6, 0.9),     // distance travelled: the trail
            "rat" to listOf(0.0, 0.2, 0.4, 0.6),      // distance: the tail whip
            "fly" to listOf(0.0, 0.01, 0.02, 0.03),   // time: the wing blur
        )
        val img = BufferedImage(tile * frames + 12, (tile + 26) * rows.size, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color.BLACK
        g.fillRect(0, 0, img.width, img.height)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 15)
        rows.forEachIndexed { row, (id, values) ->
            val sp = Varmints.byId(id)!!
            values.forEachIndexed { f, v ->
                val isThread = id == "spider"
                val isTime = id == "fly"
                val img1 = render(sp, if (isTime) 0.0 else v, if (isTime) v else 1.0, tile,
                    thread = if (isThread) v else 0.0)
                g.drawImage(img1, f * tile, row * (tile + 26), null)
            }
            g.color = Color(200, 200, 200)
            g.drawString("$id  (${values.joinToString(", ")})", 4, row * (tile + 26) + tile + 18)
        }
        g.dispose()
        val out = File(dir, "sheet-secondary.png")
        ImageIO.write(img, "png", out)
        println("varmints: secondary motion sheet -> ${out.absolutePath} (${img.width}x${img.height})")
        assertTrue(out.length() > 5_000, "the sheet looks empty")
    }
}
