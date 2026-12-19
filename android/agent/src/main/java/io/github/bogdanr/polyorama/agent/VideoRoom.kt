package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.gamepad.PadKeys
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.lamp.VideoDark
import java.util.concurrent.Executors

/**
 * The video wall's side of [VideoDark] (owner 2026-12-04): on the wall the remote commands, a video
 * app that plays turns the other walls of the room dark, Up held (the wall picker), leaving the app
 * or the remote moving lights them again. Each other wall keeps its own lamp and its lease
 * ([Lamp.videoDark], `POST /api/lamp/video`, cluster members only). Stepped by [Lamp]'s loop.
 */
class VideoRoom(private val svc: AgentService) {
    private var state = VideoDark.State()
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "video-room").apply { isDaemon = true } }

    fun step(lamp: Lamp, nowMs: Long) {
        val v = runCatching { svc.cluster.view() }.getOrNull() ?: return
        val me = svc.cluster.prefs.wall
        val input = VideoDark.Input(
            nowMs = nowMs,
            active = v.clustered && v.active == me,
            lit = lamp.lit,
            appInFront = !PadKeys.oursInFront() && HomeActivity.current == null,
            playing = lamp.playingWhat,
            videoOpen = lamp.videoOpen,
            picker = v.state.picker,
            others = v.everyLive.size > 1,
        )
        val out = VideoDark.step(state, input)
        state = out.state
        // every live projector, the ceiling and the floor too (2026-12-19: the ceiling stayed lit
        // through a film, since the remote's wall list leaves them out)
        if (out.step != VideoDark.Step.NONE) send(out, me, lamp.playingWhat, v.everyLive.toSet())
    }

    /**
     * The other live walls of this room, all at once (one that doesn't answer in 4 s doesn't hold up
     * the rest), each told once: a wall that misses it takes keys again when its lease runs out.
     */
    private fun send(out: VideoDark.Out, me: Int, what: String?, live: Set<Int>) {
        val word = out.step.word
        when (out.step) {
            VideoDark.Step.DARKEN -> AgentLog.add("video room: dark the other walls${what?.let { " ($it)" } ?: ""}")
            VideoDark.Step.WAKE -> AgentLog.add("video room: wake the other walls (${out.why})")
            else -> {}
        }
        val room = runCatching { svc.room.myRoom() }.getOrNull() ?: return
        val addrs = svc.store.members().filter { it.room == room && it.unitId != svc.store.unitId && it.wall in live }
            .mapNotNull { m -> svc.store.addrOf(m.unitId)?.let { m.wall to it } }
        net.execute {
            addrs.map { (wall, addr) ->
                Thread({
                    val r = Peers.call(addr, "POST", "/api/lamp/video?do=$word&from=$me", 4000)
                    if (r.startsWith("error") || !r.contains("\"ok\":true")) AgentLog.add("video room: $word wall ${wall + 1}: ${r.take(120)}")
                }, "video-room-${wall + 1}").apply { isDaemon = true; start() }
            }.forEach { it.join(6000) }
        }
    }
}
