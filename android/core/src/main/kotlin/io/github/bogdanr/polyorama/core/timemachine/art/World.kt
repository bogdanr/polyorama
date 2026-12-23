package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine

/**
 * One time's world around the room (plan time-machine v1): a sky and a stack of painted layers,
 * far to near, like the planes of a multiplane camera. Each wall paints its own stretch of every
 * layer ([paint]); the walls' GPU puts them together with the sky, the haze between them and the
 * creatures.
 */
interface World {
    val era: TimeMachine.Era
    val sky: Sky
    /** Far to near; at most [MAX_LAYERS]. */
    val layers: List<Layer>
    /** Paints layer [layer] for the stretch of the room that [s] covers. Any thread. */
    fun paint(layer: Int, p: Painter, s: Slice)
    /**
     * The world by night (owner 2026-11-28: light on a black wall): [paint] already paints through
     * it; whoever paints the creatures' sheet ([Sheet.paint]) puts it in front of that too.
     */
    val night: Night? get() = null
    /**
     * The creatures by night: lit more kindly than the land (a film's characters have their own
     * light), so they read against it; whoever paints the creatures' sheet paints through it.
     */
    val beasts: Night? get() = night?.let { Night(gain = minOf(0.95, it.gain * 1.35), power = maxOf(1.6, it.power - 1.2), moon = it.moon, cool = it.cool * COOL) }
    /**
     * Fireworks over this world now and then (2026-11-28: the castle's night, a storybook's
     * moment): where round the room they go up (0..1 of the way, like a landmark), null = none.
     */
    val fireworks: Double? get() = null
    /** What is in the air here ([Air]): snow, sparks, fireflies, a shooting star. */
    val air: List<Swarm> get() = emptyList()
    /** Who lives here ([Stage]). */
    val cast: List<Role> get() = emptyList()
    /** Who comes up to the room from far off now and then ([Guest]), on foot and through the air. */
    val guests: List<Guest> get() = emptyList()
    val flyers: List<Flyer> get() = emptyList()
    val visitors: List<Visitor> get() = guests + flyers
    /** Everyone who may be seen here: what a wall needs painted. */
    val everyone: List<Role> get() = cast + guests.flatMap { g -> g.party.map { it.role } } + flyers.map { it.role } + (if (era == TimeMachine.Era.DINOSAURS) listOf(Prowler.role) else emptyList())
    /** The height of the ground a walker of [lane] stands on at world x (heights). */
    fun ground(lane: Lane, s: Slice, x: Double): Double = 0.0

    companion object {
        const val MAX_LAYERS = 5
        /**
         * How much of the land's moon blue the living take (2026-12-19: with all of it a face went grey, "people
         * look creepy ... their colors are strange"): skin stays skin, a red dress red.
         */
        const val COOL = 0.35
        fun of(era: TimeMachine.Era): World = when (era) {
            TimeMachine.Era.INTERWAR -> Interwar
            TimeMachine.Era.HOME -> Home
            TimeMachine.Era.FUTURE -> Future
            TimeMachine.Era.ICE -> IceAge
            TimeMachine.Era.STONE -> StoneAge
            TimeMachine.Era.EGYPT -> Egypt
            TimeMachine.Era.CASTLE -> Castle
            TimeMachine.Era.LAB -> Lab
            else -> Dinosaurs
        }
    }
}

/**
 * A painted layer. [depth] 0 = at the horizon (it barely moves when the view does), 1 = right in
 * front of the room. [haze] = the air in front of it: that colour (ARGB) is mixed over it by
 * [hazeAmount] at the layer's foot ([hazeFoot], height 0..1) fading out [hazeRise] above.
 * [detail] = its picture's size against the wall's (a far, soft layer needs fewer pixels).
 */
class Layer(
    val depth: Double, val haze: Int, val hazeAmount: Double, val hazeFoot: Double, val hazeRise: Double, val detail: Double = 1.0,
    /**
     * The wind in what is painted on it (2026-12-01; the two nearest layers only): how far its tops
     * lean, in heights (0.004 = 3 px), growing from nothing at [windFoot] over a third of the wall.
     * 0 for a layer with anything built on it: a wall must not sway.
     */
    val wind: Double = 0.0, val windFoot: Double = 0.0,
)

/**
 * The sky: colours (ARGB) from the top of the wall down to the horizon at height [horizon]; the
 * sun (or moon) at [sunAt] of the way around the room from the hero wall's middle (−0.5..0.5) and
 * height [sunY], [sunSize] heights across, with a glow of [glow]; [stars] 0..1. A lake lies between
 * the heights [waterFar] and [waterNear], in front of layer 2 and behind layer 3 (0 = none).
 */
class Sky(
    val top: Int, val mid: Int, val low: Int, val horizonColor: Int, val horizon: Double,
    val sunAt: Double, val sunY: Double, val sunSize: Double, val sun: Int, val glow: Int,
    val stars: Double, val cloud: Int,
    val waterFar: Double = 0.0, val waterNear: Double = 0.0,
)
