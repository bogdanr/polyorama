package io.github.bogdanr.polyorama.agent.learn

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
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
import io.github.bogdanr.polyorama.core.learn.Problem
import io.github.bogdanr.polyorama.core.learn.LearnEnglish
import io.github.bogdanr.polyorama.core.learn.Answer
import io.github.bogdanr.polyorama.core.learn.Attempt
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.Composer
import io.github.bogdanr.polyorama.core.learn.Explain
import io.github.bogdanr.polyorama.core.learn.Fading
import io.github.bogdanr.polyorama.core.learn.Figure
import io.github.bogdanr.polyorama.core.learn.Format
import io.github.bogdanr.polyorama.core.learn.Input
import io.github.bogdanr.polyorama.core.learn.Item
import io.github.bogdanr.polyorama.core.learn.LineSpec
import io.github.bogdanr.polyorama.core.learn.Pack
import io.github.bogdanr.polyorama.core.learn.Recogniser
import io.github.bogdanr.polyorama.core.learn.ReadSkill
import io.github.bogdanr.polyorama.core.learn.TableSkill
import io.github.bogdanr.polyorama.core.learn.Tables
import io.github.bogdanr.polyorama.core.learn.WordProblems
import io.github.bogdanr.polyorama.core.learn.Release
import io.github.bogdanr.polyorama.core.learn.Round
import io.github.bogdanr.polyorama.core.learn.Skill
import io.github.bogdanr.polyorama.core.learn.Skills
import io.github.bogdanr.polyorama.core.learn.Track
import io.github.bogdanr.polyorama.core.learn.exam.Bilingual
import io.github.bogdanr.polyorama.core.learn.exam.Exam
import io.github.bogdanr.polyorama.core.learn.exam.ExamComposer
import io.github.bogdanr.polyorama.core.learn.exam.ExamMath
import io.github.bogdanr.polyorama.core.learn.exam.MathText
import io.github.bogdanr.polyorama.core.learn.body.Lanes
import io.github.bogdanr.polyorama.core.learn.body.Line
import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Învățăm on the wall (plan learn-v1 §1.3, learn-v2): who is learning → their sky → a round → its end →
 * the sky. Everything is in the home's language, Romanian or English (owner 2026-12-28): the exam's questions hold both
 * ([Bilingual]), the general maths is said in English by [LearnEnglish]; reading and syllables are Romanian lessons and an
 * English home does not see them. What is logged is the same in both.
 *
 * One way to play everywhere (§1.1 rule 1): walk under what you choose and jump (Kinect), or ← → OK
 * (remote); both work at once, standing still never answers. Masa (word problems) is seated: the remote.
 * Back leaves a round (logged as left), then the sky, then the screen. Each frame is guarded: a bad one
 * is recorded and skipped, repeated failures leave the screen.
 *
 * The voice ([LearnVoice], learn-v2 LV) reads the instructions, "Uite cum", the end of a round, the reading
 * words and the word problems, once the owner has released it ([Pack.VOICE]; the preview profile hears it
 * at once). It never says a child's name.
 */
class LearnActivity : Activity() {
    private lateinit var view: LearnView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base, Lang.RO))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = LearnView(this, intent.getStringExtra(EXTRA_CHILD), intent.getStringExtra(EXTRA_SKILL))
        setContentView(view)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_CHILD)?.let { view.forChild(it, intent.getStringExtra(EXTRA_SKILL)) }
    }

    override fun onResume() {
        super.onResume()
        current = this
        KeyBus.attach(this)
        AgentService.instance?.cluster?.keysHere()
        view.resume()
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = view.key(keyCode, event) || super.onKeyDown(keyCode, event)

    companion object {
        const val EXTRA_CHILD = "child"
        /** Straight into a round of this skill (an adult test profile only, from the parent page). */
        const val EXTRA_SKILL = "skill"

        @Volatile var current: LearnActivity? = null
            private set
    }
}

@SuppressLint("ViewConstructor")
class LearnView(private val act: Activity, private var asked: String?, private var askedSkill: String? = null) : View(act) {
    private val kit = WallKit()
    private val sfx = LearnSfx()
    private var svc: AgentService? = null
    private var body: LearnBody? = null
    private var failures = 0
    /** Between onResume and onPause: a frame drawn after onPause must not attach or begin again. */
    private var active = false

    private var child: Child? = null
    private var stage: Stage = Blank()
    private var stageAt = 0L
    private var lanes: Lanes? = null
    private var lanesFor: Stage? = null
    private var lastLane = -1

    // The session: active time counts while someone did something in the last minute.
    private var lastTouch = 0L
    /** A word problem's step was put to the child: the idle exit counts from here too (the worked example and the
     *  wall's own steps take a minute or more without a key, which left a child thinking under two minutes). */
    private var askedAt = 0L
    /** An exam question is being worked out, on paper too: the time counts as learning until then. */
    private var thinkUntil = 0L
    private var lastTick = 0L
    private var activeMs = 0L
    private var rounds = 0
    private var minutesBefore = 0

    /** The wall speaks for this child (the voice pack released, or the preview profile). */
    private var voiceOn = false

    init { setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true }

    /** While an answer is written, a keyboard's digits and Backspace are ours (as in Tastez); otherwise they stay the room's. */
    override fun onCheckIsTextEditor(): Boolean = (stage as? ExamRound)?.writing == true

    private val learn get() = svc?.learn

    fun resume() {
        active = true
        sfx.start()
        lastTouch = SystemClock.elapsedRealtime()
        attach()
    }

    fun pause() {
        active = false
        quiet()
        endSession()
        LessonRoom.end(svc)
        body?.stop()
        body = null
        sfx.stop()
        learn?.showing(null, "")
        svc = null
    }

    /** The service from the agent (after a crash restart this screen can come up first). */
    private fun attach(): AgentService? {
        svc?.let { return it }
        if (!active) return null
        val s = AgentService.instance ?: return null
        svc = s
        body = LearnBody(s).also { it.start() }
        begin()
        return s
    }

    /**
     * The first screen: the asked child's sky, else the only child's, else who is learning. An adult test profile
     * never shows among the children (a child picking it would get what is not released yet): it opens from the
     * parent page only.
     */
    private fun begin() {
        val l = learn ?: return
        val all = l.children()
        val kids = all.filter { !it.preview }
        val a = asked?.let { id -> all.firstOrNull { it.id == id } }
        val skill = askedSkill
        asked = null; askedSkill = null
        // Before anyone is chosen only a released voice speaks.
        english = LearnService.trainersLang(context) != Lang.RO
        voiceOn = l.releases().state(Pack.VOICE) == Release.RELEASED
        when {
            a != null -> choose(a, "web", skill)
            kids.isEmpty() -> go(Empty())
            kids.size == 1 -> choose(kids[0], "wall")
            else -> go(Who(kids))
        }
    }

    /** The children the wall asks about (never a test profile). */
    private fun children(): List<Child> = learn?.children()?.filter { !it.preview } ?: emptyList()

    fun forChild(id: String, skill: String? = null) {
        // A new intent comes while the screen is paused (onPause dropped the service): the next begin() takes it.
        // (Before 2026-12-11 it was lost, and "Open on the wall" on an open screen showed "Cine învață?".)
        if (svc == null) { asked = id; askedSkill = skill; return }
        val c = learn?.child(id) ?: return
        if (c.id != child?.id || skill != null) choose(c, "web", skill)
    }

    /** [c] learns now; [skill] (a test profile only) goes straight into a round of it. */
    private fun choose(c: Child, source: String, skill: String? = null) {
        if (child?.id != c.id) {
            endSession()
            child = c
            activeMs = 0; rounds = 0
            minutesBefore = learn?.lessonMinutesToday(c.id) ?: 0
            learn?.sessionStart(c.id, source)
        }
        english = (learn?.testLang?.takeIf { c.preview } ?: LearnService.trainersLang(context)) != Lang.RO
        voiceOn = learn?.releases()?.sees(c, Pack.VOICE) == true
        // Only the lesson's wall stays lit (owner 2026-12-09); the adult preview profile is a test and leaves the room be.
        svc?.let { if (c.preview) LessonRoom.end(it) else LessonRoom.begin(it) }
        val sky = Sky(c)
        go(sky)
        if (skill != null && c.preview) Skills.of(skill)?.let(sky::open)
    }

    private fun endSession() {
        val c = child ?: return
        learn?.sessionEnd(c.id, activeMs, rounds)
        child = null
    }

    private fun go(s: Stage) {
        quiet()
        stage.leave()
        stage = s
        stageAt = SystemClock.elapsedRealtime()
        lanes = null; lanesFor = null; lastLane = -1
        thinkUntil = 0
        learn?.showing(child?.id, s.name)
        // After the old screen's voice stopped: what the new one says first.
        s.enter(stageAt)
    }

    private fun touched(now: Long) { lastTouch = now }

    /** Today's lessons (not Tastez): the day ring and the daily limit. */
    private fun minutesToday() = minutesBefore + (activeMs / 60_000).toInt()

    // ---- The voice ---------------------------------------------------------------------------------

    /** [line] said now (what was being said stops). Silent unless the voice is on for this child. */
    private fun say(line: String, waitMs: Long = LearnVoice.WAIT_MS) { if (voiceOn) learn?.lessonVoice(english)?.say(line, waitMs) }

    /** [line] said after what is being said. */
    private fun sayNext(line: String, waitMs: Long = LearnVoice.WAIT_MS) { if (voiceOn) learn?.lessonVoice(english)?.then(line, waitMs) }

    private fun quiet() { learn?.run { lessonVoice(false).stop(); lessonVoice(true).stop() } }

    /** When the line being said ends (elapsed realtime); 0 or past = quiet. */
    private fun saying(): Long = if (voiceOn) learn?.lessonVoice(english)?.busyUntil ?: 0L else 0L

    /** A round's lines recorded ahead while it starts. */
    private fun prefetch(lines: Collection<String>) { if (voiceOn) learn?.lessonVoice(english)?.prefetch(lines.filter { it.isNotBlank() }) }

    /** This child's lessons are in English ([choose]). */
    private var english = false
    private val inEnglish by lazy { L10n.wrap(context, Lang.EN) }

    private fun str(res: Int, vararg args: Any): String = (if (english) inEnglish else context).getString(res, *args)

    private fun title(s: Skill): String = Bilingual.title(s, english)

    private fun figureOf(p: Problem, done: Int): List<Figure.Mark> = Figure.of(p, done).let { f ->
        if (!english) f else f.map { m -> if (m is Figure.Mark.Label) m.copy(text = LearnEnglish.say(m.text)) else m }
    }

    // ---- Drawing ----------------------------------------------------------------------------------

    override fun onDraw(c: Canvas) {
        if (!active) return
        try {
            frame(c)
            failures = 0
        } catch (e: Exception) {
            CrashLog.caught("learn screen", e)
            if (++failures >= 5) { act.finish(); return }
        }
        postInvalidateOnAnimation()
    }

    private fun frame(c: Canvas) {
        val now = SystemClock.elapsedRealtime()
        attach()
        if (child != null && (now - lastTouch < ACTIVE_GAP_MS || now < thinkUntil) && lastTick > 0) activeMs += now - lastTick
        lastTick = now
        kinect(now)
        c.save()
        c.scale(width / Design.W, height / Design.H)
        c.drawColor(Color.BLACK)
        stage.draw(c, now)
        kit.veil(c, 1 - WallKit.ease((now - stageAt) / Design.PAGE_MS.toFloat()))
        c.restore()
        // Nobody there and nothing done (or asked) for a while: back to the launcher (the session ends in onPause).
        if (now - maxOf(lastTouch, askedAt) > IDLE_EXIT_MS && body?.anyone != true) act.finish()
    }

    /** The Kinect: focus follows the lane under the child, the head touching the card commits; Drumul follows the child along the line. */
    private fun kinect(now: Long) {
        val b = body ?: return
        if (!b.update()) { lanes?.lost(); return }
        val st = stage
        if (b.anyone) touchedByMove(b, now)
        val touch = b.touched()
        if (st is Walk) {
            st.follow(b)
            if (touch > 0) st.reached(touch)
            return
        }
        val centres = st.centres
        if (centres.isEmpty()) return
        val ln = lanes?.takeIf { lanesFor === st } ?: Lanes(FloatArray(centres.size - 1) { (centres[it] + centres[it + 1]) / 2 / b.pxPerM })
            .also { lanes = it; lanesFor = st; it.arm(now) }
        ln.move(b.xm, b.crouching, b.frameMs)
        if (ln.focus != lastLane) {
            lastLane = ln.focus
            if (ln.focus >= 0) { st.focusTo(ln.focus, kinect = true); touched(now) }
        }
        st.dip = if (b.crouching) ln.focus else -1
        if (touch > 0) {
            val k = ln.reach(touch)
            if (k >= 0) { touched(now); st.commit(k, Input.KINECT, now) }
        }
    }

    /**
     * The child's head under the card they stand under (owner, 2026-11-03): a dot in their colour that
     * climbs with the head, and the card's lower edge as the target. Touching it answers. Shown only
     * while the Kinect follows someone and a touch would count.
     */
    private fun reachMeter(c: Canvas, cx: Float, top: Float, accent: Int, ready: Boolean) {
        val b = body ?: return
        if (!ready || !b.present || b.reach.base.isNaN()) { meterShown = 0f; meterFrac = 0f; return }
        meterShown = minOf(1f, meterShown + 0.12f)
        val a = WallKit.ease(meterShown)
        meterFrac += (b.reach.frac - meterFrac) * 0.6f
        kit.reach(c, cx, top, accent, a, meterFrac)
    }

