package io.github.bogdanr.polyorama.core.timemachine.film

import io.github.bogdanr.polyorama.core.timemachine.Prowl
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine.Era
import io.github.bogdanr.polyorama.core.timemachine.film.Noise.Kind
import kotlin.math.abs
import kotlin.math.floor

/**
 * What happens once in each world and is never explained (plan time-machine v3; the dinosaurs have theirs in [Prowl]). One
 * timeline for the picture, the sound and the narrator, f(era, time, [heardS]): seconds count from its start, angles are
 * degrees seen from the box (0 = ahead, + = right). Where the room is asked something, silence is an answer too.
 */
class Mystery(val era: Era, val heardS: Double? = null) {
    class Say(val atS: Double, val id: String)

    /** The microphones count between these (0, 0 = never). */
    val listen: Pair<Double, Double> = when (era) { Era.EGYPT -> 34.0 to 44.0; Era.FUTURE -> 21.0 to 31.0; else -> 0.0 to 0.0 }
    val answered: Boolean = heardS != null && heardS >= listen.first && heardS < listen.second
    /** When the answer comes: at once to somebody who knocked, else by itself. */
    val answerS: Double = if (answered) heardS!! + 1.1 else listen.second + 0.6

    val noises: List<Noise> = ArrayList<Noise>().also { l ->
        fun n(at: Double, k: Kind, az: Double, g: Double = 1.0, len: Double = 0.0) { l += Noise(at, k, az, g, len) }
        when (era) {
            Era.ICE -> {
                n(6.5, Kind.GROAN, 0.0, 0.7, 4.0); n(9.0, Kind.CRACK, 0.0, 0.8)
                for (k in 0 until 6) { val t = SHAPE_S + 1 + k * 4.6; n(t, Kind.GROAN, shape(t), 1.0, 4.5) }
                n(SHAPE_END_S - 1, Kind.CRACK, 165.0, 1.2); n(SHAPE_END_S - 0.7, Kind.CRACK, -170.0, 0.8)
                n(48.0, Kind.HOWL, -60.0, 0.6, 3.6); n(51.5, Kind.HOWL, 110.0, 0.4, 3.2)
            }
            Era.STONE -> {
                n(8.0, Kind.HISS, 0.0, 0.8, 3.0); n(9.2, Kind.HISS, -40.0, 0.5, 2.0)
                n(17.0, Kind.GROWL, 150.0, 0.5, 2.6); n(22.0, Kind.GROWL, -110.0, 0.6, 2.8); n(28.0, Kind.GROWL, 40.0, 0.8, 3.0)
                n(FIRE_BACK_S, Kind.HISS, 0.0, 1.0, 2.5); n(58.0, Kind.HOWL, 180.0, 0.35, 3.5)
            }
            Era.EGYPT -> {
                for (k in 0..2) { n(9.0 + 1.1 * k, Kind.KNOCK, 180.0, 0.7); n(16.5 + 1.1 * k, Kind.KNOCK, 180.0, 1.1) }
                for (az in listOf(0.0, 40.0, -40.0, 80.0, -80.0, 120.0, -120.0, 180.0)) n(torchOut(az), Kind.HISS, az, 0.6, 1.0)
                n(SEAM_S, Kind.STONE, 180.0, 1.0, 5.0)
                if (answered) for (k in 0..2) n(answerS + 0.9 * k, Kind.KNOCK, 180.0, 1.5) else n(answerS, Kind.KNOCK, 180.0, 1.6)
                n(RELIGHT_S - 1.5, Kind.STONE, 180.0, 0.8, 4.0)
            }
            Era.CASTLE -> {
                for (k in 0 until BREATHS) { n(BREATH0_S + k * BREATH_S, Kind.BREATH, 0.0, 0.7, -1.7); n(BREATH0_S + k * BREATH_S + 1.9, Kind.BREATH, 0.0, 1.0, 2.4) }
                n(ROAR_S, Kind.ROAR, 0.0, 1.2, 3.4)
                var t = FLY_S; while (t < FLY_END_S) { n(t, Kind.WINGS, dragon(t), 0.9); t += WINGBEAT_S }
                n(FLY_END_S + 1, Kind.ROAR, 200.0, 0.4, 3.0)
            }
            Era.INTERWAR -> {
                for (az in listOf(0.0, 40.0, -40.0, 80.0, -80.0, 120.0, -120.0, 180.0)) { n(cityOut(az), Kind.SWITCH, az, 0.8); n(cityBack(az), Kind.SWITCH, az, 0.6) }
                n(20.0, Kind.RADIO, RADIO_AZ, 1.0, -1.0)
                for (b in 0 until 15) n(24.8 + b * 1.35, Kind.RADIO, RADIO_AZ, 1.0, b.toDouble())
            }
            Era.HOME -> for (k in 0 until 11) { val t = GIANT_S + 0.5 + k * GIANT_GAP; n(t, Kind.STEP, giant(t), 0.30 + 0.35 * (1 - abs(k - 5) / 5.0)) }
            Era.FUTURE -> {
                for (k in 0..2) n(9.0 + 0.8 * k, Kind.TONE, 0.0, 0.8, k.toDouble())
                for (k in 0..2) n(12.5 + 0.8 * k, Kind.TONE, 180.0, 0.6, k.toDouble())
                for (r in 0..3) for (k in 0..2) n(answerS + r * 2.4 + 0.6 * k, Kind.TONE, listOf(0.0, 90.0, 180.0, -90.0)[r], if (answered) 1.0 else 0.6, k + (if (r == 3) 1.0 else 0.0))
            }
            else -> {}
        }
        l.sortBy { it.atS }
    }

