package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import java.io.BufferedReader
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Keeps every Android sound on the projector's own speaker while the room's live output holds the USB card
 * ([LiveOut] says why). Android's audio policy has "preferred devices" per kind of sound, for root only and not
 * reachable by a shell command, so a helper runs beside the agent as root (`app_process`, [SoundRouteTool]) and is
 * told when. It takes about a second to start, so it is started once and stays; it answers in milliseconds, and it
 * gives Android its card back by itself when the agent goes away (its input ends).
 *
 * (The older "force use" setting does nothing on a HY450: its policy looks for a USB card first.)
 */
class SoundRoute(private val ctx: Context) {
    private var proc: Process? = null
    private val answers = LinkedBlockingQueue<String>()

    /** Starts the helper if it does not run. It may take a second or two. */
    @Synchronized fun ready(): Boolean {
        if (proc?.isAlive == true) return true
        answers.clear()
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val p = ProcessBuilder(Sys.SU, "-c", MagiskQuiet.prefix() +
                "export CLASSPATH=${ctx.applicationInfo.sourceDir}; exec app_process /system/bin ${SoundRouteTool::class.java.name}").redirectErrorStream(true).start()
            proc = p
            Thread({ runCatching { p.inputStream.bufferedReader().forEachLine { if (it.startsWith("sr ")) answers.offer(it.substring(3)) else if (it.isNotBlank()) android.util.Log.w("SoundRoute", it) } } }, "sound-route").apply { isDaemon = true; start() }
            val first = answers.poll(8, TimeUnit.SECONDS)
            if (first?.startsWith("ready") == true) { AgentLog.add("sound: route helper $first after ${SystemClock.elapsedRealtime() - t0} ms"); true }
            else { AgentLog.add("sound: no route helper (${first ?: "no answer"})"); stop(); false }
        } catch (e: Exception) { AgentLog.add("sound: no route helper: ${e.message}"); stop(); false }
    }

    private fun ask(what: String): Boolean = try {
        val p = proc
        if (p == null || !p.isAlive) false else {
            answers.clear()
            p.outputStream.write("$what\n".toByteArray()); p.outputStream.flush()
            answers.poll(3, TimeUnit.SECONDS) == "ok"
        }
    } catch (e: Exception) { false }

    /** All of Android's sound to the projector's speaker. False: it could not be, nothing changed. */
    @Synchronized fun speaker(): Boolean = ready() && ask("speaker")

    /** Thread [tid] of this app before everything ordinary, at once (a `su` of its own takes a tenth of a second). */
    @Synchronized fun realTime(tid: Int, prio: Int): Boolean = proc != null && ask("fifo $tid $prio")

    /** As before. */
    @Synchronized fun back() {
        if (proc == null) return
        // Ending its input does the same: a helper that does not answer is let go of.
        if (!ask("back")) { AgentLog.add("sound: the route helper did not answer; ended"); stop() }
    }

    @Synchronized fun stop() { proc?.let { runCatching { it.outputStream.close() }; if (!it.waitFor(2, TimeUnit.SECONDS)) it.destroy() }; proc = null }
}

/** The helper itself: runs as root, a line each (`speaker`, `back`, `fifo <thread> <priority>`), answers `sr ok` or `sr <what went wrong>`. */
object SoundRouteTool {
    private const val PREFERRED = 1       // AudioSystem.DEVICE_ROLE_PREFERRED
    private const val OUT_SPEAKER = 0x2   // AudioSystem.DEVICE_OUT_SPEAKER

    private val system = Class.forName("android.media.AudioSystem")
    private val attr = Class.forName("android.media.AudioDeviceAttributes")
    private val set = system.getMethod("setDevicesRoleForStrategy", Int::class.java, Int::class.java, List::class.java)
    private val get = system.getMethod("getDevicesForRoleAndStrategy", Int::class.java, Int::class.java, List::class.java)
    private val clear = system.getMethod("clearDevicesRoleForStrategy", Int::class.java, Int::class.java)

    private val scheduler = android.os.Process::class.java.getMethod("setThreadScheduler", Int::class.java, Int::class.java, Int::class.java)

    private fun strategies(): List<Int> {
        val c = Class.forName("android.media.audiopolicy.AudioProductStrategy")
        val all = c.getMethod("getAudioProductStrategies").invoke(null) as List<*>
        return all.map { c.getMethod("getId").invoke(it) as Int }
    }

    private fun preferred(id: Int): List<Any?> = ArrayList<Any?>().also { get.invoke(null, id, PREFERRED, it) }

    @JvmStatic fun main(args: Array<String>) {
        val was = HashMap<Int, List<Any?>>()
        fun back() { for ((id, d) in was) if (d.isEmpty()) clear.invoke(null, id, PREFERRED) else set.invoke(null, id, PREFERRED, d); was.clear() }
        fun say(s: String) { println("sr $s"); System.out.flush() }
        try {
            val speaker = attr.getConstructor(Int::class.java, String::class.java).newInstance(OUT_SPEAKER, "")
            val ids = strategies()
            say("ready (${ids.size} kinds of sound)")
            val input: BufferedReader = System.`in`.bufferedReader()
            while (true) {
                val l = input.readLine() ?: break
                try {
                    val w = l.trim().split(' ')
                    when (w[0]) {
                        "speaker" -> {
                            var bad = 0
                            for (id in ids) { if (id !in was) was[id] = preferred(id); if (set.invoke(null, id, PREFERRED, listOf(speaker)) != 0) bad++ }
                            if (bad == ids.size) { back(); say("refused") } else say("ok")
                        }
                        "back" -> { back(); say("ok") }
                        "fifo" -> { scheduler.invoke(null, w[1].toInt(), 1 /* SCHED_FIFO */, w[2].toInt()); say("ok") }
                        else -> say("what?")
                    }
                } catch (t: Throwable) { say("${(t.cause ?: t)}") }
            }
        } catch (t: Throwable) { say("failed: ${(t.cause ?: t)}") }
        runCatching { back() }
        Runtime.getRuntime().halt(0)
    }
}
