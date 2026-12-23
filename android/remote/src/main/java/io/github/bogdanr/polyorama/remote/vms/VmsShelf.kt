package io.github.bogdanr.polyorama.remote.vms

import android.content.Context
import io.github.bogdanr.polyorama.core.sampler.SamplerStore
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSongs
import io.github.bogdanr.polyorama.remote.Net
import io.github.bogdanr.polyorama.remote.R
import org.json.JSONObject
import java.io.File

/** A song as the phone's Songs page shows it. */
class SongRow(val place: Int, val id: Int, val name: String, val colour: Int, val tempo: Int, val locked: Boolean)
class SongBinned(val id: Int, val name: String)

/** The songs of the instrument the phone plays: the walls' ([WallSongs]) or its own ([OwnSongs]). Answers come on any thread. */
interface SongBook {
    val songs: List<SongRow>
    val bin: List<SongBinned>
    /** Asks for the list anew; [then] is told whether there was an answer. */
    fun refresh(then: (Boolean) -> Unit)
    /** One change ([what], as `POST /api/vms/songs` takes it); [then] gets null when it was done, else why not ("" = no answer). */
    fun act(what: String, place: Int = -1, id: Int = 0, name: String = "", on: Boolean = false, then: (String?) -> Unit)
}

/** The walls' songs, asked of the wall that is heard: it is the one that has them as they are now. */
class WallSongs(private val at: () -> String?) : SongBook {
    @Volatile override var songs: List<SongRow> = emptyList()
        private set
    @Volatile override var bin: List<SongBinned> = emptyList()
        private set
    private val work = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vms-songs").apply { isDaemon = true } }

    private fun ask(method: String, path: String): Pair<Int, JSONObject?> = at()?.let { Net.execAt(it, method, path) } ?: Net.execCode(method, path)

    override fun refresh(then: (Boolean) -> Unit) { work.execute { then(load()) } }

    private fun load(): Boolean {
        val (code, o) = ask("GET", "/api/vms/songs")
        if (code !in 200..299 || o == null) return false
        songs = rows(o); bin = binned(o)
        return true
    }

    override fun act(what: String, place: Int, id: Int, name: String, on: Boolean, then: (String?) -> Unit) {
        work.execute {
            var q = "do=$what"
            if (place >= 0) q += "&place=$place"
            if (id != 0) q += "&id=$id"
            if (name.isNotEmpty()) q += "&name=" + java.net.URLEncoder.encode(name, "UTF-8")
            if (what == "lock") q += "&on=" + (if (on) 1 else 0)
            val (code, o) = ask("POST", "/api/vms/songs?$q")
            load()
            then(if (code in 200..299) null else o?.optString("error").orEmpty())
        }
    }

    companion object {
        fun rows(o: JSONObject): List<SongRow> = o.optJSONArray("songs").let { l -> List(l?.length() ?: 0) { i -> l!!.getJSONObject(i).let { s ->
            SongRow(s.optInt("place"), s.optInt("id"), s.optString("name"), s.optInt("colour"), s.optInt("tempo"), s.optBoolean("locked")) } } }
        fun binned(o: JSONObject): List<SongBinned> = o.optJSONArray("bin").let { l -> List(l?.length() ?: 0) { i -> l!!.getJSONObject(i).let { b -> SongBinned(b.optInt("id"), b.optString("name")) } } }
    }
}

/** The phone's own songs, in its own store ([VmsShelf]). */
class OwnSongs(private val store: VmsSongs, private val vms: () -> VmsInstrument) : SongBook {
    override val songs: List<SongRow> get() = store.listing().map { SongRow(it.place, it.id, it.name, it.colour, it.tempo, it.locked) }
    override val bin: List<SongBinned> get() = store.binned().map { SongBinned(it.id, it.name) }
    override fun refresh(then: (Boolean) -> Unit) = then(true)
    private fun free() = (0 until VmsSongs.PLACES).firstOrNull { store.free(it) } ?: -1

