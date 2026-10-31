package io.github.bogdanr.polyorama.core.muse

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MuseHeadTest {
    private fun bounds(h: MuseHead): FloatArray {
        var x0 = 9f; var x1 = -9f; var y0 = 9f; var y1 = -9f
        for (i in 0 until h.hullN) {
            x0 = minOf(x0, h.hull[2 * i]); x1 = maxOf(x1, h.hull[2 * i])
            y0 = minOf(y0, h.hull[2 * i + 1]); y1 = maxOf(y1, h.hull[2 * i + 1])
        }
        return floatArrayOf(x0, x1, y0, y1)
    }

    @Test
    fun anUprightHeadIsSymmetricAndHeadShaped() {
        val h = MuseHead()
        val b = bounds(h)
        assertEquals(-b[0], b[1], 0.01f)
        assertEquals(0.76f, b[1], 0.03f)
        assertEquals(MuseHead.Y_CHIN.toFloat(), b[2], 0.03f)
        assertTrue(h.hullN in 40..400, "outline of ${h.hullN} points")
    }

    @Test
    fun itMovesLikeAMirror() {
        val h = MuseHead()
        val p = FloatArray(2)
        // AF8 (the wearer's right forehead) sits on the viewer's right
        h.place(h.electrodes, 6, p, 0); assertTrue(p[0] > 0.2f, "AF8 at ${p[0]}")
        // right ear down: the viewer's right side of the head goes down
        h.pose(0.0, 30.0, 0.0); h.place(h.electrodes, 6, p, 0); val afRightTilted = p[1]
        h.pose(0.0, 0.0, 0.0); h.place(h.electrodes, 6, p, 0)
        assertTrue(afRightTilted < p[1] - 0.1f, "right ear down should lower the right side")
        // chin up: the nose tip rises
        val nose = h.curves.first { it.kind == MuseHead.Kind.NOSE }
        val tip = 3 * 9
        h.place(nose.pts, tip, p, 0); val level = p[1]
        h.pose(25.0, 0.0, 0.0); h.place(nose.pts, tip, p, 0)
        assertTrue(p[1] > level + 0.1f, "chin up should raise the nose")
        // turned left: the nose moves to the viewer's left
        h.pose(0.0, 0.0, 40.0); h.place(nose.pts, tip, p, 0)
        assertTrue(p[0] < -0.3f, "nose at ${p[0]}: turning left should move the nose to the viewer's left")
        // and the ear on the viewer's left goes round the back
        val farEar = h.curves.filter { it.kind == MuseHead.Kind.EAR }.first { it.pts[0] < 0 }
        val f = h.facing(farEar.pts, 0, MuseHead.Kind.EAR); assertTrue(f < 0.1f, "far ear facing $f")
    }

    /** `MUSE_HEAD_SVG=<dir>`: writes a sheet of poses as SVG, drawn as Muse Live draws them. */
    @Test
    fun previewSheet() {
        val dir = System.getenv("MUSE_HEAD_SVG") ?: return
        val poses = listOf(
            Triple(0.0, 0.0, 0.0), Triple(0.0, 25.0, 0.0), Triple(0.0, -25.0, 0.0), Triple(25.0, 0.0, 0.0),
            Triple(-25.0, 0.0, 0.0), Triple(0.0, 0.0, 35.0), Triple(0.0, 0.0, -60.0), Triple(15.0, 15.0, 30.0),
        )
        val h = MuseHead()
        val sb = StringBuilder()
        val cw = 400; val ch = 520
        sb.append("<svg xmlns='http://www.w3.org/2000/svg' width='${cw * 4}' height='${ch * 2}'><rect width='100%' height='100%' fill='#000'/>")
        for ((i, pz) in poses.withIndex()) {
            val ox = (i % 4) * cw + cw / 2f; val oy = (i / 4) * ch + 200f; val s = 130f
            fun X(x: Float) = ox + x * s
            fun Y(y: Float) = oy - y * s
            h.pose(pz.first, pz.second, pz.third)
            val p = FloatArray(2)
            // shoulders and neck
            for (sh in h.shoulders) {
                sb.append("<polyline fill='none' stroke='#6E6E6E' stroke-width='4' stroke-linecap='round' points='")
                for (k in 0 until sh.size / 2) sb.append("${X(sh[2 * k])},${Y(sh[2 * k + 1])} ")
                sb.append("'/>")
            }
            for (side in 0..1) {
                val top = floatArrayOf(h.neckTop[3 * side], h.neckTop[3 * side + 1], h.neckTop[3 * side + 2])
                h.place(top, 0, p, 0)
                sb.append("<line x1='${X(p[0])}' y1='${Y(p[1])}' x2='${X(h.neckBase[2 * side])}' y2='${Y(h.neckBase[2 * side + 1])}' stroke='#6E6E6E' stroke-width='4' stroke-linecap='round'/>")
            }
            // outline: a closed Catmull-Rom through the hull
            val n = h.hullN
            fun hx(k: Int) = h.hull[2 * Math.floorMod(k, n)]
            fun hy(k: Int) = h.hull[2 * Math.floorMod(k, n) + 1]
            sb.append("<path fill='#000' stroke='#D9D9D9' stroke-width='4' stroke-linejoin='round' d='M${X(hx(0))},${Y(hy(0))} ")
            for (k in 0 until n) {
                val c1x = hx(k) + (hx(k + 1) - hx(k - 1)) / 6; val c1y = hy(k) + (hy(k + 1) - hy(k - 1)) / 6
                val c2x = hx(k + 1) - (hx(k + 2) - hx(k)) / 6; val c2y = hy(k + 1) - (hy(k + 2) - hy(k)) / 6
                sb.append("C${X(c1x)},${Y(c1y)} ${X(c2x)},${Y(c2y)} ${X(hx(k + 1))},${Y(hy(k + 1))} ")
            }
            sb.append("Z'/>")
            val d = sb.substring(sb.lastIndexOf(" d='") + 4, sb.lastIndexOf("Z'/>") + 1)
            sb.append("<clipPath id='c$i'><path d='$d'/></clipPath>")
            for (cv in h.curves) {
                val (col, w) = when (cv.kind) {
                    MuseHead.Kind.BAND -> "#5A9BFF" to 7
                    MuseHead.Kind.BROW -> "#6E6E6E" to 4
                    else -> "#D9D9D9" to 3
                }
                var open = false
                for (k in 0 until cv.n) {
                    h.place(cv.pts, 3 * k, p, 0)
                    val vis = h.facing(cv.pts, 3 * k, cv.kind) > MuseHead.VISIBLE
                    if (vis && !open) { sb.append("<polyline ${if (cv.kind == MuseHead.Kind.EAR) "" else "clip-path='url(#c$i)'"} fill='none' stroke='$col' stroke-width='$w' stroke-linecap='round' stroke-linejoin='round' points='"); open = true }
                    if (vis) sb.append("${X(p[0])},${Y(p[1])} ")
                    if (!vis && open) { sb.append("'/>"); open = false }
                }
                if (open) sb.append("'/>")
            }
            // states: cell 6 mid-blink, cell 7 clenching
            val blink = if (i == 5) 1.0f else if (i == 6) 0.5f else 0f
            val clench = if (i == 7) 1f else 0f
            fun blend(a: MuseHead.Curve, b: MuseHead.Curve, t: Float) = MuseHead.Curve(a.kind, FloatArray(a.pts.size) { a.pts[it] + (b.pts[it] - a.pts[it]) * t })
            val extra = ArrayList<Pair<MuseHead.Curve, String>>()
            for (e in 0..1) extra += blend(h.lidOpen[e]!!, h.lidShut[e]!!, blink) to "#D9D9D9"
            extra += blend(h.mouthRest, h.mouthPressed, clench) to "#D9D9D9"
            if (clench > 0) for (mc in h.masseters) extra += mc to "#FFB54A"
            for ((cv, col) in extra) {
                var open = false
                for (k in 0 until cv.n) {
                    h.place(cv.pts, 3 * k, p, 0)
                    val vis = h.facing(cv.pts, 3 * k, cv.kind) > MuseHead.VISIBLE
                    if (vis && !open) { sb.append("<polyline clip-path='url(#c$i)' fill='none' stroke='$col' stroke-width='4' stroke-linecap='round' points='"); open = true }
                    if (vis) sb.append("${X(p[0])},${Y(p[1])} ")
                    if (!vis && open) { sb.append("'/>"); open = false }
                }
                if (open) sb.append("'/>")
            }
            if (blink < 0.5f) for (e in 0..1) if (h.facing(h.pupils, 3 * e) > MuseHead.VISIBLE) {
                h.place(h.pupils, 3 * e, p, 0)
                sb.append("<circle cx='${X(p[0])}' cy='${Y(p[1])}' r='6' fill='#D9D9D9'/>")
            }
            for (e in 0..3) {
                if (h.facing(h.electrodes, 3 * e) <= MuseHead.VISIBLE) continue
                h.place(h.electrodes, 3 * e, p, 0)
                sb.append("<circle cx='${X(p[0])}' cy='${Y(p[1])}' r='9' fill='#D9D9D9'/>")
            }
            sb.append("<text x='$ox' y='${oy + 310}' fill='#6E6E6E' font-family='sans-serif' font-size='22' text-anchor='middle'>nod ${pz.first} tilt ${pz.second} turn ${pz.third}</text>")
        }
        sb.append("</svg>")
        File(dir, "head.svg").writeText(sb.toString())
        assertTrue(abs(h.hullN) > 0)
    }
}
