package io.github.bogdanr.polyorama.core.journey

/**
 * Which photos tell the story (life journey plan v4, S2/1.2). Pure and deterministic: every wall
 * runs it on the same frozen list (photo gallery F2) and gets the same timeline and side material.
 */
data class JPhoto(
    val id: String,
    /** Local wall-clock time as if it were UTC (Immich `localDateTime`), see [Choice.localMs]. */
    val timeMs: Long,
    /** The chosen people seen in this photo (ANY = one search per person: known for free, F3). */
    val people: Set<String>,
    val favorite: Boolean = false,
    /** 0..1: how clear the faces are (largest face area share); 0 if unknown. */
    val face: Float = 0f,
)

/** Why a photo is on the timeline; decides its hold range (S3). */
enum class Kind { BURST, ORDINARY, SLOW, FIRST, BIG }

data class Moment(
    val photo: JPhoto,
    val kind: Kind,
    /** People seen here for the first time on the timeline (their name appears, a star is born). */
    val newPeople: List<String> = emptyList(),
    /** Same non-negative number for the photos of one burst (one busy day), else -1. */
    val burst: Int = -1,
    /** Must stay even if the song is short (oldest, newest, firsts, together, big). */
    val must: Boolean = false,
)

data class Journey(
    /** The timeline, oldest to newest. */
    val moments: List<Moment>,
    /** Photos not on the timeline, by year (the side walls' galaxies, S5). */
    val sides: Map<Int, List<String>>,
    /** Index in [moments] of the big moment (-1 if the timeline is empty). */
    val big: Int,
    /** Other photos of the big moment's day (or of everyone together) for the side bloom. */
    val bloom: List<String>,
    /** Photos per year in the whole collection (galaxy brightness). */
    val perYear: Map<Int, Int>,
)

object Choice {
    /** A day with at least this many photos is an event (a burst on the timeline). */
    const val EVENT_PHOTOS = 4
    const val BURST_MAX = 5
    const val BLOOM_MAX = 4
    private const val DAY_MS = 86_400_000L
    /** A gap this long before a photo makes it a slow moment (S3). */
    const val LONG_GAP_MS = 300L * DAY_MS

    /** How many photos fit in a song of [songMs] (S2): one per ~11.5 s (hold + flight), at least 3. */
    fun fit(songMs: Long): Int = ((songMs - Rhythm.INTRO_MS - Rhythm.ENDING_MS) / PER_PHOTO_MS).toInt().coerceIn(3, 400)

    /** Average hold + flight per photo (owner 2026-10-18: slower; was 7.5 s). */
    const val PER_PHOTO_MS = 11_500L

    /** Immich `localDateTime` (`YYYY-MM-DDTHH:MM:SS…`) as UTC epoch ms of the same wall time; null if unreadable. */
    fun localMs(s: String?): Long? {
        if (s == null || s.length < 10) return null
        return try {
            val y = s.substring(0, 4).toInt(); val mo = s.substring(5, 7).toInt(); val d = s.substring(8, 10).toInt()
            fun part(a: Int, b: Int) = if (s.length >= b) s.substring(a, b).toIntOrNull() ?: 0 else 0
            val h = part(11, 13); val mi = part(14, 16); val se = part(17, 19)
            if (mo !in 1..12 || d !in 1..31) return null
            java.time.LocalDateTime.of(y, mo, d, h, mi, se).toEpochSecond(java.time.ZoneOffset.UTC) * 1000
        } catch (e: Exception) {
            null
        }
    }

