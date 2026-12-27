package io.github.bogdanr.polyorama.core.cast

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * Is a cast music (visuals on every wall) or a video (the other walls dark)? This only listens and writes
 * down what it would say: nothing acts on [verdict]. Which clue can be trusted is what the record is for:
 *  - the launch ([launch]): YouTube Music's carried `topic=music` (2026-12-26), but going back to it from
 *    another app on the same phone sent no launch at all;
 *  - the phone apps in YouTube's session ([Lounge]), when they come and go;
 *  - the track: an album track's channel is "<artist> - Topic", and a list can be one YouTube Music made.
 *
 * Every function returns the lines to write, already without pairing codes, tokens, people or phone names.
 * Pure and not thread-safe: the agent calls it under one lock.
 */
class CastSense {
    enum class Kind { MUSIC, VIDEO }

    private class Sender(val kind: Kind, val from: String)

    private var sender: Sender? = null
    private val apps = LinkedHashMap<String, Kind>()
    private var list = ""
    private var videoId = ""
    private var title = ""
    private var channel = ""
    private var playing: Boolean? = null
    private val shapes = HashSet<String>()
    private var said = ""

    /** What it would answer now, and the clue that decided. Unsure = video: a film must never get visuals. */
    fun verdict(): Pair<Kind, String> {
        if (channel.endsWith(TOPIC)) return Kind.MUSIC to "album track (channel \"$TOPIC\")"
        if (musicList(list)) return Kind.MUSIC to "a YouTube Music list"
        sender?.let { return it.kind to it.from }
        return Kind.VIDEO to "no clue"
    }

    /** A DIAL launch: its form, and the two headers that may name the phone's app. */
    fun launch(form: List<Pair<String, String>>, userAgent: String?, origin: String?): List<String> {
        val music = form.any { (k, v) -> k == "topic" && v == "music" } ||
            listOf(userAgent, origin).any { it?.contains(MUSIC_APP, ignoreCase = true) == true }
        sender = Sender(if (music) Kind.MUSIC else Kind.VIDEO, "launch")
        // What played before says nothing about what this launch brings.
        list = ""; videoId = ""; title = ""; channel = ""
        val line = "launch " + form.joinToString(" ") { (k, v) -> field(k, v) } +
            " | user-agent=${clean(userAgent, 160)} | origin=${clean(origin, 80)}"
        return listOf(line) + changed()
    }

    /** One event of YouTube's session. [self]: our own id there, not a phone. */
    fun event(e: Lounge.Event, self: String): List<String> {
        val out = ArrayList<String>()
        // The names of what an event carries, once each: the formats are YouTube's own and undocumented.
        if (e.name !in PLUMBING && e.args.isNotEmpty() && shapes.size < MAX_SHAPES && shapes.add(e.name + e.args.keys.sorted()))
            out += "event ${clean(e.name, 40)} has ${e.args.keys.sorted().joinToString(",") { clean(it, 40) }}"
        when (e.name) {
            "loungeStatus" -> {
                val now = LinkedHashMap<String, Kind>()
                for (d in devices(e.args["devices"])) {
                    val id = phone(d, self) ?: continue
                    now[id] = kind(d)
                    if (id !in apps) out += "in session ${describe(id, d)}"
                }
                (apps.keys - now.keys).forEach { out += "gone from session #$it" }
                // Joining late: with a single phone app there, it is the sender.
                val came = now.keys - apps.keys
                apps.clear(); apps.putAll(now)
                if (came.isNotEmpty() && now.size == 1) sender = Sender(now.values.first(), "phone app in the session")
            }
            "remoteConnected" -> phone(e.args, self)?.let { id ->
                val k = kind(e.args)
                apps[id] = k
                sender = Sender(k, "phone app that connected last")
                out += "connected ${describe(id, e.args)}"
            }
            "remoteDisconnected" -> phone(e.args, self)?.let { id ->
                apps.remove(id)
                out += "disconnected ${describe(id, e.args)}"
                if (apps.size == 1) sender = Sender(apps.values.first(), "the phone app left in the session")
            }
            "nowPlaying", "playlistModified" -> {
                val v = clean(e.args["videoId"], 16)
                val l = clean(e.args["listId"], 48)
                if (v.isNotEmpty() && (v != videoId || (l.isNotEmpty() && l != list))) {
                    // A new video without a list is not in the last one's.
                    videoId = v; list = l
                    out += "${e.name} video=$v list=${l.take(12)}"
                }
            }
        }
        return out + changed()
    }

