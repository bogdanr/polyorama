package io.github.bogdanr.polyorama.core.timemachine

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
 * Those who come to the room ([io.github.bogdanr.polyorama.core.timemachine.art.Guest]), moment by moment, each row the
 * whole room (eight walls), without the land, to judge their way and their walk by eye:
 *   hy300-build -q :core:test --tests '*GuestStrip*' -Ptm.dump=<dir> -Ptm.era=ice [-Ptm.visit=11 -Ptm.step=4 -Ptm.rows=16 -Ptm.h=180]
 * (dinosaurs: the prowl, -Ptm.prowl=<from> [-Ptm.heard=<s>])
 */
class GuestStrip {
    @Test fun strip() {
        val dir = File(System.getProperty("tm.dump") ?: return); dir.mkdirs()
        fun num(k: String, d: Double) = System.getProperty(k)?.toDouble() ?: d
        val era = System.getProperty("tm.era") ?: "ice"
        val w = World.of(TimeMachine.ERAS.first { it.key == era })
        val total = 8 * 16.0 / 9
        val s = Slice(0.0, total, total, 1600, 100, 7L)
        val h = num("tm.h", 180.0).toInt(); val rows = num("tm.rows", 16.0).toInt(); val width = (h * total).toInt()
        val only = System.getProperty("tm.wall")?.toDouble()          // one wall wide, this one's (it may be a half)
        val x0 = (only ?: 0.0) * 16 / 9; val cut = if (only == null) width else h * 16 / 9
        val out = BufferedImage(cut, h * rows, BufferedImage.TYPE_INT_RGB)
        val pose = Puppet.Pose()
        val prowl = System.getProperty("tm.prowl")?.toDouble()
        for (row in 0 until rows) {
            val u = row * num("tm.step", 5.0)
            val actors = Stage.actors(w, 7L, 100 + u, s, visit = if (prowl != null) -1.0 else num("tm.visit", 11.0) + u,
                prowl = prowl?.let { Prowl(7L, 0, System.getProperty("tm.heard")?.toDouble()) to it + u }).filter { it.depth >= 0 }
            val layer = AwtPainter(cut, h)
            for (a in actors) for (turn in listOf(0.0, -total, total)) {
                val lp: Painter = w.beasts?.on(layer) ?: layer
                a.pose(pose); if (a.tilt != 0.0) pose.turn(a.tilt)
                val sc = (a.size / a.role.puppet.height * h).toFloat(); val d = a.dir.toFloat()
                val ox = ((a.x + turn - x0) * h).toFloat(); val oy = ((1 - a.y) * h).toFloat()
                for (i in 0 until pose.n) {
                    val part = a.role.puppet.parts[pose.part[i]]
                    if (pose.k[i] < 0.3f || part.light && a.role.puppet.name == "mammoth") continue
                    val o = i * 6; val m = pose.m
                    part.paint(MappedPainter(lp, d * m[o] * sc, -m[o + 1] * sc, d * m[o + 2] * sc, -m[o + 3] * sc, ox + d * m[o + 4] * sc, oy - m[o + 5] * sc))
                }
            }
            for (y in 0 until h) for (x in 0 until cut) {
                val c = layer.image.getRGB(x, y); val a = (c ushr 24) / 255.0
                val bg = if ((only == null && x % (h * 16 / 9) == 0) || y == 0) 110 else 46
                fun ch(q: Int) = (((c ushr q) and 255) * a + bg * (1 - a)).toInt().coerceIn(0, 255)
                out.setRGB(x, y + row * h, (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
            }
        }
        ImageIO.write(out, "png", File(dir, "guests-$era.png"))
    }
}
