package io.github.bogdanr.polyorama.agent

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.agent.launcher.AppPickerActivity
import io.github.bogdanr.polyorama.agent.launcher.Apps
import io.github.bogdanr.polyorama.agent.launcher.CometView
import io.github.bogdanr.polyorama.agent.launcher.Cluster
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.IdleView
import io.github.bogdanr.polyorama.agent.launcher.KeyLog
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.agent.launcher.Lang
import io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs
import io.github.bogdanr.polyorama.agent.launcher.MenuView
import io.github.bogdanr.polyorama.agent.launcher.NetDiagView
import io.github.bogdanr.polyorama.agent.launcher.NetText
import io.github.bogdanr.polyorama.core.lamp.ScreenLight
import io.github.bogdanr.polyorama.core.net.NetHealth
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.launcher.SettingsActivity
import io.github.bogdanr.polyorama.agent.launcher.StatusView
import io.github.bogdanr.polyorama.agent.launcher.Tiles
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.agent.scene.SceneStripView
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.ShapePreview
import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.light.Transition
import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.telemetry.TempAlarm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The launcher (plan v3 2.5, launcher plan L1-L6): black wall, one row of light cards, one
 * accent per wall. Being HOME is also the fast autostart path (~24 s after boot, v4 0.1).
 *
 * Keys go to the agent's [Cluster]: with peers configured, every unit pools what it hears and
 * only the wall showing the current page acts on it; alone, the unit acts by itself.
 */
class HomeActivity : Activity(), Cluster.Listener {
    companion object {
        /** How long the start hint of a scene stays on the active wall. */
        private const val HINT_MS = 5000L

        /** Every launcher Android keeps (main thread), and the one that was in front last: only that one acts on the remote. */
        private val alive = ArrayList<HomeActivity>()
        @Volatile private var front: HomeActivity? = null

        /** ms since boot when HOME was first created in this process. */
        @Volatile var createdAtElapsed = -1L
            private set

        /** The room came alive once in this process (menu plan v6: power-on resumes, no menu first). */
        @Volatile private var booted = false
        /** How long the cluster may settle before the power-on item starts (peers may already run one). */
        private const val BOOT_SETTLE_MS = 4000L

        /** A System screen action to run once the launcher is back in front (standby, identify…). */
        @Volatile var pendingSystem: String? = null

        /** System actions, run by the launcher (they need its wall and its flash line). */
        const val SYS_STANDBY_WALL = "standby_wall"
        const val SYS_STANDBY_ALL = "standby_all"
        const val SYS_WAKE_ALL = "wake_all"
        const val SYS_GEOMETRY = "geometry"
        const val SYS_IDENTIFY = "identify"
        /** White, red, green, blue, black on every wall of the room (plan colour-test v1). */
        const val SYS_COLOUR_TEST = "colour_test"
        const val SYS_STATUS = "status"
        /** Unlock the adult section for this boot, or lock it (adult plan v2, 1.4). */
        const val SYS_ADULT = "adult"

        /** How long the focus rests on an item before the other walls preview it (menu plan v6). */
        private const val PREVIEW_MS = 1000L
        /** How long the wall the remote moved to shows its border and number. */
        private const val TARGET_MARK_MS = 1800L
        /** The empty room's Travellers: one seed on every wall, so they all show the same ones. */
        private const val AMBIENT_SEED = 0x7A5E11E5L

        /** The resumed launcher, for API calls that show something on this wall. */
        @Volatile var current: HomeActivity? = null
            private set

        /**
         * The launcher instance, also while another of its screens is in front (the music screen is a
         * separate activity, so [current] is null then). API calls that open a screen use this.
         */
        @Volatile var instance: HomeActivity? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var idle: IdleView
    private lateinit var menu: MenuView
    private lateinit var comet: CometView
    private lateinit var status: StatusView
    private lateinit var scene: SceneView
    private lateinit var strip: SceneStripView
    private val scenePrefs by lazy { ScenePrefs(this) }
    /** The last item that ran here and the hour it ran, for the power-on choice (menu plan v6). */
    private val bootPrefs by lazy { getSharedPreferences("boot", MODE_PRIVATE) }
    private var lastRun: String? = null

    private fun hourNow() = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)

    /**
     * Power-on (menu plan v6): the room is alive, the menu optional. Once per process, after the
     * cluster settled, the active wall starts the last item (or a calm one for the time of day)
     * if nothing runs and nobody pressed a key meanwhile. Never a game: see [Catalog.bootItem].
     */
    private fun bootOnce() {
        if (booted || FirstRun.showing) return
        booted = true
        val rev = cluster?.node?.state?.rev ?: return
        handler.postDelayed({
            if (FirstRun.showing) { booted = false; return@postDelayed } // after the first-start screen
            val c = cluster ?: return@postDelayed
            val v = c.view()
            val s = v.state
            if (isFinishing || s.rev != rev || s.overlay != Overlay.MENU || setupOn) return@postDelayed
            if (v.clustered && v.active != prefs.wall) return@postDelayed
            val id = io.github.bogdanr.polyorama.core.catalog.Catalog.bootItem(
                bootPrefs.getString("item", null), bootPrefs.getInt("hour", -1), hourNow(),
                c.floor, c.kinectSource(), c.hidden())
            startItem(id)
        }, BOOT_SETTLE_MS)
    }
    private var sceneShown = 0L // sceneT0 of the scene on screen, to hint once per start
    /** The lamp last shown, kept so a switched-off lamp fades out on its own timeline (5.2). */
    private var lampSnap: io.github.bogdanr.polyorama.agent.scene.SceneSnap? = null
    private var cluster: Cluster? = null
    private var lastActive = -2
    private var launchedExternal = false
    private var sweepPending = true
    private val prefs by lazy { LauncherPrefs(this) }
    /** The language this instance was created in; another one in the prefs = recreate. */
    private lateinit var lang: Lang

    override fun attachBaseContext(base: Context) {
        lang = LauncherPrefs(base).lang
        super.attachBaseContext(L10n.wrap(base, lang))
    }

    /** Settings or `POST /api/launcher?lang=` switched the language: redraw everything in it. */
    private fun langChanged(): Boolean {
        if (recreating) return true // cluster updates still queued for this instance
        if (prefs.lang == lang) return false
        recreating = true
        recreate()
        return true
    }

    private var recreating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MainWatch.start()
        val homeT0 = SystemClock.elapsedRealtime()
        // The scene settings file loaded off the main thread: the first render reads it (fast start).
        Thread({ runCatching { getSharedPreferences("scenes", MODE_PRIVATE).all } }, "prefs-warm").start()
        instance = this
        alive += this
        if (front == null) front = this
        CrashLog.install(this)
        // HOME resumes before AgentService exists: guard its PS from here too
        io.github.bogdanr.polyorama.agent.gamepad.PadKeys.guardScreens(application)
        if (createdAtElapsed < 0) createdAtElapsed = SystemClock.elapsedRealtime()
        AgentService.start(this, "home")
        window.decorView.setBackgroundColor(Color.BLACK)

