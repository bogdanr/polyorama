package io.github.bogdanr.polyorama.agent

import android.content.Context

/**
 * Minimal client for the Allwinner tvserver HIDL service
 * (vendor.aw.homlet.tvsystem.tvserver@1.0::ITvServer/default), the backend of the OEM settings.
 * Found and verified in plan B4 (probe TvServer.kt); here only what the agent needs today.
 *
 * Power-on mode (AwTvSystemTypes.EnumPowerMode): 0 standby (factory default: waits for the
 * button), 1 direct (boots when power comes back), 2 memory (last state). tvserver stores it in
 * the u-boot env partition as `BOOTMODE=standby|direct|memory`; u-boot's `box_start_os` reads
 * that at power-on and only falls back to the device-tree `start_type` when the flag is absent.
 * So this one value is the whole "does it start by itself when power comes back" switch.
 *
 * Two ways to reach it, and the order matters:
 *  - [fw*] use the vendor framework class `com.softwinner.tv.AwTvSystemManager`
 *    (/system/framework/com.softwinner.tv.jar, public API). It resolves the HIDL transaction code
 *    itself, so it survives a firmware change. **The jar is only a shared library declared in
 *    /system/etc/permissions/com.softwinner.tv.xml**, so the app must ask for it with
 *    `<uses-library android:name="com.softwinner.tv" android:required="false"/>` in its manifest;
 *    without that line the class is a ClassNotFoundException and this whole path is dead
 *    (verified on p3 2026-10-28: before the manifest entry `power_mode_fw=unavailable`, after it
 *    `power_mode_fw=1` and `BOOTMODE=direct`).
 *  - [getPowerMode]/[setPowerMode] use raw HIDL transaction codes. Those differ per firmware:
 *    the HY450 (H726, Android 14) interface inserts extra methods (SubDeviceHDMIGetHDMIDebugInfo,
 *    SubDeviceHDMIPullHotPlug, SubDeviceSeamlessEnable/Disable) before factorySet/GetPowerMode,
 *    which shifts every later code. Verified by disassembling BpHwTvServer::_hidl_factorySetPowerMode
 *    in each vendor lib:
 *      HY300 (SDK 30): set 135 / get 136      HY450 (SDK 34): set 152 / get 153
 *    [rawPair] picks the right pair per firmware. Kept only as a fallback.
 *
 * HwBinder/HwParcel are @SystemApi, reached by reflection; works from the app uid on this firmware.
 */
object TvSystem {
    private const val IFACE = "vendor.aw.homlet.tvsystem.tvserver@1.0::ITvServer"
    val POWER_MODES = mapOf(0 to "standby", 1 to "direct", 2 to "memory")

    // ---- Vendor framework path (firmware independent) ------------------------------------------
    // AwTvSystemManager.getInstance(Context) -> setPowerOnMode(EnumPowerMode) / getPowerOnMode()
    // and getEnv(String) / setEnv(String, String) for the raw u-boot variables (BOOTMODE).
    private const val FW_CLASS = "com.softwinner.tv.AwTvSystemManager"
    private const val FW_ENUM = "com.softwinner.tv.common.AwTvSystemTypes\$EnumPowerMode"
    private val FW_FIELDS = mapOf(
        0 to "E_AW_POWER_MODE_STANDBY",
        1 to "E_AW_POWER_MODE_DIRECT",
        2 to "E_AW_POWER_MODE_MEMORY",
    )

    private val fwClass by lazy { runCatching { Class.forName(FW_CLASS) }.getOrNull() }
    private val fwEnum by lazy { runCatching { Class.forName(FW_ENUM) }.getOrNull() }

    /**
     * Why the framework path failed, for the log and for `GET /tv` on a unit with no adb. A missing
     * `<uses-library android:name="com.softwinner.tv"/>` shows up here as a ClassNotFoundException.
     */
    @Volatile var fwError: String? = null
        private set

    /** True when this firmware ships the vendor framework class (HY300 and HY450 both do). */
    val hasFramework: Boolean get() = fwClass != null && fwEnum != null

    private fun fwManager(ctx: Context): Any? {
        val c = fwClass ?: run { fwError = "class $FW_CLASS not found (uses-library missing?)"; return null }
        return runCatching {
            c.getMethod("getInstance", Context::class.java).invoke(null, ctx.applicationContext)
        }.onFailure { fwError = "getInstance: ${it.javaClass.simpleName}: ${it.message}" }.getOrNull()
    }

