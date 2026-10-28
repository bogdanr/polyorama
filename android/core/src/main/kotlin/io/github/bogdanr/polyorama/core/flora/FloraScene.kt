package io.github.bogdanr.polyorama.core.flora

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * One sprite placed on one wall (plan flora-jungle-night v3, S3).
 *
 * [cx] and [baseY] are pixels on the wall, [height] is the drawn height in pixels. [depth] runs
 * 0 (far, small, dark, blurred) to 1 (near, large, darker silhouette). [seed] drives this
 * plant's own wind phase, so two walls with the same seed agree.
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
 * Places the photographic sprites on one wall (plan flora-jungle-night v3, S3).
 *
 * Each wall lays out its own plants from its own rectangle, so no plant can straddle a seam and
 * the walls need no coordination. The rule from the owner's references is that a plant is never
 * cut by the frame: every sprite, including the room it needs to sway, is kept inside
 * [MARGIN] of the wall on all four sides, and the vignette finishes the fade to black.
 *
 * Few, large plants beat many small ones (owner, 2026-10-19): [density] is the number of hero
 * plants per wall and it also sets their size.
 */
object FloraScene {
    /** Wall fraction kept clear on every side. */
    const val MARGIN = 0.035f
    /** Extra width a sprite may swing into, as a fraction of its width (wind and touch). */
    const val SWAY = 0.06f

    /**
     * Height of the tallest hero as a fraction of the wall, by density (fewer = bigger).
     *
     * The owner's reference (ref4) has a Monstera at about 60 % of the frame height with three
     * plants filling the width, so the plants must be large and allowed to overlap. A row of
     * small, evenly spaced plants is exactly the "shop shelf" look that was rejected.
     *
     * The steps are wide (1.05 / 0.92 / 0.86 / 0.78 / 0.70) on purpose: with the old
     * 0.92 / 0.90 / 0.88 the near plant of a two-plant wall, scaled up by its depth, came out
     * *taller* than the single plant of a one-plant wall, so "fewer is bigger" was false.
     * 1.05 rather than 1.00 for a single plant: it is above the wall, so it always hits the
     * frame ceiling and a two-plant wall can never overtake it through the size jitter.
     */
    private val HERO_FRAC = floatArrayOf(0f, 1.05f, 0.92f, 0.86f, 0.78f, 0.70f)

