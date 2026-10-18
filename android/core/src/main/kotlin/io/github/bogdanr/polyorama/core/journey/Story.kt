package io.github.bogdanr.polyorama.core.journey

import io.github.bogdanr.polyorama.core.photos.PhotoBook
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * "Constelația" (life journey plan v4, S1/1.1): a story is only the people and a song link. The
 * app never plays the song itself (S0): it opens [SongLink.appUrl] in the music app on the hero
 * unit and follows the song's media session.
 */
data class SongLink(val kind: Kind, val id: String) {
    /** [QUIET]: no song at all, a silent clock of [quietMs] (tests, or a story told in silence). */
    enum class Kind { YOUTUBE, SPOTIFY, WEB, QUIET }

    /** Length of a [Kind.QUIET] story (its id is the length in seconds); null for real songs. */
    val quietMs: Long? get() = if (kind == Kind.QUIET) id.toLongOrNull()?.times(1000) else null

    /** The link handed to Android: a YouTube id goes to YouTube Music (Premium: no ads, background play). */
    fun appUrl(): String = when (kind) {
        Kind.YOUTUBE -> "https://music.youtube.com/watch?v=$id"
        Kind.SPOTIFY -> "https://open.spotify.com/track/$id"
        Kind.WEB -> id
        Kind.QUIET -> ""
    }

    /** The package expected to answer [appUrl] (null: any app may). */
    fun appPackage(): String? = when (kind) {
        Kind.YOUTUBE -> YT_MUSIC
        Kind.SPOTIFY -> SPOTIFY
        Kind.WEB, Kind.QUIET -> null
    }

    /** Stable key for remembering this song's length and loudness. */
    fun key(): String = when (kind) {
        Kind.YOUTUBE -> "yt:$id"
        Kind.SPOTIFY -> "sp:$id"
        Kind.WEB -> "web:$id"
        Kind.QUIET -> "quiet:$id"
    }

    companion object {
        const val YT_MUSIC = "com.google.android.apps.youtube.music"
        const val SPOTIFY = "com.spotify.music"
        private val YT_ID = Regex("^[A-Za-z0-9_-]{11}$")
        private val SP_ID = Regex("^[A-Za-z0-9]{22}$")

        /**
         * A pasted link (YouTube, YouTube Music, youtu.be, shorts, Spotify track URL/URI, or a
         * `yt:`/`sp:` key) to a [SongLink]; null if it is not a song link. Other http(s) links are
         * kept as [Kind.WEB] (any music app that claims them).
         */
        fun parse(text: String?): SongLink? {
            val s = text?.trim().orEmpty()
            if (s.isEmpty() || s.length > 500 || s.any { it <= ' ' }) return null
            if (s.startsWith("yt:")) return s.substring(3).takeIf { YT_ID.matches(it) }?.let { SongLink(Kind.YOUTUBE, it) }
            if (s.startsWith("sp:")) return s.substring(3).takeIf { SP_ID.matches(it) }?.let { SongLink(Kind.SPOTIFY, it) }
            if (s.startsWith("quiet:")) return quiet(s.substring(6).toLongOrNull()?.times(1000))
            if (s.startsWith("web:")) return parse(s.substring(4))?.takeIf { it.kind == Kind.WEB }
            if (s.startsWith("spotify:track:")) return s.removePrefix("spotify:track:").takeIf { SP_ID.matches(it) }?.let { SongLink(Kind.SPOTIFY, it) }
            if (YT_ID.matches(s)) return SongLink(Kind.YOUTUBE, s)
            val u = try { URI(if (s.contains("://")) s else "https://$s") } catch (e: Exception) { return null }
            val scheme = u.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = u.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
            val path = u.rawPath.orEmpty()
            val q = query(u.rawQuery)
            when (host) {
                "youtube.com", "music.youtube.com", "youtube-nocookie.com" -> {
                    val id = when {
                        path == "/watch" -> q["v"]
                        path.startsWith("/shorts/") || path.startsWith("/embed/") || path.startsWith("/live/") || path.startsWith("/v/") ->
                            path.split('/').getOrNull(2)
                        else -> null
                    }
                    return id?.takeIf { YT_ID.matches(it) }?.let { SongLink(Kind.YOUTUBE, it) }
                }
                "youtu.be" -> return path.removePrefix("/").substringBefore('/').takeIf { YT_ID.matches(it) }?.let { SongLink(Kind.YOUTUBE, it) }
                "open.spotify.com" -> {
                    // /track/<id> or /intl-xx/track/<id>
                    val parts = path.split('/').filter { it.isNotEmpty() }
                    val i = parts.indexOf("track")
                    return parts.getOrNull(i + 1)?.takeIf { i >= 0 && SP_ID.matches(it) }?.let { SongLink(Kind.SPOTIFY, it) }
                }
            }
            return SongLink(Kind.WEB, u.toString())
        }

        /** A silent story of [ms] (rounded to seconds, 30 s .. 20 min); null if out of range. */
        fun quiet(ms: Long?): SongLink? {
            val sec = (ms ?: return null) / 1000
            return if (sec in 30..1200) SongLink(Kind.QUIET, sec.toString()) else null
        }

        private fun query(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.contains('=') }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=')
            try { URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { k to v }
        }
    }
}

