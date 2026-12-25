package io.github.bogdanr.polyorama.core.muse

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MuseHeadTest {
    private fun MuseHead.Shape.bounds(): FloatArray {
        val b = floatArrayOf(1e9f, -1e9f, 1e9f, -1e9f)
        for (i in 0 until ends[pieces - 1]) { b[0] = minOf(b[0], xy[2 * i]); b[1] = maxOf(b[1], xy[2 * i]); b[2] = minOf(b[2], xy[2 * i + 1]); b[3] = maxOf(b[3], xy[2 * i + 1]) }
        return b
    }

    @Test
    fun anUprightHeadIsSymmetricAndHeadShaped() {
        val h = MuseHead(); assertTrue(h.draw(0f, 0f, 200f))
        val b = h.ink.bounds()
        assertEquals(-b[0], b[1], 4f); assertEquals(-210f, b[2], 6f)
        assertTrue(h.eyeOpen.all { it }); assertEquals(0, h.muscle.pieces)
        assertTrue(h.electrodeSeen[1] && h.electrodeSeen[2] && !h.electrodeSeen[0] && !h.electrodeSeen[3])
        h.draw(0f, 0f, 200f); assertFalse(h.draw(0f, 0f, 200f), "the same picture is not worked out again")
    }

    @Test
    fun itMovesLikeAMirror() {
        val h = MuseHead(); h.draw(0f, 0f, 200f)
        val af8 = h.electrodes.copyOf(); val eye = h.iris[0].bounds()
        assertTrue(af8[4] > 60, "AF8, the wearer's right, is on the viewer's right")
        h.draw(0f, 0f, 200f, roll = 30.0); assertTrue(h.electrodes[5] > af8[5] + 20, "right ear down lowers the right side")
        h.draw(0f, 0f, 200f, pitch = 25.0); assertTrue(h.iris[0].bounds()[2] < eye[2] - 20, "chin up raises the eyes")
        h.draw(0f, 0f, 200f, yaw = 40.0); assertTrue(h.iris[0].bounds()[0] < eye[0] - 40, "turning left moves the eyes to the viewer's left")
        assertTrue(h.electrodeSeen[3] && !h.electrodeSeen[0], "and shows the right ear's electrode")
    }

    @Test
    fun theFacePlaysWhatTheBandHears() {
        val h = MuseHead(); h.draw(0f, 0f, 200f); val eye = h.iris[0].bounds()
        h.gaze = 1f; h.draw(0f, 0f, 200f); assertTrue(h.iris[0].bounds()[0] > eye[0] + 12, "looking right")
        h.gaze = 0f; h.brows = 0f; h.draw(0f, 0f, 200f, yaw = 25.0); val away = h.iris[0].bounds()
        h.watching = true; h.draw(0f, 0f, 200f, yaw = 25.0); assertTrue(h.iris[0].bounds()[0] > away[0] + 8, "the eyes stay on the viewer"); h.watching = false
        h.blink = 1f; h.draw(0f, 0f, 200f); assertFalse(h.eyeOpen[0] || h.eyeOpen[1])
        h.blink = 0f; h.clench = 1f; h.draw(0f, 0f, 200f); assertTrue(h.muscle.pieces >= 2)
    }

    /** No pose throws or leaves a line running off; a head on the wall must never take the screen down. */
    @Test
    fun everyPoseDraws() {
        val h = MuseHead(); var t = 0L; var k = 0
        for (yaw in -80..80 step 16) for (pitch in -60..60 step 20) for (roll in -60..60 step 30) {
            h.blink = (k % 3) / 2f; h.clench = (k % 2).toFloat(); h.gaze = (k % 5) / 2f - 1
            val a = System.nanoTime(); h.draw(400f, 330f, 190f, pitch.toDouble(), roll.toDouble(), yaw.toDouble()); t += System.nanoTime() - a; k++
            val b = h.ink.bounds(); assertTrue(b.all { it.isFinite() } && b[0] > 0 && b[1] < 800 && abs(b[2]) < 330, "$yaw $pitch $roll ${b.toList()}")
        }
        println("MuseHead: %.2f ms a picture here".format(t / 1e6 / k))
    }

    /** Ink on a grid of [G] px: which cells the filled strokes cover. */
    private fun cover(h: MuseHead, into: BooleanArray) {
        into.fill(false)
        for (sh in listOf(h.ink, h.band, h.pod)) {
            var from = 0
            for (k in 0 until sh.pieces) {
                val to = sh.ends[k]
                for (i in from until to) { val j = if (i + 1 < to) i + 1 else from
                    val x0 = sh.xy[2 * i]; val y0 = sh.xy[2 * i + 1]; val x1 = sh.xy[2 * j]; val y1 = sh.xy[2 * j + 1]
                    val m = maxOf(1, (maxOf(abs(x1 - x0), abs(y1 - y0)) / G).toInt() + 1)
                    for (q in 0..m) { val x = ((x0 + (x1 - x0) * q / m) / G).toInt(); val y = ((y0 + (y1 - y0) * q / m) / G).toInt(); if (x in 0 until GW && y in 0 until GH) into[y * GW + x] = true }
                }
                from = to
            }
        }
    }

    /** A head that hardly moves must not flicker: ink with none near it in the frame before (or after) popped in (or out). */
    @Test
    fun linesDoNotPopWhenTheHeadMovesALittle() {
        val h = MuseHead(); h.frameMs = 20f; val rnd = java.util.Random(7)
        val grid = Array(2) { BooleanArray(GW * GH) }; val where = java.util.TreeMap<String, Int>(); var pops = 0; var frames = 0
        for (run in 0 until 12) {
            val y0 = -45.0 + 8 * run; val p0 = listOf(0.0, -15.0, 12.0)[run % 3]; val r0 = listOf(0.0, 8.0, -8.0, 3.0)[run % 4]
            for (f in 0 until 90) {
                val t = f / 45.0
                h.draw(400f, 345f, 185f, p0 + 2 * kotlin.math.sin(2 * t) + 0.08 * rnd.nextGaussian(), r0 + kotlin.math.sin(1.3 * t) + 0.08 * rnd.nextGaussian(), y0 + 4 * kotlin.math.sin(t * 1.7) + 0.08 * rnd.nextGaussian())
                val now = grid[f % 2]; val was = grid[1 - f % 2]; cover(h, now)
                if (f < 10) continue // it settles after the jump
                frames++
                for ((a, b) in listOf(now to was, was to now)) for (y in 3 until GH - 3) for (x in 3 until GW - 3) if (a[y * GW + x]) {
                    var near = false
                    for (v in -2..2) for (u in -2..2) if (b[(y + v) * GW + x + u]) near = true
                    if (!near) { pops++; val key = "yaw %.0f at %d,%d".format(y0, (x * G - 400) / 30 * 30, (y * G - 345) / 30 * 30); where.merge(key, 1, Int::plus) }
                }
            }
        }
        println("FLICKER: %.2f cells a frame; %s".format(pops.toDouble() / frames, where.entries.sortedByDescending { it.value }.take(40).joinToString { "${it.key}: ${it.value}" }))
        assertTrue(pops < 0.12 * frames, "$pops cells popped in $frames frames")
    }

    /** `MUSE_HEAD_SVG=<dir>`: writes a sheet of poses as SVG, drawn as the wall draws them. */
    @Test
    fun previewSheet() {
        val dir = System.getenv("MUSE_HEAD_SVG") ?: return
        val h = MuseHead(); val o = StringBuilder("<svg xmlns='http://www.w3.org/2000/svg' width='1600' height='1500'><rect width='100%' height='100%' fill='#000'/>")
        fun MuseHead.Shape.d() = buildString { var i = 0; for (k in 0 until pieces) { append('M'); while (i < ends[k]) { append("%.1f,%.1f ".format(xy[2 * i], xy[2 * i + 1])); i++ }; append('Z') } }
        var id = 0
        fun one(x: Float, y: Float, s: Float, pitch: Double = 0.0, roll: Double = 0.0, yaw: Double = 0.0, top: Boolean = false, f: MuseHead.() -> Unit = {}) {
            h.blink = 0f; h.brows = 0f; h.clench = 0f; h.gaze = 0f; h.watching = false; h.frameMs = 1000f; h.f(); h.draw(x, y, s, pitch, roll, yaw, top); id++
            o.append("<path fill='#fff' d='${h.ink.d()}'/><path d='${h.body.d()}'/>")
            for (e in 0..1) if (h.eyeOpen[e]) o.append("<clipPath id='c$id$e'><path d='${h.opening[e].d()}'/></clipPath><g clip-path='url(#c$id$e)'><path fill='#fff' d='${h.iris[e].d()}'/><path d='${h.pupil[e].d()}'/></g>")
            o.append("<path fill='#5A9BFF' d='${h.band.d()}${h.pod.d()}'/><path fill='#FFB54A' d='${h.muscle.d()}'/>")
            for (e in 0..3) if (h.electrodeSeen[e]) o.append("<circle cx='${h.electrodes[2 * e]}' cy='${h.electrodes[2 * e + 1]}' r='${h.electrodeR}' fill='#fff'/>")
        }
        one(200f, 240f, 180f); one(620f, 240f, 180f, yaw = 38.0); one(1000f, 240f, 180f, yaw = 80.0); one(1400f, 260f, 180f, top = true)
        one(200f, 740f, 180f, yaw = -20.0) { gaze = -1f }; one(600f, 740f, 180f, pitch = 25.0) { brows = 1f }; one(1000f, 740f, 180f, pitch = -25.0, yaw = 20.0) { blink = 1f }; one(1400f, 740f, 180f, roll = 25.0) { clench = 1f }
        one(200f, 1220f, 150f) { gaze = 1f }; one(560f, 1220f, 150f, yaw = -50.0); one(900f, 1220f, 150f) { blink = 0.5f; brows = 0.5f }
one(1180f, 1200f, 112f) { watching = true }; one(1450f, 1200f, 112f, yaw = 25.0, pitch = 6.0) { watching = true; brows = 1f }
        File(dir, "head.svg").writeText(o.append("</svg>").toString())
    }

    private companion object { const val G = 3; const val GW = 280; const val GH = 240 }
}
