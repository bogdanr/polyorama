package io.github.bogdanr.polyorama.core.midi

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The pad's own lights from a [SurfaceView] (SMC-PAD plan PD7): our palette as LED RGB.
 *
 * The wall's colours are sRGB; an LED's channels are linear light (PWM). So each channel is linearised (γ 2.2),
 * which keeps an accent's hue (the wall's cyan has a little red that a raw value would turn white on the pad), then
 * scaled so its strongest channel lands on the level: OFF = truly off (0 0 0), LIT = [LIT] (dim, "has content"),
 * BRIGHT = full (playing, selected, held), the playhead = full white.
 */
object SmcPadColours {
    /** LIT's share of full brightness, linear (about half as bright to the eye). */
    const val LIT = 0.12
    /** A channel this low after scaling is dropped, so a dim colour never takes a stray tint. */
    private const val FLOOR = 3

    fun led(color: Int, level: SurfaceView.Level, playhead: Boolean = false, glow: Double = 0.0): Int {
        if (playhead) return 0xFFFFFF
        if (level == SurfaceView.Level.OFF || (color and 0xFFFFFF) == 0) return 0
        return scaled(color, if (glow > 0.0) glow else if (level == SurfaceView.Level.BRIGHT) 1.0 else LIT)
    }

    /** [color] (sRGB) at [share] (0..1) of full brightness, as LED RGB. */
    fun scaled(color: Int, share: Double): Int {
        val lin = DoubleArray(3) { k -> (((color shr (16 - 8 * k)) and 0xFF) / 255.0).pow(2.2) }
        val top = lin.max()
        if (top <= 0.0 || share <= 0.0) return 0
        var out = 0
        for (k in 0 until 3) {
            var v = (lin[k] / top * share.coerceAtMost(1.0) * 255).roundToInt()
            if (v < FLOOR) v = 0
            out = out or (v.coerceIn(0, 255) shl (16 - 8 * k))
        }
        return out
    }

    /** The 16 pads of [v] as LED RGB, pad 1 first. */
    fun of(v: SurfaceView): IntArray = IntArray(16) { i -> v.pads.getOrNull(i)?.let { led(it.color, it.level, it.playhead, it.glow) } ?: 0 }

    /** A rainbow's colour [i] of [n] (full saturation), sRGB: Pad Live's opening chase. */
    fun rainbow(i: Int, n: Int): Int {
        val h = (i.toDouble() / n.coerceAtLeast(1)) * 6.0
        val x = 1 - kotlin.math.abs(h % 2 - 1)
        val (r, g, b) = when (h.toInt()) { 0 -> Triple(1.0, x, 0.0); 1 -> Triple(x, 1.0, 0.0); 2 -> Triple(0.0, 1.0, x)
            3 -> Triple(0.0, x, 1.0); 4 -> Triple(x, 0.0, 1.0); else -> Triple(1.0, 0.0, x) }
        return ((r * 255).roundToInt() shl 16) or ((g * 255).roundToInt() shl 8) or (b * 255).roundToInt()
    }
}

/**
 * Which pad lights to send, and when (PD7). 32 lights: bank A's pads 1-16 (slots 0-15) and bank B's (16-31); the pad
 * shows the bank it is on, and PAD BANK sends nothing, so both banks are kept painted.
 *
 * - Only lights whose colour changed are sent, at most [perSecond] a second (a small burst of [BURST]), the bank the pad
 *   plays in first.
 * - [Policy.FULL]: every change is followed (the playhead, a hit flashing). [Policy.ON_MODE]: new colours are taken only
 *   when the [want] key (target and mode) changes, for a pad whose writes might be stored (PD7's gate).
 *
 * Not thread-safe: one thread (the lights' own) uses it.
 */
class SmcPadPainter(@Volatile var policy: Policy, private val perSecond: Int = 20) {
    enum class Policy { FULL, ON_MODE }

    private val wanted = IntArray(SLOTS) { -1 }
    private val shown = IntArray(SLOTS) { -1 }
    private var key: String? = null
    private var credit = BURST.toDouble()
    private var lastMs = Long.MIN_VALUE

    /** New colours for the 32 lights ([colours], LED RGB); true when they were taken (see [Policy]). */
    fun want(colours: IntArray, key: String): Boolean {
        require(colours.size == SLOTS)
        if (policy == Policy.ON_MODE && key == this.key && wanted[0] >= 0) return false
        this.key = key
        colours.copyInto(wanted)
        return true
    }

    /** What light [slot] should show (−1 = nothing asked yet). */
    fun wanted(slot: Int) = wanted[slot]
    /** What light [slot] was last sent (−1 = unknown). */
    fun shown(slot: Int) = shown[slot]

    /** Lights still to send. */
    fun pending(): Int = (0 until SLOTS).count { wanted[it] >= 0 && wanted[it] != shown[it] }

    /**
     * The lights to send now (slots), within the budget; the caller sends each and calls [sent]. [bank] = the bank the
     * pad plays in (its lights first).
     */
    fun take(now: Long, bank: Int): IntArray {
        if (lastMs != Long.MIN_VALUE) credit = minOf(BURST.toDouble(), credit + (now - lastMs).coerceAtLeast(0) * perSecond / 1000.0)
        lastMs = now
        val n = credit.toInt()
        if (n <= 0) return IntArray(0)
        val out = ArrayList<Int>(n)
        val first = if (bank == 1) 16 else 0
        for (k in 0 until SLOTS) {
            if (out.size >= n) break
            val s = (first + k) % SLOTS
            if (wanted[s] >= 0 && wanted[s] != shown[s]) out += s
        }
        credit -= out.size
        return out.toIntArray()
    }

    fun sent(slot: Int, rgb: Int) { shown[slot] = rgb }

    /** The pad's lights are unknown again (a new session): everything is sent afresh. */
    fun forget() { shown.fill(-1); key = null }

    companion object {
        const val SLOTS = 32
        const val BURST = 3
    }
}
