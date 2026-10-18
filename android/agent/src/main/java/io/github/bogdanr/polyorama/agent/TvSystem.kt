package io.github.bogdanr.polyorama.agent

/**
 * Minimal client for the Allwinner tvserver HIDL service
 * (vendor.aw.homlet.tvsystem.tvserver@1.0::ITvServer/default), the backend of the OEM settings.
 * Found and verified in plan B4 (probe TvServer.kt); here only what the agent needs today.
 *
 * Power-on mode (AwTvSystemTypes.EnumPowerMode, factoryGetPowerMode 136 / factorySetPowerMode 135):
 * 0 standby (factory default: waits for the button), 1 direct (boots when power comes back),
 * 2 memory (last state). Stored by tvserver itself, survives power cuts (owner test on p2).
 *
 * HwBinder/HwParcel are @SystemApi, reached by reflection; works from the app uid on this firmware.
 */
object TvSystem {
    private const val IFACE = "vendor.aw.homlet.tvsystem.tvserver@1.0::ITvServer"
    val POWER_MODES = mapOf(0 to "standby", 1 to "direct", 2 to "memory")

    private val parcelCls by lazy { Class.forName("android.os.HwParcel") }
    private val binderIface by lazy { Class.forName("android.os.IHwBinder") }

    private fun service(): Any =
        Class.forName("android.os.HwBinder")
            .getMethod("getService", String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, IFACE, "default", false) ?: error("tvserver not registered")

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

    private fun <T> transact(code: Int, args: List<Any>, read: (Any) -> T): T {
        val req = parcelCls.getConstructor().newInstance()
        call(req, "writeInterfaceToken", IFACE)
        for (a in args) when (a) {
            is Int -> call(req, "writeInt32", a)
            is String -> call(req, "writeString", a)
        }
        val reply = parcelCls.getConstructor().newInstance()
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

    private fun transactInt(code: Int, vararg args: Int): Int = transact(code, args.toList()) { call(it, "readInt32") as Int }

    fun getPowerMode(): Int = transactInt(136)
    fun setPowerMode(v: Int): Int {
        require(v in POWER_MODES) { "power mode must be 0..2" }
        return transactInt(135, v)
    }

    // ---- Picture and mirror (cluster plan C5.1, proven by lane B from the app uid) ---------------
    // 97 setPq(id, v) / 98 getPq(id): 1 brightness, 2 contrast, 3 saturation, 4 hue, 5 sharpness
    // (0..100), 12 colour temperature (0..2). 99/100 picture mode by name. 127/128 panel value:
    // ONLY type 3 (mirror) is ever written; the other types can harm or blank the panel.

    val PICTURE_MODES = listOf("standard", "cinema", "vivid", "custom")
    val MIRRORS = listOf("front", "rear", "ceiling", "rear_ceiling")
    private const val PANEL_MIRROR = 3
    private val PQ_IDS = setOf(1, 2, 3, 4, 5, 12)

    fun getPq(id: Int): Int = transactInt(98, id)
    fun setPq(id: Int, v: Int): Int {
        require(id in PQ_IDS) { "pq id must be 1..5 or 12" }
        require(v in (if (id == 12) 0..2 else 0..100)) { "pq $id value out of range" }
        return transactInt(97, id, v)
    }

    // ---- Light source enable (lamp plan 2026-10-18, 2.1) -------------------------------------------
    // PQ 19 = AwTvSystemManager.setBacklightEnable. Only `1` is ever written by the agent: it relights
    // a lamp that `sys.shutdown_backlight=1` switched off while Android stays awake (~250 ms, no
    // flash, bl_power reads 6 afterwards and looks the same as 0; owner-confirmed on p2/p3,
    // spike settings-20261012-p2). Lamp OFF is the guard property, never PQ 19 = 0: with the
    // watchdog armed a stopped fan would count strikes.
    private const val PQ_LIGHT = 19

    fun getLight(): Int = transactInt(98, PQ_LIGHT)
    fun lightOn(): Int = transactInt(97, PQ_LIGHT, 1)

    fun getPictureMode(): String = transact(100, emptyList()) { call(it, "readString") as String }.lowercase()
    fun setPictureMode(name: String): Int {
        require(name in PICTURE_MODES) { "mode must be ${PICTURE_MODES.joinToString("|")}" }
        return transact(99, listOf(name)) { call(it, "readInt32") as Int }
    }

    fun getMirror(): Int = transactInt(128, PANEL_MIRROR)

    /**
     * Mirror like the OEM Projection Mode screen: tvserver panel value plus
     * `persist.sys.panelvalue` (the OEM menu reads it back). Reboot persistence untested (C0.5).
     */
    fun setMirror(v: Int): Int {
        require(v in 0..3) { "mirror must be 0..3" }
        val rc = transactInt(127, PANEL_MIRROR, v)
        Sys.setprop("persist.sys.panelvalue", v.toString())
        return rc
    }

    /**
     * Owner rule (2026-10-12): units boot on their own when power comes back. Applied at every agent
     * start, so a fresh install or an OEM reset is fixed without anyone touching the unit.
     * [wanted] comes from the agent prefs (default direct) so the settings registry can change it later.
     */
    fun ensurePowerMode(wanted: Int) {
        val name = POWER_MODES[wanted] ?: return
        runCatching {
            val now = getPowerMode()
            if (now == wanted) return
            val rc = setPowerMode(wanted)
            AgentLog.add("power-on mode ${POWER_MODES[now] ?: now} -> $name (rc=$rc, now ${POWER_MODES[getPowerMode()]})")
        }.onFailure { AgentLog.add("power-on mode: tvserver unavailable (${it.javaClass.simpleName}: ${it.message})") }
    }
}
