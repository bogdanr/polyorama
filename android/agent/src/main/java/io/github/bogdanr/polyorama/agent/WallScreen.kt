package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import io.github.bogdanr.polyorama.core.lamp.ScreenLight
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What this wall shows right now, as far as the room's light is concerned (plan lamp-light-gate v2):
 * may the light be measured with the lamp on? The launcher says what it shows ([kind]), the scene
 * meter how bright a drawn frame is ([meter], [scene.WallMeter]), the lamp whether it is lit ([lamp]).
 * The rules are [ScreenLight] (core). The `:kinect` process hears [measurableLit] through the bridge.
 */
object WallScreen {
    val light = ScreenLight()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private fun now() = SystemClock.elapsedRealtime()

    /** Called when the mode changes (any thread; keep it short). */
    fun listen(l: () -> Unit) { listeners.add(l) }

    private fun changed(yes: Boolean) {
        if (!yes) return
        for (l in listeners) runCatching { l() }.onFailure { AgentLog.add("wall screen: listener: ${it.javaClass.simpleName}: ${it.message}") }
    }

    fun kind(k: ScreenLight.Kind) = changed(light.kind(k, now()))
    /** [atMs]: when the metered frame was drawn (elapsedRealtime). */
    fun meter(mean: Double, atMs: Long) = changed(light.meter(mean, atMs, now()))
    fun lamp(lit: Boolean) = changed(light.lamp(lit, now()))

    /** The scene meter is wanted: a scene draws with the lamp on. */
    val wantsMeter: Boolean get() = light.kind() == ScreenLight.Kind.DRAWN && !Dark.on

    /** The lamp is on over a dark picture: the Kinect may take a light burst. */
    val measurableLit: Boolean get() = light.mode(now()) == ScreenLight.Mode.LIT_DARK

    fun json(): Json.Obj {
        val now = now()
        val (mean, age) = light.meter(now)
        return Json.obj(
            "mode" to light.mode(now).id, "kind" to light.kind().id, "since_s" to light.since(now).takeIf { it != Long.MIN_VALUE }?.let { (now - it).coerceAtLeast(0) / 1000 },
            "mean" to mean.takeIf { it >= 0 }?.let { Math.round(it * 10_000) / 10_000.0 },
            "mean_age_ms" to age.takeIf { it >= 0 }, "max_lit" to ScreenLight.MAX_LIT,
        )
    }
}
