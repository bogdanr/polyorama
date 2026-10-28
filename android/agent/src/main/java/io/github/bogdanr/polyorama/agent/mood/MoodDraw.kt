package io.github.bogdanr.polyorama.agent.mood

import android.content.Context
import android.opengl.EGL14
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.ScenePreview
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.mood.MoodRegistry
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Installed moods (and Studio drafts on trial) on the wall: one [SceneDraw] for every mood id.
 *
 * No stutter on a switch (content packs v5): the pack's files are read and its atlas decoded on
 * a worker; the GL thread then only loads the program binaries compiled at install. Until it is
 * [ready] the scene renderer keeps showing the outgoing picture (the crossfade waits).
 */
class MoodDraw(ctx: Context) : SceneDraw {
    private val renderer = MoodRenderer(ctx)
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "mood-load").apply { isDaemon = true } }
    private var current: MoodProgram? = null
    private var loading: Future<MoodPack?>? = null
    private var loadingKey: String? = null
    private var tuning: MoodStore.Tuning? = null
    private var failedKey: String? = null

    /** Hot SoC: the renderer drops the bloom (set by the scene renderer). */
    @Volatile var hot = false

    override fun created() {
        // A new context: everything of the old one is gone.
        current = null
        renderer.created()
    }

    /** What should be drawn for [id] now: the draft on trial, else the installed pack (key = sha). */
    private fun want(id: String): Pair<String, () -> MoodPack?>? {
        ScenePreview.draft(id)?.let { p -> return "draft:" + p.sha to { p } }
        val e = MoodRegistry.get(id) ?: return null
        return e.sha to { AgentService.instance?.moods?.get(id) }
    }

    override val ready: Boolean get() = current != null

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val id = s.def?.id ?: return 0
        val (key, read) = want(id) ?: return 0
        if (current?.sha != key && key != failedKey) {
            if (loadingKey != key) {
                loadingKey = key
                loading = loader.submit<MoodPack?> {
                    read()?.also { p -> MoodProgram(key, p).decode() }
                }
            }
            val f = loading
            if (f != null && f.isDone) {
                loading = null
                loadingKey = null
                val p = try { f.get() } catch (e: Exception) { null }
                if (p?.manifest == null) {
                    failedKey = key
                    SceneStats.err("mood $id: could not read the pack")
                } else {
                    val t0 = System.nanoTime()
                    val mp = renderer.load(p, key)
                    if (!mp.ok) {
                        failedKey = key
                        SceneStats.err("mood $id: ${mp.issues.joinToString("; ")}")
                        mp.release()
                    } else {
                        current?.release()
                        current = mp
                        tuning = if (key.startsWith("draft:")) null else AgentService.instance?.moods?.tuning(id)
                        val ms = (System.nanoTime() - t0) / 1_000_000
                        if (!mp.cached || ms > 30) io.github.bogdanr.polyorama.agent.AgentLog.add("moods: $id ready in $ms ms${if (mp.cached) " (cached)" else " (compiled now)"}")
                    }
                }
            }
        }
        val mp = current ?: return 0
        if (mp.m.id != id && !mp.sha.startsWith("draft:")) return 0
        renderer.bloomOn = !hot
        val scale = tuning?.scale ?: MoodRenderer.BG_SCALE
        val n = renderer.draw(mp, MoodFrame(tS, s.seed, s.params, s.x0, s.span, s.total), Gl.target, Gl.targetW, Gl.targetH, scale)
        return maxOf(1, n)
    }

    override val wantFps: Int get() = tuning?.fps ?: current?.m?.fps ?: 0

    override fun stopped() {
        loading?.cancel(false); loading = null; loadingKey = null; failedKey = null
        if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) { current = null; return }
        current?.release()
        current = null
        renderer.trim()
    }
}