    override fun act(what: String, place: Int, id: Int, name: String, on: Boolean, then: (String?) -> Unit) {
        val v = vms()
        val ok = try {
            when (what) {
                "load" -> { v.songLoad(place); true }
                "clear" -> { v.songClear(); true }
                "back" -> { v.songBack(); true }
                "copy" -> {
                    val s = store.at(place); val to = free()
                    if (s == null || to < 0) false
                    else if (place == v.songPlace) { v.songNew(to, false); true }
                    else store.text(place)?.let { store.put(to, store.newId(), it, store.copyName(s.name), s.colour) } == true
                }
                "bin" -> if (place == v.songPlace) false else { v.songBin(place); true }
                "restore" -> { val to = free(); to >= 0 && store.restore(id, to) }
                "rename" -> store.rename(place, name)
                "lock" -> store.lock(place, on)
                else -> false
            }
        } catch (e: Exception) { android.util.Log.w("vms", "songs: $what", e); false }
        then(if (ok) null else "")
    }
}

/**
 * What the phone keeps of VMS-1 itself: songs and sampler kits, for when it plays alone. The walls' songs and the kits
 * they are made with are copied to it ([pull]), so what was made on the walls is in the pocket, headphones on. As between
 * two walls the later change of a song wins, and a song another device lacks is never thrown away for it.
 */
class VmsShelf(ctx: Context) {
    private val vmsDir = File(ctx.filesDir, "vms")
    private val word = ctx.getString(R.string.vms_song)
    private val mine = ctx.getString(R.string.vms_on_phone)

    val sampler = SamplerStore(File(ctx.filesDir, "sampler"))
    /** Null when the folder cannot be used: the phone then plays without songs. */
    val songs: VmsSongs? by lazy {
        try {
            VmsSongs(Dir(File(vmsDir, "songs")), word = word).also { s ->
                // (the one session a phone kept before it had songs)
                File(vmsDir, "session.json").takeIf { it.isFile }?.let { if (first(s, it.readText(), it.lastModified())) it.renameTo(File(vmsDir, "session.kept.json")) }
                s.purge()
            }
        } catch (e: Exception) { android.util.Log.w("vms", "no songs on this phone", e); null }
    }

    /**
     * What was made on this phone before it had songs, or what it starts with, becomes a song of its own, called after
     * the phone. (Not the walls' first song, whose id every wall gives: the later of the two would take the other's place.)
     */
    fun first(s: VmsSongs, text: String, modified: Long): Boolean {
        val place = (0 until VmsSongs.PLACES).lastOrNull { s.free(it) } ?: return false     // (the last: the walls' songs stand here where they do there)
        val id = s.newId()
        return s.put(place, id, text, mine, s.nextColour(), modified).also { if (it) s.played(id) }
    }

    private class Dir(private val dir: File) : VmsSongs.Store {
        override fun read(name: String): String? = File(dir, name).takeIf { it.isFile }?.readText()
        override fun write(name: String, text: String) {
            dir.mkdirs()
            val f = File(dir, name); val tmp = File(dir, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw java.io.IOException("$name not written") }
        }
        override fun delete(name: String) { File(dir, name).delete() }
        override fun list(): List<String> = dir.list()?.filter { !it.endsWith(".tmp") } ?: emptyList()
    }

