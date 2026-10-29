package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Halloween H1 "Cimitir" (art plan v3) as pure functions of (seed, world x, time), like [Ghosts]:
 * every wall computes the same cemetery and draws its slice, so hills, graves, the lantern and
 * the crows continue from wall to wall with no message. World px as in [Ghosts] (wall w shows
 * x in [w * WALL_W, (w + 1) * WALL_W)), y down.
 *
 * Dark and crisp: the ground and the graves are black silhouettes; only their moonlit (cold) and
 * lantern-lit (warm) edges, the moon, a few stars and the low ground fog carry light.
 */
object Cemetery {
    const val W = Ghosts.WALL_W
    const val H = Ghosts.WALL_H

    enum class Kind { HEADSTONE, CROSS, OBELISK, TREE }

    /**
     * One grave or dead tree: base centre ([x], [y]) in world px, [height] px, [tilt] radians (a
     * crooked cross), [depth] 0 = far (on the hill crest) .. 1 = near (bottom of the wall),
     * [variant] 0..1 picks the details (tree branches).
     */
    data class Grave(val x: Double, val y: Double, val height: Double, val tilt: Double, val depth: Double,
                     val kind: Kind, val variant: Double)

    /** [x], [y] world px, [depth] as for graves, [light] 0..1 (slow, small flicker). */
    data class Lantern(val x: Double, val y: Double, val depth: Double, val light: Double)

    /** One crow: centre, px per crow unit, flap phase, direction (+1 = flying right). */
    data class Crow(val x: Double, val y: Double, val size: Double, val flap: Double, val dir: Double)

    /** Grave slots per wall; the "graves" setting shows a stable share of them. */
    const val SLOTS_PER_WALL = 14
    /** Share of the slots shown for few / normal / many. */
    val DENSITY = doubleArrayOf(0.35, 0.6, 1.0)
    const val TREES_PER_WALL = 2
    const val KIND_CROWS = 2
    /** Mean seconds between two flocks for off / rare / often ([Events.active] needs > [CROWS_S] / 0.3). */
    val CROWS_EVERY_S = doubleArrayOf(0.0, 150.0, 60.0)
    const val CROWS_S = 16.0
    /** Lantern walking speed, px/s (a slow round trip of the room: ~6 min on three walls). */
    const val LANTERN_SPEED = 20.0
    /**
     * Graves nearer than this stand in front of the fog bank (drawn after it, every frame, so
     * they show as silhouettes against it); the farther ones sink into it.
     */
    const val NEAR = 0.55

    private fun u(seed: Long, a: Long, b: Long) = Rnd.unit(seed, a, b)

    // --- Cimitir v3 (plan 2026-10-29-polyorama-cemetery-v3) ---------------------------------------

    /**
     * The passing ghosts look like Fantome's (cute or scary). Each unit remembers its own Fantome
     * settings, so the unit that starts the Cimitir decides once and sets this bit in the shared
     * seed ([withStyle]); every wall then draws the same ghosts. Random seeds use the low 32 bits.
     */
    const val SCARY_BIT = 1L shl 40

    fun withStyle(seed: Long, scary: Boolean): Long = if (scary) seed or SCARY_BIT else seed and SCARY_BIT.inv()
    fun scary(seed: Long): Boolean = seed and SCARY_BIT != 0L
    /** The seed the cemetery is laid out from: the style bit never moves a grave. */
    fun layout(seed: Long): Long = seed and SCARY_BIT.inv()

