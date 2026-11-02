package io.github.bogdanr.polyorama.core.scene.varmints

/**
 * City Varmints (plan `2026-10-18-polyorama-city-varmints-v1`): the city's animals as **white
 * shadows on black**. This file is the data: how a creature is built ([Plan]), where it lives
 * ([Habitat]), how scary it is ([Creep]) and the roster itself.
 *
 * Everything here is plain Kotlin, no GL: the same numbers drive the projector renderer and the
 * host-side silhouette sheet, so what the owner approves on paper is what the wall draws.
 *
 * Creature units: x forward (the direction of travel), y up, origin at the body centre. One unit
 * is roughly the body length; [Species.sizePx] turns units into wall pixels.
 */
enum class Plan { HEXAPOD, OCTOPOD, MYRIAPOD, QUAD, BIRD, BAT, MOTH, FLY, SLIDER }

/**
 * Where a creature lives on the wall. This also decides how it is seen and how the game hits it:
 * [WALL] crawlers are seen from above (dorsal), [FLOOR] walkers in profile along the skirting
 * line, [AIR] flyers in profile, [THREAD] hangs from the top edge.
 */
enum class Habitat { WALL, FLOOR, AIR, THREAD }

/** How scary a species is; the scene's `creep` setting is a cap (mild < creepy < nightmare). */
enum class Creep { MILD, CREEPY, NIGHTMARE }

/** The locomotion engine a [Plan] uses. */
enum class Gait { TRIPOD, TETRAPOD, METACHRONAL, BOUND, WALK, FLAP, FLUTTER, BUZZ, GLIDE, WAVE }

/**
 * One species. The defaults describe a small hexapod; each roster entry overrides what its plan
 * needs. [sizePx] is the nominal wall size at the `size = life` setting (px per creature unit)
 * at 640 px per metre; [Varmints.SIZE_SCALE] scales it to the assumed picture height.
 */
data class Species(
    val id: String,
    val plan: Plan,
    val habitat: Habitat,
    val creep: Creep,
    val points: Int,
    val sizePx: Double,
    /** Units per second at nominal size. */
    val speed: Double,
    /** Body half width / half height in units. */
    val wid: Double = 0.22,
    val hgt: Double = 0.12,
    /** Head radius and how far forward its centre sits. */
    val head: Double = 0.10,
    val neck: Double = 0.45,
    /** Legs (total), leg segment length, distance per gait cycle, foot lift. */
    val legs: Int = 6,
    val legLen: Double = 0.30,
    val stride: Double = 0.45,
    val lift: Double = 0.10,
    /** Sideways reach of the feet (dorsal) or the body height above the floor (profile). */
    val spread: Double = 0.45,
    val tail: Double = 0.0,
    val ears: Double = 0.0,
    val wings: Double = 0.0,
    val antenna: Double = 0.0,
    val gait: Gait = Gait.TRIPOD,
    /** A game-only species that must not be hit (ladybug, bee, butterfly). */
    val friendly: Boolean = false,
    /** Not part of the game waves (a rare ambient walk-by). */
    val ambientOnly: Boolean = false,
    val label: String = id,
    /** Extra snout length in units: a pointed muzzle (fox). */
    val snout: Double = 0.0,
    /** Extra tail thickness: a bushy brush (fox). */
    val bushy: Double = 0.0,
    /** Tall triangular ears instead of round ones (fox). */
    val pointedEars: Boolean = false,
    /** Dark bands across the abdomen (bee, wasp, hornet). */
    val stripes: Int = 0,
    /** Dark spots on the wing cases (ladybug). */
    val spots: Int = 0,
    /** Two wing pairs instead of one (bee, hornet). */
    val wings4: Boolean = false,
    /** Compound eye radius (fly). */
    val eye: Double = 0.0,
    /** Length of a swallowtail on each hindwing (butterfly): tells it apart from a moth. */
    val swallowtail: Double = 0.0,
)

/** The roster and the filters the scene and the game share. */
object Varmints {
    /** One wall in design px (same as the scenes). */
    const val WALL_W = 1280.0
    const val WALL_H = 720.0
    /** How far beyond the outer walls a creature walks, so it enters and leaves fully. */
    const val MARGIN = 220.0
    /**
     * The floor line in wall px, measured from the top: the picture's bottom edge, so a floor
     * walker's feet touch it with no gap (owner, 2026-11-02: "zero pixels from the bottom").
     */
    const val FLOOR_Y = WALL_H

