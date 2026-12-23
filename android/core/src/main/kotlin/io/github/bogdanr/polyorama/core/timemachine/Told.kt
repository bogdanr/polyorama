package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.Rnd

/**
 * What the narrator has already told, so that nothing comes back soon (owner 2026-12-23: "să ai grijă să nu zici același
 * lucru prea des"). Every wall keeps it on its disk ([text], [load]) and marks what is said in the room whether or not it is the
 * one that speaks. What was never told comes first, then what was told longest ago. A choice, once made for a visit, stays
 * as it was made: the card, the voice and the walls that step back for it all ask the same thing many times.
 */
object Told {
    private val at = HashMap<String, Long>()
    private val chosen = object : LinkedHashMap<String, Any>(64, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Any>) = size > 200 }
    /** Changed since [text] was last asked for. */
    @Volatile var fresh = false
        private set

    @Synchronized fun said(id: String, ms: Long) { if (ms - (at[id] ?: 0L) > 30_000) { at[id] = ms; fresh = true } }

    /** [ids]' places in the order they should be told on the visit [visit]. */
    @Suppress("UNCHECKED_CAST")
    @Synchronized fun order(visit: String, ids: List<String>, seed: Long): List<Int> = chosen.getOrPut("o/$visit") {
        ids.indices.sortedWith(compareBy({ at[ids[it]] ?: 0L }, { Rnd.unit(seed, 900L, it.toLong()) }))
    } as List<Int>

    /** Which way of saying [line] to use at [moment] (null = what it would be now, without settling on it). */
    @Synchronized fun variant(moment: String?, line: String): String {
        fun pick(): String = (listOf(line) + (2..VARIANTS).map { "$line$it" } - DROPPED).minByOrNull { at[it] ?: 0L }!!
        return if (moment == null) pick() else chosen.getOrPut("v/$moment/$line") { pick() } as String
    }

    @Synchronized fun text(): String { fresh = false; return at.entries.joinToString("\n") { "${it.key} ${it.value}" } }
    @Synchronized fun load(text: String) {
        at.clear(); chosen.clear(); fresh = false
        for (l in text.lines()) { val p = l.split(' '); if (p.size == 2) at[p[0]] = p[1].toLongOrNull() ?: continue }
    }

    /** Every line of a mystery is recorded in so many ways: `id`, `id2`, `id3`. */
    const val VARIANTS = 3
    /** Recorded but no longer said: home is safe ("Suntem acasă. Sau... aproape."). */
    private val DROPPED = setOf("homea3")
}
