package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.pow

/**
 * A world by night (owner 2026-11-28: "nu respecți nimic din standardul Polyorama în care fundalul e
 * întunecat ca să avem contrast mare"; AGENTS.md design system: crisp light on a black wall). The
 * worlds are painted in their own colours as by day; this grade turns every colour into the same
 * colour under the moon: its hue kept, its light falling off steeply ([power]), so a body goes
 * almost black while the edges painted lightest (the rims [Land.lit] puts on everything facing the
 * sky) stay as thin moonlit lines, and [moon]'s hue creeps into what is lit. What gives its own
 * light (windows, fire, lava, lamps, aurora) is painted inside [Painter.lights] and is not graded.
 */
class Night(
    /** The light of the lightest paint (0..1). */
    val gain: Double = 0.62,
    /** How fast mid tones go to black: 1 = evenly dimmer, 3 = only the lightest paint stays lit. */
    val power: Double = 3.0,
    /** The moonlight's colour. */
    val moon: Int = 0xFFB4C6F0.toInt(),
    /** How much of the moon's hue the lit paint takes. */
    val cool: Double = 0.40,
) {
    private val mr = ((moon ushr 16) and 255) / 255.0
    private val mg = ((moon ushr 8) and 255) / 255.0
    private val mb = (moon and 255) / 255.0
    private val ml = 0.2126 * mr + 0.7152 * mg + 0.0722 * mb

    /** [c] (ARGB) by night. */
    fun grade(c: Int): Int {
        val a = c ushr 24
        val r = ((c ushr 16) and 255) / 255.0
        val g = ((c ushr 8) and 255) / 255.0
        val b = (c and 255) / 255.0
        val l = 0.2126 * r + 0.7152 * g + 0.0722 * b
        if (l <= 1e-4) return c and 0xFF000000.toInt()
        val nl = gain * l.pow(power)
        val k = nl / l
        val t = cool
        fun ch(v: Double, m: Double) = ((v * k * (1 - t) + nl * m / ml * t) * 255).coerceIn(0.0, 255.0).toInt()
        return (a shl 24) or (ch(r, mr) shl 16) or (ch(g, mg) shl 8) or ch(b, mb)
    }

    fun grade(i: Ink): Ink = when (i) {
        is Ink.Solid -> Ink.Solid(grade(i.argb))
        is Ink.Linear -> Ink.Linear(i.x0, i.y0, i.x1, i.y1, IntArray(i.colors.size) { grade(i.colors[it]) }, i.stops)
        is Ink.Radial -> Ink.Radial(i.cx, i.cy, i.r, IntArray(i.colors.size) { grade(i.colors[it]) }, i.stops)
    }

    /** [base] seen by this night: everything painted on it is graded, except inside [Painter.lights]. */
    fun on(base: Painter): Painter = NightPainter(base, this)
}

private class NightPainter(private val base: Painter, private val night: Night) : Painter {
    private var lit = 0
    override val width get() = base.width
    override val height get() = base.height
    private fun ink(i: Ink) = if (lit > 0) i else night.grade(i)
    override fun fill(shape: Shape, ink: Ink) = base.fill(shape, ink(ink))
    override fun stroke(shape: Shape, ink: Ink, width: Float) = base.stroke(shape, ink(ink), width)
    override fun clip(shape: Shape, draw: () -> Unit) = base.clip(shape, draw)
    override fun lights(draw: () -> Unit) {
        lit++
        try { draw() } finally { lit-- }
    }
    override val lang get() = base.lang
    override fun text(s: String, x: Float, y: Float, size: Float, ink: Ink, align: Int, bold: Boolean) = base.text(s, x, y, size, ink(ink), align, bold)
}