    val says: List<Say> = when (era) {
        Era.ICE -> listOf(Say(0.0, "icea"), Say(11.0, "iceb"), Say(SHAPE_END_S + 2.5, "icec"))
        Era.STONE -> listOf(Say(0.0, "stonea"), Say(10.0, "stoneb"), Say(19.0, "stonec"), Say(FIRE_BACK_S + 6, "stoned"))
        Era.EGYPT -> listOf(Say(0.0, "egypta"), Say(12.8, "egyptb"), Say(29.0, "egyptc"), Say(RELIGHT_S + 5, "egyptd"))
        Era.CASTLE -> listOf(Say(0.0, "castlea"), Say(BREATH0_S + 2 * BREATH_S + 1.7, "castleb"), Say(BREATH0_S + BREATHS * BREATH_S + 2, "castlec"), Say(FLY_END_S + 6, "castled"))
        Era.INTERWAR -> listOf(Say(0.0, "wara"), Say(16.5, "warb"), Say(28.0, "warc"), Say(53.0, "ward"))
        Era.HOME -> listOf(Say(0.0, "homea"), Say(8.0, "homeb"), Say(GIANT_END_S + 1.5, "homec"))
        Era.FUTURE -> listOf(Say(0.0, "futurea"), Say(15.8, "futureb")) + (if (answered) listOf(Say(answerS + 9.5, "futurec")) else emptyList())
        else -> emptyList()
    }

    val endS: Double get() = 62.0
    /** Until then the world holds its breath (its own animals and wind step back). */
    val quietS: Double = when (era) { Era.ICE -> 46.0; Era.STONE -> FIRE_BACK_S + 2; Era.EGYPT -> RELIGHT_S; Era.CASTLE -> FLY_END_S + 3; Era.INTERWAR -> 50.0; Era.HOME -> GIANT_END_S + 3; else -> answerS + 10 }

    /** Three pulses starting at [at], 0..1. */
    private fun three(t: Double, at: Double, gap: Double): Double { var x = 0.0; for (k in 0..2) x = maxOf(x, ramp(t, at + k * gap, at + k * gap + 0.12) * (1 - ramp(t, at + k * gap + 0.25, at + k * gap + 0.65))); return x }

    /** The city of the future speaking with its lights, on the picture at [az]: 0 = still, 1 = a pulse. */
    fun pulse(t: Double, az: Double): Double {
        val back = if (cosine(Math.toRadians(az)) >= 0) 9.0 to 0.8 else 12.5 to 0.8
        var x = three(t, back.first, back.second)
        for (r in 0..3) if (abs(turn(az, listOf(0.0, 90.0, 180.0, -90.0)[r])) <= 50) x = maxOf(x, three(t, answerS + r * 2.4, 0.6))
        return x
    }

