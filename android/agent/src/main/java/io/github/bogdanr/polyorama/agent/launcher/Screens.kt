package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.Sys
import java.util.Locale

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = align
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

/**
 * Launcher settings (launcher plan L6), driven by the remote: Up/Down picks a row, Left/Right
 * (or OK) changes it, Back saves and closes. Black, one accent: the selected row.
 *
 * Opened on the active wall only, so these keys are this unit's: the cluster doesn't see them.
 * Remote mode, ambient level and the legacy peers list were retired (settings cleanup v1).
 * Changing the language recreates the screen in it at once (the menu follows when it is back).
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: LauncherPrefs
    private lateinit var view: ListView

    /** [shown]: false = this projector can't do it (no Kinect, no camera: camera-aware plan CH1), the row isn't listed. */
    private class Row(val cat: String, val label: String, val value: () -> String, val hint: String, val shown: () -> Boolean = { true }, val step: (Int) -> Unit)

    private fun cams(): Set<String> = AgentService.instance?.let { s -> runCatching { s.store.myCams() }.getOrNull() } ?: emptySet()
    private fun hasKinect() = io.github.bogdanr.polyorama.core.cluster.Cams.KINECT in cams()

    /** Auto align / Auto focus from the wall (CH4): the menu closes so the pattern shows, the result is said in a toast. */
    private fun cameraRun(what: String, run: (AgentService) -> String?) {
        val svc = AgentService.instance ?: return
        val app = applicationContext
        finish()
        kotlin.concurrent.thread(name = "menu-$what", isDaemon = true) {
            val why = runCatching { run(svc) }.getOrElse { it.message ?: it.javaClass.simpleName }
            if (why != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(app, why, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Which category is open: null shows the five categories (settings IA v1). */
    private var cat: String? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    private val rows by lazy {
        val p = prefs
        listOf(
            // Menu plan v8: where the mood bar sits, the same on every wall (a cluster setting).
            Row(ROOM, getString(R.string.set_menu_bar), { getString(when (p.menuBar) {
                io.github.bogdanr.polyorama.core.remote.Bar.BOTTOM -> R.string.menu_bar_bottom
                io.github.bogdanr.polyorama.core.remote.Bar.TOP -> R.string.menu_bar_top
                io.github.bogdanr.polyorama.core.remote.Bar.LEFT -> R.string.menu_bar_left
                io.github.bogdanr.polyorama.core.remote.Bar.RIGHT -> R.string.menu_bar_right
            }) }, getString(R.string.set_menu_bar_hint)) { p.menuBar = cycle(p.menuBar, it) },
            Row(ROOM, getString(R.string.set_display), { getString(when (p.display) {
                LauncherPrefs.Display.SPOTLIGHT -> R.string.display_spotlight
                LauncherPrefs.Display.PANORAMA -> R.string.display_panorama
            }) }, getString(R.string.set_display_hint)) {
                p.display = cycle(p.display, it)
            },
            // The projector's number is its name tag and colour (room plan v7); where it points is Room.
            // Go through RoomService.setWall so a number stays unique in the room (it swaps with
            // whoever holds the one we land on), exactly like the web and Home Assistant.
            Row(PROJECTORS, getString(R.string.set_wall), { "${p.wall + 1}" },
                getString(R.string.set_wall_hint)) {
                    val svc = AgentService.instance
                    if (svc != null) {
                        val next = Math.floorMod(p.wall + it, io.github.bogdanr.polyorama.core.cluster.Walls.MAX + 1)
                        svc.roomOrNull?.setWall(svc.store.unitId, next)
                    }
                },
            Row(ROOM, getString(R.string.room_title), { getString(R.string.set_light_value, getString(R.string.room_title)) },
                getString(R.string.room_hint)) { d -> if (d > 0) startActivity(Intent(this, RoomActivity::class.java)) },
            // 3D glasses (plan 3d-glasses v1): both calibrations in one place, each on every wall.
            Row(ROOM, getString(R.string.set_glasses_red_blue), { getString(R.string.set_do) },
                getString(R.string.set_glasses_red_blue_hint)) { d -> if (d > 0) calibrate(io.github.bogdanr.polyorama.core.stereo.Glasses.SCENE_RED_BLUE) },
            Row(ROOM, getString(R.string.set_glasses_chroma), { getString(R.string.set_do) },
                getString(R.string.set_glasses_chroma_hint)) { d -> if (d > 0) calibrate(io.github.bogdanr.polyorama.core.stereo.Glasses.SCENE_CHROMA) },
            // The camera's two runs (CH4, owner 2026-12-10: "phone and wall"): only where they can run.
            Row(PROJECTORS, getString(R.string.pj_auto_align), { getString(R.string.set_do) }, getString(R.string.set_auto_align_hint),
                { AgentService.instance?.let { io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.unavailable(it) == null } == true }) { d ->
                if (d > 0) cameraRun("align") { s -> io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.run(s, true, "wall").let { r ->
                    Regex("\"error\":\"([^\"]+)\"").find(io.github.bogdanr.polyorama.agent.Json.write(r))?.groupValues?.get(1) } }
            },
            Row(PROJECTORS, getString(R.string.set_auto_focus), { getString(R.string.set_do) }, getString(R.string.set_auto_focus_hint),
                { io.github.bogdanr.polyorama.agent.camkey.FocusRun.unavailable() == null }) { d ->
                if (d > 0) cameraRun("focus") { s -> io.github.bogdanr.polyorama.agent.camkey.FocusRun.start(s, "wall") }
            },
            // After a move: the camera focuses and squares by itself (CH7), a switch; only where it can run.
            Row(PROJECTORS, getString(R.string.set_cam_after_move), {
                getString(if (AgentService.instance?.let { io.github.bogdanr.polyorama.agent.camkey.AfterMove.on(it) } == true) R.string.opt_on else R.string.opt_off)
            }, getString(R.string.note_cam_after_move), { io.github.bogdanr.polyorama.agent.camkey.FocusRun.unavailable() == null }) {
                val s = AgentService.instance ?: return@Row
                s.settings.set(mapOf(io.github.bogdanr.polyorama.agent.camkey.AfterMove.KEY to (!io.github.bogdanr.polyorama.agent.camkey.AfterMove.on(s)).toString()), "wall")
            },
            // Apps (apps plan v2, Phase C): one row opens the picker, where ◀▶ moves between slots.
            Row(PROJECTORS, getString(R.string.set_apps), { getString(R.string.set_apps_value, p.row.size, Tiles.APPS_MAX) },
                getString(R.string.set_apps_hint)) { d -> if (d > 0) startActivity(Intent(this, AppPickerActivity::class.java)) },
            // Connections (owner 2026-12-03): the home's Bluetooth devices are one list, here as on the
            // phone and the web; the row counts them all, whichever projector they are on.
            Row(CONNECTION, getString(R.string.bt_title), {
                val (all, up) = io.github.bogdanr.polyorama.core.connections.Connections.count(AgentService.instance?.connections?.devices() ?: emptyList())
                if (all == 0) getString(R.string.conn_wall_none) else getString(R.string.conn_wall_devices, all, up)
            }, getString(R.string.conn_wall_bt_hint)) { d -> if (d > 0) startActivity(Intent(this, BluetoothActivity::class.java)) },
            // The on-wall Light menu (plan light-fixtures v3): the lamp without Home Assistant.
            Row(ROOM, getString(R.string.set_light), { getString(R.string.set_light_value, getString(R.string.light_title)) },
                getString(R.string.set_light_hint)) { d -> if (d > 0) startActivity(Intent(this, LightActivity::class.java)) },
            // Kinect lab (plan kinect-lab v1, phase 4): this unit's depth view, tilt with the remote.
            Row(CAMERAS, getString(R.string.kinect_title), { getString(when (AgentService.instance?.let { s -> runCatching { s.kinect.status }.getOrNull() }) {
                null, "none", "no_probe" -> R.string.kinect_row_none
                "blocked" -> R.string.kinect_row_blocked
                else -> R.string.kinect_row_ok
            }) }, getString(R.string.set_kinect_hint), ::hasKinect) { d -> if (d > 0) startActivity(Intent(this, KinectActivity::class.java)) },
            // Kinect -> projector alignment (automatic, projected stripes): OK starts it on the wall.
            Row(CAMERAS, getString(R.string.set_kinect_calib), { val fx = AgentService.instance?.kinectFx; getString(when {
                fx?.cal == null -> R.string.kinect_calib_row_none
                fx.stale -> R.string.kinect_calib_row_stale
                else -> R.string.kinect_calib_row_ok
            }) },
                getString(R.string.set_kinect_calib_hint), ::hasKinect) { d ->
                if (d > 0) {
                    val err = AgentService.instance?.kinectFx?.startCalibration()
                    if (err == null) finish()
                    else android.widget.Toast.makeText(this, err, android.widget.Toast.LENGTH_LONG).show()
                }
            },
            Row(ROOM, getString(R.string.set_idle), { getString(when (p.idle) {
                LauncherPrefs.Idle.AMBIENT -> R.string.idle_ambient
                LauncherPrefs.Idle.CLOCK -> R.string.idle_clock
                LauncherPrefs.Idle.BLACK -> R.string.idle_black
            }) }, getString(R.string.set_idle_hint)) { p.idle = cycle(p.idle, it) },
            Row(ROOM, getString(R.string.set_idle_min), { if (p.idleMin == 0) getString(R.string.idle_never) else getString(R.string.idle_minutes, p.idleMin) },
                getString(R.string.set_idle_min_hint)) {
                val s = LauncherPrefs.IDLE_STEPS
                val i = s.indexOfFirst { v -> v >= p.idleMin }.coerceAtLeast(0)
                p.idleMin = s[Math.floorMod(i + it, s.size)]
            },
            Row(ROOM, getString(R.string.set_lang), { L10n.name(this, p.lang) }, getString(R.string.set_lang_hint)) {
                p.lang = cycle(p.lang, it)
                recreate() // labels are read once per instance: rebuild them in the new language
            },
        ) + serviceRows() + netRows() + listOf(
            // The old "Projector" page (menu plan v8: System holds what is rarely used). OK runs
            // the action on the launcher, which comes back in front for it.
            action(PROJECTORS, R.string.card_standby_wall, R.string.card_standby_wall_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_STANDBY_WALL),
            action(ROOM, R.string.card_standby_all, R.string.card_standby_all_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_STANDBY_ALL),
            action(ROOM, R.string.card_wake_all, R.string.card_wake_all_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_WAKE_ALL),
            action(PROJECTORS, R.string.card_identify, R.string.card_identify_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_IDENTIFY),
            action(PROJECTORS, R.string.card_colour_test, R.string.card_colour_test_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_COLOUR_TEST),
            action(PROJECTORS, R.string.card_geometry, R.string.card_geometry_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_GEOMETRY),
            action(CONNECTION, R.string.card_status, R.string.card_status_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_STATUS),
            // The web page by its address and a code to scan (home menu plan HM7).
            Row(SYSTEM, getString(R.string.web_page_row), { getString(R.string.set_do) }, getString(R.string.web_page_row_hint)) { d ->
                if (d > 0) startActivity(Intent(this, WebPageActivity::class.java))
            },
            // The time zone is the home's (System, as on the phone and the web); a wall shows it.
            Row(SYSTEM, getString(R.string.cs_tz), { AgentService.instance?.settings?.effective("tz").orEmpty() }, getString(R.string.conn_wall_tz_hint)) { },
            // SMC-PAD plan PD8: System > Help. Lessons opens the list (a lesson started there closes Settings too, so
            // it plays where it belongs); Tips is this wall's lesson offers and tips (the Exhibit room switch is on the web).
            Row(SYSTEM, getString(R.string.help_lessons), { getString(R.string.set_do) }, getString(R.string.help_lessons_hint)) { d ->
                if (d > 0) startActivityForResult(Intent(this, LessonsActivity::class.java), LESSONS)
            },
            Row(SYSTEM, getString(R.string.cs_tips), {
                getString(if (AgentService.instance?.settings?.effective("tips") == "false") R.string.light_off else R.string.light_on)
            }, getString(R.string.note_tips)) { _ ->
                val svc = AgentService.instance
                if (svc != null) {
                    val next = if (svc.settings.effective("tips") == "false") "true" else "false"
                    svc.settings.set(mapOf("tips" to next), "remote").error?.let { io.github.bogdanr.polyorama.agent.AgentLog.add("settings by remote: $it") }
                }
            },
            // The one place on the wall where usage statistics are turned off (what is sent: the web page).
            Row(SYSTEM, getString(R.string.cs_usage_stats), {
                getString(if (AgentService.instance?.stats?.on == false) R.string.light_off else R.string.light_on)
            }, getString(R.string.note_usage_stats)) { _ ->
                val svc = AgentService.instance
                svc?.settings?.set(mapOf(io.github.bogdanr.polyorama.agent.stats.Stats.KEY to (!svc.stats.on).toString()), "remote")
                    ?.error?.let { io.github.bogdanr.polyorama.agent.AgentLog.add("settings by remote: $it") }
            },
            // Adult plan v2, 1.4: unlock by hand for this boot (every unit), or lock again now.
            if (AgentService.instance?.adultOrNull?.unlocked == true)
                action(ROOM, R.string.adult_lock, R.string.adult_lock_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_ADULT)
            else action(ROOM, R.string.adult_unlock, R.string.adult_unlock_hint, io.github.bogdanr.polyorama.agent.HomeActivity.SYS_ADULT),
        )
    }

    /**
     * The services the home uses (photos, cameras, voice), each with its state for the whole home
     * (core Connections, the same words as the phone and the web). OK asks every projector again;
     * an address or a key is typed on the phone or the web, not with a remote.
     */
    private fun serviceRows(): List<Row> = io.github.bogdanr.polyorama.core.connections.Connections.SERVICES.map { s ->
        fun word(name: String) = resources.getIdentifier(name, "string", packageName).takeIf { it != 0 }?.let { getString(it) } ?: name
        Row(CONNECTION, "${word("conn_svc_${s.id}")} · ${AgentService.instance?.connections?.product(s) ?: s.product}", {
            val room = AgentService.instance?.connections?.serviceStates()?.firstOrNull { it.first.id == s.id }?.second
            // Where it answers, and a key that is refused while the service itself works (fono's speech
            // over Wyoming), in the web's and the phone's words (owner 2026-12-05).
            val (at, key) = AgentService.instance?.connections?.serviceReach(s.id) ?: (null to null)
            if (room == null) "" else word("conn_st_${room.state.id}") +
                (if (room.of > 1 && room.count < room.of && room.state.id !in setOf("connected", "checking")) " · " + getString(R.string.conn_some, room.count, room.of) else "") +
                (if (room.state.id == "connected" && key == io.github.bogdanr.polyorama.core.connections.Connections.KeyState.REFUSED) " · " + getString(R.string.conn_key_bad) else "") +
                (if (at != null) " · $at" else "")
        }, getString(R.string.conn_wall_service_hint)) { d ->
            val svc = AgentService.instance
            val state = svc?.connections?.serviceStates()?.firstOrNull { it.first.id == s.id }?.second?.state?.id
            // Nothing to ask yet: the way to connect it (OpenRouter's log-in; another provider is chosen on the web page).
            if (d > 0 && s.id == io.github.bogdanr.polyorama.core.connections.Connections.ASSISTANT && svc != null && state in setOf("not_set", "no_key", "key_refused") &&
                svc.assistant.provider().let { it == null || it === io.github.bogdanr.polyorama.core.assistant.Assistant.OPENROUTER }) startActivity(Intent(this, AiConnectActivity::class.java))
            else if (d > 0 && svc != null) {
                android.widget.Toast.makeText(this, getString(R.string.conn_testing), android.widget.Toast.LENGTH_SHORT).show()
                kotlin.concurrent.thread(name = "connections-wall", isDaemon = true) {
                    runCatching { svc.connections.handle("POST", "/api/connections/test", mapOf("service" to s.id), "wall") }
                    runOnUiThread { view.refresh() }
                }
            }
        }
    }

    /**
     * Connection diagnostics (plan connection-diagnostics v1, 2.3): on the wall too, since the web
     * UI may be out of reach exactly while debugging a drop. Alerts are a cluster value; a wall
     * with its own override changes that override here (and says so).
     */
    private fun netRows(): List<Row> {
        fun setting(key: String, opts: List<String>, d: Int, here: Boolean) {
            val svc = AgentService.instance ?: return
            val cur = svc.settings.effective(key) ?: opts[0]
            val next = opts[Math.floorMod(opts.indexOf(cur).coerceAtLeast(0) + d, opts.size)]
            val k = if (here && svc.settings.overridden(key)) "override.$key" else key
            svc.settings.set(mapOf(k to next), "remote").error?.let { io.github.bogdanr.polyorama.agent.AgentLog.add("settings by remote: $it") }
        }
        fun value(key: String, def: String) = AgentService.instance?.settings?.effective(key) ?: def
        fun text(key: String, v: String) = resources.getIdentifier("${key}_$v", "string", packageName).takeIf { it != 0 }?.let { getString(it) } ?: v
        // The projector's own Wi-Fi screen (network list, password), owner 2026-11-13: the vendor
        // launcher that had one is turned off. Only where the firmware has one.
        val wifi = wifiScreen() ?: Intent(this, WifiActivity::class.java).takeIf { io.github.bogdanr.polyorama.agent.WifiJoin.canJoin() }
        return listOfNotNull(
            wifi?.let { i ->
                Row(CONNECTION, getString(R.string.set_wifi_networks), { getString(R.string.set_do) },
                    getString(R.string.set_wifi_networks_hint)) { d ->
                    // Polyorama's own list (one entry per name) where root can save networks, else the firmware's.
                    if (d > 0) runCatching { startActivity(if (io.github.bogdanr.polyorama.agent.WifiJoin.canJoin()) Intent(this, WifiActivity::class.java) else i) }
                        .onFailure { io.github.bogdanr.polyorama.agent.AgentLog.add("settings: Wi-Fi screen: ${it.message}") }
                }
            },
            Row(CONNECTION, getString(R.string.cs_net_diag), {
                val t = text("net_diag", value("net_diag", "off"))
                if (AgentService.instance?.settings?.overridden("net_diag") == true) getString(R.string.set_net_diag_here, t) else t
            }, getString(R.string.set_net_diag_hint)) { setting("net_diag", listOf("off", "corner", "full"), it, here = true) },
            Row(CONNECTION, getString(R.string.cs_net_diag_corner), { text("net_diag_corner", value("net_diag_corner", "tr")) },
                getString(R.string.set_net_corner_hint)) { setting("net_diag_corner", listOf("tl", "tr", "br", "bl"), it, here = false) },
            Row(CONNECTION, getString(R.string.set_net_try), { getString(R.string.set_do) }, getString(R.string.set_net_try_hint)) { d ->
                if (d > 0) { AgentService.instance?.netOrNull?.preview(20); finish() }
            },
        )
    }

    /**
     * An intent for the firmware's Wi-Fi screen, or null. HY450 (Android 14): Android TV Settings'
     * NetworkActivity answers the Wi-Fi panel action (p3 2026-11-13); phone-style Settings answer
     * WIFI_SETTINGS.
     */
    private fun wifiScreen(): Intent? = listOf(
        Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),
        Intent("android.settings.panel.action.WIFI"),
        Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.connectivity.NetworkActivity"),
    ).firstOrNull { it.resolveActivity(packageManager) != null }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Starts a glasses calibration on every wall, from the room's values (ScenePrefs seeds them), and gets out of its way. */
    private fun calibrate(id: String) {
        val r = AgentService.instance?.catalog?.start(id, who = "remote", quiet = false)
        if (r?.ok == true) finish()
        else android.widget.Toast.makeText(this, r?.error ?: id, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun action(cat: String, label: Int, hint: Int, id: String) =
        Row(cat, getString(label), { getString(R.string.set_do) }, getString(hint)) { d ->
            if (d > 0) { io.github.bogdanr.polyorama.agent.HomeActivity.pendingSystem = id; finish() }
        }

    private inline fun <reified E : Enum<E>> cycle(e: E, d: Int): E = enumValues<E>().let { it[Math.floorMod(e.ordinal + d, it.size)] }

    /**
     * Settings IA v1: the wall shows the same five categories as the phone and the web, so a
     * person who learned one surface can use the others. A category only exists if it holds at
     * least three different goals (that rule is why Clock and Light are not categories).
     */
    private fun catRows(): List<Row> = listOf(
        Row(ROOM, getString(R.string.set_cat_room), { "" }, getString(R.string.set_cat_room_hint)) { d -> if (d > 0) open(ROOM) },
        Row(PROJECTORS, getString(R.string.set_cat_projectors), { "" }, getString(R.string.set_cat_projectors_hint)) { d -> if (d > 0) open(PROJECTORS) },
        Row(CAMERAS, getString(R.string.set_cat_cameras), { "" }, getString(R.string.set_cat_cameras_hint), { rows.any { it.cat == CAMERAS && it.shown() } }) { d -> if (d > 0) open(CAMERAS) },
        Row(CONNECTION, getString(R.string.set_cat_connection), { "" }, getString(R.string.set_cat_connection_hint)) { d -> if (d > 0) open(CONNECTION) },
        Row(SYSTEM, getString(R.string.set_cat_system), { "" }, getString(R.string.set_cat_system_hint)) { d -> if (d > 0) open(SYSTEM) },
    )

    /** The screen title: the category's name, or "Settings" at the root. */
    private fun catLabel(c: String?): String = getString(when (c) {
        ROOM -> R.string.set_cat_room
        PROJECTORS -> R.string.set_cat_projectors
        CAMERAS -> R.string.set_cat_cameras
        CONNECTION -> R.string.set_cat_connection
        SYSTEM -> R.string.set_cat_system
        else -> R.string.settings_title
    })

    /** The rows on screen: the categories, or the open category's rows. */
    private fun list(): List<Row> = (cat?.let { c -> rows.filter { it.cat == c } } ?: catRows()).filter { it.shown() }

    private fun open(c: String) {
        cat = c
        view.sel = 0
        view.refresh()
    }

    private fun back(): Boolean {
        if (cat == null) return false
        cat = null
        view.sel = 0
        view.refresh()
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        view = ListView(this)
        cat = savedInstanceState?.getString("cat")
        view.sel = savedInstanceState?.getInt("sel") ?: 0
        setContentView(view)
        view.refresh()
    }

    @Deprecated("Activity result API: one plain screen")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == LESSONS && resultCode == RESULT_OK) finish() // a lesson started: out of its way
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("sel", view.sel) // stay on the Language row across recreate()
        out.putString("cat", cat)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // Back leaves the category before it leaves the screen (settings IA v1).
        if (e.keyCode == KeyEvent.KEYCODE_BACK && cat != null) {
            if (e.action == KeyEvent.ACTION_DOWN) back()
            return true
        }
        // Menu opened Settings, so Menu (remote, phone, the pad's Options) closes it again.
        if (e.keyCode == KeyEvent.KEYCODE_MENU) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) finish()
            return true
        }
        if (e.action != KeyEvent.ACTION_DOWN) return when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> true
            else -> super.dispatchKeyEvent(e)
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> view.move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> view.move(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> change(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> change(1)
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    private fun change(d: Int) {
        val rows = list()
        if (rows.isEmpty()) return
        rows[view.sel.coerceIn(0, rows.size - 1)].step(d)
        view.refresh()
    }

    override fun onPause() {
        view.removeCallbacks(follow)
        KeyBus.detach(this)
        AgentService.instance?.cluster?.reconfigure() // apply on leaving, once
        super.onPause()
    }

    // Connections' rows come from every projector: the answer arrives a moment after the screen opens.
    private val follow = object : Runnable {
        override fun run() { if (cat == CONNECTION || cat == null) view.refresh(); view.postDelayed(this, 1500) }
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this) // the phone's D-pad drives this screen while it is in front
        view.refresh() // the Apps row's count may have changed in the picker
        AgentService.instance?.connections?.peek()
        view.postDelayed(follow, 1500)
    }

    private inner class ListView(ctx: Context) : View(ctx) {
        var sel = 0
        private val accent get() = Design.wall(prefs.wall)
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pLabel = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pValue = paint(Design.LABEL, Design.DIM, "sans-serif", Paint.Align.RIGHT)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        /** The first row in view: the list scrolls when it is longer than [ROWS_IN_VIEW] rows. */
        private var top = 0

        fun move(d: Int) { val n = list().size; sel = (sel + d).coerceIn(0, maxOf(0, n - 1)); invalidate() }
        fun refresh() = invalidate()

        override fun onDraw(c: Canvas) {
            val visibleRows = if (cat == PROJECTORS) 7 else ROWS_IN_VIEW
            val rows = list()
            if (sel > rows.size - 1) sel = maxOf(0, rows.size - 1)
            c.scale(width / Design.W, height / Design.H)
            c.drawText(catLabel(cat), Design.SAFE + 40f, 112f, pTitle)
            pBar.color = accent
            c.drawRect(Design.SAFE + 40f, 132f, Design.SAFE + 96f, 136f, pBar)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            if (sel < top) top = sel
            if (sel >= top + visibleRows) top = sel - visibleRows + 1
            top = top.coerceIn(0, maxOf(0, rows.size - visibleRows))
            if (top > 0) c.drawText("˄", right, 150f, pHint)
            if (top + visibleRows < rows.size) c.drawText("˅", right, 206f + visibleRows * 50f - 24f, pHint)
            rows.forEachIndexed { i, row ->
                if (i < top || i >= top + visibleRows) return@forEachIndexed
                val y = 206f + (i - top) * 50f // 9 rows in view: the last one ends above the hint line
                val on = i == sel
                if (on) {
                    r.set(left - 24f, y - 42f, right + 24f, y + 18f)
                    pBar.color = Design.withAlpha(accent, 0.14f)
                    c.drawRoundRect(r, 16f, 16f, pBar)
                    pBar.color = accent
                    c.drawRoundRect(RectF(left - 24f, y - 34f, left - 18f, y + 10f), 3f, 3f, pBar)
                }
                pLabel.color = if (on) Design.TEXT else Design.DIM
                pValue.color = if (on) accent else Design.DIM
                c.drawText(row.label, left, y, pLabel)
                c.drawText((if (on && row.hint.isNotEmpty()) "‹  " else "") + row.value() + (if (on) "  ›" else ""), right, y, pValue)
            }
            if (cat == PROJECTORS) {
                io.github.bogdanr.polyorama.agent.StorageUsage.request(applicationContext)
                val usage = io.github.bogdanr.polyorama.agent.StorageUsage.current
                val legacy = AgentService.instance?.telemetry?.snapshot
                val capacity = usage?.total ?: legacy?.dataTotal ?: 0
                if (capacity > 0) {
                    val values = if (usage != null) listOf(usage.polyorama, usage.apps, usage.other, usage.free) else listOf(capacity - (legacy?.dataFree ?: 0), legacy?.dataFree ?: 0)
                    val labels = if (usage != null) listOf(R.string.disk_polyorama, R.string.disk_apps, R.string.disk_other, R.string.disk_free) else listOf(R.string.disk_used, R.string.disk_free)
                    val colors = if (usage != null) listOf(0xff63c9c2.toInt(), 0xff7899c8.toInt(), 0xff777d88.toInt(), 0xff292e38.toInt()) else listOf(0xff7899c8.toInt(), 0xff292e38.toInt())
                    var x = left
                    val y = Design.H - Design.SAFE - 76f
                    values.forEachIndexed { i, n ->
                        val end = x + (right - left) * n.toFloat() / capacity
                        pBar.color = colors[i]; c.drawRect(x, y, end, y + 6, pBar); x = end
                    }
                    val legend = values.mapIndexed { i, n -> getString(labels[i]) + " " + String.format(Locale.US, "%.1f GB", n / 1073741824.0) }.joinToString(" · ") + (if (usage != null && System.currentTimeMillis() - usage.at > 120000) " · " + getString(R.string.disk_last_known) else "")
                    val text = paint(16f, Design.DIM, "sans-serif")
                    c.drawText(legend, left, y + 30f, text)
                    contentDescription = legend
                } else c.drawText(getString(R.string.disk_unavailable), left, Design.H - Design.SAFE - 55f, pHint)
                postInvalidateDelayed(15000)
            }
            c.drawText(rows.getOrNull(sel)?.hint ?: "", left, Design.H - Design.SAFE - 16f, pHint)
        }
    }

    // Not "VISIBLE": inside the View subclass that name resolves to View.VISIBLE (0) and no row is drawn.
    private companion object {
        const val ROWS_IN_VIEW = 9
        const val ROOM = "room"
        const val PROJECTORS = "projectors"
        const val CAMERAS = "cameras"
        const val CONNECTION = "connection"
        const val SYSTEM = "system"
        const val LESSONS = 7
    }
}

/**
 * Picking an app for one slot (apps plan v2, Phase C), driven by the remote: Up/Down scrolls the
 * unit's launchable apps, OK assigns one to the slot, Back cancels. The web UI is the primary
 * chooser; this is the on-the-wall fallback for an empty "Add app" card.
 */
class AppPickerActivity : Activity() {
    companion object { const val EXTRA_SLOT = "slot" }

    private lateinit var prefs: LauncherPrefs
    private lateinit var view: PickerView
    private var slot = 0

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        slot = intent.getIntExtra(EXTRA_SLOT, 0).coerceIn(0, lastSlot())
        view = PickerView(this)
        setContentView(view)
    }

    /** Move to another slot (apps plan v2): the title and the "remove" row follow. */
    private fun moveSlot(d: Int) {
        slot = (slot + d).coerceIn(0, lastSlot())
        view.onSlot()
    }

    /** The apps in order, plus one free place at the end to add to (menu plan v8: no fixed slots). */
    private fun lastSlot() = minOf(prefs.apps.size, Tiles.APPS_MAX - 1)

    private fun choose(pkg: String) {
        val list = prefs.apps.toMutableList()
        val chosen = LauncherPrefs.AppSlot(pkg, Apps.label(packageManager, pkg) ?: pkg)
        when {
            pkg.isEmpty() -> if (slot < list.size) list.removeAt(slot) // "remove": the row closes up
            slot < list.size -> list[slot] = chosen
            else -> list.add(chosen)
        }
        prefs.apps = list
        finish()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> true
            else -> super.dispatchKeyEvent(e)
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> view.move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> view.move(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> moveSlot(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveSlot(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> view.choose()
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    private inner class PickerView(ctx: Context) : View(ctx) {
        var sel = 0
        private val accent get() = Design.wall(prefs.wall)
        private val apps: List<Apps.App> = Apps.installedApps(packageManager, packageName)
        private val removable get() = prefs.apps.getOrNull(slot)?.packageName?.isNotEmpty() == true
        private val count get() = apps.size + if (removable) 1 else 0
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pSub = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pLabel = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pPkg = paint(Design.BODY, Design.FAINT, "sans-serif")
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
        }
        private val pBmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val r = RectF()
        private val box = RectF()

        init { setBackgroundColor(Color.BLACK) }

        fun move(d: Int) { sel = (sel + d).coerceIn(0, (count - 1).coerceAtLeast(0)); invalidate() }

        /** Another slot was selected: reset the list cursor and redraw (the "remove" row may appear). */
        fun onSlot() { sel = 0; invalidate() }

        fun choose() {
            if (count == 0) return
            val pkg = if (removable) { if (sel == 0) "" else apps[sel - 1].packageName } else apps[sel].packageName
            this@AppPickerActivity.choose(pkg)
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            c.drawText(context.getString(R.string.app_picker_title, slot + 1), left, 112f, pTitle)
            pBar.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, pBar)
            c.drawText(context.getString(R.string.app_picker_subtitle), left, 178f, pSub)

            if (count == 0) {
                c.drawText(context.getString(R.string.app_picker_empty), left, 260f, pLabel)
                return
            }
            val visible = 9
            val first = (sel - visible / 2).coerceIn(0, (count - visible).coerceAtLeast(0))
            val last = (first + visible).coerceAtMost(count)
            for (i in first until last) {
                val y = 240f + (i - first) * 52f
                val on = i == sel
                if (on) {
                    r.set(left - 20f, y - 36f, Design.W - Design.SAFE - 20f, y + 14f)
                    pBar.color = Design.withAlpha(accent, 0.14f)
                    c.drawRoundRect(r, 14f, 14f, pBar)
                }
                val remove = removable && i == 0
                val app = if (removable) apps.getOrNull(i - 1) else apps.getOrNull(i)
                box.set(left, y - 26f, left + 44f, y + 18f)
                if (remove) {
                    pIcon.color = if (on) Design.ALERT else Design.DIM
                    Icon.APP.draw(c, box, pIcon)
                } else if (app != null) {
                    when (val a = Apps.art(packageManager, app.packageName)) {
                        is Art.Line -> { pIcon.color = if (on) Design.TEXT else Design.DIM; a.icon.draw(c, box, pIcon) }
                        is Art.Real -> { pBmp.alpha = if (on) 255 else 190; c.drawBitmap(a.bmp, null, box, pBmp) }
                    }
                }
                val tx = left + 66f
                pLabel.color = if (on) Design.TEXT else Design.DIM
                val name = if (remove) context.getString(R.string.app_picker_remove) else app?.label ?: ""
                c.drawText(name, tx, y, pLabel)
                if (!remove && app != null && on) {
                    pPkg.color = Design.FAINT
                    c.drawText(app.packageName, Design.W - Design.SAFE - 40f - pPkg.measureText(app.packageName), y, pPkg)
                }
            }
            c.drawText(context.getString(R.string.app_picker_hint), Design.W / 2, Design.H - Design.SAFE + 8f, pHint)
        }
    }
}

/**
 * This unit's status in plain words (launcher plan L6), drawn by the launcher itself. Status is a
 * cluster overlay (owner 2026-10-12): every wall shows its own page at once, so the three walls
 * side by side compare guard, temperature and clock; Back / OK on the remote closes all of them.
 * Refreshes every 2 s, only while shown.
 */
class StatusView(ctx: Context) : View(ctx) {
        /** This wall holds the remote: marked in the title. */
        var activeMe = false
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pK = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pV = paint(Design.BODY, Design.TEXT, "sans-serif")
        private val pWall = paint(Design.LABEL, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tick = object : Runnable {
            override fun run() {
                removeCallbacks(this)
                if (!isShown) return
                invalidate(); postDelayed(this, 2000)
            }
        }

        init { setBackgroundColor(Color.BLACK) }

        override fun onVisibilityChanged(changed: View, visibility: Int) {
            super.onVisibilityChanged(changed, visibility)
            if (isShown) post(tick) else removeCallbacks(tick)
        }
        override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

        private fun lines(): List<Pair<String, String>> {
            val ctx = context
            val svc = AgentService.instance ?: return listOf(ctx.getString(R.string.st_agent) to ctx.getString(R.string.st_agent_starting))
            val c = svc.cluster
            val p = c.prefs
            val view = c.view()
            val cs = svc.clock.status(System.nanoTime())
            val pkg = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            return listOf(
                ctx.getString(R.string.st_wall) to "${p.wall + 1} · ${p.name} · ${svc.ipv4() ?: ctx.getString(R.string.st_no_network)}",
                ctx.getString(R.string.st_version) to (pkg.versionName ?: "?"),
                ctx.getString(R.string.st_guard) to "${svc.guardState()} · ${svc.guard.lastEvent}",
                ctx.getString(R.string.st_temp) to String.format(Locale.US, "CPU %.1f °C · GPU %.1f °C", Sys.milliC(Sys.T_CPU) / 1000.0, Sys.milliC(Sys.T_GPU) / 1000.0),
                ctx.getString(R.string.st_clock) to if (cs.synced) ctx.getString(R.string.st_clock_synced, svc.ntpHost, String.format(Locale.US, "%.1f", cs.lastRttNs / 1e6))
                    else ctx.getString(R.string.st_clock_syncing, svc.ntpHost),
                ctx.getString(R.string.st_remote) to if (view.clustered) ctx.getString(R.string.st_remote_group, view.active + 1) else ctx.getString(R.string.st_remote_solo),
                ctx.getString(R.string.st_live) to view.live.joinToString("  ") { "${it + 1}" }.ifEmpty { ctx.getString(R.string.st_live_only_me) },
                ctx.getString(R.string.st_packets) to ctx.getString(R.string.st_packets_value, c.rx, c.tx),
            ) + (svc.netOrNull?.let { n ->
                // Connection diagnostics (plan 3.4): this wall's link and how it hears the others.
                // Replaces the legacy peers line (empty since the cluster migration).
                val s = n.health.snapshot(android.os.SystemClock.elapsedRealtime())
                val head = s.problem?.let { NetText.headlineText(ctx, it) + " · " } ?: ""
                listOf(
                    ctx.getString(R.string.st_net) to head + NetText.link(ctx, s) + " · " + NetText.router(ctx, s),
                    ctx.getString(R.string.st_net_walls) to NetText.links(ctx, s) + " · " +
                        ctx.getString(R.string.net_counts, s.counters.linkDrops + s.counters.peerDrops, s.counters.blips, s.counters.cmdFail),
                )
            } ?: listOf(ctx.getString(R.string.st_peers) to p.peers.ifEmpty { listOf("—") }.joinToString(", ")))
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val x = Design.SAFE + 40f
            val p = AgentService.instance?.cluster?.prefs
            val accent = Design.wall(p?.wall ?: 0)
            c.drawText(context.getString(R.string.status_title), x, 112f, pTitle)
            pBar.color = accent
            c.drawRect(x, 132f, x + 56f, 136f, pBar)
            // Big wall number top right: which wall is which when all three show their status.
            pWall.color = accent
            pWall.textSize = 96f
            c.drawText("${(p?.wall ?: 0) + 1}", Design.W - Design.SAFE - 40f, 128f, pWall)
            pWall.textSize = Design.BODY
            pWall.color = if (activeMe) Design.TEXT else Design.DIM
            c.drawText(if (activeMe) context.getString(R.string.status_remote_here) else (p?.name ?: ""), Design.W - Design.SAFE - 40f, 166f, pWall)
            lines().forEachIndexed { i, (k, v) ->
                val y = 216f + i * 48f
                c.drawText(k, x, y, pK)
                c.drawText(v, x + 260f, y, pV)
            }
            c.drawText(context.getString(R.string.status_close_hint), Design.W / 2, Design.H - Design.SAFE + 8f, pHint)
        }
}
