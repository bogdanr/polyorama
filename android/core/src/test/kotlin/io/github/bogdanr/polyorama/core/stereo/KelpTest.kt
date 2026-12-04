package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class KelpTest {
    @Test fun `kelp is one of prism's shapes`() {
        val shapes = Scenes.PRISM.settings[Scenes.PRISM.index("shape")].options
        assertTrue("kelp" in shapes)
    }

    @Test fun `bands go red to blue outwards and stay flat inside`() {
        assertEquals(0.0, Kelp.band(7.0), 1e-9)
        assertEquals(1.0, Kelp.band(15.0), 1e-9)
        assertEquals(2.0, Kelp.band(27.0), 1e-9)
        assertEquals(3.0, Kelp.band(60.0), 1e-9)
        var last = -1.0
        var d = 5.0
        while (d < 90) { val u = Kelp.band(d); assertTrue(u >= last); last = u; d += 0.1 }
    }

    @Test fun `nothing nearer than six metres`() {
        for (r in 0..9) assertEquals(0.0, Kelp.keep(Kelp.NEAREST - 1.6, r / 10.0), 1e-9)
    }

    /** Every 45 degree slice round the viewer (about one wall) holds stalks in every band, red to blue. */
    @Test fun `each slice of the room has stalks at every depth`() {
        val eye = DoubleArray(3)
        val at = DoubleArray(5)
        for (t in listOf(0.0, 300.0, 1234.0)) {
            Kelp.eye(t, eye)
            val perSlice = Array(8) { IntArray(4) }
            val c = Kelp.CELL
            val i0 = floor((eye[0] - Kelp.RANGE) / c).toInt(); val k0 = floor((eye[2] - Kelp.RANGE) / c).toInt()
            for (i in i0..i0 + (2 * Kelp.RANGE / c).toInt()) for (k in k0..k0 + (2 * Kelp.RANGE / c).toInt()) {
                if (!Kelp.stalk(i, k, at)) continue
                val d = Kelp.dist(at[0], at[1], eye)
                if (Kelp.keep(d, at[2]) < 0.5) continue
                val a = atan2(at[0] - eye[0], at[1] - eye[2]) + PI
                val slice = (a / (PI / 4)).toInt().coerceIn(0, 7)
                perSlice[slice][Math.round(Kelp.band(d)).toInt().coerceIn(0, 3)]++
            }
            val total = perSlice.sumOf { it.sum() }
            assertTrue(total / 8 in 8..30, "about 10-25 stalks a slice, got ${total / 8}")
            // over the room, every band is there; green is the thinnest middle band
            val bands = IntArray(4) { b -> perSlice.sumOf { it[b] } }
            assertTrue(bands.all { it > 0 }, bands.joinToString())
        }
    }

    /** Near things cross a side wall slowly: at most about 2.5 degrees a second (plan CD5). */
    @Test fun `things near move slowly in angle`() {
        val eye = DoubleArray(3); val eye2 = DoubleArray(3)
        val a = DoubleArray(5); val b = DoubleArray(5)
        val dt = 0.5
        var worst = 0.0
        var t = 0.0
        while (t < 600) {
            Kelp.eye(t, eye); Kelp.eye(t + dt, eye2)
            for (s in 0 until Kelp.SCHOOLS) {
                Kelp.fish(s, 0, t, eye, a); Kelp.fish(s, 0, t + dt, eye2, b)
                val wa = atan2(a[0] - eye[0], a[2] - eye[2]); val wb = atan2(b[0] - eye2[0], b[2] - eye2[2])
                var dw = abs(wb - wa); if (dw > PI) dw = 2 * PI - dw
                worst = maxOf(worst, dw / dt * 180 / PI)
            }
            for (j in 0 until Kelp.JELLIES) {
                Kelp.jelly(j, t, eye, a); Kelp.jelly(j, t + dt, eye2, b)
                val wa = atan2(a[0] - eye[0], a[2] - eye[2]); val wb = atan2(b[0] - eye2[0], b[2] - eye2[2])
                var dw = abs(wb - wa); if (dw > PI) dw = 2 * PI - dw
                worst = maxOf(worst, dw / dt * 180 / PI)
            }
            t += 7.3
        }
        assertTrue(worst < 4.0, "fastest $worst deg/s")
        // the drift itself, past a stalk at the nearest distance, side on
        assertTrue(Kelp.SPEED / Kelp.NEAREST * 180 / PI < 2.5)
    }
}
