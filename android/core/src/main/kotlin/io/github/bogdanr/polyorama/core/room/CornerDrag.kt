package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.math.hypot

/**
 * One coordinate of a corner being dragged (panel 0..1). The panel's edge holds it: past the edge there is no
 * light, so going there takes a pull of [PULL] beyond the edge, and a drag that only means "all the way" stops
 * exactly on it. Pulled back, it leaves the edge at once. The web's finetune.js `edge` does the same.
 */
class EdgeAxis(value: Double) {
    enum class Event { NONE, HIT, PASSED }

    var value = value; private set
    private var pull = 0.0

    fun move(d: Double): Event {
        val edge = value == 0.0 || value == 1.0
        val out = if (value == 0.0) -d else d
        if (edge && out > 0) {
            pull += out
            if (pull <= PULL) return Event.NONE
            value += if (value == 0.0) PULL - pull else pull - PULL
            pull = 0.0
            return Event.PASSED
        }
        pull = 0.0
        val from = value; val to = from + d
        val hit = when { from in 0.0..1.0 && to <= 0.0 && from > 0.0 -> 0.0; from in 0.0..1.0 && to >= 1.0 && from < 1.0 -> 1.0; else -> null }
        if (hit != null) { value = hit; pull = abs(to - hit).coerceAtMost(PULL / 2); return Event.HIT }
        value = to.coerceIn(-0.5, 1.5)
        return Event.NONE
    }

    companion object { const val PULL = 0.06 }
}

/**
 * The phone as a trackpad for the projector's corners: finger travel in millimetres to panel widths. The eyes are
 * on the wall, so a slow finger moves the corner finely ([SLOW] of the width a millimetre, about 4 of 1920 pixels)
 * and a quick one moves it far ([FAST]).
 */
object CornerPad {
    const val SLOW = 0.002
    const val FAST = 0.012
    /** Finger speeds (mm/s) where the gain starts to grow and where it is full. */
    const val SLOW_AT = 15.0
    const val FAST_AT = 150.0

    /** Panel widths a millimetre of travel moves the corner, at [speed] mm/s. */
    fun gain(speed: Double): Double {
        val k = ((speed - SLOW_AT) / (FAST_AT - SLOW_AT)).coerceIn(0.0, 1.0)
        return SLOW + (FAST - SLOW) * k * k * (3 - 2 * k)
    }

    fun gain(dxMm: Double, dyMm: Double, ms: Long) = gain(hypot(dxMm, dyMm) * 1000 / ms.coerceAtLeast(1))

    /** The whole picture ([q]: TL, TR, BR, BL) moved by [dx], [dy] and scaled by [k] about its middle, kept in the light it is in. */
    fun moveAll(q: List<Pt>, dx: Double, dy: Double, k: Double): List<Pt> {
        val c = Pt(q.sumOf { it.x } / 4, q.sumOf { it.y } / 4)
        val s = q.map { Pt(c.x + (it.x - c.x) * k, c.y + (it.y - c.y) * k) }
        fun fit(v: List<Double>, was: List<Double>, d: Double): Double {
            val lo = minOf(0.0, was.min()); val hi = maxOf(1.0, was.max())
            return if (v.max() - v.min() > hi - lo + 1e-9) Double.NaN else d.coerceIn(lo - v.min(), hi - v.max())
        }
        val x = fit(s.map { it.x }, q.map { it.x }, dx); val y = fit(s.map { it.y }, q.map { it.y }, dy)
        if (x.isNaN() || y.isNaN()) return if (k == 1.0) q else moveAll(q, dx, dy, 1.0)
        val w = maxOf(s[1].x - s[0].x, s[2].x - s[3].x); val h = maxOf(s[3].y - s[0].y, s[2].y - s[1].y)
        if (k < 1 && (w < MIN || h < MIN)) return moveAll(q, dx, dy, 1.0)
        return s.map { Pt(it.x + x, it.y + y) }
    }
    private const val MIN = 0.3
}