    const val KIND_GHOST = 6
    const val KIND_SKELETON = 7
    /** Mean seconds between two ghosts crossing one wall for haunting off / rare / often. */
    val GHOST_EVERY_S = doubleArrayOf(0.0, 110.0, 45.0)
    /** A ghost takes this long to cross its wall (margins included). */
    const val GHOST_S = 13.0
    /** px per ghost unit: Fantome's ghosts at about half their size (owner: "smaller"). */
    const val GHOST_SIZE = 62.0
    /**
     * Mean seconds between two skeletons rising on one wall for haunting off / rare / often; a
     * long room stretches it so a skeleton always has time to walk out ([skeletonEvery]).
     */
    val SKELETON_EVERY_S = doubleArrayOf(0.0, 220.0, 100.0)
    /**
     * Out of the ground: [STIR_S] of earth stirring, then the emerge strip (a hand punches up and
     * claws, both hands slam on the grass, it hauls itself out like out of a pit, a knee over,
     * stands, settles into the walk's hunch and stares at the room), which ends on the walk's pose.
     */
    const val STIR_S = 0.5
    /** The first hand's search in the air, before it slams down and the climb starts (emerge strip). */
    const val HAND_S = 1.72
    const val RISE_S = STIR_S + 6.6
    const val LOOK_S = 0.0
    /** The broken earth where one came out stays this long into its walk, settling. */
    const val HOLE_S = 12.0
    /** Depth kept between a skeleton and any stone on its route (no stone at its own depth). */
    const val ROUTE_GAP = 0.05
    /** Walking speed, in skeleton heights per second (a slow shamble). */
    const val SKELETON_SPEED = 0.36
    /**
     * One walk cycle (two steps) covers this many skeleton heights: the walk strip's planted foot
     * drifts back 9.8 px a frame, 20 frames, on a 272 px figure, so moving this far keeps it planted.
     */
    const val SKELETON_STRIDE = 0.72
    /** Smallest skeleton (the nearest graves are deeper than [NEAR]). */
    private const val SKELETON_MIN_H = 120.0 + 150.0 * NEAR

    fun walls(worldW: Double): Int = ceil(worldW / W - 1e-9).toInt().coerceAtLeast(1)

    /**
     * Longest a skeleton can take in a room [worldW] wide: up, a beat, and the walk from the middle
     * to the nearer end of the room, past it. Skeletons never fade (owner, 2026-10-29): they walk
     * off the picture, crossing walls on the way, so the event lasts until the last one is out.
     */
    fun skeletonS(worldW: Double): Double = RISE_S + LOOK_S + 0.6 + (worldW / 2 + SKELETON_MIN_H) / (SKELETON_MIN_H * SKELETON_SPEED)

    /** [SKELETON_EVERY_S] for [haunting], stretched so one event ends before the next can start ([Events.active]). */
    fun skeletonEvery(haunting: Int, worldW: Double): Double {
        val base = SKELETON_EVERY_S.getOrElse(haunting) { 0.0 }
        return if (base <= 0) 0.0 else maxOf(base, skeletonS(worldW) / 0.29)
    }

    /**
     * Ghosts crossing the cemetery now: each wall has its own rare stream, and a ghost crosses its
     * wall edge to edge (so it shows on the neighbour for a moment as it comes and goes). Pose
     * fields as Fantome's ([GhostPose]); [GhostPose.size] is small, the depth below the near graves.
     */
    fun ghosts(seed: Long, haunting: Int, t: Double, worldW: Double): List<GhostPose> =
        ghostEvents(seed, haunting, t, worldW).map { it.pose }

    /** A crossing ghost: its event, which Fantome voice it wails with, and where it is. */
    data class GhostPass(val event: SceneEvent, val variant: Int, val pose: GhostPose)

    /** px/s of a crossing ghost (its wall plus both margins in [GHOST_S]). */
    private const val GHOST_MARGIN = 160.0
    const val GHOST_SPEED = (W + 2 * GHOST_MARGIN) / GHOST_S

    /**
     * The ghosts crossing now with their voices ([GhostSynth], in the style carried by the seed):
     * the mouth follows the voice, as Fantome's pass ghost does.
     */
    fun ghostEvents(seed: Long, haunting: Int, t: Double, worldW: Double): List<GhostPass> {
        val every = GHOST_EVERY_S.getOrElse(haunting) { 0.0 }
        if (every <= 0) return emptyList()
        val style = if (scary(seed)) GhostSynth.SCARY else GhostSynth.CUTE
        val ls = layout(seed)
        val out = ArrayList<GhostPass>(2)
        for (w in 0 until walls(worldW)) {
            val e = Events.active(ls, KIND_GHOST + 16 * w, every, GHOST_S, t) ?: continue
            val f = (t - e.startS) / GHOST_S
            val dir = if (e.r1 < 0.5) 1.0 else -1.0
            val x0 = w * W - GHOST_MARGIN
            val x = x0 + (if (dir > 0) f else 1 - f) * (W + 2 * GHOST_MARGIN)
            val near = Rnd.unit(ls, 7400L + w, e.slot)
            val variant = (Rnd.unit(ls, 7450L + w, e.slot) * GhostSynth.VARIANTS).toInt().coerceIn(0, GhostSynth.VARIANTS - 1)
            val size = GHOST_SIZE * (0.8 + 0.45 * near)
            val y = H * (0.42 + 0.12 * e.r2) + 22.0 * sin(t * 0.9 + 6.0 * e.r2) + 40.0 * sin(PI * f) * (e.r1 - 0.5)
            out += GhostPass(e, variant, GhostPose(
                x = x, y = y, size = size,
                alpha = 0.85 * min(smooth(f / 0.12), smooth((1 - f) / 0.12)),
                tilt = -dir * 0.16 + 0.05 * sin(t * 0.7),
                phase = t * 1.25 + 10.0 * e.r2,
                flip = dir,
                mouth = GhostSynth.mouth(style, variant, t - e.startS),
            ))
        }
        return out
    }

