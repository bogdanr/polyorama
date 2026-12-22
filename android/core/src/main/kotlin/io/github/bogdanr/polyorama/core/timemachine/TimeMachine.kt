package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.PaceAnchor
import io.github.bogdanr.polyorama.core.scene.SceneDef
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sign
import kotlin.math.tan

/**
 * The time machine (plan time-machine v1): the room is the cabin of a machine that flies through
 * time. Changing the scene's `destination` is a **trip**: a countdown, the launch, the flight down
 * the tunnel with the years rolling by, the arrival, and then the world of that time around the room.
 *
 * Everything is f(scene start, anchor, settings, show time), like every scene: the walls agree
 * without messages. The trip's start and where it left from ride in the room's replicated
 * [PaceAnchor] ([anchor]); a scene start is a trip from the laboratory ([Era.LAB]).
 */
object TimeMachine {
    /** The times the machine knows, oldest first (the order of the `destination` options). */
    enum class Era(val key: String, val year: Int) {
        DINOSAURS("dinosaurs", -66_000_000),
        ICE("ice", -20_000),
        /** The stone age by a lake: the camp, the painted rock, the first temple (owner 2026-11-28). */
        STONE("stone", -10_000),
        EGYPT("egypt", -2560),
        CASTLE("castle", 1350),
        /** Between the wars: Bucharest, "little Paris" (owner 2026-11-28: the old home looked like 1940). */
        INTERWAR("interwar", 1930),
        /** Today: [year] is not used, the wall's own year is. */
        HOME("home", 0),
        /** A good hundred years on (owner 2026-12-19: "it looks more like 100+ years in the future so let's say so"; it was 2350). */
        FUTURE("future", 2150),
        /**
         * The laboratory where the machine is built and looked after (owner 2026-12-01: "o scenă
         * laborator în care lucrăm efectiv la mașina timpului"): today, like [HOME], and where the
         * scene starts. Last, outside the order of the years, so no kept `destination` moves.
         */
        LAB("lab", 0);

        /** In our own time (home and the laboratory): no years lie between two of these. */
        val now: Boolean get() = this == HOME || this == LAB

        /**
         * How many years before [nowYear] (negative = after it). A time told in round thousands or
         * millions of years is that long ago, whatever the year on the wall's clock.
         */
        fun ago(nowYear: Int): Int = if (now) 0 else if (year <= -10_000) -year else nowYear - year
    }

    val ERAS = Era.values().toList()
    val KEYS = ERAS.map { it.key }
    val HOME = Era.HOME.ordinal
    val LAB = Era.LAB.ordinal

    /** Flight length per `journey` option, seconds: short. The long journey's depends on the years ([longFlight]). */
    val FLIGHTS = listOf(9.0, 15.0)

    /**
     * The long journey (owner 2026-11-27: "start one year per second and then every year should go
     * faster, such that going to dinosaurs takes at most 5 minutes but traveling 200 years should
     * also take at least 2 minutes"): the counter runs at 1 + (K y)^2 years a second after y years,
     * so y(u) = tan(K u) / K. 200 years take atan(200 K) / K = 146 s; no trip can take longer than
     * pi / 2K = 262 s (66 million years: 261.8 s).
     */
    const val K = 0.006

    /** Seconds the long journey takes to cover [years] from today. */
    fun longFlight(years: Double): Double = atan(K * abs(years)) / K

    /** Years covered [u] seconds into a long journey from today (never past [years]). */
    fun longYears(u: Double, years: Double): Double = if (u <= 0) 0.0 else minOf(abs(years), tan(K * minOf(u, longFlight(years))) / K)

