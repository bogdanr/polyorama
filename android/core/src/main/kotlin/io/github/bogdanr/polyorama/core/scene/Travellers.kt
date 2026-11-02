package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sin

/**
 * "Travellers" (plan travellers v1, T1), the default scene: a few points of light with short
 * crisp trails drifting along the room's world strip. The strip can hold a **virtual gap** of
 * [GAP] wall widths after every picture (the dark wall between two pictures: a traveller would be
 * unseen while crossing it). It is 0 for now (owner, 2026-11-02): the room does not measure the
 * real gaps, so a traveller leaving one picture comes straight out on the next. With one wall it
 * leaves at one side and comes back at the other.
 * Now and then two of them meet inside a wall and circle each other for a while, and now and then
 * a pack of one to three racers streaks once around the whole room, about a second on each wall.
 *
 * Travellers move on the room's **travel clock** (`tau`, travel seconds; see [PaceAnchor]): a new
 * speed changes how fast it runs from now on, so nobody jumps. Their sway, the meetings and the
 * racers keep show time.
 *
 * Everything is f(seed, show time, settings), like every scene: the walls agree without messages.
 *
 * Coordinates: x in wall widths along the *virtual* strip ("u"; picture k starts at
 * [virtualX0]), y in design px of the 1280x720 wall, **y up**. Positions are returned unwrapped
 * (continuous in time); [wrap] brings one next to a picture.
 */
object Travellers {
    const val WALL_W = 1280.0
    const val WALL_H = 720.0
    /** Mirrors `Design.SAFE` (agent): nothing comes closer to the top or bottom edge. */
    const val SAFE = 48.0
    /**
     * Dark wall assumed between two pictures, in wall widths. 0 = none (owner, 2026-11-02, until the
     * room measures real gaps; it was 0.3 for every gap, which was wrong for most of them).
     */
    const val GAP = 0.0
    const val MAX = 7
    /** Head disc radius in design px. */
    const val HEAD_R = 7.0

    /** Meetings: one chance per slot; approach, circle, leave inside the slot. */
    const val SLOT_S = 75.0
    const val MEET_AT_S = 20.0
    const val APPROACH_S = 7.0
    const val HOLD_S = 10.0
    const val LEAVE_S = 7.0
    const val ORBIT_R = 56.0
    const val ORBIT_PERIOD_S = 6.5
    /** Two travellers meet only if their paths are this close (wall widths) at the meeting's middle. */
    const val MEET_REACH = 0.6

    /** Picture [wall]'s left edge on the virtual strip, from its real left edge [x0] (wall widths). */
    fun virtualX0(x0: Double, wall: Int): Double = x0 + GAP * wall

    /** Length of the virtual strip: the pictures plus one gap after each (the last wraps to the first). */
    fun virtualTotal(total: Double, walls: Int): Double = total + GAP * maxOf(1, walls)

    /** Wall widths per travel second (rate 1, the `slow` speed: about 33 s across a wall). */
    const val BASE_SPEED = 0.03

    /** Travel clock rate per `speed` option (slow, calm, lively): ~33, ~15 and ~7 s across a wall. */
    val PACES = listOf(1.0, 2.2, 4.5)

    /** Wall widths per show second for a `speed` option (at a steady pace). */
    fun speedOf(option: String): Double = BASE_SPEED * when (option) { "slow" -> PACES[0]; "lively" -> PACES[2]; else -> PACES[1] }

    /** Racers: one chance per slot of this many seconds (`rare`, `often`); 0 = off. */
    fun racerSlotOf(option: String): Double = when (option) { "rare" -> 45.0; "often" -> 15.0; else -> 0.0 }

    /** A racer's trail, in seconds of its own travel. */
    const val RACER_TRAIL_S = 0.3

    /** Racers cross a wall in about a second (wall widths per second; each one varies ±8 %). */
    const val RACER_SPEED = 1.0

    /** Racers per pack: 1 to this many. */
    const val RACER_PACK = 3

    fun countOf(option: String): Int = when (option) { "few" -> 3; "many" -> MAX; else -> 5 }

    /** Trail length in seconds of travel for a `trail` option. */
    fun trailOf(option: String): Double = if (option == "long") 3.2 else 1.6

    /** [u] moved by whole strip lengths [len] to lie nearest [near]. */
    fun wrap(u: Double, near: Double, len: Double): Double = u - len * round((u - near) / len)

    class Pos(val u: Double, val y: Double)

