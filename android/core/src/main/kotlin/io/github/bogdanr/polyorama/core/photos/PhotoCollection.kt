package io.github.bogdanr.polyorama.core.photos

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Calendar
import java.util.TimeZone

/**
 * A saved set of subjects for the photo apps (photo gallery plan v1 D3, 1.1): Immich people,
 * how they combine, optional filters. Up to [PhotoBook.MAX] of them, in slots `c1`..`c8` (the
 * gallery scene's `collection` setting picks a slot; `all` = the whole library).
 *
 * Ids are Immich UUIDs. Names of people are never stored here: the web UI shows them live from
 * the server, so the cluster document carries only opaque ids and the collection's own name.
 */
data class PhotoCollection(
    val slot: String,
    val name: String,
    val people: List<String>,
    val mode: Mode = Mode.ANY,
    val favorites: Boolean = false,
    val album: String? = null,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    /** Only photos taken within [OnThisDay.DAYS] days of today's date, in earlier years. */
    val onThisDay: Boolean = false,
) {
    /** ANY = photos with at least one of [people] (union); ALL = photos with all of them together. */
    enum class Mode { ANY, ALL }

    /**
     * The server searches to run: Immich's `personIds` means "all of them", so ANY is one search
     * per person, united by the caller ([PhotoSelection.union]). Every search is frozen at [before]
     * (ISO-8601) so all walls see the same list even while new photos arrive.
     */
    fun queries(before: String): List<Query> {
        val after = yearFrom?.let { "${it.toString().padStart(4, '0')}-01-01T00:00:00.000Z" }
        val until = yearTo?.let { "${(it + 1).toString().padStart(4, '0')}-01-01T00:00:00.000Z" }
        val end = listOfNotNull(until, before).minOrNull()!!
        val groups = if (mode == Mode.ALL || people.size <= 1) listOf(people) else people.map { listOf(it) }
        return groups.map { Query(it, favorites, album, after, end) }
    }

    /** One `POST /api/search/metadata` body's filters (type IMAGE, visible only: added by the client). */
    data class Query(
        val personIds: List<String>,
        val favorites: Boolean,
        val album: String?,
        val takenAfter: String?,
        val takenBefore: String,
    )
}

