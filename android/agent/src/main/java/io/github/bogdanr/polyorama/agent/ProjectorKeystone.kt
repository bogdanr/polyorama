package io.github.bogdanr.polyorama.agent

import android.content.Context
import java.io.File
import java.util.Locale
import io.github.bogdanr.polyorama.core.room.Pt
import kotlin.math.roundToInt

/**
 * The projector's own keystone corners, both models (plan `alignment-keystone-v1` A1). Both store
 * `persist.display.keystone_<corner><x|y>` as how far each corner is pulled in from its own edges:
 * thousandths of the panel on the HY300, panel pixels on the HY450 ([Hy450.panel]). Values here
 * are in that native unit, in [NAMES] order, so a compare is exact (no rounding loop).
 */
object ProjectorKeystone {
    val NAMES = listOf("ltx", "lty", "rtx", "rty", "lbx", "lby", "rbx", "rby")
    private const val PROP = "persist.display.keystone_"

    private fun scale(): Pair<Int, Int> = if (Sys.H726) Hy450.panel() else 1000 to 1000

    fun current(): IntArray = IntArray(NAMES.size) { Sys.getprop(PROP + NAMES[it]).toIntOrNull() ?: 0 }

    fun flat(n: IntArray) = n.all { it == 0 }

    /** Corners TL, TR, BR, BL on the panel (0..1) -> native offsets; null = flat. */
    fun native(q: List<Pt>?): IntArray {
        if (q == null) return IntArray(NAMES.size)
        val (w, h) = scale()
        fun r(v: Double, s: Int) = (v * s).roundToInt().coerceAtLeast(0)
        return intArrayOf(
            r(q[0].x, w), r(q[0].y, h), r(1 - q[1].x, w), r(q[1].y, h),
            r(q[3].x, w), r(1 - q[3].y, h), r(1 - q[2].x, w), r(1 - q[2].y, h),
        )
    }

    /** Native offsets -> corners TL, TR, BR, BL on the panel (0..1). */
    fun quad(n: IntArray): List<Pt> {
        val (w, h) = scale().let { it.first.toDouble() to it.second.toDouble() }
        return listOf(
            Pt(n[0] / w, n[1] / h), Pt(1 - n[2] / w, n[3] / h),
            Pt(1 - n[6] / w, 1 - n[7] / h), Pt(n[4] / w, 1 - n[5] / h),
        )
    }

    /** Puts [n] on the projector. HY450 at once (vendor setter); HY300 at once with root ([liveHy300]), else it reloads its display. */
    fun write(ctx: Context, n: IntArray): String? = if (Sys.H726) Hy450.setCorners(ctx, n) else writeHy300(n)

    /** Corners go on without reloading the display: the H726's vendor setter, or [liveHy300] (root) until it was refused once. */
    val live: Boolean get() = Sys.H726 || (!liveRefused && File(Sys.SU).exists())
    @Volatile private var liveRefused = false

    /**
     * SurfaceFlinger loads `persist.display.keystone_*` when it starts: those, plus the OEM copies (its menu
     * and auto keystone start from them), are written every time. With root the corners first go on at once
     * through [liveHy300], the props in the same root shell (one process, not sixteen: the picture changes
     * first). Only where that is refused (no root) is SurfaceFlinger restarted to load them (p3, 2026-10-30):
     * ~20 s black, Android's services and Wi-Fi restart with it, and on p9 two of seven such restarts ended in
     * a power-off (capture 2026-11-18). Works because SELinux is permissive on this firmware.
     */
    private fun writeHy300(n: IntArray): String? {
        val props = props(n)
        val why = liveHy300(n, props)
        if (why == null) {
            val off = props.filter { (k, v) -> Sys.getprop(k) != v }.keys
            AgentLog.add("keystone: ${n.joinToString(",")}, live" + if (off.isEmpty()) "" else " (props not kept: ${off.joinToString()})")
            return null
        }
        for ((k, v) in props) if (!Sys.setprop(k, v) && k.startsWith(PROP)) return "setprop refused"
        AgentLog.add("keystone: ${n.joinToString(",")}, live set refused ($why), restarting surfaceflinger")
        return if (Sys.exec("setprop", "ctl.restart", "surfaceflinger").ok) null else "display restart refused"
    }

    /** Every prop a corner set lives in: ours ([PROP], thousandths), the OEM copies (1280x720 pixels, y up from the bottom edge). */
    private fun props(n: IntArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (i in NAMES.indices) out[PROP + NAMES[i]] = n[i].toString()
        fun px(t: Int, s: Int) = (t * s / 1000.0).roundToInt()
        val copy = mapOf(
            "lt" to "${px(n[0], 1280)},${720 - px(n[1], 720)}", "rt" to "${1280 - px(n[2], 1280)},${720 - px(n[3], 720)}",
            "lb" to "${px(n[4], 1280)},${px(n[5], 720)}", "rb" to "${1280 - px(n[6], 1280)},${px(n[7], 720)}",
        )
        for (pre in listOf("persist.sys.keystone.", "persist.hisi.keystone.")) copy.forEach { (c, v) -> out[pre + c] = v }
        if (flat(n)) for (c in NAMES) out["persist.htc.keystone.$c"] = "0"
        return out
    }

    /**
     * The vendor's own live path (PhoneWindowManager `efect_tp_correct`): SurfaceFlinger transaction 1050,
     * eight floats bottom-left, top-left, top-right, bottom-right (x, y each), every corner's pull-in from its
     * own edges as a fraction of the panel, i.e. our thousandths / 1000. Root only (the shell uid is
     * refused); an unknown code answers `Parcel(Error: …)`. Seen on p9 by the owner: no black, no restart
     * (2026-11-18). [props] are set in the same root shell, after the call. Null = done.
     */
    private fun liveHy300(n: IntArray, props: Map<String, String>): String? {
        if (liveRefused) return "refused before"
        if (!File(Sys.SU).exists()) return "not rooted"
        val call = "service call SurfaceFlinger 1050 " + LIVE_ORDER.joinToString(" ") { "f " + String.format(Locale.US, "%.4f", n[it] / 1000.0) }
        val set = props.entries.joinToString("; ") { (k, v) -> "setprop $k $v" }
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "$call; $set")
        val result = r.out.lineSequence().firstOrNull { it.startsWith("Result:") }
        return when {
            result == null -> "su: ${r.err.ifEmpty { r.out }.take(120)}"
            result.contains("Error", ignoreCase = true) -> "SurfaceFlinger: ${result.take(120)}".also { liveRefused = true }
            else -> null
        }
    }

    /** [NAMES] indices in transaction 1050's order: lbx, lby, ltx, lty, rtx, rty, rbx, rby. */
    private val LIVE_ORDER = intArrayOf(4, 5, 0, 1, 2, 3, 6, 7)
}
