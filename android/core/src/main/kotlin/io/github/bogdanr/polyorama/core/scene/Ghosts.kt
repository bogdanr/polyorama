package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Where one ghost is, in world px (art plan v3, H2 "Fantome"). The world is the strip of walls
 * side by side, [WALL_W] x [WALL_H] px each; wall w shows x in [w * WALL_W, (w + 1) * WALL_W).
 *
 * [size] = px per ghost unit (head radius 0.32, hem ~0.9 below the head centre), [alpha] 0..1,
 * [tilt] radians (y up), [flip] ±1 (facing), [phase] drives the hem and body wave, [mouth] 0..1.
 */
data class GhostPose(
    val x: Double, val y: Double, val size: Double, val alpha: Double,
    val tilt: Double, val phase: Double, val flip: Double, val mouth: Double,
)

/**
 * The ghosts as pure functions of (seed, index, time): every wall computes the same ghosts and
 * draws its own slice, so they leave one wall and enter the next with no message. Ghost i never
 * depends on how many ghosts there are (stable population): raising the count adds ghosts, the
 * ones already there keep floating where they were.
 *
 * The count setting is ghosts **per wall** (what one wall shows on average), not in the whole
 * room: the room holds [population] ghosts, spread over every wall and the margins. Until
 * 2026-10-12 it was the room total, so count 5 on three walls showed 1-2 ghosts per wall
 * (owner: "only 2 drawn").
 */
object Ghosts {
    const val WALL_W = 1280.0
    const val WALL_H = 720.0
    /** Highest count setting (ghosts per wall). */
    const val MAX = 5
    /** Fraction of the time a ghost is shown (the rest it has faded out, see [ghost]). */
    const val SHOWN = 0.8
    /** Ghosts in the room at most: [MAX] per wall on 5 walls, with the margins. */
    const val MAX_POPULATION = 36
    /** Ghosts wrap around beyond the outer walls with this much room, so they leave fully. */
    const val MARGIN = 360.0
    const val KIND_PASS = 1
    /** Mean seconds between two "passes" (a big ghost sweeping the room) for never/rare/often. */
    val PASS_EVERY_S = doubleArrayOf(0.0, 150.0, 50.0)
    const val PASS_S = 12.0
    /** px per ghost unit of a mid-depth ghost (owner 2026-10-12: "a bit bigger", was 95). */
    const val SIZE = 125.0
    const val PASS_SIZE = 270.0

    /** [bold] 0 = shy (stay far, small), 1 = curious (come close, large). */
    fun ghost(seed: Long, i: Int, t: Double, worldW: Double, bold: Double): GhostPose {
        fun u(k: Int) = Rnd.unit(seed, i.toLong(), k.toLong())
        val dir = if (u(0) < 0.5) -1.0 else 1.0
        val speed = 14.0 + 20.0 * u(1)
        val span = worldW + 2 * MARGIN
        val drift = u(4) * span + dir * speed * t
        val x = -MARGIN + (drift - floor(drift / span) * span) + 60.0 * sin(t * (0.09 + 0.07 * u(2)) + 2 * PI * u(3))

        // Depth: far (0) to near (1) and back, slowly. Near = larger and brighter.
        val z = 0.5 + 0.5 * sin(2 * PI * t / (45.0 + 50.0 * u(5)) + 2 * PI * u(6))
        val near = z * (0.45 + 0.55 * bold)
        val size = SIZE * (0.65 + 1.1 * near)
        val y = WALL_H * (0.30 + 0.20 * u(7)) + 35.0 * sin(t * (0.30 + 0.20 * u(8)) + 2 * PI * u(9)) +
            10.0 * sin(t * 1.3 + 2 * PI * u(10)) + 40.0 * near

        // Now and then a ghost fades out and comes back; some cycles it stays away.
        val cycle = 55.0 + 50.0 * u(11)
        val c = (t + cycle * u(12)) / cycle
        val k = floor(c)
        val f = c - k
        val shown = Rnd.unit(seed, i.toLong(), 1000L + k.toLong()) < 0.8
        val vis = if (shown) min(smooth(f / 0.08), smooth((1 - f) / 0.10)) else 0.0

        return GhostPose(
            x = x,
            y = y,
            size = size,
            alpha = vis * (0.55 + 0.45 * z),
            tilt = -dir * 0.10 + 0.07 * sin(t * 0.5 + 2 * PI * u(13)),
            phase = t * (1.0 + 0.4 * u(14)) + 10.0 * u(15),
            flip = dir,
            mouth = (0.25 + 0.35 * sin(t * 0.6 + 2 * PI * u(16))).coerceIn(0.0, 1.0),
        )
    }

    /**
     * Ghosts in a room [worldW] px wide so that one wall shows [perWall] of them on average.
     * Grows with [perWall] (stable population: raising the count only adds ghosts).
     */
    fun population(perWall: Int, worldW: Double): Int {
        if (perWall <= 0) return 0
        val n = ceil(perWall.coerceAtMost(MAX) * (worldW + 2 * MARGIN) / WALL_W / SHOWN - 1e-9).toInt()
        return n.coerceAtMost(MAX_POPULATION)
    }

    /** The room's ghosts for [perWall], then the pass ghost if one is crossing now. */
    fun poses(seed: Long, perWall: Int, t: Double, worldW: Double, bold: Double, passes: Int): List<GhostPose> =
        (0 until population(perWall, worldW)).map { ghost(seed, it, t, worldW, bold) } + listOfNotNull(pass(seed, passes, t, worldW))

    /** Which of the [GhostSynth.VARIANTS] voices pass [e] sings (every wall picks the same). */
    fun passVariant(seed: Long, e: SceneEvent): Int =
        (Rnd.unit(seed, KIND_PASS + 50L, e.slot) * GhostSynth.VARIANTS).toInt().coerceIn(0, GhostSynth.VARIANTS - 1)

    /** The pass crossing now, if any. */
    fun passEvent(seed: Long, passes: Int, t: Double): SceneEvent? {
        val every = PASS_EVERY_S.getOrElse(passes) { 0.0 }
        return Events.active(seed, KIND_PASS, every, PASS_S, t)
    }

    /**
     * Rare event: a big wailing ghost sweeps across every wall in [PASS_S] (~3 s per wall).
     * With a [style] (0 cute, 1 scary) its mouth follows its voice ([GhostSynth.mouth]);
     * without one it gapes the whole way.
     */
    fun pass(seed: Long, passes: Int, t: Double, worldW: Double, style: Int = -1): GhostPose? {
        val e = passEvent(seed, passes, t) ?: return null
        val f = (t - e.startS) / PASS_S
        val dir = if (e.r1 < 0.5) 1.0 else -1.0
        val m = 1.5 * MARGIN
        val x = if (dir > 0) -m + f * (worldW + 2 * m) else worldW + m - f * (worldW + 2 * m)
        return GhostPose(
            x = x,
            y = WALL_H * (0.30 + 0.15 * e.r2) + WALL_H * 0.18 * sin(PI * f),
            size = PASS_SIZE,
            alpha = 0.92 * min(smooth(f / 0.06), smooth((1 - f) / 0.06)),
            tilt = -dir * 0.28,
            phase = t * 2.2,
            flip = dir,
            mouth = if (style < 0) 1.0 else GhostSynth.mouth(style, passVariant(seed, e), t - e.startS),
        )
    }

    private fun smooth(x: Double): Double {
        val c = x.coerceIn(0.0, 1.0)
        return c * c * (3 - 2 * c)
    }
}
