package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.mood.MoodPack

/**
 * The wall's answers to the shared drawers (:scenes, [SceneHost]): its log, its cluster settings,
 * the Kinect's people, its room measure, the archaeology and mood stores, the Studio's trial. Reads
 * [AgentService.instance] on every call, so it works before the service is up (quiet defaults).
 */
object AgentSceneHost : SceneHost {
    private val svc get() = AgentService.instance

    override fun log(msg: String) = AgentLog.add(msg)

    override fun caught(where: String, t: Throwable) = io.github.bogdanr.polyorama.agent.CrashLog.caught(where, t)

    override fun setting(key: String): String? = try { svc?.settings?.effective(key) } catch (e: UninitializedPropertyAccessException) { null }

    override fun bodies(into: BodySnap): Boolean {
        val kb = try { svc?.kinect } catch (e: UninitializedPropertyAccessException) { null } ?: return false
        if (!kb.enabled || kb.state?.optBoolean("present") != true) return false
        val hub = kb.body
        hub.lease(2500) // keep the feed alive while the scene runs; it idles again 2.5 s after
        return hub.snapshot(into)
    }

    override fun pictureWidthCm(): Int = try { svc?.roomOrNull?.mySpot()?.widthCm ?: 0 } catch (e: Exception) { 0 }

    override val arch: SceneHost.ArchSource? get() = try { svc?.arch } catch (e: UninitializedPropertyAccessException) { null }

    override val flora get() = svc?.floraOrNull
    override val snowglobe get() = svc?.snowglobeOrNull

    override fun mood(id: String): MoodPack? = try { svc?.moods?.get(id) } catch (e: UninitializedPropertyAccessException) { null }

    override fun moodTuning(id: String): SceneHost.MoodTuning? =
        try { svc?.moods?.tuning(id)?.let { SceneHost.MoodTuning(it.scale, it.fps) } } catch (e: UninitializedPropertyAccessException) { null }

    override fun moodDraft(id: String): MoodPack? = ScenePreview.draft(id)
}
