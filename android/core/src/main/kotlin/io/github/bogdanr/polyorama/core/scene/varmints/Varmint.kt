package io.github.bogdanr.polyorama.core.scene.varmints

/** How a creature gets about, and so how it is seen and steered. */
enum class Move {
    /** On the wall, seen from above, any heading (cockroach, gecko, spiders, snail). */
    CRAWL,
    /** On the wall, seen from above: sits, then leaps (tree frog). */
    HOP,
    /** Flies an erratic way, lands on the wall and rests (moth). */
    FLUTTER,
    /** Darts, hangs in the air, darts on, lands now and then (hornet). */
    HOVER,
    /** Never lands: sweeps across and is gone (bat). */
    SWOOP,
    /** Along the picture's bottom edge, seen from the side (rat, crow). */
    FLOOR,
}

/** How scary a species is; the scene's `creep` setting is a cap (mild < creepy < nightmare). */
enum class Creep { MILD, CREEPY, NIGHTMARE }

/** What one does when it is asked to show itself (R2, a click). */
enum class Trick {
    /** Draws itself together while it is held, leaps when it is let go. */
    LEAP,
    /** Sits up on its hind legs. */
    REAR,
    /** Caws, leaning into it. */
    CAW,
    /** Bows and coos. */
    BOW,
    /** Arches its tail over its back and stabs, claws open. */
    STING,
    /** Reaches out with its arms, quick as a trap. */
    STRIKE,
    /** Lifts its front legs and shakes them. */
    THREAT,
    /** Swings its tail. */
    WAG,
    /** Goes into its shell. */
    HIDE,
    /** Flies rings. */
    LOOP,
    /** Goes after its own tail. */
    RING,
    /** Spins on the spot. */
    TWIRL,
    /** Runs off in zigzags. */
    DASH,
}

/** One species; how it is built, how big it is and how it moves is in its [Rig] (`assets/varmints/<id>.rig`). */
data class Species(val id: String, val move: Move, val creep: Creep, val trick: Trick, val spider: Boolean = false,
    /** Now and then several come together. */
    val group: Boolean = false)

/**
 * The roster (owner 2026-12-24). Every one has to read from across a dark room on black: big animals at their real size,
 * small ones two or three times theirs, the ladybug five; nothing both small and black (no fly).
 */
object Varmints {
    /** One wall in design px (same as the scenes). */
    const val WALL_W = 1280.0
    const val WALL_H = 720.0
    /** The picture is taken to be 1.2 m tall (owner 2026-10-29); a measured one moves the size a little ([scale]). */
    const val PX_PER_M = 600.0

    val SPECIES = listOf(
        Species("mouse", Move.FLOOR, Creep.MILD, Trick.REAR),
        Species("gecko", Move.CRAWL, Creep.MILD, Trick.WAG),
        Species("frog", Move.HOP, Creep.MILD, Trick.LEAP),
        Species("snail", Move.CRAWL, Creep.MILD, Trick.HIDE),
        Species("moth", Move.FLUTTER, Creep.MILD, Trick.LOOP, group = true),
        Species("pigeon", Move.FLOOR, Creep.MILD, Trick.BOW, group = true),
        Species("ladybug", Move.CRAWL, Creep.MILD, Trick.TWIRL, group = true),
        Species("rat", Move.FLOOR, Creep.CREEPY, Trick.REAR),
        Species("cockroach", Move.CRAWL, Creep.CREEPY, Trick.DASH, group = true),
        Species("mantis", Move.FLOOR, Creep.CREEPY, Trick.STRIKE),
        Species("huntsman", Move.CRAWL, Creep.CREEPY, Trick.THREAT, spider = true),
        Species("crow", Move.FLOOR, Creep.CREEPY, Trick.CAW),
        Species("bat", Move.SWOOP, Creep.CREEPY, Trick.LOOP, group = true),
        Species("centipede", Move.CRAWL, Creep.NIGHTMARE, Trick.RING),
        Species("wolfspider", Move.CRAWL, Creep.NIGHTMARE, Trick.THREAT, spider = true),
        Species("scorpion", Move.CRAWL, Creep.NIGHTMARE, Trick.STING),
        Species("hornet", Move.HOVER, Creep.NIGHTMARE, Trick.LOOP),
    )
    private val byId = SPECIES.associateBy { it.id }
    fun byId(id: String): Species? = byId[id]

    fun creepCap(key: String): Creep = when (key) { "mild" -> Creep.MILD; "nightmare" -> Creep.NIGHTMARE; else -> Creep.CREEPY }

    /** What may appear: at most [creep], no spiders when [spiders] is off, and only what is drawn ([have]). */
    fun allowed(creep: Creep, spiders: Boolean, have: Set<String>): List<Species> =
        SPECIES.filter { it.creep <= creep && (spiders || !it.spider) && it.id in have }

    /**
     * How much bigger or smaller than at [PX_PER_M] creatures are drawn on a picture [widthCm] wide (0 = not measured), so
     * one is the same size on every wall of the room; never so small that legs vanish.
     */
    fun scale(widthCm: Int): Double = if (widthCm <= 0) 1.0 else (WALL_W / (widthCm / 100.0) / PX_PER_M).coerceIn(0.85, 1.3)
}
