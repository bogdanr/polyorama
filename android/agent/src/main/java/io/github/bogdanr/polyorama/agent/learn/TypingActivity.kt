package io.github.bogdanr.polyorama.agent.learn

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.CardLook
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.agent.launcher.Lang
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.Guest
import io.github.bogdanr.polyorama.core.learn.Pack
import io.github.bogdanr.polyorama.core.learn.Rec
import io.github.bogdanr.polyorama.core.learn.Release
import io.github.bogdanr.polyorama.core.learn.Round
import io.github.bogdanr.polyorama.core.learn.hack.Effect
import io.github.bogdanr.polyorama.core.learn.hack.HackWire
import io.github.bogdanr.polyorama.core.learn.hack.Machine
import io.github.bogdanr.polyorama.core.learn.hack.Mission
import io.github.bogdanr.polyorama.core.learn.hack.Missions
import io.github.bogdanr.polyorama.core.learn.typing.Finger
import io.github.bogdanr.polyorama.core.learn.typing.Game
import io.github.bogdanr.polyorama.core.learn.typing.KeyMap
import io.github.bogdanr.polyorama.core.learn.typing.Keyboard
import io.github.bogdanr.polyorama.core.learn.typing.KeyProgress
import io.github.bogdanr.polyorama.core.learn.typing.Ladder
import io.github.bogdanr.polyorama.core.learn.typing.Need
import io.github.bogdanr.polyorama.core.learn.typing.Tune
import io.github.bogdanr.polyorama.core.learn.typing.TypeRun
import io.github.bogdanr.polyorama.core.learn.typing.TypeTexts
import io.github.bogdanr.polyorama.core.learn.typing.Typed
import io.github.bogdanr.polyorama.core.learn.typing.TypingCoach
import io.github.bogdanr.polyorama.core.learn.typing.TypingState
import io.github.bogdanr.polyorama.core.photos.Rng
import java.util.Locale
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tastez on the wall (plan 2026-12-11-polyorama-typing-v1): who is typing → their keyboard and the games → a round →
 * its end → home. Romanian whatever the wall's language, like Învățăm. Driven by a Bluetooth keyboard: letters type,
 * arrows and Enter choose, Esc leaves; the remote's arrows, OK and Back work on every screen but the typing itself.
 *
 * - Children (their Învățăm profiles; an adult test profile only from the parent page) and guests (adults who type
 *   their own name here, [Guest]).
 * - Every right key plays the next note of the chosen tune ([TypeSfx]); a slip one soft low note, the cursor waits.
 * - Points are honest: a word (Licurici: a letter) typed without a slip.
 * - The voice ([LearnVoice]) reads a finished sentence of the story, the end of a round and the free writing on
 *   Enter (that one is never kept). Never anyone's name.
 * - The view says it is a text editor ([onCheckIsTextEditor]): a keyboard's Backspace, Enter and digits are its own
 *   here, not the room's (plan bt-keyboard KB3/KB4).
 * Each frame is guarded: a bad one is recorded and skipped, repeated failures leave the screen.
 */
class TypingActivity : Activity() {
    private lateinit var view: TypingView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base, Lang.RO))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TypingView(this, intent.getStringExtra(EXTRA_WHO), intent.getStringExtra(EXTRA_GAME))
        setContentView(view)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        view.forWho(intent.getStringExtra(EXTRA_WHO), intent.getStringExtra(EXTRA_GAME))
    }

    override fun onResume() {
        super.onResume()
        current = this
        KeyBus.attach(this)
        AgentService.instance?.cluster?.keysHere()
        view.resume()
        view.requestFocus()
        view.postInvalidateOnAnimation()
    }

    override fun onPause() {
        view.pause()
        KeyBus.detach(this)
        current = null
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && view.key(event)) return true
        // The release of a key we took, and Esc (Android's fallback would make it Back a second time).
        if (event.action == KeyEvent.ACTION_UP && view.took(event)) return true
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_WHO = "who"
        /** Straight into this game (an adult test profile only, from the parent page). */
        const val EXTRA_GAME = "game"

        @Volatile var current: TypingActivity? = null
            private set
    }

    /** Dev build, test profile only: [text] typed as if from a keyboard ('\n' Enter, '\b' Backspace), [gapMs] apart. */
    fun devType(text: String, gapMs: Long): Boolean {
        if (!view.devTestProfile()) return false
        val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
        val keys = ArrayList<KeyEvent>()
        for (ch in text) {
            val code = when (ch) { '\n' -> KeyEvent.KEYCODE_ENTER; '\b' -> KeyEvent.KEYCODE_DEL; else -> -1 }
            if (code >= 0) { keys += KeyEvent(KeyEvent.ACTION_DOWN, code); keys += KeyEvent(KeyEvent.ACTION_UP, code); continue }
            map.getEvents(charArrayOf(ch))?.let { keys.addAll(it) }
        }
        // Only through this activity, never Android's input: a key there counts as a remote and lights the room.
        var at = 0L
        for (e in keys) {
            if (e.action == KeyEvent.ACTION_DOWN) at += gapMs
            val t = android.os.SystemClock.uptimeMillis()
            view.postDelayed({ dispatchKeyEvent(KeyEvent(t + at, t + at, e.action, e.keyCode, 0, e.metaState)) }, at)
        }
        return true
    }
}

/** Who is typing: a child (their grade sets the speed goal) or a guest (an adult). */
class Learner(val id: String, val name: String, val accent: Int, val grade: Int?, val guest: Boolean, val preview: Boolean) {
    val targetMs: Long get() = Ladder.targetMs(grade)
    val young: Boolean get() = grade != null && grade <= 2
    val child: Boolean get() = !guest

    companion object {
        fun of(c: Child) = Learner(c.id, c.name, c.accent, c.grade, guest = false, preview = c.preview)
        fun of(g: Guest) = Learner(g.id, g.name, g.accent, null, guest = true, preview = false)
    }
}

@SuppressLint("ViewConstructor")
class TypingView(private val act: Activity, private var askedWho: String?, private var askedGame: String?) : View(act) {
    private val kit = WallKit()
    private val sfx = TypeSfx()
    private var svc: AgentService? = null
    private var failures = 0
    private var active = false

    private var who: Learner? = null
    private var stage: Stage = Blank()
    private var stageAt = 0L

    private var lastTouch = 0L
    private var lastTick = 0L
    private var activeMs = 0L
    private var rounds = 0
    private var minutesBefore = 0
    private var voiceOn = false
    private var tookDown = -1L

    private val prefs = act.getSharedPreferences("typing", Context.MODE_PRIVATE)

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /** A keyboard's keys are ours here (plan bt-keyboard KB3/KB4 leave a text editor alone). No soft keyboard: no input connection. */
    override fun onCheckIsTextEditor(): Boolean = true

    private val learn get() = svc?.learn

    /** A test profile is the one typing (the dev keys go only there: children are never testers). */
    fun devTestProfile(): Boolean = who?.preview == true

    fun resume() {
        active = true
        sfx.start()
        lastTouch = SystemClock.elapsedRealtime()
        attach()
    }

    fun pause() {
        active = false
        quiet()
        learn?.voice?.gain = 1f
        endSession()
        LessonRoom.end(svc)
        HackRoom.end()
        sfx.stop()
        learn?.showing(null, "")
        svc = null
    }

    private fun attach(): AgentService? {
        svc?.let { return it }
        if (!active) return null
        val s = AgentService.instance ?: return null
        svc = s
        // The voice a little under the notes' level here (measured 2026-12-12: the notes were ~20 dB under it).
        s.learn.voice.gain = VOICE_GAIN
        begin()
        return s
    }

    /** The children on "Cine tastează?": only once Tastez is released to them (a test profile never shows here). */
    private fun children(): List<Child> {
        val l = learn ?: return emptyList()
        val r = l.releases()
        return l.children().filter { !it.preview && r.sees(it, Pack.TYPING) }
    }

    /** The asked person (the parent page, the menu with who=), else who is typing. */
    private fun begin() {
        val l = learn ?: return
        val id = askedWho
        val game = askedGame
        askedWho = null; askedGame = null
        voiceOn = l.releases().state(Pack.VOICE) == Release.RELEASED
        // A child only once Tastez is released to them (the API refuses it too); the test profile always.
        val c = id?.let { l.child(it) }?.takeIf { l.releases().sees(it, Pack.TYPING) }
        val g = id?.let { l.guest(it) }
        when {
            c != null -> choose(Learner.of(c), "web", game)
            g != null -> choose(Learner.of(g), "web")
            else -> go(Who())
        }
    }

    fun forWho(id: String?, game: String?) {
        if (svc == null) { askedWho = id; askedGame = game; return }
        if (id == null) return
        val l = learn ?: return
        val p = l.child(id)?.takeIf { l.releases().sees(it, Pack.TYPING) }?.let(Learner::of) ?: l.guest(id)?.let(Learner::of) ?: return
        if (p.id != who?.id || game != null) choose(p, "web", game)
    }

    private fun choose(p: Learner, source: String, game: String? = null) {
        if (who?.id != p.id) {
            endSession()
            who = p
            activeMs = 0; rounds = 0
            minutesBefore = learn?.minutesToday(p.id) ?: 0
            learn?.sessionStart(p.id, "${Rec.Start.TYPING}-$source")
            if (p.guest) learn?.guestSeen(p.id)
        }
        // The voice: released to the children, or the test profile; a guest hears it once it is released too.
        voiceOn = learn?.releases()?.let { r -> r.state(Pack.VOICE) == Release.RELEASED || p.preview } == true
        // A child's lesson darkens the other walls (owner 2026-12-09); a guest or a test leaves the room be.
        svc?.let { if (p.child && !p.preview) LessonRoom.begin(it) else LessonRoom.end(it) }
        sfx.use(Tune.of(prefs.getString("tune.${p.id}", null)) ?: if (p.young) Tune.ODE else Tune.TOCCATA)
        val home = Home(p)
        go(home)
        Game.of(game)?.takeIf { p.preview }?.let(home::play)
    }

    private fun endSession() {
        val p = who ?: return
        learn?.sessionEnd(p.id, activeMs, rounds)
        who = null
    }

    private fun go(s: Stage) {
        quiet()
        stage.leave()
        stage = s
        stageAt = SystemClock.elapsedRealtime()
        learn?.showing(who?.id, "typing:" + s.name)
        s.enter(stageAt)
    }

    /** The person's Tastez state now (rebuilt by the log: never cached across frames). */
    private fun state(p: Learner): TypingState = learn?.log?.read { it.kids[p.id]?.typing } ?: TypingState()

    private fun minutesToday() = minutesBefore + (activeMs / 60_000).toInt()

    private fun capped(p: Learner): Boolean {
        if (!p.child || p.preview) return false
        val c = learn?.child(p.id) ?: return false
        return minutesToday() >= c.capMin
    }

    // ---- voice ------------------------------------------------------------------------------------