    /**
     * Lays out [density] hero plants (1..5) plus a few fillers at their bases.
     *
     * [mix] names the species to use, in order; null = every species that has hero sprites.
     * [wall] only perturbs the seed: each wall of a room shows a different slice of the list, so
     * the room as a whole shows all of it, and two walls are never copies of each other.
     *
     * The plants are deliberately not given one slot each: they are spread across the wall and
     * allowed to overlap, with a different base line and size per depth layer, so they read as a
     * clump of plants in a dark room instead of a row of stickers.
     */
    fun layout(
        sprites: List<Sprite>,
        seed: Long,
        wall: Int,
        w: Int,
        h: Int,
        density: Int,
        mix: List<String>?,
    ): List<Placed> {
        if (sprites.isEmpty() || w <= 0 || h <= 0) return emptyList()
        val bySpecies = FloraIndex.bySpecies(sprites)
        val heroes = (mix ?: bySpecies.keys.sorted())
            .filter { bySpecies.containsKey(it) }
            .ifEmpty { bySpecies.keys.sorted() }
        val fillers = sprites.filter { it.tier == "filler" || it.tier == "mid" }
        val n = density.coerceIn(1, 5)
        val wallSeed = seed * 0x9E3779B97F4A7C15uL.toLong() + wall
        val rnd = Random(wallSeed)
        val out = ArrayList<Placed>(n * 2)

        val usable = w * (1f - 2f * MARGIN)
        val heroFrac = HERO_FRAC[n]
        val offset = ((wallSeed ushr 8) and 0x7fffffffL).toInt()
        // Depth by distance from the middle of the row, not shuffled: the near, bright, large
        // plants belong at the two edges and the far, dim one in the middle, which is how a clump
        // recedes (ref4: the big Monsteras are left and right, the ferns centre). Shuffling put
        // the dim far plant in the rightmost slot, so the right third measured 0.050 against the
        // left's 0.132 (v3_15).
        val centreIdx = (n - 1) / 2f
        val maxDist = max(1f, centreIdx)

        for (i in 0 until n) {
            val species = heroes[((i + offset) % heroes.size + heroes.size) % heroes.size]
            val variants = bySpecies.getValue(species)
            val sprite = variants[rnd.nextInt(variants.size)]
            val mirror = rnd.nextBoolean()

            // Depth 0 = far, 1 = near. Far plants are smaller and stand higher up the wall (their
            // ground line is further away); near plants are bigger and reach lower.
            // Depth floor 0.35, not 0.15: a hero at 0.15 fell below the renderer's 0.3
            // "background" threshold, so it got no moss mound (its severed pot stem showed as a
            // tan stump, v3_10) and was dimmed and blurred as if it were a filler.
            val dist = if (n == 1) 0f else kotlin.math.abs(i - centreIdx) / maxDist
            // The jitter is capped at 1.00 so a near plant never exceeds the single-plant size.
            val depth = if (n == 1) 0.55f
            else (0.35f + 0.60f * dist) * (0.94f + 0.06f * rnd.nextFloat())
            // 0.85..1.00, not 0.80..1.05: the far plant is smaller than the near one, but the
            // near one must not grow past [HERO_FRAC] (see the note there).
            val sizeScale = 0.85f + 0.15f * depth
            // Size by a width budget first: a sprite wider than the wall can only sit in the
            // middle, so a row of wide plants collapses into a centred clump. The budget is the
            // balance between "big enough to read as a hero" and "narrow enough to spread".
            // The shipped hero sprites are wide clumps (aspect 1.07-1.62), so the budget binds
            // hard: at 1.20x a wall share the Anthurium came out 324 px tall on a 720 px wall
            // and the top half of the frame stayed empty (v3_16). 1.60x gives 470-556 px and
            // the plants fill the frame like ref4; the overlap that comes with it is what makes
            // a clump read as a clump. Depth is assigned by distance from the middle, so the
            // near, bright plants still land at the two edges (v3_15's dark right third came
            // from the *far* plant sitting there, not from the overlap).
            // A single plant gets the widest budget of all: it is the one case where "fewer is
            // bigger" must hold without the width cap winning, and a lone hero may spread wide.
            val widthBudget = w * (if (n == 1) 1.30f else 1.90f / n)
            val height = min(
                // +-4 %, not +-8 %: the jitter must stay smaller than the gap between two
                // density steps (8 %), or a two-plant wall's near plant can be jittered taller
                // than a one-plant wall's single plant and "fewer is bigger" fails.
                h * heroFrac * sizeScale * (0.96f + 0.08f * rnd.nextFloat()),
                widthBudget / sprite.aspect,
            )

            // Spread across the usable width, jittered: neighbours overlap, which is what makes a
            // group of plants look like a group.
            val cx = w * MARGIN + usable * ((i + 0.5f) / n) +
                (rnd.nextFloat() - 0.5f) * usable / n * 0.35f
            // Near plants stand lower (closer to the viewer), far plants higher. The old formula
            // had it backwards, so every plant sat on one line and the bottom 7 % of the wall
            // stayed black (v3_11); ref4's moss reaches the bottom edge. The base line now runs
            // to the wall edge for heroes: their roots below the base point are cut, but the
            // moss mound covers the cut, so nothing visible is lost (v3_12 still had a 3-9 %
            // black band because the fit clamp held the base above the transparent root rows).
            // The spread is 0.90..1.00 of the wall, not 0.95..1.00: a 5 % difference between the
            // far and near base lines is too small to read as depth, so the plants still looked
            // like a hedge (v3_15). 10 % gives the far plant a visible step up the wall.
            val baseY = h * (0.90f + 0.10f * depth) + h * 0.010f * (rnd.nextFloat() - 0.5f)
            out += fit(sprite, cx, baseY, height, mirror, depth, rnd.nextLong(), w, h, keepBelow = false)

            // Fillers at the base of every hero: they hide the cut stems of the potted models and
            // fill the gap between two plants, never a carpet. Two per hero, one small and one
            // larger, is what brings the frame from about 80 % black to the references' 60 %.
            if (fillers.isNotEmpty()) {
                repeat(2) { k ->
                    val f = fillers[rnd.nextInt(fillers.size)]
                    val fh = min(
                        height * (if (k == 0) 0.40f + 0.16f * rnd.nextFloat() else 0.22f + 0.12f * rnd.nextFloat()),
                        h * 0.34f,
                    )
                    val fx = cx + (rnd.nextFloat() - 0.5f) * height * 1.35f
                    val fy = baseY + h * 0.015f + h * 0.02f * rnd.nextFloat()
                    // Fillers keep their drooping fronds inside the frame: a fern's tips hang
                    // below its base point and are visible, unlike a hero's roots under the mound.
                    out += fit(f, fx, fy, fh, rnd.nextBoolean(), 0.12f, rnd.nextLong(), w, h, keepBelow = true)
                }
            }
        }
        // Back layer: one or two tall plants standing behind the heroes. The hero sprites are
        // wide clumps (aspect 1.07-1.62), so on their own they fill only the bottom two thirds
        // and the top of the wall stays empty (v3_16-v3_19). A tall sprite (the Pachira trees,
        // aspect 0.55-0.59) behind them fills the top and gives the frame the depth ref4 has:
        // at depth < 0.3 the renderer dims it (0.62 + 0.5*depth) and blurs it (1.8*(1-depth)
        // mip levels), so it reads as a distant canopy rather than as more foreground plants.
        // A single hero is already 1.05x the wall tall, so it needs no back layer.
        val tall = sprites.filter { it.aspect < 0.95f }
        if (tall.isNotEmpty() && n >= 2) {
            // Two back plants even at the default density of three: with one, the frame still
            // read as a band of houseplants with the top third empty (v3_19-v3_21), because a
            // single tree only fills one side. Two, one per side, close the top like ref4.
            val backN = 2
            for (b in 0 until backN) {
                val sp = tall[rnd.nextInt(tall.size)]
                val bh = h * (0.88f + 0.12f * rnd.nextFloat())
                // Off-centre, so the tree frames the clump instead of hiding behind its middle.
                val side = if (backN == 1) (if (rnd.nextBoolean()) 0.28f else 0.72f)
                else if (b == 0) 0.22f else 0.78f
                val bx = w * side + (rnd.nextFloat() - 0.5f) * w * 0.06f
                // Base at the wall edge: a tall tree rises from the same ground as the heroes.
                val by = h * (0.97f + 0.02f * rnd.nextFloat())
                out += fit(
                    sp, bx, by, bh, rnd.nextBoolean(),
                    0.16f + 0.05f * rnd.nextFloat(), rnd.nextLong(), w, h, keepBelow = false,
                )
            }
        }
        // Back to front by depth, not by base line: sorting on the base line drew the nearest
        // plant behind a farther one whose base happened to sit lower (v3_9: the anthurium at
        // depth 0.9 vanished behind the Calathea at 0.525).
        return out.sortedBy { it.depth }
    }

