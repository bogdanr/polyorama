package io.github.bogdanr.polyorama.agent

import android.content.Context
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

    private fun scale(): Pair<Int, Int> = if (Sys.HY450) Hy450.panel() else 1000 to 1000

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

    /** Puts [n] on the projector. HY450 at once (vendor setter); HY300 reloads its display, ~20 s black. */
    fun write(ctx: Context, n: IntArray): String? = if (Sys.HY450) Hy450.setCorners(ctx, n) else writeHy300(n)

    /**
     * Only system apps may set the HY300's corners live (SurfaceFlinger transaction 1050), but
     * SurfaceFlinger loads `persist.display.keystone_*` when it starts: write them, plus the OEM
     * copies (its menu and auto keystone start from them), and restart it (p3, 2026-10-30).
     * Works because SELinux is permissive on this firmware.
     */
    private fun writeHy300(n: IntArray): String? {
        for (i in NAMES.indices) if (!Sys.setprop(PROP + NAMES[i], n[i].toString())) return "setprop refused"
        // The OEM copies: 1280x720 pixels, y up from the bottom edge.
        fun px(t: Int, s: Int) = (t * s / 1000.0).roundToInt()
        val copy = mapOf(
            "lt" to "${px(n[0], 1280)},${720 - px(n[1], 720)}", "rt" to "${1280 - px(n[2], 1280)},${720 - px(n[3], 720)}",
            "lb" to "${px(n[4], 1280)},${px(n[5], 720)}", "rb" to "${1280 - px(n[6], 1280)},${px(n[7], 720)}",
        )
        for (pre in listOf("persist.sys.keystone.", "persist.hisi.keystone.")) copy.forEach { (c, v) -> Sys.setprop(pre + c, v) }
        if (flat(n)) for (c in NAMES) Sys.setprop("persist.htc.keystone.$c", "0")
        AgentLog.add("keystone: ${n.joinToString(",")}, restarting surfaceflinger")
        return if (Sys.exec("setprop", "ctl.restart", "surfaceflinger").ok) null else "display restart refused"
    }
}
