package io.github.bogdanr.polyorama.core.snowglobe

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min

/**
 * Where a wall's plate falls on one picture (plan snow-globe v1): every picture of a wall shows its own
 * part of one photograph fitted to the whole wall, so the village continues across the join of two
 * projectors on the same wall and turns only at the room's corners.
 *
 * The fit keeps the plate's [GlobeCatalog.Plate.band] (the tree's star down to the snow in front) on the
 * wall: the plate covers the wall when it can, and is never scaled so large that the band would be cut.
 * A wall wider than that keeps the plate in its middle; the sides fade to the night ([edge]).
 */
object GlobeLayout {
    /**
     * Plate uv of this picture: u = [u0] + x * [du], v = [v0] + y * [dv] for picture x, y in 0..1 (y down).
     * [edge] is the plate's own width in picture widths (for the side fade), [side] the wall it is on.
     */
    data class Map(val u0: Double, val du: Double, val v0: Double, val dv: Double, val side: SnowGlobe.Side, val plateW: Double,
                   /** Plate v at the top of the wall: what is above it is never seen in this room. */
                   val wallTopV: Double = 0.0)

    /**
     * [wallW], [wallH]: the wall's box in picture widths; [across], [rise]: this picture's middle from the
     * box's middle (rise up); [aspect]: the picture's height over its width; [plateAr]: the plate's h/w.
     */
    fun place(side: SnowGlobe.Side, wallW: Double, wallH: Double, across: Double, rise: Double, aspect: Double,
              plateAr: Double, band0: Double, band1: Double): Map {
        val ar = max(plateAr, 1e-3)
        val band = max(band1 - band0, 0.05)
        val coverW = max(wallW, wallH / ar)
        val bandMaxW = wallH / (band * ar)
        // Covering the wall wins as long as it cuts at most a little of the band (an empty strip beside the village is
        // worse than a slightly tighter crop); past that the band is kept whole and the sides fade to the night.
        val wp = if (coverW <= bandMaxW * CROP_OK) coverW else bandMaxW
        val hp = wp * ar
        // The band's middle at the wall's middle, then kept covering the wall where the plate is tall enough.
        val bc = (band0 + band1) / 2
        // hp >= wallH always: a covering plate is at least as tall as the wall, a band-fitted one taller.
        val top = (bc * hp).coerceIn(wallH / 2, max(wallH / 2, hp - wallH / 2))
        val left = -wp / 2
        val x0 = across - 0.5
        val y0 = rise + aspect / 2
        return Map((x0 - left) / wp, 1.0 / wp, (top - y0) / hp, aspect / hp, side, wp, ((top - wallH / 2) / hp).coerceIn(0.0, 1.0))
    }

    /**
     * The fallback when the room is not set up (the lab, the phone): the pictures are a ring, each one a
     * whole wall of its own, a quarter turn apart in strip order.
     */
    /** How much wider than the band allows a covering plate may be (1.3 = up to ~23 % of the band cut). */
    const val CROP_OK = 1.3

    fun ringSide(strip: Int): SnowGlobe.Side = SnowGlobe.Side.values()[Math.floorMod(strip, 4)]

    /** The wall's turn for a side, radians (front 0, right +pi/2, back pi, left -pi/2). */
    fun yaw(side: SnowGlobe.Side): Double = when (side) {
        SnowGlobe.Side.FRONT -> 0.0
        SnowGlobe.Side.RIGHT -> PI / 2
        SnowGlobe.Side.BACK -> PI
        SnowGlobe.Side.LEFT -> -PI / 2
    }
}
