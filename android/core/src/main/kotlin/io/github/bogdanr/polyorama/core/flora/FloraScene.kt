package io.github.bogdanr.polyorama.core.flora

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random

/**
 * One sprite placed on one wall (plan flora-jungle v4, P1).
 *
 * [cx] and [baseY] are pixels on the wall, [height] is the drawn height in pixels. [depth] runs
 * 0 (far, small, dark, blurred) to 1 (near). [seed] belongs to the plant in the forest, so the
 * same plant sways the same on any wall that sees it.
 */
data class Placed(
    val sprite: Sprite,
    val cx: Float,
    val baseY: Float,
    val height: Float,
    val mirror: Boolean,
    val depth: Float,
    val seed: Long,
) {
    val width: Float get() = height * sprite.aspect
    val left: Float get() = cx - width / 2f
    val right: Float get() = cx + width / 2f
    /** Top edge of the sprite: the base point sits [Sprite.baseY] down from it. */
    val top: Float get() = baseY - height * sprite.baseY
}

/**
 * One plant rooted in the room's forest: [x] to the right and [z] ahead of the room's first
 * wall, in metres from the middle of the room. [metres] is its real height (the sprite's, varied).
 */
data class Rooted(
    val sprite: Sprite,
    val x: Float,
    val z: Float,
    val metres: Float,
    val mirror: Boolean,
    val seed: Long,
)

/**
 * The Jungle's forest and the view of it from each wall (plan flora-jungle v4, P1).
 *
 * v3 laid out every wall on its own from one recipe (near plants at both edges, a far one in the
 * middle, two trees at 22 % and 78 %), so three walls were three shuffles of one picture, and the
 * plants stood at "hero" sizes instead of their own. The owner (2026-11-03): "strangely arranged",
 * "the same thing with some slight variations at best".
 *
 * Now the room stands in one forest. [forest] grows it on the ground around the room from the
 * cluster seed alone: plants in stands of one species (as they grow), ferns close in, the tall ones
 * further out. Each wall is a camera in the middle of the room looking out in its own direction
 * ([viewDeg]), and [view] projects the forest through it. A plant's size is its real height over
 * its distance, so scale is always believable, far plants sit smaller and higher by themselves,
 * the walls show different parts of one place, and a plant may run past the frame as it does in
 * any photograph of a forest: the vignette takes the edge to black.
 *
 * The camera is at the height of a seated person ([EYE_M]): low enough that the side-on renders
 * are not looked down on, high enough to see the big plants' leaves rather than their stalks (at
 * 0.45 m p1 showed rows of bare Alocasia stalks with the leaves above the frame, 2026-11-06).
 */
object FloraScene {
    /** Extra width a sprite may swing into, as a fraction of its width (wind and touch). */
    const val SWAY = 0.06f
    /** Camera height above the forest floor, metres. */
    const val EYE_M = 1.1f
    /** Horizontal field of view of one wall, degrees. */
    const val FOV_DEG = 56f
    /** Horizon line, as a fraction of the wall height from the top. */
    const val HORIZON = 0.40f
    /** The room: nothing grows closer than this to its middle, metres. */
    const val CLEAR_M = 1.3f
    /**
     * Main plants start further out: an Alocasia at the edge of the room is all stem from a low
     * camera (a green pole across the wall in the first preview). Ground cover grows closer
     * ([GROUND_M]), so the forest floor reaches the bottom of the wall instead of a black band.
     */
    const val HERO_M = 2.0f
    const val GROUND_M = 1.1f
    /** The forest's outer edge, metres: beyond it the night is black. */
    const val FAR_M = 12f
    /** Distance from which a plant counts as fully far ([Placed.depth] 0), metres. */
    const val DEPTH_FAR_M = 8f
    /**
     * Largest upscale of a plant's texture on the wall. Closer than that a plant is a blur (on p1
     * 2026-11-06 a 0.9 m fern at 1.1 m drew at ~3x and its litter smeared across the bottom), so
     * it is left out. Trees and trunks (tier `far`) get [MAX_MAG_FAR].
     */
    const val MAX_MAG = 1.8f
    /** The same for trees and trunks: the mist and depth blur cover more, but not a 4x palm. */
    const val MAX_MAG_FAR = 2.5f
    /** Most sprites one wall draws, the nearest first (p1 at 720p: 40 gave 17.5 fps of 20). */
    const val MAX_LIVE = 32

    /** The `density` ("Amount") setting's steps, in option order. */
    const val ONE = 0
    const val FEW = 1
    const val FOREST = 2
    /** [FEW] for a [Stand] without its own count: about this many plants a wall, whatever the lens. */
    private const val FEW_PER_WALL = 4f
    /** Trees, palms and trunks grow from here out, metres. */
    const val TREE_M = 5.5f

