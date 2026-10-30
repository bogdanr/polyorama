package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs
import io.github.bogdanr.polyorama.core.cluster.Entry
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.SettingDef
import io.github.bogdanr.polyorama.core.cluster.SettingScope
import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import io.github.bogdanr.polyorama.core.cluster.ToolDef
import java.util.TimeZone

/**
 * Every setting of this wall, by the registry (cluster plan v1 C3.2, C4.1, C5):
 *
 *  - cluster keys live in the replicated document; a change from any wall (or this one) comes
 *    through [applyCluster], the one path that applies them (launcher prefs, clock, NTP, alarm);
 *  - inherit keys (alarm thresholds) use the cluster value unless this wall has an override
 *    (agent prefs `ovr.<key>`);
 *  - unit keys are read from and written to this unit only (launcher prefs, tvserver
 *    picture/mirror/power-on, the auto keystone switch). Other walls reach them through the
 *    proxy (`/api/u/<unit>/api/settings`).
 *
 * Time zone (C0.1): the agent's own clock (launcher, dates) follows at once; the system default
 * (`persist.sys.timezone`) is written too, but running processes only see it after their next
 * start (TIMEZONE_CHANGED is a protected broadcast).
 */
class UnitSettings(private val svc: AgentService) {
    private val prefs get() = svc.cluster.prefs
    private val agent get() = svc.getSharedPreferences("agent", Context.MODE_PRIVATE)

    fun start() {
        // Local launcher edits (remote, settings screen, launcher actions) of shared keys -> the document.
        prefs.sink = { k, v -> SettingsRegistry.byKey(k)?.normalize(v)?.let { svc.store.put(Keys.set(k), it, "setting $k") } }
        svc.store.onChange(::onDoc)
        // Whatever the document says now (after a migration, an adopt or an offline edit elsewhere).
        applyCluster(SettingsRegistry.all.filter { it.scope != SettingScope.UNIT }.map { it.key }, initial = true)
    }

    private fun onDoc(changed: List<Entry>) {
        val keys = changed.filter { it.key.startsWith(Keys.SET) }.map { it.key.removePrefix(Keys.SET) }
        if (keys.isNotEmpty()) applyCluster(keys, initial = false)
    }

    /** Applies the effective value of each cluster/inherit key in [keys] to this unit. */
    private fun applyCluster(keys: List<String>, initial: Boolean) {
        var launcher = false
        var alarm = false
        var net = false
        for (k in keys) {
            val v = effective(k) ?: continue
            when (k) {
                "display", "menu_bar", "idle", "lang", "idle_min" -> { prefs.applyShared(k, v); launcher = true }
                "tz" -> { prefs.applyShared(k, v); applyTz(v, initial); launcher = true }
                // A lit Sun/Moon lamp redraws with the new look (HomeActivity reads them on render).
                "lamp_sun_style", "lamp_moon_phase" -> launcher = true
                "ntp_host" -> {
                    val cur = agent.getString("ntp_host", null).orEmpty()
                    if (cur != v) agent.edit().apply { if (v.isEmpty()) remove("ntp_host") else putString("ntp_host", v) }.apply()
                }
                "alarm_warn_c", "alarm_crit_c" -> alarm = true
                "standby_idle_min" -> applyIdleStandby(initial)
                "net_diag", "wifi_keepalive" -> net = true
            }
        }
        if (alarm) applyAlarm()
        if (net) svc.netOrNull?.settingsChanged()
        if (launcher) {
            svc.cluster.reconfigure()
            if (!initial) svc.publishLauncher()
        }
        if (!initial) Events.publish("settings", Json.write(Json.obj("keys" to keys, "scope" to "cluster")))
    }

    private fun applyTz(id: String, initial: Boolean) {
        val tz = TimeZone.getTimeZone(id)
        if (TimeZone.getDefault().id != id) TimeZone.setDefault(tz)
        if (Sys.getprop("persist.sys.timezone") != id) {
            val ok = Sys.setprop("persist.sys.timezone", id)
            AgentLog.add("time zone -> $id (system default ${if (ok) "written, used by processes started from now" else "NOT written"})")
        } else if (!initial) AgentLog.add("time zone -> $id")
    }

