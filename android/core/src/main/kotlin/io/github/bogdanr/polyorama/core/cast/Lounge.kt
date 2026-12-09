package io.github.bogdanr.polyorama.core.cast

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.net.URLEncoder

/**
 * The YouTube "lounge": the session YouTube keeps on its servers between a phone and a TV's YouTube
 * app once [Dial] has paired them. The wall joins it as one more quiet remote, only to hear the
 * phone's volume (plan cast-v1 CA2: the YouTube app turns only its own player down, under the
 * room's volume, so the phone could never make the wall louder). This is what a phone's YouTube
 * does too (bind, then one long-poll that streams events); the formats here were read off the wire
 * on p5/p6 2026-12-09.
 */
object Lounge {
    const val BASE = "https://www.youtube.com/api/lounge"
    const val NAME = "Polyorama"

    class Screen(val id: String, val token: String)
    class Event(val n: Int, val name: String, val args: Map<String, String>)

    /** `pairing/get_screen`'s answer -> the screen and its lounge token. */
    fun screen(json: String): Screen? = try {
        @Suppress("UNCHECKED_CAST")
        val s = MiniJson.obj(json)["screen"] as? Map<String, Any?>
        val id = s?.get("screenId") as? String
        val tok = s?.get("loungeToken") as? String
        if (id.isNullOrEmpty() || tok.isNullOrEmpty()) null else Screen(id, tok)
    } catch (e: Exception) { null }

