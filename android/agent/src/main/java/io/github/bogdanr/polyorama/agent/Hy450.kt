package io.github.bogdanr.polyorama.agent

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * HY450 projection hardware (plan `2026-10-30-polyorama-hy450-keystone-off-v1`): the built-in
 * keystone, its camera auto keystone and the focus motor. Everything here is HY450-only
 * ([Sys.HY450]); the HY300 has no display-HAL keystone and no focus motor (the motor node exists
 * there but drives nothing).
 *
 * - Corners: `AwTvDisplayManager.setKeystoreValue` (services.jar) → HIDL
 *   `IDisplayConfig.keystoneSetCoordinates`, stored in `persist.display.keystone_*`, which
 *   system_server re-applies at boot. `persist.htc.keystone.*` is the vendor menu's copy.
 * - Auto keystone is the camera one, `persist.sys.tpryxcrt` (run by `com.hysd.vafocus` after a
 *   move); the vendor service forces `persist.sys.tpryauto` to 0 whenever a camera is present.
 * - Focus: `motor_ctrl` takes the numbers `PhoneWindowManager` writes for the remote's focus keys.
 * Works from the app uid because SELinux is permissive on this firmware.
 */
object Hy450 {
    const val AUTO_KEYSTONE = "persist.sys.tpryxcrt"
    const val AUTOFOCUS = "persist.sys.vafocus"

    /**
     * The vendor service reads `persist.sys.up<name>` for its power-on run and `<name>` after a
     * move (`com.hysd.vafocus` LocalService), so a switch sets both.
     */
    fun setBoth(prop: String, on: Boolean): Boolean {
        val v = if (on) "1" else "0"
        return Sys.setprop(prop, v) and Sys.setprop(prop.replace("persist.sys.", "persist.sys.up"), v)
    }
    const val MOTOR = "/sys/devices/platform/motor_ctr/motor_ctrl"
    private const val CORNER = "persist.display.keystone_"
    private const val MENU_CORNER = "persist.htc.keystone."

    /**
     * setKeystoreValue's order after the two zooms: lb, rb, lt, rt (its dex: p1/p2 -> lbx/lby, p3/p4 ->
     * rbx/rby, p5/p6 -> ltx/lty, p7/p8 -> rtx/rty). Flat corners hid a wrong order until 2026-10-31.
     */
    private val CORNERS = listOf("lbx", "lby", "rbx", "rby", "ltx", "lty", "rtx", "rty")

    /** Focus key codes (keycode 317 = up, 318 = down): first press, then every [FOCUS_REPEAT_MS] while held. */
    private const val FOCUS_UP = 2049
    private const val FOCUS_DOWN = 2305
    private const val FOCUS_UP_HELD = 2178
    private const val FOCUS_DOWN_HELD = 2434
    const val FOCUS_REPEAT_MS = 400

    /** Panel size the corners are in (pixels). */
    fun panel(): Pair<Int, Int> {
        val f = Sys.getprop("persist.vendor.disp.screensize").split('x').mapNotNull { it.trim().toIntOrNull() }
        return if (f.size == 2 && f[0] > 0 && f[1] > 0) f[0] to f[1] else 1920 to 1080
    }

    fun corner(name: String): Int = Sys.getprop(CORNER + name).toIntOrNull() ?: 0

    private fun zoomFlat(): Boolean =
        listOf("zoom_h", "zoom_v").all { (Sys.getprop(CORNER + it).toFloatOrNull() ?: 100f) == 100f }

    /** True while any corner is pulled in (or zoomed): the picture is warped. */
    fun keystoneOn(): Boolean = CORNERS.any { corner(it) != 0 } || !zoomFlat()

    fun autoKeystone(): Boolean = Sys.getprop(AUTO_KEYSTONE) == "1"

    /** Flat corners, 100 % zoom, like the firmware's boot path. Null = done, else why not. */
    fun flatten(ctx: Context): String? = setCorners(ctx, IntArray(CORNERS.size))

