package io.github.bogdanr.polyorama.core.scene

/**
 * The room's favourites (phone UI plan v5, E): anything the walls can show, one ordered list for
 * every phone, the web UI and the walls (cluster setting `favourites`, newest first).
 *
 * A favourite is a ref: `item:<catalog id>` (scene, game, app slot, video, instrument),
 * `art:<collection slot>` or `visual:<preset file>`. Music visuals keep their own truth in
 * `music_favs` (the wall's music "favourites" group reads it), so for `visual:` refs this list
 * only remembers the position: [merged] drops a visual that is no longer in `music_favs` and
 * appends one that was starred elsewhere (the wall's music picker, an older phone).
 */
object Favourites {
    const val SEP = '|'
    const val ITEM = "item:"
    const val ART = "art:"
    const val VISUAL = "visual:"
    /** The setting holds at most this many refs (and [MAX_CHARS], its registry limit). */
    const val MAX = 60
    const val MAX_CHARS = 4000

    fun valid(ref: String): Boolean = SEP !in ref && ref.none { it < ' ' } &&
        listOf(ITEM, ART, VISUAL).any { ref.startsWith(it) && ref.length > it.length && ref.length <= 400 }

    fun parse(v: String?): List<String> = v.orEmpty().split(SEP).map { it.trim() }.filter { valid(it) }.distinct()

    /** The setting's value for [refs]: newest first, at most [MAX] refs and [MAX_CHARS] characters. */
    fun format(refs: List<String>): String {
        val keep = refs.filter { valid(it) }.distinct().take(MAX).toMutableList()
        while (keep.isNotEmpty() && keep.joinToString(SEP.toString()).length > MAX_CHARS) keep.removeAt(keep.size - 1)
        return keep.joinToString(SEP.toString())
    }

    /** [refs] with [ref] added at the front ([on]) or removed. */
    fun toggle(refs: List<String>, ref: String, on: Boolean): List<String> {
        val rest = refs.filter { it != ref }
        return if (on) listOf(ref) + rest else rest
    }

    /** The list a client sees: [order]'s refs, visuals only while in [musicFavs], the other starred visuals after. */
    fun merged(order: List<String>, musicFavs: Set<String>): List<String> {
        val out = order.filter { !it.startsWith(VISUAL) || it.removePrefix(VISUAL) in musicFavs }.toMutableList()
        for (f in musicFavs.sorted()) if ("$VISUAL$f" !in out) out += "$VISUAL$f"
        return out
    }
}