    private fun say(line: String, waitMs: Long = LearnVoice.WAIT_MS, keep: Boolean = true) { if (voiceOn) learn?.voice?.say(line, waitMs, keep) }
    private fun sayNext(line: String, waitMs: Long = LearnVoice.WAIT_MS) { if (voiceOn) learn?.voice?.then(line, waitMs) }
    private fun quiet() { learn?.voice?.stop() }
    private fun saying(): Long = if (voiceOn) learn?.voice?.busyUntil ?: 0L else 0L
    private fun prefetch(lines: Collection<String>) { if (voiceOn) learn?.voice?.prefetch(lines.filter { it.isNotBlank() }) }
    private fun str(res: Int, vararg args: Any): String = context.getString(res, *args)

    // ---- frames -----------------------------------------------------------------------------------

    override fun onDraw(c: Canvas) {
        if (!active) return
        try {
            frame(c)
            failures = 0
        } catch (e: Exception) {
            CrashLog.caught("typing screen", e)
            if (++failures >= 5) { act.finish(); return }
        }
        postInvalidateOnAnimation()
    }

    private fun frame(c: Canvas) {
        val now = SystemClock.elapsedRealtime()
        attach()
        if (who != null && now - lastTouch < ACTIVE_GAP_MS && lastTick > 0) activeMs += now - lastTick
        lastTick = now
        c.save()
        c.scale(width / Design.W, height / Design.H)
        c.drawColor(Color.BLACK)
        stage.draw(c, now)
        kit.veil(c, 1 - WallKit.ease((now - stageAt) / Design.PAGE_MS.toFloat()))
        c.restore()
        if (now - lastTouch > IDLE_EXIT_MS && stage !is Reading) act.finish()
    }

    // ---- keys -------------------------------------------------------------------------------------

