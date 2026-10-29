package io.github.bogdanr.polyorama.core.scene.varmints

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * One creature on the wall at one instant, in world px (the strip of walls side by side, one
 * [Varmints.WALL_W] per wall). Every wall computes the same list and draws its own slice, so a
 * creature leaves one wall and enters the next with no message (the Ghosts pattern).
 *
 * [lamp] is the distance to the imaginary lamp: 0 = against the wall. Nothing comes closer since
 * the "close to the lamp" giants were dropped (owner, 2026-10-29: "they don't look like anything").
 */
class Appearance(
    val sp: Species,
    val x: Double,
    val y: Double,
    /** px per creature unit. */
    val size: Double,
    /** +1 faces right, -1 faces left. */
    val flip: Double,
    /** Body rotation in radians (y up). */
    val rot: Double,
    /** Creature units travelled: drives the gait, so feet stay planted. */
    val dist: Double,
    val alpha: Double,
    val lamp: Double,
    /** Silk paid out above the body, creature units (0 = not on a thread). */
    val thread: Double = 0.0,
    /**
     * Direction of travel in radians (y up, 0 = right). A sprite seen from above or from the front
     * turns to it; a profile sprite only mirrors by [flip]. Eases to pi/2 (head up) while a flyer rests.
     */
    val heading: Double = if (flip >= 0.0) 0.0 else PI,
    /** Current speed as a fraction of cruise: 0 = stopped (sniffing, resting), 1 = full dash. */
    val move: Double = 1.0,
    /** Seconds since it stopped (0 while moving): drives the sniff, the landing, the rest. */
    val stillS: Double = 0.0,
    /** Per-creature phase in radians, so two rats never twitch in step. */
    val phase: Double = 0.0,
    /** The same animal has the same key on every wall and every frame (event kind, slot, member). */
    val key: Long = 0L,
    /** A flyer settled on the wall (0 = in the air, 1 = landed); a wasp's wing haze goes with it. */
    val landed: Double = 0.0,
)

/**
 * The ambient schedule: single appearances and swarms, all pure functions of (seed, time)
 * through [Events] — no state, no messages.
 *
 * Nothing here reacts to people: the Kinect interaction is a local perturbation added by the
 * renderer on the wall that has the camera (plan Phase 4).
 */
object VarmintsSchedule {
    const val KIND_SINGLE = 1
    const val KIND_SWARM = 2

    /** Mean seconds between two single appearances (plan: rare 90, occasional 40, busy 12). */
    fun everyS(density: String): Double = when (density) {
        "rare" -> 90.0
        "busy" -> 12.0
        else -> 40.0
    }

    /** Mean seconds between two swarm events. */
    fun swarmEveryS(density: String): Double = when (density) {
        "rare" -> 1200.0
        "busy" -> 180.0
        else -> 480.0
    }

    /**
     * Everything on the wall at [tS]. [allowed] is already filtered by creep/spiders; [sizeMul]
     * is the scene's `size` setting (life 1.0, large 1.4, giant 2.0).
     */
    fun appearances(
        seed: Long,
        tS: Double,
        worldW: Double,
        density: String,
        allowed: List<Species>,
        sizeMul: Double,
    ): List<Appearance> {
        if (allowed.isEmpty()) return emptyList()
        val out = ArrayList<Appearance>(8)
        single(seed, tS, worldW, everyS(density), allowed, sizeMul, out)
        swarm(seed, tS, worldW, swarmEveryS(density), allowed, sizeMul, out)
        return out
    }

    /** Fade in and out over [FADE_S] at both ends of a [dur] second appearance. */
    private fun fade(u: Double, dur: Double): Double {
        val s = minOf(u * dur, (1.0 - u) * dur) / FADE_S
        return s.coerceIn(0.0, 1.0)
    }

    /**
     * An x for something that stays put (a spider on its thread): [r] picks a wall
     * and a spot on it at least [clear] px from its edges, or the wall's centre if it is too wide.
     */
    private fun onOneWall(worldW: Double, clear: Double, r: Double): Double {
        val walls = maxOf(1, floor(worldW / Varmints.WALL_W + 1e-6).toInt())
        val u = r * walls
        val k = minOf(walls - 1, u.toInt())
        val room = Varmints.WALL_W - 2.0 * clear
        val x = if (room <= 0.0) 0.5 * Varmints.WALL_W else clear + room * (u - k)
        return k * Varmints.WALL_W + x
    }

