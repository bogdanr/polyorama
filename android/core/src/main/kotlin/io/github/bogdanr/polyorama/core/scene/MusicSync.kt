package io.github.bogdanr.polyorama.core.scene

/**
 * The same music visual on every wall (plan kinect-instruments-v5 M1.2) without any extra message:
 * every wall derives it from the shared scene state ([Scenes.MUSIC]: seed, start time, `change`)
 * and the cluster's show clock.
 *
 * The presets are put in one order that only depends on their names ([order]); visual number k of
 * that order shows in time slot `(now - t0) / period`, at `seed + slot`. Next / previous restart the
 * scene with the seed one step further ([step]): every wall sees the new state and switches together.
 * Walls with different preset files show different visuals (same index, other list): copy the
 * same set to every unit.
 */
object MusicSync {
    /**
     * Moods of a visual (M1.3, owner 2026-10-17: "piano → calm, techno → energetic"), from the
     * unit's preset catalogue ([parseCatalog]). Visuals without one count as [FLOW].
     */
    const val CALM = "calm"
    const val FLOW = "flow"
    const val ENERGETIC = "energetic"
    /** Mostly-black visuals (owner 2026-10-18: "VERY interesting for our projectors"). */
    const val DARK = "dark"
    /**
     * Visuals that flash more than 3 times a second (photosensitive-epilepsy threshold). Owner
     * 2026-10-18: kept, but only in a group of their own: they never take turns in [ALL] or another
     * mood, only when this group (or a favourite) is chosen on purpose.
     */
    const val STROBE = "strobe"
    // New moods go at the end: the scene's `group` setting is stored as an index into GROUPS.
    val MOODS = listOf(CALM, FLOW, ENERGETIC, DARK, STROBE)

    /** The `group` setting of [Scenes.MUSIC]: which visuals take turns. */
    const val ALL = "all"
    const val FAVS = "favs"
    val GROUPS = listOf(ALL, FAVS) + MOODS

    /** One visual of the unit's set: its file (relative to the preset dir), title and mood. */
    data class Visual(val file: String, val title: String, val mood: String)

