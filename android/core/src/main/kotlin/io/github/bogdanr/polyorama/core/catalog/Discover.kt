package io.github.bogdanr.polyorama.core.catalog

/**
 * What could join this home's menu (owner 2026-12-24: hide what can't be used, "but the users should be somehow
 * allowed to discover that it's possible to make them available"): the hidden faces, by what brings them.
 * Not told here: the entity (no good way to set it up yet) and content still in test.
 */
object Discover {
    enum class Way { KINECT, HEADBAND, PHOTOS, SEASON }

    /** [items]: face ids in the catalogue's order; [season]: when they come, for [Way.SEASON]. */
    data class Group(val way: Way, val items: List<String>, val season: Season? = null)

    /** The groups of a menu that leaves out [hide]; empty = everything is there already. */
    fun groups(hide: Set<String>, epochMs: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): List<Group> {
        val out = Catalog.builtIn.filter { it.id in hide && it.id !in Catalog.INSIDE && !Catalog.r18(it) }
        fun of(way: Way, f: (Face) -> Boolean) = Group(way, out.filter(f).map { it.id })
        return (listOf(
            of(Way.KINECT) { it.kinect == Need.REQUIRED },
            of(Way.HEADBAND) { it.headband == Need.REQUIRED },
            of(Way.PHOTOS) { it.id == Catalog.CONSTELLATION },
        ) + out.filter { it.season?.has(epochMs, tz) == false }.groupBy { it.season }
            .map { (s, f) -> Group(Way.SEASON, f.map { it.id }, s) }).filter { it.items.isNotEmpty() }
    }
}