    /** A key down from any device; true = taken. Typing keys come from a keyboard; arrows/OK/Back from anything. */
    fun key(e: KeyEvent): Boolean {
        val now = SystemClock.elapsedRealtime()
        lastTouch = now
        val st = stage
        val taken = when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyMap.ESCAPE -> { if (e.repeatCount == 0) st.back() else true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { st.step(-1); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { st.step(1); true }
            KeyEvent.KEYCODE_DPAD_UP -> { st.vertical(-1); true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { st.vertical(1); true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyMap.ENTER, KeyMap.NUMPAD_ENTER -> { if (e.repeatCount == 0) st.ok(now); true }
            // Backspace erases where something is typed; on a menu (who, a child's games, a round's end) it is Back
            // (owner 2026-12-12: a compact keyboard's Esc is ` without Fn, so Backspace is the reachable way back).
            KeyMap.DEL -> { if (!st.menu) st.erase() else if (e.repeatCount == 0) st.back(); true }
            KeyMap.TAB -> { st.vertical(1); true }
            else -> {
                val ch = KeyMap.charOf(e.keyCode, e.metaState, e.getUnicodeChar(e.metaState))
                if (ch == null) false
                else { if (e.repeatCount == 0 || st.repeats) st.typed(ch, now); true }
            }
        }
        if (taken) tookDown = e.downTime
        return taken
    }

    fun took(e: KeyEvent): Boolean = e.downTime == tookDown

    // ---- screens ----------------------------------------------------------------------------------

    private abstract inner class Stage {
        abstract val name: String
        abstract fun draw(c: Canvas, now: Long)
        /** The screen is up (the previous one's voice has stopped): its first words. */
        open fun enter(now: Long) {}
        open fun step(dir: Int) {}
        open fun vertical(dir: Int) {}
        /** Enter, or the remote's OK. */
        open fun ok(now: Long) {}
        open fun typed(ch: Char, now: Long) {}
        open fun erase() {}
        /** Nothing is typed here: Backspace is Back. */
        open val menu: Boolean = false
        /** Holding a key types it again (Backspace and letters in free writing only). */
        open val repeats: Boolean = false
        /** Back/Esc: true = handled here. */
        open fun back(): Boolean = false
        open fun leave() {}
    }

    /** Marks a stage that may sit without keys (a story read aloud): no idle exit while it lasts. */
    private interface Reading

    private inner class Blank : Stage() {
        override val name = ""
        override fun draw(c: Canvas, now: Long) {}
    }

    private class Glow(n: Int) {
        val v = FloatArray(n)
        var at = 0L
        fun step(now: Long, target: (Int) -> Boolean) {
            val dt = if (at == 0L) 0L else (now - at).coerceIn(0, 100)
            at = now
            val k = 1 - exp(-dt / (Design.FOCUS_MS / 3f))
            for (i in v.indices) v[i] += ((if (target(i)) 1f else 0f) - v[i]) * k
        }
    }

    private fun xs(n: Int, pitch: Float): FloatArray = FloatArray(n) { Design.W / 2 + (it - (n - 1) / 2f) * pitch }

    /** "Cine tastează?": the children on top, the guests below with a new guest first. */
    private inner class Who : Stage() {
        override val name = "who"
        override val menu = true
        val kids = children().take(4).map(Learner::of)
        val guests = (learn?.guests()?.take(Guest.SHOWN) ?: emptyList()).map(Learner::of)
        /** Row 0: children; row 1: "Musafir nou" (null) and the guests. */
        val rows: List<List<Learner?>> = listOfNotNull(kids.takeIf { it.isNotEmpty() }, listOf<Learner?>(null) + guests)
        var row = 0
        var col = 0
        val glows = rows.map { Glow(it.size) }

        override fun enter(now: Long) { say(str(R.string.typing_who)) }

        override fun draw(c: Canvas, now: Long) {
            kit.title.color = Design.TEXT
            c.drawText(str(R.string.typing_who), Design.W / 2, 104f, kit.title)
            for ((r, list) in rows.withIndex()) {
                val guestRow = r == rows.size - 1
                val size = if (guestRow && rows.size > 1) GUEST_CARD else Design.CARD
                val y = if (rows.size == 1) 330f else if (r == 0) 270f else 520f
                val x = xs(list.size, size + 36f)
                glows[r].step(now) { it == col && r == row }
                for ((i, p) in list.withIndex()) {
                    val a = p?.let { Design.accent(it.accent) } ?: Design.TEXT
                    kit.card(c, x[i], y, a, glows[r].v[i], p?.name ?: "", rest = a, size = size)
                    // A new guest: a plus drawn in lines (a lone "+" is taken for a picture by the card).
                    if (p == null) {
                        val g = glows[r].v[i]
                        kit.line.strokeWidth = Design.STROKE
                        kit.line.color = Design.mix(Design.TEXT, CardLook.ON_LIT, g)
                        val h = size * 0.18f
                        c.drawLine(x[i] - h, y, x[i] + h, y, kit.line)
                        c.drawLine(x[i], y - h, x[i], y + h, kit.line)
                    }
                }
                if (guestRow) {
                    kit.hint.color = Design.DIM
                    c.drawText(str(R.string.typing_guests), Design.W / 2, y - size / 2 - 22f, kit.hint)
                }
            }
            val f = rows[row][col]
            kit.label.color = f?.let { Design.accent(it.accent) } ?: Design.TEXT
            c.drawText(f?.name ?: str(R.string.typing_new_guest), Design.W / 2, 662f, kit.label)
            if (!keyboardHere()) {
                kit.hint.color = Design.TEXT
                c.drawText(str(R.string.typing_no_keyboard), Design.W / 2, 160f, kit.hint)
            }
        }

        override fun step(dir: Int) { col = (col + dir).coerceIn(0, rows[row].size - 1) }
        override fun vertical(dir: Int) {
            val r = (row + dir).coerceIn(0, rows.size - 1)
            if (r != row) { row = r; col = col.coerceAtMost(rows[r].size - 1) }
        }
        override fun ok(now: Long) {
            val p = rows[row][col]
            if (p == null) go(NewGuest()) else choose(p, "wall")
        }
        override fun back(): Boolean { act.finish(); return true }
    }

    /** A guest types their name: the first thing they type on this wall. */
    private inner class NewGuest : Stage() {
        override val name = "name"
        val text = StringBuilder()
        override val repeats = true

        override fun enter(now: Long) { say(str(R.string.typing_name_ask)) }

        override fun draw(c: Canvas, now: Long) {
            kit.title.color = Design.TEXT
            c.drawText(str(R.string.typing_name_title), Design.W / 2, 150f, kit.title)
            val s = text.toString()
            kit.question.color = Design.TEXT
            kit.fitted(c, s, Design.W / 2, 340f, kit.question, WallKit.QUESTION, Design.W - 2 * Design.SAFE)
            // the cursor: a bar after the name, blinking slowly
            kit.fit(kit.question, s, WallKit.QUESTION, Design.W - 2 * Design.SAFE)
            val x = Design.W / 2 + kit.question.measureText(s) / 2 + 12f
            kit.question.textSize = WallKit.QUESTION
            if ((now / 530) % 2 == 0L) { kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.TEXT; c.drawLine(x, 262f, x, 352f, kit.line) }
            kit.hint.color = Design.DIM
            c.drawText(str(R.string.typing_name_hint), Design.W / 2, 470f, kit.hint)
        }

        override fun typed(ch: Char, now: Long) {
            if (text.length >= Child.NAME_MAX || (ch == ' ' && (text.isEmpty() || text.last() == ' '))) return
            if (ch.isLetter() || ch == ' ' || ch == '-') { text.append(if (text.isEmpty() || text.last() == ' ') ch.uppercaseChar() else ch); sfx.note() }
        }
        override fun erase() { if (text.isNotEmpty()) text.setLength(text.length - 1) }
        override fun ok(now: Long) {
            if (text.trim().length < 2) { sfx.slip(); return }
            val g = learn?.newGuest(text.toString()) ?: return
            choose(Learner.of(g), "wall")
        }
        override fun back(): Boolean { go(Who()); return true }
    }

    // ---- the keyboard, drawn ----------------------------------------------------------------------

    /**
     * The keyboard at [left], [top], keys of [k] px: each key in its state ([state]: "new" faint, "learning" white,
     * "owned" the person's colour), [lit] filled in [accent] with the line from its finger's home key ([hands]).
     */
    private fun board(c: Canvas, left: Float, top: Float, k: Float, accent: Int, state: (Char) -> String, lit: Char?, hands: Boolean, alpha: Float = 1f,
                      fill: ((Char) -> Float)? = null, next: Char? = null) {
        val gap = k * 0.1f
        val r = RectF()
        kit.small.textAlign = Paint.Align.CENTER
        val litKey = lit?.let { Keyboard.keyOf(it) }
        for (key in Keyboard.keys) {
            val x = left + key.x * k
            val y = top + key.row * k
            r.set(x + gap / 2, y + gap / 2, x + key.w * k - gap / 2, y + k - gap / 2)
            val st = state(key.ch)
            val isLit = litKey == key
            val isNext = next != null && Keyboard.lower(next) == key.ch
            if (isLit) {
                kit.fill.color = Design.withAlpha(accent, alpha)
                c.drawRoundRect(r, 8f, 8f, kit.fill)
            } else {
                // How far a key being learnt is: it fills from the bottom in the person's colour (full = owned).
                val f = if (st == "learning" && key.ch != ' ') fill?.invoke(key.ch) ?: 0f else 0f
                if (f > 0f) {
                    c.save()
                    c.clipRect(r.left, r.bottom - r.height() * f, r.right, r.bottom)
                    kit.fill.color = Design.withAlpha(accent, 0.45f * alpha)
                    c.drawRoundRect(r, 8f, 8f, kit.fill)
                    c.restore()
                }
                kit.line.strokeWidth = if (isNext) Design.STROKE else 3f
                kit.line.color = Design.withAlpha(when {
                    isNext -> accent
                    st == "owned" -> accent
                    st == "learning" -> Design.LIT
                    else -> Design.FAINT
                }, alpha)
                c.drawRoundRect(r, 8f, 8f, kit.line)
            }
            if (key.ch != ' ') {
                kit.small.textSize = Design.BODY
                kit.small.color = Design.withAlpha(when {
                    isLit -> Design.BLACK
                    isNext -> accent
                    st == "owned" -> accent
                    st == "learning" -> Design.TEXT
                    else -> Design.DIM
                }, alpha)
                c.drawText(Keyboard.lower(key.ch).uppercaseChar().toString(), r.centerX(), r.centerY() + Design.BODY * 0.36f, kit.small)
            }
            // The bumps on F and J.
            if (key.ch == 'f' || key.ch == 'j') {
                kit.line.strokeWidth = 3f
                kit.line.color = Design.withAlpha(if (isLit) Design.BLACK else Design.DIM, alpha)
                c.drawLine(r.centerX() - 8f, r.bottom - 8f, r.centerX() + 8f, r.bottom - 8f, kit.line)
            }
        }
        if (!hands || litKey == null) return
        // The hand: the home key of the finger that types [lit], outlined in the person's colour, and a line from it
        // to the key (edge to edge, so no letter is crossed). The thumb's home is the space bar itself.
        val home = HOMES.firstOrNull { it.first == litKey.finger }?.second ?: return
        val hk = Keyboard.keyOf(home) ?: return
        if (hk == litKey) return
        r.set(left + hk.x * k + gap / 2, top + hk.row * k + gap / 2, left + (hk.x + hk.w) * k - gap / 2, top + hk.row * k + k - gap / 2)
        kit.line.strokeWidth = Design.STROKE
        kit.line.color = Design.withAlpha(accent, alpha)
        c.drawRoundRect(r, 8f, 8f, kit.line)
        val x0 = left + hk.cx * k; val y0 = top + hk.row * k + k / 2
        val x1 = left + litKey.cx * k; val y1 = top + litKey.row * k + k / 2
        val d = kotlin.math.hypot(x1 - x0, y1 - y0)
        if (d < k * 1.05f) return
        val ux = (x1 - x0) / d; val uy = (y1 - y0) / d
        val e = k * 0.5f
        kit.line.strokeWidth = 3f
        c.drawLine(x0 + ux * e, y0 + uy * e, x1 - ux * e, y1 - uy * e, kit.line)
    }

    private fun boardWidth(k: Float) = Keyboard.width * k

    private fun fingerName(f: Finger?): String = str(when (f) {
        Finger.L_PINKY -> R.string.typing_finger_l_pinky
        Finger.L_RING -> R.string.typing_finger_l_ring
        Finger.L_MIDDLE -> R.string.typing_finger_l_middle
        Finger.L_INDEX -> R.string.typing_finger_l_index
        Finger.R_INDEX -> R.string.typing_finger_r_index
        Finger.R_MIDDLE -> R.string.typing_finger_r_middle
        Finger.R_RING -> R.string.typing_finger_r_ring
        Finger.R_PINKY -> R.string.typing_finger_r_pinky
        else -> R.string.typing_finger_thumb
    })

    private fun gameName(g: Game): String = str(when (g) {
        Game.HANDS -> R.string.typing_game_hands
        Game.FLY -> R.string.typing_game_fly
        Game.METEOR -> R.string.typing_game_meteor
        Game.STORY -> R.string.typing_game_story
        Game.RACE -> R.string.typing_game_race
        Game.FREE -> R.string.typing_game_free
        Game.PLACE -> R.string.typing_game_place
        Game.HACK -> R.string.typing_game_hack
    })

    /** A small line icon for a game on its card. */
    private fun icon(c: Canvas, g: Game, cx: Float, cy: Float, p: Float) {
        kit.line.strokeWidth = Design.STROKE
        kit.line.color = Design.mix(Design.DIM, CardLook.ON_LIT, p)
        kit.fill.color = kit.line.color
        val s = 0.8f + 0.2f * p
        when (g) {
            Game.HANDS -> for (i in 0..3) c.drawCircle(cx - 36f * s + i * 24f * s, cy + (if (i == 1 || i == 2) -8f else 4f) * s, 7f * s, kit.line)
            Game.FLY -> { c.drawCircle(cx + 18f * s, cy - 12f * s, 9f * s, kit.fill); for (i in 1..3) c.drawCircle(cx + 18f * s - i * 16f * s, cy - 12f * s + i * 9f * s, 3f * s, kit.fill) }
            Game.METEOR -> { c.drawCircle(cx + 16f * s, cy - 10f * s, 16f * s, kit.line); c.drawLine(cx - 40f * s, cy + 26f * s, cx + 2f * s, cy + 2f * s, kit.line); c.drawLine(cx - 28f * s, cy + 34f * s, cx + 6f * s, cy + 14f * s, kit.line) }
            Game.STORY -> { val r = RectF(cx - 42f * s, cy - 26f * s, cx - 2f * s, cy + 26f * s); c.drawRoundRect(r, 6f, 6f, kit.line); r.offset(44f * s, 0f); c.drawRoundRect(r, 6f, 6f, kit.line) }
            Game.RACE, Game.PLACE -> { c.drawLine(cx - 44f * s, cy + 22f * s, cx + 44f * s, cy + 22f * s, kit.line); c.drawCircle(cx + 18f * s, cy + 2f * s, 9f * s, kit.fill); c.drawCircle(cx - 16f * s, cy + 2f * s, 9f * s, kit.line) }
            Game.FREE -> { c.drawLine(cx - 34f * s, cy + 28f * s, cx + 26f * s, cy - 32f * s, kit.line); c.drawLine(cx - 44f * s, cy + 34f * s, cx + 44f * s, cy + 34f * s, kit.line) }
            // A prompt: ">" and the cursor.
            Game.HACK -> { c.drawLine(cx - 40f * s, cy - 22f * s, cx - 12f * s, cy, kit.line); c.drawLine(cx - 12f * s, cy, cx - 40f * s, cy + 22f * s, kit.line); c.drawLine(cx + 2f * s, cy + 24f * s, cx + 40f * s, cy + 24f * s, kit.line) }
        }
    }

    /** A padlock in lines (a closed game's card). */
    private fun lock(c: Canvas, cx: Float, cy: Float, color: Int) {
        kit.line.strokeWidth = Design.STROKE; kit.line.color = color
        c.drawRoundRect(cx - 20f, cy - 6f, cx + 20f, cy + 24f, 5f, 5f, kit.line)
        c.drawArc(cx - 13f, cy - 30f, cx + 13f, cy + 2f, 180f, 180f, false, kit.line)
        c.drawLine(cx - 13f, cy - 14f, cx - 13f, cy - 6f, kit.line); c.drawLine(cx + 13f, cy - 14f, cx + 13f, cy - 6f, kit.line)
    }

    /** "Până la tasta S: 2 din 4 taste gata" (or every key open). */
    private fun untilLine(st: TypingState, pr: List<KeyProgress>): String {
        val n = st.nextKey ?: return str(R.string.typing_all_open)
        return str(R.string.typing_until_key, n.uppercaseChar().toString(), pr.count { it.need == Need.NONE }, pr.size)
    }

    /** The keys that hold the next one back, weakest first: "D: mai atent · J: mai repede". */
    private fun blockers(pr: List<KeyProgress>, max: Int = 3): String = pr.filter { it.need != Need.NONE }.sortedBy { it.frac }.take(max)
        .joinToString("  ·  ") { str(when (it.need) { Need.CAREFUL -> R.string.typing_need_careful; Need.FASTER -> R.string.typing_need_faster; else -> R.string.typing_need_practice }, it.key.uppercaseChar().toString()) }

    /** One sentence for the voice: what to do for the next key ("" when every key is open). */
    private fun nextSaid(st: TypingState, pr: List<KeyProgress>): String {
        val n = st.nextKey ?: return ""
        val b = pr.filter { it.need != Need.NONE }.minByOrNull { it.frac } ?: return ""
        val what = str(when (b.need) { Need.CAREFUL -> R.string.typing_said_careful; Need.FASTER -> R.string.typing_said_faster; else -> R.string.typing_said_practice }, b.key.uppercaseChar().toString())
        return str(R.string.typing_next_said, n.uppercaseChar().toString(), what)
    }

    /** No external alphabetic keyboard on this wall (the remote still chooses; typing needs one). */
    private var kbAt = 0L
    private var kbHere = true
    private fun keyboardHere(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - kbAt < 2000) return kbHere
        kbAt = now
        kbHere = InputDevice.getDeviceIds().any { id ->
            val d = InputDevice.getDevice(id) ?: return@any false
            d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC && !d.isVirtual &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || d.isExternal)
        }
        return kbHere
    }

    // ---- home -------------------------------------------------------------------------------------

    /** The person's keyboard as a constellation, the games (the suggested one focused), the tune. */
    private inner class Home(val p: Learner) : Stage() {
        override val name = "home"
        override val menu = true
        val accent = Design.accent(p.accent)
        val st = state(p)
        val open = TypingCoach.suggest(st, p.guest)
        /** The games still closed, shown dimmed with the number of keys that opens them (owner 2026-12-12). */
        val closed = Ladder.closed(st.known)
        val games = open + closed
        val capped = capped(p)
        var focus = 0
        val glow = Glow(games.size)
        var tune = sfx.tune
        val progress = st.progress()
        val until = untilLine(st, progress)
        val holding = blockers(progress)

        override fun enter(now: Long) {
            if (capped) { say(str(R.string.learn_done_today)); return }
            val next = nextSaid(st, progress)
            if (next.isNotEmpty() && st.runs > 0) { say(next); sayNext(str(R.string.typing_pick)) } else say(str(R.string.typing_pick))
        }

        override fun draw(c: Canvas, now: Long) {
            glow.step(now) { it == focus }
            // "Bună, Ana!" with the name in the person's colour.
            val hello = str(R.string.typing_hello, "\u0000")
            var x = Design.SAFE
            kit.titleLeft.color = Design.TEXT
            val before = hello.substringBefore('\u0000'); val after = hello.substringAfter('\u0000')
            c.drawText(before, x, 84f, kit.titleLeft); x += kit.titleLeft.measureText(before)
            kit.titleLeft.color = accent
            c.drawText(p.name, x, 84f, kit.titleLeft); x += kit.titleLeft.measureText(p.name)
            kit.titleLeft.color = Design.TEXT
            c.drawText(after, x, 84f, kit.titleLeft)
            if (p.child && !p.preview) learn?.child(p.id)?.let { ch ->
                kit.ring(c, Design.W - Design.SAFE - 26f, 66f, 26f, minutesToday().toFloat() / ch.dailyMin, accent)
                // What the ring is: today's minutes against the day's.
                kit.small.textAlign = Paint.Align.RIGHT; kit.small.textSize = Design.BODY; kit.small.color = Design.TEXT
                c.drawText(str(R.string.typing_minutes_today, minutesToday(), ch.dailyMin), Design.W - Design.SAFE - 70f, 76f, kit.small)
            }
            // The keyboard: the keys being learnt fill up as they come; the next key to open is outlined.
            val k = HOME_KEY
            val fill = progress.associate { it.key to it.frac }
            board(c, (Design.W - boardWidth(k)) / 2, 116f, k, accent, { st.state(it) }, null, hands = false, fill = { fill[it] ?: 0f }, next = st.nextKey)
            // How far the next key is, and what holds it back; the tune.
            kit.small.textAlign = Paint.Align.LEFT
            kit.small.textSize = Design.BODY
            kit.small.color = Design.TEXT
            c.drawText(until, Design.SAFE, 420f, kit.small)
            kit.small.textAlign = Paint.Align.RIGHT
            c.drawText("♪ ${tune.title} · ${tune.composer}", Design.W - Design.SAFE, 420f, kit.small)
            if (!keyboardHere()) {
                kit.hint.color = Design.TEXT
                c.drawText(str(R.string.typing_no_keyboard), Design.W / 2, 462f, kit.hint)
            } else {
                kit.small.textAlign = Paint.Align.LEFT; kit.small.color = accent
                if (holding.isNotEmpty()) c.drawText(holding, Design.SAFE, 460f, kit.small)
                if (now - lastTouch > 6000) {
                    kit.hint.textAlign = Paint.Align.RIGHT; kit.hint.color = Design.DIM
                    c.drawText(str(R.string.typing_home_hint), Design.W - Design.SAFE, 460f, kit.hint)
                    kit.hint.textAlign = Paint.Align.CENTER
                }
            }
            kit.small.textAlign = Paint.Align.CENTER
            if (capped) {
                kit.title.color = Design.TEXT
                c.drawText(str(R.string.learn_done_today), Design.W / 2, 560f, kit.title)
                if (now - stageAt > 10_000) act.finish()
                return
            }
            val cx = xs(games.size, GAME_CARD + 34f)
            val known = st.known.coerceAtLeast(Ladder.START)
            for ((i, g) in games.withIndex()) {
                if (i < open.size) {
                    kit.card(c, cx[i], GAME_Y, accent, glow.v[i], "", size = GAME_CARD)
                    icon(c, g, cx[i], GAME_Y, glow.v[i])
                    // Never played yet: a dot in the person's colour ("nou").
                    if (st.runs > 0 && st.played[g] == null && g != Game.HANDS) {
                        kit.fill.color = accent
                        c.drawCircle(cx[i] + GAME_CARD / 2 - 4f, GAME_Y - GAME_CARD / 2 + 4f, 11f, kit.fill)
                    }
                } else {
                    // Closed: dimmed, a padlock and the keys that open it (the reason in white, design-system rule).
                    kit.card(c, cx[i], GAME_Y, accent, 0f, "", size = GAME_CARD, dim = true)
                    if (i == focus) { kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.TEXT; c.drawRoundRect(cx[i] - GAME_CARD / 2, GAME_Y - GAME_CARD / 2, cx[i] + GAME_CARD / 2, GAME_Y + GAME_CARD / 2, Design.CARD_RADIUS, Design.CARD_RADIUS, kit.line) }
                    lock(c, cx[i], GAME_Y - 14f, Design.DIM)
                    kit.small.textAlign = Paint.Align.CENTER; kit.small.textSize = Design.BODY; kit.small.color = Design.TEXT
                    c.drawText("${Ladder.opensAt(g)}", cx[i], GAME_Y + 46f, kit.small)
                }
            }
            val g = games[focus]
            kit.label.color = Design.TEXT
            val name = if (focus < open.size) gameName(g)
                else str(R.string.typing_locked_focus, gameName(g), Ladder.opensAt(g), Ladder.opensAt(g) - known)
            kit.fitted(c, name, Design.W / 2, 656f, kit.label, WallKit.NAME, Design.W - 2 * Design.SAFE)
        }

        override fun step(dir: Int) {
            val f = (focus + dir).coerceIn(0, games.size - 1)
            if (f != focus) { focus = f; sfx.tick() }
        }

        /** ↑ ↓ (or Tab): the next tune, played a few notes so it is heard. */
        override fun vertical(dir: Int) {
            val all = Tune.ALL
            tune = all[Math.floorMod(all.indexOf(tune) + dir, all.size)]
            sfx.use(tune)
            prefs.edit().putString("tune.${p.id}", tune.id).apply()
            repeat(1) { sfx.note() }
        }

        override fun ok(now: Long) {
            if (capped) return
            if (focus < open.size) { play(games[focus]); return }
            // A closed game: when it opens.
            val g = games[focus]
            sfx.slip()
            say(str(R.string.typing_locked_said, gameName(g), Ladder.opensAt(g), Ladder.opensAt(g) - st.known.coerceAtLeast(Ladder.START)))
        }

        /** Letters on the home: Enter's job is to start; a letter starts the focused game too (it is what they came for). */
        // Letters only: ` (a compact keyboard's Esc without Fn) and other signs started a game (owner 2026-12-12).
        override fun typed(ch: Char, now: Long) { if (!capped && ch.isLetter() && focus < open.size) play(games[focus]) }

        fun play(g: Game) {
            val s = state(p)
            val rng = Rng(System.nanoTime())
            sfx.restart()
            go(when (g) {
                Game.HANDS -> Hands(p, s)
                Game.FLY -> Fly(p, TypeTexts.letters(s, FLY_N, rng))
                Game.METEOR -> Meteor(p, TypeTexts.words(s, METEOR_N, rng, p.young))
                Game.STORY -> TypeTexts.nextStory(s).let { (story, n) -> Story(p, story, n) }
                Game.RACE -> TypeTexts.race(s, p.guest || (p.grade ?: 0) >= 5, rng).let { Race(p, it.id, it.text, s.best[it.id]?.ghost) }
                Game.PLACE -> Race(p, "", TypeTexts.PLACE, null, place = true)
                Game.FREE -> Free(p)
                // Guided the first time; free for a guest, and for an older child who has done the mission once.
                Game.HACK -> Hack(p, free = p.guest || ("m1" in s.missions && (p.grade ?: 0) >= 3))
            })
        }

        override fun back(): Boolean {
            endSession()
            LessonRoom.end(svc)
            go(Who())
            return true
        }
    }

    // ---- a round of typing (every game but free writing) ------------------------------------------

    /** A text typed with the cursor waiting on slips; [finished] when it is done. */
    private abstract inner class Typing(val p: Learner, text: String, units: TypeRun.Units, val game: Game) : Stage() {
        val accent = Design.accent(p.accent)
        val st0 = state(p)
        /** When the round began (wall clock): a key opened since then is announced at its end. */
        val since = System.currentTimeMillis()

        init { roundBefore = st0.progress(); knownBefore = st0.known.coerceAtLeast(Ladder.START) }
        var run = TypeRun(text, units, Ladder.letters(st0.known.coerceAtLeast(Ladder.START)), caseFree = !Ladder.shiftOn(st0.known))
        var slipAt = 0L
        var lastKey = stageAtNow()
        /** Particles of the last unit caught: where, when. */
        var burstX = 0f
        var burstY = 0f
        var burstAt = 0L

        /** The log's name of what is typed now. */
        abstract fun textKey(): String

        override fun typed(ch: Char, now: Long) {
            if (run.done) return
            lastKey = now
            val u = run.unitAt()
            when (run.type(ch, now)) {
                TypeRun.Hit.SLIP -> { slipAt = now; sfx.slip() }
                TypeRun.Hit.RIGHT -> { sfx.note(); if (run.finished(u)) caught(u, now) }
                TypeRun.Hit.DONE -> { sfx.note(); caught(u, now); finished(now) }
            }
        }

        /** Unit [u] was finished (a point if [TypeRun.clean]). */
        open fun caught(u: Int, now: Long) {}

        /** The text is typed: log it; what comes next is the game's. */
        abstract fun finished(now: Long)

        fun log(): Typed {
            val t = Typed.of(System.currentTimeMillis(), p.id, game, textKey(), p.targetMs, run)
            learn?.typed(t)
            return t
        }

        /** The finger hint shows after a slip, after a pause, for a key just opened, or always ([always]). */
        fun hintOn(now: Long, always: Boolean): Boolean {
            val want = run.expected ?: return false
            return always || now - slipAt < HINT_MS || now - lastKey > PAUSE_HINT_MS ||
                (game != Game.PLACE && (Keyboard.lower(want) == st0.newKey || st0.state(Keyboard.lower(want)) == "new"))
        }

        private var hintA = 0f
        /** The keyboard with the next key's finger, faded in and out at the bottom. */
        fun hint(c: Canvas, now: Long, always: Boolean, top: Float = HINT_TOP, k: Float = HINT_KEY, centre: Float = Design.W / 2) {
            hintA += ((if (hintOn(now, always)) 1f else 0f) - hintA) * 0.18f
            if (hintA < 0.02f) return
            board(c, centre - boardWidth(k) / 2, top, k, accent, { st0.state(it) }, run.expected, hands = true, alpha = hintA)
            run.expected?.let { want ->
                if (Keyboard.needsShift(want) && (Ladder.shiftOn(st0.known) || !want.isLetter())) {
                    kit.hint.color = Design.withAlpha(Design.TEXT, hintA)
                    c.drawText(str(R.string.typing_shift, fingerName(Keyboard.shiftFinger(want))), centre, top - 14f, kit.hint)
                }
            }
        }

        /** The round's header: the name and a dot per unit (filled = right first time, dim ring = slipped). */
        fun header(c: Canvas) {
            kit.name.color = accent
            c.drawText(p.name, Design.SAFE, 64f, kit.name)
            val n = run.spans.size
            if (n > 40) return
            kit.dots(c, Design.SAFE + WallKit.DOT_R, 94f, n, { u ->
                when { run.clean(u) -> Round.Mark.POINT; run.finished(u) -> Round.Mark.MISS; else -> Round.Mark.NONE }
            }, if (run.done) -1 else run.unitAt(), accent)
        }

        /** A few stars flying out of the unit just caught. */
        fun burst(c: Canvas, now: Long) {
            val t = (now - burstAt) / 600f
            if (burstAt == 0L || t >= 1f) return
            val e = WallKit.ease(t)
            kit.fill.color = Design.withAlpha(accent, 1 - t)
            for (i in 0 until 8) {
                val a = Math.PI * 2 * i / 8
                c.drawCircle(burstX + (cos(a) * 70 * e).toFloat(), burstY + (sin(a) * 50 * e).toFloat(), 5f, kit.fill)
            }
        }

        /** Text with what was typed in [accent], the next character underlined, a slip's wrong key shown dim above it. */
        fun typedText(c: Canvas, s: String, from: Int, x0: Float, y: Float, paint: Paint, now: Long) {
            var x = x0
            for ((i, ch) in s.withIndex()) {
                val at = from + i
                val w = paint.measureText(ch.toString())
                paint.color = when {
                    at < run.pos -> accent
                    else -> Design.TEXT
                }
                c.drawText(ch.toString(), x, y, paint)
                if (at == run.pos) {
                    kit.line.strokeWidth = Design.STROKE
                    kit.line.color = if ((now / 500) % 2 == 0L || now - lastKey < 600) accent else Design.withAlpha(accent, 0.4f)
                    c.drawLine(x, y + 12f, x + maxOf(w, paint.textSize * 0.3f), y + 12f, kit.line)
                    val wrong = run.wrong
                    if (wrong != null && now - slipAt < 700) {
                        kit.small.textSize = Design.LABEL
                        kit.small.textAlign = Paint.Align.LEFT
                        kit.small.color = Design.DIM
                        c.drawText(wrong.toString(), x, y - paint.textSize * 0.95f, kit.small)
                        kit.small.textAlign = Paint.Align.CENTER
                    }
                }
                x += w
            }
        }

        /** Left early: what was typed still counts for the keys (when it was enough to say something). */
        override fun back(): Boolean {
            if (run.pos >= 6) log()
            learn?.roundEnd(p.id, "typing", run.points, run.spans.size, false)
            go(Home(p))
            return true
        }
    }

    private fun stageAtNow() = SystemClock.elapsedRealtime()

    /** The keys' progress and the keys open when the last round began: its end shows what the round did. */
    private var roundBefore: List<KeyProgress> = emptyList()
    private var knownBefore = 0
    // ---- Agentul T (plan hacker v1): the room is the network ---------------------------------------

    /**
     * Agentul T, mission 1 (owner's walk-through 2026-12-12): Umbra holds every other wall of the room; from this one the
     * agent lists the room's machines (each wall lights its name), pings one (a pulse with the real time arrives
     * there), reads the clue and gets in with `ssh` and the password: ACCES PERMIS on that wall, in the agent's colour.
     * - Guided (a child's first time): each command shows scrambled, every right key decodes one symbol (a slip writes
     *   nothing), Enter runs it. Points: a command without a slip.
     * - Free (guests; an older child who has done it): the centre says the goal, any command runs (Backspace, ↑ = the
     *   last one); after two misses the command is shown. Points: a step done at the first try.
     * The other walls are driven by [HackRoom]; alone (or every wall busy) the mission plays on this wall only.
     */
    private inner class Hack(p: Learner, val free: Boolean) : Typing(p, " ", TypeRun.Units.WORDS, Game.HACK) {
        override val name = "hack"
        override val repeats get() = free
        val me: Machine = svc?.let { HackRoom.me(it) } ?: Machine(0, "")
        var mission: Mission? = null
        var others: List<Machine> = emptyList()
        var alone = false
        var step = 0
        /** The terminal's lines: text and kind (0 output, 1 a command, 2 the centre's hint). */
        val lines = ArrayList<Pair<String, Int>>()
        val input = StringBuilder()
        var lastCmd = ""
        /** Guided: the command is typed, Enter runs it. */
        var ready = false
        var misses = 0
        var clean = 0
        var startedAt = 0L
        var last: Typed? = null
        val ghostMs: Long? = st0.missions["m1"]
        val umbraMs = ghostMs ?: if (p.guest) 150_000L else 300_000L
        val cards = HashSet<String>()
        var card: io.github.bogdanr.polyorama.core.learn.hack.Step? = null
        /** Map: when each wall was lit (listed), the ping in flight, the walls that are the agent's. */
        val litAt = HashMap<Int, Long>()
        var pingAt = 0L
        var pingTo: Machine? = null
        val mine = HashSet<Int>().apply { add(me.wall) }
        var accessAt = 0L
        var finishAt = 0L
        /** When the last step was done (the mission's time ends here). */
        var doneAt = 0L

        override fun textKey() = "hack:m1:$step"

        override fun enter(now: Long) {
            say(str(R.string.hack_intro_said), LearnVoice.LONG_WAIT_MS)
            val s = svc ?: return
            // The lesson's dark walls light again: this mission needs them (owner: "mega imersiv cu toți pereții").
            LessonRoom.end(s, now = true)
            HackRoom.open(s, p.accent) { took -> post { if (stage === this) setup(took) } }
        }

        private fun setup(took: List<Machine>) {
            alone = took.isEmpty()
            // Alone: a wall that is only in the shell, so the mission still teaches the commands.
            others = took.ifEmpty { listOf(Machine(if (me.wall == 0) 1 else 0, "")) }
            val target = others.first()
            mission = Missions.first(me, others, target, (System.nanoTime() % 1000).toInt())
            startedAt = SystemClock.elapsedRealtime()
            lines += str(R.string.hack_umbra_holds_room) to 2
            begin()
        }

        private fun begin() {
            val m = mission ?: return
            val st = m.steps[step]
            sayNext(st.goal)
            if (st.cmd.isNotEmpty() && cards.add(st.cmd)) { card = st; sayNext(st.meaning.replaceFirstChar { it.uppercase() } + ".") } else card = null
            misses = 0
            input.setLength(0)
            if (!free) { run = TypeRun(st.command, TypeRun.Units.WORDS, Ladder.letters(st0.known.coerceAtLeast(Ladder.START)), caseFree = true); ready = false }
            lastKey = SystemClock.elapsedRealtime()
        }

        override fun typed(ch: Char, now: Long) {
            if (mission == null || accessAt > 0 && finishAt > 0) return
            if (free) {
                if (input.length < 60) { input.append(ch); if (ch != ' ') sfx.note() }
                lastKey = now
                return
            }
            if (ready) { sfx.slip(); return }
            super.typed(ch, now)
        }

        override fun finished(now: Long) { ready = true; sfx.tick() }

        override fun erase() { if (free && input.isNotEmpty()) input.setLength(input.length - 1) }

        override fun vertical(dir: Int) { if (free && dir < 0 && lastCmd.isNotEmpty()) { input.setLength(0); input.append(lastCmd) } }

        override fun ok(now: Long) {
            val m = mission ?: return
            if (finishAt > 0) return
            if (free) { val l = input.toString(); input.setLength(0); if (l.isNotBlank() || m.shell.asking != null) execute(l, now) }
            else if (ready) {
                last = log()
                if (run.totalSlips == 0) clean++
                execute(run.text, now)
            }
        }

        private fun execute(line: String, now: Long) {
            val m = mission ?: return
            val sh = m.shell
            val pw = sh.asking != null
            lines += (sh.prompt + if (pw) "•".repeat(line.length) else line) to 1
            if (!pw && line.isNotBlank()) lastCmd = line.trim()
            val o = sh.run(line)
            if (o.effect == Effect.Clear) lines.clear()
            for (l in o.lines) lines += l to 0
            when (val e = o.effect) {
                is Effect.Listed -> e.machines.forEachIndexed { i, x ->
                    litAt[x.wall] = now + i * NAME_STEP_MS
                    if (x.unit.isNotEmpty() && x != me) HackRoom.send(x, HackWire.NAME, afterMs = i * NAME_STEP_MS)
                }
                is Effect.Ping -> {
                    pingTo = e.m; pingAt = now
                    lines += "PING ${e.m.name}" to 0
                    Thread({
                        val ms = if (e.m.unit.isEmpty()) 3L else HackRoom.ping(e.m)
                        if (ms != null) HackRoom.send(e.m, HackWire.PULSE, "ms" to "$ms")
                        post {
                            lines += (if (ms != null) str(R.string.hack_ping_line, e.m.name, ms) else str(R.string.hack_ping_none, e.m.name)) to 0
                        }
                    }, "hack-ping").start()
                    sfx.tick()
                }
                is Effect.Login -> HackRoom.send(e.m, HackWire.SHELL, "text" to "${me.name}: ssh ${e.m.name}\n" + str(R.string.hack_password_for, e.m.name))
                is Effect.In -> {
                    accessAt = now; mine += e.m.wall
                    HackRoom.send(e.m, HackWire.FREED, "name" to p.name)
                    sfx.end()
                    say(str(R.string.hack_access_said))
                }
                else -> {}
            }
            val st = m.steps[step]
            if (st.done(sh, o)) {
                if (free && misses == 0) clean++
                step++
                if (step >= m.steps.size) { doneAt = now; finishAt = now + FINISH_MS; return }
                begin()
            } else if (free) {
                misses++
                if (misses >= 2) lines += str(R.string.hack_try, st.command) to 2
            } else if (!o.ok) begin()
        }

        private fun complete() {
            val m = mission ?: return
            val ms = doneAt - startedAt
            val t = Typed(System.currentTimeMillis(), p.id, Game.HACK, "hack:m1:done", p.targetMs, 0, 0, ms, clean, m.steps.size, emptyMap())
            learn?.typed(t)
            fun sec(x: Long) = String.format(Locale("ro"), "%d:%02d", x / 60_000, x / 1000 % 60)
            val g = ghostMs
            val extra = m.outro + " " + when {
                g == null -> str(R.string.hack_time_first, sec(ms))
                ms < g -> str(R.string.hack_time_won, ((g - ms) / 1000).toString())
                else -> str(R.string.hack_time_lost, ((ms - g) / 1000).toString())
            }
            // The mission's end shows its time (its record has no characters: no speed line from one short command).
            endRound(p, clean, m.steps.size, t, since, extra)
        }

        override fun leave() {
            // After ACCES PERMIS the freed wall stays the agent's through the end screen; leaving early lets go at once.
            val s = svc
            val relight = { HackRoom.end(); if (p.child && !p.preview && s != null && stage !is Hack) LessonRoom.begin(s) }
            if (finishAt > 0) postDelayed({ if (stage !is Hack) relight() }, END_HOLD_MS) else relight()
        }

        override fun back(): Boolean {
            if (finishAt == 0L) learn?.roundEnd(p.id, "typing", clean, mission?.steps?.size ?: 0, false)
            go(Home(p))
            return true
        }

        // ---- drawing ------------------------------------------------------------------------------

        override fun draw(c: Canvas, now: Long) {
            if (finishAt > 0 && now >= finishAt) { finishAt = Long.MAX_VALUE; complete(); return }
            val m = mission
            kit.name.color = accent
            c.drawText(p.name, Design.SAFE, 64f, kit.name)
            kit.small.textAlign = Paint.Align.RIGHT; kit.small.textSize = Design.BODY; kit.small.color = Design.TEXT
            c.drawText(str(R.string.hack_mission_title, 1, m?.title ?: ""), Design.W - Design.SAFE, 60f, kit.small)
            umbraBar(c, now)
            if (m == null) {
                kit.title.color = Design.ALERT
                c.drawText(str(R.string.hack_connecting) + ".".repeat(((now / 400) % 4).toInt()), Design.W / 2, 330f, kit.title)
                return
            }
            // The goal.
            val goal = if (step < m.steps.size) m.steps[step].goal else m.outro
            kit.fill.color = accent
            c.drawCircle(Design.SAFE + 8f, 132f, 7f, kit.fill)
            kit.small.textAlign = Paint.Align.LEFT; kit.small.color = Design.TEXT; kit.small.textSize = 32f
            kit.fitted(c, goal, Design.SAFE + 28f, 143f, kit.small, 32f, TERM_W - 28f)
            kit.small.textSize = Design.BODY
            terminal(c, now, m)
            roomMap(c, now, m)
            card?.let { cardBox(c, it) }
            // The finger hint under the terminal, clear of the map and the card.
            if (!free && accessAt == 0L) hint(c, now, always = p.young, top = 492f, k = 44f, centre = Design.SAFE + TERM_W / 2)
            if (accessAt > 0) access(c, now, m)
        }

        private fun umbraBar(c: Canvas, now: Long) {
            if (startedAt == 0L) return
            val f = ((now - startedAt).toFloat() / umbraMs).coerceIn(0f, 1f)
            val x1 = Design.W - Design.SAFE; val x0 = x1 - 240f; val y = 100f
            kit.small.textAlign = Paint.Align.RIGHT; kit.small.color = Design.ALERT; kit.small.textSize = Design.BODY
            c.drawText(if (ghostMs != null) str(R.string.hack_umbra_ghost) else "Umbra", x0 - 16f, y + 10f, kit.small)
            kit.line.strokeWidth = Design.STROKE
            kit.line.color = Design.FAINT; c.drawLine(x0, y, x1, y, kit.line)
            kit.line.color = Design.ALERT; c.drawLine(x0, y, x0 + (x1 - x0) * f, y, kit.line)
        }

        private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.MONOSPACE }

        private fun terminal(c: Canvas, now: Long, m: Mission) {
            val baseY = 450f
            mono.textAlign = Paint.Align.LEFT
            mono.textSize = 28f
            // History, newest at the bottom, above the line being typed.
            var y = baseY - 52f
            for ((text, kind) in lines.asReversed()) {
                if (y < 190f) break
                mono.color = when (kind) { 1 -> Design.TEXT; 2 -> accent; else -> Design.LIT }
                kit.fit(mono, text, 28f, TERM_W)
                c.drawText(text, Design.SAFE, y, mono)
                mono.textSize = 28f
                y -= 38f
            }
            if (step >= m.steps.size) return
            val prompt = m.shell.prompt
            mono.textSize = 34f
            mono.color = Design.DIM
            c.drawText(prompt, Design.SAFE, baseY, mono)
            var x = Design.SAFE + mono.measureText(prompt)
            val cw = mono.measureText("m")
            val pw = m.shell.asking != null
            if (free) {
                mono.color = Design.TEXT
                val s = if (pw) "•".repeat(input.length) else input.toString()
                c.drawText(s, x, baseY, mono); x += mono.measureText(s)
                if ((now / 500) % 2 == 0L) { kit.fill.color = accent; c.drawRect(x + 2f, baseY - 28f, x + cw - 2f, baseY + 6f, kit.fill) }
                return
            }
            // Guided: typed = decoded (the accent), the rest scrambled, changing.
            val text = run.text
            for (i in text.indices) {
                val ch = when {
                    i < run.pos -> if (pw) '•' else text[i]
                    text[i] == ' ' -> ' '
                    else -> SCRAMBLE[((i * 31 + now / 110) % SCRAMBLE.length).toInt()]
                }
                mono.color = if (i < run.pos) accent else Design.TEXT
                c.drawText(ch.toString(), x, baseY, mono)
                if (i == run.pos) {
                    kit.line.strokeWidth = Design.STROKE
                    kit.line.color = if ((now / 500) % 2 == 0L || now - lastKey < 600) accent else Design.withAlpha(accent, 0.4f)
                    c.drawLine(x, baseY + 12f, x + cw, baseY + 12f, kit.line)
                }
                x += cw
            }
            if (ready) {
                // Enter runs it.
                val a = if ((now / 450) % 2 == 0L) 1f else 0.45f
                val l = x + 16f
                kit.line.strokeWidth = 3f; kit.line.color = Design.withAlpha(accent, a)
                c.drawRoundRect(l, baseY - 32f, l + 116f, baseY + 10f, 10f, 10f, kit.line)
                mono.textSize = 28f; mono.color = Design.withAlpha(accent, a)
                c.drawText("Enter", l + 16f, baseY - 2f, mono)
            }
        }

        /** The room as a network: this wall in the centre, the others round it (Umbra's in red, the agent's filled). */
        private fun roomMap(c: Canvas, now: Long, m: Mission) {
            val cx = 1056f; val cy = 300f; val r = 118f
            val all = others
            fun pos(i: Int): Pair<Float, Float> {
                val a = -Math.PI / 2 + 2 * Math.PI * i / maxOf(1, all.size)
                return (cx + r * kotlin.math.cos(a)).toFloat() to (cy + r * kotlin.math.sin(a)).toFloat()
            }
            for ((i, x) in all.withIndex()) {
                val (px, py) = pos(i)
                kit.line.strokeWidth = 3f
                kit.line.color = when { x.wall in mine -> accent; x == pingTo -> Design.LIT; else -> Design.FAINT }
                c.drawLine(cx, cy, px, py, kit.line)
            }
            // The ping in flight: out and back.
            if (pingAt > 0 && now - pingAt < 1000) pingTo?.let { t ->
                val (px, py) = pos(all.indexOf(t).coerceAtLeast(0))
                val k = (now - pingAt) / 500f
                val e = if (k < 1) WallKit.ease(k) else 1 - WallKit.ease(k - 1)
                kit.fill.color = accent
                c.drawCircle(cx + (px - cx) * e, cy + (py - cy) * e, 8f, kit.fill)
            }
            kit.fill.color = accent
            c.drawCircle(cx, cy, 18f, kit.fill)
            for ((i, x) in all.withIndex()) {
                val (px, py) = pos(i)
                val lit = litAt[x.wall]?.let { now >= it && now - it < 1200 } == true
                when {
                    x.wall in mine -> { kit.fill.color = accent; c.drawCircle(px, py, 16f, kit.fill) }
                    else -> {
                        kit.fill.color = Color.BLACK; c.drawCircle(px, py, 15f, kit.fill)
                        kit.line.strokeWidth = Design.STROKE
                        kit.line.color = if (lit) Design.TEXT else if (x.unit.isEmpty()) Design.DIM else Design.ALERT
                        c.drawCircle(px, py, if (lit) 20f else 15f, kit.line)
                    }
                }
                kit.small.textAlign = Paint.Align.CENTER; kit.small.textSize = Design.BODY; kit.small.color = Design.TEXT
                c.drawText("${x.wall + 1}", px, py + (if (py >= cy) 50f else -28f), kit.small)
            }
            kit.small.color = accent
            c.drawText("${me.wall + 1}", cx, cy + 50f, kit.small)
            if (alone) {
                kit.small.color = Design.LIT
                kit.wrap(kit.small, str(R.string.hack_alone), 352f).forEachIndexed { i, l -> c.drawText(l, cx, 410f + i * 34f, kit.small) }
            }
        }

        /** A command met for the first time: what it is. */
        private fun cardBox(c: Canvas, s: io.github.bogdanr.polyorama.core.learn.hack.Step) {
            val l = 880f; val r = Design.W - Design.SAFE; val t = 500f
            kit.small.textSize = Design.BODY
            val words = kit.wrap(kit.small, s.meaning, r - l - 40f)
            val b = t + 70f + words.size * 36f
            kit.fill.color = Color.BLACK; c.drawRoundRect(l, t, r, b, 16f, 16f, kit.fill)
            kit.line.strokeWidth = 3f; kit.line.color = accent; c.drawRoundRect(l, t, r, b, 16f, 16f, kit.line)
            mono.textSize = 36f; mono.color = accent; mono.textAlign = Paint.Align.LEFT
            c.drawText(s.cmd, l + 20f, t + 48f, mono)
            kit.small.textAlign = Paint.Align.LEFT; kit.small.color = Design.TEXT
            words.forEachIndexed { i, w -> c.drawText(w, l + 20f, t + 90f + i * 36f, kit.small) }
        }

        /** ACCES PERMIS on this wall too: a scan line, the words over the terminal. */
        private fun access(c: Canvas, now: Long, m: Mission) {
            val t = now - accessAt
            if (t < 800) {
                val y = Design.H * (t / 700f)
                kit.line.strokeWidth = Design.STROKE; kit.line.color = accent
                c.drawLine(0f, y, Design.W, y, kit.line)
            }
            val a = WallKit.ease((t - 250) / 450f)
            if (a <= 0f) return
            kit.fill.color = Design.withAlpha(Color.BLACK, a)
            c.drawRect(0f, 170f, 860f, 720f, kit.fill)
            kit.title.color = Design.withAlpha(Color.WHITE, a); kit.title.textSize = 80f; kit.title.letterSpacing = 0.08f
            c.drawText(str(R.string.hack_access), 440f, 380f, kit.title)
            kit.title.letterSpacing = 0f; kit.title.textSize = Design.TITLE
            kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.withAlpha(accent, a)
            c.drawLine(230f, 418f, 650f, 418f, kit.line)
            kit.msg.color = Design.withAlpha(accent, a)
            c.drawText(m.outro, 440f, 480f, kit.msg)
        }
    }

