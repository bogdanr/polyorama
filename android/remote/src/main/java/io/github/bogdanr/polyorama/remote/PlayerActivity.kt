package io.github.bogdanr.polyorama.remote

import io.github.bogdanr.polyorama.core.room.Kind
import android.Manifest
import android.animation.ObjectAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
import io.github.bogdanr.polyorama.agent.mood.MoodDraw
import io.github.bogdanr.polyorama.agent.scene.ArcheologyDraw
import io.github.bogdanr.polyorama.agent.scene.CemeteryDraw
import io.github.bogdanr.polyorama.agent.scene.GhostDraw
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.MoonDraw
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.agent.scene.ScenePlacement
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.SunDraw
import io.github.bogdanr.polyorama.agent.scene.TravellersDraw
import io.github.bogdanr.polyorama.agent.scene.VarmintsDraw
import io.github.bogdanr.polyorama.agent.scene.flora.FloraDraw
import io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeDraw
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.gallery.ArtPack
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.mood.MoodRegistry
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import io.github.bogdanr.polyorama.musicviz.Visualizer
import io.github.bogdanr.polyorama.musicviz.VisualizerView
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.random.Random

/**
 * "Play on this phone" (plan phone-ui v5 round 2): anything in the Library, drawn on the phone the
 * way the walls draw it, with the projectors off.
 *
 * - **Scenes and moods** run the walls' own drawers (:scenes): same seed, clock and settings, so
 *   "Same as the walls" shows the frame the walls show. The phone is one wall wide; a swipe steps
 *   to the next wall of the room.
 * - **Video** streams the wall's playlist (`/api/video/file`, seekable); a swipe skips a clip.
 * - **Art** hangs the collection's works one at a time with their museum label; a swipe turns.
 * - **Music visuals** run projectM (:musicviz) on the phone's microphone; a swipe changes visual.
 *
 * One quiet overlay (title, where it plays, close, "Play on the walls") shows on a tap and fades
 * after 3 s. The picture is 16:9 like a wall, on black.
 */
class PlayerActivity : Activity() {
    companion object {
        const val KIND = "kind"; const val ID = "id"; const val TITLE = "title"; const val SETTINGS = "settings"
        const val SCENE = "scene"; const val VIDEO = "video"; const val ART = "art"; const val VISUAL = "visual"

        /** Built-in scenes the phone draws itself (the rest need the wall's photos, packs or camera). */
        private val PHONE_SCENES = setOf("ghosts", "cemetery", "sun", "moon", "jungle", "varmints", "travellers", "archeology", "snowglobe")

        /** Wall-only scene ids, whatever their kind says. */
        private val WALL_ONLY = setOf("gallery", "constellation", "video", "music", "embers", "skin", "crescendo")

        /** Can the phone play this catalogue item? Built-in scenes it draws, any mood pack, the playlist. */
        fun canPlay(item: JSONObject): Boolean {
            val id = item.str("id")
            return when (item.str("kind")) {
                "video" -> true
                "scene" -> id in PHONE_SCENES || (id !in WALL_ONLY && id !in Catalog.reserved && !item.flag("r18"))
                else -> false
            }
        }

        fun scene(ctx: Context, id: String, title: String, settings: Map<String, String>): Intent =
            Intent(ctx, PlayerActivity::class.java).putExtra(KIND, SCENE).putExtra(ID, id).putExtra(TITLE, title)
                .putExtra(SETTINGS, JSONObject(settings as Map<*, *>).toString())
        fun video(ctx: Context, title: String) = Intent(ctx, PlayerActivity::class.java).putExtra(KIND, VIDEO).putExtra(TITLE, title)
        fun art(ctx: Context, id: String, slot: String, title: String) = Intent(ctx, PlayerActivity::class.java).putExtra(KIND, ART).putExtra(ID, id).putExtra("slot", slot).putExtra(TITLE, title)
        fun visual(ctx: Context, file: String, title: String) = Intent(ctx, PlayerActivity::class.java).putExtra(KIND, VISUAL).putExtra(ID, file).putExtra(TITLE, title)

        private const val HIDE_MS = 3000L
        // Design: short ease-out, never a single-frame change.
        private const val FADE_MS = 220L
        private const val MIC_REQUEST = 41
        /** The music visuals kept on the phone (`files/visuals`), so they play while the walls are off. */
        fun visualsDir(ctx: Context) = File(ctx.applicationContext.filesDir, "visuals").apply { mkdirs() }

        @Volatile private var keeping = false

        /**
         * Keeps every visual of the walls on the phone, quietly, one at a time (a preset is a few
         * KB): the Library's visuals then play on the phone with the projectors off.
         */
        fun keepVisuals(ctx: Context, files: List<String>) {
            if (keeping || Net.offline) return
            keeping = true
            Thread({
                try {
                    val dir = visualsDir(ctx)
                    for (f in files) {
                        if (Net.offline) break
                        val out = File(dir, f.substringAfterLast('/'))
                        if (out.isFile) continue
                        val b = Net.bytes("/api/music/file?path=${URLEncoder.encode(f, "UTF-8")}") ?: continue
                        val tmp = File(dir, out.name + ".tmp")
                        tmp.writeBytes(b); tmp.renameTo(out)
                    }
                } catch (e: Exception) { } finally { keeping = false }
            }, "keep-visuals").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }

        /** How many of the wall's visuals a swipe steps through (the chosen one first). */
        private const val VISUALS_KEPT = 24
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: FrameLayout
    /** The 16:9 picture, centred on black. */
    private lateinit var stage: FrameLayout
    private lateinit var overlay: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subView: TextView
    private lateinit var dots: LinearLayout
    /** A short black veil over a step (wall, clip, work): nothing changes in a single frame. */
    private lateinit var veil: View
    private lateinit var status: TextView
    private var kind = SCENE

    // the volume keys are the room's, except over a video, whose sound the phone itself plays
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean = RoomKeys.volume(this, e, own = kind == VIDEO) || super.dispatchKeyEvent(e)
    private var title = ""
    private var itemId = ""

    // ---- life ---------------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Net.keepIn(this)
        kind = intent.getStringExtra(KIND) ?: SCENE
        itemId = intent.getStringExtra(ID).orEmpty()
        title = intent.getStringExtra(TITLE).orEmpty()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.setBackgroundColor(Color.BLACK)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        build()
        immersive()
        when (kind) {
            SCENE -> startScene()
            VIDEO -> startVideo()
            ART -> startArt()
            VISUAL -> startVisual()
        }
        showOverlay()
    }

