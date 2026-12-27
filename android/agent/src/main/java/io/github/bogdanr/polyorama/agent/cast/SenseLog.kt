package io.github.bogdanr.polyorama.agent.cast

import android.content.Context
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.cast.CastSense
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The record of [CastSense]: what each cast told this wall, and whether that would have been music or a
 * video. Dev builds only, and nothing acts on it. It names what was played, so it stays out of the agent's
 * log and of `/api/info`: a file of its own, the last [KEEP] lines, `GET /api/dev/cast`.
 */
class SenseLog(private val ctx: Context) {
    private companion object { const val FILE = "cast_sense.txt"; const val KEEP = 600 }

    private val on = Sys.devBuild(ctx)
    private val sense = CastSense()
    private val lines = ArrayDeque<String>()
    private var loaded = false
    /** One thread, gone when idle: the lamp's loop and the volume never wait for the file. */
    private val io = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue(64),
        { r -> Thread(r, "cast-sense").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy())
        .apply { allowCoreThreadTimeOut(true) }

    fun note(what: CastSense.() -> List<String>) {
        if (!on) return
        val atMs = System.currentTimeMillis()
        try {
            synchronized(this) {
                val new = sense.what()
                if (new.isEmpty()) return
                load()
                val at = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(Date(atMs))
                new.forEach { lines.addLast("$at $it") }
                while (lines.size > KEEP) lines.removeFirst()
            }
            io.execute { save() }
        } catch (e: Exception) { CrashLog.caught("cast sense", e) }
    }

    fun dump(): String = synchronized(this) { load(); lines.joinToString("\n", postfix = "\n") }

    private fun save() {
        val text = dump()
        runCatching { File(ctx.filesDir, FILE).writeText(text) }
    }

    private fun load() {
        if (loaded) return
        loaded = true
        runCatching { File(ctx.filesDir, FILE).readLines().takeLast(KEEP).filter { it.isNotBlank() }.forEach { lines.addLast(it) } }
    }
}