    /** The round's end: the points, the speed and accuracy, a key opened since [since] (wall clock) or a ghost beaten; then home. */
    private fun endRound(p: Learner, points: Int, units: Int, t: Typed?, since: Long, extra: String = "") {
        rounds++
        learn?.roundEnd(p.id, "typing", points, units, true)
        sfx.end()
        go(End(p, points, units, t, extra, since))
    }

    /** Mâinile acasă: the first time the home row; later, a key just opened, pressed five times with its finger. */
    private inner class Hands(p: Learner, st: TypingState) : Typing(p,
        st.newKey?.takeIf { st.runs > 0 }?.toString()?.repeat(HANDS_N) ?: "fjfjdkdk", TypeRun.Units.CHARS, Game.HANDS) {
        override val name = "hands"
        val first = st.runs == 0 || st.newKey == null

        override fun textKey() = "w"

        override fun enter(now: Long) {
            if (first) { say(str(R.string.typing_home_row), LearnVoice.LONG_WAIT_MS); sayNext(str(R.string.typing_press_shown), LearnVoice.LONG_WAIT_MS) }
            else say(str(R.string.typing_new_key_said, fingerName(Keyboard.fingerOf(run.text[0]))), LearnVoice.LONG_WAIT_MS)
        }

        override fun draw(c: Canvas, now: Long) {
            header(c)
            kit.title.color = Design.TEXT
            val want = run.expected ?: run.text.last()
            val title = if (first) str(R.string.typing_home_row_title) else str(R.string.typing_new_key, want.uppercaseChar().toString())
            c.drawText(title, Design.W / 2, 150f, kit.title)
            kit.msg.color = accent
            c.drawText(fingerName(Keyboard.fingerOf(want)), Design.W / 2, 206f, kit.msg)
            kit.question.color = Design.TEXT
            c.drawText(want.uppercaseChar().toString(), Design.W / 2, 330f, kit.question)
            hint(c, now, always = true, top = 380f)
        }

        override fun finished(now: Long) {
            log()
            // Straight on to the fireflies with the new key among them.
            val s = state(p)
            go(Fly(p, TypeTexts.letters(s, FLY_N, Rng(System.nanoTime()))))
        }
    }