    /** Under a card on the lanes: a touch would count now. */
    private fun lanesReady(): Boolean {
        val b = body ?: return false
        val ln = lanes ?: return false
        return ln.focus >= 0 && ln.ready(b.frameMs)
    }

    private fun cardMeter(c: Canvas, cardY: Float, accent: Int, ok: Boolean = true) {
        val k = lanes?.focus ?: -1
        val cs = stage.centres
        if (k !in cs.indices) { meterShown = 0f; return }
        reachMeter(c, cs[k], cardY + Design.CARD / 2 + REACH_GAP, accent, ok && lanesReady())
    }

    /**
     * A wrong answer's calm screen: everything else fades out under a veil, only the explanation stays
     * ([Explain.ms]), then the round fades back. 0 = none, 1 = only the explanation.
     */
    private class Calm {
        var from = 0L
        var to = 0L
        fun start(now: Long) { from = now; to = 0 }
        fun end(now: Long) { if (from > 0) { from = 0; to = now } }
        val on get() = from > 0
        fun level(now: Long): Float = when {
            from > 0 -> WallKit.ease((now - from) / Design.PAGE_MS.toFloat())
            to > 0 && now - to < Design.PAGE_MS -> 1 - WallKit.ease((now - to) / Design.PAGE_MS.toFloat())
            else -> 0f
        }
    }

    /**
     * Is it time for what was set for [at]? A calm explanation also waits for its sentence to end (never
     * cut mid-word), at most [MAX_WAIT_MS] past [at].
     */
    private fun due(at: Long, now: Long, waitVoice: Boolean): Boolean {
        if (at <= 0 || now < at) return false
        return !waitVoice || saying() <= now || now - at > MAX_WAIT_MS
    }

    private var meterShown = 0f
    private var meterFrac = 0f

    private var lastPx = Float.NaN
    private fun touchedByMove(b: LearnBody, now: Long) {
        if (!b.present) return
        if (lastPx.isNaN() || abs(b.px - lastPx) > 20f) { lastPx = b.px; touched(now) }
    }

    /** A new question is up: the Kinect waits for a fresh dwell before a jump answers. */
    private fun arm() { lanes?.arm(SystemClock.elapsedRealtime()) }

    // ---- Keys -------------------------------------------------------------------------------------

    fun key(code: Int, e: KeyEvent): Boolean {
        val now = SystemClock.elapsedRealtime()
        touched(now)
        val st = stage
        if (st is ExamRound && st.typed(code, e, now)) return true
        return when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { st.step(-1, e.repeatCount > 0); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { st.step(1, e.repeatCount > 0); true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (e.repeatCount == 0) st.ok(now)
                true
            }
            KeyEvent.KEYCODE_BACK -> st.back()
            else -> false
        }
    }

    // ---- Screens ----------------------------------------------------------------------------------

    private abstract inner class Stage {
        abstract val name: String
        /** Card centres (design px) the Kinect lanes split; empty = no lanes. */
        open val centres: FloatArray = FloatArray(0)
        /** The card the crouching child is about to jump for (-1 = none). */
        var dip = -1
        abstract fun draw(c: Canvas, now: Long)
        open fun step(dir: Int, fast: Boolean) {}
        open fun focusTo(k: Int, kinect: Boolean) {}
        open fun ok(now: Long) {}
        open fun commit(k: Int, input: Input, now: Long) {}
        /** Back: true = handled here. */
        open fun back(): Boolean = false
        /** The screen is up (the previous one's voice has stopped): its first words, its lines recorded ahead. */
        open fun enter(now: Long) {}
        open fun leave() {}
    }

    private inner class Blank : Stage() {
        override val name = ""
        override fun draw(c: Canvas, now: Long) {}
    }

    /** No child yet: a code that opens the parent page on a phone. The lessons start by themselves once there is a child. */
    private inner class Empty : Stage() {
        override val name = "empty"
        private val qr = io.github.bogdanr.polyorama.agent.launcher.QrArt()
        private var checkedAt = 0L
        private var ip: String? = null
        private var done = false
        private var under: String? = null
        override fun draw(c: Canvas, now: Long) {
            if (now - checkedAt > 1_000 && !done) {
                checkedAt = now
                ip = svc?.ipv4()
                // something else was started from a phone: this page is only a sign, it makes way
                val scene = svc?.cluster?.view()?.state?.let { if (it.overlay == io.github.bogdanr.polyorama.core.remote.Overlay.SCENE) it.scene else "" }
                if (scene != null) {
                    if (under != null && scene != under && scene.isNotEmpty()) { done = true; act.finish(); return }
                    under = scene
                }
                if (children().isNotEmpty()) { done = true; post { begin() } }
            }
            if (now - stageAt > 600_000) act.finish()
            val at = ip
            kit.title.color = Design.TEXT
            kit.msg.color = Design.TEXT
            if (at == null) {
                val w = Design.W - 2 * Design.SAFE
                kit.fitted(c, str(R.string.learn_empty), Design.W / 2, 300f, kit.title, Design.TITLE, w)
                kit.fitted(c, str(R.string.learn_empty_offline), Design.W / 2, 390f, kit.msg, Design.LABEL, w)
                return
            }
            val url = "http://$at:${AgentService.PORT}"
            val left = Design.SAFE + 24f
            qr.draw(c, "$url/#learn", left, (Design.H - 520f) / 2, 520f) // straight to the children's page
            val x = left + 520f + 56f
            val w = Design.W - Design.SAFE - x
            val align = kit.title.textAlign to kit.msg.textAlign
            kit.title.textAlign = android.graphics.Paint.Align.LEFT; kit.msg.textAlign = android.graphics.Paint.Align.LEFT
            kit.fitted(c, str(R.string.learn_empty), x, 190f, kit.title, Design.TITLE, w)
            var y = 280f
            for (l in kit.wrap(kit.msg, str(R.string.learn_empty_how), w)) { c.drawText(l, x, y, kit.msg); y += 48f }
            kit.msg.color = Design.wall(svc?.cluster?.prefs?.wall ?: 1)
            kit.fitted(c, url, x, y + 40f, kit.msg, Design.LABEL, w)
            kit.msg.color = Design.TEXT
            kit.title.textAlign = align.first; kit.msg.textAlign = align.second
        }
    }

    /** Animated focus of a row of cards (ease-out towards 1 for the focused one). */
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

    private fun lift(sinceMs: Long): Float = if (sinceMs in 0 until HOP_MS) 16f * sin(Math.PI * sinceMs / HOP_MS).toFloat() else 0f

    private fun centresOf(n: Int): FloatArray = when (n) {
        1 -> floatArrayOf(640f)
        2 -> floatArrayOf(460f, 820f)
        3 -> floatArrayOf(280f, 640f, 1000f)
        // Four to six cards, spread evenly inside the safe margin.
        else -> {
            val first = Design.SAFE + Design.CARD / 2 + 20f
            val step = (Design.W - 2 * first) / (n - 1)
            FloatArray(n) { first + it * step }
        }
    }

    /** "Cine învață acum?": one card per child, the likely one filling when the wall is not sure. */
    private inner class Who(val kids: List<Child>) : Stage() {
        override val name = "who"
        val shown = kids.take(4)
        override val centres = centresOf(shown.size)
        var focus = 0
        var ringFrom = 0L
        var ringMs = 0L
        var guessed = false
        var spoken = false
        var cm = Float.NaN
        val glow = Glow(shown.size)

        override fun draw(c: Canvas, now: Long) {
            val b = body
            if (!guessed && b != null && !b.statureCm.isNaN() && now - stageAt > 600) {
                guessed = true
                cm = b.statureCm
                val g = Recogniser.guess(cm.toDouble(), shown, System.currentTimeMillis())
                g.best?.let { id -> focus = shown.indexOfFirst { it.id == id }.coerceAtLeast(0) }
                if (g.kind == Recogniser.Kind.AUTO || g.kind == Recogniser.Kind.ASK) {
                    ringFrom = now
                    ringMs = if (g.kind == Recogniser.Kind.AUTO) 1500 else 6000
                }
            }
            if (!spoken && now - stageAt > 700) {
                spoken = true
                say(str(R.string.learn_who))
                sayNext(str(if (body?.present == true) R.string.learn_who_hint_body else R.string.learn_say_remote))
            }
            glow.step(now) { it == focus }
            kit.title.color = Design.TEXT
            c.drawText(str(R.string.learn_who), Design.W / 2, 110f, kit.title)
            for ((i, k) in shown.withIndex()) {
                // The whole name in the child's colour: two names can start alike (and do).
                kit.card(c, centres[i], CARD_Y, Design.accent(k.accent), glow.v[i], k.name, lift = if (dip == i) -6f else 0f, rest = Design.accent(k.accent))
            }
            val f = shown[focus]
            cardMeter(c, CARD_Y, Design.accent(shown[lanes?.focus?.takeIf { it in shown.indices } ?: focus].accent))
            if (ringFrom > 0) {
                val frac = (now - ringFrom).toFloat() / ringMs
                kit.ring(c, centres[focus], CARD_Y, Design.CARD / 2 + 22f, frac, Design.accent(f.accent))
                if (frac >= 1f) { ringFrom = 0; pick(f) ; return }
            }
            kit.label.color = Design.accent(f.accent)
            c.drawText(f.name, centres[focus], LABEL_Y, kit.label)
            hint(c, now, if (body?.present == true) R.string.learn_who_hint_body else R.string.learn_hint_remote)
        }

        override fun step(dir: Int, fast: Boolean) { focusTo((focus + dir).coerceIn(0, shown.size - 1), false) }

        override fun focusTo(k: Int, kinect: Boolean) {
            if (k == focus) return
            focus = k
            ringFrom = 0
            sfx.focus()
        }

        override fun ok(now: Long) = commit(focus, Input.REMOTE, now)

        override fun commit(k: Int, input: Input, now: Long) {
            focus = k
            sfx.jump()
            pick(shown[k])
        }

        private fun pick(k: Child) {
            // Only a child who stood there and chose (or let the wall choose) adds a height.
            if (!cm.isNaN()) learn?.confirmHeight(k.id, cm.roundToInt())
            choose(k, "wall")
        }

        override fun back(): Boolean { act.finish(); return true }
    }

