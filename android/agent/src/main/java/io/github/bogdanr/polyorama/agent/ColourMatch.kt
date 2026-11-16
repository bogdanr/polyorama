package io.github.bogdanr.polyorama.agent

import android.content.Context
import io.github.bogdanr.polyorama.core.colour.ColourGain
import java.io.File
import java.util.Locale

/**
 * This projector's colour correction (plan colour-test v1, CT2): the unit settings `gain_red`,
 * `gain_green`, `gain_blue` (percent of each channel), so every wall of a room can show the same
 * white. It goes on everything the projector shows, not only on our scenes: the system colour
 * matrix (`service call SurfaceFlinger 1015`), which only root may set (the shell uid is refused,
 * measured 2026-11-16). Both projector families already compose the screen on the GPU, where the
 * matrix is one multiply per pixel.
 *
 * The matrix lives in SurfaceFlinger and is gone after a reboot, so it is set again at every agent
 * start ([start]) and on every change ([set]). A projector left as it is (100, 100, 100) is never
 * touched at start.
 */
object ColourMatch {
    val KEYS = setOf("gain_red", "gain_green", "gain_blue")
    private const val PREF = "colour_gain"

    /** What SurfaceFlinger has from us now; null = nothing set by this process. */
    @Volatile private var applied: ColourGain? = null

    /** Why the correction is not on the wall, or null. */
    @Volatile var problem: String? = null
        private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)

    fun gain(ctx: Context): ColourGain = prefs(ctx).getString(PREF, null)?.let(ColourGain::parse) ?: ColourGain.NONE

    fun value(ctx: Context, key: String): String = gain(ctx).let { g ->
        when (key) { "gain_red" -> g.r; "gain_green" -> g.g; else -> g.b }
    }.toString()

    /** Every agent start: put the stored correction back (off the main thread). */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        Thread({
            val g = gain(app)
            if (g.identity) return@Thread
            val why = apply(g)
            AgentLog.add("colour match: ${g.wire()} at start" + (why?.let { ": $it" } ?: ""))
        }, "colour-match").start()
    }

    /** One channel from Settings; null = on the wall, else why not (the value is not kept then). */
    @Synchronized fun set(ctx: Context, key: String, percent: Int): String? {
        val old = gain(ctx)
        val g = when (key) {
            "gain_red" -> old.copy(r = percent)
            "gain_green" -> old.copy(g = percent)
            "gain_blue" -> old.copy(b = percent)
            else -> return "not a colour gain"
        }
        if (ColourGain.parse(g.wire()) == null) return "$key=${ColourGain.MIN}..${ColourGain.MAX}"
        apply(g)?.let { return it }
        prefs(ctx).edit().putString(PREF, g.wire()).apply()
        return null
    }

    /**
     * All three channels in one go (`POST /api/colour`, a slider being dragged): a missing one stays
     * as it is. Null = on the wall, else why not (`colour: …` for a bad value).
     */
    @Synchronized fun set(ctx: Context, red: String?, green: String?, blue: String?): String? {
        val old = gain(ctx)
        fun v(s: String?, was: Int) = if (s == null) was else s.trim().toIntOrNull() ?: -1
        val g = ColourGain(v(red, old.r), v(green, old.g), v(blue, old.b))
        if (ColourGain.parse(g.wire()) == null) return "colour: red, green and blue are ${ColourGain.MIN}..${ColourGain.MAX} percent"
        apply(g)?.let { return it }
        prefs(ctx).edit().putString(PREF, g.wire()).apply()
        return null
    }

    @Synchronized private fun apply(g: ColourGain): String? {
        if (applied == g) return null
        if (!File(Sys.SU).exists()) return "this projector is not rooted: the colour correction needs root".also { problem = it }
        val cmd = if (g.identity) "service call SurfaceFlinger 1015 i32 0"
        else "service call SurfaceFlinger 1015 i32 1 " + g.matrix().joinToString(" ") { "f " + String.format(Locale.US, "%.3f", it) }
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + cmd)
        // `service call` exits 0 even when the call is refused: the reply parcel says so.
        val why = when {
            !r.ok -> "su: ${r.err.ifEmpty { r.out }.take(120)}"
            r.out.contains("Error", ignoreCase = true) -> "SurfaceFlinger: ${r.out.take(120)}"
            else -> null
        }
        problem = why
        if (why == null) applied = g
        return why
    }

    fun json(ctx: Context): Json.Obj {
        val g = gain(ctx)
        return Json.obj(
            "red" to g.r, "green" to g.g, "blue" to g.b,
            "applied" to (g.identity && problem == null || applied == g),
            "problem" to problem,
        )
    }
}