    /** Licurici: one letter at a time drifts in; its key catches it and it flies to the jar. */
    private inner class Fly(p: Learner, letters: String) : Typing(p, letters, TypeRun.Units.CHARS, Game.FLY) {
        override val name = "fly"
        var flyFrom = -1
        var flyAt = 0L
        var caughtN = 0

        override fun textKey() = "w"

        override fun enter(now: Long) { say(str(R.string.typing_fly_hint)) }

        override fun caught(u: Int, now: Long) {
            if (run.clean(u)) { flyFrom = u; flyAt = now; caughtN++ }
        }

        override fun draw(c: Canvas, now: Long) {
            header(c)
            // The jar: top right, a dot for each firefly caught.
            val jx = Design.W - Design.SAFE - 60f
            val jr = RectF(jx - 50f, 50f, jx + 50f, 150f)
            kit.line.strokeWidth = 3f; kit.line.color = Design.DIM
            c.drawRoundRect(jr, 18f, 18f, kit.line)
            kit.fill.color = accent
            for (i in 0 until caughtN - if (now - flyAt < Design.COMET_MS) 1 else 0) {
                c.drawCircle(jx - 34f + (i % 6) * 13.6f, 136f - (i / 6) * 13f, 4.5f, kit.fill)
            }
            // The letters: the one to catch big, the next ones coming along a gentle wave.
            val y0 = 270f
            for (k in 0..4) {
                val i = run.pos + k
                if (i >= run.text.length) break
                val ch = run.text[i].uppercaseChar().toString()
                val wob = (sin((now / 600.0) + i) * 10).toFloat()
                if (k == 0) {
                    val shake = if (now - slipAt < 300) (sin(now / 18.0) * 8).toFloat() else 0f
                    kit.fill.color = accent
                    c.drawCircle(FLY_X + shake, y0 + 44f + wob, 10f, kit.fill)
                    kit.question.color = Design.TEXT
                    c.drawText(ch, FLY_X + shake, y0 + wob, kit.question)
                } else {
                    kit.label.color = Design.withAlpha(Design.TEXT, 0.8f - k * 0.13f)
                    c.drawText(ch, FLY_X + 90f + k * 90f, y0 - 10f + wob, kit.label)
                }
            }
            // The one just caught flying to the jar.
            val t = (now - flyAt).toFloat() / Design.COMET_MS
            if (flyFrom >= 0 && t < 1f) {
                val e = WallKit.ease(t)
                kit.fill.color = accent
                c.drawCircle(FLY_X + (jx - FLY_X) * e, y0 + 44f + (110f - y0 - 44f) * e, 8f, kit.fill)
            }
            hint(c, now, always = true)
        }

        override fun finished(now: Long) {
            val t = log()
            endRound(p, run.points, run.spans.size, t, since)
        }
    }