    override fun onResume() { super.onResume(); immersive(); glView?.onResume(); vizView?.onResume(); mic?.start() }
    override fun onPause() { super.onPause(); glView?.onPause(); vizView?.onPause(); mic?.stop(); video?.pause() }
    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        mic?.stop(); mic = null
        vizView?.let { v -> v.queueEvent { v.visualizer.release() } }
        io.shutdownNow()
        SceneHost.current = object : SceneHost {}
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) immersive() }

    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    // ---- layout -------------------------------------------------------------------------------

    private fun build() {
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        // The picture keeps a wall's 16:9 inside whatever the phone's screen is (measured, so the
        // surfaces inside get their real size from the first frame).
        stage = object : FrameLayout(this) {
            override fun onMeasure(wSpec: Int, hSpec: Int) {
                val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
                var sw = w; var sh = w * 9 / 16
                if (sh > h) { sh = h; sw = h * 16 / 9 }
                super.onMeasure(MeasureSpec.makeMeasureSpec(sw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sh, MeasureSpec.EXACTLY))
            }
        }.apply { setBackgroundColor(Color.BLACK) }
        root.addView(stage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        veil = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        status = K.text(this, "", T.BODY, T.TEXT2).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            leftMargin = T.dp(this@PlayerActivity, 48f); rightMargin = leftMargin
        })

        // The overlay: close + title on top, wall dots + "Play on the walls" at the bottom.
        overlay = K.col(this).apply { alpha = 0f }
        val top = K.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(K.iconButton(this, Glyph.CLOSE, getString(R.string.player_close), T.TEXT, T.alpha(Color.BLACK, 0.55f)) { finish() })
        val names = K.col(this)
        titleView = K.text(this, title, T.BODY + 1f, T.TEXT, T.MEDIUM, lines = 1)
        subView = K.text(this, getString(R.string.player_on_phone), T.LABEL, T.TEXT2, lines = 1)
        names.addView(titleView); names.addView(subView)
        top.addView(names, K.margins(K.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f), this, l = 12f))
        overlay.addView(top, K.lp())
        overlay.addView(View(this), K.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bottom = K.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
        dots = K.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bottom.addView(dots, K.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (Net.base.isNotEmpty()) bottom.addView(K.button(this, getString(R.string.lib_play_on_walls), Glyph.PLAY_TRI, K.Style.FILLED) { playOnWalls() })
        overlay.addView(bottom, K.lp())
        K.padding(overlay, this, 20f, 16f)
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (overlay.alpha > 0.5f) hideOverlay() else showOverlay(); return true }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vx) < kotlin.math.abs(vy) * 1.2f || kotlin.math.abs(vx) < 600f) return false
                step(if (vx < 0) 1 else -1); return true
            }
        })
        root.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }
    }

    private val hide = Runnable { hideOverlay() }

    private fun showOverlay() {
        ObjectAnimator.ofFloat(overlay, View.ALPHA, overlay.alpha, 1f).setDuration(FADE_MS).start()
        overlay.visibility = View.VISIBLE
        main.removeCallbacks(hide); main.postDelayed(hide, HIDE_MS)
    }

    private fun hideOverlay() {
        main.removeCallbacks(hide)
        ObjectAnimator.ofFloat(overlay, View.ALPHA, overlay.alpha, 0f).setDuration(FADE_MS).start()
    }

    /** The dots under the picture: which wall / clip / work of how many. */
    private fun paintDots(count: Int, at: Int, label: String) {
        dots.removeAllViews()
        if (count > 1) for (i in 0 until minOf(count, 12)) dots.addView(K.dot(this, if (i == at) T.PRIMARY else T.alpha(Color.WHITE, 0.35f), if (i == at) 9f else 7f)
            .also { d -> (d.layoutParams as LinearLayout.LayoutParams).rightMargin = T.dp(this, 8f) })
        if (label.isNotEmpty()) dots.addView(K.text(this, label, T.LABEL, T.TEXT2, lines = 1), K.margins(K.wrap(), this, l = 4f))
    }

    private fun say(msg: String?) {
        status.text = msg.orEmpty()
        status.visibility = if (msg.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    /** Black over the picture for a moment while [change] swaps it. */
    private fun veiled(change: () -> Unit) {
        if (veil.parent == null) stage.addView(veil, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        veil.bringToFront()
        veil.animate().alpha(1f).setDuration(140).withEndAction {
            change()
            veil.animate().alpha(0f).setDuration(FADE_MS).setStartDelay(60).start()
        }.start()
    }

    private fun step(dir: Int) {
        when (kind) {
            SCENE -> stepWall(dir)
            VIDEO -> stepClip(dir)
            ART -> stepWork(dir)
            VISUAL -> vizView?.visualizer?.let { if (dir > 0) it.next() else it.previous() }
        }
        showOverlay()
    }

    private fun playOnWalls() {
        when (kind) {
            SCENE -> {
                val q = StringBuilder("/api/catalog/start?id=${enc(itemId)}")
                for ((k, v) in settings) q.append('&').append(enc(k)).append('=').append(enc(v))
                Net.post(q.toString()) { r -> wallsAnswer(r) }
            }
            VIDEO -> Net.post("/api/catalog/start?id=video") { r -> wallsAnswer(r) }
            ART -> Net.post("/api/catalog/start?id=gallery&collection=${enc(intent.getStringExtra("slot").orEmpty())}") { r -> wallsAnswer(r) }
            VISUAL -> Net.post("/api/music/play?file=${enc(itemId)}") { r -> wallsAnswer(r) }
        }
    }

    private fun wallsAnswer(r: JSONObject?) {
        if (r?.optBoolean("ok", false) == true) { RoomModel.refresh(catalogToo = true); finish() }
        else say(r?.str("error")?.ifEmpty { null } ?: getString(R.string.player_walls_failed))
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---- scenes and moods ---------------------------------------------------------------------

    private var glView: GLSurfaceView? = null
    private var settings: Map<String, String> = emptyMap()
    @Volatile private var snap: SceneSnap? = null
    private var def: SceneDef? = null
    private var seed = 0L
    private var t0Ms = 0L
    private var wall = 0
    private var wallNames: List<String> = emptyList()
    /** The room's walls in order: unit id and launcher wall number (the drawers lay out by it). */
    private var wallUnits: List<Pair<String, Int>> = emptyList()
    /** Where each unit's picture sits in the world (`/api/scene` → pictures), by unit id. */
    private var pictures: JSONObject? = null
    private var matched = false

    private fun startScene() {
        settings = intent.getStringExtra(SETTINGS)?.let { s -> JSONObject(s).let { o -> o.keys().asSequence().associateWith { o.optString(it) } } } ?: emptyMap()
        // While the projectors are off: the room's walls as last seen.
        val units = RoomModel.units().ifEmpty { RoomModel.keptUnits() }.sortedBy { it.num("wall") }
        wallNames = units.map { it.str("name").ifEmpty { "Wall ${it.num("wall") + 1}" } }.ifEmpty { listOf("Wall 1", "Wall 2", "Wall 3") }
        wallUnits = units.map { it.str("unit") to it.num("wall") }.ifEmpty { listOf("" to 0, "" to 1, "" to 2) }
        // The phone shows the wall the remote keys go to first: the one people are looking at.
        wall = units.indexOfFirst { it.num("wall") == RoomModel.targetWall() }.coerceAtLeast(0)
        seed = Random.nextLong() and 0xFFFF_FFFFL
        t0Ms = System.currentTimeMillis()
        SceneHost.current = PhoneSceneHost
        if (itemId == "jungle") PhoneSceneHost.startFlora(this)
        if (itemId == "archeology") PhoneSceneHost.startArch(this)
        if (itemId == "snowglobe") PhoneSceneHost.startSnowGlobe(this)
        val v = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 0, 16, 0)
            holder.setFormat(PixelFormat.OPAQUE)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        glView = v
        stage.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The room's settings the drawers read (a custom jungle mix), then "Same as the walls":
        // when this scene runs there, take its seed, start and settings.
        sceneState(listOf("") + wallUnits.map { it.first }.filter { it.isNotEmpty() && it != RoomModel.selfUnit() }, null) { r ->
            if (isFinishing) return@sceneState
            // Drawn only after this answer (or its failure): a drawer lays out from these once.
            r?.optJSONObject("host")?.let { h -> for (k in h.keys()) PhoneSceneHost.settings[k] = h.optString(k) }
            r?.optJSONObject("pictures")?.let { p -> pictures = p; roomOrder() }
            if (r != null && !Net.offline && r.str("scene") == itemId && r.optBoolean("running", false)) {
                seed = r.optLong("seed", seed)
                t0Ms = r.optLong("t0_ms", t0Ms)
                r.optJSONObject("settings")?.let { o -> settings = o.keys().asSequence().associateWith { o.optString(it) } }
                matched = true
            }
            if (Scenes.builtIn.any { it.id == itemId }) sceneReady(Scenes.byId(itemId)) else loadMood()
        }
    }

    /**
     * The room's scene state with the drawers' settings and every wall's place (`host`, `pictures`).
     * A wall on another build lacks those: ask the next wall (through the relay) until one has
     * them; without any, the first answer.
     */
    private fun sceneState(units: List<String>, first: JSONObject?, done: (JSONObject?) -> Unit) {
        if (units.isEmpty()) { done(first); return }
        // Kept: the room's layout and the drawers' settings are there when the walls are off.
        Net.getKept(Net.relay(units[0], "/api/scene")) { r ->
            // A wall that knows `pictures` runs this app's scene code: its settings name the options
            // the phone's drawers know (an older or newer wall may name them differently).
            if (r != null && r.has("pictures")) done(r) else sceneState(units.drop(1), first ?: r, done)
        }
    }

    /** A mood's pack: from the wall (kept for next time), else the copy kept last time. */
    private fun loadMood() {
        say(getString(R.string.player_loading))
        io.execute {
            val cache = File(cacheDir, "moods/$itemId.zip")
            val bytes = (if (Net.offline) null else Net.bytes("/api/moods/pack?id=${enc(itemId)}"))?.also { b ->
                try { cache.parentFile?.mkdirs(); cache.writeBytes(b) } catch (_: Exception) {}
            } ?: cache.takeIf { it.isFile }?.readBytes()
            val pack = try { bytes?.let { MoodPack.unzip(it) } } catch (e: Exception) { null }
            val m = pack?.manifest
            if (pack != null && m != null && pack.ok) {
                PhoneSceneHost.packs[itemId] = pack
                MoodRegistry.set(MoodRegistry.all().filter { it.manifest.id != itemId } + MoodRegistry.Entry(m, pack.sha), Catalog.reserved)
            }
            main.post {
                if (isFinishing) return@post
                if (pack?.manifest == null || !pack.ok) say(getString(R.string.player_need_wall)) else sceneReady(Scenes.byId(itemId))
            }
        }
    }

    /** Swipes follow the room left to right (the strip), not the walls' numbers; same wall kept. */
    private fun roomOrder() {
        val p = pictures ?: return
        val keep = wallUnits.getOrNull(wall)?.first
        val order = wallUnits.indices.sortedBy { i -> p.optJSONObject(wallUnits[i].first)?.optDouble("x0") ?: (1000.0 + i) }
        wallUnits = order.map { wallUnits[it] }
        wallNames = order.map { wallNames[it] }
        wall = wallUnits.indexOfFirst { it.first == keep }.coerceAtLeast(0)
    }

    private fun sceneReady(d: SceneDef?) {
        if (d == null) { say(getString(R.string.player_need_wall)); return }
        say(null)
        def = d
        // The Sun and the Moon stand on one wall (the hero): open there, not on an empty sky.
        if (d.id == "sun" || d.id == "moon") heroWall()?.let { wall = it }
        resnap()
    }

    /** Index (in swipe order) of the wall whose picture holds the hero; null = unknown. */
    private fun heroWall(): Int? {
        val n = wallUnits.size
        if (n == 0) return null
        val p = pictures
        if (p != null) {
            for ((i, u) in wallUnits.withIndex()) {
                val o = p.optJSONObject(u.first) ?: continue
                val x0 = o.optDouble("x0"); val hero = o.optDouble("hero")
                if (hero >= x0 && hero < x0 + o.optDouble("span", 1.0)) return i
            }
        }
        // Today's equal slices: the hero is on the middle wall number (SkyLayout.heroWall).
        val mid = SkyLayout.heroWall(n)
        return wallUnits.indexOfFirst { it.second == mid }.takeIf { it >= 0 }
    }

    private fun resnap() {
        val d = def ?: return
        val params = d.settings.map { s -> settings[s.key]?.let { v -> s.options.indexOf(v).takeIf { it >= 0 } } ?: s.default }
        val n = wallNames.size
        // Exactly what that wall builds (HomeActivity.renderScene): its launcher wall number, the
        // room's count, then its place in the room. Drawn upright: no turn, no warp on a phone.
        val (unit, wallNo) = wallUnits.getOrElse(wall) { "" to wall }
        val place = pictures?.optJSONObject(unit)?.let { p ->
            ScenePlacement(p.optDouble("x0"), p.optDouble("span", 1.0), p.optDouble("total"), 0, p.optDouble("hero"),
                p.optDouble("hero_span", 1.0), null, p.optInt("index"), p.optInt("count", 1),
                Kind.byId(p.optString("surface")) ?: Kind.WALL)
        }
        snap = SceneSnap(d, seed, t0Ms, params, wallNo, maxOf(n, wallNo + 1)).at(place)
        subView.text = getString(if (matched) R.string.player_same_as_walls else R.string.player_on_phone)
        paintDots(n, wall, wallNames.getOrElse(wall) { "" })
        renderer.wake()
    }

    /** When a person last chose the wall (a swipe): following waits a while after it. */
    private var choseAtMs = 0L

    /** Show the wall that holds strip position [x] (wall widths), unless one was just chosen. */
    private fun follow(x: Double) {
        if (isFinishing || System.currentTimeMillis() - choseAtMs < 8000) return
        val p = pictures
        val i = wallUnits.indices.firstOrNull { i ->
            val o = p?.optJSONObject(wallUnits[i].first)
            val x0 = o?.optDouble("x0") ?: wallUnits[i].second.toDouble()
            x >= x0 && x < x0 + (o?.optDouble("span", 1.0) ?: 1.0)
        } ?: return
        if (i != wall) veiled { wall = i; resnap() }
    }

    private fun stepWall(dir: Int) {
        choseAtMs = System.currentTimeMillis()
        val n = wallNames.size
        if (n < 2) return
        veiled { wall = Math.floorMod(wall + dir, n); resnap() }
    }

    private val renderer = object : GLSurfaceView.Renderer {
        private val draws = HashMap<String, SceneDraw>()
        private val made = HashSet<SceneDraw>()
        private var w = 0; private var h = 0
        private var nextNs = 0L
        private var emptySinceNs = 0L
        private var lastId: String? = null
        private val lock = Object()
        private var woken = false

        fun wake() = synchronized(lock) { woken = true; lock.notifyAll() }

        private fun drawFor(id: String): SceneDraw = draws.getOrPut(id) {
            when (id) {
                "ghosts" -> GhostDraw()
                "cemetery" -> CemeteryDraw(this@PlayerActivity)
                "sun" -> SunDraw(this@PlayerActivity)
                "moon" -> MoonDraw(this@PlayerActivity)
                "jungle" -> FloraDraw(this@PlayerActivity)
                "varmints" -> VarmintsDraw(this@PlayerActivity)
                "travellers" -> TravellersDraw()
                "archeology" -> ArcheologyDraw(this@PlayerActivity)
                "snowglobe" -> SnowGlobeDraw(this@PlayerActivity)
                else -> MoodDraw(this@PlayerActivity)
            }
        }.also { if (made.add(it)) it.created() }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            glClearColor(0f, 0f, 0f, 1f)
            made.clear()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height }

        override fun onDrawFrame(gl: GL10?) {
            val s = snap
            // A ceiling or floor wall with nothing for it (CF3): black, as on the wall.
            val id = s?.takeIf { !it.darkSurface }?.def?.id
            val d = id?.let { drawFor(it) }
            if (id != lastId) { lastId?.let { draws[it]?.stopped() }; lastId = id }
            // The scene's own pace (a phone screen runs at 120 Hz; the walls draw 10-30 fps).
            val fps = (d?.wantFps?.takeIf { it > 0 } ?: 30).coerceIn(5, 30)
            val period = 1_000_000_000L / fps
            val now = System.nanoTime()
            if (nextNs == 0L || now - nextNs > period) nextNs = now
            val waitNs = nextNs - now
            if (waitNs > 0) synchronized(lock) {
                if (!woken) lock.wait(waitNs / 1_000_000L, (waitNs % 1_000_000L).toInt())
                if (woken) { woken = false; nextNs = System.nanoTime() }
            }
            nextNs += period
            Gl.target(0, w, h)
            Gl.bindTarget()
            glClear(GL_COLOR_BUFFER_BIT)
            if (s == null || d == null) return
            val tS = (System.currentTimeMillis() - s.t0Ms) / 1000.0
            val n = try { d.draw(s, tS, w, h) } catch (e: Exception) { PhoneSceneHost.log("player: ${e.javaClass.simpleName}: ${e.message}"); 1 }
            // One wall of a room where something walks by (Varmints): an empty wall for 2 s moves
            // the phone to where it is, unless a person just chose the wall.
            if (n > 0) emptySinceNs = 0L else if (emptySinceNs == 0L) emptySinceNs = now
            if (n == 0 && now - emptySinceNs > 2_000_000_000L) {
                val at = d.interest.firstOrNull()
                if (at != null) { emptySinceNs = now; main.post { follow(at) } }
            }
        }
    }

    // ---- video --------------------------------------------------------------------------------

    private var video: VideoView? = null
    private var clips: List<JSONObject> = emptyList()
    private var clip = 0

    private fun startVideo() {
        val v = VideoView(this)
        video = v
        stage.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        v.setOnCompletionListener { stepClip(1) }
        v.setOnErrorListener { _, _, _ -> say(getString(R.string.player_need_wall)); true }
        say(getString(R.string.player_loading))
        // Each wall keeps its own clips: the remote's wall first, then this phone's, then the rest;
        // the first with a playlist plays, streamed straight from that wall (seekable).
        val target = RoomModel.targetUnit()?.str("unit").orEmpty()
        val units = (listOf(target, RoomModel.selfUnit()) + RoomModel.units().map { it.str("unit") })
            .filter { it.isNotEmpty() }.distinct()
        io.execute {
            var found: Pair<String, JSONObject>? = null
            for (u in units) {
                val r = Net.exec("GET", Net.relay(RoomModel.relayFor(u), "/api/video")) ?: continue
                if ((r.optJSONArray("clips")?.length() ?: 0) > 0) { found = u to r; break }
            }
            val base = found?.let { wallBase(it.first) }
            main.post {
                if (isFinishing) return@post
                val r = found?.second
                if (r == null || base == null) { say(getString(R.string.player_no_clips)); return@post }
                val a = r.optJSONArray("clips")!!
                clips = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                videoBase = base
                say(null)
                clip = r.num("index").coerceIn(0, clips.size - 1)
                playClip()
            }
        }
    }

    /** The address of [unit] among the walls this phone knows (each answers `/api/status` with its id). */
    private fun wallBase(unit: String): String? {
        if (unit == RoomModel.selfUnit()) return Net.base
        return findBase(unit) ?: run { Net.discover(); findBase(unit) } // learn the other walls once, then ask again
    }

    private fun findBase(unit: String): String? {
        for (b in Net.bases()) {
            try {
                val c = java.net.URL("$b/api/status").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 1500; c.readTimeout = 2500
                if (Net.token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer ${Net.token}")
                val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                c.disconnect()
                if (o.optString("unit_id", o.optString("unit")) == unit) return b
            } catch (_: Exception) {}
        }
        return null
    }

    private var videoBase = ""

    private fun playClip() {
        val c = clips.getOrNull(clip) ?: return
        val headers = if (Net.token.isNotEmpty()) mapOf("Authorization" to "Bearer ${Net.token}") else emptyMap()
        video?.setVideoURI(Uri.parse("$videoBase/api/video/file?name=${enc(c.str("file"))}"), headers)
        video?.start()
        titleView.text = c.str("title").ifEmpty { c.str("name") }.ifEmpty { title }
        paintDots(clips.size, clip, "")
    }

    private fun stepClip(dir: Int) {
        if (clips.isEmpty()) return
        veiled { clip = Math.floorMod(clip + dir, clips.size); playClip() }
    }

    // ---- art ----------------------------------------------------------------------------------

    private var art: ArtPack? = null
    private var work = 0
    private lateinit var picture: ImageView
    private lateinit var label: TextView
    private val turn = Runnable { stepWork(1) }

    private fun startArt() {
        picture = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(T.dp(this@PlayerActivity, 24f), T.dp(this@PlayerActivity, 24f), T.dp(this@PlayerActivity, 24f), T.dp(this@PlayerActivity, 56f)) }
        stage.addView(picture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The museum label, quiet, bottom left (the walls' gallery has one per work).
        label = K.text(this, "", T.LABEL, T.TEXT2, lines = 2)
        stage.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = T.dp(this@PlayerActivity, 24f); bottomMargin = T.dp(this@PlayerActivity, 16f)
        })
        say(getString(R.string.player_loading))
        Net.getKept("/api/art/${enc(itemId)}") { r ->
            // The collection file is the pack itself (JSON); parse it the way the walls do.
            val p = r?.let { ArtPack.parse(it.toString()).first }
            if (p == null || p.items.isEmpty()) { say(getString(R.string.player_need_wall)); return@getKept }
            say(null)
            art = p
            work = 0
            showWork()
        }
    }

    private fun showWork() {
        val p = art ?: return
        val it = p.items.getOrNull(work) ?: return
        val lang = resources.configuration.locales[0]?.language ?: "en"
        label.text = listOf(it.titleText(lang), listOf(it.artist, it.year).filter { s -> s.isNotEmpty() }.joinToString(", ")).filter { s -> s.isNotEmpty() }.joinToString("\n")
        paintDots(p.items.size, work, "")
        val key = it.key
        io.execute {
            // The wall's copy; while the walls are off, the work from its own address (kept too).
            val bytes = Net.bytesKept("/api/art/img/$key?fetch=1") ?: Net.webKept(it.url)
            val bmp: Bitmap? = bytes?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) }
            main.post { if (!isFinishing && art?.items?.getOrNull(work)?.key == key) picture.setImageBitmap(bmp) }
        }
        main.removeCallbacks(turn); main.postDelayed(turn, 20_000L) // the walls' slow turn
    }

    private fun stepWork(dir: Int) {
        val p = art ?: return
        veiled { work = Math.floorMod(work + dir, p.items.size); showWork() }
    }

    // ---- music visuals ------------------------------------------------------------------------

    private var vizView: VisualizerView? = null
    private var mic: Mic? = null

    private fun startVisual() {
        val viz = Visualizer(Visualizer.Config(maxFps = 60, thermal = null, presetSeconds = 45.0, shuffle = false))
        val v = VisualizerView(this)
        v.start(viz)
        vizView = v
        stage.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        Net.getKept("/api/music") { r ->
            // The chosen visual first, then the rest of the wall's visuals (a swipe steps through).
            val files = r?.optJSONArray("visuals")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("file") } }.orEmpty()
            val order = listOf(itemId) + files.filter { it != itemId }
            io.execute {
                // The chosen visual first and at once; then a few more of the wall's for the swipe
                // (kept on the phone, fetched again only when missing; the walls off: the kept ones).
                val dir = visualsDir(this)
                var added = 0
                for (f in order.take(VISUALS_KEPT)) {
                    if (isFinishing) break
                    val out = File(dir, f.substringAfterLast('/'))
                    if (!out.isFile && !Net.offline) Net.bytes("/api/music/file?path=${enc(f)}")?.let { out.writeBytes(it) }
                    if (!out.isFile) { if (f == itemId) main.post { say(getString(R.string.player_need_wall)) }; continue }
                    viz.addPreset(out.absolutePath)
                    if (added++ == 0) { viz.lock(true); viz.select(0) }
                }
            }
        }
        listen()
    }

    /** The phone's microphone feeds the visual (asked once; without it the visual drifts on its own). */
    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
            return
        }
        mic = Mic { pcm, n -> vizView?.visualizer?.pushPcm(pcm, n, 1) }.also { it.start() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MIC_REQUEST && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) listen()
        else if (requestCode == MIC_REQUEST) subView.text = getString(R.string.player_no_mic)
    }

    /** 44.1 kHz mono floats from the microphone, on its own thread. */
    private class Mic(private val sink: (FloatArray, Int) -> Unit) {
        @Volatile private var on = false
        private var thread: Thread? = null

        @android.annotation.SuppressLint("MissingPermission")
        fun start() {
            if (on) return
            on = true
            thread = Thread({
                val rate = 44100
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                val rec = try {
                    AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, 4096 * 4))
                } catch (e: Exception) { null }
                if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) { on = false; return@Thread }
                val buf = FloatArray(1024)
                rec.startRecording()
                while (on) {
                    val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                    if (n > 0) sink(buf, n)
                }
                rec.stop(); rec.release()
            }, "player-mic").apply { isDaemon = true; start() }
        }

        fun stop() { on = false; thread = null }
    }
}