    /**
     * The long journey between any two times (owner 2026-12-19: "from ancient Egypt to the interwar
     * period the timer goes by very slowly": the years ran at 1 + (K y)^2 counted from where the trip
     * *began*, so a trip that set off far away crawled through two minutes of years nobody can tell
     * apart). The pace now depends on how far from **today** the machine is: a year a second near our
     * own time, ever faster far from it, whichever way it flies. A time [ago] years before today
     * (negative = after) lies at [longAt] seconds on that clock; a trip runs along it from one to the
     * other. From today this is the law above, unchanged. Egypt to 1930: 169 s, fast at first, a year
     * and a third a second at the end (it was 256 s, the first two minutes a year a second).
     */
    fun longAt(ago: Double): Double = sign(ago) * atan(K * abs(ago)) / K
    private fun longAgoAt(g: Double): Double = sign(g) * tan(minOf(K * abs(g), PI / 2 - 1e-9)) / K
    /** No long journey takes longer than a trip from today to the far end of time (a trip across today would: it is flown faster). */
    val LONG_MAX = PI / (2 * K)
    /** Seconds the long journey takes between two times (years before today). */
    fun longFlight(fromAgo: Double, toAgo: Double): Double = minOf(abs(longAt(toAgo) - longAt(fromAgo)), LONG_MAX)
    /** Years before today on the counter [u] seconds into a long journey of [flightS] seconds. */
    fun longAgo(u: Double, fromAgo: Double, toAgo: Double, flightS: Double): Double {
        if (u <= 0) return fromAgo
        if (u >= flightS) return toAgo
        val v = longAgoAt(longAt(fromAgo) + (longAt(toAgo) - longAt(fromAgo)) * u / flightS)
        return v.coerceIn(minOf(fromAgo, toAgo), maxOf(fromAgo, toAgo))
    }
    /** Seconds into a long journey of [flightS] seconds at which the counter shows [ago]. */
    fun longWhen(ago: Double, fromAgo: Double, toAgo: Double, flightS: Double): Double {
        val span = longAt(toAgo) - longAt(fromAgo)
        return if (span == 0.0) 0.0 else ((longAt(ago) - longAt(fromAgo)) / span).coerceIn(0.0, 1.0) * flightS
    }

    // The trip, in seconds from its start.
    /** The destination card is up and the narrator names the destination; then the count begins. */
    const val ARM_S = 4.6
    /** Numerals counted before the launch, one a second. */
    const val COUNT = 3
    const val LAUNCH_S = ARM_S + COUNT
    /** A destination changed in the middle of a flight: the machine turns to it without stopping. */
    const val REROUTE_S = 6.0
    /** From home to the laboratory or back: no flight (they are the same day), the lights go down there and come up here. */
    const val WALK_S = 2.2
    /** The world comes out of the light, and its layers come to rest. */
    const val REVEAL_S = 2.2
    const val SETTLE_S = 6.0
    /** The title card: after the arrival, for this long. */
    const val TITLE_AT_S = 1.6
    const val TITLE_S = 9.0
    /** Tube radii per second at full speed (a dial every [DIAL_GAP] radii: about one a second). */
    const val CRUISE = 11.0
    const val DIAL_GAP = 10.0
    /** The tunnel's distance wraps here (the shader's noise is 256 long; dials every 10): a whole number of both. */
    const val TRAVEL_WRAP = 1280.0

    /**
     * One trip. [flying] = it began in the tunnel (the destination changed in mid flight): no
     * countdown, a short flight on. [from] == [to] = no trip (the scene started in the laboratory): the
     * world is simply there.
     */
    data class Trip(val from: Int, val to: Int, val startMs: Long, val flightS: Double, val flying: Boolean,
                    /** The long journey: the years at [K]'s pace ([longYears]); the tunnel speeds up over the whole flight. */
                    val long: Boolean = false) {
        val still: Boolean get() = from == to && !flying
        /** Between home and the laboratory: a few steps, not a flight ([WALK_S]). */
        val walk: Boolean get() = !flying && from != to && ERAS[from].now && ERAS[to].now
        val launchS: Double get() = if (flying || walk) 0.0 else LAUNCH_S
        val arriveS: Double get() = if (still) 0.0 else if (walk) WALK_S else launchS + flightS
        /** -1 = towards the past, +1 = towards the future (the laboratory is where home is in time). */
        val dir: Int get() = if (rank(to) < rank(from)) -1 else 1
        private fun rank(era: Int) = if (era == LAB) HOME else era
    }

    /** What the walls show at one moment of a trip ([at]). All 0..1 unless said. */
    class Frame(
        /** Seconds since the trip began, and since it arrived (negative before). */
        val s: Double, val sinceArrival: Double,
        /** The world left behind and the world arrived in: how much of each is on the walls. */
        val fromWorld: Double, val toWorld: Double,
        /** The tunnel: its strength, the machine's speed, how far it has flown (tube radii, wrapped), the light ahead. */
        val tunnel: Double, val speed: Double, val travel: Double, val core: Double,
        /** 0 = the world's layers still far apart, 1 = at rest. */
        val settle: Double,
        /** The numeral to show (3, 2, 1; 0 = none) and how far into its second it is. */
        val count: Int, val countPhase: Double,
        /** The destination card (before the launch), the years counter (in flight), the title (after the arrival). */
        val card: Double, val counter: Double, val title: Double,
        /** Years before today the counter shows now (negative = after today). */
        val ago: Double,
        /** How hard the cabin shakes. */
        val shake: Double,
        /** The machine gathering itself before the launch (the laboratory's wheels spin up with it), gone as it goes. */
        val charge: Double = 0.0,
    )