    /**
     * How tall the projected picture is taken to be, in metres. Nothing measures it yet; the owner
     * puts a projector on a wall at 1.2-1.4 m tall (2026-10-29), and 1.2 m gives a round 600 px per
     * metre (creatures at the small end of real, rather than too small).
     */
    const val PICTURE_H_M = 1.2

    /**
     * Wall px per metre. A sprite carries its real size in metres, so a rat is a rat on any wall;
     * the host preview uses the same number.
     */
    const val PX_PER_M = WALL_H / PICTURE_H_M

    /**
     * The species' nominal sizes ([Species.sizePx]: speed, stride, edge clearance) were set at
     * 640 px per metre; they scale with the picture so a creature keeps its speed in body lengths.
     */
    const val SIZE_SCALE = PX_PER_M / 640.0

    /** Creep levels in order; the setting picks a cap. */
    val CREEP_LEVELS = listOf("mild", "creepy", "nightmare")

    fun creepCap(key: String): Creep = when (key) {
        "mild" -> Creep.MILD
        "nightmare" -> Creep.NIGHTMARE
        else -> Creep.CREEPY
    }

    private fun hex(id: String, creep: Creep, points: Int, size: Double, speed: Double, label: String,
                    wid: Double = 0.22, hgt: Double = 0.12, legLen: Double = 0.30,
                    stride: Double = 0.45, spread: Double = 0.45, antenna: Double = 0.30) =
        Species(id, Plan.HEXAPOD, Habitat.WALL, creep, points, size, speed, wid, hgt,
            head = 0.09, neck = 0.40, legs = 6, legLen = legLen, stride = stride, spread = spread,
            antenna = antenna, gait = Gait.TRIPOD, label = label)