    /** `pairing/get_lounge_token_batch`'s answer -> a fresh token for [screenId] (they last ~13 days). */
    fun refreshed(json: String, screenId: String): Screen? = try {
        (MiniJson.obj(json)["screens"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
            .firstOrNull { it["screenId"] == screenId }?.let { m -> (m["loungeToken"] as? String)?.takeIf { it.isNotEmpty() }?.let { Screen(screenId, it) } }
    } catch (e: Exception) { null }

    /** The query of a bind call; [session] (SID, gsessionid) after the first one. */
    fun bindQuery(token: String, deviceId: String, rid: String, session: Pair<String, String>? = null, aid: Int? = null, poll: Boolean = false): String {
        val q = linkedMapOf("RID" to rid, "VER" to "8", "CVER" to "1", "id" to deviceId, "device" to "REMOTE_CONTROL",
            "app" to "polyorama", "name" to NAME, "loungeIdToken" to token)
        if (session != null) { q["SID"] = session.first; q["gsessionid"] = session.second }
        if (aid != null) q["AID"] = aid.toString()
        if (poll) { q["CI"] = "0"; q["TYPE"] = "xmlhttp" }
        return q.entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
    }

    /** The session ids in a bind answer's events: `["c", SID, ...]` and `["S", gsessionid]`. */
    fun session(events: List<Event>): Pair<String, String>? {
        val c = events.firstOrNull { it.name == "c" }?.args?.get("0") ?: return null
        val s = events.firstOrNull { it.name == "S" }?.args?.get("0") ?: return null
        return c to s
    }

    /** `onVolumeChanged` -> (0-100, muted). */
    fun volume(e: Event): Pair<Int, Boolean>? {
        if (e.name != "onVolumeChanged") return null
        val v = e.args["volume"]?.toDoubleOrNull()?.toInt()?.coerceIn(0, 100) ?: return null
        return v to (e.args["muted"] == "true")
    }

    /**
     * The phone's volume as steps of the room's volume. The YouTube app turns only its own player
     * down, under the room's volume, and the walls' volume steps are set in the vendor's audio code
     * (Android reports every step as 0 dB, p6 2026-12-09), so that cut cannot be made up for. So the
     * app's own volume stays at [NEUTRAL] (-2.5 dB): each move of the phone's slider or buttons
     * moves the room's volume by as much, and the app is put back to [NEUTRAL] once the phone is
     * still ([recenter]). The room's level sounds the same during a cast and after it.
     */
    class Rocker {
        companion object { const val NEUTRAL = 90 }
        class Change(val delta: Int, val muted: Boolean?)

        private var known = -1
        private var muted = false
        private var pending: Int? = null

        /** The app's level to send now (put it at [NEUTRAL]); null when it is there. */
        fun recenter(): Int? {
            if (known == NEUTRAL || known < 0) return null
            pending = NEUTRAL
            return NEUTRAL
        }

        /**
         * One `onVolumeChanged`. The first one is the app's old level (100 after a fresh start), not
         * the phone's choice; our own [recenter] coming back is not one either. Null: nothing for the room.
         */
        fun report(volume: Int, isMuted: Boolean): Change? {
            val m = if (isMuted != muted) isMuted.also { muted = it } else null
            if (known < 0) { known = volume; return m?.let { Change(0, it) } }
            if (pending == volume) { pending = null; known = volume; return m?.let { Change(0, it) } }
            val d = volume - known
            known = volume
            return if (d == 0 && m == null) null else Change(d, m)
        }
    }

    /**
     * Reads the bind stream: `<length>\n<json array>` chunks, the array a list of
     * `[n, ["name", {args}]]` (or `[n, ["c", "SID", ...]]`). Feed text as it arrives; whole chunks
     * come out as events, a partial one waits for more. Args that are not an object are numbered
     * ("0", "1", ...); every value is kept as text.
     */
    class Reader {
        private val buf = StringBuilder()
        /** Events seen so far ([n] of the last one): the next poll's AID. */
        var last = -1; private set

        fun feed(text: String): List<Event> {
            buf.append(text)
            val out = ArrayList<Event>()
            while (true) {
                var i = 0
                while (i < buf.length && (buf[i].isWhitespace() || buf[i].isDigit())) i++
                if (i >= buf.length) { if (buf.length > 64) buf.setLength(0); break }
                if (buf[i] != '[') { buf.setLength(0); break } // not the stream we know: drop it
                val end = close(buf, i)
                if (end < 0) { if (buf.length > MAX) buf.setLength(0); break }
                val chunk = buf.substring(i, end + 1)
                buf.delete(0, end + 1)
                out += parse(chunk)
            }
            out.lastOrNull()?.let { last = maxOf(last, it.n) }
            return out
        }

        private fun parse(chunk: String): List<Event> = try {
            (MiniJson.parse(chunk) as? List<*>).orEmpty().mapNotNull { item ->
                val l = item as? List<*> ?: return@mapNotNull null
                val n = (l.getOrNull(0) as? Double)?.toInt() ?: return@mapNotNull null
                val body = l.getOrNull(1) as? List<*> ?: return@mapNotNull null
                val name = body.getOrNull(0) as? String ?: return@mapNotNull null
                val a = body.getOrNull(1)
                val args = if (a is Map<*, *>) a.entries.associate { (k, v) -> k.toString() to text(v) }
                    else body.drop(1).withIndex().associate { (j, v) -> j.toString() to text(v) }
                Event(n, name, args)
            }
        } catch (e: Exception) { emptyList() }

        private fun text(v: Any?): String = when (v) {
            null -> ""
            is String -> v
            is Double -> if (v == Math.floor(v)) v.toLong().toString() else v.toString()
            else -> MiniJson.write(v)
        }

        /** Index of the `]` closing the array at [from], or -1 when it has not all arrived. */
        private fun close(s: CharSequence, from: Int): Int {
            var depth = 0
            var inStr = false
            var esc = false
            for (k in from until s.length) {
                val ch = s[k]
                if (inStr) {
                    if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false
                    continue
                }
                when (ch) {
                    '"' -> inStr = true
                    '[', '{' -> depth++
                    ']', '}' -> { depth--; if (depth == 0) return k }
                }
            }
            return -1
        }

        private companion object { const val MAX = 256 * 1024 }
    }
}
