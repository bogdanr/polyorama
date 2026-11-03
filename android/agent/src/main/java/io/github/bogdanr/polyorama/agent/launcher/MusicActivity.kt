package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.KinectLink
import io.github.bogdanr.polyorama.agent.kinect.RoomSound
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.MusicSync
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.musicviz.RoomGain
import io.github.bogdanr.polyorama.musicviz.Visualizer
import io.github.bogdanr.polyorama.musicviz.VisualizerView
import java.io.File

/**
 * Music visuals (plan kinect-instruments-v5 M1.1–M1.3, owner 2026-10-17): projectM full screen,
 * the scene [Scenes.MUSIC] on every wall, the same visual everywhere.
 *
 * The launcher ([io.github.bogdanr.polyorama.agent.HomeActivity]) opens this screen on every wall
 * while the shared state runs "music" and its menu isn't open there, and closes it otherwise; this
 * screen never decides that itself. Which visual shows comes from the shared state alone
 * ([MusicSync]: seed, start, `change`, `group`), on the cluster's show clock, so the walls switch
 * together. The unit's visuals, moods, thumbnails and the shared favourites: [MusicLibrary].
 *
 * Sound: this unit's Kinect, else the nearest member's ([RoomSound]), 16 kHz mono, boosted to line
 * level by [RoomGain] (M1.3: moderate room volume reached the visuals at about -60 dBFS), then a 3x
 * upsample to 48 kHz, so projectM's bass / mid / treble bands sit where it expects them.
 *
 * Remote on the active wall:
 *  - ◀ ▶ previous / next visual on every wall;
 *  - OK opens the **picker** (M1.3): thumbnails of one group (★ favourites, calm, flow, energetic,
 *    all); ◀ ▶ browse, ▲ ▼ group, OK shows it on every wall (and that group takes turns after it),
 *    hold OK = ★ favourite, Back closes;
 *  - hold OK outside the picker = ★ the visual showing;
 *  - every other key goes to the launcher's model as on the menu (Back = the menu).
 * The picker exists on the active wall only; the other walls keep their visual.
 */
class MusicActivity : Activity() {
    companion object {
        private const val TAG = "polyorama-music"
        private const val REQ_MIC = 41
        private const val LONG_MS = 600L
        private const val PICKER_IDLE_MS = 25_000L

        /**
         * Where the unit's presets live: internal `files/musicviz/presets` (like `files/kinect/`).
         * Not the external app dir: on this firmware neither `adb shell` nor `run-as` can write
         * `/sdcard/Android/data/<pkg>`. Copy with `adb push` to /data/local/tmp, then
         * `run-as <pkg> cp /data/local/tmp/… files/musicviz/presets/`.
         */
        fun presetDir(ctx: Context): File = File(ctx.filesDir, "musicviz/presets")

        /** The screen in front now, if any (main thread only). */
        @Volatile var current: MusicActivity? = null
            private set

        /** The last session's boost: the next opening starts there instead of ramping up again. */
        @Volatile private var lastGainDb = 30f

        /** The room-sound level for status lines ([levelDb], [gainDb]); NaN while nothing plays. */
        @Volatile var levelDb = Float.NaN; private set
        @Volatile var gainDb = Float.NaN; private set
    }

