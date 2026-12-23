package io.github.bogdanr.polyorama.core.timemachine.film

import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.LabTour
import io.github.bogdanr.polyorama.core.timemachine.Prowl
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine.Era
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * Who comes by in each view, and what its light does (plan time-machine v3). The places are measured on the pictures
 * themselves (x, y from the bottom left, 0..1), so a creature walks on the ground of its picture and passes behind its trees.
 * Seldom and briefly: most of the time a view only breathes, and whoever looks away misses it.
 */
object Staging {
    /**
     * Somebody passes through [view]: from ([x0], [y0]) at height [h0] to ([x1], [y1]) at [h1] in [lenS] seconds, about once
     * in [everyS]. [both] = now one way, now the other. [fades] = it comes out of the mist and goes back into it, mid-picture.
     */
    private class Pass(
        val era: Era, val view: String, val creature: String, val clip: String, val x0: Double, val y0: Double, val h0: Double,
        val x1: Double, val y1: Double = y0, val h1: Double = h0, val near: Double, val fog: Double, val lenS: Double, val everyS: Double,
        val turn: Double = 0.0, val both: Boolean = false, val fades: Boolean = false, val mirror: Boolean = false, val key: Double = 0.0,
        val bob: Double = 0.0, val look: Double = 0.0, val pitch: Double = 0.0, val firstS: Double = -1.0)

