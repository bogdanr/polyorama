package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.timemachine.art.Actor
import io.github.bogdanr.polyorama.core.timemachine.art.MappedPainter
import io.github.bogdanr.polyorama.core.timemachine.art.Painter
import io.github.bogdanr.polyorama.core.timemachine.art.Puppet
import io.github.bogdanr.polyorama.core.timemachine.art.Slice
import io.github.bogdanr.polyorama.core.timemachine.art.Stage
import io.github.bogdanr.polyorama.core.timemachine.art.World
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * A world's walkers coming to a stand and setting off, on the ground they cross, to judge by eye:
 *   hy300-build -q :core:test --tests '*HaltStrip*' -Ptm.dump=<dir> -Ptm.era=interwar
 */
class HaltStrip {
    @Test fun strip() {
        val dir = File(System.getProperty("tm.dump") ?: return); dir.mkdirs()
        val era = System.getProperty("tm.era") ?: "interwar"
        val w = World.of(TimeMachine.ERAS.first { it.key == era })
        val s = Slice(0.0, 16.0, 16.0, 1600, 100, 7L)
        val rows = w.cast.filter { it.puppet.stride > 0 && it.halt != 0.0 }.distinctBy { it.puppet.name }
        if (rows.isEmpty()) return
        val h = 210; val width = System.getProperty("tm.h")?.toInt() ?: 2000     // -Ptm.h=6000: long animals do not cover each other
        val out = BufferedImage(width, h * rows.size, BufferedImage.TYPE_INT_RGB)
        val pose = Puppet.Pose()
        for ((row, r) in rows.withIndex()) {
            fun at(t: Double): Actor? = Stage.actors(w, 7L, t, s).firstOrNull { it.role === r }
            // the first moment it stands
            var t0 = 100.0
            while (t0 < 700 && (at(t0)?.how?.since ?: -1.0) < 0) t0 += 0.1
            val ramp = (0.9 / Stage.cadence(r)).coerceIn(0.8, 5.0); val hold = if (Stage.cadence(r) > 0.3) 4.5 else 13.0
            val times = listOf(-1.4, -0.9, -0.5, -0.2, 0.0).map { it * ramp } + listOf(0.3, 0.6, 1.2) + listOf(hold * 0.6, hold - 0.25 * ramp, hold + 0.15 * ramp, hold + 0.5 * ramp, hold + 0.9 * ramp)
            val p = r.puppet
            val sc = h * 0.80f / p.height.toFloat() * (if (p.name == "sauropod") 1f else 0.95f)
            val layer = AwtPainter(width, h)
            val lp: Painter = w.beasts?.on(layer) ?: layer
            for ((k, dt) in times.withIndex()) {
                val a = at(t0 + dt) ?: continue
                a.pose(pose)
                val ox = width * (k + 0.45f) / times.size; val oy = h * 0.96f
                for (i in 0 until pose.n) {
                    if (pose.k[i] <= 0.3f || p.parts[pose.part[i]].light) continue
                    val o = i * 6; val m = pose.m
                    p.parts[pose.part[i]].paint(MappedPainter(lp, m[o] * sc, -m[o + 1] * sc, m[o + 2] * sc, -m[o + 3] * sc, ox + m[o + 4] * sc, oy - m[o + 5] * sc))
                }
            }
            for (y in 0 until h) for (x in 0 until width) {
                val c = layer.image.getRGB(x, y); val a = (c ushr 24) / 255.0
                fun ch(q: Int) = (((c ushr q) and 255) * a + 40 * (1 - a)).toInt().coerceIn(0, 255)
                out.setRGB(x, y + row * h, (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
            }
        }
        ImageIO.write(out, "png", File(dir, "halt-$era.png"))
    }
}