    /**
     * Pulls a sprite inside the margin, shrinking it if it cannot fit at all. The sway room is
     * part of the width, so a plant that swings never reaches the frame either, and the part of
     * the sprite that hangs *below* its base point (a fern's drooping fronds) is kept inside the
     * bottom margin too.
     */
    private fun fit(
        s: Sprite, cx0: Float, baseY0: Float, height0: Float, mirror: Boolean,
        depth: Float, seed: Long, w: Int, h: Int, keepBelow: Boolean,
    ): Placed {
        val m = w * MARGIN
        val my = h * MARGIN
        var height = height0
        var width = height * s.aspect
        val maxW = (w - 2f * m) / (1f + SWAY)
        if (width > maxW) {
            height *= maxW / width
            width = maxW
        }
        val maxH = h - 2f * my
        if (height > maxH) {
            height = maxH
            width = height * s.aspect
        }
        val half = width * (1f + SWAY) / 2f
        val cx = if (m + half <= w - m - half) cx0.coerceIn(m + half, w - m - half) else w / 2f
        val above = height * s.baseY
        val below = height * (1f - s.baseY)
        val loY = my + above
        // No real bottom margin: a sprite's lowest rows are transparent (the exporter trims to
        // alpha), so letting them run to the wall edge cuts nothing and the moss mound reaches
        // the bottom, as in the owner's reference. The 0.4 % keeps a hairline for the vignette.
        // A hero's roots may run past the edge (the mound hides the cut); a filler's drooping
        // fronds may not, so its base stops a full `below` above the edge.
        val hiY = h - h * 0.004f - if (keepBelow) below else 0f
        val baseY = if (loY <= hiY) baseY0.coerceIn(loY, hiY) else (loY + hiY) / 2f
        return Placed(s, cx, baseY, height, mirror, depth, seed)
    }
}
