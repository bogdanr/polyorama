package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * The songs of one device (pad layout plan VP3): [PLACES] places, a pad each, and a bin.
 *
 * A song is a session file ([VmsSession]) named `<id>.json`, with more keys beside the session's own: `id` (never 0;
 * the same on every device that has the song), `name`, `colour` (0-5, one of the six accents: a copy keeps its
 * parent's, so the variations of one song look alike), `locked` and `modified` (ms since 1970). `index.json` says which
 * id is at which place, what is in the bin and since when, which song played last and the colour the newest family
 * took:
 *
 * ```
 * {"format":"polyorama.vms.songs","places":[1,null,5120377,…],"bin":[{"id":90133,"at":1766260000000}],"playing":1,"colour":2}
 * ```
 *
 * Nothing here loses a song. A place that is written over by anything but [save] of the song that is there sends the
 * old song to the bin first, where it stays [BIN_MS] before [purge] takes it for good. A file that cannot be read is
 * left where it is, keeps its place taken and is named by [problems]; nothing here writes or deletes it. An index that
 * cannot be read is kept beside the new one ([INDEX_KEPT]), and the songs' files are given places again.
 *
 * Every device has every song: copying between devices is done by whoever owns the network, with [listing], [binned],
 * [take] and [takeBinned]. The later change wins, by `modified`; a change of a song's place counts as one.
 *
 * Whoever draws asks [at], [find] and [listing]: they never wait and never touch a file. Everything else is done one
 * at a time, and most of it reads or writes files: not for a thread that draws.
 */
class VmsSongs(
    private val store: Store,
    /** The time, ms since 1970: what the `now` of every change is when none is given. */
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** The word a new song is named with, in the language of the device: "Song 3". */
    private val word: String = "Song",
) {
    /** Where the files are: a folder on a device, a map in a test. A name is a file's name, with no folder. */
    interface Store {
        /** The file's text, or null when there is none. */
        fun read(name: String): String?
        /** The whole file at once: a reader never sees half of it. */
        fun write(name: String, text: String)
        fun delete(name: String)
        /** Every file's name. */
        fun list(): List<String>
    }

    /** A song as a place shows it: for the wall's tiles, the phone's list, and a listing for another device. */
    data class Song(val id: Int, val place: Int, val name: String, val colour: Int, val locked: Boolean, val modified: Long,
        /** The song's tempo, from its session. */
        val tempo: Int)

    /** A song in the bin: [at] is when it went there (ms since 1970). */
    data class Binned(val id: Int, val at: Long, val name: String, val colour: Int)

    private val ids = IntArray(PLACES)                          // the id at each place; 0 = none
    private val shown = AtomicReferenceArray<Song?>(PLACES)     // what each place holds; null also where the file cannot be read
    private val bin = ArrayList<Binned>()
    private val unread = LinkedHashSet<String>()                // files that could not be read
    private var family = -1                                     // the colour the newest family took; -1 = none yet
    private val numbered = Regex("^" + Regex.escape(word) + " (\\d+)( [a-z]{1,2})?$")
    private val random = java.util.Random()

    /** True until the first thing is written: no `index.json` was there (first use: [adopt]). */
    @Volatile var fresh: Boolean
        private set
    /** The id of the song that played last ([played]); 0 = none. */
    @Volatile var playing = 0
        private set

    init {
        val raw = store.read(INDEX)
        fresh = raw == null
        val index = raw?.let { try { MiniJson.obj(it).takeIf { o -> o["format"] == FORMAT } } catch (e: Exception) { null } }
        var changed = false
        if (raw != null && index == null) { unread.add(INDEX); store.write(INDEX_KEPT, raw); changed = true }
        (index?.get("places") as? List<*>)?.forEachIndexed { place, v ->
            val id = (v as? Number)?.toInt() ?: return@forEachIndexed
            if (place >= PLACES || id !in 1..MAX_ID || knows(id)) { changed = true; return@forEachIndexed }
            ids[place] = id
            val s = read(id, place)
            if (s == null) unread.add(file(id)) else shown.set(place, s)
        }
        (index?.get("bin") as? List<*>)?.forEach { v ->
            val m = v as? Map<*, *> ?: return@forEach
            val id = (m["id"] as? Number)?.toInt() ?: return@forEach
            val text = store.read(file(id))
            // (a binned song whose file is gone was being taken for good when the device stopped)
            if (id !in 1..MAX_ID || knows(id) || text == null) { changed = true; return@forEach }
            val s = song(id, 0, session(text))
            if (s == null) unread.add(file(id))
            bin.add(Binned(id, (m["at"] as? Number)?.toLong() ?: 0L, s?.name ?: "", s?.colour ?: 0))
        }
        playing = (index?.get("playing") as? Number)?.toInt() ?: 0
        family = ((index?.get("colour") as? Number)?.toInt() ?: -1).coerceIn(-1, COLOURS - 1)
        // a song's file the index does not name (the index was lost, or the device stopped between the two): a place again, or with none left the bin
        for (name in store.list().sorted()) {
            val id = SONG_FILE.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (id !in 1..MAX_ID || knows(id)) continue
            val s = read(id, 0)
            if (s == null) { unread.add(name); continue }
            val to = (0 until PLACES).firstOrNull { ids[it] == 0 }
            if (to == null) bin.add(Binned(id, clock(), s.name, s.colour)) else { ids[to] = id; shown.set(to, s.copy(place = to)) }
            changed = true
        }
        if (changed) index()
    }

    // ---- asking (no file is touched) -----------------------------------------------------------------

    /** The song at [place], or null: an empty place, one out of range, or one whose file cannot be read. */
    fun at(place: Int): Song? = if (place in 0 until PLACES) shown.get(place) else null

    /** The song [id] where it is, or null when no place has it. */
    fun find(id: Int): Song? { for (p in 0 until PLACES) shown.get(p)?.let { if (it.id == id) return it }; return null }

    /** True when [place] holds nothing at all: a new song can be made there. (A file that cannot be read keeps its place taken.) */
    @Synchronized fun free(place: Int): Boolean = place in 0 until PLACES && ids[place] == 0

    /** True when this device has a song [id], at a place or in the bin. */
    @Synchronized fun knows(id: Int): Boolean = id in ids || bin.any { it.id == id }

    /** Every song there is, by place: what another device is told ([take]), and what a list shows. */
    fun listing(): List<Song> = (0 until PLACES).mapNotNull { shown.get(it) }

    /** What is in the bin, the oldest first. */
    @Synchronized fun binned(): List<Binned> = bin.toList()

    /** The files that could not be read, by name: for a log, and for whoever looks after the device. */
    @Synchronized fun problems(): List<String> = unread.toList()

    /** The time now, ms since 1970, as this store counts it. */
    fun now(): Long = clock()

    /** An id no song of this device has: for a new song, made by the device that asks for it. */
    @Synchronized fun newId(): Int { while (true) { val id = randomId(random); if (!knows(id)) return id } }

    // ---- names and colours ---------------------------------------------------------------------------

    private fun names(): Set<String> = HashSet<String>().apply { for (p in 0 until PLACES) shown.get(p)?.let { add(it.name) }; for (b in bin) add(b.name) }

    /** The name of a new song: "Song 3", the lowest number no song has (a song in the bin keeps its number: it may come back). */
    @Synchronized fun nextName(): String {
        val used = names().mapNotNull { numbered.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        var n = 1
        while (n in used) n++
        return "$word $n"
    }

    /** The colour of a new song that is no copy: the next of the six after the one the newest family took. */
    @Synchronized fun nextColour(): Int = (family + 1) % COLOURS

    /**
     * The name of a copy of the song named [parent]: the parent's with the next free letter, "Song 3 b", "Song 3 c"…
     * (after z: aa, ab…). A copy of a copy is named after the first one: "Song 3 b" gives "Song 3 c".
     */
    @Synchronized fun copyName(parent: String): String {
        val base = (COPY.find(parent)?.groupValues?.get(1) ?: parent).take(NAME_MAX - 3)
        val used = names()
        var n = 2
        while (true) { val name = "$base ${letters(n)}"; if (name !in used) return name; n++ }
    }

    // ---- songs -----------------------------------------------------------------------------------------

    /** The file of the song at [place] as it is: the session, and the song's own keys. Null when there is none. */
    /** Every song's file, those in the bin too. */
    @Synchronized fun texts(): List<String> = (listing().map { it.id } + bin.map { it.id }).mapNotNull { store.read(file(it)) }
    @Synchronized fun text(place: Int): String? = at(place)?.let { store.read(file(it.id)) }

    /** A song as a file to take away (a backup, a friend's): the same text. [import] takes it back. */
    fun export(place: Int): String? = text(place)

    /**
     * A new song [id] at [place], with the session in [text] (its own keys, if it has any, are not kept). What was at
     * the place goes to the bin first. False, and nothing done, when [text] is not a session, the id is no id or one
     * this device has (in the bin too), or the place holds a file that cannot be read.
     */
    @Synchronized fun put(place: Int, id: Int, text: String, name: String, colour: Int, now: Long = clock()): Boolean {
        if (place !in 0 until PLACES || id !in 1..MAX_ID || knows(id) || file(id) in unread) return false
        val o = session(text) ?: return false
        if (!vacate(place, now)) return false
        write(o, Song(id, place, named(name) ?: nextName(), colour.coerceIn(0, COLOURS - 1), false, now, tempoOf(o)), fresh = true)
        index()
        return true
    }

    /**
     * The song [id] that plays at [place] is written as it is now ([text], its session): what the device that is heard
     * does as the song changes. True when something was written. Nothing is, when the song is locked or [text] holds
     * what the file already does (`modified` only moves with a change).
     *
     * The heard device's song wins its place: when this store has the song elsewhere it is moved here, when it is in
     * the bin it comes back, when the store has never had it it is made here (named and coloured as a new one); what
     * was at the place goes to the bin first.
     */
    @Synchronized fun save(place: Int, id: Int, text: String, now: Long = clock()): Boolean {
        if (place !in 0 until PLACES || id !in 1..MAX_ID || file(id) in unread) return false
        val o = session(text) ?: return false
        var s = shown.get(place)?.takeIf { it.id == id }
        var keep: Map<String, Any?>? = null             // the file's own session, when that is what stays
        if (s == null) {
            val elsewhere = find(id)
            val binned = bin.firstOrNull { it.id == id }
            if (elsewhere == null && binned == null) return put(place, id, text, nextName(), nextColour(), now)
            val old = store.read(file(id))?.let { session(it) } ?: return false
            s = song(id, place, old) ?: return false
            if (!vacate(place, now)) return false
            if (elsewhere != null) clear(elsewhere.place) else bin.remove(binned)
            // (its new place is a change of its own, written even when the song is locked or holds the same)
            if (s.locked || body(o) == body(old)) keep = old
        } else {
            if (s.locked) return false
            val old = store.read(file(id))?.let { session(it) }
            if (old != null && body(o) == body(old)) return false
        }
        if (keep != null) write(keep, s.copy(modified = now)) else write(o, s.copy(modified = now, tempo = tempoOf(o)))
        index()
        return true
    }

    /** The song at [place] is named [name] from now on. False when there is none, or the name is empty. */
    @Synchronized fun rename(place: Int, name: String, now: Long = clock()): Boolean {
        val s = at(place) ?: return false
        return rewrite(s.copy(name = named(name) ?: return false, modified = now))
    }

    /** The song at [place] is locked ([on]: it loads the same every time, what is changed while it plays is not written), or open again. */
    @Synchronized fun lock(place: Int, on: Boolean, now: Long = clock()): Boolean {
        val s = at(place) ?: return false
        return s.locked == on || rewrite(s.copy(locked = on, modified = now))
    }

    /** The song at [from] goes to the empty place [to]. False when there is none, or [to] is taken. */
    @Synchronized fun move(from: Int, to: Int, now: Long = clock()): Boolean {
        val s = at(from) ?: return false
        if (to !in 0 until PLACES || ids[to] != 0) return false
        clear(from)
        if (!rewrite(s.copy(place = to, modified = now))) { ids[from] = s.id; shown.set(from, s); return false }
        return true
    }

    /** The song at [place] goes to the bin; its file stays, for [BIN_MS]. False when there is none. */
    @Synchronized fun bin(place: Int, now: Long = clock()): Boolean {
        if (at(place) == null) return false
        vacate(place, now); index()
        return true
    }

    /**
     * The binned song [id] comes back, to [place] (what is there goes to the bin first). False when the bin has no
     * such song, its file cannot be read, or the place holds one that cannot.
     */
    @Synchronized fun restore(id: Int, place: Int, now: Long = clock()): Boolean {
        val b = bin.firstOrNull { it.id == id } ?: return false
        if (place !in 0 until PLACES) return false
        val o = store.read(file(id))?.let { session(it) } ?: return false
        val s = song(id, place, o) ?: return false
        if (!vacate(place, now)) return false
        bin.remove(b)
        write(o, s.copy(modified = now))
        index()
        return true
    }

    /** What has been in the bin for [BIN_MS] goes for good; how many songs that was. (A file that cannot be read is left, and named by [problems].) */
    @Synchronized fun purge(now: Long = clock()): Int {
        val gone = bin.filter { now - it.at >= BIN_MS }
        if (gone.isEmpty()) return 0
        for (b in gone) { val text = store.read(file(b.id)); if (text == null || session(text) != null) store.delete(file(b.id)) else unread.add(file(b.id)) }
        bin.removeAll(gone.toSet())
        index()
        return gone.size
    }

    /**
     * A session file from elsewhere ([text]: a song taken away with [export], or any session, of the first version
     * too) becomes a song at [place], with an id of its own. It keeps its name (with the next free letter when a song
     * here has that name) and its colour when it has them. What was at the place goes to the bin first. Null when it
     * went well, else why not, in a few words.
     */
    @Synchronized fun import(place: Int, text: String, now: Long = clock()): String? {
        if (place !in 0 until PLACES) return "no such place"
        val o = session(text) ?: return "not a VMS-1 session"
        val name = named(o["name"] as? String)?.let { if (it in names()) copyName(it) else it } ?: nextName()
        val colour = (o["colour"] as? Number)?.toInt()?.takeIf { it in 0 until COLOURS } ?: nextColour()
        return if (put(place, newId(), text, name, colour, now)) null else "the place holds a file that cannot be read"
    }

    /**
     * A song that is made elsewhere and brought to every device (the starting songs) under the same [id] on each, so
     * two of them never end with it twice. A song [id] that is here is written anew where it stands (from the bin it
     * comes back to [place]); it keeps its lock. Null when it went well, else why not, in a few words.
     */
    @Synchronized fun bring(place: Int, id: Int, text: String, now: Long = clock()): String? {
        if (id !in 2..MAX_ID) return "no such id"
        if (file(id) in unread) return "the song's file cannot be read"
        val o = session(text) ?: return "not a VMS-1 session"
        val here = find(id)
        val binned = bin.firstOrNull { it.id == id }
        val to = here?.place ?: place
        if (to !in 0 until PLACES) return "no such place"
        if (here == null && !vacate(to, now)) return "the place holds a file that cannot be read"
        if (binned != null) bin.remove(binned)
        val name = named(o["name"] as? String) ?: here?.name ?: nextName()
        val colour = (o["colour"] as? Number)?.toInt()?.takeIf { it in 0 until COLOURS } ?: here?.colour ?: nextColour()
        write(o, Song(id, to, name, colour, here?.locked ?: false, now, tempoOf(o)), fresh = here == null && binned == null)
        index()
        return null
    }

    /**
     * First use (no `index.json`, nothing here yet): the session a device had before there were songs ([text], its old
     * `session.json`; [modified]: when that file was last written) becomes Song 1 at the first place, under the id
     * every device gives its first song ([FIRST_ID]), so the walls of a room, which all kept the same session, end
     * with one Song 1 and not one each. False when this is not the first use, or [text] is not a session.
     */
    @Synchronized fun adopt(text: String, modified: Long = 0): Boolean {
        if (!fresh || ids.any { it != 0 } || bin.isNotEmpty()) return false
        return put(0, FIRST_ID, text, nextName(), nextColour(), modified)
    }

    /** Song [id] is the one that plays now: kept, so the device starts with it next time. */
    @Synchronized fun played(id: Int) { if (id != playing) { playing = id; index() } }

    // ---- other devices ---------------------------------------------------------------------------------

    /**
     * A song as another device has it ([song], an entry of its [listing], and [text], its file). The later change
     * wins: nothing is taken when this device's own is as new, or when the song went to the bin here after that change
     * (a song changed or brought back since comes out of the bin). True when it was taken.
     *
     * It goes to the place it has there. When another song is at that place here, the one changed later keeps it (alike:
     * the lower id) and the other goes to an empty place (where the taken one was here, else the first), which is a
     * change of its own, so the other device hears of it. With no place left, nothing is taken: no song goes to the
     * bin because of another device's.
     */
    @Synchronized fun take(song: Song, text: String, now: Long = clock()): Boolean {
        if (song.id !in 1..MAX_ID || song.place !in 0 until PLACES || file(song.id) in unread) return false
        val binned = bin.firstOrNull { it.id == song.id }
        if (binned != null && song.modified <= binned.at) return false
        val mine = find(song.id)
        if (mine != null && song.modified <= mine.modified) return false
        val o = session(text) ?: return false
        var place = song.place
        var displaced: Song? = null
        var to = -1
        if (ids[place] != 0 && ids[place] != song.id) {
            val there = shown.get(place)
            val empty = mine?.place ?: (0 until PLACES).firstOrNull { ids[it] == 0 } ?: return false
            if (there != null && (there.modified < song.modified || (there.modified == song.modified && there.id > song.id))) { displaced = there; to = empty }
            else place = empty
        }
        if (mine != null) clear(mine.place)
        if (displaced != null) {
            clear(place)
            // (its file gone unreadable just now: the bin keeps its id known)
            if (!rewrite(displaced.copy(place = to, modified = now))) bin.add(Binned(displaced.id, now, displaced.name, displaced.colour))
        }
        if (binned != null) bin.remove(binned)
        write(o, Song(song.id, place, named(song.name) ?: nextName(), song.colour.coerceIn(0, COLOURS - 1), song.locked, if (place == song.place) song.modified else now, tempoOf(o)),
            fresh = mine == null && binned == null)
        index()
        return true
    }

    /**
     * Another device sent song [id] to its bin at [at]: it goes to the bin here too, unless this device changed it
     * since. True when it went.
     */
    @Synchronized fun takeBinned(id: Int, at: Long): Boolean {
        val mine = find(id) ?: return false
        if (mine.modified > at) return false
        clear(mine.place); bin.add(Binned(id, at, mine.name, mine.colour)); index()
        return true
    }

    // ---- files -----------------------------------------------------------------------------------------

    private fun file(id: Int) = "$id.json"

    private fun read(id: Int, place: Int): Song? = song(id, place, store.read(file(id))?.let { session(it) })

    /** What a song's file says of it; null when [o] is no session. */
    private fun song(id: Int, place: Int, o: Map<String, Any?>?): Song? {
        o ?: return null
        return Song(id, place, named(o["name"] as? String) ?: word, ((o["colour"] as? Number)?.toInt() ?: 0).coerceIn(0, COLOURS - 1), o["locked"] == true,
            (o["modified"] as? Number)?.toLong() ?: 0L, tempoOf(o))
    }

    /** The song [s] is written with the session in [o], and is what its place shows. A song this device did not have ([fresh]) may be the newest family ([nextColour]). */
    private fun write(o: Map<String, Any?>, s: Song, fresh: Boolean = false) {
        val keys = LinkedHashMap(o)
        for (k in META) keys.remove(k)
        keys["id"] = s.id; keys["name"] = s.name; keys["colour"] = s.colour; keys["locked"] = s.locked; keys["modified"] = s.modified
        store.write(file(s.id), MiniJson.write(keys))
        ids[s.place] = s.id; shown.set(s.place, s)
        if (fresh && s.colour == nextColour()) family = s.colour
    }

    /** The song [s] with the session its file has: what changed is its name, its lock, its place or its date. False when the file cannot be read. */
    private fun rewrite(s: Song): Boolean {
        val o = store.read(file(s.id))?.let { session(it) } ?: return false
        write(o, s); index()
        return true
    }

    private fun clear(place: Int) { ids[place] = 0; shown.set(place, null) }

    /** Whatever is at [place] goes to the bin; false when it cannot (a file that cannot be read stays where it is). */
    private fun vacate(place: Int, now: Long): Boolean {
        if (ids[place] == 0) return true
        val s = shown.get(place) ?: return false
        bin.add(Binned(s.id, now, s.name, s.colour)); clear(place)
        return true
    }

    private fun index() {
        fresh = false
        store.write(INDEX, MiniJson.write(linkedMapOf("format" to FORMAT, "places" to ids.map { if (it == 0) null else it },
            "bin" to bin.map { linkedMapOf("id" to it.id, "at" to it.at) }, "playing" to playing, "colour" to family)))
    }

    private fun named(name: String?): String? = name?.trim()?.take(NAME_MAX)?.takeIf { it.isNotEmpty() }

    companion object {
        /** How many places there are: two banks of a pad's sixteen. */
        const val PLACES = 32
        /** The accents a song's colour is one of. */
        const val COLOURS = 6
        /** How long a song stays in the bin. */
        const val BIN_MS = 30L * 24 * 60 * 60 * 1000
        const val INDEX = "index.json"
        /** Where an `index.json` that could not be read is kept. */
        const val INDEX_KEPT = "index.unreadable.json"
        const val FORMAT = "polyorama.vms.songs"
        /** The id of a device's first song, the session it had before there were songs ([adopt]). */
        const val FIRST_ID = 1
        /** The highest id: one travels in three bytes of an op ([VmsOp.SONG_NEW]). */
        const val MAX_ID = 0xFFFFFF
        /** How long a name can be. */
        const val NAME_MAX = 40
        private val META = arrayOf("id", "name", "colour", "locked", "modified")
        private val SONG_FILE = Regex("^(\\d{1,8})\\.json$")
        private val COPY = Regex("^(.*\\S) [a-z]{1,2}$")
        private val TAIL_ID = Regex(",\"id\":(\\d{1,8})\\}\\s*$")

        /** An id for a new song, from a device that has no songs of its own to compare with: any but 0 and [FIRST_ID]. */
        fun randomId(random: java.util.Random = java.util.Random()): Int = 2 + random.nextInt(MAX_ID - 1)

        /** The id a session's text says it is the song of, as [VmsSession.write] ends it; null when it says none. */
        fun idOf(text: String): Int? = TAIL_ID.find(text, maxOf(0, text.length - 24))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..MAX_ID }

        /** [text] as a session's keys; null when it is not a session this version can read. */
        private fun session(text: String): Map<String, Any?>? =
            try { if (text.length > 1_000_000) null else MiniJson.obj(text).takeIf { VmsSession.readable(it) } } catch (e: Exception) { null }

        /** The session in [o] without the song's own keys: two files of the same body hold the same song. */
        private fun body(o: Map<String, Any?>): String = MiniJson.write(LinkedHashMap(o).apply { for (k in META) remove(k) })

        private fun tempoOf(o: Map<String, Any?>): Int = ((o["tempo"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 120.0).coerceIn(VmsClock.MIN_BPM, VmsClock.MAX_BPM).toInt()

        /** The [n]th ending of a copy's name: 1 = a (the parent itself, which has none), 2 = b … 26 = z, 27 = aa, 28 = ab… */
        private fun letters(n: Int): String {
            var k = n
            val s = StringBuilder()
            while (k > 0) { k--; s.insert(0, 'a' + k % 26); k /= 26 }
            return s.toString()
        }
    }
}