    /**
     * The preset catalogue `catalog.tsv` next to the presets (made on the host by the curation, M0.7):
     * one line per visual, `file<TAB>mood<TAB>title`; `#` comments. Unknown moods read as [FLOW].
     * Returns file -> (mood, title).
     */
    fun parseCatalog(text: String): Map<String, Pair<String, String>> = text.lineSequence()
        .map { it.trimEnd('\r') }
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .mapNotNull { line ->
            val f = line.split('\t')
            val file = f[0].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val mood = f.getOrNull(1)?.trim()?.lowercase().takeIf { it in MOODS } ?: FLOW
            file to (mood to (f.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() } ?: titleOf(file)))
        }.toMap()

    /**
     * [text] (a `catalog.tsv`) with [file] in [mood]: its line rewritten (title kept), or added at the
     * end. Comments and other lines stay as they are, so the curation's notes survive an edit.
     */
    fun withMood(text: String?, file: String, mood: String): String {
        require(mood in MOODS) { "mood: ${MOODS.joinToString("|")}" }
        require(file.isNotBlank() && '\t' !in file && '\n' !in file) { "file: a visual's file name" }
        val lines = text.orEmpty().lines().dropLastWhile { it.isEmpty() }.toMutableList()
        val i = lines.indexOfFirst { !it.startsWith("#") && it.split('\t').firstOrNull()?.trim() == file }
        if (i >= 0) {
            val f = lines[i].trimEnd('\r').split('\t')
            lines[i] = listOf(file, mood, f.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() } ?: titleOf(file)).joinToString("\t")
        } else lines += listOf(file, mood, titleOf(file)).joinToString("\t")
        return lines.joinToString("\n") + "\n"
    }

    /** A readable title from a file name: `03_Fractal_tunnel.milk` -> "Fractal tunnel". */
    fun titleOf(file: String): String {
        val base = file.substringAfterLast('/').substringBeforeLast('.')
        val words = base.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        return words.replace(Regex("^\\d+\\s+"), "").ifEmpty { words }
    }

    /** The visuals of [files] with the catalogue's mood and title (or the defaults). */
    fun visuals(files: Collection<String>, catalog: Map<String, Pair<String, String>>): List<Visual> =
        files.distinct().sorted().map { f -> catalog[f]?.let { Visual(f, it.second, it.first) } ?: Visual(f, titleOf(f), FLOW) }

    /** The favourites setting (`music_favs`, cluster): file names joined by [FAV_SEP]. */
    const val FAV_SEP = '|'
    fun parseFavs(v: String?): Set<String> = v.orEmpty().split(FAV_SEP).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    fun favsValue(favs: Collection<String>): String = favs.filter { FAV_SEP !in it }.distinct().sorted().joinToString(FAV_SEP.toString())

    /** The files of [group] in the shared order; an empty group (no favourites yet) falls back to all. */
    fun groupFiles(all: List<Visual>, group: String, favs: Set<String>): List<String> {
        val pick = when (group) {
            FAVS -> all.filter { it.file in favs }
            in MOODS -> all.filter { it.mood == group }
            else -> all.filter { it.mood != STROBE }
        }
        val safe = all.filter { it.mood != STROBE }.ifEmpty { all }
        return order((pick.ifEmpty { safe }).map { it.file })
    }

    /**
     * The seed that shows [file] right after a restart of the scene with [group] (slot 0 = the seed
     * itself), or null if the file isn't in that group's list.
     */
    fun seedFor(list: List<String>, file: String): Long? = list.indexOf(file).takeIf { it >= 0 }?.toLong()

    /** How long one visual stays for a `change` option; 0 = until someone changes it. */
    fun periodMs(change: String): Long = when (change) {
        "never" -> 0L
        "rare" -> 60_000L
        "often" -> 15_000L
        else -> 30_000L
    }

    fun periodMs(params: List<Int>): Long = periodMs(Scenes.MUSIC.option(params, "change"))

    /** The time slot at [nowMs] of a scene started at [t0Ms]. */
    fun slot(t0Ms: Long, nowMs: Long, periodMs: Long): Long =
        if (periodMs <= 0 || nowMs <= t0Ms) 0L else (nowMs - t0Ms) / periodMs

    /** The visual (index into [order]'s list of [n]) to show; -1 without presets. */
    fun index(seed: Long, t0Ms: Long, nowMs: Long, periodMs: Long, n: Int): Int =
        if (n <= 0) -1 else Math.floorMod(seed + slot(t0Ms, nowMs, periodMs), n.toLong()).toInt()

    /** When the visual changes next (show clock), or null while it holds. */
    fun nextSwitchMs(t0Ms: Long, nowMs: Long, periodMs: Long): Long? =
        if (periodMs <= 0) null else t0Ms + (slot(t0Ms, nowMs, periodMs) + 1) * periodMs

    /** The seed of a restart at [nowMs] that shows the visual [d] steps from the current one. */
    fun step(seed: Long, t0Ms: Long, nowMs: Long, periodMs: Long, d: Int): Long =
        (seed + slot(t0Ms, nowMs, periodMs) + d) and 0xFFFF_FFFFL

    /**
     * One order for a set of preset names, the same on every unit holding the same names: sorted,
     * then shuffled with a seed made of the names (String.hashCode and java.util.Random are both
     * specified, so every JVM agrees). Not alphabetical, so neighbours in the list aren't all alike.
     */
    fun order(names: Collection<String>): List<String> {
        val sorted = names.distinct().sorted()
        val rnd = java.util.Random(sorted.joinToString("\n").hashCode().toLong())
        return sorted.toMutableList().also { java.util.Collections.shuffle(it, rnd) }
    }
}