    /** Which strip a skeleton is drawn from now. */
    enum class Act { RISE, WALK }

    /**
     * A skeleton: feet at ([x], [footY]) world px, [height] px, facing [dir] (+1 right). It climbs
     * out of the ground at [groundY]: everything below that line is still underground (the
     * renderer clips it). [frame] is the progress through the strip of [act] (0..1, a walk cycle
     * repeats; < 0 while the earth only stirs), [rise] seconds since the event started (the earth
     * effects run on it), [alpha] is always 1: skeletons never fade.
     */
    data class Skeleton(
        val x: Double, val footY: Double, val groundY: Double, val height: Double, val depth: Double, val dir: Double,
        val act: Act, val frame: Double, val rise: Double, val alpha: Double,
        /** Where it came out of the ground (the hole stays there while it walks away). */
        val holeX: Double = x,
    )

    /**
     * Skeletons now: each wall has its own rare stream. One climbs out in front of a near grave
     * of its wall, stands a beat, then shambles to the nearer end of the room and out of the
     * picture, crossing walls on the way. It never fades: past the end of the room it is simply gone.
     *
     * While rising, [Skeleton.footY] is the ground: the emerge clip carries the climb itself (root
     * motion), and the renderer clips everything below [Skeleton.groundY].
     */
    fun skeletons(seed: Long, haunting: Int, t: Double, worldW: Double, graves: List<Grave>): List<Skeleton> {
        val every = skeletonEvery(haunting, worldW)
        if (every <= 0) return emptyList()
        val dur = skeletonS(worldW)
        val out = ArrayList<Skeleton>(2)
        for (w in 0 until walls(worldW)) {
            val e = Events.active(seed, KIND_SKELETON + 16 * w, every, dur, t) ?: continue
            val near = graves.filter { it.kind != Kind.TREE && it.depth >= NEAR && it.x > w * W + 140 && it.x < (w + 1) * W - 140 }
            val g = near.getOrNull((e.r2 * near.size).toInt().coerceAtMost(near.size - 1))
            // Just in front of its stone, a little to one side; no stone: a bare patch of ground.
            var depth = g?.let { min(1.0, it.depth + 0.06) } ?: (0.65 + 0.3 * e.r2)
            val x0 = (g?.x ?: (w * W + W * (0.2 + 0.6 * e.r1))) + (if (e.r1 < 0.5) -1 else 1) * 0.25 * (g?.height ?: 0.0)
            // To the nearer end of the room.
            val dir = if (x0 < worldW / 2) -1.0 else 1.0
            // A stone on its way at nearly its depth would look walked through: step in front of it.
            val route = graves.filter { it.kind != Kind.TREE && (it.x - x0) * dir > -0.3 * (120.0 + 150.0 * depth) }.sortedBy { it.depth }
            for (r in route) if (r.depth > depth - ROUTE_GAP && r.depth <= depth + ROUTE_GAP) depth = min(1.0 + ROUTE_GAP, r.depth + ROUTE_GAP)
            val ground = groundY(seed, x0, depth)
            val height = 120.0 + 150.0 * depth
            val dt = t - e.startS
            val sk = if (dt < RISE_S + LOOK_S) {
                val p = ((dt - STIR_S) / (RISE_S - STIR_S)).coerceAtMost(1.0)
                Skeleton(x0, ground, ground, height, depth, dir, Act.RISE, p, dt, 1.0)
            } else {
                val walkS = dt - RISE_S - LOOK_S
                // Starts slowly, like getting its legs back.
                val dist = height * SKELETON_SPEED * (walkS - 0.6 * (1 - kotlin.math.exp(-walkS / 0.6)))
                Skeleton(x0 + dir * dist, ground, ground, height, depth, dir, Act.WALK, dist / (height * SKELETON_STRIDE), dt, 1.0, holeX = x0)
            }
            // Out of the room: gone (it walked off the picture, nothing fades).
            if (sk.x + 0.5 * height < 0 || sk.x - 0.5 * height > worldW) continue
            out += sk
        }
        return out
    }

