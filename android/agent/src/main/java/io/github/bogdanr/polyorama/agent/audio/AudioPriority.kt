package io.github.bogdanr.polyorama.agent.audio

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.audio.AudioCare
import io.github.bogdanr.polyorama.core.lamp.VideoDark
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The agent's side of [AudioCare]: on a rooted projector the mixer, the HAL's writer and a playing
 * video app's audio feed run at real-time priority (owner 2026-12-17, Plex crackling on p3). Stepped
 * by the lamp's loop after each playback read (every 2 s); the root call runs on its own thread, one
 * at a time, and only when [AudioCare.due] says so: nothing while the wall is silent.
 *
 *   GET /api/audio -> "priority": {"state": "ok" | "no root" | "failed: why", "threads": ["AudioOut_D:486", ...]}
 */
object AudioPriority {
    private val run = Executors.newSingleThreadExecutor { r -> Thread(r, "audio-priority").apply { isDaemon = true } }
    private val busy = AtomicBoolean(false)
    private var s = AudioCare.State()
    /** not checked | ok | no root | failed: why */
    @Volatile var state = "not checked"; private set
    @Volatile private var threads: List<String> = emptyList()
    @Volatile private var again = false

    /** The audio services were restarted (a profile change): their new threads are raised at the next step. */
    fun audioRestarted() { again = true; threads = emptyList() }

    fun json() = Json.obj("state" to state, "threads" to threads)

    /** [playing]: something plays; [what]: its package. The lamp's thread. */
    fun step(playing: Boolean, what: String?) {
        if (state == "no root" || busy.get()) return
        if (again) { again = false; s = AudioCare.State() }
        val video = what?.takeIf { playing && it in VideoDark.APPS }
        val (next, due) = AudioCare.due(s, SystemClock.elapsedRealtime(), playing, video)
        s = next
        if (!due.any) return
        if (!File(Sys.SU).exists()) { state = "no root"; return }
        busy.set(true)
        run.execute {
            try { apply(due) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" } finally { busy.set(false) }
        }
    }

    private fun apply(due: AudioCare.Due) {
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + AudioCare.script(due), timeoutS = 8)
        if (r.code != 0 && r.out.isEmpty()) {
            val why = "failed: ${r.err.ifEmpty { "exit ${r.code}" }.take(80)}"
            if (why != state) AgentLog.add("audio priority: $why")
            state = why
            return
        }
        val now = r.out.lines().map { it.trim() }.filter { ':' in it }.sorted()
        // A run for the system threads alone keeps the feed's last names, and the other way round.
        val kept = threads.filter { t -> now.none { it == t } && (if (due.system) !system(t) else system(t)) && (due.feed == null || system(t)) }
        val all = (kept + now).distinct().sorted()
        if (all != threads) AgentLog.add("audio priority: real-time ${all.joinToString(" ").ifEmpty { "none" }}${due.feed?.let { " ($it)" } ?: ""}")
        threads = all
        state = "ok"
    }

    private fun system(t: String) = t.startsWith("AudioOut_") || t.startsWith("writer:")
}