    /** "Cerul meu": the greeting, the day ring, the child's stars, and "Continuăm" with one alternative. */
    private inner class Sky(val kid: Child) : Stage() {
        override val name = "sky"
        val accent = Design.accent(kid.accent)
        val sees = (learn?.sees(kid) ?: Composer.MATH_ONLY).let { s -> if (english) { p: Pack -> LearnEnglish.has(p) && s(p) } else s }
        // Every subject the child has, one card each, "Continuăm" first (2026-12-12: with five subjects, two cards left
        // the table out of reach once it had been played that day).
        val skills: List<Skill> = learn?.log?.read { Composer.suggest(it.kids[kid.id], kid.grade, it.dayOf(System.currentTimeMillis()), sees, n = MAX_CARDS) } ?: emptyList()
        val stars: List<Pair<Skill, String>> = learn?.log?.read { p ->
            val k = p.kids[kid.id]
            val now = System.currentTimeMillis()
            Skills.stars(kid.grade, sees).map { s ->
                val st = k?.skill(s.id)
                s to when {
                    st == null || st.firstTotal == 0 -> "new"
                    s.track == Track.EXAM -> if (st.mastered) "mastered" else "learning"
                    st.mastered && now - st.lastMs > LearnService.DUE_MS -> "due"
                    st.mastered -> "mastered"
                    else -> "learning"
                }
            }
        } ?: emptyList()
        val capped = minutesToday() >= kid.capMin
        override val centres = if (capped) FloatArray(0) else centresOf(skills.size).let { if (skills.size == 2) floatArrayOf(520f, 760f) else it }
        var focus = 0
        var ringFrom = stageAtNow() + 1500
        val glow = Glow(skills.size)
        /** The card whose name was said last (the voice names the card the child rests on). */
        var spokenFocus = -1
        var focusAt = 0L

        override fun draw(c: Canvas, now: Long) {
            glow.step(now) { it == focus }
            // "Bună, Ana!" with the name in the child's colour.
            val hello = str(R.string.learn_hello, "\u0000")
            val before = hello.substringBefore('\u0000')
            val after = hello.substringAfter('\u0000')
            var x = Design.SAFE
            kit.titleLeft.color = Design.TEXT
            c.drawText(before, x, 88f, kit.titleLeft); x += kit.titleLeft.measureText(before)
            kit.titleLeft.color = accent
            c.drawText(kid.name, x, 88f, kit.titleLeft); x += kit.titleLeft.measureText(kid.name)
            kit.titleLeft.color = Design.TEXT
            c.drawText(after, x, 88f, kit.titleLeft)
            // The day ring: today's minutes against the child's daily minutes.
            kit.ring(c, Design.W - Design.SAFE - 26f, 70f, 26f, minutesToday().toFloat() / kid.dailyMin, accent)
            // The stars of the path, joined like a constellation.
            val n = stars.size
            val tw = (0.5f + 0.5f * sin(now / 420.0)).toFloat()
            kit.line.strokeWidth = 3f
            kit.line.color = Design.FAINT
            for (i in 1 until n) c.drawLine(starX(i - 1, n), starY(i - 1), starX(i, n), starY(i), kit.line)
            for ((i, s) in stars.withIndex()) kit.skyStar(c, starX(i, n), starY(i), s.second, accent, if (i % 2 == 0) tw else 1 - tw)
            if (capped) {
                if (spokenFocus < 0 && now - stageAt > 500) { spokenFocus = 0; say(str(R.string.learn_done_today)); sayNext(str(R.string.learn_see_you)) }
                kit.title.color = Design.TEXT
                c.drawText(str(R.string.learn_done_today), Design.W / 2, CARD_Y + 20f, kit.title)
                kit.msg.color = Design.DIM
                c.drawText(str(R.string.learn_see_you), Design.W / 2, LABEL_Y, kit.msg)
                if (now - stageAt > 10_000) act.finish()
                return
            }
            for ((i, s) in skills.withIndex()) {
                kit.card(c, centres[i], CARD_Y, accent, glow.v[i], "", lift = if (dip == i) -6f else 0f)
                icon(c, s.track, centres[i], CARD_Y, glow.v[i])
            }
            if (skills.isEmpty()) return
            val f = skills[focus]
            // The voice names the card the child rests on (a 7-year-old reads its name slowly).
            if (focus != spokenFocus && now - stageAt > 500 && now - focusAt > 350) {
                spokenFocus = focus
                say(if (focus == 0) "${str(R.string.learn_continue)}: ${title(f)}" else title(f))
            }
            cardMeter(c, CARD_Y, accent)
            if (focus == 0 && ringFrom > 0 && now >= ringFrom) {
                val frac = (now - ringFrom).toFloat() / COUNTDOWN_MS
                kit.ring(c, centres[0], CARD_Y, Design.CARD / 2 + 22f, frac, accent)
                if (frac >= 1f) { ringFrom = 0; start(f); return }
            }
            kit.label.color = Design.TEXT
            // Under the focused card, kept inside the safe margin (an end card's long title would run off the wall).
            val label = if (focus == 0) str(R.string.learn_continue) else title(f)
            val lx = centres[focus].coerceIn(Design.SAFE + kit.label.measureText(label) / 2, Design.W - Design.SAFE - kit.label.measureText(label) / 2)
            c.drawText(label, lx, LABEL_Y, kit.label)
            if (focus == 0) {
                kit.hint.color = Design.DIM
                val hx = centres[focus].coerceIn(Design.SAFE + kit.hint.measureText(title(f)) / 2, Design.W - Design.SAFE - kit.hint.measureText(title(f)) / 2)
                c.drawText(title(f), hx, LABEL_Y + 44f, kit.hint)
            }
            if (minutesToday() >= kid.dailyMin) {
                kit.hint.color = accent
                c.drawText(str(R.string.learn_done_today), Design.W - Design.SAFE - 26f, 130f, kit.hint)
            }
        }

        private fun starX(i: Int, n: Int) = if (n <= 1) Design.W / 2 else 220f + (Design.W - 440f) * i / (n - 1)
        private fun starY(i: Int) = if (i % 2 == 0) 134f else 158f

        override fun step(dir: Int, fast: Boolean) { focusTo((focus + dir).coerceIn(0, (skills.size - 1).coerceAtLeast(0)), false) }

        override fun focusTo(k: Int, kinect: Boolean) {
            if (k == focus || k !in skills.indices) return
            focus = k
            focusAt = SystemClock.elapsedRealtime()
            ringFrom = 0
            sfx.focus()
        }

        override fun ok(now: Long) { if (skills.isNotEmpty() && !capped) commit(focus, Input.REMOTE, now) }

        override fun commit(k: Int, input: Input, now: Long) {
            if (k !in skills.indices || capped) return
            sfx.jump()
            start(skills[k])
        }

        /** A round of [s] at once, whatever the sky offers (an adult test profile trying it). */
        fun open(s: Skill) = start(s)

        private fun start(s: Skill) {
            val l = learn ?: return
            val firstTime = l.log.read { p -> p.kids[kid.id]?.skills?.values?.none { st -> Skills.of(st.id)?.format == s.format && st.firstTotal > 0 } ?: true }
            val items = l.log.read { p -> Composer.round(s, p.kids[kid.id], kid.grade, p, Rng(System.nanoTime()), System.currentTimeMillis()) }
                .filter(::drawable).let { l -> if (english) l.map(LearnEnglish::of) else l }
            if (items.isEmpty()) return
            go(when (s.track) {
                Track.EXAM -> ExamRound(kid, s, items, s == ExamMath && l.log.read { p -> ExamComposer.probing(p.kids[kid.id]) })
                Track.LINE -> Walk(kid, s, items)
                Track.BUILD -> Build(kid, s, items)
                Track.PROBLEMS, Track.METHODS -> Desk(kid, s, items, l.log.read { p -> Fading.plan(s, p.kids[kid.id]?.skill(s.id)) })
                else -> Pick(kid, s, items, firstTime)
            })
        }

        override fun back(): Boolean {
            val many = children().size > 1
            if (many && !kid.preview) { endSession(); go(Who(children())) } else act.finish()
            return true
        }
    }

    /** Every picture of [it] can be drawn by this wall's emoji font (an old firmware font lacks some). */
    private fun drawable(it: Item): Boolean = (it.faces.values + it.picture).all { p -> p.isEmpty() || kit.canDraw(p) }

    private fun stageAtNow() = SystemClock.elapsedRealtime()

    /**
     * A small line icon for a track on a card: three cards (Alege), a line with its marker (Drumul), the
     * letters "abc" (Citesc), two syllables joining (Silabe magnet), a bar model (word problems).
     */
    private fun icon(c: Canvas, t: Track, cx: Float, cy: Float, p: Float) {
        kit.line.strokeWidth = Design.STROKE
        kit.line.color = Design.mix(Design.DIM, CardLook.ON_LIT, p)
        val s = 0.85f + 0.15f * p
        when (t) {
            Track.LINE -> {
                c.drawLine(cx - 52f * s, cy + 14f * s, cx + 52f * s, cy + 14f * s, kit.line)
                c.drawLine(cx - 52f * s, cy + 2f * s, cx - 52f * s, cy + 26f * s, kit.line)
                c.drawLine(cx + 52f * s, cy + 2f * s, cx + 52f * s, cy + 26f * s, kit.line)
                c.drawCircle(cx + 14f * s, cy - 18f * s, 9f * s, kit.line)
                c.drawLine(cx + 14f * s, cy - 8f * s, cx + 14f * s, cy + 8f * s, kit.line)
            }
            Track.READ -> {
                kit.reading.color = kit.line.color
                kit.reading.textSize = 58f * s
                c.drawText("abc", cx, cy + 20f * s, kit.reading)
                kit.reading.textSize = WallKit.WORD
            }
            Track.BUILD -> {
                // Two syllables: one in place, the next coming in.
                val r = RectF()
                r.set(cx - 50f * s, cy - 20f * s, cx - 4f * s, cy + 20f * s); c.drawRoundRect(r, 8f * s, 8f * s, kit.line)
                r.set(cx + 10f * s, cy - 30f * s, cx + 56f * s, cy + 10f * s); c.drawRoundRect(r, 8f * s, 8f * s, kit.line)
            }
            Track.PROBLEMS -> {
                // Two bars, the second longer, and the brace of their sum.
                c.drawLine(cx - 52f * s, cy - 16f * s, cx + 4f * s, cy - 16f * s, kit.line)
                c.drawLine(cx - 52f * s, cy + 16f * s, cx + 36f * s, cy + 16f * s, kit.line)
                c.drawLine(cx + 52f * s, cy - 24f * s, cx + 52f * s, cy + 24f * s, kit.line)
            }
            Track.EXAM -> kit.run {
                line.strokeWidth = Design.STROKE
                c.drawLine(cx - 46f * s, cy + 2f * s, cx - 34f * s, cy - 4f * s, line)
                c.drawLine(cx - 34f * s, cy - 4f * s, cx - 20f * s, cy + 28f * s, line)
                c.drawLine(cx - 20f * s, cy + 28f * s, cx - 2f * s, cy - 30f * s, line)
                c.drawLine(cx - 2f * s, cy - 30f * s, cx + 48f * s, cy - 30f * s, line)
                reading.color = line.color
                reading.textSize = 50f * s
                c.drawText("x", cx + 22f * s, cy + 24f * s, reading)
                reading.textSize = WallKit.WORD
            }
            Track.TABLE -> {
                kit.reading.color = kit.line.color
                kit.reading.textSize = 64f * s
                c.drawText("×", cx, cy + 22f * s, kit.reading)
                kit.reading.textSize = WallKit.WORD
            }
            Track.METHODS -> {
                kit.reading.color = kit.line.color
                kit.reading.textSize = 64f * s
                c.drawText("?", cx, cy + 22f * s, kit.reading)
                kit.reading.textSize = WallKit.WORD
            }
            Track.FACTS -> for (k in -1..1) {
                val x = cx + k * 34f * s
                c.drawRoundRect(x - 13f * s, cy - 18f * s, x + 13f * s, cy + 18f * s, 7f * s, 7f * s, kit.line)
            }
        }
    }

    /** One hint line at the bottom of the top band, only after a few seconds without a move (§1.1 rule 2). */
    private fun hint(c: Canvas, now: Long, res: Int, y: Float = HINT_Y) {
        if (now - maxOf(lastTouch, stageAt) < HINT_AFTER_MS) return
        kit.hint.color = Design.DIM
        c.drawText(str(res), Design.W / 2, y, kit.hint)
    }

    private fun dotX(k: Int) = 50f + k * WallKit.DOT_PITCH + WallKit.DOT_R

    /** The round's header: the child's name and the dots. */
    private fun header(c: Canvas, kid: Child, round: Round, current: Int, flying: Int) {
        kit.name.color = Design.accent(kid.accent)
        c.drawText(kid.name, Design.SAFE, 72f, kit.name)
        kit.dots(c, dotX(0), 99f, round.size, round::mark, current, Design.accent(kid.accent), flying)
    }

    private fun log(kid: Child, skill: Skill, item: Item, given: String, ok: Boolean, askedAt: Long, attempt: Attempt, input: Input) {
        // A review item counts for its own skill, not the round's.
        val own = Skills.of(item.skill) ?: skill
        val logged = if (english && item.exam == null) given.split('|').joinToString("|", transform = LearnEnglish::given) else given
        learn?.answer(Answer(System.currentTimeMillis(), kid.id, own.id, item.key, logged, ok,
            SystemClock.elapsedRealtime() - askedAt, own.deadlineMs, attempt, input))
    }

    /** What the voice says after a wrong answer: the word (reading), the fact itself (a table fact met before), else "Uite cum: …". */
    private fun howSaid(item: Item): String = when {
        item.faces.isNotEmpty() -> item.solved
        item.steps.isNotEmpty() -> item.answer
        Tables.recited(item) -> item.how
        else -> str(R.string.learn_how, item.how)
    }

    /** The way shown under the worked fact: none for a table fact met before (its fact is the way). */
    private fun howShown(item: Item): String = if (Tables.recited(item)) "" else str(R.string.learn_how, item.how)