    private fun ramp(x: Double, a: Double, b: Double): Double {
        val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    /** The machine's speed, 0..1, [u] seconds after the launch of a flight of [flightS] seconds. */
    fun speed(u: Double, flightS: Double, flying: Boolean, long: Boolean = false): Double {
        if (u < 0) return 0.0
        if (long && !flying) return longSpeed(u, flightS)
        val up = if (flying) 1.0 else SPEED_LOW + (1 - SPEED_LOW) * (u / ACCEL_S).coerceIn(0.0, 1.0)
        val left = flightS - u
        val down = when {
            left >= BRAKE_S -> 1.0
            left >= 0 -> SPEED_END + (1 - SPEED_END) * left / BRAKE_S
            else -> SPEED_END * exp(left / 1.2) // after the arrival it drifts to a stop
        }
        return up * down
    }

    /**
     * The long journey's speed: it sets off slowly and gathers speed for three quarters of the flight
     * (as the years do), then cruises and brakes like a short one.
     */
    private fun longSpeed(u: Double, t: Double): Double {
        val a = LONG_ACCEL * t
        val left = t - u
        return when {
            left < 0 -> SPEED_END * exp(left / 1.2)
            left < BRAKE_S -> SPEED_END + (1 - SPEED_END) * left / BRAKE_S
            u < a -> LONG_LOW + (1 - LONG_LOW) * (u / a) * (u / a)
            else -> 1.0
        }
    }

    /** The integral of [longSpeed] from the launch: in closed form (a flight is minutes long). */
    private fun longTravel(u: Double, t: Double): Double {
        val a = LONG_ACCEL * t
        val b = t - BRAKE_S
        fun up(x: Double) = LONG_LOW * x + (1 - LONG_LOW) * (if (x < a) x * x * x / (3 * a * a) else a / 3 + (x - a))
        if (u <= b) return CRUISE * up(u)
        var sum = up(b)
        val x = minOf(u, t)
        sum += SPEED_END * (x - b) + (1 - SPEED_END) / BRAKE_S * (BRAKE_S * BRAKE_S - (t - x) * (t - x)) / 2
        if (u > t) sum += SPEED_END * 1.2 * (1 - exp(-(u - t) / 1.2))
        return CRUISE * sum
    }

    private const val LONG_ACCEL = 0.75
    private const val LONG_LOW = 0.16

    /** Tube radii flown [u] seconds after the launch (the integral of [speed], exactly the same on every wall). */
    fun travel(u: Double, flightS: Double, flying: Boolean, long: Boolean = false): Double {
        if (u <= 0) return 0.0
        if (long && !flying) return longTravel(u, flightS)
        // Trapezoids on a fixed grid from the launch, then the part of the last step: the speed is
        // never negative, so the distance never runs back, and every wall adds the same numbers.
        val h = 0.05
        val whole = floor(u / h).toInt()
        var sum = 0.0
        var v0 = speed(0.0, flightS, flying)
        for (i in 1..whole) {
            val v1 = speed(i * h, flightS, flying)
            sum += (v0 + v1) * h / 2
            v0 = v1
        }
        sum += (v0 + speed(u, flightS, flying)) * (u - whole * h) / 2
        return CRUISE * sum
    }

    private const val ACCEL_S = 2.6
    private const val BRAKE_S = 3.2
    private const val SPEED_LOW = 0.06
    private const val SPEED_END = 0.10

    /** The years run on a curve that makes every part of the flight count: slow near today, ever faster far away. */
    private fun warp(ago: Double): Double = sign(ago) * ln(1 + abs(ago) / WARP_YEARS)
    private fun unwarp(g: Double): Double = sign(g) * (exp(abs(g)) - 1) * WARP_YEARS
    private const val WARP_YEARS = 40.0

    /** Years before today on the counter, [p] of the way (0..1) from [fromAgo] to [toAgo]. */
    fun counter(fromAgo: Int, toAgo: Int, p: Double): Double {
        if (p <= 0) return fromAgo.toDouble()
        if (p >= 1) return toAgo.toDouble()
        return unwarp(warp(fromAgo.toDouble()) + (warp(toAgo.toDouble()) - warp(fromAgo.toDouble())) * p)
    }

    /** The moment [s] seconds into [trip]; [nowYear] = the year on the wall's clock. */
    fun at(trip: Trip, s: Double, nowYear: Int): Frame {
        val toAgo = ERAS[trip.to].ago(nowYear)
        if (trip.still) {
            // The scene started in the laboratory: the machine wakes up where it stands.
            return Frame(s, s, 0.0, ramp(s, 0.0, 1.5), 0.0, 0.0, 0.0, 0.0, 1.0, 0, 0.0, 0.0, 0.0,
                ramp(s, TITLE_AT_S, TITLE_AT_S + 1.0) * (1 - ramp(s, TITLE_AT_S + TITLE_S - 1.5, TITLE_AT_S + TITLE_S)), toAgo.toDouble(), 0.0)
        }
        if (trip.walk) {
            // Home and the laboratory are the same day: the lights go down in one and come up in the other.
            val w = s - WALK_S
            return Frame(s, w, 1 - ramp(s, 0.0, WALK_S - 0.2), ramp(w, 0.0, REVEAL_S), 0.0, 0.0, 0.0, 0.0, 1.0, 0, 0.0, 0.0, 0.0,
                ramp(w, TITLE_AT_S, TITLE_AT_S + 1.0) * (1 - ramp(w, TITLE_AT_S + TITLE_S - 1.5, TITLE_AT_S + TITLE_S)), 0.0, 0.0)
        }
        val launch = trip.launchS
        val arrive = trip.arriveS
        val u = s - launch
        val a = s - arrive
        val fromAgo = ERAS[trip.from].ago(nowYear)
        var count = 0
        var phase = 0.0
        if (!trip.flying && s >= ARM_S && s < LAUNCH_S) {
            val k = floor(s - ARM_S).toInt()
            count = COUNT - k
            phase = s - ARM_S - k
        }
        val tunnel = if (trip.flying) 1 - ramp(a, 0.2, REVEAL_S) else ramp(u, -0.25, 0.9) * (1 - ramp(a, 0.2, REVEAL_S))
        return Frame(
            s = s, sinceArrival = a,
            // The old world dims a little while the machine counts, then melts into the tunnel.
            fromWorld = if (trip.flying) 0.0 else (1 - 0.35 * ramp(s, 0.0, LAUNCH_S)) * (1 - ramp(u, -0.2, 0.9)),
            toWorld = ramp(a, -0.15, REVEAL_S * 0.75),
            tunnel = tunnel,
            speed = speed(u, trip.flightS, trip.flying, trip.long),
            travel = travel(u, trip.flightS, trip.flying, trip.long) % TRAVEL_WRAP,
            core = ramp(a, -1.4, 0.15) * (1 - ramp(a, 0.3, REVEAL_S + 0.4)),
            settle = 1 - (1 - ramp(a, -0.2, SETTLE_S)).let { it * it },
            count = count, countPhase = phase,
            card = if (trip.flying) 0.0 else ramp(s, 0.0, 0.5) * (1 - ramp(u, -0.4, 0.3)),
            counter = ramp(u, 0.3, 1.2) * (1 - ramp(a, 0.4, 1.6)),
            title = ramp(a, TITLE_AT_S, TITLE_AT_S + 1.0) * (1 - ramp(a, TITLE_AT_S + TITLE_S - 1.5, TITLE_AT_S + TITLE_S)),
            ago = if (trip.long && !trip.flying) longAgo(u, fromAgo.toDouble(), toAgo.toDouble(), trip.flightS)
                else counter(fromAgo, toAgo, ramp(u, 0.6, trip.flightS - 0.4).let { 0.5 * it + 0.5 * ((u - 0.6) / (trip.flightS - 1.0)).coerceIn(0.0, 1.0) }),
            // The launch kicks, the flight hums, the braking shudders.
            shake = (ramp(u, -0.1, 0.4) * (1 - ramp(u, 0.6, 3.0)) + 0.15 * tunnel + 0.6 * ramp(a, -BRAKE_S, -0.4) * (1 - ramp(a, -0.2, 1.0))).coerceIn(0.0, 1.0),
            charge = if (trip.flying) 0.0 else ramp(s, 0.3, LAUNCH_S) * (1 - ramp(u, 0.0, 1.2)),
        )
    }

    // ---- The trip in the replicated state --------------------------------------------------------

    /**
     * The trip the scene is on: from the [anchor] when the destination changed since the scene
     * started, else the scene's own start, which is a trip from home.
     */
    fun trip(def: SceneDef, params: List<Int>, t0Ms: Long, anchor: PaceAnchor, nowYear: Int = thisYear()): Trip {
        val to = def.normalize(params)[def.index(DESTINATION)]
        val journey = def.normalize(params)[def.index(JOURNEY)]
        val long = journey == LONG
        fun flight(from: Int): Double =
            if (ERAS[from].now && ERAS[to].now) WALK_S
            else if (long) longFlight(ERAS[from].ago(nowYear).toDouble(), ERAS[to].ago(nowYear).toDouble()).coerceAtLeast(FLIGHTS[0])
            else FLIGHTS.getOrElse(journey) { FLIGHTS[0] }
        if (anchor.none) return Trip(LAB, to, t0Ms, flight(LAB), flying = false, long = long)
        val flying = anchor.fromPermille == FLYING
        val from = (anchor.baseMs and 15).toInt().coerceIn(0, ERAS.size - 1)
        return Trip(from, to, anchor.tMs, if (flying) REROUTE_S else flight(from), flying, long)
    }

    /** What the room did on a trip: somebody was heard, somebody turned the light on. */
    enum class Cue { HEARD, LIGHT }
    class Did(val cue: Cue, val atS: Double)

    /** The last thing the room did on the trip of [anchor] (it rides in the anchor, over the world the trip came from). */
    fun did(anchor: PaceAnchor): Did? = Cue.entries.getOrNull((anchor.baseMs shr 4 and 3).toInt() - 1)?.let { Did(it, (anchor.baseMs shr 6) / 1000.0) }

    /** The anchor of the same trip once [cue] happened at shared show ms [nowMs]; a scene that never changed its destination gets one. */
    fun cued(anchor: PaceAnchor, t0Ms: Long, cue: Cue, nowMs: Long): PaceAnchor {
        val a = if (anchor.none) PaceAnchor(t0Ms, LAB.toLong(), 0) else anchor
        return a.copy(baseMs = (a.baseMs and 15) or ((cue.ordinal + 1L) shl 4) or ((nowMs - a.tMs).coerceAtLeast(0) shl 6))
    }

    /**
     * Is this the picture the way ahead goes through (the narrator's, the one that teaches)? Where the
     * room is known ([cabin]): the picture the ray straight ahead lands in (left and top edges in,
     * right and bottom out, so two pictures side by side never both are). Else the hero's slice of
     * the strip ([x0], [span], [hero], [total] in wall widths).
     */
    fun ahead(cabin: io.github.bogdanr.polyorama.core.room.Cabin.View?, x0: Double, span: Double, total: Double, hero: Double): Boolean {
        if (cabin == null) {
            val h = if (hero >= 0) hero else total / 2
            return h >= x0 && h < x0 + span
        }
        if (cabin.pitch != 0 || kotlin.math.cos(cabin.yaw) < 0.2) return false
        val x = -kotlin.math.tan(cabin.yaw) * cabin.dist - cabin.across
        val half = span * 9.0 / 32.0
        return x >= -span / 2 && x < span / 2 && -cabin.rise >= -half && -cabin.rise < half
    }

    /**
     * Is the sight at [at] of the way round the room (0..1 of the strip, as the worlds place their
     * landmarks) in the picture that covers [x0] to [x0] + [span] of a strip [total] long (wall
     * widths)? Left edge in, right edge out: one picture of the room has it. The laboratory's lessons
     * are shown, and told, on the wall their bench stands at.
     */
    fun holds(x0: Double, span: Double, total: Double, at: Double): Boolean {
        if (total <= 0) return false
        val d = at * total - x0
        val w = d - total * floor(d / total)
        return w < span
    }

    /** The year on this machine's clock (every wall has the same one, but for a moment at New Year). */
    fun thisYear(): Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

    /** The `journey` option of the long journey. */
    const val LONG = 1

    /**
     * The anchor after `destination` changes from option [oldTo] at shared show ms [nowMs].
     *
     * While the machine still counts (before the launch) the trip stays as it is and simply gets
     * the new destination: the children can turn the dial during the countdown. In the tunnel the
     * machine turns towards the new time without stopping. Otherwise a new trip starts here.
     */
    fun changed(def: SceneDef, oldParams: List<Int>, t0Ms: Long, anchor: PaceAnchor, nowMs: Long, oldTo: Int): PaceAnchor {
        val now = trip(def, oldParams, t0Ms, anchor)
        val s = (nowMs - now.startMs) / 1000.0
        return when {
            now.still || now.walk -> PaceAnchor(maxOf(1L, nowMs), oldTo.toLong(), 0)
            !now.flying && s < LAUNCH_S - 0.3 -> anchor
            s < now.arriveS - 0.5 -> PaceAnchor(maxOf(1L, nowMs), now.from.toLong(), FLYING)
            else -> PaceAnchor(maxOf(1L, nowMs), oldTo.toLong(), 0)
        }
    }

    const val DESTINATION = "destination"
    const val JOURNEY = "journey"
    const val SUBWOOFER = "subwoofer"
    /** [PaceAnchor.fromPermille] of a trip that began in the tunnel. */
    const val FLYING = 1
}
