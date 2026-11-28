package io.github.bogdanr.polyorama.agent

import android.content.Context
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState
import java.util.concurrent.Executors

/**
 * The panel's brightest picture while this wall is the room light (owner 2026-11-28: '99% din ce
 * poate proiectorul să scoată pe perete'). The light is a white flood; how much of it reaches the
 * wall still depends on the panel's picture mode and its contrast. While the plain light is on
 * (overlay LIGHT, no scene as content) the panel takes [look]; when it goes off, or a scene takes
 * over, the owner's picture comes back exactly.
 *
 * The owner's picture is kept in the agent's prefs ([PREF]) before the first change, so a crash or
 * a restart while the light is on still gives it back ([refresh] at start). The custom mode's own
 * values are what [look] changes, so they are read and kept too, whatever mode was on.
 *
 * Changing the picture in Settings while the light is on drops the kept copy ([forget]): the
 * owner's new choice stays, nothing overwrites it when the light goes off.
 *
 * TvSystem's binder calls are slow (tens of ms each): all of it runs on its own thread.
 */
object LightPicture {
    /** Cluster setting: the brightest picture while the walls are a light (default on). */
    const val KEY = "light_boost"
    private const val PREF = "light_pq_saved"
    /** Brightness, contrast, colour temperature (TvSystem's PQ ids). */
    private val PQ = listOf(1, 2, 12)

    /**
     * The look with the most light on a white field. Contrast at its top makes white reach the
     * panel's full opening, brightness stays neutral (above it lifts black, not white), the cool
     * white point keeps the blue the warm one filters out. To be confirmed per model on the walls.
     */
    data class Look(val mode: String, val pq: Map<Int, Int>)
    private val HY300 = Look("custom", mapOf(1 to 50, 2 to 100, 12 to 0))
    private val H726 = Look("custom", mapOf(1 to 50, 2 to 100, 12 to 0))
    fun look(): Look = if (Sys.H726) H726 else HY300

    private val exec = Executors.newSingleThreadExecutor { Thread(it, "light-picture") }
    /** What was asked last (null = nothing yet this run): repeats of the same state cost nothing. */
    @Volatile private var want: Boolean? = null

    /** Whether [s] asks for the bright picture on this wall. */
    fun wanted(s: UiState, enabled: Boolean): Boolean =
        enabled && s.overlay == Overlay.LIGHT && s.light.on && s.light.content.isEmpty()

    /** From the replicated state (cluster listener, settings, start). */
    fun refresh(svc: AgentService) {
        val enabled = try { svc.settings.effective(KEY) != "false" } catch (e: UninitializedPropertyAccessException) { true }
        val state = try { svc.cluster.view().state } catch (e: UninitializedPropertyAccessException) { return }
        update(svc.applicationContext, wanted(state, enabled))
    }

    private fun update(ctx: Context, bright: Boolean) {
        if (want == bright) return
        want = bright
        exec.execute { apply(ctx, bright) }
    }

    /** The owner set a picture value by hand: theirs now, nothing to give back later. */
    fun forget(ctx: Context) {
        exec.execute {
            if (prefs(ctx).getString(PREF, null) != null) {
                prefs(ctx).edit().remove(PREF).commit()
                AgentLog.add("light picture: the owner changed the picture, it stays")
            }
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)

    private fun apply(ctx: Context, bright: Boolean) {
        try {
            val saved = prefs(ctx).getString(PREF, null)
            if (bright) {
                val mode = TvSystem.getPictureMode()
                val look = look()
                if (saved == null) {
                    // The custom mode's own values, read in that mode (each mode has its own).
                    if (mode != "custom") TvSystem.setPictureMode("custom")
                    val keep = Saved(mode, PQ.associateWith { TvSystem.getPq(it) })
                    prefs(ctx).edit().putString(PREF, keep.wire()).commit()
                }
                if (TvSystem.getPictureMode() != look.mode) TvSystem.setPictureMode(look.mode)
                for ((id, v) in look.pq) TvSystem.setPq(id, v)
                AgentLog.add("light picture: ${look.mode} ${look.pq} (was ${saved ?: "kept now"})")
            } else if (saved != null) {
                val s = Saved.parse(saved)
                if (s != null) {
                    if (TvSystem.getPictureMode() != "custom") TvSystem.setPictureMode("custom")
                    for ((id, v) in s.pq) TvSystem.setPq(id, v)
                    if (s.mode != "custom") TvSystem.setPictureMode(s.mode)
                }
                prefs(ctx).edit().remove(PREF).commit()
                AgentLog.add("light picture: back to $saved")
            }
        } catch (e: Exception) {
            // Asked again on the next change (the kept copy, if any, stays for that).
            want = null
            CrashLog.caught("light picture", e)
        }
    }

    /** The owner's picture: its mode and the custom mode's values, `mode;1=50,2=50,12=1`. */
    data class Saved(val mode: String, val pq: Map<Int, Int>) {
        fun wire() = mode + ";" + pq.entries.joinToString(",") { "${it.key}=${it.value}" }

        companion object {
            fun parse(s: String): Saved? = runCatching {
                val (mode, rest) = s.split(';', limit = 2)
                require(mode in TvSystem.PICTURE_MODES)
                Saved(mode, rest.split(',').filter { it.isNotEmpty() }.associate { kv ->
                    val (k, v) = kv.split('=')
                    k.toInt() to v.toInt()
                })
            }.getOrNull()
        }
    }
}