    private fun key(kind: Int, slot: Long, member: Int): Long =
        (kind.toLong() shl 56) or ((slot and 0xFFFFFFFFFFL) shl 8) or member.toLong()

    private fun pick(list: List<Species>, r: Double): Species =
        list[(r * list.size).toInt().coerceIn(0, list.size - 1)]

    /**
     * A lone walker, weighted by how long it stays: a slug creeps so slowly that each one holds the
     * wall for its whole route, and drawn as often as the rest it was on screen most of the hour.
     */
    private fun pickSingle(list: List<Species>, r: Double): Species {
        val total = list.sumOf { weight(it) }
        var left = r * total
        for (sp in list) {
            left -= weight(sp)
            if (left < 0.0) return sp
        }
        return list.last()
    }

    private fun weight(it: Species): Double = if (it.plan == Plan.SLIDER) SLIDER_WEIGHT else 1.0

    private fun single(
        seed: Long, tS: Double, worldW: Double, every: Double,
        allowed: List<Species>, sizeMul: Double, out: MutableList<Appearance>,
    ) {
        val k = floor(tS / every).toLong()
        // A stop-and-go route takes as long as it takes, so look back far enough for the slowest.
        val back = ceil(MAX_ROUTE_S / every).toLong() + 1
        for (slot in k - back..k) {
            val e = Events.inSlot(seed, KIND_SINGLE, every, slot)
            val t = tS - e.startS
            if (t < 0.0 || t >= MAX_ROUTE_S) continue
            val sp = pickSingle(allowed, e.r1)
            val size = sp.sizePx * Varmints.SIZE_SCALE * sizeMul
            val span = worldW + 2 * Varmints.MARGIN
            val dir = if (Rnd.unit(seed, slot, 11L) < 0.5) -1.0 else 1.0
            val x0 = if (dir > 0) -Varmints.MARGIN else worldW + Varmints.MARGIN
            val phase = Rnd.unit(seed, slot, 16L) * 2.0 * PI
            val travel = if (dir > 0) 0.0 else PI
            if (sp.habitat == Habitat.THREAD ||
                (sp.habitat == Habitat.WALL && sp.plan == Plan.OCTOPOD && Rnd.unit(seed, slot, 15L) < 0.34)
            ) {
                // One octopod in three does not crawl: it lowers itself from the top edge on a
                // thread, which is the scene's quietest and most unsettling entrance. The legs
                // dangle, they do not walk.
                val dur = 6.0 + 14.0 * e.r2
                if (t >= dur) continue
                val u = t / dur
                val x = onOneWall(worldW, 0.5 * size + EDGE_PX, Rnd.unit(seed, slot, 14L))
                val bottom = if (sp.habitat == Habitat.THREAD) 0.70 else 0.55
                val y = Behaviour.threadY(u, 40.0, Varmints.WALL_H * bottom)
                val rot = if (sp.habitat == Habitat.THREAD) 0.0 else 0.05 * sin(tS * 0.8)
                out += Appearance(sp, x, y, size, dir, rot, 0.0, fade(u, dur), 0.0, y / size,
                    heading = PI / 2, move = 0.0, stillS = t, phase = phase, key = key(KIND_SINGLE, slot, 0))
                continue
            }
            val cruise = sp.speed * size * when (sp.habitat) {
                Habitat.FLOOR -> 1.7
                Habitat.AIR -> 1.6
                else -> 1.5
            }
            val wasp = sp.plan == Plan.FLY
            // Never stop where a picture's edge cuts the body: half its length, plus the moth's zigzag
            // (and a wasp's hovering darts).
            val clear = 0.5 * size + EDGE_PX + (if (sp.habitat == Habitat.AIR) AIR_ZIGZAG_PX else 0.0) +
                (if (wasp) HOVER_PX else 0.0)
            // Route distance d is x - x0 in the direction of travel, i.e. (mirrored) x = d - MARGIN.
            val stopAt = { d: Double ->
                Motion.inside(d - Varmints.MARGIN, clear, Varmints.WALL_W, worldW)?.plus(Varmints.MARGIN) ?: span
            }
            val p = when {
                // A hornet darts a short way fast, hangs in the air inspecting, darts on; now and
                // then it lands (owner, 2026-10-29: the moth's lazy loops looked wrong on a hornet).
                wasp -> Motion.stopAndGo(seed, slot, 100L, t, span, cruise * 1.3,
                    WASP_DART_M, WASP_HOVER_S, 0.3, 0.10, stopAt)
                else -> when (sp.habitat) {
                // A rat bolts along the skirting, stops dead, sniffs, bolts again.
                Habitat.FLOOR -> Motion.stopAndGo(seed, slot, 100L, t, span, cruise,
                    FLOOR_DASH_M, FLOOR_PAUSE_S, 0.35, 0.15, stopAt)
                // A moth flies a long erratic leg, lands on the wall a while, takes off again.
                Habitat.AIR -> Motion.stopAndGo(seed, slot, 100L, t, span, cruise,
                    AIR_FLIGHT_M, AIR_REST_S, 0.5, 0.30, stopAt)
                // Wall crawlers dart in short bursts.
                else -> Motion.stopAndGo(seed, slot, 100L, t, span, cruise,
                    WALL_DASH_M, WALL_PAUSE_S, 0.3, 0.12, stopAt)
                }
            }
            if (t >= p.endS) continue
            val d = p.dist
            var x: Double
            var y: Double
            var heading = travel
            var landed = 0.0
            when (sp.habitat) {
                Habitat.FLOOR -> {
                    x = x0 + dir * d
                    y = Varmints.FLOOR_Y
                }
                Habitat.AIR -> {
                    val base = Varmints.WALL_H * (0.28 + 0.30 * Rnd.unit(seed, slot, 13L))
                    val amp = Varmints.WALL_H * if (wasp) 0.07 else 0.16
                    x = x0 + dir * d + Motion.flightX(seed, slot, d, AIR_ZIGZAG_PX)
                    y = Motion.flightY(seed, slot, d, tS, p.move, base, amp)
                    val ahead = Motion.heading(x, Motion.flightY(seed, slot, d, tS, 0.0, base, amp),
                        x0 + dir * (d + 4.0) + Motion.flightX(seed, slot, d + 4.0, AIR_ZIGZAG_PX),
                        Motion.flightY(seed, slot, d + 4.0, tS, 0.0, base, amp), travel)
                    if (wasp) {
                        // Only a long stop is a landing: it settles, then lifts off before it goes.
                        if (p.move == 0.0 && p.pauseS > WASP_LAND_S)
                            landed = Motion.settle(p.stillS - 0.3, 0.4) * (1.0 - Motion.settle(p.stillS - (p.pauseS - 0.8), 0.4))
                        val dart = Motion.hover(seed, slot, t, 0.55)
                        x += HOVER_PX * (1.0 - landed) * dart[0]
                        y += 0.6 * HOVER_PX * (1.0 - landed) * dart[1]
                        // Hovering it looks about; flying, nose first; landed, head up.
                        val look = travel + 0.7 * sin(0.8 * t + phase)
                        heading = if (p.move > 0.0) Motion.turn(look, ahead, min(1.0, 2.0 * p.move))
                            else Motion.turn(look, PI / 2, landed)
                    } else {
                        // Flying: nose along the path. Landed: settles head up, like a moth on a wall.
                        val k = if (p.move > 0.0) min(1.0, 2.0 * p.move) else 1.0 - Motion.settle(p.stillS, 0.6)
                        heading = Motion.turn(PI / 2, ahead, k)
                    }
                }
                else -> {
                    val base = Varmints.WALL_H * (0.20 + 0.55 * Rnd.unit(seed, slot, 12L))
                    x = x0 + dir * d
                    y = Motion.flightY(seed, slot, d, tS, 0.0, base, 60.0)
                    heading = Motion.heading(x, y, x0 + dir * (d + 4.0),
                        Motion.flightY(seed, slot, d + 4.0, tS, 0.0, base, 60.0), travel)
                }
            }
            // A very slow creature (a slug) would outlast the look-back: it fades out on the way.
            val dur = min(p.endS, MAX_ROUTE_S)
            out += Appearance(sp, x, y, size, dir, 0.0, d / size, fade(t / dur, dur), 0.0,
                heading = heading, move = p.move, stillS = p.stillS, phase = phase, key = key(KIND_SINGLE, slot, 0),
                landed = landed)
        }
    }