        idle = IdleView(this)
        menu = MenuView(this)
        comet = CometView(this)
        status = StatusView(this).apply { visibility = View.GONE }
        scene = SceneView(this)
        strip = SceneStripView(this)
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(scene, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(idle, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(menu, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(comet, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        })
        attach()
        SystemClock.elapsedRealtime().minus(homeT0).takeIf { it >= 300 }?.let { AgentLog.add("startup: home screen built in $it ms on the main thread") }
    }

    /** The service starts asynchronously: wait for its cluster. */
    private fun attach() {
        val c = AgentService.instance?.cluster
        if (c == null || AgentService.instance?.roomOrNull == null) { handler.postDelayed(::attach, 100); return }
        cluster = c
        // Safe mode (crash catching C2): several crashes in a row = something shared keeps
        // killing us (2026-10-16: a scene every unit crashed on). Drop the running scene for the
        // whole cluster and stay on the menu; no power-on restore either.
        if (!CrashLog.safeMode && CrashLog.inLoop(this)) {
            CrashLog.safeMode = true
            AgentLog.add("safe mode: crash loop detected, running scene dropped, no restore")
            c.stopScene()
            booted = true
            handler.postDelayed({ menu.flash(getString(R.string.flash_safe_mode), 8000) }, 500)
        }
        c.addListener(this)
        AgentService.instance?.roomOrNull?.onChange(roomChanged)
        AgentService.instance?.kinectFx?.let { fx ->
            body = io.github.bogdanr.polyorama.agent.scene.BodyOverlayView(this, fx) { prefs.wall }
            // Body tracking v2: the body lab and demos on their own render thread, over the overlay.
            AgentService.instance?.kinect?.body?.let { hub ->
                bodyLayer = io.github.bogdanr.polyorama.agent.scene.BodyLayer(this, fx, hub) { prefs.wall }
            }
            // The layer joins the window only while it draws ([layerSync]): the window's graphics
            // pool is 24 MB and a calibration needs all of it (p1 2026-10-19: EGL_BAD_ALLOC).
            bodyRoot = android.widget.FrameLayout(this).apply {
                addView(body, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            listenBody()
            bodySync()
        }
    }

    // ---- Kinect body layer (plan kinect-interactive 3.1) ------------------------------------------

    private var body: io.github.bogdanr.polyorama.agent.scene.BodyOverlayView? = null
    private var bodyLayer: io.github.bogdanr.polyorama.agent.scene.BodyLayer? = null
    /** The body window's content: [body] with [bodyLayer] over it. */
    private var bodyRoot: android.widget.FrameLayout? = null
    private var bodyShown = false
    private var resumed = false

    /** Feed thread: redraw, and open/close the window when the wish changes. */
    private val bodyUpdate: () -> Unit = {
        val fx = AgentService.instance?.kinectFx
        if (bodyShown) { body?.postInvalidate(); if (layerOn) bodyLayer?.wake() }
        if (fx != null && (overlayWanted(fx) && resumed) != bodyShown) handler.post(::bodySync)
        if (fx != null && layerWanted(fx) != layerOn) handler.post(::layerSync)
    }

    private val stageListener: () -> Unit = { bodySync() }

    private fun listenBody() {
        if (bodyRoot == null) return
        AgentService.instance?.kinectFx?.onUpdate = bodyUpdate
        io.github.bogdanr.polyorama.agent.entity.EntityStage.stageListener = stageListener
    }

    /** Main thread: the body layer is a child of [bodyRoot]. */
    private var layerOn = false

    // An adult scene draws the bodies itself; a calibration still wins (it needs the window).
    // The body lab (DEBUG) may sit on top of an adult scene: it is the reference the adult light
    // must match (owner 2026-10-19). The other demos (fire, snow, ...) stay off.
    // the entity on the stage (plan entity-v1, E5b): its god takes the GPU, the body lab behind the veil pauses
    private fun layerWanted(fx: io.github.bogdanr.polyorama.agent.kinect.KinectFx) = fx.mode.fast && !fx.calibrating &&
        (!adultShown || fx.mode == io.github.bogdanr.polyorama.core.kinect.InteractiveMode.DEBUG) &&
        !io.github.bogdanr.polyorama.agent.entity.EntityStage.onStage

    private fun overlayWanted(fx: io.github.bogdanr.polyorama.agent.kinect.KinectFx) =
        fx.calibrating || (fx.overlayWanted() && !adultShown && !io.github.bogdanr.polyorama.agent.entity.EntityStage.onStage)

    private fun layerSync() {
        val fx = AgentService.instance?.kinectFx ?: return
        val root = bodyRoot ?: return
        val l = bodyLayer ?: return
        val want = layerWanted(fx)
        if (want == layerOn) return
        if (want) root.addView(l, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) else root.removeView(l)
        layerOn = want
        if (want) l.wake()
    }

    private fun bodySync() {
        val fx = AgentService.instance?.kinectFx ?: return
        layerSync() // before the window opens: a calibration must not find the layer in it
        bodyWindow(resumed && !isFinishing && overlayWanted(fx))
    }

    /** Full-screen, transparent, never focusable: the remote keeps going to this activity. */
    private fun bodyWindow(show: Boolean) {
        val v = bodyRoot ?: return
        if (show == bodyShown) return
        if (show) {
            val token = window.decorView.windowToken ?: return
            val lp = WindowManager.LayoutParams(
                MATCH_PARENT, MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                this.token = token
                title = "Polyorama body layer"
            }
            windowManager.addView(v, lp)
        } else {
            windowManager.removeViewImmediate(v)
        }
        bodyShown = show
    }

    // ---- Connection hint (plan connection-diagnostics v1, phase 3) ------------------------------

    private var netView: NetDiagView? = null
    /** The window attached now: null, "full" or "corner:<tl|tr|bl|br>". */
    private var netWin: String? = null
    private val netTick = object : Runnable {
        override fun run() { netRender(); handler.postDelayed(this, 1000) }
    }

    /**
     * Once a second while the launcher is in front: what the connection hint shows here. Nothing
     * with alerts off, in setup, on the Status page (it has the numbers) or with the lamp off. The
     * full card falls back to the corner for passing states (slow, back), during play scenes and
     * the Kinect body layer, and once OK hid it. With the menu open, the menu's top line takes
     * the top-right hint over (same dots, same two lines).
     */
    private fun netRender() {
        val svc = AgentService.instance
        val n = svc?.netOrNull
        val v = try { n?.view() } catch (e: Exception) { null }
        val st = cluster?.node?.state
        val p = v?.snap?.problem
        var want: String? = null
        if (v != null && p != null && v.mode != "off" && resumed && !isFinishing && !setupOn &&
            st?.overlay != Overlay.STATUS && svc?.power?.interactive != false) {
            val play = st?.overlay == Overlay.SCENE && Scenes.byId(st.scene)?.section == io.github.bogdanr.polyorama.core.scene.Section.PLAY
            val passing = p.kind == NetHealth.Kind.SLOW || p.kind == NetHealth.Kind.PEER_SLOW || p.kind == NetHealth.Kind.PEER_BACK
            want = if (v.mode == "full" && !v.fullDismissed && !play && !bodyShown && !passing) "full" else "corner:${v.corner}"
        }
        // The menu's top line is the top-right corner: hand the hint to it.
        val menuTakes = want == "corner:tr" && menu.visibility == View.VISIBLE
        val (who, rest) = if (menuTakes && p != null) NetText.headline(this, p) else (null to null)
        val nums = if (menuTakes && v != null) NetText.numbers(this, v.snap, p) else null
        if (menu.netRest != rest || menu.netNumbers != nums || menu.netWho != who) {
            menu.netWho = who; menu.netRest = rest; menu.netNumbers = nums
            menu.netWallColor = if (p != null) Design.wall(p.wall) else 0
            menu.invalidate()
        }
        if (menuTakes) want = null
        if (want != netWin && netWin != null && want != null) netWindow(null, immediate = true)
        if (want == null) { netView?.set(null); return }
        if (netWin == null) netWindow(want)
        netView?.set(NetDiagView.Model(v!!, want == "full", Design.wall(prefs.wall), showMs()))
    }

    /** Attach the hint's window for [kind] (fades in), or drop it ([immediate]: no fade). */
    private fun netWindow(kind: String?, immediate: Boolean = false) {
        if (kind == null) {
            val old = netView ?: return
            if (immediate || netWin == null) {
                try { if (old.isAttachedToWindow) windowManager.removeViewImmediate(old) } catch (e: Exception) { /* gone */ }
                netView = null
                netWin = null
            } else old.set(null)
            return
        }
        val token = window.decorView.windowToken ?: return
        val dw = window.decorView.width.takeIf { it > 0 } ?: 1920
        val dh = window.decorView.height.takeIf { it > 0 } ?: 1080
        val full = kind == "full"
        val corner = kind.substringAfter(':', "tr")
        val lp = WindowManager.LayoutParams(
            if (full) MATCH_PARENT else (dw * NetDiagView.CW / Design.W).toInt(),
            if (full) MATCH_PARENT else (dh * NetDiagView.CH / Design.H).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.token = token
            title = "Polyorama connection hint"
            gravity = (if (corner.startsWith("b")) Gravity.BOTTOM else Gravity.TOP) or
                (if (corner.endsWith("l")) Gravity.LEFT else Gravity.RIGHT)
        }
        val v = NetDiagView(this)
        v.onHidden = { handler.post { if (netView === v) netWindow(null, immediate = true) } }
        try {
            windowManager.addView(v, lp)
            netView = v
            netWin = kind
        } catch (e: Exception) {
            AgentLog.add("net: hint window: ${e.message}")
        }
    }

    /** OK / Back while the full card shows: hide it on every wall until the next drop (plan 3.5). */
    private fun netDismissKey(e: KeyEvent): Boolean {
        if (netWin != "full" || netView == null) return false
        if (e.keyCode !in setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK)) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            thread(name = "net-dismiss") { AgentService.instance?.netOrNull?.dismiss(fanout = true) }
            handler.postDelayed(::netRender, 150)
        }
        return true
    }

    /** The room or its setup session changed (any unit, any editor): redraw on the main thread. */
    private val roomChanged: () -> Unit = { handler.post { if (!isFinishing) render() } }

    /** While setup is open, look once a second: the session ends by itself when its screen goes. */
    private val setupTick = object : Runnable {
        override fun run() { render(); if (setupOn) handler.postDelayed(this, 1000) }
    }

    override fun onDestroy() {
        hideCodeOverlay()
        hideBtCard()
        AgentService.instance?.bluetooth?.let { if (it.onWall === btWall) it.onWall = null }
        alive -= this
        if (front === this) front = alive.lastOrNull()
        if (instance === this) instance = alive.lastOrNull()
        cluster?.removeListener(this)
        AgentService.instance?.roomOrNull?.offChange(roomChanged)
        handler.removeCallbacksAndMessages(null)
        stripWindow(false)
        bodyWindow(false)
        io.github.bogdanr.polyorama.agent.entity.EntityStage.let { if (it.stageListener === stageListener) it.stageListener = null }
        bodyLayer?.release()
        netWindow(null, immediate = true)
        AgentService.instance?.kinectFx?.let { if (it.onUpdate === bodyUpdate) it.onUpdate = null }
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        stopped = false
        sweepPending = true // back from screen off or from an app: run the wake sweep
    }

    override fun onStop() {
        stopped = true
        super.onStop()
    }

    private var stopped = false

    /**
     * Android keeps one launcher for the Home button and another for our own starts (their tasks differ in type, so
     * `singleTask` does not join them). The one left behind heard the cluster too, and every press on the remote was done
     * twice: a window opened and shut at once (p3, p8, 2026-12-23). The one in front stays.
     */
    private val onlyOne = Runnable {
        if (resumed) for (a in alive.toList()) if (a !== this && a.stopped && !a.isFinishing) {
            AgentLog.add("launcher: a second one was left behind; closed")
            a.finish()
        }
    }

    override fun onResume() {
        super.onResume()
        current = this
        front = this
        instance = this
        listenBody()
        handler.removeCallbacks(onlyOne)
        handler.postDelayed(onlyOne, 1500)
        AgentService.instance?.bluetooth?.onWall = btWall
        scene.onResume()
        launchedExternal = false
        cluster?.let { c -> if (c.node.state.overlay == Overlay.EXTERNAL) c.setOverlay(Overlay.MENU) }
        if (langChanged()) return
        cluster?.relayout() // apps may have changed (picker, web UI)
        rowsFor = null
        handler.post(minute)
        pendingSystem?.let { pendingSystem = null; handler.post { runSystem(it) } }
        render()
        if (sweepPending) { sweepPending = false; wakeSweep() }
        resumed = true
        handler.post(::bodySync)
        handler.removeCallbacks(netTick)
        handler.post(netTick)
        FirstRun.showing = false
        FirstRun.check(this)
        bootOnce()
        HomeRole.askIfNeeded(this)
        Dark.listen(darkListener)
        scene.dark(Dark.on)
        if (Dark.on) darkUi(true)
    }

    /**
     * The dark pause with the launcher in front (plan dark-pause v1 D1): the scene pauses in place,
     * straight from the caller's thread so the relight never waits for this UI thread; the menu's
     * timers stop with it.
     */
    private val darkListener: (Int) -> Unit = { level ->
        scene.dark(level > 0)
        runOnUiThread { if (resumed) darkUi(level > 0) }
    }

    private fun darkUi(on: Boolean) {
        handler.removeCallbacks(minute)
        handler.removeCallbacks(netTick)
        if (!on) { handler.post(minute); handler.post(netTick) }
    }

    override fun onPause() {
        Dark.unlisten(darkListener)
        WallScreen.kind(ScreenLight.Kind.OTHER) // another screen in front: unknown light
        if (current === this) current = null
        handler.removeCallbacks(minute)
        scene.stop()
        stripWindow(false)
        resumed = false
        bodyWindow(false)
        handler.removeCallbacks(netTick)
        netWindow(null, immediate = true)
        scene.onPause()
        if (launchedExternal) cluster?.setOverlay(Overlay.EXTERNAL)
        super.onPause()
    }

    /** A lesson's ring on the launcher (SMC-PAD plan PD8): the focused card while the menu shows, design units. */
    fun lessonAnchor(a: io.github.bogdanr.polyorama.core.tutorial.Anchor): android.graphics.RectF? =
        if (a.kind == "card" && menu.visibility == android.view.View.VISIBLE && menu.alpha > 0.5f) menu.focusBox?.let { android.graphics.RectF(it) } else null

    private fun showMs(): Long = AgentService.instance?.showMs() ?: System.currentTimeMillis()

    /** A shape trial started or ended on this wall (plan light-shapes v2, S2): redraw now, and at its end. */
    fun shapeTrialChanged() {
        handler.post(::render)
        val t = ShapePreview.trial ?: return
        handler.postDelayed(::render, (t.untilMs - showMs()).coerceAtLeast(0) + 100)
    }

    /** A scene trial started or ended on this wall (`POST /api/scene/trial`): redraw now, and at its end. */
    fun sceneTrialChanged() {
        handler.post(::render)
        val t = io.github.bogdanr.polyorama.agent.scene.ScenePreview.trial ?: return
        handler.postDelayed(::render, (t.untilMs - showMs()).coerceAtLeast(0) + 100)
    }

    // ---- Input -------------------------------------------------------------------------------

    /** The mouse on this wall (plan mouse v1). */
    private val mouse by lazy {
        io.github.bogdanr.polyorama.agent.launcher.HomeMouse(menu, { cluster }, { scene.wake() },
            { io.github.bogdanr.polyorama.agent.gamepad.PadKeys.takeRemote("mouse") })
    }

    override fun dispatchGenericMotionEvent(e: android.view.MotionEvent): Boolean =
        mouse.generic(e) || io.github.bogdanr.polyorama.agent.scene.VarmintsInput.stick(e) || super.dispatchGenericMotionEvent(e)

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean = mouse.touch(e) || super.dispatchTouchEvent(e)

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val t0 = android.os.SystemClock.uptimeMillis()
        try {
            return dispatchKey(e)
        } finally {
            Perf.key("launcher", e.keyCode, e.action, e.repeatCount, e.eventTime, t0)
        }
    }

