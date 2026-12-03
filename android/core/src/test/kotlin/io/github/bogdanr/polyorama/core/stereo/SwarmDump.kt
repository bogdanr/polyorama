package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.room.Cabin
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.test.Test

/**
 * Prism's swarm drawn on the host, to look at its forms from a desk when no wall is on:
 * `SWARM_DUMP=<dir> hy300-build :core:test --tests '*SwarmDump*'` writes, for a few moments, the
 * room unfolded: the ceiling above, the four walls of a square room side by side (left, front,
 * right, back), the floor below. The wall draws the same beads with the same numbers (PrismDraw).
 */
class SwarmDump {
    @Test fun dump() {
        val dir = System.getenv("SWARM_DUMP")?.takeIf { it.isNotBlank() } ?: return
        File(dir).mkdirs()
        val w = 640; val h = 360
        val light = Chroma.Light(Chroma.DEFAULT_RED_LIGHT / 100f, Chroma.DEFAULT_GREEN_LIGHT / 100f, Chroma.DEFAULT_BLUE_LIGHT / 100f)
        val steps = intArrayOf(0xFF0000FF.toInt(), 0xFF00FFFF.toInt(), 0xFF00FF00.toInt(), 0xFFFFFF00.toInt(), 0xFFFF0000.toInt())
        val walls = listOf(-PI / 2, 0.0, PI / 2, PI).map { Cabin.View(it, 0.5, 0.0, 0.0) }
        val views = listOf(Triple(Cabin.View(0.0, Cabin.CEILING, 0.0, 0.0, Cabin.UP), 1, 0)) +
            walls.mapIndexed { i, v -> Triple(v, i, 1) } + listOf(Triple(Cabin.View(0.0, Cabin.FLOOR, 0.0, 0.0, Cabin.DOWN), 1, 2))
        val b = DoubleArray(3); val o = DoubleArray(2)
        // each form twice, and the middle of the flight to it
        val times = Swarm.FORMS.indices.flatMap { k -> listOf(k * Swarm.HOLD_S + Swarm.MORPH_S / 2, k * Swarm.HOLD_S + 12, k * Swarm.HOLD_S + 20) }
        for (t in times) {
            val img = BufferedImage(4 * w + 6, 3 * h + 4, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(24, 24, 24); g.fillRect(0, 0, img.width, img.height)
            val order = (0 until Swarm.N).map { i -> Swarm.bead(i, t, b); i to b[Swarm.RHO] }.sortedByDescending { it.second }
            for ((view, col, row) in views) {
                val x0 = col * (w + 2); val y0 = row * (h + 2)
                g.setClip(x0, y0, w, h)
                g.color = Color.BLACK; g.fillRect(x0, y0, w, h)
                val win = Swarm.Window(view)
                for ((i, lnRho) in order) {
                    Swarm.bead(i, t, b)
                    if (!win.meets(b[Swarm.AZ], b[Swarm.V], o)) continue
                    val x = x0 + w / 2 + o[0] * w; val y = y0 + h / 2 - o[1] * w
                    val r = 6.5 * Swarm.size(lnRho) * w / 1280.0
                    val d = Swarm.depth(lnRho) * (steps.size - 1)
                    val k = Math.floor(d).toInt().coerceAtMost(steps.size - 2)
                    val f = Swarm.smooth(((d - k - 0.35) / 0.3).coerceIn(0.0, 1.0))
                    fun ch(sh: Int) = Math.round(((steps[k] shr sh) and 0xFF) * (1 - f) + ((steps[k + 1] shr sh) and 0xFF) * f).toInt()
                    val c = light.argb((0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
                    g.color = Color.BLACK
                    g.fill(java.awt.geom.Ellipse2D.Double(x - r - 0.8, y - r - 0.8, 2 * r + 1.6, 2 * r + 1.6))
                    g.color = Color(c)
                    g.fill(java.awt.geom.Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r))
                }
            }
            g.dispose()
            ImageIO.write(img, "png", File(dir, "swarm-%03d.png".format(t.toInt())))
        }
    }
}
