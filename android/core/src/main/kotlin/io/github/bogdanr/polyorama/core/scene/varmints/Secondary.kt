package io.github.bogdanr.polyorama.core.scene.varmints

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Phase 1.3 of the City Varmints plan: **secondary motion** — the parts that keep moving after
 * the body has decided where to go. A tail that lags a turn, an antenna that sweeps while the
 * head is still, a wing that smears at the top of its stroke, a slime trail that dissolves, a
 * silk thread that sways. They are cheap, they are pure functions of time and distance, and they
 * are what makes a white outline read as alive rather than as a cut-out.
 *
 * Everything is written straight into a [PoseBuf] as white capsules (a thread and a slime trail
 * are shadows too, so they are white) or returned as a scalar the rig folds into its own parts.
 * No allocation per frame: the wall draws up to 60 creatures at 30 fps on ~495 MB of RAM.
 */
object Secondary {
    private const val TAU = 2.0 * PI

    /**
     * Antenna or whisker sweep in radians. [rate] is rad/s, [amp] the half-swing, [phase] lets
     * the two sides of a head move out of step (a real pair never sweeps in perfect unison).
     */
    fun sweep(t: Double, rate: Double, amp: Double, phase: Double = 0.0): Double =
        amp * sin(t * rate + phase)

    /**
     * Wing blur 0..1: 0 at mid-stroke (the membrane is sharp) and 1 at the turnarounds (where a
     * camera would smear it). The renderer widens the wing and softens its edge by this much.
     */
    fun blur(t: Double, rate: Double): Double = 1.0 - abs(sin(t * rate))

    /** A membrane wing's flap angle in 0..1 (bat, moth, butterfly). */
    fun flap(t: Double, rate: Double): Double = 0.5 + 0.5 * cos(t * rate)

    /**
     * A lagging tail chain, written as tapered capsules. The whip grows toward the tip and with
     * [speed] (a resting rat's tail hangs, a running one whips), and each segment lags the one
     * before it, so the chain curves instead of swinging as one stick.
     *
     * [dirX] is where the tail points (-1 = behind a creature facing +x). [rise] lifts the chain
     * (a fox's brush) or drops it (a rat's bare tail). [bushy] fattens the middle of the chain.
     */
    fun tail(
        o: PoseBuf,
        rootX: Double, rootY: Double, len: Double, dirX: Double,
        t: Double, speed: Double,
        n: Int = 7, thick: Double = 1.0, rise: Double = 0.0, bushy: Double = 0.0,
    ) {
        if (len <= 1e-6) return
        val amp = len * (0.06 + 0.16 * (speed / 2.0).coerceIn(0.0, 1.0))
        var px = rootX
        var py = rootY
        for (k in 1..n) {
            val u = k / n.toDouble()
            val nx = rootX + dirX * len * u
            val ny = rootY + len * rise * u + amp * sin(t * 2.2 - u * 3.0) * u
            val env = if (bushy > 0) 0.45 + 0.55 * sin(PI * u) else 1.0
            val r = (0.030 * (1.0 - 0.7 * u) + 0.006) * env * thick
            o.cap(px, py, nx, ny, r, r * 0.88)
            px = nx
            py = ny
        }
    }

    /**
     * A fading slime trail behind a slug or a snail: [n] capsules whose radius falls to nothing,
     * so the trail dissolves instead of ending in a hard line. It waves with the body's own
     * travel ([dist]), which is what makes it read as something left behind.
     */
    fun slime(
        o: PoseBuf, rootX: Double, rootY: Double, len: Double,
        t: Double, dist: Double, n: Int = 8, r0: Double = 0.020,
    ) {
        if (len <= 1e-6) return
        var px = rootX
        var py = rootY
        for (k in 1..n) {
            val u = k / n.toDouble()
            val nx = rootX - len * u
            val ny = rootY + 0.012 * sin(dist * 2.0 - u * 4.0)
            val r = r0 * (1.0 - u) * (1.0 - u)
            if (r < 1e-4) break
            o.cap(px, py, nx, ny, r, r * 0.90)
            px = nx
            py = ny
        }
    }

    /**
     * A silk thread from the top edge down to the creature's body, in creature units: [len] is
     * how much thread is paid out. A slow sway keeps it from looking like a ruler, and the sway
     * grows toward the body (the anchor at the top never moves).
     */
    fun thread(o: PoseBuf, len: Double, t: Double, swayAmp: Double = 0.020) {
        if (len <= 1e-6) return
        val n = 6
        var px = 0.0
        var py = len
        for (k in 1..n) {
            val u = k / n.toDouble()
            val x = swayAmp * sin(t * 1.1 + u * 2.0) * u
            val y = len * (1.0 - u)
            o.cap(px, py, x, y, 0.008, 0.008)
            px = x
            py = y
        }
    }

    /** Test hook: the tail chain's tip offset, without a PoseBuf. */
    fun tailTip(len: Double, dirX: Double, t: Double, speed: Double, rise: Double = 0.0): DoubleArray {
        val amp = len * (0.06 + 0.16 * (speed / 2.0).coerceIn(0.0, 1.0))
        return doubleArrayOf(
            dirX * len,
            len * rise + amp * sin(t * 2.2 - 3.0),
        )
    }

    /** Test hook: the slime trail's radius at [u] (0 at the body, 1 at the tip). */
    fun slimeRadius(u: Double, r0: Double = 0.020): Double =
        if (u !in 0.0..1.0) 0.0 else r0 * (1.0 - u) * (1.0 - u)

    /** Test hook: the thread's sideways offset at [u] (0 at the top, 1 at the body). */
    fun threadSway(u: Double, t: Double, swayAmp: Double = 0.020): Double =
        swayAmp * sin(t * 1.1 + u * 2.0) * u
}