    /**
     * A grove: when every chosen plant is a tree (Palms), the forest is seen from further back and
     * the camera looks up, or a seated eye under 10 m palms sees only trunks leaving the top of
     * the wall (Palms at Forest, preview 2026-11-06). Palms stand [GROVE_NEAR_M]..[GROVE_FAR_M]
     * away, the horizon sits low ([GROVE_HORIZON]) and the mist is stretched by [GROVE_MIST] so
     * a palm 20 m away is not lost in it.
     */
    const val GROVE_NEAR_M = 14f
    const val GROVE_FAR_M = 30f
    const val GROVE_HORIZON = 0.86f
    const val GROVE_MIST = 3.5f

    /** True when every plant of [mix] that has sprites is a tree (tier `far`). */
    fun grove(sprites: List<Sprite>, mix: List<String>): Boolean {
        val kinds = mix.filter { k -> sprites.any { it.species == k } }
        return kinds.isNotEmpty() && kinds.all { k -> sprites.filter { it.species == k }.all { it.tier == "far" } }
    }

    /** SplitMix64's finaliser: every input bit reaches every output bit. */
    fun mix64(x: Long): Long {
        var z = x + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /** The direction a wall looks, degrees: the room's walls share the circle in strip order. */
    fun viewDeg(strip: Int, strips: Int): Float = 360f * strip / max(1, strips)

    /** Focal length in pixels for a wall [w] wide. */
    fun focal(w: Int, fovDeg: Float = FOV_DEG): Float = (w / 2f) / tan(fovDeg / 2f * PI.toFloat() / 180f)

    /** 1 at the edge of the room, 0 from [DEPTH_FAR_M] on. */
    fun depthAt(d: Float): Float = (1f - (d - CLEAR_M) / (DEPTH_FAR_M - CLEAR_M)).coerceIn(0f, 1f)

    /**
     * Night mist (plan flora-jungle v4, P3): how much a plant at [depth] fades into the dark,
     * 0 near .. 0.75 far. The renderer dims it by this and pulls it towards a cool grey: far trunks
     * become layered silhouettes and the near leaves carry the light, as in a forest at night.
     */
    fun haze(depth: Float): Float = 0.75f * (1f - depth.coerceIn(0f, 1f)).let { it * kotlin.math.sqrt(it) }

    /** The [forest] as seen from the wall that looks along [viewDeg]; [stand] is where [mix] grows. */
    fun layout(
        sprites: List<Sprite>,
        seed: Long,
        viewDeg: Float,
        w: Int,
        h: Int,
        amount: Int,
        mix: List<String>,
        avoid: String? = null,
        stand: Stand = FloraMix.JUNGLE,
    ): List<Placed> =
        if (amount <= ONE) solo(sprites, seed, viewDeg, w, h, if (stand.soloTrees) mix + stand.trees else mix, avoid)
        else if (grove(sprites, mix)) view(forest(sprites, seed, amount, mix, stand), viewDeg, w, h, GROVE_HORIZON, GROVE_MIST)
        else view(forest(sprites, seed, amount, mix, stand), viewDeg, w, h, stand.horizon, stand.mist, stand.fovDeg, stand.maxLive)

    /**
     * Amount `one`: one plant alone on the wall, nothing behind it and no ferns (owner on p1,
     * 2026-11-06: "one plant" showed two palms and a carpet of ferns, because the forest always
     * added its back layer and ground cover). A portrait rather than a view: with nothing next to
     * it there is no scale to keep, so the plant is fitted to the wall, standing on the bottom
     * edge. Any tier may be the plant (a palm); with a mix each wall draws its own.
     */
    fun solo(
        sprites: List<Sprite>, seed: Long, viewDeg: Float, w: Int, h: Int, mix: List<String>, avoid: String? = null,
    ): List<Placed> {
        if (sprites.isEmpty() || w <= 0 || h <= 0) return emptyList()
        val bySpecies = FloraIndex.bySpecies(sprites)
        val species = mix.filter { bySpecies.containsKey(it) }.ifEmpty { bySpecies.keys.sorted() }
        // Every plant the mix allows, each kind weighted as in the mix and split over its versions.
        // [avoid] (what this wall showed last) is left out when there is another choice, so a new
        // scene never shows the same plant again (owner: "the same palm appeared a few
        // consecutive times").
        val pool = species.flatMap { k -> bySpecies.getValue(k).map { it to 1f / bySpecies.getValue(k).size } }
            .let { all -> all.filter { it.first.id != avoid }.ifEmpty { all } }
        // A well-mixed seed: Random(seed) of nearby seeds starts with correlated values.
        val rnd = Random(mix64(seed * 31 + kotlin.math.round(viewDeg * 10f).toLong()))
        var pick = rnd.nextFloat() * pool.sumOf { it.second.toDouble() }.toFloat()
        val s = pool.firstOrNull { pick -= it.second; pick <= 0f }?.first ?: pool.last().first
        // As tall as the wall allows, but never wider than it (with sway room) nor blurrier
        // than its texture.
        val height = minOf(h * 0.86f, w * 0.80f / (s.aspect * (1f + SWAY)), s.h * MAX_MAG_FAR)
        val cx = w / 2f + (rnd.nextFloat() - 0.5f) * (w - height * s.aspect * (1f + SWAY)) * 0.4f
        val baseY = h * 0.97f - height * (1f - s.baseY)
        return listOf(Placed(s, cx, baseY, height, rnd.nextBoolean(), 0.9f, rnd.nextLong()))
    }

    /**
     * Grows the room's forest. It depends on [seed], [amount] and [mix] only, so every wall of a
     * room computes the same forest.
     *
     * [mix] names the main plants, repeats weighting them, and each is planted by its own kind: a
     * palm (tier `far`) from [TREE_M], a fern (`mid`) from [GROUND_M], the rest from [HERO_M].
     * Ground cover grows at the foot of every main plant (it hides the scans' cut stems).
     * [FOREST] adds what makes it a forest: trees, palms and trunks behind (tier `far`) and ferns
     * over the ground near the room. [FEW] is the chosen plants alone, a handful per wall.
     */
    fun forest(sprites: List<Sprite>, seed: Long, amount: Int, mix: List<String>, stand: Stand = FloraMix.JUNGLE): List<Rooted> {
        if (sprites.isEmpty()) return emptyList()
        val rnd = Random(seed * 0x9E3779B97F4A7C15uL.toLong() + 0x5EED)
        val bySpecies = FloraIndex.bySpecies(sprites)
        val weights = mix.filter { bySpecies.containsKey(it) }.ifEmpty { bySpecies.keys.sorted() }
        // The stand's trees and ground cover, in index order, each version repeated as often as
        // its kind is listed (the jungle lists each once: exactly the J9 lists).
        fun listed(kinds: List<String>) = sprites.flatMap { s -> List(kinds.count { it == s.species }) { s } }
        val tall = listed(stand.trees)
        val ground = listed(stand.ground)
        val full = amount >= FOREST
        val grove = grove(sprites, mix)
        val tau = 2f * PI.toFloat()

        // Stands: a species owns a patch of ground. A plant takes its patch's species most of the
        // time, so the forest reads as stands of one plant with strays between them.
        val stands = List(14) {
            val a = rnd.nextFloat() * tau
            val r = CLEAR_M + rnd.nextFloat() * (FAR_M - CLEAR_M)
            Triple(r * sin(a), r * cos(a), weights[rnd.nextInt(weights.size)])
        }

        val n = if (full) stand.count
            else if (stand.fewCount > 0) stand.fewCount
            else kotlin.math.round(FEW_PER_WALL * 360f / stand.fovDeg).toInt()
        val out = ArrayList<Rooted>(n * 3)

        // Dart throwing with a spacing taken from each plant's footprint, so a stand closes up
        // without two plants growing out of one spot. [bias] > 1 pulls plants towards the room:
        // the near ground is what a wall mostly shows.
        fun plant(s: Sprite, rMin: Float, rMax: Float, bias: Float, spacing: Float, slot: Int = -1): Rooted? {
            repeat(12) {
                // A slot is one of n equal sectors around the room: [FEW] spreads its handful of
                // plants evenly instead of letting chance bunch ten ferns on one wall.
                val a = if (slot >= 0) (slot + rnd.nextFloat()) / n * tau else rnd.nextFloat() * tau
                val r = rMin + (rMax - rMin) * rnd.nextFloat().pow(bias)
                val x = r * sin(a)
                val z = r * cos(a)
                val m = s.metres * (0.85f + 0.30f * rnd.nextFloat())
                // A tree's crown is wide but its trunk is not: in a spruce stand the crowns overlap
                // ([Stand.maxFootM]; uncapped, a 26 m spruce kept ~6 m to itself).
                val foot = minOf(m * s.aspect * spacing, stand.maxFootM)
                val free = out.none { o ->
                    val dx = o.x - x; val dz = o.z - z
                    val gap = (foot + minOf(o.metres * o.sprite.aspect * spacing, stand.maxFootM)) * 0.5f
                    dx * dx + dz * dz < gap * gap
                }
                if (free) {
                    val r = Rooted(s, x, z, m, rnd.nextBoolean(), rnd.nextLong())
                    out += r
                    return r
                }
            }
            return null
        }

        // Back layer first, so the main plants fill in around the trees.
        // From TREE_M: a 12 m palm 4 m away was a pale, 4x upscaled column filling the wall.
        if (full && !grove && tall.isNotEmpty()) repeat((n * stand.treesPerMain).toInt()) {
            plant(tall[rnd.nextInt(tall.size)], stand.treeM, stand.farM, 1.0f, 0.6f)
        }
        repeat(n) { i ->
            val slot = if (full) -1 else i
            val a = if (full) rnd.nextFloat() * tau else (i + 0.5f) / n * tau
            val r = CLEAR_M + (FAR_M - CLEAR_M) * rnd.nextFloat().pow(1.6f)
            val px = r * sin(a); val pz = r * cos(a)
            val patch = stands.minBy { (sx, sz, _) -> (sx - px) * (sx - px) + (sz - pz) * (sz - pz) }
            val species = if (rnd.nextFloat() < 0.78f) patch.third else weights[rnd.nextInt(weights.size)]
            val variants = bySpecies.getValue(species)
            val s = variants[rnd.nextInt(variants.size)]
            val main = when (s.tier) {
                "far" -> if (grove) plant(s, GROVE_NEAR_M, GROVE_FAR_M, 1.0f, 0.6f, slot) else plant(s, stand.treeM, stand.farM, 1.0f, 0.6f, slot)
                // Ferns as the main plant start a little further out than ground cover: one at
                // GROUND_M is wide enough to fill most of a wall on its own.
                "mid", "filler" -> plant(s, if (full) GROUND_M else HERO_M * 0.8f, FAR_M, 1.0f, 0.35f, slot)
                else -> plant(s, HERO_M, FAR_M, 1.6f, 0.45f, slot)
            }
            // Ground cover at its foot, on the room's side: the scanned plants are cut at the
            // soil (the Alocasia's red stem end showed on p1), and in a forest nothing stands on
            // bare ground anyway. Close to it, so no spacing check.
            if (main != null && s.tier == "hero" && ground.isNotEmpty()) repeat(1 + rnd.nextInt(2)) {
                val g = ground[rnd.nextInt(ground.size)]
                val r0 = kotlin.math.sqrt(main.x * main.x + main.z * main.z)
                val k = (r0 - 0.25f - 0.35f * rnd.nextFloat()) / r0
                val side = (rnd.nextFloat() - 0.5f) * 0.6f
                val gx = main.x * k + main.z / r0 * side
                val gz = main.z * k - main.x / r0 * side
                out += Rooted(g, gx, gz, g.metres * (0.7f + 0.3f * rnd.nextFloat()), rnd.nextBoolean(), rnd.nextLong())
            }
        }
        // In a grove the near ground is below the frame: its ferns grow where they can be seen.
        if (full && ground.isNotEmpty()) repeat(n * 3 / 4) {
            plant(ground[rnd.nextInt(ground.size)], if (grove) 4f else GROUND_M, if (grove) GROVE_NEAR_M else 6f, 1.0f, 0.35f)
        }
        return out
    }

    /**
     * Projects [forest] through the camera of the wall that looks along [viewDeg]: what stands in
     * front of it and inside the frame (sway room included), at most [maxLive] of the nearest,
     * back to front.
     */
    fun view(
        forest: List<Rooted>, viewDeg: Float, w: Int, h: Int,
        horizonFrac: Float = HORIZON, mist: Float = 1f, fovDeg: Float = FOV_DEG, maxLive: Int = MAX_LIVE,
    ): List<Placed> {
        if (forest.isEmpty() || w <= 0 || h <= 0) return emptyList()
        val a = viewDeg * PI.toFloat() / 180f
        val fx = sin(a); val fz = cos(a)
        val f = focal(w, fovDeg)
        val horizon = h * horizonFrac
        val seen = ArrayList<Pair<Float, Placed>>()
        for (p in forest) {
            val d = p.x * fx + p.z * fz
            if (d < 0.3f) continue
            val lat = p.x * fz - p.z * fx
            val height = f * p.metres / d
            if (height > p.sprite.h * (if (p.sprite.tier == "far") MAX_MAG_FAR else MAX_MAG)) continue
            val pl = Placed(p.sprite, w / 2f + f * lat / d, horizon + f * EYE_M / d, height, p.mirror, depthAt(CLEAR_M + (d - CLEAR_M) / mist), p.seed)
            val half = pl.width * (1f + SWAY) / 2f
            val bottom = pl.baseY + height * (1f - p.sprite.baseY)
            if (pl.cx + half < 0f || pl.cx - half > w || pl.top > h || bottom < 0f) continue
            seen += d to pl
        }
        return seen.sortedBy { it.first }.take(maxLive).sortedByDescending { it.first }.map { it.second }
    }
}
