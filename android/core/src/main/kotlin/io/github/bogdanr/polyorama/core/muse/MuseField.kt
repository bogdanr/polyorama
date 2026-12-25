package io.github.bogdanr.polyorama.core.muse

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The electric field around the wearer, from the mains hum at the two ear electrodes (owner's tests of 2026-12-25):
 * the body is an antenna, 3-15 µV away from cables, 100-700 next to a laptop on its charger.
 *
 * - [level]: how strong, µV RMS. It follows voltage, not current: a heater that is off but plugged in reads the same.
 * - [lean]: -1..1, which ear it favours, against the middle of what this person showed lately (the band sits closer on
 *   one side: the owner's right ear is 7 dB up for good). It follows the head (one slow turn swung it by 20 dB), but it
 *   is the direction of the FIELD: it does not say where the appliance is (a laptop on the left made the right ear louder).
 * - [relief]: a disturbance that hid the signal is gone (the laptop was put away).
 *
 * Never a wiring tester. Fed by [Muse] after each TP10 packet.
 */
class MuseField {
    /** µV RMS over the ears in contact, smoothed; NaN with none. */
    var level = Double.NaN; private set
    var lean = 0.0; private set
    /** The lowest [level] held for [HOLD_S] since the band is on. */
    var lowest = Double.NaN; private set
    /** The last [HIST] levels, [HIST_S] apart, oldest at [histPos]; NaN = nothing yet. */
    val hist = DoubleArray(HIST) { Double.NaN }
    var histPos = 0; private set
    /** Times the hum fell from above [EegChannel.HUM_POOR_UV] to little; from and to, µV (the louder ear). */
    var relief = 0; private set
    var reliefFrom = 0.0; private set
    var reliefTo = 0.0; private set

    private var logLevel = Double.NaN
    private var balance = Double.NaN
    private var hi = 0.0
    private var lo = 0.0
    private var slow = Double.NaN
    private var steadyS = 0.0
    private var histS = 0.0
    private var worst = 0.0
    private var loudS = 0.0
    private var calmS = 0.0

    /** Hum at the left and right ear, µV RMS, and whether each touches the skin; [dt] s since the last call. */
    fun add(left: Double, right: Double, leftOn: Boolean, rightOn: Boolean, dt: Double) {
        if (!leftOn && !rightOn) { off(); return }
        val now = when { !leftOn -> right; !rightOn -> left; else -> sqrt((left * left + right * right) / 2) }
        val k = 1 - exp(-dt / SMOOTH_S)
        val l = ln(now + 0.1)
        logLevel = if (logLevel.isNaN()) l else logLevel + (l - logLevel) * k
        level = exp(logLevel) - 0.1
        if (leftOn && rightOn) turn(20 * log10((right + FLOOR_UV) / (left + FLOOR_UV)), k, dt) else lean += (0 - lean) * k
        // the quietest: a slower mean, once it had the time to settle
        slow = if (slow.isNaN()) level else slow + (level - slow) * (1 - exp(-dt / HOLD_S))
        steadyS += dt
        if (steadyS > 2 * HOLD_S && (lowest.isNaN() || slow < lowest)) lowest = slow
        histS += dt
        if (histS >= HIST_S) { histS = 0.0; hist[histPos] = level; histPos = (histPos + 1) % HIST }
        gone(max(if (leftOn) left else 0.0, if (rightOn) right else 0.0), dt)
    }

    private fun turn(b: Double, k: Double, dt: Double) {
        if (balance.isNaN()) { balance = b; hi = b; lo = b }
        balance += (b - balance) * k
        // the middle of the last minute or so: both ends creep in, and move out at once
        val creep = (hi - lo) * dt / FORGET_S
        hi = max(balance, hi - creep); lo = min(balance, lo + creep)
        lean = ((balance - (hi + lo) / 2) / max(MIN_SWING_DB, (hi - lo) / 2)).coerceIn(-1.0, 1.0)
    }

    private fun gone(loud: Double, dt: Double) {
        if (loud > EegChannel.HUM_POOR_UV) { loudS += dt; calmS = 0.0; worst = max(worst, loud); return }
        if (loudS < LOUD_S) { if (loud < CALM_UV) { loudS = 0.0; worst = 0.0 }; return }
        calmS = if (loud < CALM_UV) calmS + dt else 0.0
        if (calmS < LOUD_S) return
        relief++; reliefFrom = worst; reliefTo = loud
        loudS = 0.0; calmS = 0.0; worst = 0.0
    }

    /** No ear in contact: an electrode in the air hums too, and says nothing. */
    private fun off() {
        level = Double.NaN; logLevel = Double.NaN; slow = Double.NaN; steadyS = 0.0; lean = 0.0
        loudS = 0.0; calmS = 0.0; worst = 0.0
    }

    fun reset() {
        off(); balance = Double.NaN; lowest = Double.NaN; hist.fill(Double.NaN); histPos = 0; histS = 0.0; relief = 0
    }

    companion object {
        const val SMOOTH_S = 0.3
        /** Added to both ears: at 2-3 µV their ratio is noise. */
        const val FLOOR_UV = 1.0
        const val MIN_SWING_DB = 5.0
        const val FORGET_S = 90.0
        const val HOLD_S = 2.0
        const val LOUD_S = 2.0
        const val CALM_UV = 60.0
        const val HIST = 240
        const val HIST_S = 0.25
        /** Below this the room is quiet to the band; [CALM_UV] = still harmless; above [EegChannel.HUM_POOR_UV] it hides the signal. */
        const val QUIET_UV = 15.0

        /** 0..1 on a log scale, 3 to 400 µV: what the wall draws. */
        fun strength(uv: Double): Double = if (uv.isNaN()) 0.0 else ((ln(max(uv, 1.0)) - ln(3.0)) / (ln(400.0) - ln(3.0))).coerceIn(0.0, 1.0)
    }
}

/**
 * The lines of a uniform field around a round head (a conductor): they bend and meet it at right angles. In head units
 * (radius 1), the field along x; the wall turns, scales and thins them. One line per `offset`: `y (1 + 1/r²) = offset`.
 */
object FieldLines {
    /** Points (x, y, x, y, …) of the line [offset] from x = -[reach] to [reach], [step] apart; the head cuts it in two pieces. */
    fun line(offset: Double, reach: Double, step: Double): List<FloatArray> {
        val out = ArrayList<FloatArray>(2)
        var cur = ArrayList<Float>()
        val k = abs(offset); val s = if (offset < 0) -1 else 1
        var x = -reach
        while (x <= reach + 1e-9) {
            val y = solve(k, x)
            if (y.isNaN()) { if (cur.size >= 4) out += cur.toFloatArray(); cur = ArrayList() } else { cur += x.toFloat(); cur += (s * y).toFloat() }
            x += step
        }
        if (cur.size >= 4) out += cur.toFloatArray()
        return out
    }

    private fun g(x: Double, y: Double) = y * (1 + 1 / (x * x + y * y))

    private fun solve(k: Double, x: Double): Double {
        var a = sqrt(max(0.0, 1 - x * x)); var b = max(k, a)
        if (abs(x) < 1 && g(x, a) > k) return Double.NaN // inside the head
        repeat(40) { val m = (a + b) / 2; if (m > 0 && g(x, m) > k) b = m else a = m }
        return (a + b) / 2
    }
}
