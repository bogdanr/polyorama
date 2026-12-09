package io.github.bogdanr.polyorama.agent.cast

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What happened to casts on this wall, kept across agent restarts and reboots (plan cast-v1 CA4: the
 * owner's cast on p3 dropped, and the agent's own log was gone by the time we looked). A few lines
 * per cast, the last [KEEP]; `GET /api/info` -> `cast.recent`.
 */
object CastLog {
    private const val FILE = "cast_log.txt"
    private const val KEEP = 60
    @Volatile private var dir: File? = null
    private val lines = ArrayDeque<String>()

    fun start(ctx: Context) {
        dir = ctx.filesDir
        synchronized(lines) {
            lines.clear()
            runCatching { File(ctx.filesDir, FILE).readLines().takeLast(KEEP).forEach { lines.addLast(it) } }
        }
    }

    fun add(msg: String) {
        AgentLog.add("cast: $msg")
        val line = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(Date()) + " " + msg
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > KEEP) lines.removeFirst()
            val d = dir ?: return
            runCatching { File(d, FILE).writeText(lines.joinToString("\n", postfix = "\n")) }
        }
    }

    fun recent(n: Int = 15): List<String> = synchronized(lines) { lines.toList().takeLast(n) }
}