    /** The vendor's secure storage (tvserver; survives a factory reset of the settings): null = unreadable. */
    fun secureKey(ctx: Context, key: String): String? = runCatching {
        val m = fwManager(ctx) ?: return null
        m.javaClass.getMethod("getSecureStorageKey", String::class.java).invoke(m, key) as String?
    }.getOrNull()

    fun setSecureKey(ctx: Context, key: String, v: String): Boolean = runCatching {
        val m = fwManager(ctx) ?: return false
        m.javaClass.getMethod("setSecureStorageKey", String::class.java, String::class.java).invoke(m, key, v) as Boolean
    }.getOrDefault(false)

    private fun fwEnumValue(v: Int): Any? {
        val e = fwEnum ?: return null
        val field = FW_FIELDS[v] ?: return null
        return runCatching { e.getField(field).get(null) }.getOrNull()
    }

    /** Power-on mode through the framework class, or null when it is unavailable/refuses. */
    fun fwGetPowerMode(ctx: Context): Int? {
        val m = fwManager(ctx) ?: return null
        return runCatching {
            val e = fwClass!!.getMethod("getPowerOnMode").invoke(m) ?: return null
            e.javaClass.getMethod("getValue").invoke(e) as Int
        }.onFailure { fwError = "getPowerOnMode: ${it.javaClass.simpleName}: ${it.message}" }.getOrNull()
    }

    fun fwSetPowerMode(ctx: Context, v: Int): Int? {
        val m = fwManager(ctx) ?: return null
        val e = fwEnumValue(v) ?: run { fwError = "enum field for $v missing"; return null }
        return runCatching {
            fwClass!!.getMethod("setPowerOnMode", fwEnum).invoke(m, e) as Int
        }.onFailure { fwError = "setPowerOnMode: ${it.javaClass.simpleName}: ${it.message}" }.getOrNull()
    }

    /**
     * PQ 19 = 1 through the vendor class (`setBacklightEnable(true)` = `setPQValue(19, 1)`, read
     * from the HY450's com.softwinner.tv.jar). Used wherever the raw codes moved ([movedCodes]). Null when unavailable.
     */
    fun fwLightOn(ctx: Context): Int? {
        val m = fwManager(ctx) ?: return null
        return runCatching {
            fwClass!!.getMethod("setBacklightEnable", Boolean::class.javaPrimitiveType).invoke(m, true) as Int
        }.onFailure { fwError = "setBacklightEnable: ${it.javaClass.simpleName}: ${it.message}" }.getOrNull()
    }

    /** Raw u-boot variable (e.g. BOOTMODE), for verification and for the last-resort write. */
    fun envGet(ctx: Context, key: String): String? {
        val m = fwManager(ctx) ?: return null
        return runCatching {
            fwClass!!.getMethod("getEnv", String::class.java).invoke(m, key) as String?
        }.getOrNull()
    }

    fun envSet(ctx: Context, key: String, value: String): Int? {
        val m = fwManager(ctx) ?: return null
        return runCatching {
            fwClass!!.getMethod("setEnv", String::class.java, String::class.java).invoke(m, key, value) as Int
        }.getOrNull()
    }

    /** Reads the AC power-on mode, preferring the firmware-independent path. */
    fun readPowerMode(ctx: Context): Int? =
        fwGetPowerMode(ctx) ?: runCatching { getPowerMode() }.getOrNull()

    /** Writes the AC power-on mode, preferring the firmware-independent path. */
    fun writePowerMode(ctx: Context, v: Int): Int {
        require(v in POWER_MODES) { "power mode must be 0..2" }
        fwSetPowerMode(ctx, v)?.let { return it }
        return setPowerMode(v)
    }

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

    /** (set, get) transaction codes per firmware; see the class comment. */
    private val RAW_PAIRS = listOf(135 to 136, 152 to 153)
    @Volatile private var rawPair: Pair<Int, Int>? = null

    /**
     * Picks the code pair this firmware answers to. The SDK level gives a first guess, but it is
     * only trusted once the getter returns a plausible mode: a wrong code does not throw, it just
     * reads whatever method it landed on, so the value is the real test.
     */
    private fun rawPair(): Pair<Int, Int> {
        rawPair?.let { return it }
        val guess = if (android.os.Build.VERSION.SDK_INT >= 34) RAW_PAIRS[1] else RAW_PAIRS[0]
        for (p in listOf(guess) + RAW_PAIRS) {
            val v = runCatching { transactInt(p.second) }.getOrNull()
            if (v != null && v in POWER_MODES) { rawPair = p; return p }
        }
        return guess
    }

    fun getPowerMode(): Int = transactInt(rawPair().second)
    fun setPowerMode(v: Int): Int {
        require(v in POWER_MODES) { "power mode must be 0..2" }
        return transactInt(rawPair().first, v)
    }

