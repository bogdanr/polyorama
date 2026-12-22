package io.github.bogdanr.polyorama.agent.windows

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.windows.Origin
import io.github.bogdanr.polyorama.core.windows.Source
import java.util.concurrent.Executors

/**
 * Which of the home's cameras work now (owner 2026-12-22: "handle all my home cameras properly"): the NVR is asked every
 * [POLL_MS] while a wall shows Home. A camera is let go after two answers without a picture and taken back at the first
 * one with. While the NVR has not answered yet nothing is shown for [WAIT_MS]; then every camera is taken as working.
 */
object WindowsHome {
    private const val POLL_MS = 20_000L
    private const val WAIT_MS = 4_000L
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "windows-home").apply { isDaemon = true } }
    private val h = android.os.Handler(android.os.HandlerThread("windows-home-tick").apply { start() }.looper)
    @Volatile private var live: Set<String>? = null
    private var missed = emptyMap<String, Int>()
    @Volatile private var askedAt = 0L
    @Volatile private var firstAskAt = 0L
    @Volatile private var failing = false
    /** Bumped when another set of cameras works. */
    @Volatile var rev = 0L; private set

    fun alive(s: Source): Boolean = s.origin != Origin.NVR || s.nvr.isEmpty() || live?.contains(s.nvr) ?: true

    /** The NVR has not said yet which cameras work: a window opened now could be a dead one. */
    fun waiting(svc: AgentService): Boolean {
        ask(svc)
        return live == null && !failing && SystemClock.elapsedRealtime() - firstAskAt < WAIT_MS
    }

    /** Asks the NVR when the last answer is old; never waits (the GL thread calls it). */
    fun ask(svc: AgentService) {
        val now = SystemClock.elapsedRealtime()
        if (askedAt != 0L && now - askedAt < POLL_MS) return
        if (firstAskAt == 0L) firstAskAt = now
        askedAt = now
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ if (WindowsStore.atHome()) ask(svc) }, POLL_MS + 200)
        io.execute {
            val base = runCatching { svc.settings.effective("frigate_url") }.getOrNull()?.trim().orEmpty()
            if (base.isEmpty()) { failing = true; return@execute }
            val got = try { WindowsFrigate.alive(base) } catch (e: Exception) {
                if (!failing) AgentLog.add("windows: the NVR does not say which cameras work (${e.message})")
                failing = true; return@execute
            }
            failing = false
            val was = live
            // Off the air twice in a row: gone. (One empty second at the NVR is no reason to move the windows about.)
            missed = (was.orEmpty() - got).associateWith { (missed[it] ?: 0) + 1 }
            val next = got + missed.filterValues { it < 2 }.keys
            if (next == was) return@execute
            live = next; rev++
            AgentLog.add("windows: home cameras that work: ${next.sorted().joinToString(",").ifEmpty { "none" }}")
            Events.publish("windows", Json.write(Json.obj("rev" to rev)))
            WindowsStore.camerasChanged()
        }
    }
}
