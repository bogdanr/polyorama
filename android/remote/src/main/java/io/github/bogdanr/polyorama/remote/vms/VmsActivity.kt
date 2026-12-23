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
import io.github.bogdanr.polyorama.agent.scene.vms.DeskPicture
import io.github.bogdanr.polyorama.agent.scene.vms.PartsPicture
import io.github.bogdanr.polyorama.agent.scene.vms.SamplerPicture
import io.github.bogdanr.polyorama.agent.scene.vms.VmsHandPage
import io.github.bogdanr.polyorama.agent.scene.vms.VmsHandle
import io.github.bogdanr.polyorama.agent.scene.vms.VmsLabel
import io.github.bogdanr.polyorama.agent.scene.vms.VmsMetrics
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPicture
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit
import io.github.bogdanr.polyorama.agent.scene.vms.BassPicture
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.DrumPattern
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsClock
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.remote.Net
import io.github.bogdanr.polyorama.remote.R
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/**
 * VMS-1 on the phone: the control surface of the instrument on the walls, or, away from them, an instrument of its own.
 *
 * Six pages, always one touch away: the Songs, the song's Parts, the three machines (each with its own pictures), the
 * Mixer. The switch in the top bar says what is played, "Phone" or "Walls"; when VMS-1 already runs on the walls the
 * phone opens as their surface by itself. Until a page is chosen here it shows what the walls show; from then on it
 * stays on its own page ([io.github.bogdanr.polyorama.core.vms.VmsInstrument.pin]) while others play elsewhere, and
 * the walls go where the phone goes.
 *
 * Every finger is its own ([Overlay]): four faders, or four pads, at once. A handle on a picture is dragged directly;
 * a pattern is drawn with a finger; the tape is wound under the head and its marks are dragged. Upright the rows
 * stack; sideways the pages stand in a column on the left, so the picture keeps the height.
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
    private lateinit var where: WhereSwitch
    private lateinit var songs: VmsSongsPanel
    private lateinit var tape: VmsTapeBar
    private lateinit var hint: TextView
    private lateinit var undo: ArrowButton
    private lateinit var redo: ArrowButton
    private var chipRow: View? = null
    private var tabRow: View? = null
    private var slotBox: View? = null
    private lateinit var tempo: TempoField
    private lateinit var words: Map<String, Int>
    private val navs = ArrayList<TextView>()
    private val tabs = ArrayList<TextView>()
    private val chips = ArrayList<TextView>()

    /** The pages. A machine's has the pictures of that machine. */
    private enum class Page(val machine: VmsMachine?) { SONGS(null), PARTS(null), DRUMS(VmsMachine.DRUMS), BASS(VmsMachine.BASS), SAMPLER(VmsMachine.SAMPLER), MIXER(null) }
    private var page = Page.DRUMS
    /** The picture each machine was last looked at, to come back to. */
    private val lastView = arrayOf(VmsView.PATTERN, VmsView.LINE, VmsView.PADS)
    /** The Mixer shows the room from above instead of its faders. */
    private var roomView = false
    /** A page was chosen on this phone: it stays on it. Before that it shows what is on show on the walls. */
    private var chosen = false
    /** The person said themselves where the sound is to be: the walls are not taken by themselves any more. */
    private var decided = false

    /** The picture of the page on show, as the walls know it. */
    private val view: VmsView get() = when (page) { Page.SONGS -> VmsView.SONGS; Page.PARTS, Page.MIXER -> VmsView.MIX; else -> lastView[page.machine!!.ordinal] }

    private fun go(p: Page, v: VmsView? = null) {
        chosen = true
        page = p
        if (v != null && p.machine != null) lastView[p.machine.ordinal] = v
        vms.pin(view); vms.show(view)
        sync()
    }
    private var density = 1f
    private var resumed = false
    private var wide = false
    // what the views on top last showed, so they are only touched when something changed
    private var shownFocus: VmsFocus? = null
    private var shownBpm = 0
    private var shownPlaying = false
    private var shownRecording = false
    private var shownWhere = -1
    private var shownPage: String? = null
    private var shownHint = -1

    private val vms get() = engine.vms

    // ---- the sampler's microphone (plan sampler v1): the phone's own, while the pads are on its screen ----
    private val mic = PhoneMic { pad, take ->
        val wav = io.github.bogdanr.polyorama.core.sampler.Wav.write(take.pcm, 1, take.rate)
        if (engine.room) io.github.bogdanr.polyorama.remote.Net.postBody("/api/sampler?do=put&pad=$pad", wav, "audio/wav") { code, o ->
            if (code !in 200..299) android.widget.Toast.makeText(this, o?.optString("error")?.takeIf { it.isNotEmpty() } ?: getString(R.string.vms_sampler_not_kept), android.widget.Toast.LENGTH_LONG).show()
        } else runCatching {
            // the phone alone: the take is the phone's own
            val e = vms.sampler
            e.put(pad, engine.shelf.sampler.put(take.pcm, 1, take.rate)); e.settle(3000); vms.sampleHit(pad, 100)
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
        // (opened by itself, or brought back after the app was put away: the walls are not known yet)
        if (Net.base.isEmpty()) io.github.bogdanr.polyorama.remote.Store(this).load()
        engine = VmsEngine(this)
        if (intent?.getBooleanExtra(EXTRA_ROOM, false) == true) { decided = true; engine.room(true) }
        // (VMS-1 plays on the walls already: this is its control surface. It is never started there without being asked)
        else engine.seek { runOnUiThread { if (!decided && !engine.room && !isFinishing) room(true) } }
        engine.onShelf = { runOnUiThread { if (::songs.isInitialized) songs.tick() } }
        words = mapOf("Room" to R.string.vms_room, "Phone" to R.string.vms_on_phone, "Effects" to R.string.vms_effects, "Space" to R.string.vms_space, "Mute" to R.string.vms_mute, "Bass" to R.string.vms_bass, "Source" to R.string.vms_source, "Filter" to R.string.vms_filter,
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

    /** What is played from now on: the walls' instrument, or the phone's own. */
    private fun room(on: Boolean) {
        overlay.letGo(); pads.reset()
        micOpening = false; mic.stop()
        val ok = synchronized(engine) { engine.room(on) }
        if (!ok) { android.widget.Toast.makeText(this, R.string.vms_audio_busy, android.widget.Toast.LENGTH_LONG).show(); finish(); return }
        chosen = false; shownPage = null; masterAsked = 0; picture.desk.master = -1f
        songs.anew(); sync()
    }

    private fun word(w: String) = words[w]?.let { getString(it) } ?: w

    private fun colorOf(m: VmsMachine) = Design.accent(when (m) { VmsMachine.DRUMS -> 1; VmsMachine.BASS -> 0; VmsMachine.SAMPLER -> 3 })

    private fun build() {
        wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
        navs.clear(); tabs.clear(); chips.clear()
        // a fresh picture for the fresh drawing surface
        picture = VmsPicture().also { it.words = ::word }
        fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val fill = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val root = LinearLayout(this).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setBackgroundColor(Design.BLACK); fitsSystemWindows = true }

        // the pages: a row under the bar, or sideways a column on the left
        val nav = LinearLayout(this).apply { orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        for (p in Page.values()) {
            val t = TextView(this).apply {
                text = when (p) { Page.SONGS -> getString(R.string.vms_page_songs); Page.PARTS -> getString(R.string.vms_page_parts); Page.MIXER -> getString(R.string.vms_page_mixer); else -> word(p.machine!!.label) }
                textSize = if (wide) 16f else 15f; typeface = light; gravity = Gravity.CENTER; maxLines = 1; setPadding(dp(2), 0, dp(2), 0)
                setAutoSizeTextTypeUniformWithConfiguration(10, if (wide) 16 else 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setOnClickListener { go(p) }
            }
            navs.add(t); nav.addView(t, if (wide) LinearLayout.LayoutParams(fill, 0, 1f) else LinearLayout.LayoutParams(0, fill, 1f))
        }
        val tabRow = row().apply { setPadding(dp(6), 0, dp(6), 0) }
        for (i in 0 until 4) {
            val t = TextView(this).apply { textSize = 16f; typeface = light; gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8)) }
            tabs.add(t); tabRow.addView(t)
        }
        this.tabRow = tabRow
        // what this picture's handles are called: touching a name picks its handle on the drawing
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(2), dp(8), dp(2)) }
        for (i in 0 until 4) {
            val c = TextView(this).apply { textSize = 14f; typeface = light; gravity = Gravity.CENTER; setPadding(dp(4), dp(if (wide) 8 else 10), dp(4), dp(if (wide) 8 else 10)) }
            chips.add(c); chipRow.addView(c, LinearLayout.LayoutParams(0, wrap, 1f))
        }
        this.chipRow = chipRow
        play = PlayButton(this)
        record = RecordButton(this)
        tempo = TempoField(this)
        undo = ArrowButton(this, true); redo = ArrowButton(this, false)
        where = WhereSwitch(this)
        val bar = row().apply { setPadding(dp(4), dp(if (wide) 2 else 6), dp(8), 0) }
        val high = dp(if (wide) 40 else 46)
        if (wide) { bar.addView(tabRow); bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        bar.addView(play, LinearLayout.LayoutParams(dp(50), high))
        bar.addView(record, LinearLayout.LayoutParams(dp(42), high))
        bar.addView(tempo, LinearLayout.LayoutParams(dp(54), high))
        bar.addView(undo, LinearLayout.LayoutParams(dp(38), high))
        bar.addView(redo, LinearLayout.LayoutParams(dp(38), high))
        if (!wide) bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(where, LinearLayout.LayoutParams(dp(128), dp(34)))
        val body = if (wide) LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } else root
        if (wide) { root.addView(nav, LinearLayout.LayoutParams(dp(84), fill)); root.addView(body, LinearLayout.LayoutParams(0, fill, 1f)) }
        body.addView(bar)
        if (!wide) { root.addView(nav, LinearLayout.LayoutParams(fill, dp(44))); root.addView(tabRow) }

        val surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(Renderer(picture))
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        gl = surface
        overlay = Overlay(this)
        songs = VmsSongsPanel(this, engine, ::lesson)
        val stage = FrameLayout(this)
        for (v in listOf(surface, overlay, songs)) stage.addView(v, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        body.addView(stage, LinearLayout.LayoutParams(fill, 0, 1f))
        hint = TextView(this).apply { textSize = 15f; setTextColor(VmsSongsPanel.SOFT); gravity = Gravity.CENTER; setPadding(dp(12), dp(4), dp(12), dp(6)) }
        body.addView(hint, LinearLayout.LayoutParams(fill, wrap))
        tape = VmsTapeBar(this) { vms }
        body.addView(tape, LinearLayout.LayoutParams(fill, dp(if (wide) 40 else 58)))
        slotRow = SlotRow(this)
        // (sideways the handles' names and the slots share a line)
        if (wide) body.addView(row().apply {
            addView(chipRow, LinearLayout.LayoutParams(0, wrap, 1f)); addView(slotRow, LinearLayout.LayoutParams(0, fill, 1f)); slotBox = this
        }, LinearLayout.LayoutParams(fill, dp(38)))
        else { root.addView(chipRow); root.addView(slotRow, LinearLayout.LayoutParams(fill, dp(48))); slotBox = slotRow }
        pads = Pads(this)
        body.addView(pads, LinearLayout.LayoutParams(fill, 0))
        setContentView(root)
        shownPage = null; shownWhere = -1; shownHint = -1; shownFocus = null
        sync()
    }

    /** VMS-1's first lesson, on the walls (VMS-1 opens there if it is not on): the phone's own touches move it on. */
    private fun lesson() {
        decided = true
        if (!engine.room) room(true)
        Net.post("/api/tutorial/start?id=vms_first_beat&input=phone&open=1") { r ->
            runOnUiThread {
                val ok = r?.optBoolean("ok") == true
                android.widget.Toast.makeText(this, if (ok) R.string.vms_lesson_started else R.string.vms_lesson_failed, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun dp(v: Int) = (v * density).toInt()

    /** Upright, the eight drum pads stand in two rows of four, so each has room for its name. No machine's page has no pads. */
    private fun padsHeight() = when {
        // (the sampler's pads are the picture itself; under its pattern and its tape they stand in two rows of eight)
        page.machine == null || view == VmsView.PADS -> 0
        page == Page.SAMPLER -> dp(if (wide) 84 else 112)
        else -> dp(if (wide) 68 else if (page == Page.DRUMS) 136 else 104)
    }

    /** The handles a picture has under it, with their names. (The sampler's pattern has the drums' two.) */
    private fun handlesOf(v: VmsView) = when { page.machine == null -> emptyList(); v == VmsView.CLIPS -> VmsView.PATTERN.handles; else -> v.handles }

    private fun show(v: View?, on: Boolean) { val to = if (on) View.VISIBLE else View.GONE; if (v != null && v.visibility != to) v.visibility = to }

    /** Once a frame: brings the views in line with the instrument, which changes under other hands too. */
    private fun sync() {
        val v = vms
        // nobody has chosen a page here yet: the one that is on show on the walls (or was, on the phone)
        if (!chosen && (!engine.room || engine.linked)) {
            val there = v.view
            val own = there.own
            if (own != null) { lastView[own.ordinal] = there; page = Page.values().first { it.machine == own } }
            else if (there == VmsView.SONGS) page = Page.SONGS else if (page != Page.MIXER) page = Page.PARTS
        }
        val view = view
        // (the instrument may be another one than a moment ago: it is told each time, and does nothing when it knows)
        v.pin(if (chosen) view else null)
        val placed = (engine.speakers?.speakers?.size ?: 0) >= 2
        picture.room = engine.speakers
        picture.desk.masterName = if (engine.room) DeskPicture.MASTER else "Phone"
        picture.hand = when (page) { Page.PARTS -> VmsHandPage.PARTS; Page.MIXER -> if (roomView && placed) VmsHandPage.ROOM else VmsHandPage.DESK; else -> null }
        picture.desk.solo = VmsMachine.values().firstOrNull { v.push(it) > 0.99 }
        val key = "$page $view $roomView $placed"
        if (key != shownPage) {
            shownPage = key
            overlay.letGo()
            navs.forEachIndexed { i, t ->
                val p = Page.values()[i]; val on = p == page
                t.setTextColor(if (on) (p.machine?.let { colorOf(it) } ?: Design.TEXT) else VmsSongsPanel.SOFT)
                t.setBackgroundColor(if (on) Design.FAINT else Design.BLACK)
            }
            // the machine's pictures; the Mixer's two sides, where the room can place a sound
            val m = page.machine
            val names: List<Pair<String, () -> Unit>> = if (m != null) VmsView.of(m).map { p -> word(p.label) to { go(page, p) } }
                else if (page == Page.MIXER && placed) listOf(getString(R.string.vms_faders) to { roomView = false }, getString(R.string.vms_room) to { roomView = true }) else emptyList()
            val at = if (m != null) VmsView.of(m).indexOf(view) else if (roomView) 1 else 0
            tabs.forEachIndexed { i, t ->
                show(t, i < names.size)
                if (i < names.size) { t.text = names[i].first; t.setTextColor(if (i == at) Design.TEXT else VmsSongsPanel.SOFT); t.paintFlags = if (i == at) t.paintFlags or Paint.UNDERLINE_TEXT_FLAG else t.paintFlags and Paint.UNDERLINE_TEXT_FLAG.inv(); t.setOnClickListener { names[i].second() } }
            }
            show(tabRow, names.isNotEmpty())
            val handles = handlesOf(view)
            chips.forEachIndexed { i, c ->
                if (i < handles.size) { c.visibility = View.VISIBLE; c.text = word(handles[i].second); c.setOnClickListener { vms.focus(handles[i].first) } }
                else c.visibility = View.GONE
            }
            // a picture without handles of its own (the bass's pattern) gets the row's room, where the row has its own
            show(chipRow, handles.isNotEmpty())
            show(slotBox, m != null)
            show(tape, view == VmsView.TAPE)
            show(songs, page == Page.SONGS)
            if (page == Page.SONGS) songs.anew()
            pads.layoutParams = pads.layoutParams.apply { height = padsHeight() }; pads.reset()
            shownFocus = null; play.invalidate()
        }
        val focus = v.focus
        if (focus != shownFocus && page.machine != null) handlesOf(view).forEachIndexed { i, (f, _) -> chips.getOrNull(i)?.setTextColor(if (f == focus) Design.TEXT else VmsSongsPanel.SOFT) }
        val bpm = v.clock.bpm.toInt(); val playing = v.clock.playing; val recording = v.clock.recording
        if (bpm != shownBpm) tempo.invalidate()
        val place = if (!engine.room) 0 else if (engine.linked) 2 else 1
        if (place != shownWhere) { shownWhere = place; where.invalidate() }
        if (playing != shownPlaying) play.invalidate()
        if (recording != shownRecording) record.invalidate()
        undo.check(v.canUndo); redo.check(v.history.canRedo)
        if (page.machine != null) slotRow.check()
        if (page == Page.SONGS) songs.tick()
        if (view == VmsView.TAPE) tape.check()
        shownFocus = focus; shownBpm = bpm; shownPlaying = playing; shownRecording = recording
        // one line that helps where there is nothing to see yet
        val kitEmpty = v.sampler.pads.none { it.full }
        val say = when {
            place == 1 -> R.string.vms_say_looking
            page == Page.SAMPLER && view != VmsView.CLIPS && kitEmpty -> if (view == VmsView.TAPE) R.string.vms_say_tape else R.string.vms_say_record
            view == VmsView.TAPE && !v.sampler.pads[v.padCell].full -> R.string.vms_say_tape
            else -> 0
        }
        if (say != shownHint) { shownHint = say; if (say != 0) hint.setText(say); show(hint, say != 0) }
        val now = SystemClock.elapsedRealtime()
        // the walls keep the tape on the machine as long as this page shows it
        if (view == VmsView.TAPE && now - lookedAt > LOOK_MS) { lookedAt = now; v.sampleEdit(Edit.LOOK) }
        if (page == Page.MIXER) master(now)
    }
    private var lookedAt = 0L

    /** Once a frame while the app is in front, whatever is drawn. */
    private val ticker = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(t: Long) { if (!resumed) return; sync(); android.view.Choreographer.getInstance().postFrameCallback(this) }
    }

    // ---- the Mixer's last strip: the room's volume (or the phone's own) ----

    private var masterAsked = 0L
    private var masterSet = 0L
    private val masterBusy = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var masterWant = -1
    private val media by lazy { getSystemService(android.media.AudioManager::class.java) }

    private fun master(now: Long) {
        if (masterWant >= 0) sendMaster()
        if (now - masterAsked < MASTER_MS || now - masterSet < MASTER_MS) return
        masterAsked = now
        val desk = picture.desk
        if (!engine.room) {
            desk.master = media.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / media.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1).toFloat()
            desk.masterMuted = media.isStreamMute(android.media.AudioManager.STREAM_MUSIC)
            return
        }
        engine.lookAgain()
        Net.get("/api/volume") { o -> if (o != null && o.has("volume") && engine.room && SystemClock.elapsedRealtime() - masterSet > MASTER_MS) { desk.master = o.optInt("volume") / 100f; desk.masterMuted = o.optBoolean("muted") } }
    }

    private fun setMaster(to: Float) {
        val v = to.coerceIn(0f, 1f)
        picture.desk.master = v; masterSet = SystemClock.elapsedRealtime()
        if (!engine.room) media.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(v * media.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)), 0)
        else { masterWant = Math.round(v * 100); sendMaster() }
    }

    /** One call at a time, always with the last place of the finger. */
    private fun sendMaster() {
        val v = masterWant
        if (v < 0 || !masterBusy.compareAndSet(false, true)) return
        masterWant = -1
        Net.post("/api/volume?volume=$v") { masterBusy.set(false) }
    }

    private fun muteMaster() {
        val desk = picture.desk
        desk.masterMuted = !desk.masterMuted; masterSet = SystemClock.elapsedRealtime()
        if (engine.room) Net.post("/api/volume?mute=toggle") else media.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_TOGGLE_MUTE, 0)
    }

    /** Where each machine's fader stood before Solo took it all the way up. */
    private val beforeSolo = DoubleArray(VmsMachine.values().size) { 0.5 }

    private fun solo(m: VmsMachine) {
        val v = vms; val f = VmsFocus.mix(m, MixParam.LEVEL)
        if (v.push(m) > 0.99) { v.set(f, beforeSolo[m.ordinal]); return }
        for (o in VmsMachine.values()) if (o != m && v.push(o) > 0.99) v.set(VmsFocus.mix(o, MixParam.LEVEL), beforeSolo[o.ordinal])
        beforeSolo[m.ordinal] = v.norm(f).takeIf { v.push(m) == 0.0 } ?: 0.5
        v.set(f, 1.0)
    }

    override fun onResume() {
        super.onResume()
        if (!engine.start()) { android.widget.Toast.makeText(this, R.string.vms_audio_busy, android.widget.Toast.LENGTH_LONG).show(); finish(); return }
        resumed = true
        engine.pull()
        gl?.onResume()
        android.view.Choreographer.getInstance().postFrameCallback(ticker)
    }

    override fun onPause() {
        resumed = false
        micOpening = false; mic.stop()
        gl?.onPause()
        overlay.letGo(); pads.reset()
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
            if (page == Page.SAMPLER && view != VmsView.CLIPS) { if (!mic.live && !micOpening && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) { micOpening = true; vms.sampler.mic = mic; mic.start() } }
            else if (mic.live || micOpening) { micOpening = false; mic.stop() }
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            try {
                // (behind the list of songs there is nothing to see)
                if (page == Page.SONGS) { Thread.sleep(30); return }
                synchronized(engine) { pic.draw(vms, engine.step(), w, h, w / density, h / density, 0f, 0f, w / density, h / density, VmsMetrics.PHONE) }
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
            paint.color = page.machine?.let { colorOf(it) } ?: Design.TEXT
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

    /**
     * The picture's words, and the fingers on it. Every finger has what it took when it landed ([Grip]) until it lifts:
     * a fader, a panner, a bead of the room, a handle, a pad, the tape, a pattern it draws in, a key.
     */
    private inner class Overlay(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        private val grips = HashMap<Int, Grip>()
        private var tapped = -1             // the press area touched last, and when: for a double touch
        private var tappedAt = 0L

        init { isHapticFeedbackEnabled = true }

        override fun onDraw(canvas: Canvas) {
            for (l in picture.labels) {
                // (the wall's quiet grey is too dark for a screen in the hand, in daylight)
                paint.color = if (l.color == Design.DIM) QUIET else l.color
                paint.textSize = l.size * density
                paint.textAlign = when (l.align) { VmsLabel.CENTRE -> Paint.Align.CENTER; VmsLabel.RIGHT -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
                canvas.drawText(l.text, l.x * density, l.y * density, paint)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val i = e.actionIndex
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) letGo()
                    val x = e.getX(i) / density; val y = e.getY(i) / density
                    take(x, y)?.let { grips[e.getPointerId(i)] = it }
                }
                MotionEvent.ACTION_MOVE -> for (k in 0 until e.pointerCount) grips[e.getPointerId(k)]?.at(e.getX(k) / density, e.getY(k) / density)
                // (where it lifts counts too: a quick stroke may have said nothing since)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> grips.remove(e.getPointerId(i))?.let { it.at(e.getX(i) / density, e.getY(i) / density); it.end(true) }
                MotionEvent.ACTION_CANCEL -> letGo()
            }
            return true
        }

        /** Nothing is held any more. */
        fun letGo() { val all = grips.values.toList(); grips.clear(); for (g in all) g.end(false) }

        /** What a finger holds, from where it landed. A finger that stays there is pressing, one that wanders drags. */
        private abstract inner class Grip(val x0: Float, val y0: Float) {
            var dragged = false
            fun at(x: Float, y: Float) { if (!dragged && hypot(x - x0, y - y0) > SLOP) { dragged = true; begin(edge(x0, x), edge(y0, y)) }; if (dragged) move(x, y) }
            /** Where the finger began to drag: what it went before that is not counted, what it went since is, however far the first word of it. */
            private fun edge(from: Float, to: Float) = from + (to - from).coerceIn(-SLOP, SLOP)
            open fun begin(x: Float, y: Float) {}
            open fun move(x: Float, y: Float) {}
            /** It lifted; [ok] false: it was taken away. */
            open fun end(ok: Boolean) {}
        }

        /** The press area under a finger whose id is in [ids]. */
        private fun area(x: Float, y: Float, ids: IntRange) = picture.targets.firstOrNull { !it.hold && it.id in ids && Math.abs(it.x - x) <= it.halfW && Math.abs(it.y - y) <= it.halfH }

        /** True when the area [id] was touched a moment ago too. */
        private fun twice(id: Int): Boolean { val now = SystemClock.uptimeMillis(); val two = id == tapped && now - tappedAt < DOUBLE_MS; tapped = if (two) -1 else id; tappedAt = now; return two }

        private fun take(x: Float, y: Float): Grip? {
            when (picture.hand) {
                VmsHandPage.PARTS -> return part(x, y)
                VmsHandPage.DESK -> return desk(x, y)
                VmsHandPage.ROOM -> return bead(x, y)
                null -> Unit
            }
            val v = vms
            picture.targets.firstOrNull { it.hold && hypot(it.x - x, it.y - y) < MARK_REACH }?.let { return ClearGrip(it.id, x, y) }
            // the sampler's pads (also on the Tape page while it has no tape to show), and the shelf's arrows
            area(x, y, SamplerPicture.KIT_ID..SamplerPicture.KIT_ID + 1)?.let { v.kit(if (it.id == SamplerPicture.KIT_ID) -1 else 1, true); performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); return null }
            area(x, y, SamplerPicture.PAD_ID until SamplerPicture.PAD_ID + VmsInstrument.SAMPLER_PADS)?.let { return PadGrip(it.id - SamplerPicture.PAD_ID, x, y) }
            if (view == VmsView.PADS) return null
            if (view == VmsView.TAPE) return if (grips.values.any { it is TapeGrip }) null else TapeGrip(x, y)
            // a pattern's steps, but only of the picture that is on show: another picture has none
            val g = picture.grid.takeIf { picture.gridView == view }
            val cell = g?.cellAt(x, y) ?: -1
            if (g != null && cell >= 0) return if (grips.values.any { it is DrawGrip }) null else DrawGrip(cell / g.steps, cell % g.steps, x, y)
            // the handle under the cursor first (two may sit on one spot), else the nearest
            val handles = picture.handles.filter { h -> grips.values.none { it is HandleGrip && it.h.focus == h.focus } }
            val near = handles.firstOrNull { it.focus == v.focus && hypot(it.x - x, it.y - y) < REACH } ?: handles.minByOrNull { hypot(it.x - x, it.y - y) }?.takeIf { hypot(it.x - x, it.y - y) < REACH }
            if (near != null) return HandleGrip(near, x, y)
            // beside the handles, the picture's press areas: a movement's lane, a drum voice's name
            return area(x, y, Int.MIN_VALUE..Int.MAX_VALUE)?.let { t -> PressGrip(x, y) { vms.pressId(t.id); pads.invalidate() } }
        }

        private inner class ClearGrip(id: Int, x: Float, y: Float) : Grip(x, y) {
            init { vms.clearHold(id) }
            override fun end(ok: Boolean) { vms.clearRelease() }
        }

        /** A key: what it does when the finger lifts where it landed; [long] when it stays. */
        private inner class PressGrip(x: Float, y: Float, private val long: (() -> Unit)? = null, private val press: () -> Unit) : Grip(x, y) {
            private var done = false
            private val wait = Runnable { done = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); long?.invoke() }
            init { if (long != null) postDelayed(wait, LONG_MS) }
            override fun begin(x: Float, y: Float) { removeCallbacks(wait) }
            override fun end(ok: Boolean) { removeCallbacks(wait); if (ok && !dragged && !done) press() }
        }

        /** A pad of the sampler: struck, and let go when the finger lifts. An empty one records while it is held. */
        private inner class PadGrip(private val pad: Int, x: Float, y: Float) : Grip(x, y) {
            private val recording = !vms.sampler.pads[pad].full && vms.sampler.recPad < 0 && micReady()
            init { if (recording) vms.sampleRec(pad, true, own = true) else vms.sampleHit(pad, 100) }
            override fun end(ok: Boolean) { if (recording) vms.sampleRec(pad, false) else vms.sampleOff(pad) }
        }

        /** A handle on a picture. */
        private inner class HandleGrip(val h: VmsHandle, x: Float, y: Float) : Grip(x, y) {
            private val start: Double
            init { vms.focus(h.focus); vms.hold(h.focus, true); start = vms.norm(h.focus) }
            override fun move(x: Float, y: Float) { vms.set(h.focus, (start + (if (h.horizontal) x - x0 else y0 - y) / h.span).coerceIn(0.0, 1.0)) }
            override fun end(ok: Boolean) { vms.hold(h.focus, false); if (ok && !dragged) { vms.press(h.focus); pads.invalidate() } }
        }

        /** A stroke in a pattern: a touch writes a step or takes it away, and the stroke goes on as it began. */
        private inner class DrawGrip(row: Int, step: Int, x: Float, y: Float) : Grip(x, y) {
            private val on = view
            // (the sampler's rows as they were when the stroke began: one that empties a row must not move the others)
            private val rows = picture.clips.rows
            init {
                when (on) {
                    VmsView.CLIPS -> rows.getOrNull(row)?.let { vms.clipTouch(it, step) }
                    VmsView.PATTERN -> { vms.gridTouch(row, step); pads.invalidate() }
                    else -> picture.gridNotes.getOrNull(row)?.let { vms.lineTouch(step, it) }
                }
            }
            override fun move(x: Float, y: Float) {
                val g = picture.grid.takeIf { picture.gridView == on } ?: return
                when (on) {
                    VmsView.CLIPS -> rows.getOrNull(g.nearRow(y))?.let { vms.clipDrag(it, g.nearStep(x)) }
                    VmsView.PATTERN -> { vms.gridDrag(g.nearRow(y), g.nearStep(x)); pads.invalidate() }
                    else -> picture.gridNotes.getOrNull(g.nearRow(y))?.let { vms.lineDrag(g.nearStep(x), it) }
                }
            }
        }

        /** The tape: wound under the head, or one of its marks moved; a touch plays from the head. */
        private inner class TapeGrip(x: Float, y: Float) : Grip(x, y) {
            private val what = picture.pads.tapeAt(x, width / density, MARK_REACH)
            private var from = x
            private var left = 0f
            private var mark = if (what == 0) 0f else picture.pads.markAt(what)
            private var sent = -1
            override fun begin(x: Float, y: Float) { from = x }
            override fun move(x: Float, y: Float) {
                val by = picture.pads.tapePart(x - from); from = x
                // a mark goes with the finger, the tape lies still
                if (what != 0) {
                    mark = (mark + by).coerceIn(0f, 1f)
                    val to = Math.round(mark * Edit.UNIT)
                    if (Math.abs(to - sent) >= 16) { sent = to; vms.sampleEdit(if (what == 1) Edit.START_AT else Edit.END_AT, to) }
                    return
                }
                // (the tape follows the finger: moved to the right, what came earlier is under the head. What is too little to send waits)
                left -= by * Edit.UNIT
                val whole = left.toInt()
                if (Math.abs(whole) >= 16) { left -= whole; vms.sampleEdit(Edit.WIND, whole) }
            }
            override fun end(ok: Boolean) { if (ok && !dragged) tape.play() }
        }

        // ---- the phone's own pages ----

        private fun part(x: Float, y: Float): Grip? {
            val machines = VmsMachine.values(); val n = DrumEngine.SLOTS
            area(x, y, PartsPicture.SLOT_ID until PartsPicture.SLOT_ID + machines.size * n)?.let { t ->
                val m = machines[(t.id - PartsPicture.SLOT_ID) / n]; val k = (t.id - PartsPicture.SLOT_ID) % n
                return PressGrip(x, y, long = if (vms.slotState(m, k) == VmsInstrument.SLOT_EMPTY) null else ({ emptied(m, k) })) { vms.pickSlot(m, k) }
            }
            // a number: that pattern of every machine that has one; the others play on
            area(x, y, PartsPicture.ROW_ID until PartsPicture.ROW_ID + n)?.let { t ->
                val k = t.id - PartsPicture.ROW_ID
                return PressGrip(x, y) { for (m in machines) if (vms.slotState(m, k) != VmsInstrument.SLOT_EMPTY) vms.pickSlot(m, k) }
            }
            return area(x, y, PartsPicture.NAME_ID until PartsPicture.NAME_ID + machines.size)?.let { t -> PressGrip(x, y) { vms.muteMachine(machines[t.id - PartsPicture.NAME_ID]) } }
        }

        private fun desk(x: Float, y: Float): Grip? {
            val machines = VmsMachine.values(); val all = machines.size
            area(x, y, DeskPicture.MUTE_ID..DeskPicture.MUTE_ID + all)?.let { t -> val i = t.id - DeskPicture.MUTE_ID; return PressGrip(x, y) { if (i < all) vms.muteMachine(machines[i]) else muteMaster() } }
            area(x, y, DeskPicture.SOLO_ID until DeskPicture.SOLO_ID + all)?.let { t -> return PressGrip(x, y) { solo(machines[t.id - DeskPicture.SOLO_ID]) } }
            area(x, y, DeskPicture.SPACE_ID..DeskPicture.SPACE_ID)?.let { return SpaceGrip(x, y) }
            area(x, y, DeskPicture.PAN_ID until DeskPicture.PAN_ID + all)?.let { t -> return PanGrip(machines[t.id - DeskPicture.PAN_ID], t.id, x, y) }
            return area(x, y, DeskPicture.FADER_ID..DeskPicture.FADER_ID + all)?.let { t -> FaderGrip(machines.getOrNull(t.id - DeskPicture.FADER_ID), t.id, x, y) }
        }

        /** A fader goes as far as the finger does, from where it stands: it never jumps under it. Touched twice it is at full. [m] null: the room's. */
        private inner class FaderGrip(private val m: VmsMachine?, private val id: Int, x: Float, y: Float) : Grip(x, y) {
            private val f = m?.let { VmsFocus.mix(it, MixParam.LEVEL) }
            private val start = if (f != null) DeskPicture.toPos(vms.norm(f).toFloat()) else picture.desk.master
            private var from = y
            init { if (f != null) vms.focus(f) }
            override fun begin(x: Float, y: Float) { from = y }
            override fun move(x: Float, y: Float) {
                val pos = (start + (from - y) / picture.desk.faderSpan).coerceIn(0f, 1f)
                if (f != null) vms.set(f, DeskPicture.toNorm(pos).toDouble()) else if (start >= 0f) setMaster(pos)
            }
            // (the room's is never thrown to full by a touch)
            override fun end(ok: Boolean) { if (ok && !dragged && twice(id) && f != null) vms.set(f, 0.5) }
        }

        /** How much room and echo is behind the pads: drawn sideways it goes with the finger. Touched twice it is off, and twice again it is back. */
        private inner class SpaceGrip(x: Float, y: Float) : Grip(x, y) {
            private val start = vms.norm(VmsFocus.Space); private var from = x
            override fun begin(x: Float, y: Float) { from = x }
            override fun move(x: Float, y: Float) { vms.set(VmsFocus.Space, (start + (x - from) / 180f).coerceIn(0.0, 1.0)) }
            override fun end(ok: Boolean) { if (ok && !dragged && twice(DeskPicture.SPACE_ID)) { if (start > 0) { spaceWas = start; vms.set(VmsFocus.Space, 0.0) } else vms.set(VmsFocus.Space, spaceWas) } }
        }
        private var spaceWas = 0.4

        /** Where a machine sounds: to the sides turns it round the listener, up and down makes it narrower or wider. Touched twice it is in front. */
        private inner class PanGrip(m: VmsMachine, private val id: Int, x: Float, y: Float) : Grip(x, y) {
            private val where = VmsFocus.mix(m, MixParam.WHERE); private val width = VmsFocus.mix(m, MixParam.WIDTH)
            private val around = (engine.speakers?.speakers?.size ?: 0) > 2
            private val at = vms.norm(where); private val wide = vms.norm(width)
            private var sideways = true
            private var fx = x; private var fy = y
            override fun begin(x: Float, y: Float) { sideways = !around || Math.abs(x - x0) >= Math.abs(y - y0); fx = x; fy = y }
            override fun move(x: Float, y: Float) {
                if (!sideways) { vms.focus(width); vms.set(width, (wide + (fy - y) / 160f).coerceIn(0.0, 1.0)); return }
                vms.focus(where)
                val to = at + (x - fx) / 300f
                vms.set(where, if (around) to - Math.floor(to) else to.coerceIn(0.25, 0.75))
            }
            override fun end(ok: Boolean) { if (ok && !dragged && twice(id)) vms.set(where, VmsInstrument.WHERE_FRONT) }
        }

        private fun bead(x: Float, y: Float): Grip? {
            val i = picture.desk.beadAt(x, y)
            return if (i < 0 || grips.values.any { it is BeadGrip && it.i == i }) null else BeadGrip(i, x, y)
        }

        /** A machine put where it is to be heard in the room; a touch switches it off and on. */
        private inner class BeadGrip(val i: Int, x: Float, y: Float) : Grip(x, y) {
            private val m = VmsMachine.values()[i]
            private val dx = picture.desk.beadX(i) - x; private val dy = picture.desk.beadY(i) - y
            override fun move(x: Float, y: Float) {
                val p = picture.desk.placeAt(x + dx, y + dy)
                if (p[0] >= 0f) vms.set(VmsFocus.mix(m, MixParam.WHERE), p[0].toDouble())
                if (p[1] >= 0f) vms.set(VmsFocus.mix(m, MixParam.WIDTH), p[1].toDouble())
            }
            override fun end(ok: Boolean) { if (ok && !dragged) vms.muteMachine(m) }
        }
    }

    private fun emptied(m: VmsMachine, k: Int) {
        vms.clearSlot(m, k)
        android.widget.Toast.makeText(this, getString(R.string.vms_slot_emptied, k + 1), android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Undo or Redo: an arrow curling back, or one curling on. */
    private inner class ArrowButton(ctx: Context, private val back: Boolean) : View(ctx) {
        private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val path = Path()
        private var can = false
        init { contentDescription = getString(if (back) R.string.vms_undo else R.string.vms_redo); setOnClickListener { if (back) vms.undo() else vms.redo(); pads.invalidate() } }
        fun check(now: Boolean) { if (now != can) { can = now; invalidate() } }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val s = 8.5f * density; val dir = if (back) -1f else 1f
            arrow.color = if (can) Design.TEXT else Design.DIM
            path.rewind(); path.moveTo(cx - dir * s, cy + s * 0.9f); path.cubicTo(cx - dir * s * 1.2f, cy - s * 0.5f, cx + dir * s * 0.2f, cy - s * 0.8f, cx + dir * s, cy - s * 0.2f)
            canvas.drawPath(path, arrow)
            path.rewind(); path.moveTo(cx + dir * s * 0.3f, cy - s); path.lineTo(cx + dir * s, cy - s * 0.2f); path.lineTo(cx + dir * s * 0.15f, cy + s * 0.35f)
            canvas.drawPath(path, arrow)
        }
    }

    /** The tempo: dragged up and down it goes with the finger; touched in time with the music it takes that tempo. */
    private inner class TempoField(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
        private var y0 = 0f
        private var start = 0.0
        private var dragged = false
        private val beats = ArrayList<Long>()
        init { contentDescription = getString(R.string.vms_tempo) }
        private fun to(bpm: Double) = vms.set(VmsFocus.Tempo, (bpm - VmsClock.MIN_BPM) / (VmsClock.MAX_BPM - VmsClock.MIN_BPM))
        override fun onDraw(canvas: Canvas) {
            paint.color = Design.TEXT; paint.textSize = 19f * density
            canvas.drawText("${vms.clock.bpm.toInt()}", width / 2f, height / 2f + 3f * density, paint)
            paint.color = VmsSongsPanel.SOFT; paint.textSize = 10f * density
            canvas.drawText("bpm", width / 2f, height / 2f + 15f * density, paint)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    y0 = e.y; start = vms.clock.bpm; dragged = false
                    val t = e.eventTime
                    if (beats.isNotEmpty() && t - beats.last() > 1500) beats.clear()
                    beats.add(t); if (beats.size > 8) beats.removeAt(0)
                    if (beats.size >= 4) to(60_000.0 * (beats.size - 1) / (beats.last() - beats.first()))
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragged && Math.abs(e.y - y0) > SLOP * density) { dragged = true; y0 = e.y; beats.clear() }
                    if (dragged) to(start + Math.round((y0 - e.y) / (4f * density)))
                }
            }
            return true
        }
    }

    /** What is played: the phone's own instrument, or the walls'. The one that is, is filled; while the walls are looked for it blinks slowly. */
    private inner class WhereSwitch(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
        private val box = RectF()
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f; val u = density
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f * u; paint.color = Design.DIM
            box.set(u, u, width - u, height - u); canvas.drawRoundRect(box, r, r, paint)
            paint.style = Paint.Style.FILL
            val at = if (engine.room) 1 else 0
            val seeking = shownWhere == 1
            paint.color = if (seeking) Design.mix(Design.BLACK, Design.LIT, 0.35f + 0.3f * Math.sin(SystemClock.uptimeMillis() / 260.0).toFloat()) else Design.LIT
            box.set(3 * u + at * (width / 2f - 2 * u), 3 * u, width / 2f - u + at * (width / 2f - 2 * u), height - 3 * u); canvas.drawRoundRect(box, r, r, paint)
            for (k in 0..1) {
                val t = getString(if (k == 0) R.string.vms_on_phone else R.string.vms_on_walls)
                paint.textSize = 14f * u; val w = paint.measureText(t); if (w > width / 2f - 14 * u) paint.textSize *= (width / 2f - 14 * u) / w
                paint.color = if (k == at) (if (seeking) Design.TEXT else Design.BLACK) else VmsSongsPanel.SOFT
                canvas.drawText(t, width * (0.26f + 0.48f * k), height / 2f + paint.textSize * 0.35f, paint)
            }
            if (seeking) postInvalidateOnAnimation()
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) { val on = e.x > width / 2f; if (on != engine.room) { decided = true; room(on) } }
            return true
        }
    }

    /**
     * The machine's eight pattern slots. A slot is a numbered square: faint while empty, outlined
     * when it holds a pattern, filled in the machine's colour while it plays; one queued for the next bar is outlined
     * in that colour and fills up as the bar line nears. A touch plays a slot, a long touch empties it (Undo brings it back).
     */
    private inner class SlotRow(ctx: Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textAlign = Paint.Align.CENTER; textSize = 14f * density }
        private val box = RectF()
        private var shown = ""
        private var downAt = 0L
        private var downOn = -1
        private var longDone = false
        private val long = Runnable { longPress() }

        init { isHapticFeedbackEnabled = true }

        private val machine get() = page.machine ?: VmsMachine.DRUMS
        private val slotsW get() = width - 12f * density
        private val pitch get() = slotsW / DrumEngine.SLOTS

        /** Redrawn only when something it shows changed, or while a slot waits for its bar. */
        fun check() {
            val m = machine
            val key = buildString {
                append(m.ordinal); for (k in 0 until DrumEngine.SLOTS) append(vms.slotState(m, k))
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
                val cx = 6f * density + pitch * (k + 0.5f)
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
            if ((0 until DrumEngine.SLOTS).any { vms.slotState(m, it) == io.github.bogdanr.polyorama.core.vms.VmsInstrument.SLOT_QUEUED }) postInvalidateOnAnimation()
        }

        /** The slot a finger at [x] is on. */
        private fun at(x: Float): Int = ((x - 6f * density) / pitch).toInt().coerceIn(0, DrumEngine.SLOTS - 1)

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downOn = at(e.x); downAt = SystemClock.uptimeMillis(); longDone = false
                    if (downOn in 0 until DrumEngine.SLOTS) postDelayed(long, LONG_MS)
                }
                MotionEvent.ACTION_MOVE -> if (at(e.x) != downOn) { removeCallbacks(long); downOn = -1 }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(long)
                    if (!longDone && downOn >= 0) vms.pickSlot(machine, downOn)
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

        private val drums get() = page.machine == VmsMachine.DRUMS
        private val sampler get() = page.machine == VmsMachine.SAMPLER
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
            val color = colorOf(page.machine ?: VmsMachine.DRUMS)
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
                    edge.color = if (selected) color else Design.mix(Design.FAINT, Design.DIM, 0.5f)
                    canvas.drawRoundRect(box, 8 * density, 8 * density, edge)
                    name.color = if (k > 0.5f) Design.BLACK else if (selected) Design.TEXT else QUIET
                    canvas.drawText(word(v.label), box.centerX(), box.centerY() + name.textSize * 0.35f, name)
                } else {
                    edge.color = if (i == 0 || i == 7) Design.DIM else Design.FAINT
                    fill.color = color
                    if (i == sounding) canvas.drawRoundRect(box, 8 * density, 8 * density, fill) else canvas.drawRoundRect(box, 8 * density, 8 * density, edge)
                    val n = notes[i] + 12 * vms.bass.settings[BassParam.OCTAVE].toInt()
                    name.color = if (i == sounding) Design.BLACK else QUIET
                    canvas.drawText(NOTES[n.mod(12)] + (n / 12 - 1), box.centerX(), box.bottom - 10 * density, name)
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
        /** How often the walls are told that the tape is looked at here ([Edit.LOOK]), and asked for the room's volume. */
        const val LOOK_MS = 1500L
        const val MASTER_MS = 1500L
        /** Two touches this near in time are a double one: a fader goes to full, a panner to the front. */
        const val DOUBLE_MS = 320L
        private val NOTES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        /** The grey of the words that are not in hand. */
        private val QUIET = Design.mix(Design.DIM, Design.TEXT, 0.4f)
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
    }
}