    // ---- Picture and mirror (cluster plan C5.1, proven by lane B from the app uid) ---------------
    // 97 setPq(id, v) / 98 getPq(id): 1 brightness, 2 contrast, 3 saturation, 4 hue, 5 sharpness
    // (0..100), 12 colour temperature (0..2). 99/100 picture mode by name. 127/128 panel value:
    // ONLY type 3 (mirror) is ever written; the other types can harm or blank the panel.

    val PICTURE_MODES = listOf("standard", "cinema", "vivid", "custom")
    val MIRRORS = listOf("front", "rear", "ceiling", "rear_ceiling")
    private const val PANEL_MIRROR = 3
    private val PQ_IDS = setOf(1, 2, 3, 4, 5, 12)

    fun getPq(id: Int): Int = if (dmPicture) dmGetPq(id) else transactInt(98, id)
    fun setPq(id: Int, v: Int): Int {
        require(id in PQ_IDS) { "pq id must be 1..5 or 12" }
        require(v in (if (id == 12) 0..2 else 0..100)) { "pq $id value out of range" }
        return if (dmPicture) dmSetPq(id, v) else transactInt(97, id, v)
    }

    // ---- HY450 picture through the vendor class --------------------------------------------------
    // The HY450's tvserver interface has extra methods, so the raw codes 97..100 above land on other
    // methods there: reads came back as 1 / no mode and writes did nothing (p1, 2026-11-08). The
    // vendor class `com.softwinner.tv.AwTvDisplayManager` (same jar as [FW_CLASS]) resolves its own
    // codes. Verified read-only on p1: getPictureModeName = standard, getBasicControl = 50 each,
    // getColorTemp = STANDARD, while the raw path read 1. Enums from the HY450's com.softwinner.tv.jar.
    private const val DM_CLASS = "com.softwinner.tv.AwTvDisplayManager"
    private const val DM_TYPES = "com.softwinner.tv.common.AwTvDisplayTypes\$"
    private val dmClass by lazy { runCatching { Class.forName(DM_CLASS) }.getOrNull() }
    private val dmPicture: Boolean get() = movedCodes && dmClass != null

    /**
     * This firmware's tvserver has the longer interface: every raw code from 97 on is another method (the light's 97 is
     * 102 there, the mirror's 127 sets the overscan). The HY450 family, and H713s of 2025 (p9, p10; their jars read
     * 2026-12-24): p10's lamp answered "ok" and stayed dark. The interface's own method list tells.
     */
    val movedCodes: Boolean by lazy {
        Sys.HY450 || runCatching {
            Class.forName("vendor.aw.homlet.tvsystem.tvserver.V1_0.ITvServer").methods.any { it.name == "SubDeviceSeamlessEnable" }
        }.getOrDefault(false)
    }
    private val dm: Any by lazy { dmClass!!.getMethod("getInstance").invoke(null) ?: error("AwTvDisplayManager.getInstance null") }
    private fun dmType(name: String): Class<*> = Class.forName(DM_TYPES + name)
    private fun dmConst(type: String, field: String): Any = dmType(type).getField(field).get(null)!!
    private val PQ_BASIC = mapOf(1 to "BRIGHTNESS", 2 to "CONTRAST", 3 to "SATURATION", 4 to "HUE", 5 to "SHARPNESS")
    /** Ours 0 cool, 1 neutral, 2 warm (the HY300's PQ 12) -> the vendor's colour temperature enum. */
    private val CT_FW = listOf("E_AW_COLOR_TEMP_COOL", "E_AW_COLOR_TEMP_STANDARD", "E_AW_COLOR_TEMP_WARM")

    private fun dmGetPq(id: Int): Int {
        if (id == 12) {
            val ct = dmClass!!.getMethod("getColorTemp").invoke(dm) as Enum<*>
            return CT_FW.indexOf(ct.name).takeIf { it >= 0 } ?: error("colour temperature ${ct.name}")
        }
        val t = dmType("EnumPQBasicType")
        val e = dmConst("EnumPQBasicType", "E_AW_PQ_BASIC_TYPE_" + (PQ_BASIC[id] ?: error("pq $id")))
        return dmClass!!.getMethod("getBasicControl", t).invoke(dm, e) as Int
    }