    /** What the app's media session says plays now; read every 2 s, written when it changes. */
    fun track(title: String?, channel: String?, album: String?, durationMs: Long, playing: Boolean): List<String> {
        val t = clean(title, 120); val c = clean(channel, 80)
        val out = ArrayList<String>()
        if (t != this.title || c != this.channel) {
            this.title = t; this.channel = c
            out += "track \"$t\" | channel \"$c\" | album \"${clean(album, 80)}\" | ${durationMs / 1000} s"
        }
        if (playing != this.playing) { this.playing = playing; out += if (playing) "playing" else "not playing" }
        return out + changed()
    }

    private fun changed(): List<String> {
        val (k, why) = verdict()
        val s = "=> ${k.name.lowercase()}: $why"
        if (s == said) return emptyList()
        said = s
        return listOf(s)
    }

    private fun phone(d: Map<String, String>, self: String): String? {
        val id = d["id"].orEmpty()
        if (id == self || d["app"] == "polyorama" || d["type"] == "LOUNGE_SCREEN") return null
        return "%04x".format((id.ifEmpty { d["app"].orEmpty() }).hashCode() and 0xffff)
    }

    private fun kind(d: Map<String, String>): Kind =
        if (flat(d).any { (k, v) -> !secret(k) && v.contains("music", ignoreCase = true) }) Kind.MUSIC else Kind.VIDEO

    private fun describe(id: String, d: Map<String, String>) = "#$id " + flat(d).joinToString(" ") { (k, v) -> field(k, v) }

    /** The device's fields, with its `deviceInfo` (JSON in a string) opened. */
    private fun flat(d: Map<String, String>): List<Pair<String, String>> = d.entries.flatMap { (k, v) ->
        val inner = if (v.startsWith("{")) runCatching { MiniJson.obj(v) }.getOrNull() else null
        inner?.entries?.map { (ik, iv) -> "$k.$ik" to text(iv) } ?: listOf(k to v)
    }

    private fun devices(json: String?): List<Map<String, String>> = try {
        (MiniJson.parse(json.orEmpty()) as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
            .map { m -> m.entries.associate { (k, v) -> k.toString() to text(v) } }
    } catch (e: Exception) { emptyList() }

    private fun text(v: Any?): String = if (v is String) v else MiniJson.write(v)

    companion object {
        private const val TOPIC = " - Topic"
        private const val MUSIC_APP = "youtube.music"
        private const val MAX_SHAPES = 60
        private val PLUMBING = setOf("c", "S", "noop")

        /** Fields whose value may be written; any other shows only its name and length. */
        private val OPEN = setOf("theme", "topic", "dialLaunch", "v", "t", "launch", "app", "type", "clientName",
            "brand", "model", "os", "platform", "deviceType", "capabilities", "experiments", "hasCc", "clientVersion", "interface")
        private val SECRET = Regex("(?i)code|token|user|name|mail|avatar|gaia|url|account")

        private fun secret(key: String) = key.substringAfterLast('.') !in OPEN && SECRET.containsMatchIn(key.substringAfterLast('.'))

        internal fun field(k: String, v: String): String {
            val key = clean(k, 40)
            return if (key.substringAfterLast('.') in OPEN) "$key=${clean(v, 100)}" else "$key(${v.length})"
        }

        /** One line, no control characters, at most [max]. */
        internal fun clean(s: String?, max: Int): String =
            s.orEmpty().map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(max)

        /** Lists YouTube Music makes: a song's radio, its own playlists, an album. */
        fun musicList(id: String): Boolean = listOf("RDAMVM", "RDAMPL", "RDCLAK", "OLAK5uy_").any { id.startsWith(it) }
    }
}