    private fun swarm(
        seed: Long, tS: Double, worldW: Double, every: Double,
        allowed: List<Species>, sizeMul: Double, out: MutableList<Appearance>,
    ) {
        val k = floor(tS / every).toLong()
        for (slot in k - 1..k) {
            val e = Events.inSlot(seed, KIND_SWARM, every, slot)
            val dur = 16.0
            if (tS < e.startS || tS >= e.startS + dur) continue
            // A swarm is one species: the ones that really do move in groups.
            val pool = allowed.filter {
                it.habitat == Habitat.AIR || it.id == "cockroach" || it.id == "pigeon" || it.id == "crow"
            }
            if (pool.isEmpty()) continue
            val sp = pick(pool, e.r1)
            val n = 5 + (e.r2 * 8).toInt()
            val dir = if (Rnd.unit(seed, slot, 21L) < 0.5) -1.0 else 1.0
            val span = worldW + 2 * Varmints.MARGIN
            val x0 = if (dir > 0) -Varmints.MARGIN else worldW + Varmints.MARGIN
            for (i in 0 until n) {
                val lag = Rnd.unit(seed, slot, 30L + i) * 3.5
                val u = (tS - e.startS - lag) / (dur - 3.5)
                if (u < 0.0 || u > 1.0) continue
                val d = u * span
                val base = Varmints.WALL_H * (0.22 + 0.45 * Rnd.unit(seed, slot, 50L + i))
                val key = slot * 64 + i
                val travel = if (dir > 0) 0.0 else PI
                val x: Double
                val y: Double
                var heading = travel
                if (sp.habitat == Habitat.AIR) {
                    // Each flyer of the swarm flutters on its own erratic path.
                    x = x0 + dir * d + Motion.flightX(seed, key, d, 60.0)
                    y = Motion.flightY(seed, key, d, tS, 1.0, base, 50.0)
                    heading = Motion.heading(x, Motion.flightY(seed, key, d, tS, 0.0, base, 50.0),
                        x0 + dir * (d + 4.0) + Motion.flightX(seed, key, d + 4.0, 60.0),
                        Motion.flightY(seed, key, d + 4.0, tS, 0.0, base, 50.0), travel)
                } else {
                    x = x0 + dir * d
                    y = base + 20.0 * sin(tS * 1.3 + i.toDouble())
                }
                val size = sp.sizePx * Varmints.SIZE_SCALE * sizeMul * (0.8 + 0.4 * Rnd.unit(seed, slot, 70L + i))
                out += Appearance(sp, x, y, size, dir, 0.0, d / size, fade(u, dur - 3.5), 0.0,
                    heading = heading, phase = Rnd.unit(seed, slot, 90L + i) * 2.0 * PI,
                    key = key(KIND_SWARM, slot, i))
            }
        }
    }

