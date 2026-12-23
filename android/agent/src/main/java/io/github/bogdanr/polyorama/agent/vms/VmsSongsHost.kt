package io.github.bogdanr.polyorama.agent.vms

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSongs
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * VMS-1's songs on this wall (pad layout plan VP3): the store on disk ([VmsSongs] over `files/vms/songs/`), the
 * copying of songs between the room's walls, and what `/api/vms/songs` answers.
 *
 * Every wall has every song. The wall that is heard writes the song that plays as it changes; the others ask it for
 * its listing every [SYNC_MS] while VMS-1 runs and take what is newer there, and it asks each of them in turn, so a
 * song renamed or brought back on any wall reaches all of them ([VmsSongs.take]: the later change wins). A wall that
 * was not heard asks once more a few seconds after VMS-1 stopped, for what was written last.
 *
 *   GET  /api/vms/songs                 the songs, the bin, and what plays (this wall's own store)
 *   GET  /api/vms/songs/file?id=|place= one song's file (a download: a backup, or a song for a friend)
 *   POST /api/vms/songs?do=load&place=        the song comes in at the next bar (VMS-1 must be running)
 *                       do=copy&place=[&to=]   a copy at the empty place `to` (the first empty one); of the song that plays: it plays on
 *                       do=new[&to=]           a new empty song, which plays at once (running)
 *                       do=back                the song that plays, as it was when it was loaded (running)
 *                       do=bin&place=          to the bin (not the one that plays)
 *                       do=restore&id=[&to=]   out of the bin
 *                       do=rename&place=&name= | do=lock&place=&on=0|1 | do=move&place=&to=
 *                       do=import[&to=]        the request's body is a song's file
 *
 * A change asked of a wall that is not the one heard is done by the one that is ([VmsHost.heardAt]), so it is made on
 * the song as it is now. With VMS-1 running nowhere it is done here, after asking the room's walls for anything newer.
 */
object VmsSongsHost {
    class Out(val code: Int, val body: ByteArray, val type: String = "application/json", val headers: List<Pair<String, String>> = emptyList()) {
        constructor(code: Int, vararg pairs: Pair<String, Any?>) : this(code, Json.of(*pairs).toByteArray())
    }

    /** While VMS-1 runs: how often a wall compares its songs with another's. */
    private const val SYNC_MS = 10_000L
    /** The first comparisons after a start come this fast, one for each of the room's walls. */
    private const val SYNC_FIRST_MS = 1_000L
    /** A wall that was not heard asks once more this long after VMS-1 stopped (the heard wall writes when it stops). */
    private const val LAST_MS = 4_000L
    private const val ASK_MS = 2500
    private const val TEXT_MS = 4000

    /** A folder of song files. A file is written whole (beside it, then renamed): a reader never sees half of one. */
    private class Dir(private val dir: File) : VmsSongs.Store {
        init { dir.mkdirs() }
        override fun read(name: String): String? = File(dir, name).takeIf { it.isFile }?.let { try { it.readText() } catch (e: Exception) { null } }
        override fun write(name: String, text: String) {
            dir.mkdirs()
            val f = File(dir, name); val tmp = File(dir, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw java.io.IOException("$name not written") }
        }
        override fun delete(name: String) { File(dir, name).delete() }
        override fun list(): List<String> = dir.list()?.filter { !it.endsWith(".tmp") } ?: emptyList()
    }

    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "vms-songs").apply { isDaemon = true } }
    @Volatile private var store: VmsSongs? = null
    private var failed = false

    /**
     * This wall's songs, opened once per run of the agent (it reads every song's file: not for a thread that draws,
     * though the first one to ask waits). On the first use ever, the session this wall kept before there were songs
     * (`files/vms/session.json`) becomes Song 1. Null when the folder cannot be used: VMS-1 then keeps its one session
     * file, as before.
     */
    fun open(c: Context): VmsSongs? {
        store?.let { return it }
        synchronized(this) {
            store?.let { return it }
            if (failed) return null
            return try {
                val vms = File(c.filesDir, "vms")
                val s = VmsSongs(Dir(File(vms, "songs")), word = c.getString(R.string.vms_song))
                if (s.fresh) File(vms, "session.json").takeIf { it.isFile }?.let { f ->
                    if (s.adopt(f.readText(), f.lastModified())) AgentLog.add("vms: the session this wall kept is Song 1 now")
                }
                val gone = s.purge()
                val bad = s.problems()
                AgentLog.add("vms: ${s.listing().size} songs, ${s.binned().size} in the bin" + (if (gone > 0) ", $gone left it for good" else "") +
                    (if (bad.isEmpty()) "" else "; cannot be read: ${bad.joinToString(", ")}"))
                store = s
                s
            } catch (e: Exception) {
                failed = true
                AgentLog.add("vms: no songs on this wall (one session, as before): ${e.message}")
                null
            }
        }
    }

    /** Opens the songs off the caller's thread, so VMS-1's first frame finds them ready. */
    fun warm(c: Context) { io.execute { open(c) } }

    // ---- between the walls --------------------------------------------------------------------------------

    private val asking = AtomicBoolean()
    private var askedAt = 0L
    private var asked = 0
    private var turn = 0
    /** Songs another wall has that were not taken (no place left, or its own is as new): id -> the `modified` that was refused. */
    private val refused = HashMap<Int, Long>()

    /** VMS-1 started on this wall: the first comparisons come fast. */
    fun started() { asked = 0; askedAt = 0L }

    /**
     * From VMS-1's pump, often: now and then this wall's songs are compared with another wall's, off this thread.
     * [heard] is the address of the wall that is heard when it is another one; when it is this wall, the room's
     * other [walls] are asked in turn.
     */
    fun tick(heard: String?, walls: List<String>) {
        val t = SystemClock.elapsedRealtime()
        val every = if (asked < maxOf(1, walls.size)) SYNC_FIRST_MS else SYNC_MS
        if (t - askedAt < every || store == null) return
        val from = heard ?: walls.takeIf { it.isNotEmpty() }?.let { it[Math.floorMod(turn++, it.size)] } ?: return
        if (!asking.compareAndSet(false, true)) return
        askedAt = t; asked++
        io.execute { try { pull(from) } catch (e: Exception) { android.util.Log.w("vms", "songs from $from: ${e.message}") } finally { asking.set(false) } }
    }

    /** VMS-1 stopped on this wall, which was not the one heard: what [heard] wrote last is asked for in a moment. */
    fun stopped(heard: String?) {
        if (heard == null || store == null) return
        io.schedule({ try { pull(heard) } catch (e: Exception) { android.util.Log.w("vms", "songs from $heard: ${e.message}") } }, LAST_MS, TimeUnit.MILLISECONDS)
    }

    /** Takes from the wall at [addr] every song it has changed later than this wall, and what it binned. How many were taken. */
    @Synchronized private fun pull(addr: String): Int {
        val s = store ?: return 0
        val res = Peers.request(addr, "GET", "/api/vms/songs", ASK_MS)
        if (!res.ok) return 0
        val o = org.json.JSONObject(res.text)
        var taken = 0
        val songs = o.optJSONArray("songs")
        for (i in 0 until (songs?.length() ?: 0)) {
            val e = songs!!.getJSONObject(i)
            val id = e.optInt("id"); val modified = e.optLong("modified")
            val mine = s.find(id)
            val binnedAt = if (mine == null) s.binned().firstOrNull { it.id == id }?.at else null
            val newer = if (mine != null) modified > mine.modified else binnedAt == null || modified > binnedAt
            if (id == 0 || !newer || refused[id] == modified) continue
            val text = Peers.request(addr, "GET", "/api/vms/songs/file?id=$id", TEXT_MS).takeIf { it.ok }?.text ?: continue
            val song = VmsSongs.Song(id, e.optInt("place"), e.optString("name"), e.optInt("colour"), e.optBoolean("locked"), modified, e.optInt("tempo", 120))
            if (s.take(song, text)) { taken++; refused.remove(id) } else refused[id] = modified
        }
        val bin = o.optJSONArray("bin")
        for (i in 0 until (bin?.length() ?: 0)) {
            val e = bin!!.getJSONObject(i)
            val id = e.optInt("id")
            if (s.find(id) != null && s.takeBinned(id, e.optLong("at"))) taken++
        }
        if (taken > 0) AgentLog.add("vms: $taken songs taken from ${addr.substringBefore(':')}")
        return taken
    }

    // ---- HTTP -------------------------------------------------------------------------------------------

    private fun bad(code: Int, msg: String) = Out(code, "error" to msg)

    private fun state(v: VmsInstrument, running: Boolean, place: Int): String = when {
        !running -> "full"
        place == v.songQueued -> "queued"
        place == v.songPlace -> "playing"
        else -> "full"
    }

    /** `GET /api/vms/songs`: what this wall's store holds, and what plays here. */
    private fun listing(s: VmsSongs): Out {
        val running = VmsHost.active
        val v = VmsHost.vms
        return Out(200,
            "running" to running, "place" to (if (running) v.songPlace else s.find(s.playing)?.place ?: -1), "id" to (if (running) v.songId else s.playing),
            "queued" to (if (running) v.songQueued else -1), "places" to VmsSongs.PLACES,
            "songs" to s.listing().map { mapOf("place" to it.place, "id" to it.id, "name" to it.name, "colour" to it.colour, "tempo" to it.tempo,
                "locked" to it.locked, "modified" to it.modified, "state" to state(v, running, it.place)) },
            "bin" to s.binned().map { mapOf("id" to it.id, "name" to it.name, "colour" to it.colour, "at" to it.at) },
            "problems" to s.problems())
    }

    private fun file(s: VmsSongs, q: Map<String, String>): Out {
        val song = q["id"]?.toIntOrNull()?.let { s.find(it) } ?: q["place"]?.toIntOrNull()?.let { s.at(it) } ?: return bad(404, "no such song")
        val text = s.text(song.place) ?: return bad(404, "the song's file cannot be read")
        val name = song.name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().ifEmpty { "song" }
        return Out(200, text.toByteArray(), "application/json", listOf("Content-Disposition" to "attachment; filename=\"$name.vms.json\""))
    }

    /** [m] [p] with the arguments [q] and the request's [body] (a song's file, for `do=import`). Null = not a songs route. */
    fun handle(c: Context, m: String, p: String, q: Map<String, String>, body: ByteArray): Out? {
        if (p != "/api/vms/songs" && p != "/api/vms/songs/file") return null
        val s = open(c) ?: return bad(503, "this wall keeps no songs")
        if (m == "GET") return if (p == "/api/vms/songs") listing(s) else file(s, q)
        if (m != "POST" || p != "/api/vms/songs") return bad(405, "GET or POST")
        val what = q["do"] ?: return bad(400, "do=load|copy|new|clear|back|bin|restore|rename|lock|move|import")
        // done by the wall that is heard, on the song as it is now
        if (q["here"] != "1") {
            val at = VmsHost.heardAt()
            if (at == null) { if (what !in PLAYED) refresh(c) }
            else if (at.isNotEmpty()) {
                val query = ARGS.mapNotNull { k -> q[k]?.let { "$k=" + java.net.URLEncoder.encode(it, "UTF-8") } }.joinToString("&")
                val res = Peers.request(at, "POST", "/api/vms/songs?$query&here=1", TEXT_MS, if (what == "import") body else ByteArray(0), "application/octet-stream")
                return if (res.code < 0) bad(502, "the wall that plays did not answer") else Out(res.code, res.body, res.type.ifEmpty { "application/json" })
            }
        }
        val running = VmsHost.active
        val v = VmsHost.vms
        if (what in PLAYED && !running) return bad(409, "VMS-1 is not running")
        val place = q["place"]?.toIntOrNull()
        val free = { q["to"]?.toIntOrNull() ?: (0 until VmsSongs.PLACES).firstOrNull { s.free(it) } }
        fun done(ok: Boolean, why: String) = if (ok) Out(200, "ok" to true) else bad(409, why)
        return when (what) {
            "load" -> {
                if (place == null || s.at(place) == null) return bad(404, "no song at that place")
                v.songLoad(place); Out(200, "ok" to true, "queued" to v.songQueued)
            }
            "new" -> {
                val to = free() ?: return bad(409, "every place holds a song")
                if (!s.free(to)) return bad(409, "that place holds a song")
                v.songNew(to, true); Out(200, "ok" to true, "place" to to)
            }
            // everything from zero: at the next bar, the old song kept (see VmsInstrument.songClear)
            "clear" -> { val to = v.songClear(); Out(200, "ok" to true, "place" to (if (to < 0) v.songPlace else to)) }
            "back" -> { v.songBack(); Out(200, "ok" to true) }
            "copy" -> {
                val song = place?.let { s.at(it) } ?: return bad(404, "no song at that place")
                val to = free() ?: return bad(409, "every place holds a song")
                if (!s.free(to)) return bad(409, "that place holds a song")
                // the song that plays is copied as it sounds now, and the copy plays on; another one, as its file has it
                if (running && song.place == v.songPlace) { v.songNew(to, false); Out(200, "ok" to true, "place" to to) }
                else done(s.text(song.place)?.let { s.put(to, s.newId(), it, s.copyName(song.name), song.colour) } == true, "the song's file cannot be read")
            }
            "bin" -> {
                if (place == null || s.at(place) == null) return bad(404, "no song at that place")
                if (running && place == v.songPlace) return bad(409, "the song that plays cannot be binned")
                if (running) { v.songBin(place); Out(200, "ok" to true) } else done(s.bin(place), "not binned")
            }
            "restore" -> {
                val id = q["id"]?.toIntOrNull() ?: return bad(400, "id=")
                val to = free() ?: return bad(409, "every place holds a song")
                if (!s.free(to)) return bad(409, "that place holds a song")
                done(s.restore(id, to), "the bin has no such song")
            }
            "rename" -> done(place != null && s.rename(place, q["name"].orEmpty()), "no song at that place, or no name")
            "lock" -> done(place != null && s.lock(place, q["on"] != "0"), "no song at that place")
            "move" -> {
                val to = q["to"]?.toIntOrNull() ?: return bad(400, "to=")
                if (running && place == v.songPlace) return bad(409, "the song that plays stays where it is")
                done(place != null && s.move(place, to), "no song at that place, or the other holds one")
            }
            "import" -> {
                // (with an id: a song every device has under that one, written over where it is here)
                q["id"]?.let { given ->
                    val id = given.toIntOrNull() ?: return bad(400, "id=")
                    val at = s.find(id)?.place ?: free() ?: return bad(409, "every place holds a song")
                    if (s.find(id) == null && !s.free(at)) return bad(409, "that place holds a song")
                    if (running && at == v.songPlace) return bad(409, "the song that plays is not written over")
                    val why = s.bring(at, id, String(body, Charsets.UTF_8))
                    return if (why == null) Out(200, "ok" to true, "place" to at) else bad(400, why)
                }
                val to = free() ?: return bad(409, "every place holds a song")
                if (!s.free(to)) return bad(409, "that place holds a song")
                val why = s.import(to, String(body, Charsets.UTF_8))
                if (why == null) Out(200, "ok" to true, "place" to to) else bad(400, why)
            }
            else -> bad(400, "do=load|copy|new|clear|back|bin|restore|rename|lock|move|import")
        }
    }

    /** The arguments a change has: what is sent on to the wall that is heard. */
    private val ARGS = listOf("do", "place", "to", "id", "name", "on")
    /** What only a running instrument does. */
    private val PLAYED = setOf("load", "new", "clear", "back")

    /**
     * VMS-1 runs nowhere and a song is about to be changed here: first whatever the room's other walls have newer is
     * taken, so the change is made on the song as it was last played (a wall that was not heard may have missed the
     * last seconds of it). At most every few seconds; a wall that does not answer is passed over.
     */
    private fun refresh(c: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - refreshedAt < SYNC_MS) return
        refreshedAt = now
        for (addr in VmsHost.walls(c)) try { pull(addr) } catch (e: Exception) { /* the next wall */ }
    }
    @Volatile private var refreshedAt = -SYNC_MS
}