    private fun dmSetPq(id: Int, v: Int): Int {
        if (id == 12) {
            val t = dmType("EnumColorTempMode")
            return dmClass!!.getMethod("setColorTemp", t).invoke(dm, dmConst("EnumColorTempMode", CT_FW[v])) as Int
        }
        val t = dmType("EnumPQBasicType")
        val e = dmConst("EnumPQBasicType", "E_AW_PQ_BASIC_TYPE_" + (PQ_BASIC[id] ?: error("pq $id")))
        return dmClass!!.getMethod("setBasicControl", t, Int::class.javaPrimitiveType).invoke(dm, e, v) as Int
    }

    private fun dmGetPictureMode(): String {
        val m = dmClass!!.getMethod("getPictureModeName").invoke(dm) ?: error("no picture mode")
        return (m.javaClass.getMethod("getValue").invoke(m) as String).lowercase()
    }

    private fun dmSetPictureMode(name: String): Int {
        val t = dmType("EnumPictureMode")
        return dmClass!!.getMethod("setPictureModeByName", t).invoke(dm, dmConst("EnumPictureMode", "E_AW_PICTURE_MODE_" + name.uppercase())) as Int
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

    fun getPictureMode(): String =
        if (dmPicture) dmGetPictureMode() else transact(100, emptyList()) { call(it, "readString") as String }.lowercase()
    fun setPictureMode(name: String): Int {
        require(name in PICTURE_MODES) { "mode must be ${PICTURE_MODES.joinToString("|")}" }
        return if (dmPicture) dmSetPictureMode(name) else transact(99, listOf(name)) { call(it, "readInt32") as Int }
    }

    /**
     * The HY450 (owner 2026-11-09: p2 hangs upside down and had no way to turn the picture): the same
     * panel value (`E_AW_PANEL_CONFIG_MIRROR` = 3, values 0..3 as on the HY300), through the vendor
     * class; the raw codes 127/128 land on other methods there. `setKeystoreAndMirrorValue` in the
     * vendor jar is exactly `factorySetPanelValue(MIRROR, v)` + `setKeystoreValue(...)`.
     */
    private fun dmPanel(): Any = dmConst("EnumPanelConfigType", "E_AW_PANEL_CONFIG_MIRROR")
    private fun dmGetMirror(): Int = dmClass!!.getMethod("factoryGetPanelValue", dmType("EnumPanelConfigType")).invoke(dm, dmPanel()) as Int
    private fun dmSetMirror(v: Int): Int = dmClass!!.getMethod("factorySetPanelValue", dmType("EnumPanelConfigType"),
        Int::class.javaPrimitiveType).invoke(dm, dmPanel(), v) as Int

    fun getMirror(): Int = if (dmPicture) dmGetMirror() else transactInt(128, PANEL_MIRROR)

    /**
     * Mirror like the OEM Projection Mode screen: tvserver panel value plus
     * `persist.sys.panelvalue` (the OEM menu reads it back). Reboot persistence untested (C0.5).
     */
    fun setMirror(v: Int): Int {
        require(v in 0..3) { "mirror must be 0..3" }
        val rc = if (dmPicture) dmSetMirror(v) else transactInt(127, PANEL_MIRROR, v)
        Sys.setprop("persist.sys.panelvalue", v.toString())
        return rc
    }

    /**
     * Owner rule (2026-10-12): units boot on their own when power comes back. Applied at every agent
     * start, so a fresh install or an OEM reset is fixed without anyone touching the unit.
     * [wanted] comes from the agent prefs (default direct) so the settings registry can change it later.
     *
     * Tries the framework class first and falls back to the raw HIDL code; either way it reads the
     * value back, so a firmware that silently ignores the write is logged instead of assumed.
     */
    fun ensurePowerMode(ctx: Context, wanted: Int) {
        val name = POWER_MODES[wanted] ?: return
        runCatching {
            val now = readPowerMode(ctx)
            if (now == wanted) return
            val rc = writePowerMode(ctx, wanted)
            val after = readPowerMode(ctx)
            val via = if (fwGetPowerMode(ctx) != null) "framework" else "hidl"
            AgentLog.add("power-on mode ${POWER_MODES[now] ?: now} -> $name (rc=$rc, now ${POWER_MODES[after] ?: after}, via $via)")
            if (after != wanted) {
                // Last resort: the u-boot variable the mode is stored in. u-boot only honours it
                // when it carries a start flag, which is exactly what tvserver writes.
                val env = envSet(ctx, "BOOTMODE", name)
                AgentLog.add("power-on mode: $name not taken (BOOTMODE=${envGet(ctx, "BOOTMODE")}, setEnv rc=$env, fw=${fwError ?: "ok"})")
            }
        }.onFailure { AgentLog.add("power-on mode: tvserver unavailable (${it.javaClass.simpleName}: ${it.message}, fw=${fwError ?: "ok"})") }
    }
}
