package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.learn.LogCodec
import io.github.bogdanr.polyorama.core.learn.Progress
import io.github.bogdanr.polyorama.core.learn.Rec
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.random.Random

/**
 * This unit's answer log (plan learn-v1 §6): `files/learn/log/<writer>/<yyyy-MM>.log`, append-only,
 * one [Rec] per line ([LogCodec]). The writer is the unit id plus an epoch made once per install, so
 * a reinstalled unit never reuses sequence numbers. The [Progress] is rebuilt from every file at start
 * and kept up to date as lines are added; nothing else is stored. Thread-safe: the wall and the HTTP
 * threads go through [add] and [read].
 *
 * Other walls' writers are copied in beside this one's ([merge], [LearnSync], 2026-12-12): every wall replays the
 * whole house's answers, so what a child did on one wall counts on all of them. Records are immutable and keyed by
 * (writer, sequence), so copies only ever add lines.
 *
 * Names never go here: records carry the child's id only.
 */
class LearnLog(filesDir: File, unitId: String, private val tableGoal: (String) -> Long = { io.github.bogdanr.polyorama.core.learn.TABLE_FLUENT_MS }) {
    private val root = File(filesDir, "learn/log")
    val writer: String
    private var seq = 0L
    private val lock = Any()
    private var progress = Progress(tableGoal = tableGoal)
    /** Writer → the highest sequence held here (this wall's and the copies). */
    private val maxSeq = HashMap<String, Long>()

    init {
        root.mkdirs()
        val wf = File(filesDir, "learn/writer.txt")
        writer = wf.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.matches(Regex("[0-9a-f]+\\.[0-9a-f]{6}")) }
            ?: "$unitId.${"%06x".format(Locale.US, Random.nextInt(0x1000000))}".also { wf.writeText(it) }
        rebuild()
    }

    /** [f] on the current progress, under the log's lock (keep it short). */
    fun <T> read(f: (Progress) -> T): T = synchronized(lock) { f(progress) }

    /** Appends [make]'s record (given the next sequence number) and applies it; returns it. */
    fun add(make: (seq: Long) -> Rec): Rec = synchronized(lock) {
        val r = make(++seq)
        val f = File(root, "$writer/${MONTH.format(Instant.ofEpochMilli(r.tMs))}.log")
        try {
            f.parentFile?.mkdirs()
            FileOutputStream(f, true).use { out -> out.write((LogCodec.encode(r) + "\n").toByteArray()); out.fd.sync() }
        } catch (e: Exception) {
            AgentLog.add("learn: log write failed (${e.javaClass.simpleName}: ${e.message})")
        }
        maxSeq[writer] = maxOf(maxSeq[writer] ?: 0L, r.seq)
        if (progress.add(writer, r) == Progress.Added.OLDER) rebuild()
        r
    }

    /** Each writer held here and its highest sequence. */
    fun writers(): Map<String, Long> = synchronized(lock) { HashMap(maxSeq) }

    /** [w]'s lines with a sequence above [after], oldest first, at most [limit]. */
    fun lines(w: String, after: Long, limit: Int): List<String> = synchronized(lock) {
        if (!WRITER.matches(w)) return emptyList()
        val out = ArrayList<Pair<Long, String>>()
        File(root, w).listFiles()?.filter { it.name.endsWith(".log") }?.forEach { f ->
            runCatching { f.forEachLine { line -> LogCodec.decode(line)?.let { r -> if (r.seq > after) out += r.seq to line } } }
        }
        out.sortedBy { it.first }.distinctBy { it.first }.take(limit).map { it.second }
    }

    /** Another wall's [w] lines: those not held yet are appended under its folder and applied. Returns how many. */
    fun merge(w: String, lines: List<String>): Int = synchronized(lock) {
        if (w == writer || !WRITER.matches(w)) return 0
        val have = maxSeq[w] ?: 0L
        val fresh = lines.mapNotNull { LogCodec.decode(it) }.filter { it.seq > have }.sortedBy { it.seq }.distinctBy { it.seq }
        if (fresh.isEmpty()) return 0
        var older = false
        try {
            for ((month, recs) in fresh.groupBy { MONTH.format(Instant.ofEpochMilli(it.tMs)) }) {
                val f = File(root, "$w/$month.log")
                f.parentFile?.mkdirs()
                FileOutputStream(f, true).use { out -> out.write(recs.joinToString("") { LogCodec.encode(it) + "\n" }.toByteArray()); out.fd.sync() }
            }
        } catch (e: Exception) {
            AgentLog.add("learn: copy of $w failed (${e.javaClass.simpleName}: ${e.message})")
            return 0
        }
        for (r in fresh) if (progress.add(w, r) == Progress.Added.OLDER) older = true
        maxSeq[w] = fresh.last().seq
        if (older) rebuild()
        fresh.size
    }

    /** Every line of every writer, replayed into a fresh [progress]. */
    fun rebuild() = synchronized(lock) {
        val lines = ArrayList<Pair<String, Rec>>()
        root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            dir.listFiles()?.filter { it.name.endsWith(".log") }?.sortedBy { it.name }?.forEach { f ->
                try {
                    f.forEachLine { line -> LogCodec.decode(line)?.let { lines += dir.name to it } }
                } catch (e: Exception) {
                    AgentLog.add("learn: can't read ${f.name} (${e.message})")
                }
            }
        }
        seq = maxOf(seq, lines.filter { it.first == writer }.maxOfOrNull { it.second.seq } ?: 0L)
        maxSeq.clear()
        for ((w, r) in lines) maxSeq[w] = maxOf(maxSeq[w] ?: 0L, r.seq)
        progress = Progress.rebuild(lines, tableGoal = tableGoal)
        AgentLog.add("learn: log replayed (${lines.size} lines, writer $writer)")
    }

    private companion object {
        val WRITER = Regex("[0-9a-f]+\\.[0-9a-f]{6}")
        val MONTH: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM", Locale.US).withZone(ZoneOffset.UTC)
    }
}
