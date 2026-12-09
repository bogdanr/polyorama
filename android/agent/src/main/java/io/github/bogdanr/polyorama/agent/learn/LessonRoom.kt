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
 */
object LessonRoom {
    private const val HOLD_MS = 30_000L
    private val net = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lesson-room").apply { isDaemon = true } }
    private var hold: ScheduledFuture<*>? = null

    @Synchronized
    fun begin(svc: AgentService) {
        if (hold != null) return
        AgentLog.add("lesson room: the other walls go dark")
        net.execute {
            runCatching { svc.instrumentIfBuilt?.closeRoom(); svc.cluster.quietAmbient() }
                .onFailure { AgentLog.add("lesson room: scene not stopped (${it.message})") }
            send(svc, VideoDark.Step.DARKEN)
        }
        hold = net.scheduleAtFixedRate({ send(svc, VideoDark.Step.HOLD) }, HOLD_MS, HOLD_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun end(svc: AgentService?) {
        val h = hold ?: return
        h.cancel(false)
        hold = null
        AgentLog.add("lesson room: the other walls light again")
        if (svc != null) net.execute { send(svc, VideoDark.Step.WAKE) }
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
