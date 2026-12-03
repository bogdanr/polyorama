package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.scene.Scenes
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayersTest {
    @Test fun `the layers go far to near, and Prism has every scene`() {
        for (j in 1 until Layers.RINGS) assertTrue(Layers.RADIUS[j] < Layers.RADIUS[j - 1])
        assertEquals(Layers.RINGS, Layers.RADIUS.size)
        val shapes = Scenes.PRISM.settings[Scenes.PRISM.index("shape")].options
        for (s in Layers.SCENES) assertTrue(s in shapes, s)
    }

    @Test fun `the hills, the canyon and the reef flow without jumps`() {
        for (scene in listOf("layers", "canyon", "reef")) for (j in 0 until Layers.RINGS) {
            var t = 0.0
            while (t < 300.0) {
                for (k in 0 until 64) {
                    val az = 2 * PI * k / 64
                    for (f in listOf(Layers::low, Layers::high)) {
                        val a = f(scene, j, az, t); val b = f(scene, j, az, t + 1 / 60.0)
                        assertTrue(abs(a - b) < 0.02, "$scene layer $j at $az rad jumped ${abs(a - b)} in a frame at $t s")
                    }
                }
                t += 7.3
            }
        }
    }

    @Test fun `every scene shows on every wall, the near layers rising in front of the far ones`() {
        for (scene in Layers.SCENES) for (t in listOf(5.0, 61.0, 133.0)) {
            var nearAbove = 0
            var farAll = 0
            for (wall in 0 until 4) {
                var farSeen = 0
                for (k in 0..40) {
                    val az = wall * PI / 2 + atan2((k - 20) / 40.0, 0.5)
                    if (abs(Layers.low(scene, 0, az, t)) < 0.27) farSeen++
                    if (Layers.low(scene, Layers.RINGS - 2, az, t) > Layers.low(scene, 0, az, t)) nearAbove++
                }
                farAll += farSeen
                // the canyon's walls hide the far layer to the sides: it is seen ahead and behind
                if (scene != "canyon") assertTrue(farSeen >= 20, "$scene, wall $wall at $t s: the far layer in only $farSeen of 41 points")
            }
            assertTrue(farAll >= 30, "$scene at $t s: the far layer in only $farAll of 164 points")
            assertTrue(nearAbove >= 10, "$scene at $t s: the near layers rise above the far one in only $nearAbove points")
        }
    }

    @Test fun `the canyon has arches, the city lit windows, the reef fish in front`() {
        var arches = 0
        for (t in 0 until 120) if (Layers.high("canyon", 2, 0.0, t.toDouble()) < 0.27) arches++
        assertTrue(arches in 2..40, "an arch over the way ahead in $arches of 120 seconds")
        var lit = 0
        for (k in 0..200) for (fl in 1..4) if (Layers.window(1, -PI / 2 + PI * k / 200, 30.0, fl) >= 0) lit++
        assertTrue(lit > 40, "$lit lit windows on the left and ahead")
        val f = DoubleArray(5)
        for (i in 0 until Layers.FISH) {
            Layers.fish(i, 50.0, f)
            assertTrue(f[2] >= 2 && f[2] <= 4 && abs(f[1]) < 0.25, "fish $i at layer ${f[2]}, height ${f[1]}")
        }
    }

    /** `LAYERS_DUMP=<dir>`: each scene, the four walls of a square room side by side (left, front, right, back). */
    @Test fun dump() {
        val dir = System.getenv("LAYERS_DUMP")?.takeIf { it.isNotBlank() } ?: return
        File(dir).mkdirs()
        val w = 640; val h = 360
        val steps = intArrayOf(0x0000FF, 0x00FFFF, 0x00FF00, 0xFFFF00, 0xFF0000)
        for (scene in Layers.SCENES) {
            val t = 40.0
            val img = BufferedImage(4 * w + 6, h, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            for (wall in 0 until 4) for (j in 0 until Layers.RINGS) {
                val x0 = wall * (w + 2)
                val c = steps[j]
                g.color = Color(((c shr 16) and 255) * 3 / 10, ((c shr 8) and 255) * 3 / 10, (c and 255) * 3 / 10)
                for (x in 0 until w) {
                    val az = (wall - 1) * PI / 2 + atan2((x - w / 2) / w.toDouble(), 0.5)
                    val lo = (h / 2 - Layers.low(scene, j, az, t) * w).toInt().coerceIn(0, h - 1)
                    val hi = (h / 2 - Layers.high(scene, j, az, t) * w).toInt().coerceIn(0, h - 1)
                    g.drawLine(x0 + x, lo, x0 + x, h - 1)
                    if (hi > 0) g.drawLine(x0 + x, 0, x0 + x, hi)
                    if (scene == "city") for (fl in 1..8) if (Layers.window(j, az, t, fl) >= 0) {
                        val y = (h / 2 - Layers.onWall(j, fl * Layers.STOREY - 0.1) * w).toInt()
                        if (y in 0 until h) img.setRGB(x0 + x, y, c)
                    }
                }
            }
            if (scene == "reef") {
                val f = DoubleArray(5)
                for (i in 0 until Layers.FISH) {
                    Layers.fish(i, t, f)
                    for (wall in 0 until 4) {
                        val turn = f[0] - (wall - 1) * PI / 2
                        val c = kotlin.math.cos(turn); if (c < 0.1) continue
                        val x = wall * (w + 2) + w / 2 + (0.5 * kotlin.math.sin(turn) / c * w).toInt()
                        val y = (h / 2 - f[1] * w).toInt()
                        g.color = Color(steps[f[2].toInt()]); g.fillOval(x - 8, y - 4, 16, 8)
                    }
                }
            }
            g.dispose()
            ImageIO.write(img, "png", File(dir, "layers-$scene.png"))
        }
    }
}