    private class Path(
        val dir: Double, val v: Double, val u0: Double,
        val bx: Double, val wx: Double, val px: Double,
        val yBase: Double, val ay1: Double, val wy1: Double, val py1: Double,
        val ay2: Double, val wy2: Double, val py2: Double,
    )

    /** Two travellers circling each other ([a] < [b]); [shiftB] aligns b's unwrapped path with a's. */
    class Meeting(val a: Int, val b: Int, val start: Double, val shiftB: Double, val lo: Double, val hi: Double) {
        val end get() = start + APPROACH_S + HOLD_S + LEAVE_S
    }

    /**
     * A racer: from the middle of a gap (a picture edge when there are no gaps) once around the
     * whole strip in [dur] s, starting at [start] (show s). It streaks out of that edge and fades
     * into it at the end. [id] tells the
     * racers apart (pack slot x [RACER_PACK] + place in the pack).
     */
    class Racer(val id: Long, val start: Double, val dur: Double, val u0: Double, val dir: Double, val y0: Double, val arc: Double) {
        val end get() = start + dur
    }

    /**
     * The travellers of one scene run. [total] / [walls] describe the room's strip (equal slices
     * are assumed for where meetings happen). [tau] maps show seconds to travel seconds (the room's
     * travel clock; identity = the `slow` speed forever); [racerSlot] 0 = no racers.
     */
    class Field(
        val seed: Long, val total: Double, val walls: Int, val count: Int,
        val meet: Boolean, val racerSlot: Double = 0.0,
        val tau: (Double) -> Double = { it },
    ) {
        val n = count.coerceIn(0, MAX)
        val len = virtualTotal(total, walls)
        /** One picture's width (equal slices). */
        private val slice = total / maxOf(1, walls)
        private val paths = Array(MAX) { path(it) }
        private val meetings = HashMap<Long, Meeting?>()

        private fun path(i: Int): Path {
            fun r(k: Int) = rnd(seed, i, k)
            val dir = if (r(0) < 0.5) -1.0 else 1.0
            return Path(
                dir = dir, v = BASE_SPEED * (0.8 + 0.4 * r(1)), u0 = r(2) * len,
                bx = 0.04, wx = 2 * PI / (70 + 50 * r(3)), px = 2 * PI * r(4),
                yBase = WALL_H / 2 + (r(5) - 0.5) * 140,
                ay1 = 90 + 80 * r(6), wy1 = 2 * PI / (40 + 40 * r(7)), py1 = 2 * PI * r(8),
                ay2 = 25 + 35 * r(9), wy2 = 2 * PI / (11 + 8 * r(10)), py2 = 2 * PI * r(11),
            )
        }

        /** Traveller [i]'s own path at [t] (no meeting), unwrapped. */
        fun path(i: Int, t: Double): Pos {
            val p = paths[i]
            val u = p.u0 + p.dir * (p.v * tau(t) + p.bx * sin(p.wx * t + p.px))
            val y = p.yBase + p.ay1 * sin(p.wy1 * t + p.py1) + p.ay2 * sin(p.wy2 * t + p.py2)
            return Pos(u, y.coerceIn(SAFE + HEAD_R * 2, WALL_H - SAFE - HEAD_R * 2))
        }

        /** The meeting of slot [k], if any (cached: it is asked for every trail sample). */
        fun meeting(k: Long): Meeting? = meetings.getOrPut(k) { findMeeting(k) }.also {
            if (meetings.size > 8) meetings.keys.filter { abs(it - k) > 2 }.forEach { old -> meetings.remove(old) }
        }

        private fun findMeeting(k: Long): Meeting? {
            if (!meet || n < 2) return null
            if (rnd(seed, 1000 + (k % 100_000).toInt(), 7) < 0.3) return null // some slots stay quiet
            val start = k * SLOT_S + MEET_AT_S
            val mid = start + APPROACH_S + HOLD_S / 2
            var best: Meeting? = null
            var bestD = MEET_REACH * slice
            for (a in 0 until n) for (b in a + 1 until n) {
                val pa = path(a, mid)
                val pb = path(b, mid)
                val ub = wrap(pb.u, pa.u, len)
                val d = abs(ub - pa.u)
                if (d >= bestD) continue
                // The circle stays inside the picture nearest the middle (never in a gap).
                val m = (pa.u + ub) / 2
                val c = pictureCentreNear(m)
                best = Meeting(a, b, start, ub - pb.u, c - 0.36 * slice, c + 0.36 * slice)
                bestD = d
            }
            return best
        }

        /**
         * The pack of the slot holding [t] (show seconds): 1 to [RACER_PACK] racers out of the same
         * gap in the same direction, a little apart in time and height and not quite equally fast,
         * so they overtake. Empty when the slot stays quiet or racers are off.
         */
        fun racers(t: Double): List<Racer> {
            if (racerSlot <= 0) return emptyList()
            val k = floor(t / racerSlot).toLong()
            fun r(j: Int) = rnd(seed xor 0x5EED_0F_FA57L, (k % 1_000_000).toInt(), j)
            if (r(0) < 0.25) return emptyList() // some slots stay quiet
            val n = 1 + (r(1) * RACER_PACK).toInt().coerceAtMost(RACER_PACK - 1)
            val gap = (r(3) * maxOf(1, walls)).toInt().coerceIn(0, maxOf(1, walls) - 1)
            val u0 = gap * (slice + GAP) + slice + GAP / 2
            val dir = if (r(5) < 0.5) -1.0 else 1.0
            // Heights spread over the wall in bands, so a pack never runs on one line.
            val band = (WALL_H - 2 * SAFE - 180) / n
            val order = (0 until n).sortedBy { r(40 + it) }
            var lag = 0.0
            val pack = (0 until n).map { j ->
                if (j > 0) lag += 0.3 + 0.4 * r(10 + j)
                val dur = len / (RACER_SPEED * (0.92 + 0.16 * r(20 + j)))
                Triple(j, lag, dur)
            }
            val longest = pack.maxOf { it.second + it.third }
            val start = k * racerSlot + r(2) * maxOf(0.0, racerSlot - longest - RACER_TRAIL_S - 0.5)
            return pack.map { (j, lagJ, dur) ->
                val y0 = SAFE + 90 + band * (order[j] + 0.2 + 0.6 * r(30 + j))
                Racer(k * RACER_PACK + j, start + lagJ, dur, u0, dir, y0, (r(50 + j) - 0.5) * 120)
            }
        }

        /** Racer [r] at show time [t], clamped to its run (unwrapped): a gentle swoop on every wall. */
        fun racerAt(r: Racer, t: Double): Pos {
            val f = ((t - r.start) / r.dur).coerceIn(0.0, 1.0)
            val y = r.y0 + r.arc * sin(PI * f * maxOf(1, walls))
            return Pos(r.u0 + r.dir * len * f, y.coerceIn(SAFE + HEAD_R * 2, WALL_H - SAFE - HEAD_R * 2))
        }

        /** Unwrapped centre of the picture nearest [u] (equal slices). */
        fun pictureCentreNear(u: Double): Double {
            var best = 0.0
            var bestD = Double.MAX_VALUE
            for (w in 0 until maxOf(1, walls)) {
                val c = wrap(w * (slice + GAP) + slice / 2, u, len)
                val d = abs(c - u)
                if (d < bestD) { bestD = d; best = c }
            }
            return best
        }

        /** Traveller [i] at [t], meetings included, unwrapped and continuous in time. */
        fun at(i: Int, t: Double): Pos {
            val own = path(i, t)
            val k = floor(t / SLOT_S).toLong()
            val m = meeting(k) ?: return own
            if (i != m.a && i != m.b || t < m.start || t > m.end) return own
            val e = smooth((t - m.start) / APPROACH_S) * (1 - smooth((t - (m.end - LEAVE_S)) / LEAVE_S))
            if (e <= 0.0) return own
            val pa = path(m.a, t)
            val pb = path(m.b, t)
            val ubA = pb.u + m.shiftB
            val cu = ((pa.u + ubA) / 2).coerceIn(m.lo, m.hi)
            val cy = ((pa.y + pb.y) / 2).coerceIn(WALL_H * 0.3, WALL_H * 0.7)
            val th = 2 * PI * (t - m.start) / ORBIT_PERIOD_S + (if (i == m.b) PI else 0.0)
            val ou = cu + ORBIT_R / WALL_W * cos(th)
            val oy = cy + ORBIT_R * sin(th)
            val shift = if (i == m.b) m.shiftB else 0.0
            // Blend in a's frame, then back to this traveller's own unwrapped frame.
            return Pos(own.u + (ou - shift - own.u) * e, own.y + (oy - own.y) * e)
        }
    }

    private fun smooth(x: Double): Double { val c = x.coerceIn(0.0, 1.0); return c * c * (3 - 2 * c) }

    /** Deterministic [0, 1) from (seed, traveller, key): splitmix64. */
    fun rnd(seed: Long, i: Int, k: Int): Double {
        var z = seed + 0x9E3779B97F4A7C15uL.toLong() * (i * 131L + k + 1)
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        return (z ushr 11).toDouble() / (1L shl 53).toDouble()
    }
}
