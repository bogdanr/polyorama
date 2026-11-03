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
 * Names never go here: records carry the child's id only.
 */
class LearnLog(filesDir: File, unitId: String) {
    private val root = File(filesDir, "learn/log")
    val writer: String
    private var seq = 0L
    private val lock = Any()
    private var progress = Progress()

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
        if (progress.add(writer, r) == Progress.Added.OLDER) rebuild()
        r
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
        progress = Progress.rebuild(lines)
        AgentLog.add("learn: log replayed (${lines.size} lines, writer $writer)")
    }

    private companion object {
        val MONTH: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM", Locale.US).withZone(ZoneOffset.UTC)
    }
}
