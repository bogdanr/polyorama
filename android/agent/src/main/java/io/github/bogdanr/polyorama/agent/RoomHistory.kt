package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.core.room.Room
import java.io.File

/**
 * The last [MAX] rooms this unit saw (room plan v8 A0.3 / v9): restorable from Easy and Advanced,
 * so switching modes or "Start over" never loses the session's work. Local to the unit (every
 * unit sees every change through the cluster document, so each keeps the same list).
 *
 * File format: entries separated by a line `@@ <id> <time ms> <label>`, followed by the room text.
 */
class RoomHistory(private val file: File) {
    class Entry(val id: String, val time: Long, val label: String, val text: String) {
        val room: Room get() = Room.decode(text)
    }

    private val entries = ArrayList<Entry>()
    private var last: String? = null

    init {
        try { if (file.exists()) parse(file.readText()) } catch (e: Exception) { AgentLog.add("room history: ${e.message}") }
        last = entries.lastOrNull()?.text
    }

    /** A room the cluster now holds (only when it differs from the previous one). */
    @Synchronized
    fun record(text: String?) {
        if (text.isNullOrBlank() || text == last) return
        // Back to a room already in the list (toggled back, restored): no second copy.
        val body = text.trimEnd()
        if (entries.any { same(it.text, body) }) { last = text; return }
        add(text, "")
    }

    /** Same room apart from its revision counter (every save bumps `rev`). */
    private fun same(a: String, b: String): Boolean = strip(a) == strip(b)
    private fun strip(t: String) = io.github.bogdanr.polyorama.core.text.FastText.lines(t).filterNot { it.startsWith("rev ") }.joinToString("\n")

    /** An explicit copy, e.g. right before "Start over". */
    @Synchronized
    fun keep(text: String, label: String) = add(text, label)

    @Synchronized
    fun get(id: String): String? = entries.firstOrNull { it.id == id }?.text

    @Synchronized
    fun list(): List<Entry> = entries.toList().asReversed()

    private fun add(text: String, label: String) {
        val now = System.currentTimeMillis()
        val id = java.lang.Long.toString(now, 36) + entries.size
        entries += Entry(id, now, label.replace('\n', ' ').take(60), text.trimEnd())
        while (entries.size > MAX) entries.removeAt(0)
        last = text
        save()
    }

    private fun save() {
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(entries.joinToString("") { "@@ ${it.id} ${it.time} ${it.label}\n${it.text}\n" })
            tmp.renameTo(file)
        } catch (e: Exception) {
            AgentLog.add("room history: save: ${e.message}")
        }
    }

    private fun parse(s: String) {
        var head: List<String>? = null
        val body = StringBuilder()
        fun flush() {
            val h = head ?: return
            entries += Entry(h[1], h[2].toLongOrNull() ?: 0, h.drop(3).joinToString(" "), body.toString().trimEnd())
        }
        for (l in io.github.bogdanr.polyorama.core.text.FastText.lines(s)) {
            if (l.startsWith("@@ ")) {
                flush(); body.setLength(0)
                head = l.split(' ').takeIf { it.size >= 3 }
            } else if (head != null) body.append(l).append('\n')
        }
        flush()
        while (entries.size > MAX) entries.removeAt(0)
    }

    companion object { const val MAX = 20 }
}