    /**
     * Corners in [ProjectorKeystone] order (ltx lty rtx rty lbx lby rbx rby, panel pixels), 100 %
     * zoom. The vendor setter runs in a child process ([KeystoneTool]) so services.jar never loads
     * into the agent.
     */
    fun setCorners(ctx: Context, n: IntArray): String? {
        if (!Sys.HY450) return "not an HY450"
        val v = ProjectorKeystone.NAMES.zip(n.toList()).toMap()
        val args = listOf("100.0", "100.0") + CORNERS.map { v.getValue(it).toString() }
        // The kept-open helper answers in ~0.12 s (a new app_process loads services.jar: ~1.9 s, plan
        // camera-keystone CK3); a helper that fails or is too slow is dropped and the one-shot tool runs.
        val out = KeystoneServer.send(ctx, args) ?: try {
            val pb = ProcessBuilder(listOf("app_process", "/system/bin", KeystoneTool::class.java.name) + args)
            pb.environment()["CLASSPATH"] = ctx.applicationInfo.sourceDir + ":/system/framework/services.jar"
            pb.redirectErrorStream(true)
            val p = pb.start()
            if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); return "keystone tool timed out" }
            p.inputStream.bufferedReader().readText().trim()
        } catch (e: Exception) {
            return "keystone tool: ${e.javaClass.simpleName}: ${e.message}"
        }
        // The vendor menu reapplies its own copy when opened: flat ones too (its unit for others is unknown).
        if (n.all { it == 0 }) for (c in CORNERS) Sys.setprop(MENU_CORNER + c, "0")
        return if (!ProjectorKeystone.current().contentEquals(n)) "keystone not applied (${out.lines().lastOrNull().orEmpty()})" else null
    }

    /**
     * Steps taken below the driver's lower limit through `motor_ctrl_no_limit`, which the driver
     * does not count. The factory limit (~340) stops short of the lens's mechanical end, and at a
     * short throw the sharp picture is at that end (p4, 2026-10-30). Lost on restart: the driver's
     * own count stays right, only this offset is forgotten.
     */
    @Volatile private var below = 0
    /** Most uncounted steps below the limit: the lens's end was ~60 below on p4; past it the motor only stalls. */
    private const val BELOW_MAX = 80
    /** The driver's limit flag is set at both ends; below this position it is the lower one. */
    private const val LOW_END = 400

    /** One focus step ([held] = the bigger step the firmware repeats while the key is held). */
    fun focus(up: Boolean, held: Boolean): String? {
        if (!Sys.HY450) return "no focus motor on this projector"
        val n = if (held) 2 else 1
        val f = Sys.read(MOTOR).split('.')
        val atLow = f.getOrNull(0)?.trim() == "01" && (f.getOrNull(1)?.trim()?.toIntOrNull() ?: LOW_END) < LOW_END
        // Below the limit (or going there) both directions use the uncounted steps, so the driver's count stays where it stopped.
        if (below > 0 || (!up && atLow)) {
            val k = if (up) minOf(n, below) else minOf(n, BELOW_MAX - below)
            if (k <= 0) return null
            val why = noLimit(up, k) ?: run { below += if (up) -k else k; null }
            if (why != null || k == n || !up) return why
        }
        val v = if (up) (if (held) FOCUS_UP_HELD else FOCUS_UP) else (if (held) FOCUS_DOWN_HELD else FOCUS_DOWN)
        return try { File(MOTOR).writeText(v.toString()); null } catch (e: Exception) { "focus motor: ${e.message}" }
    }

    /** [k] uncounted steps (`motor_ctrl_no_limit`: 1 = up, 2 = down). The node is root-only: through su (Magisk). */
    private fun noLimit(up: Boolean, k: Int): String? = try {
        val cmd = List(k) { "echo ${if (up) 1 else 2} > ${MOTOR}_no_limit" }.joinToString("; sleep 0.15; ")
        val p = ProcessBuilder(Sys.SU, "-c", cmd).redirectErrorStream(true).start()
        if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroy(); "focus motor: su timed out" }
        else if (p.exitValue() != 0) "focus motor: ${p.inputStream.bufferedReader().readText().trim().ifEmpty { "su refused" }}"
        else null
    } catch (e: Exception) { "focus motor: ${e.message}" }

    /** The lens position: the driver's count (`dd.ppp.ll`, the middle field) minus the uncounted steps below its limit. */
    fun focusPosition(): Int? = Sys.read(MOTOR).split('.').getOrNull(1)?.trim()?.toIntOrNull()?.let { it - below }
}