    companion object {
        /** After the arrival, and between one time and the next. */
        const val AFTER_S = 5.0
        const val EVERY_S = 230.0
        /** Every narrator's line these need; `<era>truth` is said on leaving. */
        val LINES: Map<Era, List<String>> = Era.entries.associateWith { e -> Mystery(e, 40.0).says.map { it.id }.let { l -> if (l.isEmpty()) l else (l + (if (e == Era.FUTURE) listOf("futurec") else emptyList()) + truth(e)).distinct() } }
        fun truth(era: Era): String = when (era) { Era.DINOSAURS -> "truth"; Era.INTERWAR -> "wartruth"; else -> era.key + "truth" }

        const val SHAPE_S = 14.0; const val SHAPE_END_S = 42.0
        /** The shape under the ice: where round the room at [t]. */
        fun shape(t: Double) = lerp(-185.0, 185.0, ((t - SHAPE_S) / (SHAPE_END_S - SHAPE_S)).coerceIn(0.0, 1.0))

        const val FIRE_OUT_S = 8.0; const val FIRE_BACK_S = 36.0
        fun fire(t: Double) = 1 - ramp(t, FIRE_OUT_S, FIRE_OUT_S + 5) * (1 - ramp(t, FIRE_BACK_S, FIRE_BACK_S + 3))

        const val SEAM_S = 30.0; const val RELIGHT_S = 53.0
        fun torchOut(az: Double) = 20.0 + abs(turn(az, 0.0)) / 180 * 8
        fun torches(t: Double, az: Double) = 1 - ramp(t, torchOut(az), torchOut(az) + 0.9) * (1 - ramp(t, RELIGHT_S + (180 - abs(turn(az, 0.0))) / 180 * 5, RELIGHT_S + 1.5 + (180 - abs(turn(az, 0.0))) / 180 * 5))

        const val BREATH0_S = 7.0; const val BREATH_S = 4.8; const val BREATHS = 5
        const val ROAR_S = BREATH0_S + BREATHS * BREATH_S + 6.5
        const val FLY_S = ROAR_S + 2.0; const val FLY_END_S = FLY_S + 24.0; const val WINGBEAT_S = 1.25
        /** The dragon: out of the tower ahead, once round the room, and away. */
        fun dragon(t: Double) = lerp(-14.0, 385.0, ((t - FLY_S) / (FLY_END_S - FLY_S)).coerceIn(0.0, 1.0))
        /** The tower's window glows as it breathes out. */
        fun breath(t: Double): Double {
            val u = t - BREATH0_S
            if (u < 0 || u >= BREATHS * BREATH_S) return if (u < 0) 0.35 else if (t < ROAR_S) 0.05 else 1.6 * (1 - ramp(t, ROAR_S + 1, FLY_S + 6)) + 0.3
            val v = u - floor(u / BREATH_S) * BREATH_S
            return 0.25 + 1.1 * ramp(v, 1.7, 2.5) * (1 - ramp(v, 2.9, 4.5))
        }

        fun cityOut(az: Double) = 10.0 + abs(turn(az, 0.0)) / 180 * 5
        fun cityBack(az: Double) = 47.0 + abs(turn(az, 0.0)) / 180 * 4
        /** Bucharest's current at [t] on the picture at [az]: it stumbles, goes, and comes back the same way. */
        fun city(t: Double, az: Double): Double {
            val o = cityOut(az); val b = cityBack(az)
            val stumble = 1 - 0.45 * ramp(t, o - 2.2, o - 2.1) * (1 - ramp(t, o - 1.9, o - 1.7))
            return stumble * (1 - ramp(t, o, o + 0.35) * (1 - ramp(t, b, b + 0.8)))
        }
        const val RADIO_AZ = -80.0

        const val GIANT_S = 11.0; const val GIANT_GAP = 1.7; const val GIANT_END_S = GIANT_S + 19.0
        fun giant(t: Double) = lerp(-55.0, -195.0, ((t - GIANT_S) / (GIANT_END_S - GIANT_S)).coerceIn(0.0, 1.0))

        /** The angle from [b] to [a], -180..180. */
        fun turn(a: Double, b: Double): Double { val d = (a - b) - 360 * floor((a - b) / 360); return if (d > 180) d - 360 else d }

        /** The mystery [sec] seconds into [trip] with what the room did on it, and how far into it; null = none now (or the dinosaurs': [Prowl]). */
        fun at(trip: TimeMachine.Trip, did: TimeMachine.Did?, sec: Double): Triple<Mystery, Double, Long>? {
            val era = TimeMachine.ERAS[trip.to]
            if (era == Era.DINOSAURS || era == Era.LAB) return null
            val a = sec - trip.arriveS - AFTER_S
            if (a < -2) return null
            val k = maxOf(0L, floor(a / EVERY_S).toLong())
            val from = trip.arriveS + AFTER_S + k * EVERY_S
            return Triple(Mystery(era, did?.takeIf { it.cue == TimeMachine.Cue.HEARD }?.let { it.atS - from }), sec - from, k)
        }
    }
}
