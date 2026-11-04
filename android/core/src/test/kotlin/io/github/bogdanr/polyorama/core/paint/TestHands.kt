package io.github.bogdanr.polyorama.core.paint

/**
 * [person]'s brush pulled back from the air canvas at [x], [y] from [t]: held there long enough for
 * the studio to tell a lift from a depth glitch ([PaintStudio.GATE_HOLD_MS]). Returns the time after.
 */
internal fun PaintStudio.lift(person: Int, x: Float, y: Float, t: Long, stature: Float = 1.75f): Long {
    var u = t
    while (u <= t + PaintStudio.GATE_HOLD_MS + 32) { hand(person, 0, x, y, 0f, stature, true, u); u += 16 }
    return u
}
