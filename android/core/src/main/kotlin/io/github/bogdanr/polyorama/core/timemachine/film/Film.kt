package io.github.bogdanr.polyorama.core.timemachine.film

import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.timemachine.LabTour
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * The time machine as a film set (plan time-machine v3): every projector shows one whole view of an era, photographed for its
 * frame; what moves in it (who passes, the light, the mist, the water) is worked out here, f(seed, show time), so all walls agree.
 */

/** Which view of its era a picture shows, and where that picture is, seen from the box (degrees, 0 = ahead, + = right). */
class Spot(val view: String, val mirrored: Boolean, val az: Double, private val yaw: Double, private val dist: Double, private val across: Double, private val span: Double) {
    val pack: (TimeMachine.Era) -> String = { "${it.key}_${view.lowercase()}" }

    /** Where in this picture (0 = its left edge, 1 = its right) something [at] degrees round the room is; null = not near it. */
    fun x(at: Double): Double? {
        val d = Math.floorMod(Math.round((at - yaw) * 100), 36000L) / 100.0
        val a = if (d > 180) d - 360 else d
        if (abs(a) > 80) return null
        val x = 0.5 + (tan(a * PI / 180) * dist - across) / span
        return if (x < -0.6 || x > 1.6) null else x
    }

    companion object {
        /** The view of the picture at [x0] of a strip of [total] wall widths ([span] wide, the hero in the middle at [hero]). */
        fun of(era: TimeMachine.Era, x0: Double, span: Double, total: Double, hero: Double, cabin: Cabin.View): Spot {
            val yaw = cabin.yaw * 180 / PI
            val az = if (cabin.pitch != 0) 0.0 else yaw + atan2(cabin.across, cabin.dist) * 180 / PI
            fun spot(v: String, m: Boolean = false) = Spot(v, m, az, yaw, cabin.dist, cabin.across, span)
            if (cabin.pitch != 0) return spot("U")
            val n = maxOf(1, Math.round(total / span).toInt())
            val k = Math.round(x0 / span).toInt()
            val mid = floor(hero / span + 1e-6).toInt()
            var d = Math.floorMod(k - mid, n)
            if (era == TimeMachine.Era.LAB) {
                // the benches stand where the tour says they do
                if (TimeMachine.holds(x0, span, total, LabTour.place(LabTour.MACHINE, total))) return spot("0")
                LabTour.STATIONS.firstOrNull { TimeMachine.holds(x0, span, total, LabTour.place(it.ordinal, total)) }?.let { return spot(it.key) }
                return spot(if (d * 2 <= n) "6" else "7")
            }
            if (n <= 8) return spot((if (d * 2 > n) 8 - (n - d) else d).toString())
            // more pictures than views: the right half 0..4, the left half 7..4, a view met twice is mirrored the second time
            if (d * 2 > n) d -= n
            val v = if (d >= 0) d % 8 else 8 - (-d % 8)
            return spot((v % 8).toString(), m = d < 0 && -d >= 4 || d > 4)
        }
    }
}

/** Somebody in the picture. x, y (the feet) and [h] (its standing height) in picture widths and heights from the bottom left. */
class Shown(
    val creature: String, val clip: String, val x: Double, val y: Double, val h: Double,
    /** 1 = heads to the right, -1 = to the left. */
    val dir: Int = 1,
    /** Turned towards us (degrees: 0 = seen from the side, 90 = it comes at us); [pitch] nose up; [roll] banking. */
    val turn: Double = 0.0, val pitch: Double = 0.0, val roll: Double = 0.0,
    /** What is nearer than this in the picture hides it (0..1, the plate's nearness). */
    val near: Double = 1.0,
    /** How much of the air between it and us it takes on, 0..1. */
    val fog: Double = 0.3,
    /** The head turned towards us (degrees). */
    val look: Double = 0.0,
    val alpha: Double = 1.0,
    /** Where in its clip it is, 0..1; NaN = as far as [path] (picture heights walked) takes its stride. */
    val phase: Double = Double.NaN, val path: Double = 0.0,
    /** Mirrored in the water in front of it, its feet at the water's edge. */
    val mirror: Boolean = false,
    /** Only a dark shape inside the ice or under the water. */
    val under: Boolean = false,
    /** Its own brightness (firelight on it), 0 = only the light behind it. */
    val key: Double = 0.0,
)

/** A small light: an eye, a dial, a lamp. In picture widths and heights; [r] in heights; [soft] = with a halo. */
class Glint(val x: Double, val y: Double, val r: Double, val color: Int, val a: Double, val soft: Boolean = false)

/** The light and weather of one picture now. */
class Mood(
    /** How much of the picture's light is there: 0 = night. */
    val dim: Double = 1.0,
    /** Its own lights (fires, lamps) against their usual strength. */
    val glow: Double = 1.0,
    /** How restless they are: 1 = a fire, 0.1 = electric. */
    val flicker: Double = 1.0,
    /** The colour left when the light goes (r, g, b). */
    val night: Int = 0xFF1C2C4C.toInt(),
    /** A circle that keeps its light (x, y, r in heights) while the rest goes dark. */
    val keep: DoubleArray? = null,
    /** Light through the gaps round a door: x0, y0, x1, y1 (from the bottom) and its strength. */
    val seam: DoubleArray? = null, val seamA: Double = 0.0,
    val mist: Double = 0.5,
    /** The ground shakes: rings on the water. */
    val tremor: Double = 0.0,
    val wave: Double = 0.5,
    val wind: Double = 0.0,
    /** A crack running through the ice, 0..1. */
    val crack: Double = 0.0,
    val rain: Double = 0.0,
)

/** Everything one picture shows at one moment. */
class Shot(val mood: Mood, val who: List<Shown>, val lights: List<Glint>)

/** Something heard once: [atS] seconds into the era's mystery, [az] degrees round the room (NaN = everywhere). */
class Noise(val atS: Double, val kind: Kind, val az: Double, val gain: Double = 1.0, val lenS: Double = 0.0) {
    enum class Kind { GROAN, CRACK, HOWL, GROWL, HISS, KNOCK, STONE, BREATH, ROAR, WINGS, SWITCH, RADIO, STEP, TONE }
}

internal fun ease(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
internal fun ramp(x: Double, a: Double, b: Double) = ease((x - a) / (b - a))
internal fun wave(t: Double, s: Double, p: Double = 0.0) = sin(2 * PI * (t / s + p))
internal fun lerp(a: Double, b: Double, u: Double) = a + (b - a) * u
internal fun cosine(x: Double) = cos(x)