    /** Meteori: words drift across from the right; typing one bursts it. One that reaches the left comes round, slower. */
    private inner class Meteor(p: Learner, val words: List<String>) : Typing(p, words.joinToString(" "), TypeRun.Units.WORDS, Game.METEOR) {
        override val name = "meteor"
        /** The current word's left edge, px; the drift, px/s. */
        var x = 820f
        var speed: Float
        var at = stageAtNow()
        var wound = 0

        init {
            kit.reading.textSize = WallKit.WORD
            val charW = kit.reading.measureText("abcdefghij") / 10
            speed = (charW * 60_000f / p.targetMs / 60f) * 0.8f
        }

        override fun textKey() = "w"

        override fun enter(now: Long) { say(str(R.string.typing_meteor_hint)) }

        override fun caught(u: Int, now: Long) {
            val w = words.getOrNull(u) ?: return
            kit.reading.textSize = WallKit.WORD
            burstX = x + kit.reading.measureText(w) / 2; burstY = METEOR_Y - 34f; burstAt = now
            if (run.clean(u)) sfx.tick()
            x += kit.reading.measureText("$w ")
        }

        override fun draw(c: Canvas, now: Long) {
            header(c)
            val dt = (now - at).coerceIn(0, 100) / 1000f
            at = now
            // Drift only while the person is typing or about to: a pause doesn't run the word away.
            if (now - stageAt > 1500) x -= speed * dt
            if (x < Design.SAFE) { x = 760f; speed *= 0.8f; wound++ }
            val u = run.unitAt()
            kit.reading.textSize = WallKit.WORD
            kit.reading.textAlign = Paint.Align.LEFT
            var wx = x
            for (i in u until minOf(words.size, u + 4)) {
                val w = words[i]
                val span = run.spans[i]
                if (i == u) {
                    // The picture of a word the young reader knows, over it.
                    val pic = if (p.young) TypeTexts.picture(w) else ""
                    if (pic.isNotEmpty() && kit.canDraw(pic)) { kit.picture.textSize = 72f; c.drawText(pic, wx + kit.reading.measureText(w) / 2, METEOR_Y - 120f, kit.picture) }
                    typedText(c, w, span.first, wx, METEOR_Y, kit.reading, now)
                    kit.reading.textSize = WallKit.WORD
                } else {
                    kit.reading.color = Design.withAlpha(Design.TEXT, 0.55f)
                    c.drawText(w, wx, METEOR_Y, kit.reading)
                }
                wx += kit.reading.measureText("$w ")
                if (wx > Design.W) break
            }
            kit.reading.textAlign = Paint.Align.CENTER
            burst(c, now)
            hint(c, now, always = p.young)
        }

        override fun finished(now: Long) {
            val t = log()
            endRound(p, run.points, run.spans.size, t, since)
        }
    }

