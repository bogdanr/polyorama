package io.github.bogdanr.polyorama.core.scene.varmints

/**
 * Phase 1.6 of the City Varmints plan: the **lamp-distance model**, the scene's signature
 * effect. A creature carries a `lamp` depth in [Appearance.lamp]: 0 = pressed against the wall
 * (small, sharp shadow), 1 = walking across the lamp itself (huge, soft, dim shadow that fills a
 * third of the wall for a few seconds).
 *
 * The numbers are a simple pinhole shadow, not a physical simulation: the lamp sits a distance
 * `L` from the wall and the creature a distance `d` in front of it, so the shadow is magnified by
 * `L / (L - d)`. A creature never reaches the lamp ([MAX_DEPTH]), which keeps the magnification
 * finite and the picture from ever filling the wall with white (no full-screen flash, AGENTS.md).
 *
 * The penumbra grows with the same ratio: the lamp has a finite size, so the further the creature
 * is from the wall the wider its shadow's soft edge. Only one creature is ever soft at a time
 * (the schedule's "close to the lamp" event), so the blur path stays cheap.
 */
object Lamp {
    /** How close to the lamp a creature may come, as a fraction of the lamp-to-wall distance. */
    const val MAX_DEPTH = 0.70

    /** Penumbra half-width as a fraction of the creature's size, at full depth. */
    const val PENUMBRA_FRAC = 0.06

    /** Shadow magnification: 1 against the wall, 1 / (1 - [MAX_DEPTH]) ~ 3.33 at the lamp. */
    fun scale(depth: Double): Double {
        val d = depth.coerceIn(0.0, 1.0)
        return 1.0 / (1.0 - MAX_DEPTH * d)
    }

    /** The creature's shadow size in wall px at [depth]. */
    fun sizePx(basePx: Double, depth: Double): Double = basePx * scale(depth)

    /**
     * Penumbra half-width in wall px for a shadow of [sizePx] at [depth]. 0 against the wall
     * (a sharp edge), ~22 px for a 110 px creature at the lamp.
     */
    fun penumbraPx(depth: Double, sizePx: Double): Double {
        val d = depth.coerceIn(0.0, 1.0)
        if (d <= 0.0) return 0.0
        return sizePx * PENUMBRA_FRAC * d / (1.0 - MAX_DEPTH * d)
    }

    /**
     * Blur as a fraction of the creature's own size: what the renderer needs to pick an offscreen
     * resolution (blur radius / size). 0 against the wall, 0.2 at the lamp.
     */
    fun softness(depth: Double): Double {
        val d = depth.coerceIn(0.0, 1.0)
        if (d <= 0.0) return 0.0
        return PENUMBRA_FRAC * d / (1.0 - MAX_DEPTH * d)
    }

    /** Shadow alpha: a giant at the lamp is dimmer, so the wall never flashes. */
    fun alpha(depth: Double): Double = 1.0 - 0.45 * depth.coerceIn(0.0, 1.0)

    /** Depth from a physical distance in metres, for the lab's slider. */
    fun depthFrom(distanceM: Double, lampToWallM: Double): Double {
        if (lampToWallM <= 1e-6) return 0.0
        return (distanceM / lampToWallM).coerceIn(0.0, 1.0)
    }

    /** The inverse, for the lab's readout: the distance in metres a depth stands for. */
    fun distanceFrom(depth: Double, lampToWallM: Double): Double =
        depth.coerceIn(0.0, 1.0) * lampToWallM
}