    private fun applyAlarm() {
        val w = effective("alarm_warn_c")?.toIntOrNull() ?: 80
        val c = effective("alarm_crit_c")?.toIntOrNull() ?: 85
        if (!svc.telemetry.setThresholds(w, c)) AgentLog.add("alarm: ignored thresholds warn $w crit $c")
    }

    /**
     * Android's own idle sleep is off (`screen_off_timeout` = never, lamp plan 2026-10-18): the
     * agent's [Lamp] turns the lamp off after `standby_idle_min` with Android still awake, so any key,
     * a Kinect or HA turns it back on. A deep sleep behind its back would need the Power key.
     * Applied at every start too. Needs WRITE_SETTINGS (`appops set <pkg> WRITE_SETTINGS allow`,
     * done by hy300-install).
     */
    private fun applyIdleStandby(initial: Boolean) {
        val ms = Int.MAX_VALUE
        val cr = svc.contentResolver
        val cur = Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, -1)
        if (cur == ms) { svc.idleProblem = null; return }
        val ok = try {
            Settings.System.canWrite(svc) && Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, ms)
        } catch (e: SecurityException) {
            false
        }
        svc.idleProblem = if (ok) null else
            "Android idle sleep not turned off (no WRITE_SETTINGS): adb shell appops set ${svc.packageName} WRITE_SETTINGS allow"
        val how = if (ok) "never" else "NOT written"
        AgentLog.add("screen_off_timeout $cur -> $how (the lamp's auto-off replaces it)" + if (initial) " (at start)" else "")
    }

    // ---- Values ---------------------------------------------------------------------------------

    private fun ovr(k: String): String? = agent.getString("ovr.$k", null)

    /** This wall overrides the cluster value of the inherit setting [key]. */
    fun overridden(key: String): Boolean = ovr(key) != null

    /** Effective value of [key] on this unit (null = the hardware can't tell). */
    fun effective(key: String): String? {
        val d = SettingsRegistry.byKey(key) ?: return null
        return when (d.scope) {
            SettingScope.CLUSTER -> svc.store.effectiveCluster(key)
            SettingScope.INHERIT -> ovr(key) ?: svc.store.effectiveCluster(key)
            SettingScope.UNIT -> unitValue(key)
        }
    }

    private fun unitValue(key: String): String? = when (key) {
        "name" -> prefs.name
        "wall" -> prefs.wall.toString()
        "power_on" -> TvSystem.readPowerMode(svc)?.let { TvSystem.POWER_MODES[it] }
            ?: TvSystem.POWER_MODES[agent.getInt("power_on_mode", 1)]
        "pic_mode" -> runCatching { TvSystem.getPictureMode() }.getOrNull()?.takeIf { it in TvSystem.PICTURE_MODES }
        "mirror" -> runCatching { TvSystem.MIRRORS.getOrNull(TvSystem.getMirror()) }.getOrNull()
        "auto_keystone" -> when (Sys.getprop(autoKeystoneProp())) { "1" -> "true"; "0" -> "false"; else -> null }
        "autofocus" -> if (!Sys.HY450) null else when (Sys.getprop(Hy450.AUTOFOCUS)) { "1" -> "true"; "0" -> "false"; else -> null }
        "room_detect" -> svc.room.detect.toString()
        "net_diag_corner" -> agent.getString("net_diag_corner", null) ?: "tr"
        in KinectBridge.KEYS -> svc.kinect.value(key)
        else -> SettingsRegistry.PICTURE_PQ[key]?.let { id -> runCatching { TvSystem.getPq(id).toString() }.getOrNull() }
    }

    /** Where the value comes from: cluster, override (this wall), unit, default. */
    private fun source(d: SettingDef): String = when (d.scope) {
        SettingScope.UNIT -> "unit"
        SettingScope.INHERIT -> if (ovr(d.key) != null) "override" else if (svc.store.doc.get(Keys.set(d.key)) != null) "cluster" else "default"
        SettingScope.CLUSTER -> if (svc.store.doc.get(Keys.set(d.key)) != null) "cluster" else "default"
    }

    /** The auto keystone switch: the tilt sensor's on the HY300, the camera's on the HY450 ([Hy450]). */
    private fun autoKeystoneProp() = if (Sys.HY450) Hy450.AUTO_KEYSTONE else "persist.sys.tpryauto"
    private fun setAutoKeystone(on: Boolean) =
        if (Sys.HY450) Hy450.setBoth(Hy450.AUTO_KEYSTONE, on) else Sys.setprop(autoKeystoneProp(), if (on) "1" else "0")

    /** Keystone as the unit has it now (C0.4). Corners in thousandths of the panel ([scale]). */
    fun keystone(): Json.Obj {
        fun p(n: String) = Sys.getprop(n).toIntOrNull()
        // The HY450 stores pixels of its panel: turn them into the HY300's thousandths.
        val (w, h) = if (Sys.HY450) Hy450.panel() else 1000 to 1000
        val corners = listOf("lt", "rt", "rb", "lb").associateWith { c ->
            listOf(p("persist.display.keystone_${c}x")?.let { it * 1000 / w }, p("persist.display.keystone_${c}y")?.let { it * 1000 / h })
        }
        return Json.obj(
            "model" to if (Sys.HY450) "hy450" else "hy300",
            "auto" to (Sys.getprop(autoKeystoneProp()) == "1"),
            "angle" to p("persist.sys.keystoneAngle"),
            "corners" to Json.obj(corners.map { (k, v) -> k to v }),
            "scale" to 0.001,
            "on" to (if (Sys.HY450) Hy450.keystoneOn() else corners.values.flatten().any { (it ?: 0) != 0 }),
        )
    }

    /** `GET /api/projector`: what the calibrate screens show live (tilt sensor, keystone, focus). */
    fun projector(): Json.Obj = Json.obj(
        "model" to if (Sys.HY450) "hy450" else "hy300",
        "imu" to svc.room.sensorJson(),
        "keystone" to keystone(),
        "focus" to (if (!Sys.HY450) null else Json.obj(
            "position" to Hy450.focusPosition(),
            "autofocus" to (Sys.getprop(Hy450.AUTOFOCUS) == "1"),
            "repeat_ms" to Hy450.FOCUS_REPEAT_MS,
        )),
    )

    /** `GET /api/settings`: schema + effective value + source of every setting (adult ones only while unlocked). */
    fun json(): Json.Obj = Json.obj(
        "unit_id" to svc.store.unitId,
        "cluster_id" to svc.store.identity.clusterId,
        "settings" to SettingsRegistry.all.filter { it.group != SettingsRegistry.ADULT_GROUP || adultOpen() }.map { d ->
            Json.obj(
                "key" to d.key, "scope" to d.scope.name.lowercase(), "type" to d.type.name.lowercase(),
                "group" to d.group, "default" to d.default, "options" to d.options.ifEmpty { null },
                "min" to (if (d.type == SettingDef.Type.INT || d.type == SettingDef.Type.TEXT) d.min else null),
                "max" to (if (d.type == SettingDef.Type.INT || d.type == SettingDef.Type.TEXT) d.max else null),
                "note" to d.note,
                "value" to effective(d.key),
                "cluster_value" to (if (d.scope == SettingScope.INHERIT) svc.store.effectiveCluster(d.key) else null),
                "source" to source(d),
                "category" to d.category, "section" to d.section, "order" to d.order,
                "kind" to "setting",
            )
        },
        // The information architecture (settings-ia plan v1): categories → sections → rows, with
        // action rows (identify, calibrate, logs, …) in place. The phone, the web UI and the wall's
        // own Settings all render this one payload, so the three screens cannot drift apart.
        "tree" to tree(),
        "keystone" to keystone(),
    )

    private fun tree(): List<Json.Obj> = SettingsRegistry.layout().map { c ->
        Json.obj(
            "id" to c.id,
            "label" to SettingsRegistry.Category.label[c.id],
            // The Adult section doesn't exist while 18+ is locked (adult lock plan v3).
            "sections" to c.sections.filter { s -> adultOpen() || s.rows.none { (it as? SettingDef)?.group == SettingsRegistry.ADULT_GROUP } }.map { s ->
                Json.obj(
                    "id" to s.id,
                    "label" to SettingsRegistry.Section.label[s.id],
                    "rows" to s.rows.map { row ->
                        when (row) {
                            is SettingDef -> settingRow(row)
                            is ToolDef -> Json.obj(
                                "kind" to "tool", "id" to row.id, "title" to row.title,
                                "action" to row.action, "unit" to row.unit, "order" to row.order,
                            )
                            else -> error("unexpected settings row $row")
                        }
                    },
                )
            },
        )
    }

    private fun settingRow(d: SettingDef): Json.Obj = Json.obj(
        "kind" to "setting", "id" to d.key, "key" to d.key,
        "title" to title(d.key),
        "scope" to d.scope.name.lowercase(), "type" to d.type.name.lowercase(),
        "default" to d.default, "options" to d.options.ifEmpty { null },
        "min" to (if (d.type == SettingDef.Type.INT || d.type == SettingDef.Type.TEXT) d.min else null),
        "max" to (if (d.type == SettingDef.Type.INT || d.type == SettingDef.Type.TEXT) d.max else null),
        "note" to d.note, "order" to d.order,
        // The words, not the keys: the phone has no copy of strings.xml. `note` stays the key
        // for the web UI's own i18n table.
        "note_text" to d.note?.let(::string),
        "option_labels" to d.options.takeIf { it.isNotEmpty() }?.let { o -> Json.obj(o.map { it to optionLabel(d.key, it) }) },
        "value" to effective(d.key),
        "cluster_value" to (if (d.scope == SettingScope.INHERIT) svc.store.effectiveCluster(d.key) else null),
        "source" to source(d),
    )

    // ---- Words ----------------------------------------------------------------------------------

    private fun string(name: String): String? =
        svc.resources.getIdentifier(name, "string", svc.packageName).takeIf { it != 0 }?.let { svc.getString(it) }

    /** The registry's short title, else the wall's `cs_<key>` string, else the key in words. */
    private fun title(key: String): String =
        SettingsRegistry.title[key] ?: string("cs_$key") ?: key.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /**
     * An option in words, from the strings the wall's own screens use: `cs_opt_<key>_<value>`, then
     * `<key>_<value>`, then the generic `opt_<value>`, else the value with spaces.
     */
    private fun optionLabel(key: String, v: String): String =
        string("cs_opt_${key}_$v") ?: string("${key}_$v") ?: string("opt_$v")
            ?: v.replace('_', ' ').replaceFirstChar { it.uppercase() }

    // ---- Changes --------------------------------------------------------------------------------

    private fun adultOpen(): Boolean = svc.adultOrNull?.unlocked == true

    class Outcome(val error: String?, val conflict: Boolean = false, val changed: List<String> = emptyList(), val gone: Boolean = false)

    /**
     * `POST /api/settings`: `<key>=<value>` for any key (cluster keys go to the document, unit keys
     * apply here), `override.<key>=<value>` / `override.<key>=` (empty: back to the cluster value)
     * for inherit keys. All arguments are validated before anything changes.
     */
    fun set(args: Map<String, String>, who: String): Outcome {
        val cluster = LinkedHashMap<String, String>()
        val unit = LinkedHashMap<String, String>()
        val overrides = LinkedHashMap<String, String?>()
        val retired = mutableListOf<String>()
        for ((raw, v) in args) {
            if (raw.startsWith("_") || raw in IGNORED) continue
            if (raw.removePrefix("override.") in SettingsRegistry.RETIRED) { retired += raw; continue }
            val isOvr = raw.startsWith("override.")
            val k = raw.removePrefix("override.")
            if (k == "guard") return Outcome(ApiServer.GUARD_GONE, gone = true)
            val d = SettingsRegistry.byKey(k) ?: return Outcome("unknown setting '$k'")
            // Adult plan v2, 1.6: the section's settings don't exist while it is locked.
            if (d.group == SettingsRegistry.ADULT_GROUP && !adultOpen()) return Outcome(io.github.bogdanr.polyorama.core.adult.AdultGate.LOCKED)
            if (isOvr) {
                if (d.scope != SettingScope.INHERIT) return Outcome("$k has no per-wall override")
                overrides[k] = if (v.isEmpty()) null else d.normalize(v) ?: return Outcome(d.error())
                continue
            }
            val n = d.normalize(v) ?: return Outcome(d.error())
            if (d.scope == SettingScope.UNIT) unit[k] = n else cluster[k] = n
        }
        if (retired.isNotEmpty()) AgentLog.add("settings by $who: ignored retired ${retired.joinToString(",")}")
        if (cluster.isEmpty() && unit.isEmpty() && overrides.isEmpty()) {
            return if (retired.isNotEmpty()) Outcome(null) else Outcome("nothing to change; see GET /api/settings")
        }
        // Cross-field rules on the values as they will be.
        val after = HashMap<String, String?>()
        for (k in SettingsRegistry.CHECKED) {
            after[k] = when {
                overrides.containsKey(k) -> overrides[k] ?: cluster[k] ?: svc.store.effectiveCluster(k)
                ovr(k) != null -> ovr(k)
                else -> cluster[k] ?: svc.store.effectiveCluster(k)
            }
        }
        SettingsRegistry.check(after)?.let { return Outcome(it) }

        val changed = mutableListOf<String>()
        for ((k, v) in unit) {
            val why = applyUnit(k, v)
            if (why != null) return Outcome("$k: $why", changed = changed)
            changed += k
        }
        if (overrides.isNotEmpty()) {
            agent.edit().apply { for ((k, v) in overrides) if (v == null) remove("ovr.$k") else putString("ovr.$k", v) }.apply()
            changed += overrides.keys.map { "override.$it" }
            applyAlarm()
            svc.netOrNull?.settingsChanged()
        }
        if (cluster.isNotEmpty()) {
            svc.store.put(cluster.mapKeys { Keys.set(it.key) }, "settings by $who")
            changed += cluster.keys
        }
        AgentLog.add("settings by $who: ${changed.joinToString(",")}")
        if (unit.isNotEmpty() || overrides.isNotEmpty()) {
            Events.publish("settings", Json.write(Json.obj("keys" to (unit.keys + overrides.keys.map { "override.$it" }).toList(), "scope" to "unit")))
        }
        return Outcome(null, changed = changed)
    }

    /** One unit key; null = done, else why not. */
    private fun applyUnit(k: String, v: String): String? {
        return try {
            when (k) {
                "name" -> { prefs.name = v; afterIdentity() }
                "wall" -> { prefs.wall = v.toInt(); afterIdentity() }
                "power_on" -> {
                    val mode = TvSystem.POWER_MODES.entries.first { it.value == v }.key
                    agent.edit().putInt("power_on_mode", mode).apply()
                    TvSystem.ensurePowerMode(svc, mode)
                    if (TvSystem.readPowerMode(svc) != mode) return "tvserver did not take it"
                }
                "pic_mode" -> TvSystem.setPictureMode(v)
                "mirror" -> {
                    TvSystem.setMirror(TvSystem.MIRRORS.indexOf(v))
                    svc.room.pinMirror() // chosen by the user: the tilt sensor leaves it alone (room plan v7)
                    // The OEM screen does this too: with auto keystone on, the corners follow the new orientation.
                    if (Sys.getprop("persist.sys.tpryauto") == "1") Sys.exec("am", "broadcast", "-a", "android.intent.projective_mode")
                }
                "auto_keystone" -> if (!setAutoKeystone(v == "true")) return "setprop refused"
                "autofocus" -> {
                    if (!Sys.HY450) return "no autofocus on this projector"
                    if (!Hy450.setBoth(Hy450.AUTOFOCUS, v == "true")) return "setprop refused"
                }
                "room_detect" -> svc.room.detect = v == "true"
                "net_diag_corner" -> { agent.edit().putString("net_diag_corner", v).apply(); svc.netOrNull?.settingsChanged() }
                in KinectBridge.KEYS -> svc.kinect.apply(k, v)?.let { return it }
                else -> {
                    val id = SettingsRegistry.PICTURE_PQ[k] ?: return "not settable here"
                    // The OEM menu only changes these values in mode "custom": do the same.
                    if (TvSystem.getPictureMode() != "custom") TvSystem.setPictureMode("custom")
                    TvSystem.setPq(id, v.toInt())
                }
            }
            null
        } catch (e: Exception) {
            "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /**
     * "Correct now" on the Keystone card: the broadcast the OEM screen sends after a change of
     * orientation, so the OEM service re-reads the tilt sensor and redraws the corners. Only with
     * auto keystone on (as the OEM does). It never writes the sensor's zero point
     * (`sensor_offset`, README "Firmware facts and safety"). Null = sent, else why not.
     */
    fun correctKeystone(who: String): String? {
        if (Sys.HY450) return "this projector corrects with its camera after a move"
        if (Sys.getprop("persist.sys.tpryauto") != "1") return "auto keystone is off: turn it on first"
        // system_server registers this receiver at runtime, so an app broadcast reaches it
        // (`am broadcast` from the app's uid is refused: it asks for INTERACT_ACROSS_USERS).
        try {
            svc.sendBroadcast(Intent("android.intent.projective_mode").addFlags(Intent.FLAG_RECEIVER_FOREGROUND))
        } catch (e: Exception) {
            return "broadcast failed: $e"
        }
        AgentLog.add("keystone: corrected now by $who")
        Events.publish("settings", Json.write(Json.obj("keys" to listOf("keystone"), "scope" to "unit")))
        return null
    }

    /**
     * "Keystone off" (calibrating by hand, plan `hy450-keystone-off-v1`): auto keystone off, so a
     * move no longer re-corrects the picture, and the corners flat. Null = done, else why not.
     */
    fun keystoneOff(who: String): String? {
        if (!setAutoKeystone(false)) return "setprop refused"
        if (Sys.HY450) Hy450.flatten(svc)?.let { return it } else flattenHy300()?.let { return it }
        AgentLog.add("keystone: off by $who")
        Events.publish("settings", Json.write(Json.obj("keys" to listOf("keystone", "auto_keystone"), "scope" to "unit")))
        return null
    }

    /**
     * HY300 flat corners. Only system apps may set them live (SurfaceFlinger transaction 1050), but
     * SurfaceFlinger loads `persist.display.keystone_*` when it starts: write flat values (and the
     * OEM copies, so its menu and auto keystone start from flat) and restart it, ~20 s black
     * (p3, 2026-10-30). Works because SELinux is permissive on this firmware.
     */
    private fun flattenHy300(): String? {
        val corners = listOf("ltx", "lty", "rtx", "rty", "lbx", "lby", "rbx", "rby")
        if (corners.all { (Sys.getprop("persist.display.keystone_$it").toIntOrNull() ?: 0) == 0 }) return null
        for (c in corners) if (!Sys.setprop("persist.display.keystone_$c", "0")) return "setprop refused"
        for (pre in listOf("persist.sys.keystone.", "persist.hisi.keystone."))
            mapOf("lt" to "0,720", "rt" to "1280,720", "lb" to "0,0", "rb" to "1280,0").forEach { (c, v) -> Sys.setprop(pre + c, v) }
        for (c in corners) Sys.setprop("persist.htc.keystone.$c", "0")
        AgentLog.add("keystone: flat corners, restarting surfaceflinger")
        return if (Sys.exec("setprop", "ctl.restart", "surfaceflinger").ok) null else "display restart refused"
    }

    /** One manual focus step (HY450): `up`, `held` = the press-and-hold repeat. */
    fun focus(up: Boolean, held: Boolean): String? = Hy450.focus(up, held)

    /** Name or wall changed: member entry, zeroconf and the launcher follow. */
    private fun afterIdentity() {
        svc.cluster.reconfigure()
        svc.publishLauncher()
        svc.readvertise()
        svc.store.touchSelf()
    }

    companion object {
        /** Transport, and `confirm_guard` from callers older than standby plan v3 (no guard setting now). */
        private val IGNORED = setOf("token", "confirm_guard")

        /** Old `/api/launcher` arguments -> registry keys (the facade). `remote`/`ambient` are retired. */
        val LAUNCHER_KEYS = listOf("wall", "name", "display", "menu_bar", "idle", "idle_min", "tz", "lang")
    }
}