/** Everything the photo apps share in the cluster document (key [KEY]). */
data class PhotoBook(
    val collections: List<PhotoCollection> = emptyList(),
    /** People never shown (whatever the collection), e.g. an ex-partner. */
    val excludePeople: List<String> = emptyList(),
    /** An album never shown ("Hidden"). */
    val excludeAlbum: String? = null,
) {
    fun slot(slot: String): PhotoCollection? = collections.firstOrNull { it.slot == slot }

    companion object {
        const val KEY = "photos.collections"
        const val MAX = 8
        const val MAX_PEOPLE = 10
        const val MAX_EXCLUDE = 20
        const val NAME_MAX = 40
        val SLOTS = (1..MAX).map { "c$it" }
        private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        fun isId(s: String) = s.matches(UUID)

        /** Why [b] can't be stored, or null if it is fine. */
        fun check(b: PhotoBook): String? {
            if (b.collections.size > MAX) return "at most $MAX collections"
            val seen = HashSet<String>()
            for (c in b.collections) {
                if (c.slot !in SLOTS) return "slot must be one of ${SLOTS.joinToString(",")}"
                if (!seen.add(c.slot)) return "slot ${c.slot} used twice"
                if (c.name.isBlank() || c.name.length > NAME_MAX || c.name.any { it < ' ' }) return "${c.slot}: name 1..$NAME_MAX characters"
                if (c.people.isEmpty() || c.people.size > MAX_PEOPLE) return "${c.slot}: 1..$MAX_PEOPLE people"
                if (c.people.any { !isId(it) }) return "${c.slot}: people are Immich person ids"
                if (c.people.toSet().size != c.people.size) return "${c.slot}: a person is listed twice"
                if (c.album != null && !isId(c.album)) return "${c.slot}: album is an Immich album id"
                for (y in listOfNotNull(c.yearFrom, c.yearTo)) if (y !in 1900..2100) return "${c.slot}: years 1900..2100"
                if (c.yearFrom != null && c.yearTo != null && c.yearFrom > c.yearTo) return "${c.slot}: year_from after year_to"
            }
            if (b.excludePeople.size > MAX_EXCLUDE || b.excludePeople.any { !isId(it) }) return "exclude: up to $MAX_EXCLUDE person ids"
            if (b.excludeAlbum != null && !isId(b.excludeAlbum)) return "exclude_album is an Immich album id"
            return null
        }

        /**
         * Text form, one line per item, each a urlencoded `k=v&...` record:
         * `photos 1`, `coll slot=c1&name=…&mode=any&people=<id>,<id>[&fav=1][&album=][&from=][&to=][&otd=1]`,
         * `exclude people=<id>,…[&album=]`.
         */
        fun encode(b: PhotoBook): String = buildString {
            append("photos 1\n")
            for (c in b.collections.sortedBy { it.slot }) {
                val f = linkedMapOf("slot" to c.slot, "name" to c.name, "mode" to c.mode.name.lowercase(),
                    "people" to c.people.joinToString(","))
                if (c.favorites) f["fav"] = "1"
                c.album?.let { f["album"] = it }
                c.yearFrom?.let { f["from"] = it.toString() }
                c.yearTo?.let { f["to"] = it.toString() }
                if (c.onThisDay) f["otd"] = "1"
                append("coll ").append(rec(f)).append('\n')
            }
            if (b.excludePeople.isNotEmpty() || b.excludeAlbum != null) {
                val f = linkedMapOf("people" to b.excludePeople.joinToString(","))
                b.excludeAlbum?.let { f["album"] = it }
                append("exclude ").append(rec(f)).append('\n')
            }
        }

        /** Null if [text] is not a valid book (corrupt entry, newer format): keep what we have. */
        fun decode(text: String?): PhotoBook? {
            if (text.isNullOrBlank()) return PhotoBook()
            return try {
                val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (lines.firstOrNull() != "photos 1") return null
                val cs = ArrayList<PhotoCollection>()
                var ex = emptyList<String>()
                var exAlbum: String? = null
                for (l in lines.drop(1)) {
                    val kind = l.substringBefore(' ')
                    val f = unrec(l.substringAfter(' ', ""))
                    when (kind) {
                        "coll" -> cs += fromFields(f) ?: return null
                        "exclude" -> { ex = ids(f["people"]); exAlbum = f["album"]?.ifEmpty { null } }
                        else -> {} // a newer member's extra line: ignore
                    }
                }
                PhotoBook(cs, ex, exAlbum).takeIf { check(it) == null }
            } catch (e: RuntimeException) {
                null
            }
        }

        /** A collection from API fields (`slot,name,mode,people,fav,album,from,to,otd`), or null. */
        fun fromFields(f: Map<String, String>): PhotoCollection? {
            val mode = when (f["mode"]?.lowercase() ?: "any") { "any", "or" -> PhotoCollection.Mode.ANY; "all", "and" -> PhotoCollection.Mode.ALL; else -> return null }
            fun year(k: String) = f[k]?.trim()?.takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: return null }
            return PhotoCollection(
                slot = f["slot"]?.trim() ?: return null,
                name = f["name"]?.trim() ?: return null,
                people = ids(f["people"]),
                mode = mode,
                favorites = bool(f["fav"]),
                album = f["album"]?.trim()?.ifEmpty { null },
                yearFrom = year("from"),
                yearTo = year("to"),
                onThisDay = bool(f["otd"]),
            )
        }

        fun ids(s: String?): List<String> = s.orEmpty().split(',', ' ').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

        private fun bool(s: String?) = s?.lowercase() in setOf("1", "true", "on", "yes")

        private fun rec(f: Map<String, String>) = f.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }

        private fun unrec(s: String): Map<String, String> = s.split('&').filter { it.isNotEmpty() }.associate {
            dec(it.substringBefore('=')) to dec(it.substringAfter('=', ""))
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
    }
}

/** "Pe vremea asta": photos from around today's date in earlier years (v1 D3). */
object OnThisDay {
    const val DAYS = 7

    /**
     * True if [localDateTime] (Immich `localDateTime`, `YYYY-MM-DD…`) is within [DAYS] days of
     * [todayMs]'s month/day (in [tz]) and in an earlier year. Wraps around the new year.
     */
    fun matches(localDateTime: String?, todayMs: Long, tz: TimeZone = TimeZone.getDefault()): Boolean {
        val s = localDateTime ?: return false
        if (s.length < 10) return false
        val y = s.substring(0, 4).toIntOrNull() ?: return false
        val m = s.substring(5, 7).toIntOrNull() ?: return false
        val d = s.substring(8, 10).toIntOrNull() ?: return false
        val now = Calendar.getInstance(tz).apply { timeInMillis = todayMs }
        if (y >= now.get(Calendar.YEAR)) return false
        val doyNow = dayOfYear(now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))
        val doy = dayOfYear(m, d)
        val diff = Math.abs(doy - doyNow)
        return minOf(diff, 365 - diff) <= DAYS
    }

    /** Day of a 365-day year (29 Feb counts as 28 Feb), so every year compares the same. */
    private fun dayOfYear(month: Int, day: Int): Int {
        val starts = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
        return starts[(month - 1).coerceIn(0, 11)] + minOf(day, if (month == 2) 28 else 31)
    }
}
