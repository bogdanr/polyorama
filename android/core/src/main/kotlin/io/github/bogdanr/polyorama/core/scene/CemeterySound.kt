package io.github.bogdanr.polyorama.core.scene

import kotlin.math.floor

/**
 * What each wall of Halloween H1 "Cimitir" plays (plan cimitir-trees-sound v2, S1.1), as a pure
 * function of (seed, settings, wall, show time), like the picture: every unit works out its own
 * wall's sound from the same world, with no messages.
 *
 * One sound, one speaker: a moving sound (a crow's caw, the lantern) plays on the wall it is over
 * and hops to the next wall through a short crossfade at the seam ([HOP_S] at the source's
 * speed), never a slow pan across units (that would need ~1 ms sync between them).
 *
 * - **Wind bed**: every wall, loudness and brightness from [Cemetery.wind] at the wall's centre,
 *   so a gust swells wall by wall with the swaying trees; its timbre differs per wall ([bedTone]).
 *   Silent when the `wind` setting is calm.
 * - **Caws**: a few per flock, each by one crow, on the wall under that crow.
 * - **Lantern**: creak and footsteps on its wall, louder the nearer it walks.
 * - **Bell**: now and then three distant strikes, always from the one wall [bellWall].
 */
object CemeterySound {
    enum class Kind { CAW, BELL }

    /** A one-shot playing now: [startS] show time, [variant] which sound, [gain] on this wall. */
    data class Shot(val kind: Kind, val id: Long, val startS: Double, val variant: Int, val gain: Double)

    /**
     * This wall's sound at one instant. [level] is the `sound` setting's loudness (0 = off);
     * [wind] the bed's loudness, [bright] its brightness, [lantern] creak/steps (0..1 each,
     * before [level]); [shots] the caws and strikes playing.
     */
    data class Mix(val level: Double, val wind: Double, val bright: Double, val lantern: Double, val shots: List<Shot>)

    /** Loudness for the `sound` options off / quiet / normal / loud. */
    val LEVEL = doubleArrayOf(0.0, 0.35, 0.6, 1.0)
    /** Longest crossfade of a moving sound at a seam, s. */
    const val HOP_S = 0.08
    /** Seam crossfade of the lantern, world px (~0.1 s at its walking speed). */
    const val LANTERN_BAND = 2.0
    /** Longest caw, s (the agent's caw sounds are shorter). */
    const val CAW_S = 0.7
    const val CAW_VARIANTS = 3
    const val KIND_BELL = 5
    const val BELL_EVERY_S = 240.0
    const val BELL_STRIKES = 3
    const val BELL_GAP_S = 4.5
    /** One strike rings this long. */
    const val BELL_S = 6.0

    private val EMPTY = Mix(0.0, 0.0, 0.0, 0.0, emptyList())

    private fun u(seed: Long, a: Long, b: Long) = Rnd.unit(seed, a, b)
    private fun ramp(x: Double) = x.coerceIn(0.0, 1.0)

    /**
     * Share 0..1 of a sound at world [x] on [wall] of [walls]: 1 over the wall, a linear
     * [band] px crossfade centred on each seam (the shares of two neighbours add up to 1). The
     * end walls also carry what is beyond the room's ends (crows arriving, going).
     */
    fun wallShare(x: Double, wall: Int, walls: Int, band: Double): Double {
        val left = wall * Cemetery.W
        val right = left + Cemetery.W
        val a = if (wall <= 0) 1.0 else ramp((x - left) / band + 0.5)
        val b = if (wall >= walls - 1) 1.0 else ramp((right - x) / band + 0.5)
        return a * b
    }

    /** Seam crossfade of a crow, world px: its flying speed times [HOP_S]. */
    fun crowBand(worldW: Double) = (worldW + 0.8 * Cemetery.W) / Cemetery.CROWS_S * HOP_S

    /** The wall that tolls the bell. */
    fun bellWall(seed: Long, walls: Int) = floor(u(seed, 7500, 0) * walls).toInt().coerceIn(0, maxOf(walls - 1, 0))