    /** Povestea: the story a sentence at a time; each read aloud when typed; the whole story at its end. */
    private inner class Story(p: Learner, val story: TypeTexts.Story, var n: Int) :
        Typing(p, TypeTexts.sentence(story, n), TypeRun.Units.WORDS, Game.STORY) {
        override val name = "story"
        var left = SENTENCES
        var points = 0
        var units = 0
        var last: Typed? = null
        /** Typed and being read: the next sentence after its voice. */
        var readAt = 0L

        override fun textKey() = "story:${story.id}:$n"

        override fun enter(now: Long) {
            prefetch((0 until SENTENCES).map { TypeTexts.sentence(story, n + it) })
            say(if (n % story.sentences.size == 0) story.title else str(R.string.typing_story_hint))
        }

        override fun draw(c: Canvas, now: Long) {
            header(c)
            kit.small.textAlign = Paint.Align.RIGHT
            kit.small.textSize = Design.BODY
            kit.small.color = Design.DIM
            c.drawText(story.title, Design.W - Design.SAFE, 64f, kit.small)
            kit.small.textAlign = Paint.Align.CENTER
            // The sentences before this one, dim, above.
            val i = n % story.sentences.size
            kit.para.color = Design.DIM
            kit.para.textSize = Design.LABEL
            var y = 170f
            for (k in maxOf(0, i - 2) until i) { kit.fitted(c, story.sentences[k], Design.SAFE, y, kit.para, Design.LABEL, Design.W - 2 * Design.SAFE); y += 48f }
            // This one, big, wrapped.
            kit.para.textSize = Design.TITLE
            val lines = kit.wrap(kit.para, run.text, Design.W - 2 * Design.SAFE)
            var from = 0
            var ly = 290f
            for (l in lines) {
                typedText(c, l, from, Design.SAFE, ly, kit.para, now)
                from += l.length + 1
                ly += 68f
            }
            kit.para.textSize = Design.LABEL
            burst(c, now)
            if (readAt > 0 && now >= readAt && saying() <= now) { readAt = 0; next(now) }
            if (readAt == 0L) hint(c, now, always = false, top = maxOf(HINT_TOP, ly - 20f))
        }

        override fun caught(u: Int, now: Long) { if (run.clean(u)) sfx.tick() }

        override fun finished(now: Long) {
            last = log()
            points += run.points; units += run.spans.size
            say(run.text, LearnVoice.LONG_WAIT_MS)
            readAt = now + 400
        }

        private fun next(now: Long) {
            n++; left--
            val endOfStory = n % story.sentences.size == 0
            if (endOfStory) { go(StoryEnd(p, story, points, units, last, since)); return }
            if (left <= 0) { endRound(p, points, units, last, since); return }
            run = TypeRun(TypeTexts.sentence(story, n), TypeRun.Units.WORDS, Ladder.letters(st0.known.coerceAtLeast(Ladder.START)), caseFree = !Ladder.shiftOn(st0.known))
            lastKey = now
        }

        override fun back(): Boolean {
            if (readAt > 0) { quiet(); readAt = 0; next(SystemClock.elapsedRealtime()); return true }
            return super.back()
        }
    }

    /** The end of a story: the wall reads it all, then the round's end. */
    private inner class StoryEnd(val p: Learner, val story: TypeTexts.Story, val points: Int, val units: Int, val last: Typed?, val since: Long) : Stage(), Reading {
        override val name = "story_end"
        override val menu = true
        override fun enter(now: Long) {
            say(story.title, LearnVoice.LONG_WAIT_MS)
            for (s in story.sentences) sayNext(s, LearnVoice.LONG_WAIT_MS)
        }
        override fun draw(c: Canvas, now: Long) {
            kit.title.color = Design.TEXT
            c.drawText(story.title, Design.W / 2, 110f, kit.title)
            kit.para.textSize = Design.LABEL
            kit.para.color = Design.TEXT
            var y = 190f
            for (s in story.sentences) { kit.fitted(c, s, Design.SAFE, y, kit.para, Design.LABEL, Design.W - 2 * Design.SAFE); y += 50f }
            kit.msg.color = Design.accent(p.accent)
            c.drawText(str(R.string.typing_story_end), Design.W / 2, 640f, kit.msg)
            if (now - stageAt > 1500 && saying() <= now) endRound(p, points, units, last, since)
        }
        override fun ok(now: Long) { if (now - stageAt > 1500) back() }
        override fun back(): Boolean { quiet(); endRound(p, points, units, last, since); return true }
    }

