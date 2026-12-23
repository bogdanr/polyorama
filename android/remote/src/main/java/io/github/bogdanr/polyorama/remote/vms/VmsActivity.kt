package io.github.bogdanr.polyorama.remote.vms

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.vms.VmsHandle
import io.github.bogdanr.polyorama.agent.scene.vms.VmsLabel
import io.github.bogdanr.polyorama.agent.scene.vms.VmsMetrics
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPicture
import io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile
import io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTiles
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget
import io.github.bogdanr.polyorama.agent.scene.vms.BassPicture
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.DrumPattern
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.remote.Net
import io.github.bogdanr.polyorama.remote.R
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/**
 * VMS-1 on the phone (plan VMS-1 v1): the drum machine, the bass and the sampler, each with its pictures drawn from the live
 * sound. The word beside Play says where the sound is and a touch changes it: this phone, or the room's walls, with
 * the phone as their control surface (everything on this screen then plays the walls' instrument). On top: the machines, Play, Record, and the pictures of the machine on show. The handles on a picture are
 * dragged directly (their names stand in a row; touching a name picks its handle). Both patterns are drawn with a
 * finger. Drums: a touch is a hit, a stroke lays hits (or wipes, as its first step went) on whichever rows it passes,
 * the row under the voices holds the accents, and a touch on a row's name switches it off and on. Bass: a touch is a note, a stroke a long note that slides wherever it
 * climbs or falls. Sampler: its pads, its pattern (as the drums') and its tape machine, whose tape and marks are dragged. Below, the pads: the eight drum voices, the bass's eight notes, or the sampler's sixteen creatures. With Record on, what the pads
 * play and how a bass handle is moved is kept in the pattern. Upright the rows stack; sideways they share one row,
 * so the picture keeps the height.
 *
 * Over the pads, the machine's eight pattern slots and Undo and Redo ([SlotRow], SMC-PAD plan PD3): a touch on a slot
 * plays it (from the next bar while the beat runs; an empty one first gets a copy of the pattern playing), a long touch
 * empties it. Swing is a handle beside Tempo on the drums' pattern.
 */
class VmsActivity : Activity() {
    private lateinit var engine: VmsEngine

    // the volume keys are the room's while the walls play; on Phone the sound is made here and they are the phone's
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean =
        io.github.bogdanr.polyorama.remote.RoomKeys.volume(this, e, own = !::engine.isInitialized || !engine.room) || super.dispatchKeyEvent(e)
    private var gl: GLSurfaceView? = null
    private lateinit var overlay: Overlay
    private lateinit var picture: VmsPicture
    private lateinit var pads: Pads
    private lateinit var slotRow: SlotRow
    private lateinit var play: PlayButton
    private lateinit var record: RecordButton
    private lateinit var where: TextView
    private var chipRow: View? = null
    private lateinit var tempo: TextView
    private lateinit var words: Map<String, Int>
    private val machines = ArrayList<TextView>()
    /** The Mix, beside the machines: every machine's volume (pad layout plan VP6). */
    private var mix: TextView? = null
    /** The walls' songs by place, as last asked of them: for the Songs picture while the phone plays the walls' instrument. */
    @Volatile private var wallSongs: Array<VmsSongTile?>? = null
    private var songsAt = 0L
    /** Each place's song with what it is doing now, which the phone's own copy of the walls' instrument knows. */
    private val tiles = object : VmsSongTiles {
        override val page: Int get() = if (vms.padMode == VmsSurfaceTarget.Mode.SONGS.ordinal) vms.padBank.coerceIn(0, 1) else (vms.songPlace / 16).coerceIn(0, 1)
        override fun tile(place: Int): VmsSongTile? {
            val t = wallSongs?.getOrNull(place) ?: return null
            val state = if (place == vms.songQueued) VmsSongTile.QUEUED else if (place == vms.songPlace) VmsSongTile.PLAYING else VmsSongTile.FULL
            return if (state == t.state) t else VmsSongTile(t.name, t.colour, t.tempo, t.locked, state)
        }
    }
    private val tabs = ArrayList<TextView>()
    private val chips = ArrayList<TextView>()
    /** The picture each machine was last looked at, to come back to. */
    private val lastView = arrayOf(VmsView.PATTERN, VmsView.LINE, VmsView.PADS)
    private var density = 1f
    private var resumed = false
    private var wide = false
    // what the views on top last showed, so they are only touched when something changed
    private var shownView: VmsView? = null
    private var shownFocus: VmsFocus? = null
    private var shownBpm = 0
    private var shownPlaying = false
    private var shownRecording = false
    private var shownWhere = -1

    private val vms get() = engine.vms

    // ---- the sampler's microphone (plan sampler v1): the phone's own, while the pads are on its screen ----
    private val mic = PhoneMic { pad, take ->
        val wav = io.github.bogdanr.polyorama.core.sampler.Wav.write(take.pcm, 1, take.rate)
        if (engine.room) io.github.bogdanr.polyorama.remote.Net.postBody("/api/sampler?do=put&pad=$pad", wav, "audio/wav") { code, o ->
            if (code !in 200..299) android.widget.Toast.makeText(this, o?.optString("error")?.takeIf { it.isNotEmpty() } ?: getString(R.string.vms_sampler_not_kept), android.widget.Toast.LENGTH_LONG).show()
        } else runCatching {
            // the phone alone: the take is the phone's own
            val e = vms.sampler
            val store = e.store ?: io.github.bogdanr.polyorama.core.sampler.SamplerStore(java.io.File(filesDir, "sampler")).also { e.open(it) }
            e.put(pad, store.put(take.pcm, 1, take.rate)); e.settle(3000); vms.sampleHit(pad, 100)
        }
    }
    private var micAsked = false
    @Volatile private var micOpening = false

