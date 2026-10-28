package io.github.bogdanr.polyorama.probe

import android.content.Context

/**
 * Plan B4: direct client for the Allwinner tvserver HIDL service
 * (vendor.aw.homlet.tvsystem.tvserver@1.0::ITvServer/default), the backend the OEM settings app
 * (com.htc.htcsettings) uses for picture and projection settings. Lets us change them without
 * opening any OEM screen.
 *
 * Transaction codes, decoded from the OEM client (jadx):
 *   97  setPq(id, value) -> int        98  getPq(id) -> int
 *       id 1 brightness, 2 contrast, 3 saturation, 4 hue, 5 sharpness (0..100), 6 lamp level (setBacklight, 0..100), 12 colour temp (0..2)
 *   99  setPictureMode(name) -> int    100 getPictureMode() -> String
 *   127 factorySetPanelValue(type, value) -> int   128 factoryGetPanelValue(type) -> int
 *       type 3 = E_AW_PANEL_CONFIG_MIRROR, value 0 front, 1 rear, 2 ceiling, 3 rear ceiling
 *
 * Safety: the other panel types (colour depth, LVDS mapping, drive currents, PWM frequency) can
 * damage or blank the panel, so only type 3 is ever written here. PQ ids are limited to 1..5.
 *
 * HwBinder/HwParcel are @SystemApi, so they are reached by reflection. If the hidden-API policy
 * blocks that for our uid the error says so (the fallback is the same class run as shell through
 * app_process, see [main]).
 */
object TvServer {
    private const val IFACE = "vendor.aw.homlet.tvsystem.tvserver@1.0::ITvServer"
    const val PANEL_MIRROR = 3
    private val PQ_NAMES = mapOf(1 to "brightness", 2 to "contrast", 3 to "saturation", 4 to "hue", 5 to "sharpness", 6 to "lamp", 12 to "color_temp")
    /** Allowed range per PQ id; colour temperature (12) is the OEM 3-step slider (setMax(2)). */
    private fun pqRange(id: Int) = if (id == 12) 0..2 else 0..100

    private val parcelCls by lazy { Class.forName("android.os.HwParcel") }
    private val binderIface by lazy { Class.forName("android.os.IHwBinder") }

