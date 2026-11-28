package io.github.bogdanr.polyorama.agent.camkey

import android.content.ComponentName
import android.content.Intent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.ProjectorKeystone
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.TvSystem

/**
 * The HY450's own camera keystone, run once on demand (owner 2026-11-09: Auto align without a Kinect,
 * "like the projector does out of the box"). The vendor's `com.hysd.vafocus` LocalService runs
 * `calib_begin` when started with `hotack.vaf.runEnable=1`: keystone if `persist.sys.tpryxcrt=1`,
 * focus if `persist.sys.vafocus=1` (dex of `/product/app/tpjz_allwinner`). The agent keeps both off
 * between runs (the alignment is ours, and a move must not undo it), so a run turns keystone on, focus
 * off, starts the service, waits for its corners (`persist.display.keystone_*`, ~2 s on p2), reads the
 * camera's own wall angles from its log and puts the props back. Its corners are not used (Auto align). It also resets the panel mirror while it works: ours is put back afterwards.
 */
object FactoryKeystone {
    private const val PKG = "com.hysd.vafocus"
    private const val XCRT = "persist.sys.tpryxcrt"
    private const val VAF = "persist.sys.vafocus"
    private const val RUN_ENABLE = "hotack.vaf.runEnable"
    private const val RUN_END = "hotack.vaf.runend"
    private const val WAIT_MS = 12_000L

    /**
     * [pitch] / [yaw]: the wall as the camera measured it (deg; `CPP:cal dist=… duR=… duY=…` in the
     * vendor's log, its own camera maths, before it mixes in the tilt sensor). Null = not measured.
     */
    class Result(val corners: IntArray, val error: String?, val pitch: Double? = null, val yaw: Double? = null, val distMm: Double? = null)

    private val CAL = Regex("""cal dist=(-?[0-9.]+) duR=(-?[0-9.]+) duY=(-?[0-9.]+)""")

    /** The vendor's last camera measurement since [since] (logcat -T time), through su (its log is not ours to read). */
    private fun measured(since: String): Triple<Double, Double, Double>? {
        val r = Sys.exec(Sys.SU, "-c", "logcat -d -s FC:D -T '$since'", timeoutS = 10)
        gaveUp = r.out.contains(DONE)
        val m = CAL.findAll(r.out).lastOrNull() ?: return null
        val (d, ur, uy) = m.destructured
        return Triple(d.toDouble(), ur.toDouble(), uy.toDouble())
    }

    /**
     * Its run is over (it logs this last, measured or not): without a measurement by then it gave up
     * (p3 2026-11-28: "NearStatus_noCamImg", "tDuR=1000", done in 1.3 s while we waited the whole 12 s).
     */
    private const val DONE = "global holding time"
    @Volatile private var gaveUp = false

    fun present(svc: AgentService): Boolean =
        Sys.H726 && runCatching { svc.packageManager.getPackageInfo(PKG, 0) }.isSuccess

    private fun set(name: String, v: String): Boolean =
        Sys.setprop(name, v) || Sys.exec(Sys.SU, "-c", "setprop $name $v").ok && Sys.getprop(name) == v

    private fun start(svc: AgentService): String? {
        val ok = runCatching { svc.startService(Intent().setComponent(ComponentName(PKG, "$PKG.LocalService"))) != null }.getOrDefault(false)
        if (ok) return null
        val r = Sys.exec(Sys.SU, "-c", "am startservice -n $PKG/.LocalService", timeoutS = 10)
        return if (r.ok) null else "could not start the projector's keystone service"
    }

    /** A run holds the camera (the room-light meter keeps off it meanwhile). */
    @Volatile var running = false; private set