/**
 * The phone's answers to the shared drawers ([SceneHost]): no camera, no room measure, the mood
 * packs it fetched for the player. Logs go to logcat.
 */
object PhoneSceneHost : SceneHost {
    val packs = java.util.concurrent.ConcurrentHashMap<String, MoodPack>()
    override fun log(msg: String) { android.util.Log.i("polyorama-player", msg) }
    /** The room's settings the drawers read (`GET /api/scene` → host). */
    val settings = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var floraStore: io.github.bogdanr.polyorama.agent.scene.flora.FloraStore? = null

    /** The Jungle's plants: the same packs the walls fetch from the bucket, kept on the phone. */
    @Synchronized fun startFlora(ctx: Context) {
        if (floraStore == null) floraStore = io.github.bogdanr.polyorama.agent.scene.flora.FloraStore(ctx.applicationContext).also { it.start() }
    }
    override val flora get() = floraStore

    @Volatile private var archStore: io.github.bogdanr.polyorama.agent.archeology.ArchStore? = null

    /**
     * Archaeology: the published catalog and the artefacts' packs, fetched by the phone straight
     * from the Polyorama bucket (the same store and checks as a wall), only the ones it shows.
     */
    @Synchronized fun startArch(ctx: Context) {
        if (archStore == null) archStore = io.github.bogdanr.polyorama.agent.archeology.ArchStore(ctx.applicationContext,
            firstFetchAfterMs = 0, prefetchAhead = false).also { it.start() }
    }
    override val arch: SceneHost.ArchSource? get() = archStore

    @Volatile private var globeStore: io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeStore? = null

    /** The Snow Globe's pictures: the same catalog and packs as the walls, fetched by the phone from the bucket. */
    @Synchronized fun startSnowGlobe(ctx: Context) {
        if (globeStore == null) globeStore = io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeStore(ctx.applicationContext).also { it.start() }
    }
    override val snowglobe get() = globeStore

    override fun mood(id: String): MoodPack? = packs[id]
    override fun setting(key: String): String? = settings[key]
}
