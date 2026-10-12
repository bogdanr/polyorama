package io.github.bogdanr.polyorama.probe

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
     *  (last state). factoryGetPowerMode 136 / factorySetPowerMode 135. Setter is owner-gated in HttpServer. */
    val POWER_MODES = mapOf(0 to "standby", 1 to "direct", 2 to "memory")
    fun getPowerMode(): Int = int(136)
    fun setPowerMode(v: Int): Int {
        require(v in POWER_MODES) { "power mode must be 0..2" }
        return int(135, v)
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
        val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        "error $what: ${c.javaClass.name}: ${c.message}\n"
    }

    fun report(): String = guarded("report") {
        buildString {
            appendLine("# tvserver ($IFACE)")
            appendLine("picture_mode=${getMode()}")
            for ((id, n) in PQ_NAMES) appendLine("pq.$id.$n=${getPq(id)}")
            appendLine("panel.mirror=${getMirror()}")
            appendLine("power_mode=${runCatching { getPowerMode() }.getOrElse { "error ${it.javaClass.simpleName}" }}")
            appendLine("persist.sys.panelvalue=${Sys.getprop("persist.sys.panelvalue")}")
        }
    }

    fun httpSetPq(id: Int?, v: Int?) = guarded("pq") {
        if (id == null || v == null) return@guarded "need ?id=1..6&v=0..100 or ?id=12&v=0..2\n"
        val r = setPq(id, v); "set pq.$id=$v rc=$r now=${getPq(id)}\n"
    }
    fun httpSetMode(name: String?) = guarded("mode") {
        if (name.isNullOrEmpty()) return@guarded "need ?name=<mode>\n"
        val r = setMode(name); "set mode=$name rc=$r now=${getMode()}\n"
    }
    fun httpSetPowerMode(v: Int?) = guarded("power") {
        if (v == null) return@guarded "need ?mode=0..2 (0 standby, 1 direct, 2 memory)\n"
        val r = setPowerMode(v); val now = getPowerMode()
        "set power_mode=$v rc=$r now=$now (${POWER_MODES[now]})\n"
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
