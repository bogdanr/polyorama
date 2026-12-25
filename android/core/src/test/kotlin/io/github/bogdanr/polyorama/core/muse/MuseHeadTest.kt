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
        assertFalse(h.draw(0f, 0f, 200f), "the same picture is not worked out again")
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
        h.gaze = 0f; h.blink = 1f; h.draw(0f, 0f, 200f); assertFalse(h.eyeOpen[0] || h.eyeOpen[1])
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
            h.draw(50f, 50f, 36f, pitch.toDouble(), roll.toDouble(), yaw.toDouble(), small = true)
        }
        println("MuseHead: %.2f ms a picture here".format(t / 1e6 / k))
    }

    /** `MUSE_HEAD_SVG=<dir>`: writes a sheet of poses as SVG, drawn as the wall draws them. */
    @Test
    fun previewSheet() {
        val dir = System.getenv("MUSE_HEAD_SVG") ?: return
        val h = MuseHead(); val o = StringBuilder("<svg xmlns='http://www.w3.org/2000/svg' width='1600' height='1500'><rect width='100%' height='100%' fill='#000'/>")
        fun MuseHead.Shape.d() = buildString { var i = 0; for (k in 0 until pieces) { append('M'); while (i < ends[k]) { append("%.1f,%.1f ".format(xy[2 * i], xy[2 * i + 1])); i++ }; append('Z') } }
        var id = 0
        fun one(x: Float, y: Float, s: Float, pitch: Double = 0.0, roll: Double = 0.0, yaw: Double = 0.0, small: Boolean = false, top: Boolean = false, f: MuseHead.() -> Unit = {}) {
            h.blink = 0f; h.brows = 0f; h.clench = 0f; h.gaze = 0f; h.f(); h.draw(x, y, s, pitch, roll, yaw, small, top); id++
            o.append("<path fill='#fff' d='${h.ink.d()}'/><path d='${h.body.d()}'/>")
            for (e in 0..1) if (h.eyeOpen[e]) o.append("<clipPath id='c$id$e'><path d='${h.opening[e].d()}'/></clipPath><g clip-path='url(#c$id$e)'><path fill='#fff' d='${h.iris[e].d()}'/><path d='${h.pupil[e].d()}'/></g>")
            o.append("<path fill='#5A9BFF' d='${h.band.d()}${h.pod.d()}'/><path fill='#FFB54A' d='${h.muscle.d()}'/>")
            for (e in 0..3) if (h.electrodeSeen[e]) o.append("<circle cx='${h.electrodes[2 * e]}' cy='${h.electrodes[2 * e + 1]}' r='${h.electrodeR}' fill='#fff'/>")
        }
        one(200f, 240f, 180f); one(620f, 240f, 180f, yaw = 38.0); one(1000f, 240f, 180f, yaw = 80.0); one(1400f, 260f, 180f, top = true)
        one(200f, 740f, 180f, yaw = -20.0) { gaze = -1f }; one(600f, 740f, 180f, pitch = 25.0) { brows = 1f }; one(1000f, 740f, 180f, pitch = -25.0, yaw = 20.0) { blink = 1f }; one(1400f, 740f, 180f, roll = 25.0) { clench = 1f }
        one(200f, 1220f, 150f) { gaze = 1f }; one(560f, 1220f, 150f, yaw = -50.0); one(900f, 1220f, 150f) { blink = 0.5f; brows = 0.5f }
        one(1150f, 1150f, 38f, small = true); one(1260f, 1150f, 38f, yaw = 40.0, small = true); one(1370f, 1150f, 38f, roll = 20.0, small = true) { blink = 1f }; one(1480f, 1150f, 38f, small = true) { clench = 1f; brows = 1f }
        File(dir, "head.svg").writeText(o.append("</svg>").toString())
    }
}