    @Synchronized
    fun run(svc: AgentService): Result {
        running = true
        val before = ProjectorKeystone.current()
        val mirror = runCatching { TvSystem.getMirror() }.getOrNull()
        val keep = listOf(XCRT, VAF).associateWith { Sys.getprop(it).ifEmpty { "0" } }
        ProjectorCamera.close()
        val logFrom = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() - 1000))
        try {
            if (!(set(XCRT, "1") && set(VAF, "0") && set(RUN_END, "0") && set(RUN_ENABLE, "1")))
                return Result(before, "the projector refused its keystone settings")
            start(svc)?.let { return Result(before, it) }
            // Done when its camera measurement is in the log (it zeroes the corners first, so a corner change
            // alone ended the wait 0.5 s too early on p2, 2026-11-09).
            val t0 = System.currentTimeMillis()
            var m: Triple<Double, Double, Double>? = null
            gaveUp = false
            var overFor = 0 // polls since its run ended: one more, in case its measurement line comes late
            while (m == null && System.currentTimeMillis() - t0 < WAIT_MS && overFor < 2) {
                Thread.sleep(500); m = measured(logFrom); if (gaveUp) overFor++
            }
            Thread.sleep(800) // its corners land right after: they are put back by the caller anyway
            val last = ProjectorKeystone.current()
            AgentLog.add("projector keystone: camera: ${m?.let { "%.0f mm, up/down %.1f°, sideways %.1f°".format(it.first, it.third, it.second) } ?: "nothing measured"} in ${System.currentTimeMillis() - t0} ms")
            return Result(last, null, pitch = m?.third, yaw = m?.second, distMm = m?.first)
        } finally {
            keep.forEach { (k, v) -> set(k, v) }
            set(RUN_ENABLE, "0")
            if (mirror != null) runCatching { if (TvSystem.getMirror() != mirror) TvSystem.setMirror(mirror) }
            running = false
        }
    }

    // ---- Its tilt reference ("zero the tilt sensor", owner 2026-11-09 for p2) ---------------------
    // The vendor squares the picture by the rotation between `GsInitXYZ` (raw xyz_data at its factory
    // calibration, VajzActivity) and the sensor now. Its master copy is the tvserver secure storage; at
    // each start the service copies it over Settings.Global. Zeroing = the still reading now as the reference.
    private const val GS_INIT = "GsInitXYZ"
    private const val XYZ = io.github.bogdanr.polyorama.core.room.PoseSensor.PATH // the one sensor file we read (RoomTest guard)
    private const val BEFORE = "gsinit_before.txt"

    private fun xyz(): IntArray? = runCatching {
        java.io.File(XYZ).readText().trim().split(',', ' ').filter { it.isNotBlank() }.map { it.trim().toInt() }.toIntArray().takeIf { it.size == 3 }
    }.getOrNull()

    fun tiltJson(svc: AgentService) = io.github.bogdanr.polyorama.agent.Json.obj(
        "reference" to TvSystem.secureKey(svc, GS_INIT), "global" to android.provider.Settings.Global.getString(svc.contentResolver, GS_INIT),
        "now" to xyz()?.joinToString(","),
        "before_zero" to runCatching { java.io.File(svc.filesDir, BEFORE).readText().trim() }.getOrNull())

    /** Null = done. [undo] puts back the reference from before the first zeroing. */
    @Synchronized
    fun zeroTilt(svc: AgentService, undo: Boolean): String? {
        if (!present(svc)) return "no projector camera keystone here"
        val keep = java.io.File(svc.filesDir, BEFORE)
        val v: String
        if (undo) {
            v = runCatching { keep.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return "nothing to undo"
        } else {
            val n = List(10) { Thread.sleep(150); xyz() ?: return "tilt sensor unreadable" }
            for (k in 0..2) if (n.maxOf { it[k] } - n.minOf { it[k] } > 400) return "the projector is moving: hold it still"
            v = (0..2).joinToString(",") { k -> Math.round(n.map { it[k] }.average()).toString() }
            val old = TvSystem.secureKey(svc, GS_INIT)
            if (!keep.exists() && !old.isNullOrEmpty()) keep.writeText(old + "\n")
        }
        if (!TvSystem.setSecureKey(svc, GS_INIT, v)) return "the projector refused the reference"
        runCatching { android.provider.Settings.Global.putString(svc.contentResolver, GS_INIT, v) }
        AgentLog.add("tilt sensor: reference ${if (undo) "put back" else "zeroed"} to $v")
        return if (TvSystem.secureKey(svc, GS_INIT) == v) null else "the reference did not stick"
    }
}
