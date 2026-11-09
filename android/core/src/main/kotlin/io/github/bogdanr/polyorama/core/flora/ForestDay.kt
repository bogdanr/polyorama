package io.github.bogdanr.polyorama.core.flora

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The Forest by day (plan flora-jungle v4, J14/J15): an old spruce stand seen against a low sun, after
 * the owner's photo (2026-11-07: near trunks black and leaving the top of the wall, the sun peeking
 * past one of them, a bright misty gap, a dark canopy, lumpy moss lit in streaks between the trunks'
 * shadows, which run towards the viewer).
 *
 * The forest is rendered offline, once, as a 360-degree panorama (`tools/flora/forest_still.py
 * --view pano`, Blender Cycles: modelled trunks, spruce branches drawn needle by needle, true volumetric
 * mist and sun); the walls only show it. The panorama is equirectangular, [PANO_LAT0]..[PANO_LAT1]
 * degrees of elevation, its middle column the sun's bearing, bearings growing to the right.
 *
 * As in the jungle, every wall is a camera in the middle of the room looking out in its own direction
 * ([FloraScene.viewDeg]); the sun stands on the hero wall's bearing (+[SUN_OFFSET_DEG]), so that wall
 * looks into the light, a side wall sees the shafts cross it and the back wall sees the lit forest
 * behind the room. The camera is the photo's: a wide lens ([FOV_DEG]) tilted up ([PITCH_DEG]), so the
 * trunks lean in towards the top and the canopy closes over the wall. Each wall decodes only its own
 * [window] of the panorama and reprojects it through that camera.
 */
object ForestDay {
    /** The lens (horizontal), degrees; its tilt up from level, degrees. */
    const val FOV_DEG = 84f
    const val PITCH_DEG = 17f
    /** The sun's offset from the hero wall's bearing, degrees (it peeks just right of the middle). */
    const val SUN_OFFSET_DEG = 3f
    /** The panorama's elevation range (forest_still.py --lat), degrees. */
    const val PANO_LAT0 = -20f
    const val PANO_LAT1 = 55f
    /** Extra panorama round a wall's view, degrees: room for the canopy's sway. */
    const val MARGIN_DEG = 2f

    /** The sun's bearing for a room of [strips] walls whose hero is [hero], degrees. */
    fun sunDeg(strips: Int, hero: Int): Float = FloraScene.viewDeg(hero, strips) + SUN_OFFSET_DEG

    /** [d] degrees brought into -180..180. */
    fun wrap(d: Float): Float = d - 360f * floor((d + 180f) / 360f)

    /**
     * One wall's camera: in the middle of the room, looking along [viewDeg], tilted up by
     * [PITCH_DEG], [FOV_DEG] wide over a [w] x [h] picture. Bearings grow to the right (clockwise
     * seen from above): forward is (sin, cos) of the bearing in (x, z).
     */
    class Camera(val viewDeg: Float, val w: Int, val h: Int) {
        private val yaw = viewDeg * PI.toFloat() / 180f
        private val pitch = PITCH_DEG * PI.toFloat() / 180f
        val right = floatArrayOf(cos(yaw), 0f, -sin(yaw))
        val fwd = floatArrayOf(sin(yaw) * cos(pitch), sin(pitch), cos(yaw) * cos(pitch))
        val up = floatArrayOf(-sin(yaw) * sin(pitch), cos(pitch), -cos(yaw) * sin(pitch))
        val tanX = tan(FOV_DEG / 2f * PI.toFloat() / 180f)
        val tanY = tanX * h / max(1, w)

        /** The view ray through picture point [px], [py] (0..1, y up). */
        fun ray(px: Float, py: Float): FloatArray {
            val a = (px * 2f - 1f) * tanX
            val b = (py * 2f - 1f) * tanY
            return FloatArray(3) { fwd[it] + right[it] * a + up[it] * b }
        }

        /** Bearing (degrees, as [viewDeg]) and elevation (degrees) of a ray. */
        fun bearing(d: FloatArray): Float = atan2(d[0], d[2]) * 180f / PI.toFloat()
        fun elevation(d: FloatArray): Float = atan2(d[1], sqrt(d[0] * d[0] + d[2] * d[2])) * 180f / PI.toFloat()
    }

    /**
     * The part of the panorama a wall shows: longitudes [lon0]..[lon1] relative to the sun (degrees,
     * growing to the right, continuous: they may run past +-180, the panorama wraps), latitudes
     * [lat0]..[lat1]. [c] is the wall's middle in the same longitudes.
     */
    data class Window(val lon0: Float, val lon1: Float, val lat0: Float, val lat1: Float, val c: Float) {
        /** Panorama pixel columns [x0], [x1] (x1 exclusive; may be < 0 or > [pw]: wrap) and rows of a [pw] x [ph] panorama. */
        fun cols(pw: Int): IntArray = intArrayOf(floor((0.5f + lon0 / 360f) * pw).toInt(), ceil((0.5f + lon1 / 360f) * pw).toInt())
        fun rows(ph: Int): IntArray {
            val k = ph / (PANO_LAT1 - PANO_LAT0)
            return intArrayOf(floor((PANO_LAT1 - lat1) * k).toInt().coerceIn(0, ph - 1), ceil((PANO_LAT1 - lat0) * k).toInt().coerceIn(1, ph))
        }
    }

    /** The window of the panorama wall [cam] needs when the sun stands at [sunDeg] (its picture's border, plus [MARGIN_DEG]). */
    fun window(cam: Camera, sunDeg: Float): Window {
        val c = wrap(cam.viewDeg - sunDeg)
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE; var elo = Float.MAX_VALUE; var ehi = -Float.MAX_VALUE
        val n = 48
        for (i in 0..n) for (side in 0 until 4) {
            val f = i.toFloat() / n
            val (px, py) = when (side) { 0 -> f to 0f; 1 -> f to 1f; 2 -> 0f to f; else -> 1f to f }
            val d = cam.ray(px, py)
            val lon = c + wrap(cam.bearing(d) - cam.viewDeg)
            val el = cam.elevation(d)
            lo = minOf(lo, lon); hi = maxOf(hi, lon); elo = minOf(elo, el); ehi = maxOf(ehi, el)
        }
        return Window(lo - MARGIN_DEG, hi + MARGIN_DEG,
            (elo - MARGIN_DEG).coerceAtLeast(PANO_LAT0), (ehi + MARGIN_DEG).coerceAtMost(PANO_LAT1), c)
    }
}