    /** The wind bed's own colour on [wall], 0..1 (filter offset and noise seed in the agent). */
    fun bedTone(seed: Long, wall: Int) = u(seed, 7501, wall.toLong())

    /**
     * The bed's loudness for wind 0..1 at wind setting [level]: a faint stir between swells in
     * breeze/gusty, and none at all in calm (owner, 2026-10-13: the fans are noise enough).
     */
    fun bed(wind: Double, level: Int) = if (level <= 0) 0.0 else 0.10 + 0.90 * wind

    /** One caw of a flock: by crow [crow] (index in [Cemetery.crows]) at [atS]. */
    data class Caw(val crow: Int, val atS: Double, val variant: Int)

    /** The 2-5 caws of flock [e] with [nCrows] crows, spread over the crossing, in time order. */
    fun caws(seed: Long, e: SceneEvent, nCrows: Int): List<Caw> {
        val s = 7600L + e.slot * 16
        val n = 2 + floor(u(seed, s, 0) * 4).toInt()
        return (0 until n).map { i ->
            Caw(
                crow = floor(u(seed, s + 1 + i, 1) * nCrows).toInt().coerceIn(0, nCrows - 1),
                atS = e.startS + 1.0 + (Cemetery.CROWS_S - 2.5) * (i + u(seed, s + 1 + i, 2)) / n,
                variant = floor(u(seed, s + 1 + i, 3) * CAW_VARIANTS).toInt().coerceIn(0, CAW_VARIANTS - 1),
            )
        }
    }

    /**
     * This wall's sound at show time [t]. [sound], [crows], [wind] are the setting indices,
     * [lantern] whether the lantern is lit.
     */
    fun mix(seed: Long, sound: Int, crows: Int, wind: Int, lantern: Boolean, wall: Int, walls: Int, t: Double): Mix {
        val level = LEVEL.getOrElse(sound) { 0.0 }
        if (level <= 0.0) return EMPTY
        val worldW = walls * Cemetery.W
        val centre = (wall + 0.5) * Cemetery.W
        val w = Cemetery.wind(seed, wind, t, centre, worldW)
        val shots = ArrayList<Shot>(4)

        // Caws of the flock crossing now, on the wall under their crow.
        val every = Cemetery.CROWS_EVERY_S.getOrElse(crows) { 0.0 }
        val e = Events.active(seed, Cemetery.KIND_CROWS, every, Cemetery.CROWS_S, t)
        if (e != null) {
            val flock = Cemetery.crows(seed, crows, t, worldW)
            val band = crowBand(worldW)
            for ((i, c) in caws(seed, e, flock.size).withIndex()) {
                if (t < c.atS || t >= c.atS + CAW_S) continue
                val g = wallShare(flock[c.crow].x, wall, walls, band)
                if (g > 0) shots += Shot(Kind.CAW, e.slot * 16 + i, c.atS, c.variant, g * (0.75 + 0.25 * u(seed, 7700L + e.slot, i.toLong())))
            }
        }

        // The bell, from its own wall.
        if (wall == bellWall(seed, walls)) {
            val b = Events.active(seed, KIND_BELL, BELL_EVERY_S, (BELL_STRIKES - 1) * BELL_GAP_S + BELL_S, t)
            if (b != null) for (k in 0 until BELL_STRIKES) {
                val at = b.startS + k * BELL_GAP_S
                if (t >= at && t < at + BELL_S) shots += Shot(Kind.BELL, b.slot * 4 + k, at, 0, 1.0 - 0.15 * k)
            }
        }

        var lan = 0.0
        if (lantern) {
            val l = Cemetery.lantern(seed, t, worldW)
            lan = wallShare(l.x, wall, walls, LANTERN_BAND) * (0.35 + 0.65 * l.depth)
        }
        return Mix(level, bed(w, wind), w, lan, shots)
    }
}