    private fun service(): Any {
        val hw = Class.forName("android.os.HwBinder")
        val get = hw.getMethod("getService", String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
        return get.invoke(null, IFACE, "default", false) ?: error("tvserver not registered")
    }

    private fun parcel(): Any = parcelCls.getConstructor().newInstance()
    private fun call(p: Any, name: String, vararg args: Any): Any? {
        val types = args.map {
            when (it) {
                is Int -> Int::class.javaPrimitiveType!!
                is String -> String::class.java
                else -> it.javaClass
            }
        }.toTypedArray()
        return parcelCls.getMethod(name, *types).invoke(p, *args)
    }

    /** One HIDL transaction: writes the interface token and [args], returns the reply via [read]. */
    private fun <T> transact(code: Int, args: List<Any>, read: (Any) -> T): T {
        val req = parcel()
        call(req, "writeInterfaceToken", IFACE)
        for (a in args) when (a) {
            is Int -> call(req, "writeInt32", a)
            is String -> call(req, "writeString", a)
        }
        val reply = parcel()
        try {
            binderIface.getMethod("transact", Int::class.javaPrimitiveType, parcelCls, parcelCls, Int::class.javaPrimitiveType)
                .invoke(service(), code, req, reply, 0)
            call(reply, "verifySuccess")
            call(req, "releaseTemporaryStorage")
            return read(reply)
        } finally {
            call(reply, "release")
        }
    }

    private fun int(code: Int, vararg a: Any) = transact(code, a.toList()) { call(it, "readInt32") as Int }

    fun getPq(id: Int): Int = int(98, id)
    fun setPq(id: Int, v: Int): Int {
        require(id in PQ_NAMES) { "pq id must be 1..6 or 12" }
        require(v in pqRange(id)) { "value must be in ${pqRange(id)}" }
        return int(97, id, v)
    }
    fun getMode(): String = transact(100, emptyList()) { call(it, "readString") as String }
    fun setMode(name: String): Int = transact(99, listOf(name)) { call(it, "readInt32") as Int }
    fun getMirror(): Int = int(128, PANEL_MIRROR)
    fun setMirror(v: Int): Int {
        require(v in 0..3) { "mirror must be 0..3" }
        return int(127, PANEL_MIRROR, v)
    }

    /** AC power-on behaviour (AwTvSystemTypes.EnumPowerMode): 0 standby, 1 direct (boot on power), 2 memory
     *  (last state). Setter is owner-gated in HttpServer.
     *
     *  The HIDL transaction codes are per firmware: the HY450 (H726, Android 14) interface inserts
     *  extra methods before factorySet/GetPowerMode, shifting every later code. Verified by
     *  disassembling BpHwTvServer::_hidl_factorySetPowerMode in each vendor lib:
     *    HY300 (SDK 30): set 135 / get 136      HY450 (SDK 34): set 152 / get 153 */
    val POWER_MODES = mapOf(0 to "standby", 1 to "direct", 2 to "memory")
    private val RAW_PAIRS = listOf(135 to 136, 152 to 153)
    @Volatile private var rawPair: Pair<Int, Int>? = null

    private fun pair(): Pair<Int, Int> {
        rawPair?.let { return it }
        val guess = if (android.os.Build.VERSION.SDK_INT >= 34) RAW_PAIRS[1] else RAW_PAIRS[0]
        for (p in listOf(guess) + RAW_PAIRS) {
            val v = runCatching { int(p.second) }.getOrNull()
            if (v != null && v in POWER_MODES) { rawPair = p; return p }
        }
        return guess
    }

    fun getPowerMode(): Int = int(pair().second)
    fun setPowerMode(v: Int): Int {
        require(v in POWER_MODES) { "power mode must be 0..2" }
        return int(pair().first, v)
    }

    // ---- Vendor framework path, same calls the agent uses (agent TvSystem.kt) --------------------
    // com.softwinner.tv.AwTvSystemManager is a public class on the boot classpath of both firmwares
    // (verified in /system/framework/com.softwinner.tv.jar on HY300 SDK 30 and HY450 SDK 34: same
    // getInstance(Context) / getPowerOnMode() / setPowerOnMode(EnumPowerMode) / getEnv / setEnv
    // signatures, EnumPowerMode STANDBY=0 DIRECT=1 MEMORY=2). It resolves the HIDL code itself, so
    // it is the firmware-independent path; the raw pair above is the fallback.
    private const val FW_CLASS = "com.softwinner.tv.AwTvSystemManager"
    private const val FW_ENUM = "com.softwinner.tv.common.AwTvSystemTypes\$EnumPowerMode"
    private val FW_FIELDS = mapOf(0 to "E_AW_POWER_MODE_STANDBY", 1 to "E_AW_POWER_MODE_DIRECT", 2 to "E_AW_POWER_MODE_MEMORY")

    /**
     * Why the framework path failed, for `/tv` on a unit with no adb. The vendor class lives in a
     * boot-classpath jar that is not part of the platform API, so on Android 11+ the hidden-API
     * policy can refuse it even though the class loads. The message is the only way to tell that
     * apart from "the firmware does not have it".
     */
    @Volatile var fwError: String? = null
        private set

    private fun fwManager(ctx: Context): Any? = runCatching {
        Class.forName(FW_CLASS).getMethod("getInstance", Context::class.java).invoke(null, ctx.applicationContext)
    }.onFailure { fwError = "getInstance: ${it.javaClass.simpleName}: ${it.message}" }.getOrNull()

    fun fwGetPowerMode(ctx: Context): Int? {
        val m = fwManager(ctx) ?: return null
        return runCatching {
            val e = Class.forName(FW_CLASS).getMethod("getPowerOnMode").invoke(m) ?: return null
            e.javaClass.getMethod("getValue").invoke(e) as Int
        }.onFailure { fwError = "getPowerOnMode: ${it.javaClass.simpleName}: ${it.message}" }.getOrNull()
    }

    fun fwSetPowerMode(ctx: Context, v: Int): Int? {
        val m = fwManager(ctx) ?: return null
        val field = FW_FIELDS[v] ?: return null
        val e = runCatching { Class.forName(FW_ENUM).getField(field).get(null) }.getOrNull() ?: return null
        return runCatching {
            Class.forName(FW_CLASS).getMethod("setPowerOnMode", e.javaClass).invoke(m, e) as Int
        }.getOrNull()
    }

    /** The u-boot variable tvserver writes the mode into (see CSystemCtrl::setPowerMode). */
    fun fwEnvGet(ctx: Context, key: String): String? {
        val m = fwManager(ctx) ?: return null
        return runCatching { Class.forName(FW_CLASS).getMethod("getEnv", String::class.java).invoke(m, key) as String? }.getOrNull()
    }

    // ---- PQ 19: light source enable (AwTvSystemManager.setBacklightEnable -> setPQValue(19, 0|1)).
    // Owner-gated in HttpServer. Every call path ends with the light ON (finally), and turns it back on
    // early if the fan looks stopped: the PhoneWindowManager fan watchdog powers the unit off after
    // ~4 low tach samples 1.8 s apart (~7 s), see NOTES-hardware "fan watchdog".
    private const val PQ_BACKLIGHT = 19
    private const val FAN = "/sys/devices/platform/fan_ctrl/debug_fantrl"
    private const val BL_POWER = "/sys/class/backlight/tv/bl_power"
    private const val FAN_LOW = 85          // watchdog threshold
    private const val FAN_LOW_ABORT_MS = 3000L
    private val lampLock = Any()
    private fun rd(p: String) = runCatching { java.io.File(p).readText().trim() }.getOrDefault("?")
    private fun fan() = rd(FAN).toIntOrNull() ?: -1
    fun getBacklight(): Int = int(98, PQ_BACKLIGHT)
    fun setBacklight(on: Boolean): Int = int(97, PQ_BACKLIGHT, if (on) 1 else 0)

    /** Tracks "fan reading below the watchdog threshold". The tach counter resets every 1.8 s, so one low
     *  sample is normal; only a continuous low stretch >= [FAN_LOW_ABORT_MS] counts as a stopped fan. */
    private class FanWatch {
        private var lowSince = -1L
        fun stopped(nowMs: Long, f: Int): Boolean {
            if (f in 0 until FAN_LOW) { if (lowSince < 0) lowSince = nowMs } else lowSince = -1
            return lowSince >= 0 && nowMs - lowSince >= FAN_LOW_ABORT_MS
        }
    }

    /** Light off for [ms] (100..60000), sampling pq19/bl_power/fan every 200 ms, then on again. */
    fun httpBacklightPulse(ms: Int?) = guarded("backlight") {
        synchronized(lampLock) {
            val dur = (ms ?: 2000).coerceIn(100, 60_000)
            val t0 = System.nanoTime()
            fun t() = (System.nanoTime() - t0) / 1_000_000
            fun state() = "pq19=${getBacklight()} bl_power=${rd(BL_POWER)} fan=${fan()}"
            val sb = StringBuilder("# light off for $dur ms (auto on; early on if fan low ${FAN_LOW_ABORT_MS} ms)\n")
            sb.append("t=0 before ${state()}\n")
            val watch = FanWatch()
            var reason = "timeout"
            try {
                sb.append("t=${t()} off rc=${setBacklight(false)}\n")
                while (t() < dur) {
                    Thread.sleep(200)
                    val f = fan(); val now = t()
                    sb.append("t=$now pq19=${getBacklight()} bl_power=${rd(BL_POWER)} fan=$f\n")
                    if (watch.stopped(now, f)) { reason = "fan low"; break }
                }
            } finally {
                sb.append("t=${t()} on rc=${setBacklight(true)} ($reason)\n")
            }
            repeat(5) { Thread.sleep(300); sb.append("t=${t()} after ${state()}\n") }
            sb.toString()
        }
    }

    /** Strobe: [hz] (0.2..30) for [ms] (100..10000), [duty] = lit fraction (0.05..0.95). Ends lit.
     *  Reports how long each tvserver call took, which bounds the usable strobe rate. */
    fun httpStrobe(hz: Double?, ms: Int?, duty: Double?) = guarded("strobe") {
        synchronized(lampLock) {
            val f = (hz ?: 2.0).coerceIn(0.2, 30.0)
            val dur = (ms ?: 3000).coerceIn(100, 10_000).toLong()
            val d = (duty ?: 0.5).coerceIn(0.05, 0.95)
            val period = (1e9 / f).toLong()
            val t0 = System.nanoTime()
            fun sleepUntil(ns: Long) { val w = ns - System.nanoTime(); if (w > 0) java.util.concurrent.locks.LockSupport.parkNanos(w) }
            val onCalls = ArrayList<Long>(); val offCalls = ArrayList<Long>()
            fun timed(on: Boolean) { val c = System.nanoTime(); setBacklight(on); (if (on) onCalls else offCalls).add(System.nanoTime() - c) }
            val watch = FanWatch()
            var cycles = 0; var late = 0; var reason = "done"
            try {
                while (System.nanoTime() - t0 < dur * 1_000_000L) {
                    val start = t0 + cycles * period
                    if (System.nanoTime() - start > period / 4) late++
                    sleepUntil(start); timed(true)
                    sleepUntil(start + (d * period).toLong()); timed(false)
                    cycles++
                    if (watch.stopped((System.nanoTime() - t0) / 1_000_000, fan())) { reason = "fan low"; break }
                }
            } finally {
                timed(true)
            }
            fun stats(l: ArrayList<Long>): String {
                if (l.isEmpty()) return "n=0"
                l.sort(); fun p(x: Double) = l[((l.size - 1) * x).toInt()] / 1000
                return "min=${l.first() / 1000} p50=${p(0.5)} p95=${p(0.95)} max=${l.last() / 1000} n=${l.size}"
            }
            "# strobe ${"%.2f".format(f)} Hz duty ${"%.2f".format(d)} for $dur ms: cycles=$cycles late=$late ($reason)\n" +
                "tvserver on-call us: ${stats(onCalls)}\n" +
                "tvserver off-call us: ${stats(offCalls)}\n" +
                "end pq19=${getBacklight()} bl_power=${rd(BL_POWER)} fan=${fan()}\n"
        }
    }

    private fun guarded(what: String, f: () -> String): String = try {
        f()
    } catch (e: Throwable) {
        "error $what: ${short(e)}\n"
    }

    /** Compact one-line cause, unwrapping reflection wrappers. */
    private fun short(e: Throwable): String {
        val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        return "${c.javaClass.simpleName}: ${c.message}"
    }

    /**
     * The raw HIDL half is guarded per call, not as one block: on the HY450 (p4) the tvserver
     * binder answers -61 to every call from the probe uid, and a single failure used to abort the
     * whole report -- losing the framework fields, which are the only ones that work there and the
     * only way to check BOOTMODE on a unit with no adb.
     */
    fun report(ctx: Context? = null): String = buildString {
        appendLine("# tvserver ($IFACE)")
        val mode = runCatching { getMode() }
        mode.fold(
            onSuccess = { appendLine("picture_mode=$it") },
            onFailure = { appendLine("hidl=unavailable (${short(it)})") }
        )
        if (mode.isSuccess) {
            for ((id, n) in PQ_NAMES) appendLine("pq.$id.$n=${runCatching { getPq(id) }.getOrElse { "error ${short(it)}" }}")
            appendLine("panel.mirror=${runCatching { getMirror() }.getOrElse { "error ${short(it)}" }}")
            appendLine("power_mode=${runCatching { getPowerMode() }.getOrElse { "error ${short(it)}" }}")
        }
        if (ctx != null) {
            val fw = fwGetPowerMode(ctx)
            appendLine("power_mode_fw=${fw ?: "unavailable"}")
            if (fw == null) appendLine("power_mode_fw_error=${fwError ?: "unknown"}")
            appendLine("BOOTMODE=${fwEnvGet(ctx, "BOOTMODE") ?: "unavailable"}")
        }
        appendLine("persist.sys.panelvalue=${Sys.getprop("persist.sys.panelvalue")}")
    }

    fun httpSetPq(id: Int?, v: Int?) = guarded("pq") {
        if (id == null || v == null) return@guarded "need ?id=1..6&v=0..100 or ?id=12&v=0..2\n"
        val r = setPq(id, v); "set pq.$id=$v rc=$r now=${getPq(id)}\n"
    }
    fun httpSetMode(name: String?) = guarded("mode") {
        if (name.isNullOrEmpty()) return@guarded "need ?name=<mode>\n"
        val r = setMode(name); "set mode=$name rc=$r now=${getMode()}\n"
    }
    fun httpSetPowerMode(ctx: Context?, v: Int?) = guarded("power") {
        if (v == null) return@guarded "need ?mode=0..2 (0 standby, 1 direct, 2 memory)\n"
        // Framework first (firmware independent), raw HIDL pair as the fallback.
        val fw = ctx?.let { fwSetPowerMode(it, v) }
        val rc = fw ?: setPowerMode(v)
        val now = ctx?.let { fwGetPowerMode(it) } ?: getPowerMode()
        "set power_mode=$v rc=$rc via=${if (fw != null) "framework" else "hidl"} now=$now (${POWER_MODES[now]})\n" +
            "BOOTMODE=${ctx?.let { fwEnvGet(it, "BOOTMODE") } ?: "n/a"}\n"
    }
    fun httpSetMirror(v: Int?) = guarded("mirror") {
        if (v == null) return@guarded "need ?v=0..3\n"
        val r = setMirror(v); "set mirror=$v rc=$r now=${getMirror()}\n"
    }

    /**
     * Shell fallback (no hidden-API checks outside zygote):
     *   CLASSPATH=$(pm path io.github.bogdanr.polyorama.probe | cut -d: -f2) \
     *     app_process / io.github.bogdanr.polyorama.probe.TvServer get|pq ID V|mode NAME|mirror V
     */
    @JvmStatic
    fun main(args: Array<String>) {
        val out = when (args.getOrNull(0)) {
            "pq" -> httpSetPq(args.getOrNull(1)?.toIntOrNull(), args.getOrNull(2)?.toIntOrNull())
            "mode" -> httpSetMode(args.getOrNull(1))
            "mirror" -> httpSetMirror(args.getOrNull(1)?.toIntOrNull())
            // Framework-path probe, for comparing app uid (hidden-API policy applies) with shell
            // (app_process, no policy): `app_process / io.github...probe.TvServer fw`
            "fw" -> {
                val ctx = try {
                    val at = Class.forName("android.app.ActivityThread")
                    val cur = at.getMethod("currentApplication").invoke(null)
                    cur?.javaClass?.getMethod("getApplicationContext")?.invoke(cur) as? Context
                } catch (e: Throwable) { null }
                val v = ctx?.let { fwGetPowerMode(it) }
                "has_framework=${runCatching { Class.forName(FW_CLASS); true }.getOrElse { false }}\n" +
                    "fw_get=${v ?: "null"}\n" +
                    "fw_error=${fwError ?: "none"}\n" +
                    "bootmode=${ctx?.let { fwEnvGet(it, "BOOTMODE") } ?: "no ctx"}\n"
            }
            else -> guarded("report") {
                buildString {
                    appendLine("picture_mode=${getMode()}")
                    for ((id, n) in PQ_NAMES) appendLine("pq.$id.$n=${getPq(id)}")
                    appendLine("panel.mirror=${getMirror()}")
                    appendLine("power_mode=${runCatching { getPowerMode() }.getOrElse { "error ${it.javaClass.simpleName}" }}")
                }
            }
        }
        print(out)
    }
}