    /** The roster (plan Phase 0.1: the owner confirms this list). */
    val SPECIES: List<Species> = listOf(
        // --- mild: what nobody minds in the kitchen -------------------------------
        Species("mouse", Plan.QUAD, Habitat.FLOOR, Creep.MILD, 10, 120.0, 1.5,
            wid = 0.30, hgt = 0.16, head = 0.11, neck = 0.40, legs = 4, legLen = 0.26,
            stride = 0.55, lift = 0.09, spread = 0.26, tail = 0.55, ears = 0.09,
            gait = Gait.BOUND, label = "mouse"),
        Species("moth", Plan.MOTH, Habitat.AIR, Creep.MILD, 15, 110.0, 1.1,
            wid = 0.07, hgt = 0.06, head = 0.06, neck = 0.16, wings = 0.55, antenna = 0.22,
            gait = Gait.FLUTTER, label = "moth"),
        Species("pigeon", Plan.BIRD, Habitat.FLOOR, Creep.MILD, 15, 150.0, 0.9,
            wid = 0.30, hgt = 0.20, head = 0.10, neck = 0.34, legs = 2, legLen = 0.22,
            stride = 0.34, lift = 0.07, spread = 0.30, wings = 0.45, gait = Gait.WALK,
            label = "pigeon"),
        hex("beetle", Creep.MILD, 10, 80.0, 0.55, "beetle", wid = 0.24, hgt = 0.16,
            legLen = 0.22, stride = 0.34, spread = 0.42, antenna = 0.18),
        hex("ladybug", Creep.MILD, 0, 55.0, 0.45, "ladybug", wid = 0.22, hgt = 0.18,
            legLen = 0.18, stride = 0.26, spread = 0.34, antenna = 0.12).copy(friendly = true, spots = 6),

        // --- creepy: the ones that make people look twice -------------------------
        Species("rat", Plan.QUAD, Habitat.FLOOR, Creep.CREEPY, 20, 256.0, 1.2,
            wid = 0.40, hgt = 0.19, head = 0.13, neck = 0.46, legs = 4, legLen = 0.30,
            stride = 0.70, lift = 0.10, spread = 0.30, tail = 0.80, ears = 0.08,
            gait = Gait.BOUND, label = "rat"),
        hex("cockroach", Creep.CREEPY, 15, 85.0, 1.6, "cockroach", wid = 0.26, hgt = 0.12,
            legLen = 0.30, stride = 0.50, spread = 0.52, antenna = 0.45),
        Species("spider", Plan.OCTOPOD, Habitat.WALL, Creep.CREEPY, 25, 110.0, 0.7,
            wid = 0.22, hgt = 0.13, head = 0.07, neck = 0.16, legs = 8, legLen = 0.34,
            stride = 0.34, lift = 0.10, spread = 0.62, gait = Gait.TETRAPOD, label = "spider"),
        Species("bat", Plan.BAT, Habitat.AIR, Creep.CREEPY, 30, 150.0, 1.9,
            wid = 0.10, hgt = 0.10, head = 0.08, neck = 0.14, ears = 0.09, wings = 0.62,
            gait = Gait.FLAP, label = "bat"),
        Species("fly", Plan.FLY, Habitat.AIR, Creep.CREEPY, 10, 55.0, 2.2,
            wid = 0.09, hgt = 0.07, head = 0.06, neck = 0.12, legs = 6, legLen = 0.12,
            stride = 0.2, spread = 0.16, wings = 0.30, gait = Gait.BUZZ, eye = 0.045,
            label = "fly"),

        // --- nightmare: the ones people ask us to turn off ------------------------
        Species("centipede", Plan.MYRIAPOD, Habitat.WALL, Creep.NIGHTMARE, 40, 120.0, 1.3,
            wid = 0.10, hgt = 0.07, head = 0.07, neck = 0.48, legs = 24, legLen = 0.20,
            stride = 0.30, spread = 0.30, antenna = 0.34, gait = Gait.METACHRONAL,
            label = "house centipede"),
        Species("wolfspider", Plan.OCTOPOD, Habitat.WALL, Creep.NIGHTMARE, 35, 150.0, 0.9,
            wid = 0.26, hgt = 0.16, head = 0.09, neck = 0.18, legs = 8, legLen = 0.46,
            stride = 0.42, lift = 0.12, spread = 0.78, gait = Gait.TETRAPOD, stripes = 2,
            label = "wolf spider"),
        Species("hornet", Plan.FLY, Habitat.AIR, Creep.NIGHTMARE, 30, 75.0, 2.0,
            wid = 0.11, hgt = 0.09, head = 0.06, neck = 0.14, legs = 6, legLen = 0.14,
            stride = 0.2, spread = 0.18, wings = 0.34, gait = Gait.BUZZ, stripes = 4,
            wings4 = true, label = "hornet"),
        Species("crow", Plan.BIRD, Habitat.FLOOR, Creep.NIGHTMARE, 25, 180.0, 1.0,
            wid = 0.32, hgt = 0.21, head = 0.11, neck = 0.36, legs = 2, legLen = 0.24,
            stride = 0.38, lift = 0.08, spread = 0.32, wings = 0.50, gait = Gait.WALK,
            snout = 0.05, label = "crow"),
        Species("slug", Plan.SLIDER, Habitat.WALL, Creep.NIGHTMARE, 10, 90.0, 0.12,
            wid = 0.09, hgt = 0.07, head = 0.06, neck = 0.44, antenna = 0.16,
            gait = Gait.WAVE, label = "slug"),

        // --- friendlies: the game's "do not hit" --------------------------------
        Species("butterfly", Plan.MOTH, Habitat.AIR, Creep.MILD, 0, 100.0, 1.0,
            wid = 0.06, hgt = 0.05, head = 0.05, neck = 0.14, wings = 0.50, antenna = 0.18,
            gait = Gait.FLUTTER, friendly = true, swallowtail = 0.14, label = "butterfly"),
        Species("bee", Plan.FLY, Habitat.AIR, Creep.MILD, 0, 60.0, 1.6,
            wid = 0.09, hgt = 0.08, head = 0.05, neck = 0.12, legs = 6, legLen = 0.12,
            stride = 0.2, spread = 0.16, wings = 0.26, gait = Gait.BUZZ, friendly = true,
            stripes = 3, wings4 = true, label = "bee"),
    )

    private val byId = SPECIES.associateBy { it.id }

    fun byId(id: String): Species? = byId[id]

    /**
     * What may appear: at most [creep], no spiders when [spiders] is off, and in the game the
     * ambient-only walk-bys are left out. Friendlies are included (the game needs them).
     */
    fun allowed(creep: Creep, spiders: Boolean, game: Boolean = false): List<Species> =
        SPECIES.filter {
            it.creep.ordinal <= creep.ordinal &&
                (spiders || it.plan != Plan.OCTOPOD) &&
                !(game && it.ambientOnly)
        }

    /** Species the game waves draw from (not friendlies, not ambient-only). */
    fun huntable(creep: Creep, spiders: Boolean): List<Species> =
        allowed(creep, spiders, game = true).filter { !it.friendly }

    /** The friendlies that may appear in a game. */
    fun friendlies(creep: Creep): List<Species> =
        allowed(creep, spiders = true, game = true).filter { it.friendly }
}