    /** Alege: a question, its cards (five in maths); walk under one and jump, or ← → OK. Citesc: the word, three pictures. */
    private inner class Pick(val kid: Child, val skill: Skill, val items: List<Item>, firstTime: Boolean) : Stage() {
        override val name = "round"
        /** The cards of this round's items (one skill: all alike). */
        val n = (items.firstOrNull()?.choices?.size ?: 3).coerceIn(3, MAX_PICK)
        override val centres = centresOf(n)
        val mid = n / 2
        val accent = Design.accent(kid.accent)
        val round = Round(items.size, redo = true)
        var phase = if (firstTime) Phase.DEMO else Phase.ASK
        var focus = -1
        var picked = -1
        var pickedAt = 0L
        var askedAt = SystemClock.elapsedRealtime()
        var firstMove = 0L
        var nextAt = 0L
        var msg = ""
        var msgStrong = false
        var cometFrom = -1
        var cometAt = 0L
        var flying = -1
        var shownAt = askedAt
        val glow = Glow(n)
        val masteredBefore = learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false
        val calm = Calm()
        var exSolved = ""
        var exHow = ""
        var demoSaid = 0
        /** New facts already shown this round ([Item.intro]): their first answer is not counted. */
        val taught = HashSet<Int>()
        /** Citesc: words to read, pictures to pick. */
        val reading = skill.track == Track.READ
        /** Tabla înmulțirii: when the voice says the answer of the question now asked (ms after it; 0 = never), for which question. */
        var promptDelay = 0L
        /** The same while the Kinect follows the child (the walk to the card included). */
        var promptDelayKinect = 0L
        var promptFor = -1
        /** The voice said the answer of the question now asked: the answer after it is [Attempt.PROMPTED]. */
        var prompted = false

        /** The question now asked: (position, stage) as one number. */
        private fun question() = round.pos * 2 + if (round.stage == Round.Stage.AGAIN) 1 else 0

        /** Constant time delay (Tabla înmulțirii): the voice says the answer when the child has not, in time. */
        private fun prompt(now: Long, item: Item) {
            if (phase != Phase.ASK || round.stage != Round.Stage.FIRST) return
            val q = question()
            if (promptFor != q) {
                promptFor = q; prompted = false
                learn?.log?.read {
                    promptDelay = Tables.promptMs(it.kids[kid.id], item.key, kid.grade, Input.REMOTE) ?: 0L
                    promptDelayKinect = Tables.promptMs(it.kids[kid.id], item.key, kid.grade, Input.KINECT) ?: 0L
                } ?: run { promptDelay = 0L; promptDelayKinect = 0L }
            }
            // The Kinect child walks to the card and jumps: its own wait (asked each frame: they may step in).
            val delay = if (body?.present == true) promptDelayKinect else promptDelay
            if (prompted || delay <= 0 || now - askedAt < delay) return
            prompted = true
            shownAt = now
            say(item.answer)
        }

        val firstTime = firstTime

        override fun enter(now: Long) {
            prefetch(items.map(::howSaid) + items.filter { it.intro }.map(::teachSaid) +
                listOf(str(R.string.learn_your_turn), str(R.string.learn_exact), str(R.string.learn_know_now)))
            if (reading && !firstTime) say(str(R.string.learn_hint_read))
            if (phase == Phase.ASK) teach(now)
        }

        private fun teachSaid(it: Item) = "${it.solved}. ${str(R.string.learn_how, it.how)}"

        /**
         * A new fact (Tabla înmulțirii): shown with its way before it is asked, the first time in the round
         * (incremental rehearsal: see it, then retrieve it). Its answer right after is not counted.
         */
        private fun teach(now: Long) {
            val idx = round.step.item
            val it = items[idx]
            if (!it.intro || round.stage != Round.Stage.FIRST || !taught.add(idx)) return
            phase = Phase.TEACH
            exSolved = it.solved
            exHow = howShown(it)
            calm.start(now)
            say(teachSaid(it))
            nextAt = now + Explain.ms(skill.format, it) + TEACH_MORE_MS
        }

        override fun draw(c: Canvas, now: Long) {
            if (due(nextAt, now, calm.on)) { nextAt = 0; next(now) }
            val item = items[round.step.item]
            prompt(now, item)
            val shown = item.shown(round.shift)
            val lit: (Int) -> Boolean = when (phase) {
                Phase.DEMO -> { k -> k == demoFocus(now) }
                Phase.TRY, Phase.ASK -> { k -> k == focus }
                Phase.RIGHT -> { k -> k == picked }
                Phase.WRONG -> { k -> item.right(shown[k]) }
                Phase.TEACH -> { _ -> false }
            }
            glow.step(now, lit)
            val cur = if (phase == Phase.ASK || round.mark(round.step.item) != Round.Mark.MISS) round.step.item else -1
            header(c, kid, round, if (phase == Phase.DEMO || phase == Phase.TRY) -1 else cur, flying)
            // The question, or "Unde e steaua?" while learning the move.
            val qa = WallKit.ease((now - shownAt) / 180f)
            when {
                phase == Phase.DEMO || phase == Phase.TRY -> {
                    kit.title.color = Design.withAlpha(Design.TEXT, qa)
                    c.drawText(str(R.string.learn_where_star), Design.W / 2, 110f, kit.title)
                }
                // Citesc: the word in its syllables (the cue fades once the skill is mastered).
                // A sentence: smaller, and clear of the name and dots at the top left.
                item.skill == ReadSkill.SENTENCES.id ->
                    kit.word(c, item.parts, Design.W / 2, WORD_Y, accent, cue = false, size = SENTENCE, alpha = qa, maxW = Design.W - 2 * (Design.SAFE + 210f))
                item.parts.isNotEmpty() -> kit.word(c, item.parts, Design.W / 2, WORD_Y, accent, cue = !masteredBefore, alpha = qa)
                else -> {
                    kit.question.color = Design.withAlpha(Design.TEXT, qa)
                    // After the voice said it: the fact whole, so the child finds its card.
                    kit.fitted(c, if (phase == Phase.ASK && !(prompted && promptFor == question())) item.prompt else item.solved, Design.W / 2, 126f, kit.question, WallKit.QUESTION, 800f)
                }
            }
            for (k in 0 until minOf(n, shown.size)) {
                val text = if (phase == Phase.DEMO || phase == Phase.TRY) "" else item.face(shown[k])
                val dim = phase == Phase.WRONG && k == picked
                kit.card(c, centres[k], PICK_CARD_Y, accent, glow.v[k], text, lift = lift(now - pickedAt).takeIf { k == picked } ?: (if (dip == k) -6f else 0f), dim = dim)
                if ((phase == Phase.DEMO || phase == Phase.TRY) && k == STAR) kit.starShape(c, centres[k], PICK_CARD_Y, 40f, Design.mix(Design.TEXT, CardLook.ON_LIT, glow.v[k]))
            }
            cardMeter(c, PICK_CARD_Y, accent, phase == Phase.ASK || phase == Phase.TRY)
            // The comet: a point flying from the card to its dot.
            if (cometFrom >= 0) {
                val t = (now - cometAt).toFloat() / Design.COMET_MS
                if (t >= 1f) { cometFrom = -1; flying = -1 } else {
                    val e = WallKit.ease(t)
                    kit.fill.color = accent
                    c.drawCircle(centres[cometFrom] + (dotX(round.step.item) - centres[cometFrom]) * e, PICK_CARD_Y + (99f - PICK_CARD_Y) * e, 8f, kit.fill)
                }
            }
            if (phase == Phase.DEMO) demo(c, now)
            if (msg.isNotEmpty()) {
                kit.msg.color = if (msgStrong) Design.TEXT else Design.DIM
                kit.fitted(c, msg, Design.W / 2, PICK_MSG_Y, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
            } else if (phase == Phase.ASK) {
                hint(c, now, if (body?.present == true) (if (reading) R.string.learn_hint_read else R.string.learn_hint_pick) else R.string.learn_hint_remote)
            }
            // A wrong answer: only the worked way, alone on the wall.
            val k = calm.level(now)
            if (k > 0f) {
                kit.veil(c, k)
                if (item.faces.isNotEmpty()) {
                    // Citesc: the picture and its word, in syllables, while the voice reads it.
                    kit.picture.textSize = 150f
                    kit.picture.alpha = (255 * k).toInt()
                    c.drawText(item.picture, Design.W / 2, 290f, kit.picture)
                    kit.picture.alpha = 255
                    // A sentence: whole, with its missing word in (a word: in its syllables).
                    kit.word(c, if (item.skill == ReadSkill.SENTENCES.id) listOf(item.solved) else item.parts, Design.W / 2, 450f, accent, cue = true, alpha = k)
                } else {
                    kit.question.color = Design.withAlpha(Design.TEXT, k)
                    kit.fitted(c, exSolved, Design.W / 2, EXPLAIN_Y, kit.question, WallKit.QUESTION, Design.W - 2 * Design.SAFE)
                    kit.msg.color = Design.withAlpha(Design.TEXT, k)
                    kit.fitted(c, exHow, Design.W / 2, EXPLAIN_Y + 110f, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
                }
            }
        }

        /** The ghost walks to the star card and jumps; then it is the child's turn. */
        private fun demo(c: Canvas, now: Long) {
            val t = now - stageAt
            val gx = if (t < 1400) centres[1] else centres[1] + (centres[2] - centres[1]) * WallKit.ease((t - 1400) / 900f)
            val up = if (t in 3000..3180) 34f * sin(Math.PI * (t - 3000) / 180).toFloat() else 0f
            val a = when {
                t < 400 -> 0f
                t < 4000 -> 1f
                else -> (1 - (t - 4000) / 380f).coerceAtLeast(0f)
            }
            kit.ghost(c, gx, 590f, up, a)
            if (t in 400..4500) { kit.msg.color = Design.DIM; c.drawText(str(R.string.learn_hint_pick), Design.W / 2, PICK_MSG_Y, kit.msg) }
            if (t >= 400 && demoSaid == 0) { demoSaid = 1; say(str(if (body?.present == true) R.string.learn_hint_pick else R.string.learn_say_remote)) }
            if (t > 4500) {
                phase = Phase.TRY; focus = -1; msg = str(R.string.learn_find_star); msgStrong = false; arm()
                say(msg)
            }
        }

        private fun demoFocus(now: Long) = if (now - stageAt in 2350..4000) STAR_DEMO else -1

        override fun step(dir: Int, fast: Boolean) {
            if (phase != Phase.ASK && phase != Phase.TRY) return
            focusTo(if (focus < 0) mid else (focus + dir).coerceIn(0, n - 1), false)
        }

        override fun focusTo(k: Int, kinect: Boolean) {
            if (phase != Phase.ASK && phase != Phase.TRY) return
            if (k == focus) return
            focus = k
            if (firstMove == 0L) firstMove = SystemClock.elapsedRealtime()
            sfx.focus()
        }

        override fun ok(now: Long) {
            if (phase != Phase.ASK && phase != Phase.TRY) return
            // With nothing focused, OK only lights the middle card: a second OK answers.
            if (focus < 0) focusTo(mid, false) else commit(focus, Input.REMOTE, now)
        }

        override fun commit(k: Int, input: Input, now: Long) {
            when (phase) {
                Phase.TRY -> {
                    if (k == STAR) {
                        picked = k; pickedAt = now; sfx.right()
                        phase = Phase.RIGHT
                        nextAt = now + 800
                        if (reading) say(str(R.string.learn_hint_read))
                    } else {
                        focus = STAR // nudge: light the star card
                        sfx.focus()
                    }
                }
                Phase.ASK -> answer(k, input, now)
                else -> {}
            }
        }

        private fun answer(k: Int, input: Input, now: Long) {
            val item = items[round.step.item]
            val given = item.shown(round.shift)[k]
            val ok = item.right(given)
            if (round.pos == 0 && round.stage == Round.Stage.FIRST && firstMove > 0) learn?.signal(kid.id, "first_move", firstMove - askedAt)
            // Right after being shown a new fact: logged, not counted. After the voice said it: prompted.
            val after = prompted && promptFor == question() && round.stage == Round.Stage.FIRST
            val attempt = when {
                round.step.item in taught && round.stage == Round.Stage.FIRST -> Attempt.AGAIN
                after -> Attempt.PROMPTED
                else -> round.attempt
            }
            log(kid, skill, item, given, ok, askedAt, attempt, input)
            picked = k; pickedAt = now; shownAt = now
            when (round.answer(ok, prompted = after)) {
                // Found after the voice: the card lifts, no point; it comes back a few questions later.
                Round.Outcome.PROMPTED -> { msg = ""; sfx.focus(); nextAt = now + 1100 }
                Round.Outcome.POINT -> {
                    msg = ""; cometFrom = k; cometAt = now; flying = round.step.item; sfx.right(); nextAt = now + 1100
                    // Citesc: the word (or the whole sentence) read aloud after it was read right (the child hears what they read).
                    if (reading) say(item.solved)
                }
                Round.Outcome.RIGHT_AGAIN -> { msg = str(R.string.learn_exact); msgStrong = true; sfx.right(); nextAt = now + 1600; say(msg) }
                Round.Outcome.LEARNED -> { msg = str(R.string.learn_know_now); msgStrong = true; sfx.right(); nextAt = now + 1600; say(msg) }
                Round.Outcome.MODEL, Round.Outcome.SHOWN -> {
                    msg = ""
                    exSolved = item.solved
                    exHow = howShown(item)
                    calm.start(now)
                    sfx.look()
                    say(howSaid(item))
                    nextAt = now + Explain.ms(skill.format, item)
                }
            }
            phase = if (ok) Phase.RIGHT else Phase.WRONG
        }

        private fun next(now: Long) {
            if (phase == Phase.TEACH) {
                // The fact was shown: now it is asked.
                calm.end(now)
                phase = Phase.ASK; picked = -1; focus = -1; askedAt = now; shownAt = now; firstMove = 0; arm()
                return
            }
            if (round.shown == null) {
                // The end of the try: the real questions begin.
                phase = Phase.ASK; picked = -1; msg = ""; focus = -1; askedAt = now; shownAt = now; firstMove = 0; arm()
                teach(now)
                return
            }
            calm.end(now)
            val again = round.advance()
            if (!again) { finishRound(); return }
            phase = Phase.ASK; picked = -1; focus = -1; askedAt = now; shownAt = now; firstMove = 0
            msg = if (round.stage == Round.Stage.AGAIN) str(R.string.learn_your_turn) else ""
            if (msg.isNotEmpty()) say(msg)
            msgStrong = false
            arm()
            teach(now)
        }

        private fun finishRound() {
            rounds++
            learn?.roundEnd(kid.id, skill.id, round.points, round.steps, true)
            sfx.end()
            go(End(kid, skill, round, items, masteredBefore))
        }

        override fun back(): Boolean {
            learn?.roundEnd(kid.id, skill.id, round.points, round.pos, false)
            go(Sky(kid))
            return true
        }
    }

    private enum class Phase { DEMO, TRY, ASK, RIGHT, WRONG, TEACH }

    /** Drumul: a number at the top, the line below; walk to where it belongs and jump, or ← → OK. */
    private inner class Walk(val kid: Child, val skill: Skill, val items: List<Item>) : Stage() {
        override val name = "round"
        val accent = Design.accent(kid.accent)
        val round = Round(items.size, redo = false)
        val spec get() = items[round.step.item].line!!
        var value = (spec.lo + spec.hi) / 2
        var shownValue = value.toFloat()
        var guess = -1
        /** The remote moved the marker this question (an OK straight away would answer the middle). */
        var moved = false
        var verdict = ""
        var how = ""
        var nextAt = 0L
        var askedAt = SystemClock.elapsedRealtime()
        var shownAt = askedAt
        val prints = ArrayList<Int>()
        var line: Line? = null
        var lineFor = -1
        val calm = Calm()
        val masteredBefore = learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false
        /** How much of the line this child sees (counted from their jumps, read again at each question). */
        var support = readSupport()
        /** A miss: when the jumps of "Uite cum" started (0 = none). */
        var wayAt = 0L

        private fun readSupport() = learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.support } ?: LineSpec.Support.NUMBERED

        override fun enter(now: Long) { prefetch(items.map { it.how }) }

        fun xOf(v: Number) = LINE_X0 + (LINE_X1 - LINE_X0) * (v.toFloat() - spec.lo) / (spec.hi - spec.lo)

        private fun label(v: Int) = if (v >= 10_000) String.format(java.util.Locale.US, "%,d", v).replace(',', '\u2009') else "$v"

        /** The marks of [sup] (all of them during a miss's way): every tick, numbered or only the middle. */
        private fun marks(c: Canvas, sup: LineSpec.Support, alpha: Float) {
            if (sup == LineSpec.Support.BARE || alpha <= 0f) return
            val l = spec
            val mid = (l.lo + l.hi) / 2
            kit.line.strokeWidth = Design.STROKE
            kit.small.color = Design.withAlpha(Design.DIM, alpha)
            kit.line.color = Design.withAlpha(Design.DIM, alpha)
            var v = l.lo + l.tick
            while (v < l.hi) {
                val shown = sup != LineSpec.Support.MIDDLE || v == mid
                if (shown) {
                    val x = xOf(v)
                    val h = if (v == mid) 16f else 11f
                    c.drawLine(x, LINE_Y - h, x, LINE_Y + h, kit.line)
                    if (sup == LineSpec.Support.NUMBERED || v == mid) c.drawText(label(v), x, LINE_Y + 62f, kit.small)
                }
                v += l.tick
            }
        }

        /** After a miss: jumps from the start by place value (8 of 10, then 4 of 1 for 84), the count over the dot. */
        private fun way(c: Canvas, now: Long) {
            if (wayAt == 0L) return
            val l = spec
            val a = (l.target - l.lo) / l.jump
            val b = (l.target - l.lo - a * l.jump) / l.small
            val t = now - wayAt - WAY_DELAY_MS
            if (t < 0) return
            // Landings so far, each with its arc; the one in flight eases along its arc.
            val hops = ArrayList<Pair<Int, Int>>()
            var v = l.lo
            repeat(a) { hops += v to v + l.jump; v += l.jump }
            repeat(b) { hops += v to v + l.small; v += l.small }
            var elapsed = t
            kit.line.strokeWidth = Design.STROKE
            kit.line.color = accent
            var dotX = xOf(l.lo)
            var dotY = LINE_Y
            var count = l.lo
            for ((i, h) in hops.withIndex()) {
                val dur = if (i < a) WAY_JUMP_MS else WAY_STEP_MS
                val f = (elapsed.toFloat() / dur).coerceIn(0f, 1f)
                val x0 = xOf(h.first)
                val x1 = xOf(h.second)
                // A small step is a low hop (no taller than it is wide: a tall one reads as a spring).
                val rise = if (i < a) 46f else minOf(22f, abs(x1 - x0) * 0.8f)
                // The arc as short segments up to f.
                val n = 12
                var px = x0
                var py = LINE_Y
                for (k in 1..(n * f).toInt().coerceAtLeast(0)) {
                    val u = k / n.toFloat()
                    val x = x0 + (x1 - x0) * u
                    val y = LINE_Y - rise * 4 * u * (1 - u)
                    c.drawLine(px, py, x, y, kit.line)
                    px = x; py = y
                }
                dotX = x0 + (x1 - x0) * f
                dotY = LINE_Y - rise * 4 * f * (1 - f)
                if (f >= 1f) count = h.second
                elapsed -= dur
                if (elapsed < 0) break
            }
            kit.fill.color = accent
            c.drawCircle(dotX, dotY, 9f, kit.fill)
            kit.small.color = Design.TEXT
            c.drawText(label(count), dotX, LINE_Y - 84f, kit.small)
        }

        /** How long the jumps of [l] take on the wall. */
        private fun wayMs(l: LineSpec): Long {
            val a = (l.target - l.lo) / l.jump
            val b = (l.target - l.lo - a * l.jump) / l.small
            return WAY_DELAY_MS + a * WAY_JUMP_MS + b * WAY_STEP_MS + WAY_HOLD_MS
        }

        /** The Kinect: the marker follows the child along the line. */
        fun follow(b: LearnBody) {
            if (guess >= 0) return
            val l = line?.takeIf { lineFor == round.pos * 2 + round.stage.ordinal }
                ?: Line(LINE_X0 / b.pxPerM, LINE_X1 / b.pxPerM, spec.lo, spec.hi, spec.step).also {
                    line = it; lineFor = round.pos * 2 + round.stage.ordinal; it.arm(SystemClock.elapsedRealtime())
                }
            l.move(b.xm, b.frameMs)
            l.value?.let { if (it != value) { value = it } }
        }

        fun reached(tMs: Long) {
            if (guess >= 0) return
            val v = line?.reach(tMs) ?: return
            value = v
            commitValue(Input.KINECT, SystemClock.elapsedRealtime())
        }

        override fun draw(c: Canvas, now: Long) {
            if (due(nextAt, now, calm.on)) { nextAt = 0; next(now) }
            val item = items[round.step.item]
            val cur = if (guess < 0 || round.mark(round.step.item) != Round.Mark.MISS) round.step.item else -1
            header(c, kid, round, cur, -1)
            kit.question.color = Design.withAlpha(Design.TEXT, WallKit.ease((now - shownAt) / 180f))
            kit.fitted(c, item.prompt, Design.W / 2, 126f, kit.question, WallKit.QUESTION, 800f)
            // Earlier jumps: faint footprints.
            kit.fill.color = Design.withAlpha(accent, 0.35f)
            for (v in prints) c.drawCircle(xOf(v), LINE_Y, 6f, kit.fill)
            // A wrong answer: the rest fades, the line with the jump, the truth and the way stay.
            kit.veil(c, calm.level(now))
            // The line, its ends and their numbers.
            kit.line.strokeWidth = Design.STROKE
            kit.line.color = Design.FAINT
            c.drawLine(LINE_X0, LINE_Y, LINE_X1, LINE_Y, kit.line)
            kit.line.color = Design.DIM
            c.drawLine(LINE_X0, LINE_Y - 16f, LINE_X0, LINE_Y + 16f, kit.line)
            c.drawLine(LINE_X1, LINE_Y - 16f, LINE_X1, LINE_Y + 16f, kit.line)
            kit.small.color = Design.DIM
            c.drawText("${spec.lo}", LINE_X0, LINE_Y + 62f, kit.small)
            c.drawText(label(spec.hi), LINE_X1, LINE_Y + 62f, kit.small)
            // The child's marks; a miss's way shows them all, numbered.
            if (wayAt > 0) marks(c, LineSpec.Support.NUMBERED, calm.level(now)) else marks(c, support, 1f)
            val at = if (guess >= 0) guess else value
            shownValue += (at - shownValue) * 0.35f
            if (guess >= 0) {
                // The truth: its tick and number, and the gap from the jump.
                val tx = xOf(spec.target)
                // Faint while the jumps show the way: they are what to look at.
                kit.fill.color = if (wayAt > 0) Design.withAlpha(accent, 0.3f) else accent
                c.drawRoundRect(minOf(tx, xOf(at)), LINE_Y - 4f, maxOf(tx, xOf(at)), LINE_Y + 4f, 4f, 4f, kit.fill)
                kit.line.color = Design.TEXT
                c.drawLine(tx, LINE_Y - 42f, tx, LINE_Y + 42f, kit.line)
                kit.small.color = Design.TEXT
                c.drawText("${spec.target}", tx, LINE_Y + 96f, kit.small)
            }
            // The marker: the child (or the remote) on the line.
            val mx = xOf(shownValue)
            kit.fill.color = accent
            c.drawCircle(mx, LINE_Y - 50f, 10f, kit.fill)
            c.drawRoundRect(mx - 2f, LINE_Y - 34f, mx + 2f, LINE_Y + 22f, 2f, 2f, kit.fill)
            reachMeter(c, mx, LINE_Y + REACH_GAP, accent, guess < 0 && line?.ready(body?.frameMs ?: 0L) == true)
            way(c, now)
            if (verdict.isNotEmpty()) {
                kit.title.color = Design.TEXT
                c.drawText(verdict, Design.W / 2, VERDICT_Y, kit.title)
                if (how.isNotEmpty()) {
                    kit.msg.color = Design.TEXT
                    kit.fitted(c, how, Design.W / 2, VERDICT_Y + 64f, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
                }
            } else if (prints.isEmpty()) {
                hint(c, now, if (body?.present == true) R.string.learn_hint_walk else R.string.learn_hint_remote)
            }
        }

        override fun step(dir: Int, fast: Boolean) {
            if (guess >= 0) return
            value = (value + dir * spec.step * (if (fast) 5 else 1)).coerceIn(spec.lo, spec.hi)
            moved = true
        }

        override fun ok(now: Long) { if (guess < 0 && moved) commitValue(Input.REMOTE, now) }

        private fun commitValue(input: Input, now: Long) {
            val item = items[round.step.item]
            val s = spec
            guess = value
            val ok = s.ok(value)
            log(kid, skill, item, "$value", ok, askedAt, round.attempt, input)
            val out = round.answer(ok)
            val err = abs(value - s.target)
            verdict = str(when {
                out == Round.Outcome.LEARNED -> R.string.learn_know_now
                err <= (s.hi - s.lo) / 50 -> R.string.learn_line_exact
                ok -> R.string.learn_line_near
                else -> R.string.learn_line_where
            })
            how = if (ok) "" else item.how
            if (ok) sfx.right() else { sfx.look(); calm.start(now); say(item.how); wayAt = now }
            nextAt = now + if (ok) 2000 else maxOf(Explain.ms(skill.format, item), wayMs(s))
        }

        private fun next(now: Long) {
            calm.end(now)
            prints += guess
            if (!round.advance()) {
                rounds++
                learn?.roundEnd(kid.id, skill.id, round.points, round.steps, true)
                sfx.end()
                go(End(kid, skill, round, items, masteredBefore))
                return
            }
            guess = -1; verdict = ""; how = ""; askedAt = now; shownAt = now; moved = false; wayAt = 0L
            support = readSupport()
        }

        override fun back(): Boolean {
            learn?.roundEnd(kid.id, skill.id, round.points, round.pos, false)
            go(Sky(kid))
            return true
        }
    }

    /**
     * Silabe magnet (learn-v2 LR): the picture and the word's slots; the voice says the word; the child picks
     * its syllables in order, each flying into its slot, and the word closes up when it is whole. The letter
     * groups the same way, with only the group missing. One wrong pick ends the try (the word is shown and
     * said, then "Acum tu!": the same word again), as in Alege.
     */
    private inner class Build(val kid: Child, val skill: Skill, val items: List<Item>) : Stage() {
        override val name = "round"
        override val centres = floatArrayOf(280f, 640f, 1000f)
        val accent = Design.accent(kid.accent)
        val round = Round(items.size, redo = true)
        val masteredBefore = learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false
        val glow = Glow(3)
        val calm = Calm()
        /** The pick asked now: an index into the item's steps (and gaps). */
        var part = 0
        val picks = ArrayList<String>()
        var asking = true
        var complete = false
        var completeAt = 0L
        var focus = -1
        var picked = -1
        var pickedAt = 0L
        var flyFrom = -1
        var flyAt = 0L
        var askedAt = SystemClock.elapsedRealtime()
        var shownAt = askedAt
        var nextAt = 0L
        var msg = ""
        var cometFrom = -1
        var cometAt = 0L
        var flying = -1

        val item get() = items[round.step.item]
        /** This pick's cards: rotated on a redo and a retest so the right one moves. */
        val cards: List<String> get() = item.steps[part].shown(round.shift + part)

        override fun enter(now: Long) {
            prefetch(items.map { it.said } + str(R.string.learn_your_turn))
            say(str(R.string.learn_hint_build))
            sayNext(item.said)
        }

        override fun draw(c: Canvas, now: Long) {
            if (due(nextAt, now, calm.on || complete)) { nextAt = 0; next(now) }
            val it = item
            glow.step(now) { k -> when { asking -> k == focus; else -> k == picked } }
            header(c, kid, round, if (asking) round.step.item else -1, flying)
            slots(c, now, it, 1f)
            // Once the word is whole the last pick's cards stay (with the one picked lit) until the next word.
            val shown = it.steps[part.coerceAtMost(it.steps.size - 1)].shown(round.shift + part.coerceAtMost(it.steps.size - 1))
            for (k in 0..2) {
                val text = shown[k]
                val dim = !asking && !complete && k == picked
                kit.card(c, centres[k], BUILD_CARD_Y, accent, glow.v[k], text, lift = lift(now - pickedAt).takeIf { k == picked } ?: (if (dip == k) -6f else 0f), dim = dim)
            }
            cardMeter(c, BUILD_CARD_Y, accent, asking)
            if (cometFrom >= 0) {
                val t = (now - cometAt).toFloat() / Design.COMET_MS
                if (t >= 1f) { cometFrom = -1; flying = -1 } else {
                    val e = WallKit.ease(t)
                    kit.fill.color = accent
                    c.drawCircle(centres[cometFrom] + (dotX(round.step.item) - centres[cometFrom]) * e, BUILD_CARD_Y + (99f - BUILD_CARD_Y) * e, 8f, kit.fill)
                }
            }
            if (msg.isNotEmpty()) {
                kit.msg.color = Design.TEXT
                kit.fitted(c, msg, Design.W / 2, BUILD_MSG_Y, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
            } else if (asking) {
                hint(c, now, if (body?.present == true) R.string.learn_hint_build else R.string.learn_hint_remote, BUILD_MSG_Y + 60f)
            }
            // A wrong pick: the picture and the whole word, while the voice says it.
            val k = calm.level(now)
            if (k > 0f) {
                kit.veil(c, k)
                kit.picture.textSize = 150f
                kit.picture.alpha = (255 * k).toInt()
                c.drawText(it.picture, Design.W / 2, 290f, kit.picture)
                kit.picture.alpha = 255
                kit.word(c, RoParts.syllables(it), Design.W / 2, 450f, accent, cue = true, alpha = k)
            }
        }

        /** The picture, then the word: filled parts in white, the asked gap in the child's colour, the gaps to come faint. */
        private fun slots(c: Canvas, now: Long, it: Item, alpha: Float) {
            val size = SLOT_TEXT
            kit.reading.textSize = size
            kit.reading.textAlign = android.graphics.Paint.Align.LEFT
            // Closing up: once the word is whole each slot shrinks to its letters and the gaps between them go.
            val close = if (complete) WallKit.ease((now - completeAt) / 420f) else 0f
            val pad = SLOT_PAD * (1 - close)
            val textW = it.parts.map { p -> kit.reading.measureText(p) }
            val widths = it.parts.indices.map { i ->
                val slot = if (i in it.gaps) maxOf(textW[i], SLOT_MIN) else textW[i]
                slot + (textW[i] - slot) * close
            }
            val total = PICTURE + 36f + widths.sum() + pad * 2 * it.parts.size
            var x = Design.W / 2 - total / 2
            kit.picture.textSize = PICTURE
            kit.picture.textAlign = android.graphics.Paint.Align.LEFT
            c.drawText(it.picture, x, SLOT_Y + 8f, kit.picture)
            kit.picture.textAlign = android.graphics.Paint.Align.CENTER
            x += PICTURE + 36f
            for ((i, p) in it.parts.withIndex()) {
                val w = widths[i]
                val gapAt = it.gaps.indexOf(i)
                val filled = gapAt < 0 || gapAt < part || complete
                val asked = !complete && gapAt == part
                x += pad
                if (gapAt >= 0 && close < 0.99f) {
                    // The slot: lit for the pick asked now, faint for the others, gone once the word is whole.
                    kit.line.strokeWidth = if (asked) Design.STROKE else 3f
                    kit.line.color = Design.withAlpha(if (asked) accent else Design.FAINT, alpha * (1 - close))
                    c.drawRoundRect(x - 10f, SLOT_Y - size * 0.86f, x + w + 10f, SLOT_Y + size * 0.24f, 14f, 14f, kit.line)
                }
                if (filled) {
                    // The letters centred in their slot.
                    val tx = x + (w - textW[i]) / 2
                    val flyingIn = gapAt >= 0 && gapAt == part - 1 && flyFrom >= 0 && now - flyAt < Design.COMET_MS
                    if (flyingIn) {
                        // The syllable flies from its card to its slot.
                        val e = WallKit.ease((now - flyAt).toFloat() / Design.COMET_MS)
                        kit.reading.textSize = size
                        kit.reading.color = Design.withAlpha(Design.TEXT, alpha)
                        val sx = centres[flyFrom] - textW[i] / 2
                        val fy = BUILD_CARD_Y + 24f + (SLOT_Y - BUILD_CARD_Y - 24f) * e
                        c.drawText(p, sx + (tx - sx) * e, fy, kit.reading)
                    } else {
                        // Whole: syllables in turn white and the child's colour (the syllable cue); a letter group's
                        // word with the group in colour.
                        val lit = if (it.gaps.size == it.parts.size) i % 2 == 1 else i in it.gaps
                        kit.reading.color = Design.withAlpha(if (complete && lit) accent else Design.TEXT, alpha)
                        c.drawText(p, tx, SLOT_Y, kit.reading)
                    }
                }
                x += w + pad
            }
            kit.reading.textAlign = android.graphics.Paint.Align.CENTER
            kit.reading.textSize = WallKit.WORD
        }

        override fun step(dir: Int, fast: Boolean) {
            if (!asking) return
            focusTo(if (focus < 0) 1 else (focus + dir).coerceIn(0, 2), false)
        }

        override fun focusTo(k: Int, kinect: Boolean) {
            if (!asking || k == focus) return
            focus = k
            sfx.focus()
        }

        override fun ok(now: Long) {
            if (!asking) return
            if (focus < 0) focusTo(1, false) else commit(focus, Input.REMOTE, now)
        }

        override fun commit(k: Int, input: Input, now: Long) {
            if (!asking || part >= item.steps.size) return
            val st = item.steps[part]
            val given = cards[k]
            picks += given
            picked = k; pickedAt = now
            if (given == st.answer) {
                flyFrom = k; flyAt = now
                part++
                focus = -1
                if (part < item.steps.size) { sfx.focus(); arm(); return }
                finish(true, input, now)
            } else {
                finish(false, input, now)
            }
        }

        private fun finish(ok: Boolean, input: Input, now: Long) {
            val it = item
            asking = false
            log(kid, skill, it, picks.joinToString("|"), ok, askedAt, round.attempt, input)
            when (round.answer(ok)) {
                Round.Outcome.POINT -> {
                    complete = true; completeAt = now; cometFrom = picked; cometAt = now; flying = round.step.item
                    sfx.right(); say(it.said); nextAt = now + 1700
                }
                Round.Outcome.RIGHT_AGAIN -> { complete = true; completeAt = now; msg = str(R.string.learn_exact); sfx.right(); say(it.said); nextAt = now + 1900 }
                Round.Outcome.LEARNED -> { complete = true; completeAt = now; msg = str(R.string.learn_know_now); sfx.right(); say(it.said); nextAt = now + 1900 }
                Round.Outcome.MODEL, Round.Outcome.SHOWN -> {
                    calm.start(now); sfx.look(); say(it.said)
                    nextAt = now + Explain.ms(Format.PICK, it)
                }
                Round.Outcome.PROMPTED -> {} // only Alege prompts
            }
        }

        private fun next(now: Long) {
            calm.end(now)
            if (!round.advance()) {
                rounds++
                learn?.roundEnd(kid.id, skill.id, round.points, round.steps, true)
                sfx.end()
                go(End(kid, skill, round, items, masteredBefore))
                return
            }
            part = 0; picks.clear(); asking = true; complete = false; focus = -1; picked = -1; flyFrom = -1
            askedAt = now; shownAt = now
            msg = if (round.stage == Round.Stage.AGAIN) str(R.string.learn_your_turn) else ""
            say(item.said)
            arm()
        }

        override fun back(): Boolean {
            learn?.roundEnd(kid.id, skill.id, round.points, round.pos, false)
            go(Sky(kid))
            return true
        }
    }

    /**
     * Masa: a word problem (learn-v2 LW), seated, with the remote. The problem on top (read aloud), its
     * figure in the middle ([Figure]), one step at a time below: its question and three cards. Backward
     * fading ([Fading]): a worked example first on a new type (OK goes on), then the child does the last
     * step, the last two, all. A wrong step: "Uite cum" with the figure, then the same step again ("Acum
     * tu!"), never a loop; the problem gives no point and comes back next time.
     */
    private inner class Desk(val kid: Child, val skill: Skill, val items: List<Item>, val plan: List<Int>) : Stage() {
        override val name = "round"
        val accent = Design.accent(kid.accent)
        /** The problems the child works on (a worked example has no dot). */
        val dots = plan.count { it > 0 }
        val round = Round(dots.coerceAtLeast(1), redo = false, retest = false)
        val masteredBefore = learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false
        var idx = 0
        /** Steps solved so far on the figure. */
        var done = 0
        var missed = false
        /** The current step is being asked again after "Uite cum". */
        var again = false
        val picks = ArrayList<String>()
        var focus = -1
        var picked = -1
        var pickedAt = 0L
        var state = DeskState.READ
        var nextAt = 0L
        var stateAt = SystemClock.elapsedRealtime()
        var problemAt = stateAt
        /** The line under the figure: the step's question, or what it worked out. */
        var stepLine = ""
        var stepLit = false
        val solvedLines = ArrayList<String>()
        val calm = Calm()
        /** Why the picked card was wrong (a known mistake), shown above the way; "" = none. */
        var calmWhy = ""
        var cometFrom = -1
        var cometAt = 0L
        var flying = -1
        val glow = Glow(MAX_PICK)

        val item get() = items[idx]
        val p get() = item.problem!!
        /** "Care metodă?": its first step (which method) is not part of the figure. */
        val lead get() = if (item.steps.firstOrNull()?.wide == true) 1 else 0
        val n get() = item.steps.size
        /** The first step the child does in this problem (the wall does those before it). */
        val mine get() = n - plan.getOrElse(idx) { n }
        val worked get() = plan.getOrElse(idx) { n } == 0
        /** The step whose cards are on the wall (it stays after its answer, while [done] moves on), and their order. */
        var cardStep = 0
        var cardShift = 0
        val cards: List<String> get() = item.steps[cardStep.coerceIn(0, n - 1)].shown(cardShift)

        override fun enter(now: Long) {
            val lines = ArrayList<String>()
            for (it in items) {
                lines += it.said
                lines += it.answer
                for (s in it.steps) {
                    lines += s.said; lines += s.how; lines += str(R.string.learn_how, s.how)
                    for (why in s.mistakes.values) lines += "$why ${str(R.string.learn_how, s.how)}"
                }
            }
            prefetch(lines)
            begin(now)
        }

        /** A problem starts: its text is read, then the wall's steps (if any), then the child's. */
        private fun begin(now: Long) {
            done = 0; missed = false; again = false; picks.clear(); solvedLines.clear()
            problemAt = now; focus = -1; picked = -1
            // A worked example says so at the top right; the step line waits for the first step.
            stepLine = ""
            stepLit = false
            set(DeskState.READ, now)
            say(item.said, LearnVoice.LONG_WAIT_MS)
            // The child's first step right away if the wall has none to do (the question is said after the text).
            if (mine == 0) ask(now) else later(now, READ_MIN_MS)
        }

        private fun set(s: DeskState, now: Long) { state = s; stateAt = now }

        private fun later(now: Long, ms: Long) { nextAt = now + ms }

        /** The child's step [done]: its question and cards. */
        private fun ask(now: Long) {
            val s = item.steps[done]
            stepLine = s.ask; stepLit = false
            focus = -1; picked = -1
            // A step asked again after "Uite cum" deals its cards in another order.
            cardStep = done; cardShift = if (again) 1 else 0
            set(DeskState.ASK, now)
            askedAt = now
            if (state == DeskState.ASK && now - problemAt < 500) sayNext(s.said) else say(s.said)
        }

        /** The wall works step [done]: its question, then its line, then the figure grows. */
        private fun work(now: Long) {
            val s = item.steps[done]
            stepLine = s.ask; stepLit = false
            set(DeskState.WORK_ASK, now)
            say(s.said)
            later(now, WORK_MS)
        }

        override fun draw(c: Canvas, now: Long) {
            if (due(nextAt, now, true)) { nextAt = 0; advance(now) }
            glow.step(now) { k -> if (state == DeskState.ASK) k == focus else k == picked && state != DeskState.WRONG }
            header(c, kid, round, if (worked) -1 else round.step.item.takeIf { state != DeskState.SOLVED } ?: -1, flying)
            if (worked) {
                kit.hint.color = Design.DIM
                c.drawText(str(R.string.learn_watch), Design.W - Design.SAFE - 180f, 72f, kit.hint)
            }
            // The problem, wrapped; smaller type if it needs more than three lines.
            var size = Design.LABEL
            kit.para.textSize = size
            var lines = kit.wrap(kit.para, p.text, Design.W - 2 * Design.SAFE)
            if (lines.size > 3) { size = 32f; kit.para.textSize = size; lines = kit.wrap(kit.para, p.text, Design.W - 2 * Design.SAFE) }
            kit.para.color = Design.withAlpha(Design.TEXT, WallKit.ease((now - problemAt) / 260f))
            for ((i, l) in lines.withIndex()) c.drawText(l, Design.SAFE, TEXT_Y + i * (size + 10f), kit.para)
            kit.para.textSize = Design.LABEL
            // Not before the method is picked: the drawing would give it away.
            if (done >= lead) kit.figure(c, figureOf(p, done - lead), accent)
            // The step line: the question, then (lit) what it worked out.
            if (stepLine.isNotEmpty() && state != DeskState.SOLVED) {
                kit.msg.color = if (stepLit) accent else Design.TEXT
                kit.fitted(c, stepLine, Design.W / 2, STEP_Y, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
            }
            if (state == DeskState.ASK || state == DeskState.RIGHT || state == DeskState.WRONG) {
                val wide = item.steps[cardStep.coerceIn(0, n - 1)].wide
                val cs = cards
                for (k in cs.indices) {
                    val dim = state == DeskState.WRONG && k == picked
                    if (wide) wideCard(c, k, cs.size, cs[k], glow.v[k], dim)
                    else kit.card(c, deskX(k, cs.size), DESK_CARD_Y, accent, glow.v[k], cs[k], lift = lift(now - pickedAt).takeIf { k == picked } ?: 0f, dim = dim, size = DESK_CARD)
                }
            }
            if (state == DeskState.SOLVED) {
                // The written solution and the answer: what a test paper wants (white: grey reads muddy on a projector).
                kit.small.color = Design.TEXT
                kit.fitted(c, solvedLines.joinToString("   ·   "), Design.W / 2, STEP_Y, kit.small, Design.LABEL, Design.W - 2 * Design.SAFE)
                kit.small.color = Design.DIM
                kit.msg.color = accent
                kit.fitted(c, str(R.string.learn_answer, p.answer), Design.W / 2, STEP_Y + 64f, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
            }
            if (cometFrom >= 0) {
                val t = (now - cometAt).toFloat() / Design.COMET_MS
                if (t >= 1f) { cometFrom = -1; flying = -1 } else {
                    val e = WallKit.ease(t)
                    kit.fill.color = accent
                    c.drawCircle(deskX(cometFrom, cards.size) + (dotX(round.step.item) - deskX(cometFrom, cards.size)) * e, DESK_CARD_Y + (99f - DESK_CARD_Y) * e, 8f, kit.fill)
                }
            }
            // A wrong step: only the figure and the way stay.
            val k = calm.level(now)
            if (k > 0f) {
                kit.veil(c, k)
                kit.figure(c, figureOf(p, (done + 1 - lead).coerceAtLeast(0)), accent, k)
                if (calmWhy.isNotEmpty()) {
                    kit.msg.color = Design.withAlpha(Design.TEXT, k)
                    kit.fitted(c, calmWhy, Design.W / 2, TEXT_Y + 40f, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
                }
                kit.msg.color = Design.withAlpha(Design.TEXT, k)
                kit.fitted(c, str(R.string.learn_how, item.steps[done].how), Design.W / 2, STEP_Y, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
            }
        }

        /** What comes after a pause: the next sub-step of reading, working, a right step, a wrong one, the end. */
        private fun advance(now: Long) {
            when (state) {
                DeskState.READ -> if (done < mine) work(now) else ask(now)
                DeskState.WORK_ASK -> {
                    val s = item.steps[done]
                    stepLine = s.how; stepLit = true
                    solvedLines += s.how
                    done++
                    set(DeskState.WORK_SHOW, now)
                    say(s.how)
                    later(now, WORK_MS)
                }
                DeskState.WORK_SHOW -> when {
                    done >= n -> solved(now)
                    done < mine -> work(now)
                    else -> ask(now)
                }
                DeskState.RIGHT -> if (done >= n) solved(now) else ask(now)
                DeskState.WRONG -> {
                    calm.end(now)
                    if (again) {
                        // Still wrong after the way was shown: the step is written in, the problem goes on.
                        val s = item.steps[done]
                        solvedLines += s.how
                        stepLine = s.how; stepLit = true
                        done++; again = false
                        picked = -1
                        set(DeskState.RIGHT, now)
                        say(s.how)
                        later(now, RIGHT_MS)
                    } else {
                        again = true
                        ask(now)
                        say(str(R.string.learn_your_turn)); sayNext(item.steps[done].said)
                    }
                }
                DeskState.SOLVED -> nextProblem(now)
                DeskState.ASK -> {}
            }
        }

        /** A wide card: a method's name ("Care metodă?"), lit in the child's colour when focused; [n] of them across the wall. */
        private fun wideCard(c: Canvas, k: Int, n: Int, text: String, glow: Float, dim: Boolean) {
            val w = minOf(WIDE_W, (Design.W - 2 * Design.SAFE - (n - 1) * WIDE_GAP) / n)
            val x = Design.W / 2 + (k - (n - 1) / 2f) * (w + WIDE_GAP)
            val r = RectF(x - w / 2, DESK_CARD_Y - WIDE_H / 2, x + w / 2, DESK_CARD_Y + WIDE_H / 2)
            kit.fill.color = Design.withAlpha(accent, glow * 0.9f)
            c.drawRoundRect(r, 18f, 18f, kit.fill)
            kit.line.strokeWidth = Design.STROKE
            kit.line.color = if (glow > 0.5f) accent else Design.DIM
            c.drawRoundRect(r, 18f, 18f, kit.line)
            kit.msg.color = if (dim) Design.DIM else if (glow > 0.5f) CardLook.ON_LIT else Design.TEXT
            kit.fitted(c, text, x, DESK_CARD_Y + 12f, kit.msg, Design.LABEL, w - 28f)
        }

        private fun solved(now: Long) {
            // "Care metodă?": the whole solution is shown, the child did its first step.
            if (lead == 1) {
                solvedLines.clear()
                WordProblems.byKey(item.key.substringAfter(':'))?.steps?.forEach { solvedLines += if (english) LearnEnglish.say(it.how) else it.how }
            }
            set(DeskState.SOLVED, now)
            if (!worked) {
                val all = mine == 0
                log(kid, skill, item, picks.joinToString("|"), !missed, problemAt, if (all) round.attempt else Attempt.GUIDED, Input.REMOTE)
                if (round.answer(!missed) == Round.Outcome.POINT) { cometFrom = picked.coerceAtLeast(0); cometAt = now; flying = round.step.item; sfx.right() }
            }
            say(p.answer)
            later(now, SOLVED_MS)
        }

        private fun nextProblem(now: Long) {
            if (!worked) {
                if (!round.advance()) { finishRound(); return }
            }
            idx++
            if (idx >= items.size) { finishRound(); return }
            begin(now)
        }

        private fun finishRound() {
            rounds++
            learn?.roundEnd(kid.id, skill.id, round.points, round.steps, true)
            sfx.end()
            go(End(kid, skill, round, items, masteredBefore))
        }

        override fun step(dir: Int, fast: Boolean) {
            if (state != DeskState.ASK) return
            focus = if (focus < 0) cards.size / 2 else (focus + dir).coerceIn(0, cards.size - 1)
            sfx.focus()
        }

        override fun ok(now: Long) {
            when (state) {
                DeskState.ASK -> if (focus < 0) { focus = cards.size / 2; sfx.focus() } else answer(focus.coerceAtMost(cards.size - 1), now)
                // OK hurries the wall on: reading, a worked step, the answer.
                DeskState.READ, DeskState.WORK_ASK, DeskState.WORK_SHOW, DeskState.SOLVED -> { quiet(); nextAt = 0; advance(now) }
                else -> {}
            }
        }

        private fun answer(k: Int, now: Long) {
            val s = item.steps[done]
            val given = cards[k]
            picks += given
            picked = k; pickedAt = now
            if (given == s.answer) {
                sfx.right()
                solvedLines += s.how
                stepLine = s.how; stepLit = true
                done++; again = false
                set(DeskState.RIGHT, now)
                say(s.how)
                later(now, RIGHT_MS)
            } else {
                if (!again) missed = true
                sfx.look()
                calm.start(now)
                set(DeskState.WRONG, now)
                // Why that card is wrong, when it is a known mistake (2026-12-12), then the way.
                calmWhy = s.mistakes[given].orEmpty()
                say(if (calmWhy.isEmpty()) str(R.string.learn_how, s.how) else "$calmWhy ${str(R.string.learn_how, s.how)}")
                later(now, Explain.ms(Format.DESK, item.copy(how = s.how, beta = 0.0)))
            }
        }

        override fun back(): Boolean {
            learn?.roundEnd(kid.id, skill.id, round.points, round.pos, false)
            go(Sky(kid))
            return true
        }
    }

    /**
     * An exam question: its text at the left, its figure at the right, A to D and "Nu știu" below; ← → OK, or the letter on
     * a keyboard. With a keyboard a whole number is written instead, so it can't be guessed; an arrow brings the options.
     * After a miss the way stays until OK: at this age they read at their own pace. A missed kind comes back three
     * questions later with other numbers, except in the starting test, which only finds out.
     */
    private inner class ExamRound(val kid: Child, val skill: Skill, val items: List<Item>, val test: Boolean) : Stage() {
        override val name = "round"
        val accent = Design.accent(kid.accent)
        val round = Round(items.size, redo = false, retest = !test)
        val step = if (test) learn?.log?.read { ExamComposer.step(it.kids[kid.id]) } else null
        var item = shown(items[0])
        val q get() = item.exam!!
        var focus = -1
        var picked = -1
        var ok = false
        var since = SystemClock.elapsedRealtime()
        /** The way is on the wall, waiting for OK. */
        var way = false
        var nextAt = 0L
        var why = ""
        /** How large the way is written so that it ends above the answers; 0 = not measured yet. */
        var wayScale = 0f
        var text = ""
        var options = !keyboardHere()
        val writing get() = !way && nextAt == 0L && !options && q.whole != null
        val glow = Glow(Exam.OPTIONS + 1)
        private fun shown(i: Item) = if (english) Exam.inEnglish(i) else i

        override fun enter(now: Long) { asked(now); requestFocus() }

        private fun asked(now: Long) {
            val st = round.step
            item = items[st.item].let { if (st.retest) Exam.byKey(Exam.sibling(it.key)) ?: it else it }.let(::shown)
            focus = -1; picked = -1; way = false; nextAt = 0; why = ""; text = ""
            options = !keyboardHere()
            since = now
            askedAt = now + THINK_MS
            thinkUntil = now + THINK_MS
        }

        override fun draw(c: Canvas, now: Long) {
            if (nextAt in 1..now) { nextAt = 0; next(now); return }
            glow.step(now) { k -> if (way) item.choices.getOrNull(k) == item.answer else if (picked >= 0) k == picked else k == focus }
            header(c, kid, round, round.step.item, -1)
            kit.hint.color = Design.DIM
            val top = if (step != null) str(R.string.learn_exam_test, step.first, step.second) else Skills.of(item.skill)?.let(::title).orEmpty()
            kit.hint.textAlign = android.graphics.Paint.Align.RIGHT
            c.drawText(top, Design.W - Design.SAFE, 72f, kit.hint)
            kit.hint.textAlign = android.graphics.Paint.Align.CENTER
            val a = WallKit.ease((now - since) / 180f)
            val w = if (q.figure.isEmpty()) Design.W - 2 * Design.SAFE else 700f
            // A fraction's parts stay readable: its line is drawn larger.
            val size = if ('{' in item.prompt || item.prompt.length < 90) 42f else Design.LABEL
            kit.para.color = Design.withAlpha(Design.TEXT, a)
            if (q.figure.isNotEmpty()) kit.figure(c, q.figure, accent, a)
            if (way) {
                if (wayScale == 0f) wayScale = generateSequence(1f) { it - 0.04f }.first { it <= 0.76f || way(null, kit, item, why, w, it) <= WAY_END }
                way(c, kit, item, why, w, wayScale)
            } else kit.mathPara(c, item.prompt, Design.SAFE, 160f, kit.para, size, w)
            if (writing || (picked < 0 && nextAt > 0 && text.isNotEmpty())) write(c, now) else cards(c)
            if (way) {
                kit.hint.color = Design.TEXT
                c.drawText(str(R.string.learn_exam_next), Design.W / 2, 690f, kit.hint)
            } else if (!writing) hint(c, now, R.string.learn_hint_remote, 690f)
        }

        /** The answer, the slip and the steps at [k] of their size; [c] null only measures. Returns where the text ends. */
        private fun way(c: Canvas?, kit: WallKit, item: Item, why: String, w: Float, k: Float): Float {
            kit.para.color = Design.TEXT
            var y = kit.mathPara(c, str(R.string.learn_exam_right, item.answer), Design.SAFE, 160f, kit.para, 42f * k, w) + 14f * k
            if (why.isNotEmpty()) {
                kit.para.color = accent
                y = kit.mathPara(c, why, Design.SAFE, y, kit.para, Design.LABEL * k, w) + 14f * k
            }
            kit.para.color = Design.TEXT
            for (s in item.exam!!.steps) y = kit.mathPara(c, s, Design.SAFE, y, kit.para, 38f * k, w) + 6f * k
            // The next line's baseline less a line: the lowest the last one reaches.
            return y - 44f * k
        }

        private fun cards(c: Canvas) {
            val rect = RectF()
            var x = Design.SAFE
            for (k in 0..Exam.OPTIONS) {
                val last = k == Exam.OPTIONS
                val cw = if (last) 172f else 237f
                val p = glow.v[k]
                rect.set(x + 4f - 4f * p, EXAM_Y - 48f - 4f * p, x + cw - 4f + 4f * p, EXAM_Y + 48f + 4f * p)
                if ((way || nextAt > 0) && k == picked && !ok) {
                    kit.line.strokeWidth = 3f; kit.line.color = Design.DIM
                    c.drawRoundRect(rect, Design.CARD_RADIUS, Design.CARD_RADIUS, kit.line)
                } else kit.look.draw(c, rect, accent, p)
                val s = if (last) str(R.string.learn_exam_dont_know) else item.choices[k]
                val ns = MathText.parse(s)
                // The menu's weight: the light face is lost on a lit card.
                val ink = kit.label
                ink.color = Design.mix(if (last) Design.DIM else Design.TEXT, CardLook.ON_LIT, p)
                var size = if (last) 30f else 40f
                val room = cw - 28f
                val tw = kit.mathWidth(ns, ink, size)
                if (tw > room) size = (size * room / tw).coerceAtLeast(Design.BODY)
                kit.math(c, ns, x + (cw - kit.mathWidth(ns, ink, size)) / 2, EXAM_Y + size * 0.34f, ink, size)
                if (!last) {
                    kit.hint.color = if (k == focus && picked < 0) Design.TEXT else Design.DIM
                    c.drawText("${'A' + k}", x + cw / 2, EXAM_Y - 66f, kit.hint)
                }
                x += cw + EXAM_GAP
            }
        }

        private fun write(c: Canvas, now: Long) {
            val unit = item.answer.removePrefix(io.github.bogdanr.polyorama.core.learn.exam.num(q.whole ?: 0))
            kit.hint.color = Design.DIM
            c.drawText(str(R.string.learn_exam_write), Design.W / 2, EXAM_Y - 74f, kit.hint)
            val rect = RectF(Design.W / 2 - 170f, EXAM_Y - 50f, Design.W / 2 + 170f, EXAM_Y + 50f)
            kit.look.draw(c, rect, accent, if (nextAt > 0) 1f else 0f)
            kit.para.color = if (nextAt > 0) CardLook.ON_LIT else Design.TEXT
            val shown = text.replace('-', '−') + (if (nextAt == 0L && now / 500 % 2 == 0L) "|" else "")
            val tw = kit.mathWidth(MathText.parse(text.replace('-', '−') + unit), kit.para, 48f)
            kit.math(c, MathText.parse(shown), Design.W / 2 - tw / 2, EXAM_Y + 17f, kit.para, 48f)
            if (unit.isNotEmpty()) kit.math(c, MathText.parse(unit), Design.W / 2 + tw / 2 - kit.mathWidth(MathText.parse(unit), kit.para, 48f), EXAM_Y + 17f, kit.para, 48f)
            kit.hint.color = Design.DIM
            c.drawText(str(R.string.learn_exam_write_hint), Design.W / 2, 690f, kit.hint)
        }

        /** A keyboard's key: a digit while writing, A to D while choosing. */
        fun typed(code: Int, e: KeyEvent, now: Long): Boolean {
            if (way || nextAt > 0) return false
            if (writing) {
                val ch = when (code) {
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (code - KeyEvent.KEYCODE_0)
                    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> '0' + (code - KeyEvent.KEYCODE_NUMPAD_0)
                    KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> '-'
                    KeyEvent.KEYCODE_DEL -> { text = text.dropLast(1); return true }
                    else -> return false
                }
                if (ch == '-' && text.isNotEmpty() || text.length >= 6) return true
                text += ch
                return true
            }
            val k = code - KeyEvent.KEYCODE_A
            if (k !in 0 until Exam.OPTIONS || e.repeatCount > 0) return false
            commit(k, Input.REMOTE, now)
            return true
        }

        override fun step(dir: Int, fast: Boolean) {
            if (way || nextAt > 0) return
            // The remote in hand: the options, for this question.
            if (writing) { options = true; return }
            val n = Exam.OPTIONS + 1
            focus = if (focus < 0) (if (dir > 0) 0 else n - 1) else (focus + dir).coerceIn(0, n - 1)
            sfx.focus()
        }

        override fun ok(now: Long) {
            when {
                way -> { way = false; next(now) }
                nextAt > 0 -> {}
                writing -> {
                    val v = text.toIntOrNull()
                    if (text.isNotEmpty() && v == null) return
                    answer(if (v == null) Exam.DONT_KNOW else if (v == q.whole) item.answer else text.replace('-', '−'), now)
                }
                focus < 0 -> step(1, false)
                else -> commit(focus, Input.REMOTE, now)
            }
        }

        override fun commit(k: Int, input: Input, now: Long) {
            picked = k; focus = k
            answer(item.choices.getOrNull(k) ?: Exam.DONT_KNOW, now)
        }

        private fun answer(given: String, now: Long) {
            ok = item.right(given)
            // Logged in Romanian whatever was shown: one question, one set of answers.
            val said = item.choices.indexOf(given).takeIf { english && it >= 0 }?.let { Exam.byKey(item.key)?.choices?.get(it) } ?: given
            log(kid, skill, item, said, ok, since, round.attempt, Input.REMOTE)
            thinkUntil = 0
            round.answer(ok)
            if (ok) { sfx.right(); nextAt = now + 1000; return }
            sfx.look()
            // A written slip that is one of the options has a reason too.
            why = Exam.why(item, given).ifEmpty { q.options.firstOrNull { o -> o.text.startsWith(given) && !o.text.drop(given.length).take(1).any { it.isDigit() || it == ',' } }?.why.orEmpty() }.takeIf { given != Exam.DONT_KNOW }.orEmpty()
            if (why.isNotEmpty()) why = "$given: $why"
            wayScale = 0f
            way = true
            // Reading the way is learning too.
            thinkUntil = now + 90_000
        }

        private fun next(now: Long) {
            if (round.advance()) { asked(now); return }
            rounds++
            learn?.roundEnd(kid.id, skill.id, round.points, round.steps, true)
            sfx.end()
            go(End(kid, skill, round, items, false))
        }

        override fun back(): Boolean {
            learn?.roundEnd(kid.id, skill.id, round.points, round.pos, false)
            go(Sky(kid))
            return true
        }
    }

    private var kbAt = 0L
    private var kbHere = false
    /** Is a real keyboard connected? */
    private fun keyboardHere(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (kbAt > 0 && now - kbAt < 2000) return kbHere
        kbAt = now
        kbHere = android.view.InputDevice.getDeviceIds().any { id ->
            val d = android.view.InputDevice.getDevice(id) ?: return@any false
            d.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC && !d.isVirtual && (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q || d.isExternal)
        }
        return kbHere
    }

    private enum class DeskState { READ, WORK_ASK, WORK_SHOW, ASK, RIGHT, WRONG, SOLVED }

    /** The end of a round: the points, what was learnt, then the sky again. */
    private inner class End(val kid: Child, val skill: Skill, val round: Round, val items: List<Item>, masteredBefore: Boolean) : Stage() {
        override val name = "end"
        val newStar = !masteredBefore && (learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false)
        val points = run {
            val n = round.points
            when {
                n == round.size -> str(R.string.learn_all_first)
                n == 0 -> str(R.string.learn_round_done)
                n == 1 -> str(R.string.learn_point_one, round.size)
                else -> str(R.string.learn_points, n, round.size)
            }
        }
        val line = run {
            val and = str(R.string.learn_and)
            fun join(xs: List<String>) = if (xs.size < 2) xs.joinToString("") else xs.dropLast(1).joinToString(", ") + and + xs.last()
            val walk = skill.format == Format.WALK
            when {
                // The topics to come back to, not the questions.
                skill.track == Track.EXAM -> items.filterIndexed { i, _ -> round.mark(i) == Round.Mark.MISS }.mapNotNull { Skills.of(it.skill)?.let(::title) }.distinct().take(3)
                    .let { if (it.isEmpty()) "" else str(R.string.learn_exam_more, join(it)) }
                // A word problem is too long for one line: the points say it.
                skill.track == Track.PROBLEMS -> ""
                round.learned.isNotEmpty() && walk -> str(
                    if (round.learned.size == 1) R.string.learn_know_where_one else R.string.learn_know_where_many,
                    join(round.learned.map { items[it].prompt }))
                round.learned.isNotEmpty() -> str(R.string.learn_learned, join(round.learned.map { items[it].solved }))
                round.later.isNotEmpty() -> str(
                    if (round.later.size == 1) R.string.learn_later_one else R.string.learn_later_many,
                    join(round.later.map { items[it].prompt }))
                else -> ""
            }
        }

        /** Tabla înmulțirii: where each fact of the stage stands, row by table. */
        val table = skill as? TableSkill
        val states: Map<Int, List<Tables.State>>? = table?.let { t ->
            learn?.log?.read { p -> val k = p.kids[kid.id]; t.tables.associateWith { a -> t.by.map { b -> Tables.state(k, minOf(a, b) to maxOf(a, b), kid.grade) } } }
        }

        override fun enter(now: Long) {
            say(if (newStar) "${str(R.string.learn_new_star)} ${title(skill)}." else points)
            if (!newStar && line.isNotEmpty()) sayNext(line)
        }

        override fun draw(c: Canvas, now: Long) {
            header(c, kid, round, -1, -1)
            kit.title.color = Design.TEXT
            c.drawText(if (newStar) str(R.string.learn_new_star) else points, Design.W / 2, 220f, kit.title)
            val sub = if (newStar) title(skill) else line
            if (sub.isNotEmpty()) {
                kit.msg.color = Design.TEXT
                kit.fitted(c, sub, Design.W / 2, 290f, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
            }
            if (newStar) {
                // The star lighting up in the child's colour.
                val t = WallKit.ease((now - stageAt) / 900f)
                kit.fill.color = Design.accent(kid.accent)
                c.drawCircle(Design.W / 2, 120f, 7f + 5f * (1 - t), kit.fill)
            }
            if (table != null && states != null) tableMap(c, table, states, Design.accent(kid.accent))
            if (due(stageAt + END_MS, now, true)) go(Sky(kid))
        }

        /**
         * The stage's facts: filled in the child's colour once automatic, outlined in it once right and quick, grey while
         * being learnt, faint while new.
         * One to three tables: cells with their products; up to 10: a grid of dots (it has to fit the wall).
         */
        private fun tableMap(c: Canvas, t: TableSkill, st: Map<Int, List<Tables.State>>, accent: Int) {
            val cols = t.by.toList()
            val big = t.tables.size <= 3
            val cell = if (big) 72f else 30f
            val gap = if (big) 10f else 5f
            val label = if (big) 86f else 0f
            val w = label + cols.size * (cell + gap) - gap
            val x0 = Design.W / 2 - w / 2 + label
            val y0 = MAP_Y
            for ((r, a) in t.tables.withIndex()) {
                val y = y0 + r * (cell + gap)
                if (big) {
                    kit.msg.color = Design.TEXT
                    kit.msg.textAlign = android.graphics.Paint.Align.RIGHT
                    kit.fitted(c, "× $a", x0 - 18f, y + cell / 2 + 11f, kit.msg, Design.LABEL, label)
                    kit.msg.textAlign = android.graphics.Paint.Align.CENTER
                }
                for ((i, b) in cols.withIndex()) {
                    val x = x0 + i * (cell + gap)
                    val rect = RectF(x, y, x + cell, y + cell)
                    val state = st[a]?.getOrNull(i) ?: Tables.State.NEW
                    kit.line.strokeWidth = Design.STROKE
                    when (state) {
                        Tables.State.AUTOMATIC -> { kit.fill.color = accent; c.drawRoundRect(rect, 10f, 10f, kit.fill) }
                        Tables.State.QUICK -> { kit.line.color = accent; c.drawRoundRect(rect, 10f, 10f, kit.line) }
                        Tables.State.LEARNING -> { kit.line.color = Design.DIM; c.drawRoundRect(rect, 10f, 10f, kit.line) }
                        Tables.State.NEW -> { kit.line.color = Design.FAINT; c.drawRoundRect(rect, 10f, 10f, kit.line) }
                    }
                    if (big && state != Tables.State.NEW) {
                        kit.msg.color = if (state == Tables.State.AUTOMATIC) CardLook.ON_LIT else Design.TEXT
                        kit.fitted(c, "${a * b}", x + cell / 2, y + cell / 2 + 11f, kit.msg, 30f, cell - 8f)
                    }
                }
            }
        }

        override fun ok(now: Long) { if (now - stageAt > 600) go(Sky(kid)) }
        override fun commit(k: Int, input: Input, now: Long) = ok(now)
        override val centres = floatArrayOf(640f)
        override fun back(): Boolean { go(Sky(kid)); return true }
    }

    companion object {
        const val CARD_Y = 300f
        const val PICK_CARD_Y = 245f
        /** Below the cards and the head dot's way up to them. */
        const val LABEL_Y = 530f
        const val HINT_Y = 620f
        const val PICK_MSG_Y = 490f
        /** A new fact stays on the wall this much longer than a "Uite cum" (it is being learnt, not corrected). */
        const val TEACH_MORE_MS = 1500L
        /** Citesc propoziții: the sentence's type size (a word is [WallKit.WORD]). */
        const val SENTENCE = 64f
        /** Citesc: the word's baseline, above the picture cards. */
        const val WORD_Y = 128f
        /** A wrong answer's worked line, alone in the middle of the top band. */
        const val EXPLAIN_Y = 300f
        const val VERDICT_Y = 420f
        const val LINE_X0 = 140f
        const val LINE_X1 = 1140f
        const val LINE_Y = 260f
        /** Drumul's way after a miss: a pause, each jump of ten (or the line's tenth), each small step, then a hold. */
        const val WAY_DELAY_MS = 700L
        const val WAY_JUMP_MS = 520L
        const val WAY_STEP_MS = 320L
        const val WAY_HOLD_MS = 1800L
        const val HOP_MS = 170L
        const val COUNTDOWN_MS = 8000L
        /** The head dot: its target this far under the card, its way up, its size (design px). */
        const val REACH_GAP = 30f
        const val END_MS = 4500L
        const val HINT_AFTER_MS = 7000L
        const val ACTIVE_GAP_MS = 60_000L
        /** An exam question may be worked out on paper this long before the wall takes the child for gone. */
        const val THINK_MS = 300_000L
        /** The exam's answers: the middle of their row, the space between them. */
        const val EXAM_Y = 592f
        const val EXAM_GAP = 16f
        /** Above the letters of the answers. */
        const val WAY_END = 498f
        const val IDLE_EXIT_MS = 180_000L
        /** A screen waits this long at most past its time for a sentence to end. */
        const val MAX_WAIT_MS = 15_000L
        /** The card with the star while learning the move, and the one the ghost picks. */
        const val STAR = 0
        const val STAR_DEMO = 2
        // Silabe magnet: the picture and the slots on one line, the cards below.
        const val SLOT_Y = 178f
        const val SLOT_TEXT = 84f
        const val SLOT_PAD = 14f
        const val SLOT_MIN = 96f
        const val PICTURE = 96f
        const val BUILD_CARD_Y = 330f
        const val BUILD_MSG_Y = 520f
        // Masa: the problem's text, the step line and its cards (the figure is [Figure]'s band between them).
        const val TEXT_Y = 150f
        const val STEP_Y = 540f
        const val DESK_CARD_Y = 612f
        const val DESK_CARD = 116f
        /** The sky's cards at most: every subject a child can have (reading and word problems never together). */
        const val MAX_CARDS = 6
        /** Tabla înmulțirii's map on the end screen: its top. */
        const val MAP_Y = 330f
        /** "Care metodă?": a wide card per method, at most this wide. */
        const val WIDE_W = 350f
        const val WIDE_GAP = 16f
        const val WIDE_H = 96f
        /** The most answer cards on the wall (a maths answer: MathFacts.CHOICES). */
        const val MAX_PICK = 5
        const val DESK_STEP = 200f
        /** A word problem's number card [k] of [n], centred on the wall. */
        fun deskX(k: Int, n: Int) = Design.W / 2 + (k - (n - 1) / 2f) * DESK_STEP
        const val READ_MIN_MS = 2500L
        const val WORK_MS = 1800L
        const val RIGHT_MS = 1400L
        const val SOLVED_MS = 2600L
    }
}

/** The syllables of a reading item (Silabe magnet's parts are syllables; a letter-group word's are not). */
private object RoParts {
    fun syllables(it: Item): List<String> =
        io.github.bogdanr.polyorama.core.learn.RoWords.byWord(it.answer)?.syl ?: it.parts
}
