package io.github.bogdanr.polyorama.agent.entity

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.KinectLink
import io.github.bogdanr.polyorama.agent.kinect.RoomSound

/**
 * The wall's side of the entity (shared [Entity], plan phone-ui v5 round 2): the cluster's settings,
 * this unit's id, and the room's microphone ([RoomSound]: this unit's Kinect, a member's, or the
 * built-in mic), named the way `/api/entity` has always shown it.
 */
class AgentEntityHost(private val svc: AgentService) : EntityHost {
    override fun setting(key: String): String? = svc.store.effectiveCluster(key)
    override val deviceId: String get() = svc.store.unitId
    override fun words(ctx: android.content.Context) = io.github.bogdanr.polyorama.agent.launcher.L10n.wrap(ctx)
    override fun cloud(): Cloud? = svc.homeAi.cloud()
    override val fonoAllowed get() = !(io.github.bogdanr.polyorama.agent.Sys.devBuild(svc) && io.github.bogdanr.polyorama.agent.Sys.getprop("debug.polyorama.no_fono") in setOf("1", "free"))
    override fun openMic(sink: (ShortArray, Int) -> Unit, from: (String) -> Unit): AutoCloseable =
        RoomSound.stream(svc, sink) { st, f ->
            from(when (f) { is RoomSound.From.Own -> "kinect"; is RoomSound.From.Member -> "kinect:${f.name}"
                is RoomSound.From.Builtin -> "builtin"; is RoomSound.From.Nobody -> "none" } +
                if (st != KinectLink.AudioState.LIVE) " (${st.name.lowercase()})" else "")
        }
}