    private val pulling = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Copies from the walls what the phone does not have or has older, on a thread of its own; [playing]: the phone's
     * own song that is open, which is not changed under the hand; when the walls binned it for one of the same name, that one's
     * place is told to [instead]. [tidy] forgets the kits no song here plays, and says which. [changed] is told after each song or kit that came.
     */
    fun pull(at: String?, playing: () -> Int, instead: (Int) -> Unit, tidy: () -> List<String>, changed: () -> Unit) {
        val s = songs ?: return
        if (!pulling.compareAndSet(false, true)) return
        Thread({
            try {
                // (alone, every wall is asked: a song may be on one of them only, and the one changed last is the one that counts)
                if (at == null && Net.alts.isEmpty()) Net.discover()
                val lists = (if (at != null) listOf(at) else Net.bases()).mapNotNull { w ->
                    Net.execAt(w, "GET", "/api/vms/songs", connectMs = 1500, readMs = 4000).takeIf { it.first in 200..299 }?.second?.let { w to it } }
                val newest = LinkedHashMap<Int, Pair<String, JSONObject>>()
                for ((w, o) in lists) { val l = o.optJSONArray("songs") ?: continue
                    for (i in 0 until l.length()) { val e = l.getJSONObject(i); val had = newest[e.optInt("id")]
                        if (had == null || e.optLong("modified") > had.second.optLong("modified")) newest[e.optInt("id")] = w to e } }
                // (what went to the bin there goes here too, unless it was changed here since: first, so its place is free for what came instead)
                fun gone(open: Boolean) {
                    for ((_, o) in lists) { val bin = o.optJSONArray("bin") ?: continue
                        for (i in 0 until bin.length()) {
                            val e = bin.getJSONObject(i); val id = e.optInt("id")
                            if (id == 0) continue
                            if (id == playing()) {
                                val old = s.find(id)?.takeIf { open && it.modified <= e.optLong("at") } ?: continue
                                instead(s.listing().firstOrNull { it.name == old.name && it.id != id && it.id in newest }?.place ?: continue)
                                for (wait in 1..20) if (id == playing()) Thread.sleep(100)
                            }
                            if (id != playing() && s.takeBinned(id, e.optLong("at"))) changed()
                        }
                    }
                }
                gone(false)
                val looked = HashSet<String>()
                // (its kit before it: a song that can be touched sounds as it was made)
                fun kitFor(wall: String, text: String) { val k = kitOf(text) ?: return; if (looked.add(k) && (k == SamplerStore.HOME || k == WALLS || k !in sampler.kits() || k in sampler.locked()) && kit(wall, if (k == WALLS) SamplerStore.HOME else k)) changed() }
                for ((id, from) in newest) {
                    val (wall, e) = from
                    val modified = e.optLong("modified")
                    val mine = s.find(id)
                    if (id == 0 || id == playing()) continue
                    if (mine != null && modified <= mine.modified) { s.text(mine.place)?.let { kitFor(wall, it) }; continue }
                    if (mine == null && s.binned().any { it.id == id && it.at >= modified }) continue
                    val text = Net.bytesAt(wall, "/api/vms/songs/file?id=$id")?.let { String(it) } ?: continue
                    kitFor(wall, text)
                    // (none of the phone's songs moves for it, least of all the one that plays)
                    val there = e.optInt("place")
                    val place = mine?.place ?: if (there in 0 until VmsSongs.PLACES && s.free(there)) there else (0 until VmsSongs.PLACES).firstOrNull { s.free(it) } ?: break
                    if (s.take(VmsSongs.Song(id, place, e.optString("name"), e.optInt("colour"), e.optBoolean("locked"), modified, e.optInt("tempo", 120)), own(text))) changed()
                }
                gone(true)
                // (a kit came with a song: when the last song that plays it has gone, so does the kit)
                if (lists.isNotEmpty() && tidy().isNotEmpty()) changed()
            } catch (e: Exception) { android.util.Log.w("vms", "from the walls: ${e.message}") } finally { pulling.set(false) }
        }, "vms-pull").apply { isDaemon = true; start() }
    }

    private fun kitOf(song: String): String? = try { JSONObject(song).optJSONObject("sampler")?.optString("kit")?.takeIf { SamplerStore.NAME.matches(it) } } catch (e: Exception) { null }

    /** A song made with the walls' own sounds plays here with those ([WALLS]), not with the phone's. */
    private fun own(song: String): String = if (kitOf(song) != SamplerStore.HOME) song else JSONObject(song).apply { getJSONObject("sampler").put("kit", WALLS) }.toString()

    /** Kit [name] of the wall at [wall], its takes first, so a kit that is here is whole. One that is locked here is the walls' own and follows them. The walls' own sounds are kept as [WALLS]. False: nothing new. */
    private fun kit(wall: String, name: String): Boolean {
        val (code, o) = Net.execAt(wall, "GET", "/api/sampler/kit?name=$name")
        val text = o?.optString("text").orEmpty()
        if (code !in 200..299 || text.isEmpty()) return false
        val to = if (name == SamplerStore.HOME) WALLS else name
        if (to in sampler.kits() && sampler.kit(to) == text) return false
        for (id in sampler.takesOf(text)) if (sampler.file(id) == null) {
            val wav = Net.bytesAt(wall, "/api/sampler/take?id=$id") ?: return false
            if (!sampler.take(id, wav)) return false
        }
        sampler.kit(to, text)
        if (to == WALLS || o!!.optBoolean("locked")) sampler.lock(to, true)
        return true
    }

    companion object { const val WALLS = "walls" }
}