    private val PASSES = listOf(
        // ---- the dinosaurs
        Pass(Era.DINOSAURS, "0", "sauropod", "walk", 0.05, 0.345, 0.60, 0.95, near = 0.36, fog = 0.62, lenS = 46.0, everyS = 150.0, both = true, mirror = true),
        Pass(Era.DINOSAURS, "1", "pterosaur", "fly", 1.12, 0.78, 0.045, -0.10, 0.88, 0.075, near = 0.30, fog = 0.35, lenS = 19.0, everyS = 47.0, both = true, bob = 0.012),
        Pass(Era.DINOSAURS, "2", "raptor", "walk", 0.40, 0.29, 0.13, 0.62, near = 0.45, fog = 0.40, lenS = 7.0, everyS = 64.0, both = true, fades = true),
        Pass(Era.DINOSAURS, "4", "raptor", "walk", 1.10, 0.285, 0.27, -0.10, near = 0.55, fog = 0.14, lenS = 17.0, everyS = 95.0, both = true, look = 25.0),
        Pass(Era.DINOSAURS, "5", "sauropod", "walk", -0.08, 0.44, 0.13, 0.52, near = 0.36, fog = 0.50, lenS = 60.0, everyS = 105.0, both = true),
        Pass(Era.DINOSAURS, "6", "sauropod", "walk", 0.12, 0.335, 0.50, 0.90, near = 0.30, fog = 0.66, lenS = 60.0, everyS = 130.0, both = true, mirror = true),
        Pass(Era.DINOSAURS, "7", "raptor", "run", 0.20, 0.175, 0.20, 0.80, near = 0.56, fog = 0.35, lenS = 2.6, everyS = 53.0, both = true),
        Pass(Era.DINOSAURS, "U", "pterosaur", "fly", -0.15, 0.40, 0.10, 1.15, 0.62, 0.10, near = 0.30, fog = 0.45, lenS = 14.0, everyS = 58.0, both = true, bob = 0.01),
        // ---- the ice age
        Pass(Era.ICE, "0", "mammoth", "walk", 0.12, 0.275, 0.17, 0.90, 0.265, 0.18, near = 0.62, fog = 0.22, lenS = 62.0, everyS = 92.0, both = true),
        Pass(Era.ICE, "4", "mammoth", "walk", -0.12, 0.33, 0.24, 1.10, near = 0.42, fog = 0.25, lenS = 48.0, everyS = 110.0, both = true),
        Pass(Era.ICE, "5", "wolf", "walk", 0.36, 0.36, 0.055, 0.66, 0.30, 0.10, near = 0.50, fog = 0.20, lenS = 12.0, everyS = 66.0, both = true, look = 30.0),
        Pass(Era.ICE, "7", "mammoth", "walk", 0.30, 0.25, 0.20, 0.72, near = 0.40, fog = 0.25, lenS = 30.0, everyS = 85.0, both = true),
        Pass(Era.ICE, "2", "wolf", "walk", 0.05, 0.415, 0.045, 0.95, near = 0.45, fog = 0.30, lenS = 34.0, everyS = 100.0, both = true),
        Pass(Era.ICE, "U", "eagle", "fly", 0.30, 0.42, 0.06, 0.72, 0.62, 0.08, near = 0.25, fog = 0.10, lenS = 5.0, everyS = 60.0, both = true),
        // ---- the stone age
        Pass(Era.STONE, "0", "deer", "walk", 0.50, 0.36, 0.075, 0.90, near = 0.53, fog = 0.45, lenS = 26.0, everyS = 70.0, both = true),
        Pass(Era.STONE, "2", "deer", "walk", 0.66, 0.33, 0.06, 0.92, near = 0.46, fog = 0.40, lenS = 24.0, everyS = 84.0, both = true),
        Pass(Era.STONE, "3", "bat", "fly", 0.55, 0.92, 0.04, 0.30, 0.62, 0.11, near = 0.80, fog = 0.15, lenS = 3.4, everyS = 41.0, both = false, key = 0.5, bob = 0.03),
        Pass(Era.STONE, "4", "bat", "fly", 0.45, 0.50, 0.05, 0.95, 0.85, 0.16, near = 0.95, fog = 0.05, lenS = 2.2, everyS = 57.0, key = 0.6, bob = 0.03),
        Pass(Era.STONE, "6", "eagle", "fly", 0.16, 0.66, 0.05, 0.86, 0.74, 0.06, near = 0.45, fog = 0.35, lenS = 9.0, everyS = 75.0, both = true, bob = 0.01),
        Pass(Era.STONE, "7", "deer", "walk", 0.24, 0.46, 0.07, 0.52, near = 0.56, fog = 0.35, lenS = 15.0, everyS = 78.0, both = true),
        Pass(Era.STONE, "U", "bat", "fly", 0.45, 0.70, 0.05, 0.66, 0.92, 0.03, near = 0.60, fog = 0.10, lenS = 2.6, everyS = 37.0, bob = 0.02),
        // ---- Egypt
        Pass(Era.EGYPT, "0", "cat", "walk", 0.20, 0.27, 0.085, 0.84, 0.24, 0.10, near = 0.70, fog = 0.04, lenS = 15.0, everyS = 76.0, both = true, key = 0.35),
        Pass(Era.EGYPT, "1", "cat", "walk", 0.18, 0.13, 0.13, 0.90, near = 0.86, fog = 0.04, lenS = 11.0, everyS = 90.0, both = true, key = 0.4),
        Pass(Era.EGYPT, "2", "stork", "fly", 1.10, 0.66, 0.05, -0.10, 0.80, 0.07, near = 0.45, fog = 0.10, lenS = 12.0, everyS = 62.0, both = true, bob = 0.01),
        Pass(Era.EGYPT, "3", "cat", "walk", 0.30, 0.13, 0.12, 0.92, near = 0.75, fog = 0.03, lenS = 11.0, everyS = 83.0, both = true, key = 0.45),
        Pass(Era.EGYPT, "5", "camel", "walk", 0.08, 0.36, 0.095, 0.96, near = 0.45, fog = 0.30, lenS = 52.0, everyS = 95.0, both = true, key = 0.12),
        Pass(Era.EGYPT, "6", "cat", "walk", 0.26, 0.17, 0.09, 0.76, 0.16, 0.10, near = 0.75, fog = 0.02, lenS = 9.0, everyS = 71.0, both = true, key = 0.45),
        Pass(Era.EGYPT, "7", "stork", "fly", 0.15, 0.80, 0.045, 0.85, 0.88, 0.05, near = 0.40, fog = 0.10, lenS = 9.0, everyS = 68.0, both = true, bob = 0.01),
        // ---- the castle
        Pass(Era.CASTLE, "0", "bat", "fly", 0.42, 0.80, 0.016, 0.85, 0.90, 0.04, near = 0.40, fog = 0.05, lenS = 6.0, everyS = 43.0, both = true, bob = 0.02),
        Pass(Era.CASTLE, "2", "horse_knight", "walk", 0.40, 0.40, 0.13, 0.62, 0.20, 0.30, near = 0.80, fog = 0.10, lenS = 15.0, everyS = 120.0, turn = 48.0, fades = true, key = 0.35),
        Pass(Era.CASTLE, "3", "bat", "fly", 0.62, 0.62, 0.03, 0.95, 0.88, 0.07, near = 0.75, fog = 0.05, lenS = 3.0, everyS = 52.0, both = true, bob = 0.03),
        Pass(Era.CASTLE, "5", "horse_knight", "walk", 0.98, 0.22, 0.30, 0.06, 0.24, 0.27, near = 0.72, fog = 0.18, lenS = 19.0, everyS = 115.0, both = true, key = 0.05),
        Pass(Era.CASTLE, "6", "cat", "walk", 0.34, 0.30, 0.05, 0.66, 0.27, 0.06, near = 0.72, fog = 0.08, lenS = 12.0, everyS = 66.0, both = true, key = 0.12),
        Pass(Era.CASTLE, "7", "bat", "fly", 0.42, 0.78, 0.03, 0.66, 0.62, 0.08, near = 0.85, fog = 0.05, lenS = 2.8, everyS = 60.0, both = true, bob = 0.03),
        Pass(Era.CASTLE, "U", "bat", "fly", 0.35, 0.40, 0.04, 0.66, 0.72, 0.05, near = 0.30, fog = 0.05, lenS = 3.5, everyS = 45.0, both = true, bob = 0.02),
        // ---- Bucharest, 1930
        Pass(Era.INTERWAR, "0", "car1930", "roll", 0.16, 0.255, 0.115, 0.92, 0.250, 0.12, near = 0.72, fog = 0.06, lenS = 9.0, everyS = 58.0, both = true, key = 0.25),
        Pass(Era.INTERWAR, "1", "man", "walk", 0.98, 0.20, 0.27, 0.10, near = 0.78, fog = 0.04, lenS = 17.0, everyS = 88.0, both = true, key = 0.4),
        Pass(Era.INTERWAR, "2", "car1930", "roll", 0.56, 0.30, 0.10, 1.02, 0.26, 0.16, near = 0.60, fog = 0.12, lenS = 8.0, everyS = 71.0, both = true, key = 0.2),
        Pass(Era.INTERWAR, "3", "tram", "roll", 0.60, 0.33, 0.10, 0.70, 0.17, 0.36, near = 0.85, fog = 0.10, lenS = 14.0, everyS = 82.0, turn = 74.0, fades = true, key = 0.3, firstS = 74.0),
        Pass(Era.INTERWAR, "4", "man", "walk", 0.12, 0.33, 0.21, 0.92, 0.27, 0.26, near = 0.78, fog = 0.06, lenS = 21.0, everyS = 93.0, both = true, key = 0.4),
        Pass(Era.INTERWAR, "6", "cat", "walk", 0.20, 0.25, 0.06, 0.88, near = 0.80, fog = 0.04, lenS = 15.0, everyS = 64.0, both = true, key = 0.3),
        Pass(Era.INTERWAR, "7", "man", "walk", 0.22, 0.31, 0.15, 0.76, near = 0.70, fog = 0.18, lenS = 20.0, everyS = 80.0, both = true, key = 0.2),
    ) + StagingLater.passes { era, view, creature, clip, p -> Pass(era, view, creature, clip, p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], turn = p.getOrElse(10) { 0.0 },
        both = p.getOrElse(11) { 0.0 } > 0, fades = p.getOrElse(12) { 0.0 } > 0, key = p.getOrElse(13) { 0.0 }, bob = p.getOrElse(14) { 0.0 }) }

    /** Where the prowler goes through a view: its ground, its height, what hides it, the mist it stands in. */
    private class Lane(val y: Double, val h: Double, val near: Double, val fog: Double, val mirror: Boolean = false)
    private val PROWL = mapOf(
        "0" to Lane(0.335, 0.58, 0.36, 0.55, true), "1" to Lane(0.16, 0.62, 0.50, 0.45), "2" to Lane(0.27, 0.56, 0.45, 0.50), "3" to Lane(0.24, 0.62, 0.52, 0.42),
        "4" to Lane(0.27, 0.62, 0.42, 0.50), "5" to Lane(0.32, 0.54, 0.50, 0.42), "6" to Lane(0.33, 0.54, 0.36, 0.55, true), "7" to Lane(0.24, 0.60, 0.42, 0.45))
    /** The same for the castle's dragon in the air, and for what walks behind the blocks at home. */
    private val SKY = mapOf("0" to Lane(0.68, 0.27, 0.30, 0.10), "2" to Lane(0.68, 0.38, 0.30, 0.15), "3" to Lane(0.66, 0.34, 0.35, 0.10), "5" to Lane(0.64, 0.42, 0.30, 0.18),
        "6" to Lane(0.70, 0.36, 0.30, 0.12))
    private val GIANT = mapOf("5" to Lane(0.18, 0.66, 0.30, 0.40), "6" to Lane(0.38, 0.44, 0.30, 0.45), "7" to Lane(0.30, 0.62, 0.42, 0.45), "3" to Lane(0.26, 0.60, 0.40, 0.45))

    /** Every creature [view] of [era] may show (they are fetched and loaded with it). */
    fun creatures(era: Era, view: String): List<String> = (listOfNotNull(
        if (era == Era.DINOSAURS && view in PROWL) "trex" else null, if (era == Era.CASTLE && (view in SKY || view == "U")) "dragon" else null,
        if (era == Era.HOME && view in GIANT) "trex" else null, if (era == Era.ICE && view == "2") "whale" else null, if (era == Era.STONE && view in listOf("0", "4", "7")) "wolf" else null) +
        PASSES.filter { it.era == era && it.view == view }.map { it.creature }).distinct()

    /** Snow, sparks and fireflies drift only where there is a sky or a fire. */
    fun outdoors(era: Era, view: String): Boolean = when (era) {
        Era.ICE -> view !in listOf("1", "3"); Era.HOME -> view !in listOf("1", "4"); Era.FUTURE -> view !in listOf("2", "6"); Era.CASTLE -> view !in listOf("1", "4"); Era.EGYPT -> view != "6"
        Era.INTERWAR -> view !in listOf("4", "5"); else -> true
    }

    /** Everything [spot] shows of [era]. */
    class Now(
        val era: Era, val spot: Spot, val seed: Long,
        /** Seconds since the arrival, and the show's own clock. */
        val sinceS: Double, val tS: Double,
        val prowl: Pair<Prowl, Double>? = null, val mystery: Pair<Mystery, Double>? = null,
        /** The laboratory's tour ([LabTour.at]); NaN = not there. */
        val cue: Double = Double.NaN,
        /** The machine charging before a launch, 0..1. */
        val charge: Double = 0.0)

    fun shot(n: Now): Shot {
        val who = ArrayList<Shown>(); val lights = ArrayList<Glint>()
        regulars(n, who)
        val mood = when (n.era) {
            Era.DINOSAURS -> dinosaurs(n, who)
            Era.LAB -> lab(n)
            else -> n.mystery?.let { (m, t) -> mystery(n, m, t, who, lights) } ?: calm(n.era)
        }
        return Shot(mood, who, lights)
    }

    /** The time a mystery takes in every world: nobody else walks into it. */
    private fun busy(era: Era, a: Double, b: Double): Boolean {
        if (era == Era.LAB) return false
        val (first, every, len) = if (era == Era.DINOSAURS) Triple(Prowl.AFTER_S - 2, Prowl.EVERY_S, 78.0) else Triple(Mystery.AFTER_S - 1, Mystery.EVERY_S, 64.0)
        val k = floor((b - first) / every)
        return k >= 0 && a < first + k * every + len
    }

    private fun regulars(n: Now, out: MutableList<Shown>) {
        for ((i, p) in PASSES.withIndex()) {
            if (p.era != n.era || p.view != n.spot.view) continue
            // counted from the arrival: a visit always begins with nobody there, and the first comes early
            val k = floor(n.sinceS / p.everyS).toLong()
            if (k < 0) continue
            val r = Rnd.unit(n.seed, 1300L + i, k)
            val from = k * p.everyS + (p.everyS - p.lenS).coerceAtLeast(0.0) * r
            val u = (n.sinceS - from) / p.lenS
            if (u <= 0 || u >= 1 || busy(n.era, from, from + p.lenS)) continue
            val back = p.both && Rnd.unit(n.seed, 1400L + i, k) < 0.5
            val v = if (back) 1 - u else u
            val x = lerp(p.x0, p.x1, v)
            val h = lerp(p.h0, p.h1, v)
            val walked = abs(p.x1 - p.x0) * u * 16 / 9 * (if (p.turn > 60) 4.0 else 1.0)
            // towards us it goes faster as it comes nearer
            val y = lerp(p.y0, p.y1, v) + p.bob * wave(n.sinceS, 2.3, r)
            out += Shown(p.creature, p.clip, x, y, h, dir = if ((p.x1 > p.x0) != back) 1 else -1, turn = if (back) -p.turn else p.turn, pitch = p.pitch, near = p.near, fog = p.fog,
                look = p.look * ramp(u, 0.35, 0.45) * (1 - ramp(u, 0.6, 0.7)), alpha = if (p.fades) ramp(u, 0.0, 0.12) * (1 - ramp(u, 0.88, 1.0)) else 1.0,
                path = walked, mirror = p.mirror, key = p.key)
        }
    }

    private fun calm(era: Era): Mood = when (era) {
        Era.ICE -> Mood(mist = 0.35, wave = 0.0, wind = 0.6)
        Era.STONE -> Mood(mist = 0.25, wave = 0.7, flicker = 1.0, night = 0xFF16202E.toInt())
        Era.EGYPT -> Mood(mist = 0.30, wave = 0.7, flicker = 0.7, night = 0xFF1A2540.toInt(), wind = 0.4)
        Era.CASTLE -> Mood(mist = 0.75, wave = 0.6, flicker = 0.9, night = 0xFF1C2636.toInt(), wind = 0.8)
        Era.INTERWAR -> Mood(mist = 0.30, wave = 0.35, flicker = 0.12, night = 0xFF18243E.toInt(), rain = 0.55)
        Era.HOME -> Mood(mist = 0.12, wave = 0.7, flicker = 0.10, night = 0xFF1A2440.toInt(), wind = 0.7)
        Era.FUTURE -> Mood(mist = 0.30, wave = 0.8, flicker = 0.10, wind = 0.6)
        else -> Mood()
    }

    private fun dinosaurs(n: Now, who: MutableList<Shown>): Mood {
        val (p, t) = n.prowl ?: return Mood(mist = 0.8, wave = 0.6, wind = 1.0)
        val here = t < p.endS + 3
        val lane = PROWL[n.spot.view]
        if (here && lane != null) n.spot.x(p.az(t))?.let { x ->
            val near = p.near(t)
            val eye = p.eye(t)
            // never the whole of it for long: far off only a shape in the mist, and what is nearer hides it
            val h = lane.h * (0.62 + 0.38 * near)
            val azz = p.az(t)
            val went = t > p.leaveS + Prowl.LEAVE_STEPS * Prowl.LEAVE_GAP
            // it is placed by its shoulders: when it stands behind the box its head is there, not behind the next tree
            val roar = p.growlS?.let { (t - it) / 4.0 } ?: -1.0
            val roars = roar > 0 && roar < 1
            who += Shown("trex", if (roars) "roar" else "walk", x - p.side * 0.40 * h, lane.y, h, phase = if (roars) roar.coerceAtMost(0.97) else Double.NaN, dir = p.side, near = lane.near, fog = lane.fog * (1.15 - 0.35 * near) + 0.10 * p.light(t) * -1, look = 62 * eye, turn = 12 + 10 * eye,
                alpha = ramp(t, -0.5, 1.0) * (if (went) 1 - ramp(t, p.endS - 6, p.endS - 2) else 1.0), path = gait(p, azz), mirror = lane.mirror)
        }
        val still = if (here) ramp(t, 0.0, 6.0) * (1 - ramp(t, p.leaveS + 4, p.leaveS + 9)) else 0.0
        val l = p.light(t)
        return Mood(dim = 1.0 - 0.28 * still * (1 - l), glow = 1.0 - 0.15 * still, mist = 0.8 + 0.5 * still, wave = 0.6 - 0.5 * still, wind = 1.0 - 0.9 * still, tremor = if (here) p.tremor(t) else 0.0,
            night = 0xFF14263C.toInt())
    }

    /** How far (picture heights) the prowler has walked at [az]: a step of its own a step of its feet. */
    private fun gait(p: Prowl, az: Double) = abs(az) / 14.5 * 0.40

    private fun lab(n: Now): Mood {
        val s = LabTour.STATIONS.firstOrNull { it.key == n.spot.view }
        val on = LabTour.at(n.cue)
        // the station being told about stands in full light; the others wait in the half dark
        val lit = if (s != null) LabTour.lit(n.cue, s.ordinal) else 0.0
        val others = if (on != null) LabTour.STATIONS.sumOf { LabTour.lit(n.cue, it.ordinal) } else 0.0
        val machine = if (n.spot.view == "0") n.charge else 0.0
        val dim = if (s != null) 1.0 - 0.38 * (others - lit).coerceIn(0.0, 1.0) else 1.0 - 0.25 * others
        return Mood(dim = dim, glow = 1.0 + 0.35 * lit + 0.9 * machine, flicker = if (s?.key == "power" || machine > 0) 0.35 + 1.2 * maxOf(lit, machine) else 0.15,
            mist = 0.25, wave = 0.5, night = 0xFF1E2636.toInt(), tremor = 0.4 * machine)
    }

    private fun mystery(n: Now, m: Mystery, t: Double, who: MutableList<Shown>, lights: MutableList<Glint>): Mood {
        if (t < 0 || t > m.endS + 6) return calm(n.era)
        val c = calm(n.era); val v = n.spot.view; val az = n.spot.az
        when (n.era) {
            Era.ICE -> {
                val at = Mystery.shape(t)
                val dark = ramp(t, 8.0, 13.0) * (1 - ramp(t, Mystery.SHAPE_END_S + 1, Mystery.SHAPE_END_S + 6))
                // one great shape under the lake, slowly, from edge to edge; elsewhere only the groaning of the ice says where it is
                if (v == "2" && t > Mystery.SHAPE_S && t < Mystery.SHAPE_END_S) {
                    val u = (t - Mystery.SHAPE_S) / (Mystery.SHAPE_END_S - Mystery.SHAPE_S)
                    who += Shown("whale", "swim", lerp(-0.7, 1.7, u), 0.09 + 0.02 * sin(t * 0.4), 0.33, near = 1.0, fog = 0.0, under = true, alpha = 0.74)
                }
                val by = abs(Mystery.turn(at, az))
                val shake = if (t in Mystery.SHAPE_S..Mystery.SHAPE_END_S) (1 - by / 60).coerceIn(0.0, 1.0) * 0.5 * maxOf(0.0, wave(t, 4.6)) else 0.0
                return Mood(dim = 1 - 0.40 * dark, glow = 1.0, mist = 0.5, wave = 0.0, wind = 0.6 * (1 - dark), tremor = shake,
                    crack = if (v == "2" || v == "1" || v == "6") ramp(t, Mystery.SHAPE_END_S - 1, Mystery.SHAPE_END_S + 1.2) * (1 - ramp(t, 58.0, 62.0)) else 0.0, night = 0xFF123A5A.toInt())
            }
            Era.STONE -> {
                val fire = Mystery.fire(t)
                val dark = 1 - fire
                EYES[v]?.forEachIndexed { i, e ->
                    // pairs of eyes come one after another, look, blink, and shift a little nearer
                    val a = ramp(t, 14.0 + 2.7 * i + e[3], 15.2 + 2.7 * i + e[3]) * (1 - ramp(t, Mystery.FIRE_BACK_S - 1.5 + 0.4 * i, Mystery.FIRE_BACK_S - 0.8 + 0.4 * i))
                    val blink = if (Math.floorMod(((t + i * 1.7) * 10).toLong(), 41L) < 2) 0.0 else 1.0
                    if (a * blink > 0.01) for (sx in listOf(-1.0, 1.0))
                        lights += Glint(e[0] + sx * e[2] * 0.95 + 0.004 * wave(t, 7.0, i * 0.3), e[1] + 0.004 * wave(t, 5.0, i * 0.4), e[2] * 0.55, 0xFFFFC46A.toInt(), 0.95 * a * blink, soft = true)
                }
                // the one that stays: it comes in from the dark to the fire that is lit again
                if (v == "0" && t > Mystery.FIRE_BACK_S + 4) {
                    // (it stands and looks at us, turns round and goes back the way it came)
                    val u = ramp(t, Mystery.FIRE_BACK_S + 4, Mystery.FIRE_BACK_S + 15)
                    val round = ramp(t, Mystery.FIRE_BACK_S + 20, Mystery.FIRE_BACK_S + 22.5)
                    val off = ramp(t, Mystery.FIRE_BACK_S + 21.5, m.endS + 5.5)
                    val walks = u < 0.999 || round > 0.001
                    who += Shown("wolf", if (walks) "walk" else "idle", lerp(1.0, 0.63, u) + 0.40 * off, 0.215, 0.17, dir = -1, turn = 180 * round, near = 0.86, fog = 0.03, key = 0.8 * fire,
                        path = u * 0.66 + round * 0.08 + off * 0.71, look = 28 * ramp(t, Mystery.FIRE_BACK_S + 16, Mystery.FIRE_BACK_S + 18) * (1 - round))
                }
                return Mood(dim = 1 - 0.66 * dark, glow = 0.10 + 0.94 * fire + 0.35 * ramp(t, Mystery.FIRE_BACK_S, Mystery.FIRE_BACK_S + 1) * (1 - ramp(t, Mystery.FIRE_BACK_S + 1, Mystery.FIRE_BACK_S + 4)),
                    flicker = 1.0 + dark, mist = 0.25, wave = 0.7, night = 0xFF141C2A.toInt())
            }
            Era.EGYPT -> {
                val lit = Mystery.torches(t, az)
                val seam = if (v == "4") ramp(t, Mystery.SEAM_S, Mystery.SEAM_S + 4) * (1 - ramp(t, Mystery.RELIGHT_S - 1.5, Mystery.RELIGHT_S + 1.5)) else 0.0
                val knock = if (v == "4") m.noises.filter { it.kind == Noise.Kind.KNOCK && t >= it.atS }.maxOfOrNull { kotlin.math.exp(-(t - it.atS) * 5) * it.gain } ?: 0.0 else 0.0
                val beat = 0.72 + 0.28 * wave(t, 3.1) + knock * 0.8
                return Mood(dim = 1 - 0.68 * (1 - lit), glow = 0.08 + 0.97 * lit, flicker = 0.7 + 1.5 * (1 - lit), night = 0xFF1A2742.toInt(), mist = 0.3, wave = 0.7, tremor = 0.5 * knock,
                    seam = SEAM, seamA = seam * beat)
            }
            Era.CASTLE -> {
                val b = Mystery.breath(t)
                val gone = ramp(t, Mystery.FLY_S, Mystery.FLY_S + 3)
                val here = 1 - ramp(t, m.endS - 2, m.endS + 5)
                if (v == "0") lights += Glint(TOWER[0], TOWER[1], 0.010, 0xFFFF7A1E.toInt(), (0.7 * b * (1 - 0.8 * gone)).coerceIn(0.0, 1.0) * here, soft = true)
                val lane = SKY[v]
                if (t > Mystery.FLY_S && t < Mystery.FLY_END_S && lane != null) n.spot.x(Mystery.dragon(t))?.let { x ->
                    val out = if (v == "0") ramp(t, Mystery.FLY_S, Mystery.FLY_S + 3) else 1.0
                    who += Shown("dragon", "fly", x, lane.y + 0.10 * (out - 1) + 0.02 * wave(t, 6.0), lane.h * (0.45 + 0.55 * out), dir = 1, near = lane.near, fog = lane.fog, pitch = 6.0, roll = -10.0, turn = 12.0,
                        phase = (t - Mystery.FLY_S) / Mystery.WINGBEAT_S)
                }
                // overhead: once across the moon, with all its wings
                if (v == "U" && t > Mystery.FLY_S + 9 && t < Mystery.FLY_S + 18) {
                    val u = (t - Mystery.FLY_S - 9) / 9
                    who += Shown("dragon", "fly", lerp(-0.3, 1.3, u), lerp(0.30, 0.62, u), 0.42, near = 0.30, fog = 0.05, roll = 70.0, phase = (t - Mystery.FLY_S) / Mystery.WINGBEAT_S)
                }
                val inside = v == "3" || v == "4"
                val shade = if (t > Mystery.FLY_S && t < Mystery.FLY_END_S) kotlin.math.exp(-(Mystery.turn(Mystery.dragon(t), az) / 22).let { it * it }) else 0.0
                return Mood(dim = 1 - 0.35 * shade, glow = if (inside) lerp(1.0, 0.35 + 0.75 * b, here * ramp(t, 3.0, 7.0)) else 1.0 - 0.3 * shade, flicker = 0.9 + shade, mist = 0.75, wave = 0.6, wind = 0.8 + 2.5 * shade,
                    night = 0xFF10182A.toInt(), tremor = if (t in Mystery.ROAR_S..(Mystery.ROAR_S + 3)) 0.4 else 0.0)
            }
            Era.INTERWAR -> {
                val on = Mystery.city(t, az)
                val radio = ramp(t, 20.0, 22.0) * (1 - ramp(t, 45.0, 47.0))
                val keep = if (v == "6" && radio > 0) doubleArrayOf(RADIO[0], RADIO[1], RADIO[2] * (0.9 + 0.05 * wave(t, 2.7))) else null
                return Mood(dim = 1 - 0.72 * (1 - on), glow = 0.03 + 0.98 * on, flicker = 0.12, night = 0xFF1A2846.toInt(), mist = 0.30, wave = 0.35, rain = 0.55, keep = keep)
            }
            Era.HOME -> {
                val lane = GIANT[v]
                if (t > Mystery.GIANT_S && t < Mystery.GIANT_END_S && lane != null) n.spot.x(Mystery.giant(t))?.let { x ->
                    who += Shown("trex", "walk", x, lane.y, lane.h, dir = -1, near = lane.near, fog = lane.fog, path = (Mystery.GIANT_S + t) * 0.24, turn = 8.0)
                }
                var shake = 0.0
                for (s in m.noises) if (s.kind == Noise.Kind.STEP) { val u = t - s.atS; if (u >= 0 && u < 2) shake += s.gain * kotlin.math.exp(-u * 3.2) }
                val by = if (t in Mystery.GIANT_S..Mystery.GIANT_END_S) (1 - abs(Mystery.turn(Mystery.giant(t), az)) / 70).coerceIn(0.0, 1.0) else 0.0
                return Mood(glow = 1 - 0.35 * shake * by, flicker = 0.10 + 1.6 * shake, mist = 0.12, wave = 0.7, wind = 0.7, tremor = shake.coerceAtMost(1.0), dim = 1 - 0.12 * by, night = 0xFF1A2440.toInt())
            }
            Era.FUTURE -> {
                val p = m.pulse(t, az)
                val wait = ramp(t, 6.0, 8.5) * (1 - ramp(t, m.answerS + 9, m.answerS + 13))
                return Mood(dim = 1 - 0.28 * wait + 0.18 * p, glow = 1 - 0.75 * wait + 1.15 * p, flicker = 0.10, mist = 0.30, wave = 0.8, wind = 0.6, night = 0xFF16304A.toInt())
            }
            else -> return c
        }
    }

    // where things are in the pictures
    private val SEAM = doubleArrayOf(0.447, 0.205, 0.556, 0.534)
    private val TOWER = doubleArrayOf(0.457, 0.765)
    private val RADIO = doubleArrayOf(0.333, 0.47, 0.20)
    /** x, y, size, later by: eyes in the dark of the cave's holes. */
    private val EYES: Map<String, List<DoubleArray>> = mapOf(
        "0" to listOf(doubleArrayOf(0.115, 0.40, 0.0085, 0.0), doubleArrayOf(0.075, 0.33, 0.007, 3.0)),
        "4" to listOf(doubleArrayOf(0.175, 0.44, 0.0095, 0.0), doubleArrayOf(0.51, 0.42, 0.0085, 0.8), doubleArrayOf(0.235, 0.37, 0.007, 1.5), doubleArrayOf(0.475, 0.36, 0.0065, 2.0)),
        "5" to listOf(doubleArrayOf(0.62, 0.35, 0.005, 1.0), doubleArrayOf(0.36, 0.34, 0.005, 2.5)),
        "7" to listOf(doubleArrayOf(0.055, 0.36, 0.006, 0.0), doubleArrayOf(0.80, 0.42, 0.006, 1.6), doubleArrayOf(0.52, 0.50, 0.005, 2.6)))
}