    private fun dispatchKey(e: KeyEvent): Boolean {
        // Dark pause in front of the launcher (no black screen): the first key relights and is used
        // up, as on LampOffActivity. Volume keys pass through.
        if (Dark.on) when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> {}
            else -> {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                    KeyLog.note(System.currentTimeMillis(), "lamp-off key ${e.keyCode}")
                    AgentService.instance?.let { svc -> thread(name = "lamp-key") { svc.lamp.screenKey(e.keyCode) } }
                }
                return true
            }
        }
        // The sampler (plan sampler v1): a gamepad's red circle, held, records onto the cursor's pad. Only while the
        // instrument is what this wall shows with its menu closed; elsewhere the circle is Back as ever.
        if (e.keyCode == KeyEvent.KEYCODE_BUTTON_B && cluster?.view()?.state?.let { s -> s.overlay == Overlay.SCENE && !s.menu && Scenes.isVms(s.scene) } == true &&
            io.github.bogdanr.polyorama.agent.vms.VmsHost.samplerCircle(e.action == KeyEvent.ACTION_DOWN, e.repeatCount)) return true
        // The creatures (plan varmints v3): L1, R1, L2 and R2 are theirs while they are in front.
        if (io.github.bogdanr.polyorama.agent.scene.VarmintsInput.key(e)) { AgentService.instance?.lamp?.touch("key"); return true }
        val k = KeyLog.map(e.keyCode)
        KeyLog.add(e, showMs(), k)
        if (e.action == KeyEvent.ACTION_DOWN) AgentService.instance?.lamp?.touch("key") // lamp auto-off
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            // Device triggers in Home Assistant (plan web-ui v2 W11): every first press on this wall.
            Events.publish("key", Json.write(Json.obj("key" to (k?.name?.lowercase() ?: KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_").lowercase()),
                "code" to e.keyCode, "mapped" to (k != null))))
        }
        if (netDismissKey(e)) return true
        // Back closes the setup tags or the alignment grid: they hide the menu, and the phone that opened them may be gone.
        if (setupOn && e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) AgentService.instance?.let { svc ->
                AgentLog.add("room: setup closed with Back")
                thread(name = "setup-close") { svc.roomOrNull?.setup(false, null) }
            }
            return true
        }
        // Back stops a running Kinect calibration (the boot check says so on the wall).
        AgentService.instance?.kinectFx?.let { fx ->
            if (fx.calibrating && e.keyCode == KeyEvent.KEYCODE_BACK) {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) fx.cancelCalibration()
                return true
            }
        }
        if (k == null) return super.dispatchKeyEvent(e) // volume, Power, PRJ_*: the system's
        val c = cluster ?: return true
        // lessons (SMC-PAD plan PD8): a game pad's keys come with its source, the rest are the IR remote's
        val input = if (e.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD) || e.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK))
            io.github.bogdanr.polyorama.core.tutorial.Input.DS4 else io.github.bogdanr.polyorama.core.tutorial.Input.REMOTE
        // the pad's help (PD8): Back closes it, OK held starts its lesson
        if (e.action == KeyEvent.ACTION_DOWN && AgentService.instance?.midi?.helpKey(k, e.repeatCount) == true) return true
        val tut = AgentService.instance?.tutorialOrNull
        if (e.action == KeyEvent.ACTION_UP) tut?.key(k, 0, input, up = true)
        if (e.action == KeyEvent.ACTION_DOWN && tut?.key(k, e.repeatCount, input) == true) return true
        if (e.action == KeyEvent.ACTION_DOWN) c.local(k, e.repeatCount, e.isLongPress, e.eventTime)
        return true
    }

    /** Home pressed while we are HOME (or coming back to it): a press like any other. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            KeyLog.note(showMs(), "HOME intent")
            cluster?.local(Key.HOME, 0, false)
        }
    }

    // HOME must never finish on Back (Back is consumed in dispatchKeyEvent anyway).
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {}

    // ---- State -> screen -----------------------------------------------------------------------

    override fun onUpdate(state: UiState, effects: List<Effect>) {
        if (front !== this) return // a launcher left behind ([onlyOne]): the other one does it; onResume renders
        if (langChanged()) return
        // Hidden under a film, nothing new to show: the cluster's 1 s refresh (liveness) was a full render
        // nobody saw. A state change or an effect still renders, and so does onResume.
        if (!resumed && effects.isEmpty() && state == quietState && io.github.bogdanr.polyorama.agent.apps.FilmQuiet.on) return
        quietState = state
        render()
        for (e in effects) perform(e)
    }

    /** The state of the last render that came from the cluster. */
    private var quietState: UiState? = null

    /** Something outside the launcher covers or uncovers the wall (the colour test): say again what it shows. */
    fun wallScreenChanged() = render()

    private fun render() {
        // A game screen in front (Pong, Stick Fight): cluster updates still arrive, but restarting
        // the scene here put its sound under the game (p1 2026-10-29). onResume renders again.
        if (!resumed && (io.github.bogdanr.polyorama.agent.launcher.PongActivity.current != null ||
                io.github.bogdanr.polyorama.agent.launcher.FightActivity.current != null ||
                io.github.bogdanr.polyorama.agent.launcher.DuckActivity.current != null ||
                io.github.bogdanr.polyorama.agent.launcher.HoopsActivity.current != null ||
                io.github.bogdanr.polyorama.agent.sport.SportActivity.current != null ||
                io.github.bogdanr.polyorama.agent.instrument.InstrumentActivity.current != null)) return
        val t0 = System.nanoTime()
        adultFrame = false
        renderInner()
        adultWall(adultFrame)
        Perf.render((System.nanoTime() - t0) / 1e6)
    }

    /** Set by [renderInner] when this pass put an adult scene on the wall. */
    private var adultFrame = false
    /** An adult scene is on this wall: the Kinect overlays (body lab, demos, debug skeleton) stay off. */
    @Volatile private var adultShown = false

    private fun adultWall(on: Boolean) {
        if (on == adultShown) return
        adultShown = on
        bodySync()
    }

    /** The wall the remote drove last time this wall rendered (-2: not seen yet, nothing to compare). */
    private var lastTarget = -2

    /**
     * Left/Right with the menu closed move the remote to the next wall (owner 2026-12-12: "am nevoie când dau stânga
     * dreapta de o indicație care e ecranul activ"): the wall it lands on shows Identify's border and number briefly.
     */
    private fun markTarget(s: io.github.bogdanr.polyorama.core.remote.UiState, me: Int, clustered: Boolean) {
        val was = lastTarget
        lastTarget = s.target
        if (was == -2 || s.target == was || s.target != me || !clustered || s.menu) return
        if (s.appliedKey != Key.LEFT && s.appliedKey != Key.RIGHT) return
        if (IdentifyOverlay.can(this)) IdentifyOverlay.show(this, me + 1, prefs.name, me, TARGET_MARK_MS)
    }

    private fun renderInner() {
        val c = cluster ?: return
        val v = c.view()
        val s = v.state
        // Remember what runs, for the next power-on (menu plan v6).
        io.github.bogdanr.polyorama.core.remote.Nav.runningId(s)?.let { run ->
            if (run != lastRun) { lastRun = run; bootPrefs.edit().putString("item", run).putInt("hour", hourNow()).apply() }
        }
        val me = prefs.wall
        val activeMe = v.active == me
        val clustered = v.clustered
        markTarget(s, me, clustered)
        // Room setup open somewhere (room plan v7): every projector shows its tag, nothing else.
        val room = AgentService.instance?.roomOrNull
        val setupFocus = try { room?.setupFocus() } catch (e: Exception) { null }
        val placement = try { room?.placement() } catch (e: Exception) { null }
        val wasSetup = setupOn
        setupOn = setupFocus != null
        if (setupOn && !wasSetup) handler.postDelayed(setupTick, 1000)

        // Menu plan v6-v8: the menu is drawn on the active wall only, over what runs (which goes
        // on behind it); the other walls keep what runs, or preview the item the focus rests on.
        val menuOpen = s.menu && s.overlay in setOf(Overlay.MENU, Overlay.SCENE, Overlay.AMBIENT)
        // The wall picker opens from the menu, also over a running scene or the ambient field, or
        // over an app (Up held there, menu closed): then every wall shows it, this one included.
        val picking = clustered && s.picker && (menuOpen || !s.menu)
        // The remote just moved here from an app on another wall (the picker over an app): the
        // launcher is in front here, so the menu is what the remote drives now.
        if (activeMe && resumed && s.overlay == Overlay.EXTERNAL) cluster?.setOverlay(Overlay.MENU)
        // Status: every wall shows its own, whatever the display mode.
        val showStatus = s.overlay == Overlay.STATUS
        val lightOn = s.overlay == Overlay.LIGHT
        val sceneDef = if (s.overlay == Overlay.SCENE) Scenes.byId(s.scene) else null
        status.activeMe = activeMe
        val sv = if (showStatus) View.VISIBLE else View.GONE
        if (status.visibility != sv) status.visibility = sv
        // A scene on trial here (POST /api/scene/trial) covers this wall alone, menu included,
        // until it expires or the room starts something else.
        io.github.bogdanr.polyorama.agent.scene.ScenePreview.follow("${s.overlay}|${s.scene}|${s.sceneT0}")
        val sceneTrial = io.github.bogdanr.polyorama.agent.scene.ScenePreview.active(showMs())
        val menuHere = sceneTrial == null && !setupOn && !showStatus && !lightOn && !picking && menuOpen && (activeMe || !clustered)
        // Panorama: once the focus rests on an item, the other walls show it (no preview while
        // moving across the moods, so they don't flicker).
        val layout = v.layout
        val focusedId = if (s.bar) null else layout.item(s.page, s.focusOn(s.page))
        val rest = showMs() - s.appliedMs
        val previewing = clustered && !activeMe && menuOpen && !setupOn && !picking &&
            prefs.display == LauncherPrefs.Display.PANORAMA && focusedId != null &&
            io.github.bogdanr.polyorama.core.catalog.Catalog.face(focusedId) != null && focusedId !in layout.off
        if (previewing && rest < PREVIEW_MS) handler.postDelayed(::render, PREVIEW_MS - rest + 30)
        val preview = if (previewing && rest >= PREVIEW_MS) focusedId else null

        menu.accent = Design.wall(me)
        menu.wallName = prefs.name
        // Members of the cluster (cluster plan C2), not the old hand-written peers list.
        val peers = cluster?.peerSource?.invoke() ?: emptyList()
        val walls = peers.size + 1
        menu.dots = if (peers.isEmpty()) emptyList() else (0 until walls).map { w ->
            when (w) { v.active -> Design.wall(w); in v.live -> Design.DIM; else -> 0 }
        }
        // Same alarm state as the API and Home Assistant (Telemetry, with hysteresis).
        val snap = AgentService.instance?.telemetry?.snapshot
        menu.alert = if (snap != null) {
            if (snap.alarm == TempAlarm.Level.CRITICAL) "SoC ${maxOf(snap.cpuMc, snap.gpuMc) / 1000} °C" else null
        } else {
            val soc = maxOf(Sys.milliC(Sys.T_CPU), Sys.milliC(Sys.T_GPU)) / 1000
            if (soc >= 85) "SoC $soc °C" else null
        }
        val hint = clustered && activeMe
        if (hint != menu.wallHint) { menu.wallHint = hint; menu.invalidate() }

        if (menuHere) {
            if (rowsFor !== layout) {
                // A new layout (bar moved, apps, floor, camera) or language: cards built again.
                rowsFor = layout
                menu.rows = Tiles.rows(this, prefs, layout)
                menu.layout = layout
                menu.reset()
            }
            menu.visibility = View.VISIBLE
            menu.show(s.page, s.focusOn(s.page), s.bar && !layout.bar.vertical, pointed = s.appliedKey == null)
            // While the wall shows its number, the menu stays out (render() runs every tick).
            menu.fadeTo(if (SystemClock.uptimeMillis() < identifyUntil) 0f else 1f)
        } else {
            menu.visibility = View.INVISIBLE
        }
        netRender() // the menu may take the corner hint over (or give it back)

        // Idle content where the menu isn't shown (or behind the "Ambient" tile).
        idle.wall = me
        idle.walls = walls
        idle.setupRotation = placement?.rotation ?: 0
        idle.setup = if (setupFocus == null) null else {
            val spot = room?.mySpot()
            val where = spot?.let { getString(surfaceName(it.surface)) } ?: ""
            val shape = getString(if (spot?.vertical == true) R.string.room_vertical else R.string.room_horizontal)
            IdleView.SetupTag(me + 1, getString(R.string.room_tag, where, shape),
                moving = setupFocus == AgentService.instance?.store?.unitId, hint = null)
        }
        idle.wallName = prefs.name
        idle.picker = picking
        idle.pickOverApp = picking && !s.menu
        idle.pickWalls = v.live
        idle.pick = s.pick
        idle.pickFrom = v.active
        // The previewed or running item decides what the other walls show (menu plan v6).
        val ambientAsked = preview == null && s.overlay == Overlay.AMBIENT
        // A scene on trial here (POST /api/scene/trial) wins over the shared state on this wall.
        val shownDef = sceneTrial?.def ?: if (preview != null) Scenes.byId(preview) else sceneDef
        // The empty room (Stop, Back, idle) shows Travellers (plan travellers v1), whatever idle
        // walls are set to. The setting only decides what the other walls show while the menu
        // is open over an empty room.
        val idleMode = if (ambientAsked) LauncherPrefs.Idle.AMBIENT else prefs.idle
        val showIdle = !menuHere && !showStatus && ((shownDef == null && (!lightOn || preview != null)) || setupOn)
        val travellers = showIdle && !picking && !setupOn && idleMode == LauncherPrefs.Idle.AMBIENT
        idle.showClock = showIdle && !picking && !setupOn && idleMode == LauncherPrefs.Idle.CLOCK
        // "Lamp off" idle (lamp failsafes v1): an idle black wall needs no light; the lamp goes off ([Lamp.blackIdle]).
        val blackIdle = showIdle && !picking && !setupOn && idleMode == LauncherPrefs.Idle.BLACK
        AgentService.instance?.lamp?.blackIdle(blackIdle)
        // What the room's light meter may measure through (plan lamp-light-gate v2): the menu covers the
        // scene (black around one row of cards), the clock and the black idle are dark by design; a
        // drawn picture is judged by its meter ([WallScreen]); setup, status and the picker never count.
        // Only while the launcher is in front: a render in the background says nothing about the wall.
        if (current === this) WallScreen.kind(when {
            setupOn || showStatus || picking || ColourTestOverlay.showing != null -> ScreenLight.Kind.OTHER
            menuHere -> ScreenLight.Kind.MENU
            idle.showClock -> ScreenLight.Kind.CLOCK
            blackIdle -> ScreenLight.Kind.BLACK
            else -> ScreenLight.Kind.DRAWN
        })
        idle.invalidate()
        CrashLog.context = "${s.overlay.name.lowercase()}:${s.scene}"
        // VMS-1 plays only while it is what the room runs: Home stops it on every wall at once, and the menu's
        // preview of it on the other walls is a still picture.
        (sceneTrial?.def ?: sceneDef)?.id.let { id -> io.github.bogdanr.polyorama.agent.vms.VmsHost.live(Scenes.isVms(id), sampler = id == Scenes.SAMPLER.id) }
        // A scene that fails to start must not take the launcher down (and with it every unit
        // sharing the state): record it, stop it, keep the menu.
        try {
            // The menu (active wall) or the picker's numbers (every wall) are in the launcher
            // window, under the scene surface: the scene steps aside while they show.
            renderScene(s, shownDef, activeMe || !clustered, walls, preview != null, covered = menuHere || picking, ambient = travellers)
            // Music visuals (M1.2): their own screen, on every wall where nothing else covers it.
            // The other walls keep it while the menu is open on the active wall, also while the
            // focus rests on its own tile (a "preview" of what already runs).
            musicScreen(sceneDef == Scenes.MUSIC && sceneTrial == null && (preview == null || preview == io.github.bogdanr.polyorama.core.catalog.Catalog.MUSIC) && !menuHere &&
                !picking && !setupOn && !showStatus && !lightOn && !recreating && ShapePreview.active(showMs()) == null &&
                io.github.bogdanr.polyorama.agent.launcher.PongActivity.current == null &&
                io.github.bogdanr.polyorama.agent.launcher.FightActivity.current == null &&
                io.github.bogdanr.polyorama.agent.launcher.DuckActivity.current == null &&
                io.github.bogdanr.polyorama.agent.launcher.HoopsActivity.current == null &&
                io.github.bogdanr.polyorama.agent.launcher.PaintActivity.current == null &&
                io.github.bogdanr.polyorama.agent.sport.SportActivity.current == null &&
                io.github.bogdanr.polyorama.agent.instrument.InstrumentActivity.current == null)
        } catch (e: Exception) {
            CrashLog.caught("scene ${shownDef?.id}", e)
            runCatching { scene.stop() }
            if (preview != null) return
            c.stopScene()
            menu.flash(getString(R.string.flash_cannot_open))
        }

        // The focus left this wall, or arrived: a streak of light across the seam.
        if (clustered && lastActive >= 0 && v.active >= 0 && v.active != lastActive) {
            if (lastActive == me) {
                val right = v.active > me
                comet.fly(Design.W / 2, if (right) Design.W + 420f else -420f, 410f, Design.wall(v.active))
            } else if (v.active == me) {
                val fromRight = lastActive > me
                comet.fly(if (fromRight) Design.W + 420f else -420f, Design.W / 2, 410f, Design.wall(me))
            }
        }
        lastActive = v.active
        updateClock()
    }

    private var musicLaunchedAt = 0L

    /**
     * Open or close the music visuals screen on this wall (plan kinect-instruments-v5 M1.2). It
     * follows the shared state like a scene: not through [external], so the overlay stays SCENE
     * and the other walls keep playing. Back on that screen opens the menu, which closes it here.
     */
    private fun musicScreen(wanted: Boolean) {
        // A Kinect calibration draws on this activity's body layer: the music screen would hide it.
        val want = wanted && AgentService.instance?.kinectFx?.calibrating != true
        val open = io.github.bogdanr.polyorama.agent.launcher.MusicActivity.current
        if (!want) {
            if (open != null && !open.isFinishing) open.finish()
            musicLaunchedAt = 0L
            return
        }
        if (open != null && !open.isFinishing) return
        val now = SystemClock.uptimeMillis()
        if (musicLaunchedAt != 0L && now - musicLaunchedAt < 3000) return // starting already
        musicLaunchedAt = now
        try {
            startActivity(Intent(this, io.github.bogdanr.polyorama.agent.launcher.MusicActivity::class.java))
        } catch (e: Exception) {
            CrashLog.caught("music screen", e)
        }
    }

    /** The snap where this projector's picture really is in the room (room plan v7, E4). */
    private fun placed(s: SceneSnap): SceneSnap =
        s.at(try { AgentService.instance?.roomOrNull?.placement() } catch (e: Exception) { null })

    /** Room setup is open: the walls show their tags, no scene. */
    private var setupOn = false

    private fun surfaceName(s: io.github.bogdanr.polyorama.core.room.Surface) = when (s) {
        io.github.bogdanr.polyorama.core.room.Surface.LEFT -> R.string.room_s_left
        io.github.bogdanr.polyorama.core.room.Surface.FRONT -> R.string.room_s_front
        io.github.bogdanr.polyorama.core.room.Surface.RIGHT -> R.string.room_s_right
        io.github.bogdanr.polyorama.core.room.Surface.BACK -> R.string.room_s_back
        io.github.bogdanr.polyorama.core.room.Surface.CEILING -> R.string.room_s_ceiling
        io.github.bogdanr.polyorama.core.room.Surface.FLOOR -> R.string.room_s_floor
    }

    /**
     * The running scene on this wall's slice of the world (art plan v3), and the settings strip
     * on the active wall. Settings are remembered on every unit for the next start.
     */
    private fun renderScene(
        s: UiState, def: io.github.bogdanr.polyorama.core.scene.SceneDef?, activeMe: Boolean, walls: Int,
        preview: Boolean = false, covered: Boolean = false, ambient: Boolean = false,
    ) {
        val me = prefs.wall
        val wallsN = maxOf(walls, me + 1)
        if (setupOn) {
            // Advanced alignment (room plan v8 A5.2): every projector shows the grid through its
            // own warp, so a drag on the phone moves lines on the real wall.
            val aligning = try { AgentService.instance?.roomOrNull?.aligning() == true } catch (e: Exception) { false }
            if (aligning) {
                scene.play(placed(SceneSnap(null, 0L, 0L, emptyList(), me, wallsN, pattern = Design.wall(me) or 0xFF000000.toInt())))
                stripWindow(false)
                sceneShown = 0L
                return
            }
            // Setup tags need the wall: the scene steps aside and comes back when setup closes.
            scene.stop()
            stripWindow(false)
            sceneShown = 0L
            return
        }
        // A shape on trial (plan light-shapes v2, S2): this wall only, over whatever runs, until it ends.
        ShapePreview.active(showMs())?.let { t ->
            scene.play(placed(SceneSnap(null, 0L, t.t0Ms, emptyList(), me, wallsN, light = t.light, trial = t)))
            stripWindow(false)
            sceneShown = 0L
            lampSnap = null
            return
        }
        // The adult scenes (adult plan v2): drawn on the GPU in the scene surface ([AdultDraw]). On a
        // unit that is locked (rebooted) while another runs one, the draw shows black.
        val trial = io.github.bogdanr.polyorama.agent.scene.ScenePreview.active(showMs())
        val adultDef = trial?.def?.takeIf { it.adult } ?: if (trial == null) def?.takeIf { it.adult } else null
        if (adultDef != null && !recreating) {
            adultFrame = true
            val hub = AgentService.instance?.adultOrNull
            val params = when {
                trial != null -> trial.params
                preview -> scenePrefs.params(adultDef)
                else -> adultDef.normalize(s.params)
            }
            if (trial == null && !preview && hub?.unlocked == true) scenePrefs.save(adultDef, params)
            lampSnap = null
            val snap = placed(when {
                trial != null -> SceneSnap(adultDef, trial.seed, trial.t0Ms, params, me, wallsN)
                preview -> SceneSnap(adultDef, 0L, s.appliedMs, params, me, wallsN)
                else -> SceneSnap(adultDef, s.seed, s.sceneT0, params, me, wallsN)
            })
            if (covered) scene.cover(snap) else scene.play(snap)
            if (trial != null || preview || covered || hub?.unlocked != true) {
                stripWindow(false)
                sceneShown = 0L
                return
            }
            strip.def = adultDef
            strip.params = params
            strip.selected = if (activeMe) s.strip else -1
            strip.accent = Design.wall(me)
            strip.walls = wallsN
            strip.noWhite = false
            if (sceneShown != s.sceneT0) {
                sceneShown = s.sceneT0
                if (activeMe) { strip.hint(HINT_MS); handler.postDelayed(::render, HINT_MS + 100) }
            }
            stripWindow(activeMe && !s.menu && strip.wanted())
            strip.invalidate()
            return
        }
        // A scene on trial (POST /api/scene/trial): this wall only, no strip, nothing shared.
        io.github.bogdanr.polyorama.agent.scene.ScenePreview.active(showMs())?.let { t ->
            scene.play(if (io.github.bogdanr.polyorama.agent.scene.ScenePreview.solo) SceneSnap(t.def, t.seed, t.t0Ms, t.params, 0, 1)
                else placed(SceneSnap(t.def, t.seed, t.t0Ms, t.params, me, wallsN)))
            stripWindow(false)
            sceneShown = 0L
            lampSnap = null
            return
        }
        // The empty room (plan travellers v1): Travellers with their remembered settings, on one
        // timeline since show time 0, so Stop, Back and the menu never restart them. No strip.
        if (ambient && def == null && !recreating) {
            val t = Scenes.TRAVELLERS
            val snap = placed(SceneSnap(t, AMBIENT_SEED, 0L, scenePrefs.params(t), me, wallsN))
            if (covered) scene.cover(snap) else scene.play(snap)
            stripWindow(false)
            sceneShown = 0L
            lampSnap = null
            return
        }
        // A preview (menu plan v6): the focused item with its remembered settings, on this wall's
        // slice of the room, from the moment the focus came to rest; no strip, nothing saved.
        // Music visuals have no SceneView picture: the music screen covers the wall ([musicScreen]),
        // a preview of the tile shows the idle field.
        if (def == Scenes.MUSIC) {
            scene.stop()
            stripWindow(false)
            sceneShown = 0L
            lampSnap = null
            if (!preview) scenePrefs.save(def, def.normalize(s.params))
            return
        }
        if (preview && def != null) {
            // Ferestre: the place it would start in now; it changes with the hour at most, not with every focus.
            if (def.id == Scenes.WINDOWS.id) io.github.bogdanr.polyorama.agent.windows.WindowsStore.run(showMs() / 3_600_000L * 3_600_000L)
            scene.play(placed(SceneSnap(def, scenePrefs.seedFor(def, 0L), s.appliedMs, scenePrefs.params(def), me, wallsN)))
            stripWindow(false)
            sceneShown = 0L
            lampSnap = null
            return
        }
        if (preview) {
            scene.stop()
            stripWindow(false)
            sceneShown = 0L
            return
        }
        // The lamp (plan light-fixtures v3): a shaped light, or a light-capable scene as its content.
        if (s.overlay == Overlay.LIGHT) {
            val content = if (s.light.content.isNotEmpty()) Scenes.byId(s.light.content) else null
            val snap = if (content == null) {
                SceneSnap(null, 0L, s.lightT0, emptyList(), me, wallsN, light = s.light)
            } else {
                // The lamp's own look (cluster settings lamp_*: brightest by default), the same on
                // every wall; the show's remembered settings stay untouched.
                val svc = AgentService.instance
                val params = Scenes.lampParams(content) { k -> svc?.settings?.effective(k) }
                SceneSnap(content, s.lightT0, s.lightT0, params, me, wallsN, light = s.light)
            }
            lampSnap = snap
            scene.play(placed(snap))
            stripWindow(false)
            sceneShown = 0L
            return
        }
        // Switched off (plan light-fixtures v7, 5.2): the same lamp, same timeline, fades out over
        // fade_ms on every wall, then the menu shows. A key press switches off with lightT0 = 0: at once.
        val last = lampSnap
        val now = showMs()
        if (s.overlay == Overlay.MENU && last != null &&
            Transition.fadingOut(s.light.on, s.light.fadeMs, s.lightT0, now)) {
            scene.play(placed(SceneSnap(last.def, last.seed, last.t0Ms, last.params, me, wallsN, light = s.light, lampT0Ms = s.lightT0)))
            stripWindow(false)
            sceneShown = 0L
            handler.postDelayed(::render, s.lightT0 + s.light.fadeMs - now + 50)
            return
        }
        lampSnap = null
        if (def == null || recreating) {
            scene.stop()
            stripWindow(false)
            sceneShown = 0L
            return
        }
        val params = def.normalize(s.params)
        scenePrefs.save(def, params)
        if (!preview) glassesToRoom(def, params, s.strip, activeMe)
        // Archaeology: this wall's own artefact (ArchWalls); the strip keeps the active wall's.
        // A calibration of 3D glasses: what a wall may have for itself is drawn as this wall has it.
        val shown = if (def.id == io.github.bogdanr.polyorama.core.scene.Scenes.ARCHEOLOGY.id)
            io.github.bogdanr.polyorama.core.archeology.ArchWalls.paramsFor(params, s.picks, me)
        else if (!activeMe && !preview) AgentService.instance?.let { svc -> io.github.bogdanr.polyorama.core.stereo.Glasses.forWall(def, params) { svc.settings.effective(it) } } ?: params
        else params
        // Ferestre: a wall with no window of its own is dark (owner 2026-12-12: "Pereții fără fereastră trebuie să fie opriți").
        if (def.id == Scenes.WINDOWS.id) io.github.bogdanr.polyorama.agent.windows.WindowsStore.run(s.sceneT0)
        val blank = def.id == io.github.bogdanr.polyorama.core.windows.Windows.SCENE && io.github.bogdanr.polyorama.agent.windows.WindowsStore.here().isEmpty()
        val snap = placed(SceneSnap(def, s.seed, s.sceneT0, shown, me, wallsN, pace = s.pace, blank = blank))
        // The menu is open on this wall over what runs: the scene surface is above the launcher
        // window, so it steps aside (sound on) until Back/OK closes the menu.
        if (covered) {
            scene.cover(snap)
            stripWindow(false)
            return
        }
        scene.play(snap)
        strip.def = def
        // This wall's artefact: the same as the state's once it writes (a wall that just became
        // active by another one dropping out shows its own before its first press).
        strip.params = shown
        strip.selected = if (activeMe) s.strip else -1
        strip.accent = Design.wall(me)
        strip.walls = wallsN
        strip.noWhite = def.id in Scenes.FOR_CHROMADEPTH
        if (sceneShown != s.sceneT0) {
            sceneShown = s.sceneT0
            if (activeMe) {
                strip.hint(HINT_MS)
                handler.postDelayed(::render, HINT_MS + 100) // the hint ends: drop its window
            }
        }
        stripWindow(activeMe && !s.menu && strip.wanted())
        strip.invalidate()
    }

    /** The calibration and its params [glassesToRoom] saw last. */
    private var glassesSeen: Pair<String, List<Int>>? = null
    /** The calibration this wall had the strip of when [glassesToRoom] last looked. */
    private var glassesMine: String? = null

    /**
     * A calibration of 3D glasses on the strip (plan 3d-glasses v1): the active wall writes the value
     * the strip just moved into the room's settings, so every 3D scene draws for the pair just found.
     * Only a strip press ([Glasses.pressed]): a value changed in Settings reaches the scene through
     * the room and is never written back.
     *
     * What a wall may have for itself (its light, its reach: [Glasses.PER_WALL]) is written to this
     * wall alone. So when the remote comes to this wall ([active] turns true), the strip is first
     * turned to this wall's values; until that arrives the strip still has the wall the remote left,
     * which is why every wall keeps looking ([glassesSeen]) while only the active one writes: the
     * turn is then seen as a change to what this wall already has, and writes nothing.
     */
    private fun glassesToRoom(def: io.github.bogdanr.polyorama.core.scene.SceneDef, params: List<Int>, strip: Int, active: Boolean) {
        val G = io.github.bogdanr.polyorama.core.stereo.Glasses
        if (G.binding(def.id) == null) { glassesSeen = null; glassesMine = null; return }
        val before = glassesSeen?.takeIf { it.first == def.id }?.second
        glassesSeen = def.id to params
        val came = active && glassesMine != def.id
        glassesMine = if (active) def.id else null
        val svc = AgentService.instance ?: return
        if (!active) return
        if (came) {
            val mine = G.forWall(def, params) { svc.settings.effective(it) }
            if (mine != params) thread(name = "glasses") {
                try { svc.cluster.setSceneParams(def, mine) } catch (e: Exception) { AgentLog.add("glasses: ${e.message}") }
            }
            return
        }
        val (key, v) = G.pressed(def, before, params, strip) { svc.settings.effective(it) } ?: return
        thread(name = "glasses") {
            svc.settings.set(mapOf(G.written(key) to v), UnitSettings.GLASSES_STRIP).error?.let { AgentLog.add("glasses: $it") }
        }
    }

    private var stripShown = false

    /**
     * The settings strip as a small sub-panel window over the bottom of the wall, only while it
     * draws something: an extra layer costs SurfaceFlinger a GPU blend on every scene frame.
     */
    private fun stripWindow(show: Boolean) {
        if (show == stripShown) return
        if (show) {
            val token = window.decorView.windowToken ?: return
            val h = (resources.displayMetrics.heightPixels * SceneStripView.HEIGHT / Design.H).toInt()
            val lp = WindowManager.LayoutParams(
                MATCH_PARENT, h, WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM
                this.token = token
                title = "Polyorama scene settings"
            }
            windowManager.addView(strip, lp)
        } else {
            windowManager.removeViewImmediate(strip)
        }
        stripShown = show
    }

    private val minute = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 15_000)
        }
    }

    private var clockMinute = Long.MIN_VALUE
    private var clockTz: String? = null
    private var clockLoc: Locale? = null

    private fun updateClock() {
        // Called on every render (15 a second with a busy room): nothing to do inside the same
        // minute (snappy plan v1: a time zone and two formatters per call showed up in main-thread stalls).
        val ms = showMs()
        val tzId = prefs.tz
        val locNow = L10n.locale(this)
        val minute = ms / 60_000L
        if (minute == clockMinute && tzId == clockTz && locNow == clockLoc && menu.clock.isNotEmpty()) return
        clockMinute = minute; clockTz = tzId; clockLoc = locNow
        val now = Date(ms)
        val tz = java.util.TimeZone.getTimeZone(tzId)
        val hm = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }.format(now)
        if (hm == menu.clock) return // redraw once a minute, not on every cluster tick
        menu.clock = hm
        val loc = L10n.locale(this) // "Monday, October 12" / "luni, 12 octombrie"
        menu.date = SimpleDateFormat(DateFormat.getBestDateTimePattern(loc, "EEEEdMMMM"), loc).apply { timeZone = tz }.format(now)
        idle.clock = hm
        menu.invalidate()
    }

    /**
     * Wake sweep: a line of light runs across the walls one after the other, from a shared time
     * (next whole second + 0.4 s, then 0.35 s per wall), so the walls chain without talking.
     */
    private fun wakeSweep() {
        val now = showMs()
        val start = ((now + 400) / 1000 + 1) * 1000 + prefs.wall * 350L
        comet.fly(-420f, Design.W + 420f, Design.H / 2, Design.wall(prefs.wall), delayMs = start - now, ms = 700)
    }

    /**
     * A catalogue effect (plan web-ui W3.1) on this wall, [delayMs] from now. Group calls give
     * every wall the same start; sweep and comet then chain from wall to wall like the wake sweep.
     */
    fun effect(id: String, delayMs: Long) {
        val chain = delayMs + prefs.wall * 350L
        val accent = Design.wall(prefs.wall)
        when (id) {
            io.github.bogdanr.polyorama.core.actions.Actions.SWEEP ->
                comet.fly(-420f, Design.W + 420f, Design.H / 2, accent, delayMs = chain, ms = 700)
            io.github.bogdanr.polyorama.core.actions.Actions.COMET ->
                comet.fly(-420f, Design.W + 420f, Design.H * 0.28f, accent, delayMs = chain)
            io.github.bogdanr.polyorama.core.actions.Actions.FLASH -> comet.pulse(accent, delayMs)
        }
    }

    fun identify() {
        val ip = AgentService.instance?.ipv4() ?: "?"
        idle.identify("${prefs.wall + 1}", "${prefs.name}  ·  $ip")
        // Through fadeTo: a bare animate() left its target at 1, so render() never faded the
        // menu back in and the wall stayed black after Identify.
        identifyUntil = SystemClock.uptimeMillis() + 6000
        render()
        handler.postDelayed({ render() }, 6100)
    }

    /** Pairing code for a new API client (plan web-ui v2 W12), big on the wall like Identify. */
    fun showCode(code: String, label: String, ms: Long) {
        idle.identify(code, label, ms)
        identifyUntil = SystemClock.uptimeMillis() + ms
        render()
        handler.postDelayed({ render() }, ms + 100)
        // The idle view only draws while it is the visible layer; a running scene covers it. The
        // phone's first setup reads this code, so it must show over anything (phone-remote S1.6).
        codeOverlay(code, label, ms)
    }

    private var codeDialog: Dialog? = null

    /**
     * The pairing card must be readable over a running scene. A sub-panel window sits *below* the
     * parent window and therefore below the scene surface (the scene drew over the card), so this
     * is a dialog: a separate top-level window, above everything the activity shows.
     */
    private fun codeOverlay(code: String, label: String, ms: Long) {
        hideCodeOverlay()
        val v = TextView(this).apply {
            text = "$code\n$label"
            setTextColor(Design.TEXT)
            textSize = 34f
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(90, 60, 90, 60)
            // A black card is invisible over a dark scene, so it carries a hairline in the wall's
            // accent: the card reads as a card on any content.
            background = GradientDrawable().apply {
                cornerRadius = 28f
                // Fully opaque: even 2 % transparency let the scene's own start hint
                // ("Gathering the photos…") show through the code.
                setColor(Color.BLACK)
                setStroke(3, Design.wall(prefs.wall))
            }
        }
        // A fixed width: a wrap-content dialog is as narrow as the platform likes and the label
        // broke onto a second line ("Polyorama ·" / "Pixel").
        val cardW = (resources.displayMetrics.widthPixels * 0.62f).toInt()
        try {
            val d = Dialog(this, android.R.style.Theme_Translucent_NoTitleBar)
            d.setContentView(v)
            d.setCancelable(false)
            d.window?.apply {
                setFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                )
                setDimAmount(0f)
                setGravity(Gravity.CENTER)
                setLayout(cardW, WRAP_CONTENT)
            }
            d.show()
            codeDialog = d
            handler.postDelayed({ if (codeDialog === d) hideCodeOverlay() }, ms)
        } catch (e: Exception) {
            AgentLog.add("auth: pairing card: ${e.message}")
        }
    }

    private fun hideCodeOverlay() {
        val d = codeDialog ?: return
        codeDialog = null
        try { d.dismiss() } catch (e: Exception) { /* gone */ }
    }

    // ---- Bluetooth card (Bluetooth devices plan v1, BT3) --------------------------------------------

    /**
     * Pairing started from a phone or the web shows on the wall it pairs to, so the person holding
     * the speaker sees which projector got it; later a pad or a speaker coming and going. Same
     * window as the phone code (readable over a scene), smaller, at the bottom.
     */
    private val btWall: (io.github.bogdanr.polyorama.agent.bluetooth.Bt.Dev, String) -> Unit = { d, what ->
        val (text, ms) = when {
            // A keyboard's pairing code (keyboard plan KB1): typed on the keyboard, then Enter. Android's own
            // prompt is a notification the walls never show, so this card is the only place it is seen.
            what.startsWith("code:") -> btCode(d.name, what.removePrefix("code:")) to 90_000L
            what == "paired" && d.kind == io.github.bogdanr.polyorama.core.bluetooth.BtKind.KEYBOARD ->
                getString(R.string.bt_wall_paired_key, d.name) to 12_000L
            what == "bonding" -> getString(R.string.bt_wall_pairing, d.name) to 45_000L
            what == "connecting" -> getString(R.string.bt_wall_connecting, d.name) to 20_000L
            what == "connected" || what == "up" -> getString(R.string.bt_wall_connected, d.name) to 4_000L
            what == "paired" -> getString(R.string.bt_wall_paired, d.name) to 8_000L
            what == "down" -> getString(R.string.bt_wall_gone, d.name) to 4_000L
            what.startsWith("failed") -> getString(R.string.bt_wall_failed, d.name) to 6_000L
            else -> null to 0L
        }
        if (text != null) handler.post { btCard(text, ms) }
    }

    private var btDialog: Dialog? = null

    /** "Type 482913 on K380, then Enter", the digits twice the size and spaced, so they read from the sofa. */
    private fun btCode(name: String, code: String): CharSequence {
        val spaced = code.toCharArray().joinToString("\u2009")
        val text = getString(R.string.bt_wall_code, name, spaced)
        val at = text.indexOf(spaced)
        return android.text.SpannableString(text).apply {
            if (at >= 0) {
                setSpan(android.text.style.RelativeSizeSpan(2f), at, at + spaced.length, 0)
                setSpan(android.text.style.StyleSpan(Typeface.BOLD), at, at + spaced.length, 0)
            }
        }
    }

    private fun btCard(text: CharSequence, ms: Long) {
        hideBtCard()
        val v = TextView(this).apply {
            this.text = text
            setTextColor(Design.TEXT)
            textSize = 22f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(60, 34, 60, 34)
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(Color.BLACK)
                setStroke(3, Design.wall(prefs.wall))
            }
        }
        try {
            val d = Dialog(this, android.R.style.Theme_Translucent_NoTitleBar)
            d.setContentView(v)
            d.setCancelable(false)
            d.window?.apply {
                val f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                setFlags(f, f)
                setDimAmount(0f)
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                attributes = attributes.apply { y = (resources.displayMetrics.heightPixels * 0.08f).toInt() }
                setLayout(WRAP_CONTENT, WRAP_CONTENT)
            }
            d.show()
            btDialog = d
            handler.postDelayed({ if (btDialog === d) hideBtCard() }, ms)
        } catch (e: Exception) {
            AgentLog.add("bt: wall card: ${e.message}")
        }
    }

    private fun hideBtCard() {
        val d = btDialog ?: return
        btDialog = null
        try { d.dismiss() } catch (e: Exception) { /* gone */ }
    }

    private var identifyUntil = 0L

    // ---- Tiles ---------------------------------------------------------------------------------

    private fun perform(e: Effect) {
        when (e) {
            is Effect.Settings -> external(settingsIntent())
            is Effect.Activate -> menu.rows.getOrNull(e.page)?.getOrNull(e.card)?.let { act(it) }
            is Effect.Start -> startItem(e.id)
            is Effect.SceneKey -> {
                if (Scenes.isVms(e.scene)) io.github.bogdanr.polyorama.agent.vms.VmsHost.key(e.key, e.repeat)
                else if (e.scene == Scenes.WINDOWS.id) {
                    AgentService.instance?.let { svc ->
                        thread(name = "windows-key") {
                            val http = io.github.bogdanr.polyorama.agent.windows.WindowsHttp(svc)
                            when (e.key) { Key.UP -> http.step(1, "remote"); Key.DOWN -> http.step(-1, "remote"); else -> http.open("toggle", emptyMap(), "remote") }
                        }
                    }
                } else io.github.bogdanr.polyorama.agent.archeology.ArchInput.key(e.key, e.repeat)
                scene.wake() // the still artefact draws 5 frames a second: start the turn at once
            }
        }
    }

    /**
     * A catalogue item (menu plan v6): a scene, the ambient field, Pong or the music visuals. One
     * way in for the wall, the phone, the web UI and HA (phone-remote plan v2, S1.1): [CatalogRunner]
     * starts it on every wall. A press here is not quiet: the menu closes, as it always did.
     */
    private fun startItem(id: String) {
        CrashLog.safeMode = false // someone chose something: back to normal
        val svc = AgentService.instance ?: return
        if (id == io.github.bogdanr.polyorama.core.catalog.Catalog.PONG && !svc.pong.hasCamera()) {
            // On the wall that has the camera (plan kinect-pong-game v4): a network call, off the main thread.
            thread(name = "pong-elsewhere") {
                val r = svc.catalog.start(id, who = "remote", quiet = false)
                handler.post {
                    menu.flash(if (r.wall != null) getString(R.string.pong_on_wall, r.wall + 1) else getString(R.string.card_needs_camera))
                }
            }
            return
        }
        val r = svc.catalog.start(id, who = "remote", quiet = false)
        when {
            r.ok -> Unit
            id == io.github.bogdanr.polyorama.core.catalog.Catalog.PONG || id == io.github.bogdanr.polyorama.core.catalog.Catalog.FIGHT ||
                id == io.github.bogdanr.polyorama.core.catalog.Catalog.PAINT || id == io.github.bogdanr.polyorama.core.catalog.Catalog.DUCK || id == io.github.bogdanr.polyorama.core.catalog.Catalog.HOOPS || id == io.github.bogdanr.polyorama.core.catalog.Catalog.SPORT ->
                menu.flash(getString(R.string.card_needs_camera))
            else -> menu.flash(getString(R.string.flash_cannot_open))
        }
    }

    /** The game screen in front of the launcher, on this wall (also `POST /api/games/pong?action=open`). */
    fun openPong() {
        // The launcher's own music screen may be the screen in front: the game takes the wall.
        io.github.bogdanr.polyorama.agent.launcher.MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        external(Intent(this, io.github.bogdanr.polyorama.agent.launcher.PongActivity::class.java))
    }

    private fun act(card: Tiles.Card) {
        when (card.action) {
            Tiles.Action.ITEM -> when {
                // Pong also starts from a wall without the camera: on the wall that has it (plan v4 4.2).
                card.id == io.github.bogdanr.polyorama.core.catalog.Catalog.PONG -> startItem(card.id)
                card.off -> menu.flash(card.hint)
                else -> startItem(card.id)
            }
            Tiles.Action.APP_SLOT -> openSlot(card.slot)
            Tiles.Action.ADD_APP -> external(Intent(this, AppPickerActivity::class.java).putExtra(AppPickerActivity.EXTRA_SLOT, prefs.apps.size))
            Tiles.Action.LIGHT -> external(Intent(this, io.github.bogdanr.polyorama.agent.launcher.LightActivity::class.java))
            Tiles.Action.VIDEO -> menu.flash(getString(R.string.flash_video_soon))
            Tiles.Action.DISCOVER -> external(Intent(this, io.github.bogdanr.polyorama.agent.launcher.DiscoverActivity::class.java))
            Tiles.Action.SYSTEM -> external(settingsIntent())
        }
    }

    /** An action picked on the System screen (standby, wake, geometry, identify, status). */
    private fun runSystem(id: String) {
        when (id) {
            SYS_STANDBY_WALL -> standbySelf()
            // Group actions (cluster plan C4.4): the same path as the web UI / HA group calls, i.e.
            // ActionRunner.runAll -> signed calls to every member, shared start, PowerPolicy on each.
            SYS_STANDBY_ALL -> {
                menu.flash(getString(R.string.flash_standby_all))
                thread(name = "standby-all") {
                    // Peers first; this wall last (it goes dark).
                    val skipped = groupRun(Actions.STANDBY, self = false).filter { !it.second.ok }.map { it.first }
                    handler.post {
                        if (skipped.isNotEmpty()) menu.flash(getString(R.string.flash_standby_skipped, skipped.joinToString(", ")), 6000)
                        standbySelf()
                    }
                }
            }
            SYS_WAKE_ALL -> {
                menu.flash(getString(R.string.flash_wake_all))
                thread(name = "wake-all") { groupRun(Actions.WAKE, self = false) }
            }
            SYS_GEOMETRY -> openGeometry()
            SYS_IDENTIFY -> thread(name = "identify") { groupRun(Actions.IDENTIFY, self = true) }
            SYS_COLOUR_TEST -> thread(name = "colour-test") { AgentService.instance?.colourTestRoom() }
            SYS_STATUS -> cluster?.setOverlay(Overlay.STATUS)
            SYS_ADULT -> {
                val hub = AgentService.instance?.adultOrNull ?: return
                if (hub.unlocked) {
                    thread(name = "adult-gate") {
                        hub.setUnlocked(false, "remote", fromPeer = false)
                        handler.post { menu.flash(getString(R.string.flash_adult_locked)) }
                    }
                    return
                }
                // Adult lock plan v3: the PIN on the wall too (the first one chosen here sets it).
                io.github.bogdanr.polyorama.agent.launcher.PinPad(this, Design.wall(prefs.wall), create = !hub.pinSet) { pin, done ->
                    thread(name = "adult-gate") {
                        val why = hub.unlockWithPin(pin, "remote")
                        handler.post {
                            done(why?.let(::pinMessage))
                            if (why == null) menu.flash(getString(R.string.adult_unlock_hint))
                        }
                    }
                }.show()
            }
        }
    }

    /** What a refused 18+ PIN says on the wall ([io.github.bogdanr.polyorama.agent.adult.AdultHub.unlockWithPin]). */
    private fun pinMessage(why: String): String = when {
        why == "pin_wrong" -> getString(R.string.pin_wrong)
        why.startsWith("pin_wait:") -> getString(R.string.pin_wait, why.removePrefix("pin_wait:").toIntOrNull() ?: 60)
        why == "pin_format" -> getString(R.string.pin_hint)
        else -> why
    }

    /** A catalogue action on every member, by the person at the remote (exempt from automation limits). */
    private fun groupRun(id: String, self: Boolean): List<Pair<String, ActionRunner.Result>> {
        val svc = AgentService.instance ?: return emptyList()
        val (r, err) = Actions.resolve(id, emptyMap())
        if (r == null) { AgentLog.add("launcher $id: $err"); return emptyList() }
        val res = svc.actions.runAll(r, exempt = true, who = "remote", self = self)
        for ((u, x) in res) if (!x.ok) AgentLog.add("launcher $id on ${svc.store.member(u)?.name ?: u}: ${x.result}")
        return res.map { (u, x) -> (svc.store.member(u)?.name ?: u) to x }
    }

    /** The OEM keystone / projection screen (cluster plan C5.3; also the `geometry` action). */
    fun openGeometry() = external(Intent("action.htcsettings.prjsettings"), Intent(Settings.ACTION_SETTINGS))

    /** Standby only when the agent can guard it (standby plan v3 1.3): otherwise sleep = cold shutdown (README). */
    private fun standbySelf() {
        val svc = AgentService.instance ?: return
        svc.standbyProblem()?.let {
            menu.flash(getString(R.string.flash_standby_refused, it), 6000)
            return
        }
        // HY300 Pro+: an Android sleep there is the firmware's own lamp-off, which no key undoes in half
        // a second; the menu's Standby is the fast lamp-off, the same switch as the Power key.
        if (Sys.HY300_PLUS) { thread(name = "standby") { AgentLog.add("launcher standby: ${svc.lamp.off("menu", manual = true)}") }; return }
        thread(name = "standby") { AgentLog.add("launcher standby: ${svc.power.standby()}") }
    }

    /**
     * An app slot (apps plan v2, Phase C): open the configured app, or — when the slot is empty —
     * open the picker so the owner can choose one on the wall.
     */
    private fun openSlot(slot: Int) {
        val s = prefs.row.getOrNull(slot)
        if (s == null) {
            external(Intent(this, AppPickerActivity::class.java).putExtra(AppPickerActivity.EXTRA_SLOT, prefs.apps.size))
            return
        }
        val i = Apps.launchIntent(packageManager, s.pkg)
        if (i == null) menu.flash(getString(R.string.flash_not_installed, s.label)) else external(i)
    }

    /** Rebuild the menu from the current apps (after a picker or a web-UI change). */
    fun refreshPages() {
        cluster?.relayout()
        rowsFor = null
        render()
    }

    /** The layout [MenuView.rows] were built for; null = build again (apps renamed, language). */
    private var rowsFor: io.github.bogdanr.polyorama.core.remote.Layout? = null

    /** Start something in front of the launcher: on this (active) wall only. */
    /** Settings already open in this task comes to the front: Menu pressed again stacked new copies (p4 had five). */
    private fun settingsIntent() = Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    private fun external(vararg intents: Intent) {
        for (i in intents) {
            try {
                launchedExternal = true
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
                launchedExternal = false
            }
        }
        menu.flash(getString(R.string.flash_cannot_open))
    }
}