/**
 * The loudness of a song, one value 0..255 per [STEP_MS] (S4: "a few hundred numbers, no audio").
 * Remembered after the first play so a replay places the big moment from the start.
 */
data class LoudnessCurve(val values: ByteArray) {
    val size get() = values.size
    val durationMs get() = values.size.toLong() * STEP_MS

    /** Level 0..1 at [ms] (0 outside). */
    fun at(ms: Long): Float {
        val i = (ms / STEP_MS).toInt()
        return if (ms < 0 || i >= values.size) 0f else (values[i].toInt() and 0xff) / 255f
    }

    fun encode(): String = buildString(values.size * 2) {
        for (b in values) { val v = b.toInt() and 0xff; append(HEX[v shr 4]); append(HEX[v and 15]) }
    }

    override fun equals(other: Any?) = other is LoudnessCurve && values.contentEquals(other.values)
    override fun hashCode() = values.contentHashCode()

    companion object {
        const val STEP_MS = 500L
        /** 20 minutes. */
        const val MAX = 2400
        private const val HEX = "0123456789abcdef"

        fun decode(s: String?): LoudnessCurve? {
            if (s.isNullOrEmpty() || s.length % 2 != 0 || s.length / 2 > MAX) return null
            val out = ByteArray(s.length / 2)
            for (i in out.indices) {
                val hi = HEX.indexOf(s[2 * i]); val lo = HEX.indexOf(s[2 * i + 1])
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return LoudnessCurve(out)
        }

        /** From levels 0..1 at [STEP_MS] spacing. */
        fun of(levels: List<Float>): LoudnessCurve =
            LoudnessCurve(ByteArray(minOf(levels.size, MAX)) { (levels[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() })
    }
}

/**
 * Collects live levels (any rate) into a [LoudnessCurve]: the mean of each [LoudnessCurve.STEP_MS]
 * bucket of song time. Missing buckets are filled from their neighbours when [curve] is built.
 */
class CurveRecorder {
    private val sum = FloatArray(LoudnessCurve.MAX)
    private val n = IntArray(LoudnessCurve.MAX)
    private var last = -1

    fun add(songMs: Long, level: Float) {
        val i = (songMs / LoudnessCurve.STEP_MS).toInt()
        if (songMs < 0 || i >= LoudnessCurve.MAX) return
        sum[i] += level.coerceIn(0f, 1f); n[i]++
        if (i > last) last = i
    }

    /** How much of [songMs] has a level (0..1): a curve is only worth keeping if most of it does. */
    fun coverage(songMs: Long): Float {
        val buckets = (songMs / LoudnessCurve.STEP_MS).toInt().coerceIn(1, LoudnessCurve.MAX)
        return (0 until buckets).count { n[it] > 0 }.toFloat() / buckets
    }

    fun curve(songMs: Long): LoudnessCurve? {
        val buckets = (songMs / LoudnessCurve.STEP_MS).toInt().coerceIn(0, LoudnessCurve.MAX)
        if (buckets == 0 || last < 0) return null
        val lv = ArrayList<Float>(buckets)
        var prev = -1f
        for (i in 0 until buckets) {
            val v = if (n[i] > 0) sum[i] / n[i] else -1f
            lv += v
            if (v >= 0) prev = v
        }
        // Fill holes: previous known value (or the next one at the start).
        val first = lv.firstOrNull { it >= 0 } ?: return null
        prev = first
        for (i in lv.indices) if (lv[i] < 0) lv[i] = prev else prev = lv[i]
        return LoudnessCurve.of(lv)
    }
}

/** One remembered story (S1): who, which song, and what we learned about the song. */
data class Story(
    val people: List<String>,
    val song: SongLink,
    /** Song length from the media session (null until it played once). */
    val songMs: Long? = null,
    /** Title from the media session, for the replay list (not personal). */
    val title: String? = null,
    val loudness: LoudnessCurve? = null,
    val lastPlayedMs: Long = 0,
) {
    /** Same people + same song = same story (stable: order of people doesn't matter). */
    val id: String get() = idOf(people, song)

    companion object {
        /** The scene seed that names this story on every wall (its 48-bit id). */
        fun seedOf(id: String): Long = id.toLong(16)

        /** The story id a scene seed carries ([seedOf]). */
        fun idOfSeed(seed: Long): String = java.lang.Long.toHexString(seed and 0xFFFF_FFFF_FFFFL).padStart(12, '0')

        fun idOf(people: List<String>, song: SongLink): String {
            val key = people.map { it.lowercase() }.sorted().joinToString(",") + "|" + song.key()
            var h = -0x340d631b7bdddcdbL // FNV-1a 64
            for (c in key) { h = h xor c.code.toLong(); h *= 0x100000001b3L }
            return java.lang.Long.toHexString(h).padStart(16, '0').substring(0, 12)
        }
    }
}

/** The last [MAX] stories, most recent first (cluster document key [KEY]). */
data class StoryBook(val stories: List<Story> = emptyList()) {
    fun byId(id: String): Story? = stories.firstOrNull { it.id == id }

    /** Plays [s]: it goes to the front (replacing the same story), the oldest falls off. */
    fun remember(s: Story): StoryBook {
        val old = byId(s.id)
        val merged = s.copy(
            songMs = s.songMs ?: old?.songMs ?: songMs(s.song),
            title = s.title ?: old?.title ?: title(s.song),
            loudness = s.loudness ?: old?.loudness ?: loudness(s.song),
        )
        return StoryBook((listOf(merged) + stories.filter { it.id != s.id }).take(MAX))
    }

    /**
     * What the song taught us (length, title, loudness) on every story with that song, so another
     * story on the same song starts with the timing already right.
     */
    fun learn(song: SongLink, songMs: Long?, title: String?, loudness: LoudnessCurve?): StoryBook = StoryBook(stories.map {
        if (it.song != song) it else it.copy(songMs = songMs ?: it.songMs, title = title ?: it.title, loudness = loudness ?: it.loudness)
    })

    /** A replay (menu, Home Assistant): the story keeps its place, so `s3` stays `s3` while it plays. */
    fun played(id: String, atMs: Long): StoryBook = StoryBook(stories.map { if (it.id == id) it.copy(lastPlayedMs = atMs) else it })

    fun forget(id: String): StoryBook = StoryBook(stories.filter { it.id != id })

    /**
     * The story a scene run plays: the one named by its [seed] ([Story.seedOf], set by Play on
     * the phone), else the one at position [slot] (`s1` = most recent; HA, presets, the menu).
     */
    fun pick(seed: Long, slot: String): Story? =
        byId(Story.idOfSeed(seed)) ?: SLOTS.indexOf(slot).takeIf { it >= 0 }?.let { stories.getOrNull(it) }

    /** Known length of [song] from any remembered story. */
    fun songMs(song: SongLink): Long? = stories.firstOrNull { it.song == song && it.songMs != null }?.songMs
    fun title(song: SongLink): String? = stories.firstOrNull { it.song == song && it.title != null }?.title
    fun loudness(song: SongLink): LoudnessCurve? = stories.firstOrNull { it.song == song && it.loudness != null }?.loudness

    companion object {
        const val KEY = "journey.stories"
        const val MAX = 8
        /** Positions for the scene's `story` setting: `s1` = the most recent. */
        val SLOTS = (1..MAX).map { "s$it" }
        const val TITLE_MAX = 120
        /** 10 s .. 20 min. */
        val SONG_RANGE = 10_000L..1_200_000L

        fun check(s: Story): String? {
            if (s.people.isEmpty() || s.people.size > PhotoBook.MAX_PEOPLE) return "1..${PhotoBook.MAX_PEOPLE} people"
            if (s.people.any { !PhotoBook.isId(it) }) return "people are Immich person ids"
            if (s.people.toSet().size != s.people.size) return "a person is listed twice"
            if (s.songMs != null && s.songMs !in SONG_RANGE) return "song length out of range"
            return null
        }

        /**
         * Text form: `stories 1`, then one `story people=<id>,…&song=<key>[&ms=][&title=][&loud=<hex>][&at=]`
         * line per story, most recent first.
         */
        fun encode(b: StoryBook): String = buildString {
            append("stories 1\n")
            for (s in b.stories) {
                val f = linkedMapOf("people" to s.people.joinToString(","), "song" to s.song.key())
                s.songMs?.let { f["ms"] = it.toString() }
                s.title?.let { f["title"] = it.take(TITLE_MAX) }
                s.loudness?.let { f["loud"] = it.encode() }
                if (s.lastPlayedMs > 0) f["at"] = s.lastPlayedMs.toString()
                append("story ").append(f.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }).append('\n')
            }
        }

        /** Null if [text] is not a valid book (corrupt, newer format): keep what we have. */
        fun decode(text: String?): StoryBook? {
            if (text.isNullOrBlank()) return StoryBook()
            return try {
                val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (lines.firstOrNull() != "stories 1") return null
                val out = ArrayList<Story>()
                for (l in lines.drop(1)) {
                    if (l.substringBefore(' ') != "story") continue
                    val f = l.substringAfter(' ', "").split('&').filter { it.isNotEmpty() }.associate {
                        dec(it.substringBefore('=')) to dec(it.substringAfter('=', ""))
                    }
                    val s = Story(
                        people = PhotoBook.ids(f["people"]),
                        song = SongLink.parse(f["song"]) ?: return null,
                        songMs = f["ms"]?.toLongOrNull(),
                        title = f["title"]?.ifEmpty { null },
                        loudness = f["loud"]?.let { LoudnessCurve.decode(it) ?: return null },
                        lastPlayedMs = f["at"]?.toLongOrNull() ?: 0,
                    )
                    if (check(s) != null) return null
                    out += s
                }
                StoryBook(out.distinctBy { it.id }.take(MAX))
            } catch (e: RuntimeException) {
                null
            }
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
    }
}
