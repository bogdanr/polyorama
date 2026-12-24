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

/** One species; how it is built, how big it is and how it moves is in its [Rig] (`assets/varmints/<id>.rig`). */
data class Species(val id: String, val move: Move, val creep: Creep, val spider: Boolean = false,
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
        Species("mouse", Move.FLOOR, Creep.MILD),
        Species("gecko", Move.CRAWL, Creep.MILD),
        Species("frog", Move.HOP, Creep.MILD),
        Species("snail", Move.CRAWL, Creep.MILD),
        Species("moth", Move.FLUTTER, Creep.MILD, group = true),
        Species("pigeon", Move.FLOOR, Creep.MILD, group = true),
        Species("ladybug", Move.CRAWL, Creep.MILD, group = true),
        Species("rat", Move.FLOOR, Creep.CREEPY),
        Species("cockroach", Move.CRAWL, Creep.CREEPY, group = true),
        Species("mantis", Move.FLOOR, Creep.CREEPY),
        Species("huntsman", Move.CRAWL, Creep.CREEPY, spider = true),
        Species("crow", Move.FLOOR, Creep.CREEPY),
        Species("bat", Move.SWOOP, Creep.CREEPY, group = true),
        Species("centipede", Move.CRAWL, Creep.NIGHTMARE),
        Species("wolfspider", Move.CRAWL, Creep.NIGHTMARE, spider = true),
        Species("scorpion", Move.CRAWL, Creep.NIGHTMARE),
        Species("hornet", Move.HOVER, Creep.NIGHTMARE),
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