    /** Cursa cu fantoma: one text against the person's best run on it (the ghost replays its timing). Also a guest's first minute. */
    private inner class Race(p: Learner, val id: String, text: String, val ghost: LongArray?, val place: Boolean = false) :
        Typing(p, text, TypeRun.Units.WORDS, if (place) Game.PLACE else Game.RACE) {
        override val name = if (place) "place" else "race"
        var started = 0L

        override fun textKey() = if (place) "place" else "race:$id"

        override fun enter(now: Long) {
            say(str(when {
                place -> R.string.typing_place_said
                ghost == null -> R.string.typing_race_first
                else -> R.string.typing_race_ghost
            }))
        }

        override fun typed(ch: Char, now: Long) {
            if (started == 0L && run.pos == 0) started = now
            super.typed(ch, now)
        }

        /** How many characters the ghost has typed by [now]. */
        fun ghostAt(now: Long): Int {
            val g = ghost ?: return 0
            if (started == 0L) return 0
            val t = now - started
            var n = 0
            while (n < g.size && g[n] <= t) n++
            return n
        }

        override fun draw(c: Canvas, now: Long) {
            header(c)
            kit.title.color = Design.TEXT
            c.drawText(gameName(game), Design.W / 2, 150f, kit.title)
            // The track: you and the ghost.
            val tx0 = Design.SAFE + 40f; val tx1 = Design.W - Design.SAFE - 40f; val ty = 210f
            kit.line.strokeWidth = 3f; kit.line.color = Design.FAINT
            c.drawLine(tx0, ty, tx1, ty, kit.line)
            val n = run.text.length.toFloat()
            if (ghost != null) {
                val gx = tx0 + (tx1 - tx0) * ghostAt(now) / n
                kit.line.color = Design.TEXT
                c.drawCircle(gx, ty, 11f, kit.line)
            }
            kit.fill.color = accent
            c.drawCircle(tx0 + (tx1 - tx0) * run.pos / n, ty, 11f, kit.fill)
            // The text, the ghost's place in it as a ring under its character.
            kit.para.textSize = Design.TITLE
            val lines = kit.wrap(kit.para, run.text, Design.W - 2 * Design.SAFE)
            var from = 0
            var ly = 286f
            val g = ghostAt(now)
            for (l in lines) {
                typedText(c, l, from, Design.SAFE, ly, kit.para, now)
                if (ghost != null && g in from until from + l.length + 1 && g < run.text.length) {
                    val gx = Design.SAFE + kit.para.measureText(l.substring(0, (g - from).coerceAtMost(l.length)))
                    kit.line.strokeWidth = 3f; kit.line.color = Design.TEXT
                    c.drawCircle(gx + 10f, ly + 26f, 6f, kit.line)
                }
                from += l.length + 1
                ly += 68f
            }
            kit.para.textSize = Design.LABEL
            hint(c, now, always = false, top = maxOf(HINT_TOP, ly - 20f))
        }

        override fun finished(now: Long) {
            val t = log()
            if (place) {
                val st = state(p)
                val line = str(R.string.typing_placed, st.known, Ladder.ORDER.length)
                endRound(p, run.points, run.spans.size, t, since, line)
                return
            }
            val mine = run.ms
            val theirs = ghost?.lastOrNull()
            val line = when {
                theirs == null -> str(R.string.typing_race_first_done)
                mine < theirs && run.accuracy() >= TypingState.RACE_ACC -> str(R.string.typing_race_won, String.format(Locale("ro"), "%.1f", (theirs - mine) / 1000.0))
                mine < theirs -> str(R.string.typing_race_sloppy)
                else -> str(R.string.typing_race_lost)
            }
            endRound(p, run.points, run.spans.size, t, since, line)
        }
    }

    /** Scriu liber: anything; Enter reads the line aloud (once, never kept); not scored, never logged. */
    private inner class Free(val p: Learner) : Stage() {
        override val name = "free"
        override val repeats = true
        val accent = Design.accent(p.accent)
        val lines = ArrayList<String>()
        val cur = StringBuilder()
        var readAt = 0L

        override fun enter(now: Long) { say(str(R.string.typing_free_said)) }

        override fun draw(c: Canvas, now: Long) {
            kit.name.color = accent
            c.drawText(p.name, Design.SAFE, 64f, kit.name)
            kit.hint.color = Design.DIM
            c.drawText(str(R.string.typing_free_hint), Design.W / 2, 668f, kit.hint)
            kit.para.textSize = Design.TITLE
            val width = Design.W - 2 * Design.SAFE
            val shown = ArrayList<Pair<String, Boolean>>()
            for (l in lines.takeLast(3)) kit.wrap(kit.para, l, width).forEach { shown += it to false }
            val mine = kit.wrap(kit.para, cur.toString(), width).ifEmpty { listOf("") }
            mine.forEach { shown += it to true }
            var y = 170f
            for ((l, live) in shown.takeLast(7)) {
                kit.para.color = if (live) Design.TEXT else Design.DIM
                c.drawText(l, Design.SAFE, y, kit.para)
                if (live && l === mine.last() && (now / 530) % 2 == 0L) {
                    val x = Design.SAFE + kit.para.measureText(l) + 6f
                    kit.line.strokeWidth = Design.STROKE; kit.line.color = accent
                    c.drawLine(x, y - 44f, x, y + 8f, kit.line)
                }
                y += 70f
            }
            kit.para.textSize = Design.LABEL
        }

        override fun typed(ch: Char, now: Long) {
            if (cur.length >= FREE_MAX) { sfx.slip(); return }
            cur.append(ch)
            if (ch != ' ') sfx.note()
        }

        override fun erase() { if (cur.isNotEmpty()) cur.setLength(cur.length - 1) }

        override fun ok(now: Long) {
            val s = cur.toString().trim()
            if (s.isEmpty()) return
            // Sent to fono only now (owner 2026-12-11), read once, never kept.
            say(s, LearnVoice.LONG_WAIT_MS, keep = false)
            lines += s
            cur.setLength(0)
            sfx.restart()
        }

        override fun back(): Boolean { go(Home(p)); return true }
    }

    /** The round's end. */
    private inner class End(val p: Learner, val points: Int, val units: Int, val t: Typed?, val extra: String, since: Long) : Stage() {
        override val name = "end"
        override val menu = true
        val accent = Design.accent(p.accent)
        val opened: Char? = state(p).let { st -> st.newKey?.takeIf { st.newKeyMs >= since } }
        val title = when {
            units > 0 && points == units -> str(R.string.learn_all_first)
            points == 0 -> str(R.string.learn_round_done)
            points == 1 -> str(R.string.learn_point_one, units)
            else -> str(R.string.learn_points, points, units)
        }
        val speed = t?.takeIf { it.chars >= 5 }?.let { str(R.string.typing_speed, (it.cpm / 5).roundToInt(), (it.accuracy * 100).roundToInt()) }.orEmpty()
        val after = state(p)
        val progress = after.progress()
        val before = roundBefore.associate { it.key to it.frac }
        /** Games this round opened (a key can open one: 8 keys open Meteori). */
        val newGames = Ladder.games(after.known.coerceAtLeast(Ladder.START)) - Ladder.games(knownBefore).toSet()
        val until = untilLine(after, progress)
        val holding = blockers(progress)

        override fun enter(now: Long) {
            if (opened != null) {
                // A new key: the moment of the round (owner 2026-12-12: "nu își dă seama când deblochează").
                say(str(R.string.typing_opened_big_said, opened.uppercaseChar().toString()))
                for (g in newGames) sayNext(str(R.string.typing_new_game, gameName(g)))
                return
            }
            say(title)
            if (extra.isNotEmpty()) sayNext(extra)
            nextSaid(after, progress).takeIf { it.isNotEmpty() }?.let(::sayNext)
        }

        override fun draw(c: Canvas, now: Long) {
            kit.name.color = accent
            c.drawText(p.name, Design.SAFE, 64f, kit.name)
            val k = 44f
            val left = (Design.W - boardWidth(k)) / 2
            if (opened != null) {
                // The new key, big, in the person's colour; the keyboard below with it lit.
                val tt = WallKit.ease((now - stageAt) / 700f)
                kit.title.color = Design.TEXT
                c.drawText(str(R.string.typing_opened_big), Design.W / 2, 150f, kit.title)
                kit.question.color = accent
                kit.question.textSize = WallKit.QUESTION * (0.6f + 0.6f * tt)
                c.drawText(opened.uppercaseChar().toString(), Design.W / 2, 300f, kit.question)
                kit.question.textSize = WallKit.QUESTION
                if (newGames.isNotEmpty()) {
                    kit.msg.color = accent
                    c.drawText(newGames.joinToString("  ·  ") { str(R.string.typing_new_game, gameName(it)) }, Design.W / 2, 372f, kit.msg)
                }
                board(c, left, 420f, k, accent, { after.state(it) }, opened, hands = false, fill = { 0f })
            } else {
                kit.title.color = Design.TEXT
                c.drawText(title, Design.W / 2, 150f, kit.title)
                var y = 210f
                if (speed.isNotEmpty()) { kit.msg.color = Design.TEXT; c.drawText(speed, Design.W / 2, y, kit.msg); y += 50f }
                if (extra.isNotEmpty()) { kit.msg.color = accent; kit.fitted(c, extra, Design.W / 2, y, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE) }
                // What the round did: each key fills from where it was to where it is now.
                val g = WallKit.ease((now - stageAt - 500) / 1200f)
                val fill = progress.associate { p0 -> p0.key to ((before[p0.key] ?: 0f) + (p0.frac - (before[p0.key] ?: 0f)) * g) }
                kit.small.textAlign = Paint.Align.CENTER; kit.small.textSize = Design.BODY; kit.small.color = Design.TEXT
                c.drawText(until, Design.W / 2, 330f, kit.small)
                if (holding.isNotEmpty()) { kit.small.color = accent; c.drawText(holding, Design.W / 2, 372f, kit.small) }
                board(c, left, 420f, k, accent, { after.state(it) }, null, hands = false, fill = { fill[it] ?: 0f }, next = after.nextKey)
            }
            if (now - stageAt > END_MS && saying() <= now) go(Home(p))
        }

        override fun ok(now: Long) { if (now - stageAt > 600) go(Home(p)) }
        override fun back(): Boolean { go(Home(p)); return true }
    }

    companion object {
        const val GUEST_CARD = 130f
        const val GAME_CARD = 130f
        const val GAME_Y = 556f
        const val HOME_KEY = 52f
        const val HINT_KEY = 52f
        const val HINT_TOP = 400f
        /** The voice under the notes in Tastez (notes measured ~-21 dBFS RMS at full velocity, the voice ~-15). */
        const val VOICE_GAIN = 0.5f
        // Agentul T
        const val TERM_W = 790f
        const val NAME_STEP_MS = 450L
        const val FINISH_MS = 4200L
        const val END_HOLD_MS = 6000L
        const val SCRAMBLE = "#%&@!?<>/{}[]=+*$0123456789ABCDEF"
        const val FLY_X = 360f
        const val METEOR_Y = 330f
        const val FLY_N = 20
        const val METEOR_N = 10
        const val HANDS_N = 5
        const val SENTENCES = 3
        const val FREE_MAX = 400
        const val HINT_MS = 3000L
        const val PAUSE_HINT_MS = 4000L
        const val END_MS = 6000L
        const val ACTIVE_GAP_MS = 60_000L
        const val IDLE_EXIT_MS = 180_000L

        /** Where each finger rests (the space bar for the thumbs). */
        val HOMES: List<Pair<Finger, Char>> = listOf(
            Finger.L_PINKY to 'a', Finger.L_RING to 's', Finger.L_MIDDLE to 'd', Finger.L_INDEX to 'f',
            Finger.R_INDEX to 'j', Finger.R_MIDDLE to 'k', Finger.R_RING to 'l', Finger.R_PINKY to 'ș', Finger.THUMB to ' ',
        )
    }
}