    private const val FADE_S = 0.8

    /** A hornet's darts (m) and hovers (s, short and long); a hover longer than [WASP_LAND_S] lands. */
    private val WASP_DART_M = doubleArrayOf(0.20, 0.90)
    private val WASP_HOVER_S = doubleArrayOf(0.9, 4.5)
    private const val WASP_LAND_S = 2.4

    /** How far a hovering wasp darts from its spot, px. */
    private const val HOVER_PX = 14.0

    /** How often a slug is drawn as a lone walker, against 1 for everything else. */
    private const val SLIDER_WEIGHT = 0.2

    /** No route lasts longer than this (a moth crossing three 2.7 m walls with its rests: up to ~75 s). */
    const val MAX_ROUTE_S = 120.0

    /** Extra room between a still body and a picture's edge (head lift, tail sway, the bob). */
    private const val EDGE_PX = 24.0

    /** How far a flying moth zigzags either side of its route. */
    private const val AIR_ZIGZAG_PX = 90.0

    /** Dash length (min, max) in metres and pause (short, long) in seconds, per habitat. */
    private val FLOOR_DASH_M = doubleArrayOf(0.25, 0.90)
    private val FLOOR_PAUSE_S = doubleArrayOf(0.35, 1.8)
    private val AIR_FLIGHT_M = doubleArrayOf(1.2, 3.5)
    private val AIR_REST_S = doubleArrayOf(2.5, 7.0)
    private val WALL_DASH_M = doubleArrayOf(0.15, 0.60)
    private val WALL_PAUSE_S = doubleArrayOf(0.4, 2.0)
}