    fun year(ms: Long): Int = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).year
    fun day(ms: Long): Long = Math.floorDiv(ms, DAY_MS)

    /**
     * Chooses up to [count] photos of [photos] for [people] (S2): always the oldest, the newest,
     * each person's first photo and the first photo of all of them together; favourites spread
     * out; then the busiest days spread over the years (clearest faces first), then single photos
     * evenly in time. The big moment is picked in the 55–85 % part of the timeline. Ties are
     * broken by id, so the result needs no seed.
     */
    fun choose(photos: List<JPhoto>, people: List<String>, count: Int): Journey {
        val all = photos.distinctBy { it.id }.sortedWith(compareBy({ it.timeMs }, { it.id }))
        val perYear = all.groupingBy { year(it.timeMs) }.eachCount().toSortedMap()
        if (all.isEmpty() || count <= 0) return Journey(emptyList(), emptyMap(), -1, emptyList(), perYear)

        val chosen = LinkedHashMap<String, Boolean>() // id -> must
        fun take(p: JPhoto?, must: Boolean) { if (p != null && (must || chosen.size < count)) chosen[p.id] = (chosen[p.id] ?: false) || must }

        take(all.first(), true)
        take(all.last(), true)
        for (person in people) take(all.firstOrNull { person in it.people }, true)
        val together = if (people.size > 1) all.filter { it.people.containsAll(people) } else emptyList()
        take(together.firstOrNull(), true)

        val byDay = all.groupBy { day(it.timeMs) }
        val events = byDay.filter { it.value.size >= EVENT_PHOTOS }

        // Favourites: at most a sixth of the timeline, evenly spread in time.
        val favs = all.filter { it.favorite && it.id !in chosen }
        for (p in spread(favs, count / 6)) take(p, false)

        // Busy days, spread over the years: the biggest day first, a year that already has a
        // burst counts less each time (size / (1 + 2·bursts that year)). Bursts of 2..5 photos.
        var budget = ((count - chosen.size) / 2).coerceAtLeast(0)
        val burstOf = HashMap<String, Int>()
        var burstNo = 0
        val inYear = HashMap<Int, Int>()
        val left = events.entries.sortedBy { it.key }.toMutableList()
        while (budget >= 2 && chosen.size + 2 <= count && left.isNotEmpty()) {
            val e = left.maxWithOrNull(compareBy<Map.Entry<Long, List<JPhoto>>>(
                { it.value.size.toDouble() / (1 + 2 * (inYear[year(it.key * DAY_MS)] ?: 0)) }, { -it.key }))!!
            left.remove(e)
            val n = minOf(BURST_MAX, budget, 2 + (e.value.size - EVENT_PHOTOS) / 6, count - chosen.size)
            val pick = e.value.filter { it.id !in chosen }.sortedWith(compareBy({ -it.face }, { it.id })).take(n).sortedBy { it.timeMs }
            if (pick.size < 2) continue
            for (p in pick) { take(p, false); burstOf[p.id] = burstNo }
            burstNo++
            budget -= pick.size
            inYear.merge(year(e.key * DAY_MS), 1, Int::plus)
        }

        // Every year at least once (the fullest years first), so no year of the story is missing.
        val shown = chosen.keys.mapTo(HashSet()) { id -> year(all.first { it.id == id }.timeMs) }
        val missing = all.groupBy { year(it.timeMs) }.filterKeys { it !in shown }.entries.sortedWith(compareBy({ -it.value.size }, { it.key }))
        for ((_, ps) in missing) {
            if (chosen.size >= count) break
            take(ps.maxWithOrNull(compareBy<JPhoto>({ it.face }, { if (it.favorite) 1 else 0 }).thenByDescending { it.id }), false)
        }

        // The rest: single photos evenly in time, clearest face of their stretch.
        val restN = count - chosen.size
        if (restN > 0) {
            val pool = all.filter { it.id !in chosen }
            if (pool.isNotEmpty()) {
                val step = pool.size.toDouble() / restN
                for (k in 0 until restN) {
                    val a = (k * step).toInt(); val b = minOf(pool.size, maxOf(a + 1, ((k + 1) * step).toInt()))
                    take(pool.subList(a, b).maxWithOrNull(compareBy<JPhoto>({ it.face }, { if (it.favorite) 1 else 0 }).thenByDescending { it.id }), false)
                }
            }
        }

        val line = all.filter { it.id in chosen }
        // A burst cut down to one photo by the order above is just an ordinary photo.
        val burstSize = line.mapNotNull { burstOf[it.id] }.groupingBy { it }.eachCount()

        // The big moment: in 55–85 % of the timeline; together+favourite > together > favourite > biggest day.
        val lo = (line.size * 0.55).toInt(); val hi = maxOf(lo, (line.size * 0.85).toInt().coerceAtMost(line.size - 1))
        val bigIdx = if (line.size < 3) line.size - 1 else (lo..hi).maxWithOrNull(compareBy<Int>(
            { i -> val p = line[i]; val all2 = people.size > 1 && p.people.containsAll(people); (if (all2 && p.favorite) 4 else 0) + (if (all2) 2 else 0) + (if (p.favorite) 1 else 0) },
            { i -> byDay[day(line[i].timeMs)]!!.size },
            { i -> line[i].face },
            { i -> -Math.abs(i - (line.size * 0.7)).toFloat() },
        ))!!

        val seen = HashSet<String>()
        val moments = line.mapIndexed { i, p ->
            val fresh = people.filter { it in p.people && it !in seen }
            seen += fresh
            val gap = if (i == 0) 0L else p.timeMs - line[i - 1].timeMs
            val b = burstOf[p.id]?.takeIf { (burstSize[it] ?: 0) >= 2 } ?: -1
            val kind = when {
                i == bigIdx -> Kind.BIG
                fresh.isNotEmpty() && i > 0 -> Kind.FIRST
                i == 0 -> Kind.FIRST
                b >= 0 -> Kind.BURST
                p.favorite || gap >= LONG_GAP_MS -> Kind.SLOW
                else -> Kind.ORDINARY
            }
            Moment(p, kind, fresh, if (kind == Kind.BURST) b else -1, chosen[p.id] == true || i == bigIdx)
        }

        val big = moments[bigIdx].photo
        val bloomPool = if (people.size > 1 && big.people.containsAll(people)) together.filter { day(it.timeMs) == day(big.timeMs) }.ifEmpty { together }
        else byDay[day(big.timeMs)]!!
        val bloom = bloomPool.filter { it.id != big.id && it.id !in chosen }
            .sortedWith(compareBy({ -it.face }, { Math.abs(it.timeMs - big.timeMs) }, { it.id })).take(BLOOM_MAX).map { it.id }

        val sides = all.filter { it.id !in chosen && it.id !in bloom }.groupBy({ year(it.timeMs) }, { it.id }).toSortedMap()
        return Journey(moments, sides, bigIdx, bloom, perYear)
    }

    /** [n] items of [xs] (time-sorted) evenly spread. */
    private fun <T> spread(xs: List<T>, n: Int): List<T> {
        if (n <= 0 || xs.isEmpty()) return emptyList()
        if (n >= xs.size) return xs
        return (0 until n).map { xs[((it + 0.5) * xs.size / n).toInt().coerceAtMost(xs.size - 1)] }
    }
}
