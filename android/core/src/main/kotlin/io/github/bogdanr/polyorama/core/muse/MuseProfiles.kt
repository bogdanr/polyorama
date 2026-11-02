package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.mood.MiniJson

/** Someone who wears the band (Muse plan v2): their history is kept under [id]. */
data class MuseProfile(
    val id: String, val name: String, val accent: Int, val length: MuseRelax.Length = MuseRelax.Length.ADAPTIVE,
    /** Unwind's look: ferrofluid or ink ([FerroRing.Look]). */
    val look: FerroRing.Look = FerroRing.Look.FERRO,
)

/** One finished session of a Muse app ([app] = "unwind"); NaN = not measured. */
data class MuseSession(
    val profile: String, val app: String, val startMs: Long, val durS: Double, val end: String,
    val hrStart: Double = Double.NaN, val hrEnd: Double = Double.NaN, val tensionDrop: Double = Double.NaN,
    val syncMin: Double = 0.0, val deepMin: Double = 0.0, val relaxedMin: Double = 0.0, val score: Double = Double.NaN,
    /** Unwind's logogram: [angle, kind, size] per mark ([FerroRing.marksList]). */
    val marks: List<List<Double>> = emptyList(),
)

/**
 * The profiles and their history (Muse plan v2, MU3): plain JSON, kept by the agent in
 * `files/muse_profiles.json` (the list) and `files/muse_sessions.jsonl` (one session per line).
 * Guest ([GUEST]) is always offered and never saved.
 */
object MuseProfiles {
    const val GUEST = "guest"
    const val NAME_MAX = 24
    const val MAX = 12

    data class Book(val profiles: List<MuseProfile> = emptyList(), val last: String? = null) {
        fun byId(id: String?) = profiles.firstOrNull { it.id == id }
    }

    class Refused(msg: String) : Exception(msg)

    fun parse(text: String?): Book {
        if (text.isNullOrBlank()) return Book()
        val o = try { MiniJson.obj(text) } catch (_: MiniJson.Error) { return Book() }
        val ps = (o["profiles"] as? List<*>).orEmpty().mapNotNull { p ->
            val m = p as? Map<*, *> ?: return@mapNotNull null
            val id = m["id"] as? String ?: return@mapNotNull null
            val name = m["name"] as? String ?: return@mapNotNull null
            MuseProfile(id, name, ((m["accent"] as? Double) ?: 0.0).toInt().mod(ACCENTS), MuseRelax.Length.of(m["length"] as? String),
                FerroRing.Look.of(m["look"] as? String))
        }
        return Book(ps, o["last"] as? String)
    }

    fun write(b: Book): String = MiniJson.write(linkedMapOf(
        "profiles" to b.profiles.map { linkedMapOf("id" to it.id, "name" to it.name, "accent" to it.accent, "length" to it.length.id, "look" to it.look.id) },
        "last" to b.last,
    ))

    /** A clean name, or [Refused] with why. */
    fun cleanName(b: Book, name: String?, except: String? = null): String {
        val n = name.orEmpty().replace(Regex("\\s+"), " ").trim()
        if (n.isEmpty()) throw Refused("name is empty")
        if (n.length > NAME_MAX) throw Refused("name is longer than $NAME_MAX characters")
        if (n.equals("guest", ignoreCase = true)) throw Refused("Guest is taken")
        if (b.profiles.any { it.id != except && it.name.equals(n, ignoreCase = true) }) throw Refused("$n exists already")
        return n
    }

    fun add(b: Book, name: String?, accent: Int? = null): Pair<Book, MuseProfile> {
        if (b.profiles.size >= MAX) throw Refused("at most $MAX profiles")
        val n = cleanName(b, name)
        val used = b.profiles.map { it.accent }.toSet()
        val a = accent?.mod(ACCENTS) ?: (0 until ACCENTS).firstOrNull { it !in used } ?: (b.profiles.size % ACCENTS)
        var k = b.profiles.size + 1
        while (b.profiles.any { it.id == "p$k" }) k++
        val p = MuseProfile("p$k", n, a)
        return b.copy(profiles = b.profiles + p) to p
    }

    fun update(b: Book, id: String, f: (MuseProfile) -> MuseProfile): Book {
        if (b.byId(id) == null) throw Refused("no profile $id")
        return b.copy(profiles = b.profiles.map { if (it.id == id) f(it) else it })
    }

    fun rename(b: Book, id: String, name: String?) = update(b, id) { it.copy(name = cleanName(b, name, except = id)) }

    fun delete(b: Book, id: String): Book {
        if (b.byId(id) == null) throw Refused("no profile $id")
        return b.copy(profiles = b.profiles.filter { it.id != id }, last = if (b.last == id) null else b.last)
    }

    fun sessionLine(s: MuseSession): String = MiniJson.write(linkedMapOf(
        "profile" to s.profile, "app" to s.app, "start" to s.startMs.toDouble(), "dur_s" to r(s.durS), "end" to s.end,
        "hr_start" to r(s.hrStart), "hr_end" to r(s.hrEnd), "tension_drop" to r(s.tensionDrop, 100.0),
        "sync_min" to r(s.syncMin), "deep_min" to r(s.deepMin), "relaxed_min" to r(s.relaxedMin), "score" to r(s.score),
        "marks" to s.marks,
    ))

    fun parseSession(line: String): MuseSession? {
        val m = try { MiniJson.obj(line) } catch (_: MiniJson.Error) { return null }
        fun d(k: String) = (m[k] as? Double) ?: Double.NaN
        return MuseSession(
            m["profile"] as? String ?: return null, m["app"] as? String ?: "unwind", d("start").toLong(), d("dur_s"),
            m["end"] as? String ?: "stopped", d("hr_start"), d("hr_end"), d("tension_drop"),
            d("sync_min").orZero(), d("deep_min").orZero(), d("relaxed_min").orZero(), d("score"),
            (m["marks"] as? List<*>).orEmpty().mapNotNull { mk -> (mk as? List<*>)?.mapNotNull { it as? Double }?.takeIf { it.size == 3 } },
        )
    }

    private fun Double.orZero() = if (isNaN()) 0.0 else this
    private fun r(v: Double, k: Double = 10.0) = if (v.isNaN() || v.isInfinite()) null else Math.round(v * k) / k

    /** Accents a profile can take (Design.accent 0..5: cyan, amber, magenta, lime, violet, blue). */
    const val ACCENTS = 6
}
