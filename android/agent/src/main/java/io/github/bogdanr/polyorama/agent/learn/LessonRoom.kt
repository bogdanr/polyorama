package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.lamp.VideoDark
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * While a child learns, only the lesson's wall is lit (owner 2026-12-09: "just turn off the walls where the lesson
 * is not playing"). The same word as a video wall ([VideoDark], `POST /api/lamp/video`): each other wall of the room
 * turns its lamp off and ignores keys and presence while its lease lasts; [HOLD_MS] renews it, [end] lights them
 * again. A lesson wall that dies leaves them to relight by themselves when the lease runs out ([VideoDark.LEASE_MS]).
 * The room's scene stops first (VMS-1, music, the synth would go on sounding in the dark).
 *
 * The adult preview profile leaves the room as it is: testing stays free.
 *
 * [end] waits [WAKE_DELAY_MS] before lighting the room: the lesson opened twice by the remote (pause, resume) ended and
 * began again within 5 s, and the second darken came while the walls were still relighting, so their lamps stayed on
 * through the whole lesson (2026-12-12, four walls lit around a child's lesson). A [begin] in that time keeps it dark.
 */
object LessonRoom {
    private const val HOLD_MS = 30_000L
    private const val WAKE_DELAY_MS = 8_000L
    private val net = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lesson-room").apply { isDaemon = true } }
    private var hold: ScheduledFuture<*>? = null
    private var wake: ScheduledFuture<*>? = null

    @Synchronized
    fun begin(svc: AgentService) {
        wake?.let { w ->
            wake = null
            if (w.cancel(false)) { AgentLog.add("lesson room: lesson back, the other walls stay dark"); return }
        }
        if (hold != null) return
        AgentLog.add("lesson room: the other walls go dark")
        net.execute {
            runCatching { svc.instrumentIfBuilt?.closeRoom(); svc.cluster.quietAmbient() }
                .onFailure { AgentLog.add("lesson room: scene not stopped (${it.message})") }
            send(svc, VideoDark.Step.DARKEN)
        }
        hold = net.scheduleAtFixedRate({ send(svc, VideoDark.Step.HOLD) }, HOLD_MS, HOLD_MS, TimeUnit.MILLISECONDS)
    }

    /** [now]: light the room at once (a mission that needs the walls), not after [WAKE_DELAY_MS]. */
    @Synchronized
    fun end(svc: AgentService?, now: Boolean = false) {
        val h = hold ?: return
        if (svc == null) { h.cancel(false); hold = null; wake?.cancel(false); wake = null; return }
        if (now) {
            wake?.cancel(false); wake = null
            h.cancel(false); hold = null
            AgentLog.add("lesson room: the other walls light again")
            net.execute { send(svc, VideoDark.Step.WAKE) }
            return
        }
        if (wake != null) return
        // The hold goes on until the wake: a lesson back in time finds the room still held.
        wake = net.schedule(Runnable {
            val go = synchronized(this) {
                if (wake == null) false else { wake = null; hold?.cancel(false); hold = null; true }
            }
            if (go) {
                AgentLog.add("lesson room: the other walls light again")
                send(svc, VideoDark.Step.WAKE)
            }
        }, WAKE_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    /** Every other wall of this room at once; one that does not answer in 4 s doesn't hold the others up. */
    private fun send(svc: AgentService, step: VideoDark.Step) {
        try {
            val me = svc.cluster.prefs.wall
            val room = svc.room.myRoom()
            val addrs = svc.store.members().filter { it.room == room && it.unitId != svc.store.unitId }
                .mapNotNull { m -> svc.store.addrOf(m.unitId)?.let { m.wall to it } }
            addrs.map { (wall, addr) ->
                Thread({
                    val r = Peers.call(addr, "POST", "/api/lamp/video?do=${step.word}&from=$me&for=lesson", 4000)
                    if (r.startsWith("error") || !r.contains("\"ok\":true")) AgentLog.add("lesson room: ${step.word} wall ${wall + 1}: ${r.take(120)}")
                }, "lesson-room-${wall + 1}").apply { isDaemon = true; start() }
            }.forEach { it.join(6000) }
        } catch (e: Exception) {
            AgentLog.add("lesson room: ${step.word}: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