    /** The hill crest (y px, down) at world [x]: continuous over every wall. */
    fun crest(seed: Long, x: Double): Double {
        val (p1, p2) = crestPhases(seed)
        return H * (0.58 + 0.028 * sin(x * 0.0019 + p1) + 0.012 * sin(x * 0.0053 + p2))
    }

    /** The crest's two phases (the sky shader draws the same curve). */
    fun crestPhases(seed: Long): Pair<Double, Double> = 2 * PI * u(seed, 7001, 0) to 2 * PI * u(seed, 7001, 1)

    /** Graves on the ground at [depth] 0..1, between the crest and the bottom of the wall. */
    fun groundY(seed: Long, x: Double, depth: Double): Double {
        val c = crest(seed, x)
        return c + 6.0 + depth * (H * 0.97 - c - 6.0)
    }

    /**
     * Every grave and tree of the room with [graves] = 0..2 (few/normal/many), far first.
     * Stable: slot k is shown if its own rank is under the density, so raising the setting adds
     * graves and never moves the ones already standing.
     */
    fun graves(seed: Long, graves: Int, worldW: Double): List<Grave> {
        val out = ArrayList<Grave>()
        val walls = ceil(worldW / W - 1e-9).toInt().coerceAtLeast(1)
        val nTrees = walls * TREES_PER_WALL
        for (k in 0 until nTrees) {
            val s = 8000L + k
            if (u(seed, s, 0) > 0.8) continue
            val x = (k + 0.5 + 0.5 * (u(seed, s, 1) - 0.5)) * worldW / nTrees
            val depth = 0.04 * u(seed, s, 2)
            out += Grave(x, groundY(seed, x, depth), 300.0 + 130.0 * u(seed, s, 3), 0.06 * (u(seed, s, 4) - 0.5),
                depth, Kind.TREE, u(seed, s, 5))
        }
        val density = DENSITY[graves.coerceIn(0, DENSITY.size - 1)]
        val nSlots = walls * SLOTS_PER_WALL
        for (k in 0 until nSlots) {
            val s = 9000L + k
            if (u(seed, s, 0) >= density) continue
            val x = (k + 0.1 + 0.8 * u(seed, s, 1)) * worldW / nSlots
            val depth = 0.08 + 0.92 * u(seed, s, 2)
            val r = u(seed, s, 3)
            val kind = when {
                r < 0.45 -> Kind.HEADSTONE
                r < 0.85 -> Kind.CROSS
                else -> Kind.OBELISK
            }
            // Crosses lean the most (old, sunk into the ground).
            val lean = if (kind == Kind.CROSS) 0.30 else 0.12
            out += Grave(x, groundY(seed, x, depth), (55.0 + 95.0 * depth) * (0.85 + 0.3 * u(seed, s, 4)),
                lean * (u(seed, s, 5) - 0.5), depth, kind, u(seed, s, 6))
        }
        return out.sortedBy { it.depth }
    }

    /** The moon: centre (world px) and radius, above the middle of the room. */
    fun moon(worldW: Double): Triple<Double, Double, Double> = Triple(worldW / 2 + 0.16 * W, H * 0.20, 40.0)

    /**
     * The wandering lantern: walks the room end to end and back (slower at the turns), weaving
     * between the rows of graves, held a little above the ground.
     */
    fun lantern(seed: Long, t: Double, worldW: Double): Lantern {
        val m = 0.25 * W
        val span = worldW - 2 * m
        val period = 2 * span / LANTERN_SPEED
        val ph = 2 * PI * (t / period + u(seed, 7100, 0))
        val x = m + span * (0.5 - 0.5 * cos(ph)) + 40.0 * sin(t * 0.13 + 2 * PI * u(seed, 7100, 1))
        val depth = 0.45 + 0.30 * sin(t * 0.043 + 2 * PI * u(seed, 7100, 2))
        val y = groundY(seed, x, depth) - (28.0 + 30.0 * depth) + 4.0 * sin(t * 1.7)
        val flicker = 0.90 + 0.06 * sin(t * 2.3) + 0.04 * sin(t * 0.9 + 1.0) // < 3 Hz, small
        return Lantern(x, y, depth, flicker * (0.5 + 0.5 * depth))
    }

