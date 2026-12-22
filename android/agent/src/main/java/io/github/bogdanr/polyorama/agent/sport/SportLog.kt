package io.github.bogdanr.polyorama.agent.sport

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.learn.HouseLog
import io.github.bogdanr.polyorama.core.sport.SportRec
import io.github.bogdanr.polyorama.core.sport.SportState
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/**
 * The house's training log on this wall (plan sport-v1), like `LearnLog`: `files/sport/log/<writer>/<yyyy-MM>.log`,
 * append-only, one [SportRec] a line; the other walls' writers are copied in beside it (`LearnSync`), so a session on
 * one wall counts on all. Every person's [SportState] is rebuilt from it when it changed. Ids only, never a name.
 */
class SportLog(filesDir: File, unitId: String) : HouseLog {
    private val root = File(filesDir, "sport/log")
    override val writer: String
    private val lock = Any()
    private val recs = ArrayList<SportRec>()
    private val maxSeq = HashMap<String, Long>()
    private var states: Map<String, SportState>? = null

    init {
        root.mkdirs()
        val wf = File(filesDir, "sport/writer.txt")
        writer = wf.takeIf { it.exists() }?.readText()?.trim()?.takeIf { WRITER.matches(it) }
            ?: "$unitId.${"%06x".format(Locale.US, Random.nextInt(0x1000000))}".also { wf.writeText(it) }
        root.listFiles()?.filter { it.isDirectory && WRITER.matches(it.name) }?.forEach { dir ->
            dir.listFiles()?.filter { it.name.endsWith(".log") }?.sortedBy { it.name }?.forEach { f ->
                try {
                    f.forEachLine { line -> SportRec.decode(line)?.let { hold(dir.name, it) } }
                } catch (e: Exception) {
                    AgentLog.add("sport: can't read ${f.name} (${e.message})")
                }
            }
        }
        AgentLog.add("sport: log replayed (${recs.size} lines, writer $writer)")
    }

    private fun hold(w: String, r: SportRec) {
        recs += r
        maxSeq[w] = maxOf(maxSeq[w] ?: 0L, r.seq)
        states = null
    }

    /** What [who] can do now; an empty one for someone who never trained. */
    fun state(who: String): SportState = synchronized(lock) {
        (states ?: SportState.rebuild(recs).also { states = it })[who] ?: SportState(emptyList())
    }

    /** The id the session [id] was written with, when [who] has it now (a move is written against that id). */
    fun wroteBy(who: String, id: Long): String? = synchronized(lock) {
        val now = HashMap<String, String>()
        for (r in recs.filter { it.session == id }.sortedBy { it.tMs }) if (r is SportRec.Move) now[r.who] = r.to else now.putIfAbsent(r.who, r.who)
        now.entries.firstOrNull { it.value == who }?.key
    }

    /** Appends [make]'s record (given the next sequence number). */
    fun add(make: (seq: Long) -> SportRec) = synchronized(lock) {
        val r = make((maxSeq[writer] ?: 0L) + 1)
        try {
            write(writer, listOf(r))
        } catch (e: Exception) {
            AgentLog.add("sport: log write failed (${e.javaClass.simpleName}: ${e.message})")
        }
        hold(writer, r)
    }

    private fun write(w: String, rs: List<SportRec>) {
        for ((month, l) in rs.groupBy { MONTH.format(Instant.ofEpochMilli(it.tMs)) }) {
            val f = File(root, "$w/$month.log")
            f.parentFile?.mkdirs()
            FileOutputStream(f, true).use { out -> out.write(l.joinToString("") { SportRec.encode(it) + "\n" }.toByteArray()); out.fd.sync() }
        }
    }

    override fun writers(): Map<String, Long> = synchronized(lock) { HashMap(maxSeq) }

    override fun lines(w: String, after: Long, limit: Int): List<String> = synchronized(lock) {
        if (!WRITER.matches(w)) return emptyList()
        val out = ArrayList<SportRec>()
        File(root, w).listFiles()?.filter { it.name.endsWith(".log") }?.forEach { f ->
            runCatching { f.forEachLine { line -> SportRec.decode(line)?.let { if (it.seq > after) out += it } } }
        }
        out.sortedBy { it.seq }.distinctBy { it.seq }.take(limit).map { SportRec.encode(it) }
    }

    override fun merge(w: String, lines: List<String>): Int = synchronized(lock) {
        if (w == writer || !WRITER.matches(w)) return 0
        val have = maxSeq[w] ?: 0L
        val fresh = lines.mapNotNull { SportRec.decode(it) }.filter { it.seq > have }.sortedBy { it.seq }.distinctBy { it.seq }
        if (fresh.isEmpty()) return 0
        try {
            write(w, fresh)
        } catch (e: Exception) {
            AgentLog.add("sport: copy of $w failed (${e.javaClass.simpleName}: ${e.message})")
            return 0
        }
        for (r in fresh) hold(w, r)
        fresh.size
    }

    private companion object {
        val WRITER = Regex("[0-9a-f]+\\.[0-9a-f]{6}")
        val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM", Locale.US).withZone(ZoneOffset.UTC)
    }
}