    /** True when a hold can be recorded: opens the microphone on the way, and asks for it once. */
    private fun micReady(): Boolean {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (!micAsked) { micAsked = true; requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 74) }
            return false
        }
        if (vms.sampler.mic !== mic) vms.sampler.mic = mic
        if (!mic.live) { mic.start(); return false }      // the first hold opens it: the next one records
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        density = resources.displayMetrics.density
        engine = VmsEngine(this)
        vms.focus(VmsFocus.Grid)
        if (intent?.getBooleanExtra(EXTRA_ROOM, false) == true) engine.room(true)
        words = mapOf("Bass" to R.string.vms_bass, "Source" to R.string.vms_source, "Filter" to R.string.vms_filter,
            "Saw" to R.string.vms_saw, "Square" to R.string.vms_square, "Sub" to R.string.vms_sub, "Before" to R.string.vms_before,
            "After" to R.string.vms_after, "Key held" to R.string.vms_key_held, "Wave" to R.string.vms_wave, "Octave" to R.string.vms_octave,
            "Glide" to R.string.vms_glide, "Attack" to R.string.vms_attack, "Decay" to R.string.vms_decay, "Sustain" to R.string.vms_sustain,
            "Release" to R.string.vms_release, "Cutoff" to R.string.vms_cutoff, "Resonance" to R.string.vms_resonance,
            "Envelope" to R.string.vms_envelope, "Drive" to R.string.vms_drive, "Env amount" to R.string.vms_env_amount,
            "Drums" to R.string.vms_drums, "Voice" to R.string.vms_voice, "Pattern" to R.string.vms_pattern, "Tempo" to R.string.vms_tempo,
            "Tune" to R.string.vms_tune, "Tone" to R.string.vms_tone, "Level" to R.string.vms_level, "Kick" to R.string.vms_kick,
            "Snare" to R.string.vms_snare, "Hat" to R.string.vms_hat, "Open hat" to R.string.vms_open_hat, "Low tom" to R.string.vms_low_tom,
            "High tom" to R.string.vms_high_tom, "Clap" to R.string.vms_clap, "Perc" to R.string.vms_perc, "Accent" to R.string.vms_accent,
            BassPicture.HINT_PLAYING to R.string.vms_hint_record_playing, BassPicture.HINT_STOPPED to R.string.vms_hint_record_stopped,
            "Swing" to R.string.vms_swing, VmsPicture.HINT_SLOT_PLAYING to R.string.vms_hint_slot_playing,
            VmsPicture.HINT_SLOT_STOPPED to R.string.vms_hint_slot_stopped, VmsPicture.HINT_SLOT_EMPTY to R.string.vms_hint_slot_empty,
            "Sampler" to R.string.vms_sampler, "Pads" to R.string.vms_pads, "Tape" to R.string.vms_tape, "My sounds" to R.string.vms_my_sounds,
            "Mix" to R.string.vms_mix, "Songs" to R.string.vms_songs, "Song" to R.string.vms_song, "Volume" to R.string.vms_volume,
            "Where" to R.string.vms_where, "How wide" to R.string.vms_width, "full" to R.string.vms_mix_full, "solo" to R.string.vms_mix_solo,
            "front" to R.string.vms_mix_front, "behind" to R.string.vms_mix_behind, "left" to R.string.vms_mix_left, "right" to R.string.vms_mix_right, "front left" to R.string.vms_mix_front_left, "front right" to R.string.vms_mix_front_right, "behind left" to R.string.vms_mix_behind_left, "behind right" to R.string.vms_mix_behind_right, "middle" to R.string.vms_mix_middle, "one spot" to R.string.vms_mix_spot, "all around" to R.string.vms_mix_around)
        build()
    }

    /** The phone was turned: the same instrument, laid out for the new shape. The sound carries on. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        gl?.onPause()
        build()
        if (resumed) gl?.onResume()
    }

    private fun word(w: String) = words[w]?.let { getString(it) } ?: w

    private fun colorOf(m: VmsMachine) = Design.accent(when (m) { VmsMachine.DRUMS -> 1; VmsMachine.BASS -> 0; VmsMachine.SAMPLER -> 3 })

    private fun build() {
        wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
        machines.clear(); tabs.clear(); chips.clear()
        // a fresh picture for the fresh drawing surface
        picture = VmsPicture().also { it.words = ::word }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.BLACK); fitsSystemWindows = true }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(if (wide) 2 else 8), dp(12), 0) }
        // upright, the machines have a line of their own: beside the transport there is no room for four names
        val machineRow = if (wide) bar else LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        for (m in VmsMachine.values()) {
            val t = TextView(this).apply {
                text = word(m.label); textSize = 18f; typeface = light; setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener { vms.show(lastView[m.ordinal]) }
            }
            machines.add(t); machineRow.addView(t)
        }
        mix = TextView(this).apply {
            text = word("Mix"); textSize = 18f; typeface = light; setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { vms.show(VmsView.MIX) }
        }.also { machineRow.addView(it) }
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(if (wide) 10 else 8), 0, dp(8), 0) }
        for (i in 0 until 4) {
            val t = TextView(this).apply { textSize = 16f; typeface = light; setPadding(dp(8), dp(8), dp(10), dp(8)) }
            tabs.add(t); tabRow.addView(t)
        }
        // what this picture's handles are called: touching a name picks its handle on the drawing
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(2), dp(8), dp(2)) }
        for (i in 0 until 4) {
            val c = TextView(this).apply { textSize = 14f; typeface = light; gravity = Gravity.CENTER; setPadding(dp(4), dp(if (wide) 8 else 10), dp(4), dp(if (wide) 8 else 10)) }
            chips.add(c); chipRow.addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        this.chipRow = chipRow
        play = PlayButton(this)
        record = RecordButton(this)
        tempo = TextView(this).apply { textSize = 16f; typeface = light; setTextColor(Design.DIM); gravity = Gravity.CENTER_VERTICAL; minWidth = dp(34) }
        // where the sound is: this phone, or the room's walls with the phone as their control surface. A touch changes it.
        where = TextView(this).apply {
            textSize = 15f; typeface = light; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { engine.room(!engine.room); sync() }
        }
        if (wide) {
            bar.addView(tabRow)
            bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            bar.addView(where)
        }
        bar.addView(play, LinearLayout.LayoutParams(dp(46), dp(40)))
        bar.addView(record, LinearLayout.LayoutParams(dp(44), dp(40)))
        bar.addView(tempo)
        if (!wide) { bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)); bar.addView(where) }
        // pad layout plan VP3: the walls' songs (a list: play one, copy, name, lock, the bin)
        bar.addView(TextView(this).apply {
            text = "♫"; textSize = 20f; typeface = light; gravity = Gravity.CENTER; setTextColor(Design.DIM)
            contentDescription = getString(R.string.vms_songs)
            setOnClickListener { VmsSongsDialog(this@VmsActivity).show() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        // SMC-PAD plan PD8: "?" starts VMS-1's first lesson on the walls (VMS-1 opens there if it is not on); the
        // phone's own touches then move it on, since the walls' instrument is what changes (room sound on)
        bar.addView(TextView(this).apply {
            text = "?"; textSize = 20f; typeface = light; gravity = Gravity.CENTER; setTextColor(Design.DIM)
            contentDescription = getString(R.string.vms_lesson)
            setOnClickListener {
                if (!engine.room) { engine.room(true); sync() }
                Net.post("/api/tutorial/start?id=vms_first_beat&input=phone&open=1") { r ->
                    runOnUiThread {
                        val ok = r?.optBoolean("ok") == true
                        android.widget.Toast.makeText(this@VmsActivity, if (ok) R.string.vms_lesson_started else R.string.vms_lesson_failed, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        root.addView(bar)
        if (!wide) { root.addView(machineRow); root.addView(tabRow) }

        val surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(Renderer(picture))
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        gl = surface
        overlay = Overlay(this)
        val stage = FrameLayout(this)
        stage.addView(surface, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        stage.addView(overlay, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        root.addView(stage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        if (!wide) root.addView(chipRow)
        slotRow = SlotRow(this)
        // (sideways the handles' names and the slots share a line)
        if (wide) root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(chipRow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(slotRow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38)))
        else root.addView(slotRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)))
        pads = Pads(this)
        root.addView(pads, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, padsHeight(vms.view)))
        setContentView(root)
        shownView = null; shownWhere = -1
        sync()
    }

    private fun dp(v: Int) = (v * density).toInt()

    /** Upright, the eight drum pads stand in two rows of four, so each has room for its name. */
    private fun padsHeight(view: VmsView) = when {
        // (the sampler's pads are the picture itself; under its pattern and its tape they stand in two rows of eight)
        view == VmsView.PADS -> 0
        view.machine == VmsMachine.SAMPLER -> dp(if (wide) 84 else 112)
        else -> dp(if (wide) 68 else if (view.machine == VmsMachine.DRUMS) 136 else 104)
    }

    /** Brings the views on top in line with the instrument: it changes under a finger on the picture too. */
    private fun sync() {
        val v = vms
        val view = v.view
        val focus = v.focus
        val bpm = v.clock.bpm.toInt()
        val playing = v.clock.playing
        val recording = v.clock.recording
        if (view != shownView) {
            val machine = view.machine
            // (the Mix and the Songs are no machine's: no machine is lit, and there are no pictures or handle names to pick from)
            val own = view.own
            if (own != null) lastView[own.ordinal] = view
            machines.forEachIndexed { i, t -> t.setTextColor(if (i == own?.ordinal) colorOf(machine) else Design.DIM) }
            mix?.setTextColor(if (view == VmsView.MIX) Design.TEXT else Design.DIM)
            val views = if (own == null) emptyList() else VmsView.of(machine)
            tabs.forEachIndexed { i, t ->
                if (i < views.size) {
                    t.visibility = View.VISIBLE; t.text = word(views[i].label); t.setTextColor(if (views[i] == view) Design.TEXT else Design.DIM)
                    t.setOnClickListener { vms.show(views[i]) }
                } else t.visibility = View.GONE
            }
            val handles = if (own == null) emptyList() else view.handles
            chips.forEachIndexed { i, c ->
                if (i < handles.size) { c.visibility = View.VISIBLE; c.text = word(handles[i].second); c.setOnClickListener { vms.focus(handles[i].first) } }
                else c.visibility = View.INVISIBLE
            }
            // a picture without handles of its own (the bass's pattern) gets the row's room, where the row has its own
            chipRow?.visibility = if (handles.isEmpty()) View.GONE else View.VISIBLE
            if (shownView?.machine != machine || padsHeight(shownView!!) != padsHeight(view)) { pads.layoutParams = pads.layoutParams.apply { height = padsHeight(view) }; pads.reset() }
            shownFocus = null
        }
        // (the Mix's handles have no names in the row: they are dragged on the picture)
        if (focus != shownFocus && view.own != null) view.handles.forEachIndexed { i, (f, _) -> chips.getOrNull(i)?.setTextColor(if (f == focus) Design.TEXT else Design.DIM) }
        if (bpm != shownBpm) tempo.text = "$bpm"
        // "Phone", or "Walls": dim while the room's instrument is still being looked for
        val place = if (!engine.room) 0 else if (engine.linked) 2 else 1
        if (place != shownWhere) {
            shownWhere = place
            where.text = getString(if (place == 0) R.string.vms_on_phone else R.string.vms_on_walls)
            where.setTextColor(if (place == 2) Design.TEXT else Design.DIM)
            where.alpha = if (place == 1) 0.5f else 1f
        }
        if (playing != shownPlaying || view != shownView) play.invalidate()
        slotRow.check()
        if (recording != shownRecording) record.invalidate()
        shownView = view; shownFocus = focus; shownBpm = bpm; shownPlaying = playing; shownRecording = recording
        songs(view)
    }

    /**
     * The Songs picture's places. Playing the walls' instrument they are the walls' songs, asked of the paired wall now
     * and then while the picture is on show; the phone's own instrument keeps one session, which the picture shows as
     * its one song.
     */
    private fun songs(view: VmsView) {
        if (!engine.room) { wallSongs = null; picture.songs = null; return }
        picture.songs = if (wallSongs != null) tiles else null
        val now = android.os.SystemClock.elapsedRealtime()
        if (view != VmsView.SONGS || now - songsAt < SONGS_MS) return
        songsAt = now
        Net.get("/api/vms/songs") { o ->
            val list = o?.optJSONArray("songs") ?: return@get
            val all = arrayOfNulls<VmsSongTile>(io.github.bogdanr.polyorama.core.vms.VmsSongs.PLACES)
            for (i in 0 until list.length()) {
                val e = list.getJSONObject(i)
                val place = e.optInt("place", -1)
                if (place in all.indices) all[place] = VmsSongTile(e.optString("name"), e.optInt("colour"), e.optInt("tempo"), e.optBoolean("locked"), VmsSongTile.FULL)
            }
            wallSongs = all
        }
    }

    override fun onResume() {
        super.onResume()
        if (!engine.start()) { android.widget.Toast.makeText(this, R.string.vms_audio_busy, android.widget.Toast.LENGTH_LONG).show(); finish(); return }
        resumed = true
        gl?.onResume()
    }

    override fun onPause() {
        resumed = false
        micOpening = false; mic.stop()
        gl?.onPause()
        engine.stop()
        super.onPause()
    }

    private inner class Renderer(private val pic: VmsPicture) : GLSurfaceView.Renderer {
        private var w = 1
        private var h = 1
        private var fails = 0
        override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) { pic.created() }
        override fun onSurfaceChanged(g: GL10?, width: Int, height: Int) { w = width; h = height; GLES30.glViewport(0, 0, width, height) }
        override fun onDrawFrame(g: GL10?) {
            // the sampler's pads are on the screen: its microphone is open (so a hold has what came just before it), else closed
            if (vms.view == VmsView.PADS || vms.view == VmsView.TAPE) { if (!mic.live && !micOpening && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) { micOpening = true; vms.sampler.mic = mic; mic.start() } }
            else if (mic.live || micOpening) { micOpening = false; mic.stop() }
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            try {
                val now = engine.step()
                pic.draw(vms, now, w, h, w / density, h / density, 0f, 0f, w / density, h / density, VmsMetrics.PHONE)
                fails = 0
                overlay.postInvalidateOnAnimation()
            } catch (t: Throwable) {
                // One bad frame is skipped; a run of them closes the screen instead of freezing it.
                if (fails++ == 0) android.util.Log.e("vms", "frame", t)
                if (fails == 120) runOnUiThread { finish() }
            }
        }
    }

    /** Play while stopped, Stop while playing: the button shows what a touch will do. */
    private inner class PlayButton(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        init { setOnClickListener { vms.play(!vms.clock.playing); invalidate() } }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val s = 9f * density
            paint.color = colorOf(vms.view.machine)
            if (vms.clock.playing) canvas.drawRoundRect(cx - s, cy - s, cx + s, cy + s, 2.5f * density, 2.5f * density, paint)
            else { path.rewind(); path.moveTo(cx - s * 0.8f, cy - s * 1.1f); path.lineTo(cx + s * 1.1f, cy); path.lineTo(cx - s * 0.8f, cy + s * 1.1f); path.close(); canvas.drawPath(path, paint) }
        }
    }

    /** Record: a ring while off, a lit disc while on. */
    private inner class RecordButton(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        init { setOnClickListener { vms.record(!vms.clock.recording); invalidate() } }
        override fun onDraw(canvas: Canvas) {
            val on = vms.clock.recording
            paint.color = if (on) Design.ALERT else Design.DIM
            paint.style = if (on) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = 2.5f * density
            canvas.drawCircle(width / 2f, height / 2f, 9f * density, paint)
        }
    }

    /** The picture's words, and the fingers on its handles, on a pattern's steps and on the clearing marks. */
    private inner class Overlay(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        private var held: VmsHandle? = null
        private var startNorm = 0.0
        private var downX = 0f
        private var downY = 0f
        private var drawing = false         // the finger is drawing on a pattern
        private var clearing = false        // the finger is on a clearing mark
        private var dragged = false         // the finger has moved the handle it holds: no longer a press
        private var pressed: (() -> Unit)? = null   // what a press that ends here does: on a handle, a movement's lane, a drum voice's name

        override fun onDraw(canvas: Canvas) {
            sync()
            for (l in picture.labels) {
                paint.color = l.color
                paint.textSize = l.size * density
                paint.textAlign = when (l.align) { VmsLabel.CENTRE -> Paint.Align.CENTER; VmsLabel.RIGHT -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
                canvas.drawText(l.text, l.x * density, l.y * density, paint)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val x = e.x / density
            val y = e.y / density
            val v = vms
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    release()
                    downX = x; downY = y
                    picture.targets.firstOrNull { it.hold && hypot(it.x - x, it.y - y) < MARK_REACH }?.let { v.clearHold(it.id); clearing = true; return true }
                    // the sampler's pads: a touch strikes the pad under it, and lets it go when it lifts
                    if (v.view.machine == VmsMachine.SAMPLER && (v.view == VmsView.PADS || v.shelf.open)) {
                        val kit = io.github.bogdanr.polyorama.agent.scene.vms.SamplerPicture.KIT_ID
                        picture.targets.firstOrNull { !it.hold && (it.id == kit || it.id == kit + 1) && Math.abs(it.x - x) <= it.halfW && Math.abs(it.y - y) <= it.halfH }?.let { v.kit(if (it.id == kit) -1 else 1, true); return true }
                        val first = io.github.bogdanr.polyorama.agent.scene.vms.SamplerPicture.PAD_ID
                        picture.targets.firstOrNull { !it.hold && it.id in first until first + io.github.bogdanr.polyorama.core.vms.VmsInstrument.SAMPLER_PADS && Math.abs(it.x - x) <= it.halfW && Math.abs(it.y - y) <= it.halfH }
                            ?.let { t ->
                                struck = t.id - first
                                // an empty pad held records with the phone's own microphone; one that holds a sound is struck
                                if (!v.sampler.pads[struck].full && micReady()) { recording = true; v.sampleRec(struck, true, own = true) }
                                else v.sampleHit(struck, 100)
                            }
                        return true
                    }
                    // the tape machine: the tape is wound under the head, a mark near the finger is moved, a tap plays from the head
                    if (v.view == VmsView.TAPE) { taping = picture.pads.tapeAt(x, width / density, MARK_REACH); tapeX = x; tapeLeft = 0f; 
                        // (a sound that is held or goes round is stopped by the next tap)
                        pressed = { val round = v.sampler.pads[v.padCell].cut.mode != io.github.bogdanr.polyorama.core.sampler.PadMode.ONCE; if (round && turning) v.sampleEdit(Edit.STOP) else v.sampleEdit(Edit.PLAY, 100); turning = round && !turning }
                        return true
                    }
                    // a pattern's steps, but only of the picture that is on show: another picture has none
                    val g = picture.grid.takeIf { picture.gridView == v.view }
                    val cell = g?.cellAt(x, y) ?: -1
                    if (g != null && cell >= 0) {
                        if (v.view == VmsView.CLIPS) picture.clips.rows.getOrNull(cell / g.steps)?.let { p -> v.clipTouch(p, cell % g.steps); drawing = true }
                        else if (v.view == VmsView.PATTERN) { v.gridTouch(cell / DrumPattern.STEPS, cell % DrumPattern.STEPS); drawing = true; pads.invalidate() }
                        else picture.gridNotes.getOrNull(cell / g.steps)?.let { note -> v.lineTouch(cell % g.steps, note); drawing = true }
                        return true
                    }
                    // the handle under the cursor first (two may sit on one spot), else the nearest
                    val handles = picture.handles
                    val near = handles.firstOrNull { it.focus == v.focus && hypot(it.x - x, it.y - y) < REACH } ?: handles.minByOrNull { hypot(it.x - x, it.y - y) }?.takeIf { hypot(it.x - x, it.y - y) < REACH }
                    near?.let { held = it; pressed = { vms.press(it.focus) }; v.focus(it.focus); v.hold(it.focus, true); startNorm = v.norm(it.focus) }
                    // beside the handles, the picture's press areas: a movement's lane, a drum voice's name
                    if (near == null) picture.targets.firstOrNull { !it.hold && Math.abs(it.x - x) <= it.halfW && Math.abs(it.y - y) <= it.halfH }
                        ?.let { t -> pressed = { vms.pressId(t.id) } }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (taping >= 0) {
                        if (!dragged && hypot(x - downX, y - downY) > SLOP) { dragged = true; tapeX = x }
                        if (dragged) {
                            // (the tape follows the finger: moved to the right, what came earlier is under the head. What is too little to send waits)
                            tapeLeft += picture.pads.tapePart(x - tapeX) * (if (taping == 0) -1 else 1) * Edit.UNIT; tapeX = x
                            val whole = tapeLeft.toInt()
                            if (Math.abs(whole) >= 16) { tapeLeft -= whole; v.sampleEdit(when (taping) { 1 -> Edit.START; 2 -> Edit.END; else -> Edit.WIND }, whole) }
                        }
                    } else if (drawing) {
                        val g = picture.grid.takeIf { picture.gridView == v.view } ?: return true
                        if (v.view == VmsView.CLIPS) { if (rows.isEmpty()) rows = picture.clips.rows; rows.getOrNull(g.nearRow(y))?.let { p -> v.clipDrag(p, g.nearStep(x)) } }
                        else if (v.view == VmsView.PATTERN) { v.gridDrag(g.nearRow(y), g.nearStep(x)); pads.invalidate() }
                        else picture.gridNotes.getOrNull(g.nearRow(y))?.let { note -> v.lineDrag(g.nearStep(x), note) }
                    } else {
                        // a finger that stays where it landed is pressing, not dragging
                        if (!dragged && hypot(x - downX, y - downY) > SLOP) dragged = true
                        if (dragged) held?.let {
                            val moved = if (it.horizontal) (x - downX) / it.span else (downY - y) / it.span
                            v.set(it.focus, (startNorm + moved).coerceIn(0.0, 1.0))
                        }
                    }
                }
                MotionEvent.ACTION_UP -> { val p = pressed; val was = dragged; release(); if (p != null && !was) { p(); pads.invalidate() } }
                MotionEvent.ACTION_CANCEL -> release()
            }
            return true
        }

        /** The sampler's pad a finger holds; -1 = none. [recording]: the hold is a take. */
        private var struck = -1
        private var recording = false
        /** What the finger holds of the tape ([io.github.bogdanr.polyorama.agent.scene.vms.SamplerPicture.tapeAt]); -1 = nothing. */
        private var taping = -1
        private var tapeX = 0f
        private var tapeLeft = 0f
        private var turning = false
        /** The sampler's rows as they were when a stroke began (a stroke that empties a row must not move the others). */
        private var rows = IntArray(0)

        private fun release() {
            held?.let { vms.hold(it.focus, false) }
            if (struck >= 0) { if (recording) { recording = false; vms.sampleRec(struck, false) } else vms.sampleOff(struck); struck = -1 }
            if (clearing) vms.clearRelease()
            taping = -1; rows = IntArray(0)
            held = null; drawing = false; clearing = false; dragged = false; pressed = null
        }
    }

    /**
     * The machine's eight pattern slots, then Undo and Redo. A slot is a numbered square: faint while empty, outlined
     * when it holds a pattern, filled in the machine's colour while it plays; one queued for the next bar is outlined
     * in that colour and fills up as the bar line nears. A touch plays a slot, a long touch empties it (Undo brings it back).
     */
    private inner class SlotRow(ctx: Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textAlign = Paint.Align.CENTER; textSize = 14f * density }
        private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val box = RectF()
        private val path = Path()
        private var shown = ""
        private var downAt = 0L
        private var downOn = -1
        private var longDone = false
        private val long = Runnable { longPress() }

        init { isHapticFeedbackEnabled = true }

        private val machine get() = vms.view.machine
        private val iconW get() = 44f * density
        private val slotsW get() = width - 2 * iconW - 12f * density
        private val pitch get() = slotsW / DrumEngine.SLOTS

        /** Redrawn only when something it shows changed, or while a slot waits for its bar. */
        fun check() {
            val m = machine
            val key = buildString {
                append(m.ordinal); for (k in 0 until DrumEngine.SLOTS) append(vms.slotState(m, k))
                append(vms.history.canUndo); append(vms.history.canRedo)
            }
            val waiting = (0 until DrumEngine.SLOTS).any { vms.slotState(m, it) == io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_QUEUED }
            if (key != shown || waiting) { shown = key; invalidate() }
        }

        override fun onDraw(canvas: Canvas) {
            val m = machine
            val color = colorOf(m)
            val left = vms.barLeft().toFloat()
            val gap = 6f * density
            val side = minOf(pitch - gap, height - 10f * density)
            val cy = height / 2f
            val r = 5f * density
            for (k in 0 until DrumEngine.SLOTS) {
                val cx = 8f * density + pitch * (k + 0.5f)
                box.set(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
                val state = vms.slotState(m, k)
                when (state) {
                    io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_PLAYING -> { fill.color = color; canvas.drawRoundRect(box, r, r, fill); num.color = Design.BLACK }
                    io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_QUEUED -> {
                        edge.color = color; canvas.drawRoundRect(box, r, r, edge)
                        val inner = (side - 8f * density) * (1f - left)
                        if (inner > 1f) { fill.color = Design.mix(Design.BLACK, color, 0.55f); canvas.drawRoundRect(cx - inner / 2, cy - inner / 2, cx + inner / 2, cy + inner / 2, r / 2, r / 2, fill) }
                        num.color = Design.TEXT
                    }
                    io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_FULL -> { edge.color = Design.DIM; canvas.drawRoundRect(box, r, r, edge); num.color = Design.TEXT }
                    else -> { edge.color = Design.FAINT; canvas.drawRoundRect(box, r, r, edge); num.color = Design.DIM }
                }
                canvas.drawText("${k + 1}", cx, cy + num.textSize * 0.35f, num)
            }
            // Undo, Redo: an arrow curling back, and one curling on
            val can = arrayOf(vms.history.canUndo, vms.history.canRedo)
            for (i in 0..1) {
                val cx = width - iconW * (if (i == 0) 1.5f else 0.5f) - 4f * density
                val s = 8f * density
                val dir = if (i == 0) -1f else 1f
                arrow.color = if (can[i]) Design.TEXT else Design.FAINT
                path.rewind()
                path.moveTo(cx + dir * s, cy + s * 0.8f)
                path.cubicTo(cx + dir * s * 1.2f, cy - s * 0.6f, cx - dir * s * 0.2f, cy - s * 0.9f, cx - dir * s, cy - s * 0.3f)
                canvas.drawPath(path, arrow)
                path.rewind()
                path.moveTo(cx - dir * s * 0.25f, cy - s * 0.95f); path.lineTo(cx - dir * s, cy - s * 0.3f); path.lineTo(cx - dir * s * 0.2f, cy + s * 0.25f)
                canvas.drawPath(path, arrow)
            }
            if ((0 until DrumEngine.SLOTS).any { vms.slotState(m, it) == io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_QUEUED }) postInvalidateOnAnimation()
        }

        /** What a finger at [x] is on: a slot 0-7, [UNDO], [REDO], or -1. */
        private fun at(x: Float): Int = when {
            x >= width - iconW - 4f * density -> REDO
            x >= width - 2 * iconW - 4f * density -> UNDO
            x >= 8f * density && x < 8f * density + slotsW -> ((x - 8f * density) / pitch).toInt().coerceIn(0, DrumEngine.SLOTS - 1)
            else -> -1
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downOn = at(e.x); downAt = SystemClock.uptimeMillis(); longDone = false
                    if (downOn in 0 until DrumEngine.SLOTS) postDelayed(long, LONG_MS)
                }
                MotionEvent.ACTION_MOVE -> if (at(e.x) != downOn) { removeCallbacks(long); downOn = -1 }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(long)
                    if (!longDone) when (val on = downOn) {
                        UNDO -> vms.undo()
                        REDO -> vms.redo()
                        in 0 until DrumEngine.SLOTS -> vms.pickSlot(machine, on)
                    }
                    downOn = -1; shown = ""; invalidate(); pads.invalidate()
                }
                MotionEvent.ACTION_CANCEL -> { removeCallbacks(long); downOn = -1 }
            }
            return true
        }

        /** A long touch on a slot that holds something empties it. */
        private fun longPress() {
            val k = downOn
            if (k !in 0 until DrumEngine.SLOTS || vms.slotState(machine, k) == io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_EMPTY) return
            longDone = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            vms.clearSlot(machine, k)
            android.widget.Toast.makeText(this@VmsActivity, getString(R.string.vms_slot_emptied, k + 1), android.widget.Toast.LENGTH_SHORT).show()
            shown = ""; invalidate()
        }
    }

    /**
     * The pads. Drums: the eight voices; a touch strikes one and makes it the voice the picture shows. Bass: eight notes
     * of A minor from A1 (the rows of its pattern); the last pad touched sounds for as long as it is held, sliding from one to another glides.
     */
    private inner class Pads(ctx: Context) : View(ctx) {
        private val notes = BassPattern.SCALE
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
        private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textAlign = Paint.Align.CENTER; textSize = 13f * density }
        private val box = RectF()
        private val down = LinkedHashMap<Int, Int>()      // pointer id -> pad, in the order they went down
        private var sounding = -1
        private val struck = LongArray(8)                 // when each drum pad was last touched, for its flash

        private val drums get() = vms.view.machine == VmsMachine.DRUMS
        private val sampler get() = vms.view.machine == VmsMachine.SAMPLER
        private val cols get() = if (drums && !wide) 4 else 8
        private val rows get() = if (sampler || drums && !wide) 2 else 1
        private val pose = io.github.bogdanr.polyorama.core.sampler.CreaturePose()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        /** The sampler's creatures on their pads, drawn with the views' own lines. */
        private val ink = object : io.github.bogdanr.polyorama.core.sampler.CreatureInk {
            lateinit var canvas: Canvas
            override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) { line.color = colour or OPAQUE; line.strokeWidth = width; canvas.drawLine(ax, ay, bx, by, line) }
            override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) { fill.color = colour or OPAQUE; canvas.drawCircle(cx, cy, radius, fill) }
        }

        /** Two rows of the sampler's sounds, 1 to 8 over 9 to 16, each its creature; the one in hand is outlined. */
        private fun sounds(canvas: Canvas) {
            ink.canvas = canvas
            val gap = 6 * density
            val pw = (width - gap * (cols + 1)) / cols; val ph = (height - gap * (rows + 1)) / rows
            for (i in 0 until 16) {
                val left = gap + (i % cols) * (pw + gap); val top = gap * 0.5f + (i / cols) * (ph + gap)
                box.set(left, top, left + pw, top + ph)
                edge.color = if (i == vms.padCell) Design.TEXT else Design.FAINT
                canvas.drawRoundRect(box, 8 * density, 8 * density, edge)
                val p = vms.sampler.pads[i]
                if (!p.full) continue
                vms.sampler.pose(i, pose)
                io.github.bogdanr.polyorama.core.sampler.Creature.draw(p.shape, pose, box.centerX(), box.centerY(), minOf(pw, ph) * 0.46f, 1.6f * density, ink)
            }
            postInvalidateOnAnimation()     // (they breathe)
        }

        /** The machine changed: nothing is held any more. */
        fun reset() { for (p in down.values) if (held) vms.sampleOff(p); held = false; down.clear(); sounding = -1; requestLayout(); invalidate() }

        private fun pad(x: Float, y: Float): Int {
            val c = (x / width * cols).toInt().coerceIn(0, cols - 1)
            val r = (y / height * rows).toInt().coerceIn(0, rows - 1)
            return r * cols + c
        }

        override fun onDraw(canvas: Canvas) {
            if (sampler) { sounds(canvas); return }
            val gap = 8 * density
            val pw = (width - gap * (cols + 1)) / cols
            val ph = (height - gap * (rows + 1)) / rows
            val isDrums = drums
            val color = colorOf(vms.view.machine)
            val now = SystemClock.uptimeMillis()
            var again = false
            for (i in 0 until 8) {
                val left = gap + (i % cols) * (pw + gap)
                val top = gap * 0.5f + (i / cols) * (ph + gap)
                box.set(left, top, left + pw, top + ph)
                if (isDrums) {
                    val v = DrumEngine.VOICES[i]
                    val k = (1f - (now - struck[i]) / FLASH_MS).coerceIn(0f, 1f)
                    if (k > 0f) { fill.color = Design.mix(Design.BLACK, color, k * k); canvas.drawRoundRect(box, 8 * density, 8 * density, fill); again = true }
                    val selected = v == vms.drums.voice
                    edge.color = if (selected) color else Design.FAINT
                    canvas.drawRoundRect(box, 8 * density, 8 * density, edge)
                    name.color = if (k > 0.5f) Design.BLACK else if (selected) Design.TEXT else Design.DIM
                    canvas.drawText(word(v.label), box.centerX(), box.centerY() + name.textSize * 0.35f, name)
                } else {
                    edge.color = if (i == 0 || i == 7) Design.DIM else Design.FAINT
                    fill.color = color
                    if (i == sounding) canvas.drawRoundRect(box, 8 * density, 8 * density, fill) else canvas.drawRoundRect(box, 8 * density, 8 * density, edge)
                }
            }
            if (again) postInvalidateOnAnimation()
        }

        /** True while [down] holds the sampler's pads. */
        private var held = false

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (sampler) {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> { val p = pad(e.getX(e.actionIndex), e.getY(e.actionIndex)); held = true; down[e.getPointerId(e.actionIndex)] = p; vms.sampleHit(p, 100) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                        down.remove(e.getPointerId(e.actionIndex))?.let { vms.sampleOff(it) }
                        if (e.actionMasked != MotionEvent.ACTION_POINTER_UP) { for (p in down.values) vms.sampleOff(p); down.clear(); held = false }
                    }
                }
                return true
            }
            if (drums) {
                if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                    val p = pad(e.getX(e.actionIndex), e.getY(e.actionIndex))
                    vms.voice(DrumEngine.VOICES[p], strike = true)
                    struck[p] = SystemClock.uptimeMillis()
                    invalidate()
                }
                return true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> play(e.getPointerId(e.actionIndex), pad(e.getX(e.actionIndex), 0f))
                MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) { val id = e.getPointerId(i); val p = pad(e.getX(i), 0f); if (down[id] != p) play(id, p) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    down.remove(e.getPointerId(e.actionIndex))
                    if (e.actionMasked != MotionEvent.ACTION_POINTER_UP) down.clear()
                    val last = down.values.lastOrNull()
                    if (last == null) { if (engine.running) vms.noteOff(); sounding = -1 } else if (last != sounding) { if (engine.running) vms.noteBack(notes[last]); sounding = last }
                    invalidate()
                }
            }
            return true
        }

        private fun play(pointer: Int, p: Int) {
            down.remove(pointer); down[pointer] = p
            if (p != sounding) { if (engine.running) vms.note(notes[p]); sounding = p; invalidate() }
        }
    }

    companion object {
        /** Start with the room's walls as the instrument, the phone as their control surface. */
        const val EXTRA_ROOM = "room"
        /** How often the walls are asked for their songs while the Songs picture is on show. */
        const val SONGS_MS = 2000L
        /** How near a finger must land to take a handle, in dp. */
        const val REACH = 44f
        /** The same for a clearing mark, which stands close to the last step. */
        const val MARK_REACH = 24f
        /** How far a finger may wander and still be pressing, in dp. */
        const val SLOP = 8f
        /** How long a struck pad stays lit. */
        const val FLASH_MS = 160f
        /** How long a touch on a slot is held to empty it. */
        const val LONG_MS = 550L
        private const val OPAQUE = 0xFF000000.toInt()
        private const val UNDO = 100
        private const val REDO = 101
    }
}