    /** A flock crossing the whole room (rare event), or nothing. */
    fun crows(seed: Long, crows: Int, t: Double, worldW: Double): List<Crow> {
        val every = CROWS_EVERY_S.getOrElse(crows) { 0.0 }
        val e = Events.active(seed, KIND_CROWS, every, CROWS_S, t) ?: return emptyList()
        val f = (t - e.startS) / CROWS_S
        val dir = if (e.r1 < 0.5) 1.0 else -1.0
        val m = 0.4 * W
        val lead = if (dir > 0) -m + f * (worldW + 2 * m) else worldW + m - f * (worldW + 2 * m)
        val n = 3 + floor(e.r2 * 3).toInt()
        return (0 until n).map { i ->
            val s = 7200L + e.slot * 8 + i
            val back = i * (55.0 + 40.0 * u(seed, s, 0))
            Crow(
                x = lead - dir * back,
                y = H * (0.12 + 0.20 * e.r2) + 45.0 * (u(seed, s, 1) - 0.5) + 14.0 * sin(t * 0.8 + i),
                size = 16.0 + 7.0 * u(seed, s, 2),
                flap = t * (5.5 + 1.5 * u(seed, s, 3)) + 2 * PI * u(seed, s, 4),
                dir = dir,
            )
        }
    }

    /** Stars: (x, y, brightness) for one wall's sky, above the hill and clear of the moon. */
    fun stars(seed: Long, wall: Int, worldW: Double, n: Int = 70): List<Triple<Double, Double, Double>> {
        val (mx, my, mr) = moon(worldW)
        val out = ArrayList<Triple<Double, Double, Double>>(n)
        var k = 0L
        while (out.size < n && k < 4L * n) {
            val s = 7300L + wall * 1000L + k++
            val x = wall * W + W * u(seed, s, 0)
            val y = H * 0.48 * u(seed, s, 1) * u(seed, s, 1) + 6.0 // denser high up
            val dx = x - mx
            val dy = y - my
            if (dx * dx + dy * dy < (mr * 3.5) * (mr * 3.5)) continue
            out += Triple(x, y, 0.25 + 0.55 * u(seed, s, 2) * u(seed, s, 2))
        }
        return out
    }

    /** Fog drift speed factor for calm / breeze / gusty: the fog rolls faster in more wind. */
    val FOG_DRIFT = doubleArrayOf(0.55, 1.0, 1.6)

    /** Fog: max alpha and the top of the layer (y px) for off / low / dense. */
    fun fog(level: Int): Pair<Double, Double> = when (level) {
        1 -> 0.20 to H * 0.76
        2 -> 0.34 to H * 0.62
        else -> 0.0 to H
    }

    // --- Wind (plan cimitir-trees-sound v2, W1): one wind for the trees, the fog and the sound.
    // The model lives in [Wind] since plan flora-jungle-night v1 (shared with Flora); unchanged.

    const val KIND_GUST = Wind.KIND_GUST
    val GUST_EVERY_S get() = Wind.GUST_EVERY_S
    const val GUST_S = Wind.GUST_S
    const val GUST_SPEED = Wind.GUST_SPEED
    val BREEZE get() = Wind.BREEZE
    const val BREEZE_SPEED = Wind.BREEZE_SPEED

    fun windDir(seed: Long): Double = Wind.dir(seed)
    fun gust(seed: Long, level: Int, t: Double, x: Double, worldW: Double): Double = Wind.gust(seed, level, t, x, worldW)
    fun wind(seed: Long, level: Int, t: Double, x: Double, worldW: Double): Double = Wind.wind(seed, level, t, x, worldW)
    fun gustActive(seed: Long, level: Int, t: Double, x0: Double, x1: Double, worldW: Double, marginS: Double = 0.5): Boolean =
        Wind.gustActive(seed, level, t, x0, x1, worldW, marginS)

    fun smooth(x: Double): Double {
        val c = min(1.0, maxOf(0.0, x))
        return c * c * (3 - 2 * c)
    }
}
