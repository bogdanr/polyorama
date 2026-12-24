package io.github.bogdanr.polyorama.core.remote

import kotlin.math.abs

/** Which items of a menu row longer than the wall are in view. */
object MenuRow {
    /**
     * The first item drawn, of [n] with room for [visible]. The remote's focus sits in the middle, so the row moves with
     * every press. Under the mouse that would run away: the item pointed at slides off and the next one comes under the
     * pointer. So while a pointer moves the focus the row stays at [pin] (-1 = not a pointer) until the focus leaves the view.
     */
    fun first(focus: Int, n: Int, visible: Int, pin: Int): Int {
        val end = maxOf(0, n - visible)
        if (pin in 0..end && focus in pin until pin + visible) return pin
        return (focus - visible / 2).coerceIn(0, end)
    }
}

/**
 * Whether a mouse really moved. Android repeats the last position by itself when a screen or the pointer's picture
 * changes, and a forgotten mouse must not take the focus from the remote.
 */
class MouseTravel(private val least: Float = 2f) {
    private var x = Float.NaN
    private var y = Float.NaN

    /** [nx], [ny] in px; true once it is [least] px from where it last counted. The first position only starts the count. */
    fun moved(nx: Float, ny: Float): Boolean {
        if (x.isNaN()) { x = nx; y = ny; return false }
        if (abs(nx - x) < least && abs(ny - y) < least) return false
        x = nx; y = ny
        return true
    }
}