    private lateinit var view: VisualizerView
    private lateinit var viz: Visualizer
    private lateinit var status: TextView
    private lateinit var info: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var feed: AutoCloseable? = null
    /** The feed reads another member's Kinect (this unit had none when it started). */
    private var feedRemote = false
    private var gain: RoomGain? = null
    private lateinit var lib: MusicLibrary
    /** projectM's playlist index of every file (the library's order). */
    private var vizIndex: Map<String, Int> = emptyMap()
    private var shownFile: String? = null
    private var favs: Set<String> = emptySet()
    private var favsRaw: String? = null
    private var from: RoomSound.From? = null
    private var askedMic = false
    private val prefs by lazy { LauncherPrefs(this) }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    private val svc get() = AgentService.instance
    private fun showMs(): Long = svc?.showMs() ?: System.currentTimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lib = MusicLibrary.load(this)
        // No automatic switching and no shuffle in projectM: the shared schedule picks every visual.
        viz = Visualizer(Visualizer.Config(textureDirs = listOf(lib.dir.path), shuffle = false, softCutSeconds = 5.0))
        vizIndex = lib.visuals.mapIndexed { i, v -> viz.addPreset(File(lib.dir, v.file).path); v.file to i }.toMap()
        viz.lock(true)
        view = VisualizerView(this)
        view.start(viz, object : Visualizer.Listener {
            override fun onPresetSwitched(index: Int, path: String, hardCut: Boolean) {
                val v = lib.visual(File(path).relativeTo(lib.dir).path)
                ui.post { if (!picking) flashInfo(v?.let { title(it) } ?: File(path).nameWithoutExtension) }
            }
            override fun onPresetFailed(path: String, message: String) {
                Log.w(TAG, "preset failed: ${File(path).name}: $message")
            }
            override fun onThermal(tempC: Double, effective: Visualizer.Quality, fps: Int) {
                Log.i(TAG, "thermal: ${"%.1f".format(tempC)} °C -> $effective @ $fps fps")
            }
            override fun onSlow(avgFrameMs: Double, budgetMs: Double, seconds: Double) {
                Log.i(TAG, "slow: ${"%.1f".format(avgFrameMs)} ms > ${"%.1f".format(budgetMs)} ms for ${seconds.toInt()} s")
            }
        })
        fun label(size: Float, g: Int) = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = size; setShadowLayer(6f, 0f, 0f, Color.BLACK)
            gravity = g; setPadding(64, 40, 64, 40)
        }
        status = label(18f, Gravity.START or Gravity.BOTTOM)
        info = label(22f, Gravity.START or Gravity.TOP)
        picker = Picker()
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view)
            addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(picker.root, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        if (lib.visuals.isEmpty()) status.text = getString(R.string.music_no_presets, lib.dir.path)
        Log.i(TAG, "${lib.visuals.size} presets")
        sync()
        if (activeMe()) flashInfo(getString(R.string.music_keys), 6000)
    }

    override fun onDestroy() {
        if (current === this) current = null
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this) // the phone's D-pad drives this screen while it is in front
        view.onResume()
        svc?.cluster?.addListener(listener)
        sync()
        ui.post(favPoll)
        startFeed()
    }

    override fun onPause() {
        KeyBus.detach(this)
        svc?.cluster?.removeListener(listener)
        ui.removeCallbacks(tick)
        ui.removeCallbacks(favPoll)
        feed?.close(); feed = null
        gain?.let { lastGainDb = it.gainDb }
        levelDb = Float.NaN; gainDb = Float.NaN
        picker.hide()
        view.onPause()
        super.onPause()
    }

    // ---- The shared visual -------------------------------------------------------------------

    private val listener = Cluster.Listener { _, _ -> sync() }
    private val tick = Runnable { sync() }

    /** Favourites are a cluster setting, not scene state: a change there must move every wall too. */
    private val favPoll = object : Runnable {
        override fun run() {
            val raw = svc?.settings?.effective("music_favs")
            if (raw != favsRaw) { favsRaw = raw; favs = MusicSync.parseFavs(raw); sync(); if (picking) picker.render() }
            ui.postDelayed(this, 2000)
        }
    }

    private fun musicState(): UiState? {
        val s = svc?.cluster?.view()?.state ?: return null
        return if (s.overlay == Overlay.SCENE && Scenes.byId(s.scene) == Scenes.MUSIC) s else null
    }

    private fun group(s: UiState): String = Scenes.MUSIC.option(s.params, "group")

    /** Show the visual the shared state asks for now, and come back at the next change. */
    private fun sync() {
        ui.removeCallbacks(tick)
        if (favsRaw == null) { favsRaw = svc?.settings?.effective("music_favs"); favs = MusicSync.parseFavs(favsRaw) }
        val s = musicState()
        if (s == null) {
            // The room moved on (another scene, the menu on this wall, a stop). The launcher would
            // close this screen, but it is paused behind us and can't: close it from here, or the
            // wall stays black over whatever runs now.
            if (svc?.cluster?.view() != null && !isFinishing) finish()
            return
        }
        val params = Scenes.MUSIC.normalize(s.params)
        val period = MusicSync.periodMs(params)
        val now = showMs()
        val f = lib.current(s, favs, now)
        val i = f?.let { vizIndex[it] }
        if (f != null && i != null && f != shownFile) {
            // The first one cuts from black (no idle logo, no flash); later ones blend.
            viz.select(i, hardCut = shownFile == null)
            shownFile = f
            if (picking) picker.render()
        }
        MusicSync.nextSwitchMs(s.sceneT0, now, period)?.let { ui.postDelayed(tick, (it - now).coerceIn(0, 120_000) + 20) }
    }

    /** Restart the shared scene at the visual [d] steps from the one showing (same group). */
    private fun restart(d: Int) {
        val c = svc?.cluster ?: return
        val s = musicState() ?: return
        val p = Scenes.MUSIC.normalize(s.params)
        c.startScene(Scenes.MUSIC, p, MusicSync.step(s.seed, s.sceneT0, showMs(), MusicSync.periodMs(p), d))
    }

    private fun activeMe(): Boolean {
        val v = svc?.cluster?.view() ?: return true
        return !v.clustered || v.active == prefs.wall
    }

    private fun moodLabel(m: String): String = getString(when (m) {
        MusicSync.CALM -> R.string.music_group_calm
        MusicSync.ENERGETIC -> R.string.music_group_energetic
        MusicSync.DARK -> R.string.music_group_dark
        MusicSync.STROBE -> R.string.music_group_strobe
        MusicSync.FAVS -> R.string.music_group_favs
        MusicSync.ALL -> R.string.music_group_all
        else -> R.string.music_group_flow
    })

    private fun title(v: MusicSync.Visual) = (if (v.file in favs) "★ " else "") + v.title + "  ·  " + moodLabel(v.mood)

    private fun toggleFav(file: String) {
        val s = svc ?: return
        val on = file !in favs
        val err = MusicLibrary.setFav(s, file, on, "remote")
        if (err != null) { Log.w(TAG, "favourite: $err"); return }
        favsRaw = null; favs = if (on) favs + file else favs - file
        flashInfo(getString(if (on) R.string.music_fav_added else R.string.music_fav_removed, lib.visual(file)?.title ?: file))
        if (picking) picker.render()
    }

    // ---- Sound -------------------------------------------------------------------------------

    private fun startFeed() {
        val s = svc ?: run { status.text = getString(R.string.music_no_kinect); return }
        feedRemote = !RoomSound.ownKinect(s)
        val g = RoomGain(io.github.bogdanr.polyorama.agent.kinect.KinectAudio.RATE, initialGainDb = lastGainDb).also { gain = it }
        val up = FloatArray(3 * 8192)
        var last = 0f
        var n0 = 0L
        feed = RoomSound.stream(s, { pcm, n ->
            // 16 kHz s16 -> room boost -> 48 kHz float, linear (projectM has no sample-rate setting)
            var i = 0
            while (i < n) {
                val m = minOf(n - i, 8192)
                var k = 0
                for (j in i until i + m) {
                    val v = g.sample(pcm[j] / 32768f)
                    up[k++] = last + (v - last) / 3f
                    up[k++] = last + 2f * (v - last) / 3f
                    up[k++] = v
                    last = v
                }
                viz.pushPcm(up, k, 1)
                i += m
            }
            levelDb = g.levelDb; gainDb = g.gainDb
            n0 += n
            if (n0 >= 16000L * 10) { n0 = 0; Log.i(TAG, "room ${"%.0f".format(g.levelDb)} dBFS, floor ${"%.0f".format(g.floorDb)}, boost +${"%.0f".format(g.gainDb)} dB") }
        }, { st, f -> ui.post { showState(st, f) } })
    }

    private fun showState(st: KinectLink.AudioState, f: RoomSound.From) {
        if (feedRemote && f == RoomSound.From.Own && feed != null && !isFinishing) {
            // A Kinect came up on this unit meanwhile: listen to it instead of a neighbour's.
            feed?.close(); feed = null; from = null
            startFeed()
            return
        }
        if (f != from) {
            from = f
            Log.i(TAG, "sound from $f")
            if (f is RoomSound.From.Member && st == KinectLink.AudioState.CONNECTING) flashInfo(getString(R.string.music_from, f.name))
            if (f == RoomSound.From.Builtin) flashInfo(getString(R.string.music_from_builtin))
            // No Kinect on anywhere and no microphone permission: ask once (the feed picks it up).
            if (f == RoomSound.From.Nobody && !askedMic) {
                askedMic = true
                runCatching { requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC) }
            }
        }
        if (lib.visuals.isEmpty()) return // the preset hint stays
        status.text = when {
            f == RoomSound.From.Nobody -> getString(R.string.music_no_kinect_cluster)
            st == KinectLink.AudioState.LIVE -> ""
            f == RoomSound.From.Builtin -> if (st == KinectLink.AudioState.CONNECTING) "" else getString(R.string.music_no_builtin_sound)
            st == KinectLink.AudioState.CONNECTING -> getString(R.string.music_connecting)
            else -> getString(R.string.music_no_sound)
        }
    }

    private val hideInfo = Runnable { info.text = "" }
    private fun flashInfo(text: String, ms: Long = 3000) {
        info.text = text
        ui.removeCallbacks(hideInfo)
        ui.postDelayed(hideInfo, ms)
    }

    // ---- Remote ------------------------------------------------------------------------------

    private lateinit var picker: Picker
    private val picking get() = picker.root.visibility == View.VISIBLE
    /** OK is down since (uptime ms), and whether its long press already acted. */
    private var okDown = -1L
    private var okLongDone = false

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = KeyLog.map(e.keyCode)
        KeyLog.add(e, showMs(), k, "music")
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        val down = e.action == KeyEvent.ACTION_DOWN
        // Only the wall the remote works on acts: every IR receiver may hear the same press.
        if (!activeMe()) {
            if (picking) picker.hide()
            return if (ok || e.keyCode in NAV_KEYS) true else if (k == null) super.dispatchKeyEvent(e) else {
                if (down) svc?.cluster?.local(k, e.repeatCount, e.isLongPress, e.eventTime); true
            }
        }
        if (ok) {
            if (down && e.repeatCount == 0) { okDown = e.downTime; okLongDone = false }
            val held = okDown >= 0 && (e.eventTime - okDown) >= LONG_MS
            // Android's own long-press flag counts too (some remotes/adb repeat sooner than LONG_MS).
            if (down && e.repeatCount > 0 && (held || e.isLongPress) && !okLongDone) { okLongDone = true; longOk() }
            if (!down) {
                if (okDown >= 0 && !okLongDone) { if (held) longOk() else shortOk() }
                okDown = -1
            }
            return true
        }
        if (picking) {
            picker.touch()
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (down) picker.move(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> { if (down) picker.move(+1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { if (down) picker.tab(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) picker.tab(+1); return true }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { if (!down) picker.hide(); return true }
                else -> picker.hide()
            }
        }
        val visual = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> +1
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
            else -> null
        }
        if (visual != null) {
            if (down && e.repeatCount == 0) restart(visual)
            return true
        }
        if (k == null) return super.dispatchKeyEvent(e) // volume, Power: the system's
        // The rest as on the launcher: its model decides (Back opens the menu, which closes this).
        if (down) svc?.cluster?.local(k, e.repeatCount, e.isLongPress, e.eventTime)
        return true
    }

    private val NAV_KEYS = setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    private fun shortOk() {
        if (picking) picker.choose() else if (lib.visuals.isNotEmpty()) picker.show()
    }

    private fun longOk() {
        val f = if (picking) picker.selected() else shownFile
        f?.let { toggleFav(it) }
    }

    // ---- Picker ------------------------------------------------------------------------------

    /**
     * The picker (M1.3): group tabs, a strip of five thumbnails centred on the selection, the
     * selection's title, mood and ★, and the room's sound level (so the owner sees the boost work).
     */
    private inner class Picker {
        private val dm = resources.displayMetrics
        private val cellW = dm.widthPixels / 6
        private val cellH = cellW * 9 / 16
        private val thumbs = object : LruCache<String, Bitmap>(30) {}
        private val tabs = LinearLayout(this@MusicActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val strip = LinearLayout(this@MusicActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val title = TextView(this@MusicActivity).apply {
            setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val hint = TextView(this@MusicActivity).apply { setTextColor(0xFFB0B0B0.toInt()); textSize = 14f; gravity = Gravity.CENTER }
        private val cells = List(5) { Cell() }
        val root = LinearLayout(this@MusicActivity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xD0000000.toInt())
            setPadding(24, 20, 24, 20)
            visibility = View.GONE
            addView(tabs, LinearLayout.LayoutParams(-1, -2))
            addView(strip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 18 })
            addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })
            addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        }
        private var group = MusicSync.ALL
        private var list: List<String> = emptyList()
        private var sel = 0
        private val idle = Runnable { hide() }
        private val levels = object : Runnable {
            override fun run() { renderHint(); ui.postDelayed(this, 500) }
        }

        private inner class Cell {
            val img = ImageView(this@MusicActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            val name = TextView(this@MusicActivity).apply {
                setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER; maxLines = 2
                setShadowLayer(4f, 0f, 0f, Color.BLACK)
            }
            val star = TextView(this@MusicActivity).apply { setTextColor(0xFFFFD54F.toInt()); textSize = 22f; text = "★" }
            val frame = FrameLayout(this@MusicActivity).apply {
                addView(img, FrameLayout.LayoutParams(-1, -1))
                addView(name, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = 6 })
                addView(star, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { rightMargin = 8 })
            }
            init { strip.addView(frame, LinearLayout.LayoutParams(cellW, cellH).apply { leftMargin = 10; rightMargin = 10 }) }
        }

        fun show() {
            val s = musicState() ?: return
            group = group(s)
            load(shownFile)
            root.visibility = View.VISIBLE
            status.visibility = View.INVISIBLE // the picker shows its own sound line
            render()
            touch()
            ui.removeCallbacks(levels); ui.post(levels)
        }

        fun hide() {
            root.visibility = View.GONE
            status.visibility = View.VISIBLE
            ui.removeCallbacks(idle); ui.removeCallbacks(levels)
            thumbs.evictAll()
        }

        fun touch() { ui.removeCallbacks(idle); ui.postDelayed(idle, PICKER_IDLE_MS) }

        fun selected(): String? = list.getOrNull(sel)

        private fun load(keep: String?) {
            // The tab shows only its own visuals (an empty favourites tab says so), not the "all" fallback.
            list = when (group) {
                MusicSync.FAVS -> lib.groupFiles(MusicSync.ALL, favs).filter { it in favs }
                in MusicSync.MOODS -> lib.groupFiles(MusicSync.ALL, favs).filter { lib.visual(it)?.mood == group }
                else -> lib.groupFiles(MusicSync.ALL, favs)
            }.sortedBy { lib.visual(it)?.title?.lowercase() }
            sel = keep?.let { list.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        }

        fun move(d: Int) { if (list.isNotEmpty()) { sel = Math.floorMod(sel + d, list.size); render() } }

        fun tab(d: Int) {
            val g = MusicSync.GROUPS
            group = g[Math.floorMod(g.indexOf(group) + d, g.size)]
            load(selected() ?: shownFile)
            render()
        }

        fun choose() {
            val f = selected() ?: return
            val s = svc ?: return
            // The wall's own pick closes the menu behind this screen (the phone's is quiet).
            MusicLibrary.play(s, lib, f, group, quiet = false)?.let { Log.w(TAG, "pick: $it") }
            hide()
        }

        fun render() {
            tabs.removeAllViews()
            for (g in MusicSync.GROUPS) tabs.addView(TextView(this@MusicActivity).apply {
                text = moodLabel(g); textSize = 17f; setPadding(22, 6, 22, 6)
                val on = g == group
                setTextColor(if (on) Color.BLACK else 0xFFDDDDDD.toInt())
                typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                background = if (on) GradientDrawable().apply { cornerRadius = 40f; setColor(Color.WHITE) } else null
            })
            for ((c, cell) in cells.withIndex()) {
                val off = c - 2
                // Five or more visuals wrap around; fewer just leave empty cells at the ends.
                val idx = sel + off
                val f = when {
                    list.isEmpty() -> null
                    list.size >= 5 -> list[Math.floorMod(idx, list.size)]
                    else -> list.getOrNull(idx)
                }
                val v = f?.let { lib.visual(it) }
                cell.frame.visibility = if (v == null) View.INVISIBLE else View.VISIBLE
                if (v == null) continue
                val bmp = thumb(v.file)
                cell.img.setImageBitmap(bmp)
                cell.img.setBackgroundColor(if (bmp == null) moodColor(v.mood) else Color.BLACK)
                cell.name.text = v.title
                cell.star.visibility = if (v.file in favs) View.VISIBLE else View.GONE
                val playing = v.file == shownFile
                cell.frame.background = null
                cell.frame.foreground = GradientDrawable().apply {
                    setStroke(if (off == 0) 6 else if (playing) 3 else 0, if (off == 0) Color.WHITE else 0xFF80CBC4.toInt())
                    cornerRadius = 6f
                }
                cell.frame.alpha = if (off == 0) 1f else 0.7f
            }
            val v = selected()?.let { lib.visual(it) }
            title.text = when {
                v != null -> title(v) + if (v.file == shownFile) "  ·  " + getString(R.string.music_now) else ""
                group == MusicSync.FAVS -> getString(R.string.music_no_favs)
                else -> ""
            }
            renderHint()
        }

        private fun renderHint() {
            val lv = levelDb; val gn = gainDb
            val sound = if (lv.isNaN()) getString(R.string.music_no_sound)
                else getString(R.string.music_level, "%.0f".format(lv + gn), "%.0f".format(gn))
            hint.text = getString(R.string.music_picker_keys) + "\n" + sound
        }

        private fun thumb(file: String): Bitmap? {
            thumbs.get(file)?.let { return it }
            val f = lib.thumb(file) ?: return null
            val b = runCatching {
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
            }.getOrNull() ?: return null
            thumbs.put(file, b)
            return b
        }

        private fun moodColor(m: String) = when (m) {
            MusicSync.CALM -> 0xFF1E4D6B.toInt()
            MusicSync.ENERGETIC -> 0xFF8A3B12.toInt()
            else -> 0xFF4A2E6B.toInt()
        }
    }
}