/**
 * `app_process` entry for [Hy450.flatten]: calls the vendor keystone setter with the arguments
 * (zoomH zoomV lbx lby ltx lty rbx rby rtx rty). Runs with services.jar on the class path only.
 */
object KeystoneTool {
    /** `serve`: one call per stdin line (the same 10 numbers), "ok" or "err …" per line, until stdin closes. */
    @JvmStatic
    fun main(a: Array<String>) {
        val c = Class.forName("com.softwinner.tv.AwTvDisplayManager")
        val types = Array<Class<*>>(10) { if (it < 2) Float::class.javaPrimitiveType!! else Int::class.javaPrimitiveType!! }
        val set = c.getMethod("setKeystoreValue", *types)
        val inst = c.getMethod("getInstance").invoke(null)
        fun apply(v: List<String>) = set.invoke(inst, *Array<Any>(10) { if (it < 2) v[it].toFloat() else v[it].toInt() })
        if (a.firstOrNull() != "serve") { apply(a.toList()); println("ok"); return }
        println("ready"); System.out.flush()
        while (true) {
            val line = readLine() ?: return
            val v = line.trim().split(Regex("\\s+"))
            println(try { if (v.size != 10) "err 10 numbers" else { apply(v); "ok" } } catch (e: Throwable) { "err ${e.javaClass.simpleName}: ${e.message}" })
            System.out.flush()
        }
    }
}

/**
 * A [KeystoneTool] in `serve` mode kept open between writes (alignment drags, auto keystone), closed
 * after [IDLE_MS] without a write so services.jar doesn't stay in memory. Null from [send] = no answer
 * from it (the caller runs the one-shot tool).
 */
private object KeystoneServer {
    private const val IDLE_MS = 60_000L
    private const val START_MS = 10_000L
    private const val ANSWER_MS = 3_000L
    private var proc: Process? = null
    private var input: java.io.BufferedWriter? = null
    private val lines = java.util.concurrent.LinkedBlockingQueue<String>()
    @Volatile private var lastUse = 0L

    @Synchronized fun send(ctx: Context, args: List<String>): String? {
        lastUse = android.os.SystemClock.elapsedRealtime()
        if (proc?.isAlive != true && !start(ctx)) return null
        return try {
            lines.clear()
            input!!.apply { write(args.joinToString(" ")); newLine(); flush() }
            val r = lines.poll(ANSWER_MS, TimeUnit.MILLISECONDS)
            if (r == null || !r.startsWith("ok")) { stop(); null } else r
        } catch (e: Exception) { stop(); null }
    }

    private fun start(ctx: Context): Boolean = try {
        stop()
        val pb = ProcessBuilder("app_process", "/system/bin", KeystoneTool::class.java.name, "serve")
        pb.environment()["CLASSPATH"] = ctx.applicationInfo.sourceDir + ":/system/framework/services.jar"
        pb.redirectErrorStream(true)
        val p = pb.start()
        proc = p
        input = p.outputStream.bufferedWriter()
        lines.clear()
        Thread({
            try { p.inputStream.bufferedReader().forEachLine { lines.offer(it.trim()) } } catch (_: Exception) {}
        }, "keystone-server-out").apply { isDaemon = true }.start()
        Thread({
            while (proc === p && p.isAlive) {
                Thread.sleep(5_000L)
                if (android.os.SystemClock.elapsedRealtime() - lastUse > IDLE_MS) synchronized(this) { if (proc === p) stop() }
            }
        }, "keystone-server-idle").apply { isDaemon = true }.start()
        val first = lines.poll(START_MS, TimeUnit.MILLISECONDS)
        if (first == "ready") true else { stop(); false }
    } catch (e: Exception) { stop(); false }

    private fun stop() {
        try { input?.close() } catch (_: Exception) {}
        proc?.destroy()
        proc = null; input = null
    }
}
