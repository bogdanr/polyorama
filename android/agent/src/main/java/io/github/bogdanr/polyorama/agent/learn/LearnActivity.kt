package io.github.bogdanr.polyorama.agent.learn

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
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
import io.github.bogdanr.polyorama.core.learn.Answer
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.Composer
import io.github.bogdanr.polyorama.core.learn.Explain
import io.github.bogdanr.polyorama.core.learn.Format
import io.github.bogdanr.polyorama.core.learn.Input
import io.github.bogdanr.polyorama.core.learn.Item
import io.github.bogdanr.polyorama.core.learn.MathSkill
import io.github.bogdanr.polyorama.core.learn.Recogniser
import io.github.bogdanr.polyorama.core.learn.Round
import io.github.bogdanr.polyorama.core.learn.body.Lanes
import io.github.bogdanr.polyorama.core.learn.body.Line
import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Învățăm on the wall (plan learn-v1 §1.3): who is learning → their sky → a round → its end → the sky.
 * In Romanian whatever the wall's language: the children and every question are Romanian.
 *
 * One way to play everywhere (§1.1 rule 1): walk under what you choose and jump (Kinect), or ← → OK
 * (remote); both work at once, standing still never answers. Back leaves a round (logged as left),
 * then the sky, then the screen. Each frame is guarded: a bad one is recorded and skipped, repeated
 * failures leave the screen.
 */
class LearnActivity : Activity() {
    private lateinit var view: LearnView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base, Lang.RO))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = LearnView(this, intent.getStringExtra(EXTRA_CHILD))
        setContentView(view)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_CHILD)?.let { view.forChild(it) }
    }

    override fun onResume() {
        super.onResume()
        current = this
        KeyBus.attach(this)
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

        @Volatile var current: LearnActivity? = null
            private set
    }
}

@SuppressLint("ViewConstructor")
class LearnView(private val act: Activity, private var asked: String?) : View(act) {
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
    private var lastTick = 0L
    private var activeMs = 0L
    private var rounds = 0
    private var minutesBefore = 0

    init { setBackgroundColor(Color.BLACK) }

    private val learn get() = svc?.learn

    fun resume() {
        active = true
        sfx.start()
        lastTouch = SystemClock.elapsedRealtime()
        attach()
    }

    fun pause() {
        active = false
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

    /** The first screen: the asked child's sky, else the only child's, else who is learning. */
    private fun begin() {
        val l = learn ?: return
        val kids = l.children()
        val a = asked?.let { id -> kids.firstOrNull { it.id == id } }
        asked = null
        when {
            kids.isEmpty() -> go(Empty())
            a != null -> choose(a, "web")
            kids.size == 1 -> choose(kids[0], "wall")
            else -> go(Who(kids))
        }
    }

    fun forChild(id: String) {
        val c = learn?.child(id) ?: return
        if (c.id != child?.id) choose(c, "web")
    }

    private fun choose(c: Child, source: String) {
        if (child?.id != c.id) {
            endSession()
            child = c
            activeMs = 0; rounds = 0
            minutesBefore = learn?.minutesToday(c.id) ?: 0
            learn?.sessionStart(c.id, source)
        }
        // Only the lesson's wall stays lit (owner 2026-12-09); the adult preview profile is a test and leaves the room be.
        svc?.let { if (c.preview) LessonRoom.end(it) else LessonRoom.begin(it) }
        go(Sky(c))
    }

    private fun endSession() {
        val c = child ?: return
        learn?.sessionEnd(c.id, activeMs, rounds)
        child = null
    }

    private fun go(s: Stage) {
        stage.leave()
        stage = s
        stageAt = SystemClock.elapsedRealtime()
        lanes = null; lanesFor = null; lastLane = -1
        learn?.showing(child?.id, s.name)
    }

    private fun touched(now: Long) { lastTouch = now }

    private fun minutesToday() = minutesBefore + (activeMs / 60_000).toInt()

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
        if (child != null && now - lastTouch < ACTIVE_GAP_MS && lastTick > 0) activeMs += now - lastTick
        lastTick = now
        kinect(now)
        c.save()
        c.scale(width / Design.W, height / Design.H)
        c.drawColor(Color.BLACK)
        stage.draw(c, now)
        kit.veil(c, 1 - WallKit.ease((now - stageAt) / Design.PAGE_MS.toFloat()))
        c.restore()
        // Nobody there and nothing done for a while: back to the launcher (the session ends in onPause).
        if (now - lastTouch > IDLE_EXIT_MS && body?.anyone != true) act.finish()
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
        val rest = top + REACH_PX
        val f = b.reach.frac
        meterFrac += (f - meterFrac) * 0.6f
        val y = rest - (rest - top) * meterFrac
        // The way up: a faint track from the dot to the target.
        kit.line.strokeWidth = 3f
        kit.line.color = Design.withAlpha(Design.FAINT, a)
        c.drawLine(cx, rest, cx, top, kit.line)
        // The target: a short bar under the card, lit as the head nears it.
        kit.line.strokeWidth = Design.STROKE
        kit.line.color = Design.withAlpha(Design.mix(Design.DIM, accent, meterFrac), a)
        c.drawLine(cx - 34f, top, cx + 34f, top, kit.line)
        // The head.
        kit.fill.color = Design.withAlpha(accent, a)
        c.drawCircle(cx, y, REACH_R, kit.fill)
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
        open fun leave() {}
    }

    private inner class Blank : Stage() {
        override val name = ""
        override fun draw(c: Canvas, now: Long) {}
    }

    /** No child yet: the parent page adds them. */
    private inner class Empty : Stage() {
        override val name = "empty"
        override fun draw(c: Canvas, now: Long) {
            kit.title.color = Design.TEXT
            c.drawText(context.getString(R.string.learn_empty), Design.W / 2, 300f, kit.title.also { kit.fit(it, context.getString(R.string.learn_empty), Design.TITLE, Design.W - 2 * Design.SAFE) })
            kit.title.textSize = Design.TITLE
            if (now - stageAt > 12_000) act.finish()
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
        else -> FloatArray(n) { 190f + it * 300f }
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
            glow.step(now) { it == focus }
            kit.title.color = Design.TEXT
            c.drawText(context.getString(R.string.learn_who), Design.W / 2, 110f, kit.title)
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
        val skills: List<MathSkill> = learn?.log?.read { Composer.suggest(it.kids[kid.id], kid.grade, it.dayOf(System.currentTimeMillis())) } ?: emptyList()
        val stars: List<Pair<MathSkill, String>> = learn?.log?.read { p ->
            val k = p.kids[kid.id]
            val now = System.currentTimeMillis()
            MathSkill.path(kid.grade).map { s ->
                val st = k?.skill(s.id)
                s to when {
                    st == null || st.firstTotal == 0 -> "new"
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

        override fun draw(c: Canvas, now: Long) {
            glow.step(now) { it == focus }
            // "Bună, Ana!" with the name in the child's colour.
            val hello = context.getString(R.string.learn_hello, "\u0000")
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
                kit.title.color = Design.TEXT
                c.drawText(context.getString(R.string.learn_done_today), Design.W / 2, CARD_Y + 20f, kit.title)
                kit.msg.color = Design.DIM
                c.drawText(context.getString(R.string.learn_see_you), Design.W / 2, LABEL_Y, kit.msg)
                if (now - stageAt > 10_000) act.finish()
                return
            }
            for ((i, s) in skills.withIndex()) {
                kit.card(c, centres[i], CARD_Y, accent, glow.v[i], "", lift = if (dip == i) -6f else 0f)
                icon(c, s.format, centres[i], CARD_Y, glow.v[i])
            }
            if (skills.isEmpty()) return
            val f = skills[focus]
            cardMeter(c, CARD_Y, accent)
            if (focus == 0 && ringFrom > 0 && now >= ringFrom) {
                val frac = (now - ringFrom).toFloat() / COUNTDOWN_MS
                kit.ring(c, centres[0], CARD_Y, Design.CARD / 2 + 22f, frac, accent)
                if (frac >= 1f) { ringFrom = 0; start(f); return }
            }
            kit.label.color = Design.TEXT
            c.drawText(if (focus == 0) context.getString(R.string.learn_continue) else f.title, centres[focus], LABEL_Y, kit.label)
            if (focus == 0) {
                kit.hint.color = Design.DIM
                c.drawText(f.title, centres[focus], LABEL_Y + 44f, kit.hint)
            }
            if (minutesToday() >= kid.dailyMin) {
                kit.hint.color = accent
                c.drawText(context.getString(R.string.learn_done_today), Design.W - Design.SAFE - 26f, 130f, kit.hint)
            }
        }

        private fun starX(i: Int, n: Int) = if (n <= 1) Design.W / 2 else 220f + (Design.W - 440f) * i / (n - 1)
        private fun starY(i: Int) = if (i % 2 == 0) 134f else 158f

        override fun step(dir: Int, fast: Boolean) { focusTo((focus + dir).coerceIn(0, (skills.size - 1).coerceAtLeast(0)), false) }

        override fun focusTo(k: Int, kinect: Boolean) {
            if (k == focus || k !in skills.indices) return
            focus = k
            ringFrom = 0
            sfx.focus()
        }

        override fun ok(now: Long) { if (skills.isNotEmpty() && !capped) commit(focus, Input.REMOTE, now) }

        override fun commit(k: Int, input: Input, now: Long) {
            if (k !in skills.indices || capped) return
            sfx.jump()
            start(skills[k])
        }

        private fun start(s: MathSkill) {
            val l = learn ?: return
            val firstTime = l.log.read { p -> p.kids[kid.id]?.skills?.values?.none { st -> MathSkill.of(st.id)?.format == s.format && st.firstTotal > 0 } ?: true }
            val items = l.log.read { p -> Composer.round(s, p.kids[kid.id], kid.grade, p, Rng(System.nanoTime()), System.currentTimeMillis()) }
            if (items.isEmpty()) return
            go(if (s.format == Format.WALK) Walk(kid, s, items) else Pick(kid, s, items, firstTime))
        }

        override fun back(): Boolean {
            val many = (learn?.children()?.size ?: 0) > 1
            if (many) { endSession(); go(Who(learn?.children() ?: emptyList())) } else act.finish()
            return true
        }
    }

    private fun stageAtNow() = SystemClock.elapsedRealtime()

    /** A small line icon for a format on a card: three cards (Alege) or a line with its marker (Drumul). */
    private fun icon(c: Canvas, f: Format, cx: Float, cy: Float, p: Float) {
        kit.line.strokeWidth = Design.STROKE
        kit.line.color = Design.mix(Design.DIM, CardLook.ON_LIT, p)
        val s = 0.85f + 0.15f * p
        if (f == Format.WALK) {
            c.drawLine(cx - 52f * s, cy + 14f * s, cx + 52f * s, cy + 14f * s, kit.line)
            c.drawLine(cx - 52f * s, cy + 2f * s, cx - 52f * s, cy + 26f * s, kit.line)
            c.drawLine(cx + 52f * s, cy + 2f * s, cx + 52f * s, cy + 26f * s, kit.line)
            c.drawCircle(cx + 14f * s, cy - 18f * s, 9f * s, kit.line)
            c.drawLine(cx + 14f * s, cy - 8f * s, cx + 14f * s, cy + 8f * s, kit.line)
        } else {
            for (k in -1..1) {
                val x = cx + k * 34f * s
                c.drawRoundRect(x - 13f * s, cy - 18f * s, x + 13f * s, cy + 18f * s, 7f * s, 7f * s, kit.line)
            }
        }
    }

    /** One hint line at the bottom of the top band, only after a few seconds without a move (§1.1 rule 2). */
    private fun hint(c: Canvas, now: Long, res: Int) {
        if (now - maxOf(lastTouch, stageAt) < HINT_AFTER_MS) return
        kit.hint.color = Design.DIM
        c.drawText(context.getString(res), Design.W / 2, HINT_Y, kit.hint)
    }

    private fun dotX(k: Int) = 50f + k * WallKit.DOT_PITCH + WallKit.DOT_R

    /** The round's header: the child's name and the dots. */
    private fun header(c: Canvas, kid: Child, round: Round, current: Int, flying: Int) {
        kit.name.color = Design.accent(kid.accent)
        c.drawText(kid.name, Design.SAFE, 72f, kit.name)
        kit.dots(c, dotX(0), 99f, round.size, round::mark, current, Design.accent(kid.accent), flying)
    }

    private fun log(kid: Child, skill: MathSkill, item: Item, given: String, ok: Boolean, askedAt: Long, attempt: io.github.bogdanr.polyorama.core.learn.Attempt, input: Input) {
        // A review item counts for its own skill, not the round's.
        val own = MathSkill.of(item.skill) ?: skill
        learn?.answer(Answer(System.currentTimeMillis(), kid.id, own.id, item.key, given, ok,
            SystemClock.elapsedRealtime() - askedAt, own.deadlineMs, attempt, input))
    }

    /** Alege: a question, three cards; walk under one and jump, or ← → OK. */
    private inner class Pick(val kid: Child, val skill: MathSkill, val items: List<Item>, firstTime: Boolean) : Stage() {
        override val name = "round"
        override val centres = floatArrayOf(280f, 640f, 1000f)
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
        val glow = Glow(3)
        val masteredBefore = learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false
        val calm = Calm()
        var exSolved = ""
        var exHow = ""

        override fun draw(c: Canvas, now: Long) {
            if (nextAt in 1..now) { nextAt = 0; next(now) }
            val item = items[round.step.item]
            val shown = item.shown(round.shift)
            val lit: (Int) -> Boolean = when (phase) {
                Phase.DEMO -> { k -> k == demoFocus(now) }
                Phase.TRY, Phase.ASK -> { k -> k == focus }
                Phase.RIGHT -> { k -> k == picked }
                Phase.WRONG -> { k -> item.right(shown[k]) }
            }
            glow.step(now, lit)
            val cur = if (phase == Phase.ASK || round.mark(round.step.item) != Round.Mark.MISS) round.step.item else -1
            header(c, kid, round, if (phase == Phase.DEMO || phase == Phase.TRY) -1 else cur, flying)
            // The question, or "Unde e steaua?" while learning the move.
            val q = when (phase) {
                Phase.DEMO, Phase.TRY -> context.getString(R.string.learn_where_star)
                Phase.ASK -> item.prompt
                else -> item.solved
            }
            val qa = WallKit.ease((now - shownAt) / 180f)
            if (phase == Phase.DEMO || phase == Phase.TRY) {
                kit.title.color = Design.withAlpha(Design.TEXT, qa)
                c.drawText(q, Design.W / 2, 110f, kit.title)
            } else {
                kit.question.color = Design.withAlpha(Design.TEXT, qa)
                kit.fitted(c, q, Design.W / 2, 126f, kit.question, WallKit.QUESTION, 800f)
            }
            for (k in 0..2) {
                val text = if (phase == Phase.DEMO || phase == Phase.TRY) "" else shown[k]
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
                hint(c, now, if (body?.present == true) R.string.learn_hint_pick else R.string.learn_hint_remote)
            }
            // A wrong answer: only the worked way, alone on the wall.
            val k = calm.level(now)
            if (k > 0f) {
                kit.veil(c, k)
                kit.question.color = Design.withAlpha(Design.TEXT, k)
                kit.fitted(c, exSolved, Design.W / 2, EXPLAIN_Y, kit.question, WallKit.QUESTION, Design.W - 2 * Design.SAFE)
                kit.msg.color = Design.withAlpha(Design.TEXT, k)
                kit.fitted(c, exHow, Design.W / 2, EXPLAIN_Y + 110f, kit.msg, Design.LABEL, Design.W - 2 * Design.SAFE)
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
            if (t in 400..4500) { kit.msg.color = Design.DIM; c.drawText(context.getString(R.string.learn_hint_pick), Design.W / 2, PICK_MSG_Y, kit.msg) }
            if (t > 4500) { phase = Phase.TRY; focus = -1; msg = context.getString(R.string.learn_find_star); msgStrong = false; arm() }
        }

        private fun demoFocus(now: Long) = if (now - stageAt in 2350..4000) STAR_DEMO else -1

        override fun step(dir: Int, fast: Boolean) {
            if (phase != Phase.ASK && phase != Phase.TRY) return
            focusTo(if (focus < 0) 1 else (focus + dir).coerceIn(0, 2), false)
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
            if (focus < 0) focusTo(1, false) else commit(focus, Input.REMOTE, now)
        }

        override fun commit(k: Int, input: Input, now: Long) {
            when (phase) {
                Phase.TRY -> {
                    if (k == STAR) {
                        picked = k; pickedAt = now; sfx.right()
                        phase = Phase.RIGHT
                        nextAt = now + 800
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
            log(kid, skill, item, given, ok, askedAt, round.attempt, input)
            picked = k; pickedAt = now; shownAt = now
            when (round.answer(ok)) {
                Round.Outcome.POINT -> { msg = ""; cometFrom = k; cometAt = now; flying = round.step.item; sfx.right(); nextAt = now + 1100 }
                Round.Outcome.RIGHT_AGAIN -> { msg = context.getString(R.string.learn_exact); msgStrong = true; sfx.right(); nextAt = now + 1600 }
                Round.Outcome.LEARNED -> { msg = context.getString(R.string.learn_know_now); msgStrong = true; sfx.right(); nextAt = now + 1600 }
                Round.Outcome.MODEL, Round.Outcome.SHOWN -> {
                    msg = ""
                    exSolved = item.solved
                    exHow = context.getString(R.string.learn_how, item.how)
                    calm.start(now)
                    sfx.look()
                    nextAt = now + Explain.ms(skill.format, item)
                }
            }
            phase = if (ok) Phase.RIGHT else Phase.WRONG
        }

        private fun next(now: Long) {
            if (round.shown == null) {
                // The end of the try: the real questions begin.
                phase = Phase.ASK; picked = -1; msg = ""; focus = -1; askedAt = now; shownAt = now; firstMove = 0; arm()
                return
            }
            calm.end(now)
            val again = round.advance()
            if (!again) { finishRound(); return }
            phase = Phase.ASK; picked = -1; focus = -1; askedAt = now; shownAt = now; firstMove = 0
            msg = if (round.stage == Round.Stage.AGAIN) context.getString(R.string.learn_your_turn) else ""
            msgStrong = false
            arm()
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

    private enum class Phase { DEMO, TRY, ASK, RIGHT, WRONG }

    /** Drumul: a number at the top, the line below; walk to where it belongs and jump, or ← → OK. */
    private inner class Walk(val kid: Child, val skill: MathSkill, val items: List<Item>) : Stage() {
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

        fun xOf(v: Number) = LINE_X0 + (LINE_X1 - LINE_X0) * (v.toFloat() - spec.lo) / (spec.hi - spec.lo)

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
            if (nextAt in 1..now) { nextAt = 0; next(now) }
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
            c.drawText(if (spec.hi >= 10_000) String.format(java.util.Locale.US, "%,d", spec.hi).replace(',', '\u2009') else "${spec.hi}", LINE_X1, LINE_Y + 62f, kit.small)
            val at = if (guess >= 0) guess else value
            shownValue += (at - shownValue) * 0.35f
            if (guess >= 0) {
                // The truth: its tick and number, and the gap from the jump.
                val tx = xOf(spec.target)
                kit.fill.color = accent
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
            verdict = context.getString(when {
                out == Round.Outcome.LEARNED -> R.string.learn_know_now
                err <= (s.hi - s.lo) / 50 -> R.string.learn_line_exact
                ok -> R.string.learn_line_near
                else -> R.string.learn_line_where
            })
            how = if (ok) "" else item.how
            if (ok) sfx.right() else { sfx.look(); calm.start(now) }
            nextAt = now + if (ok) 2000 else Explain.ms(skill.format, item)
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
            guess = -1; verdict = ""; how = ""; askedAt = now; shownAt = now; moved = false
        }

        override fun back(): Boolean {
            learn?.roundEnd(kid.id, skill.id, round.points, round.pos, false)
            go(Sky(kid))
            return true
        }
    }

    /** The end of a round: the points, what was learnt, then the sky again. */
    private inner class End(val kid: Child, val skill: MathSkill, val round: Round, val items: List<Item>, masteredBefore: Boolean) : Stage() {
        override val name = "end"
        val newStar = !masteredBefore && (learn?.log?.read { it.kids[kid.id]?.skill(skill.id)?.mastered == true } ?: false)
        val points = run {
            val n = round.points
            when {
                n == round.size -> context.getString(R.string.learn_all_first)
                n == 0 -> context.getString(R.string.learn_round_done)
                n == 1 -> context.getString(R.string.learn_point_one, round.size)
                else -> context.getString(R.string.learn_points, n, round.size)
            }
        }
        val line = run {
            val and = context.getString(R.string.learn_and)
            fun join(xs: List<String>) = if (xs.size < 2) xs.joinToString("") else xs.dropLast(1).joinToString(", ") + and + xs.last()
            val walk = skill.format == Format.WALK
            when {
                round.learned.isNotEmpty() && walk -> context.getString(
                    if (round.learned.size == 1) R.string.learn_know_where_one else R.string.learn_know_where_many,
                    join(round.learned.map { items[it].prompt }))
                round.learned.isNotEmpty() -> context.getString(R.string.learn_learned, join(round.learned.map { items[it].solved }))
                round.later.isNotEmpty() -> context.getString(
                    if (round.later.size == 1) R.string.learn_later_one else R.string.learn_later_many,
                    join(round.later.map { items[it].prompt }))
                else -> ""
            }
        }

        override fun draw(c: Canvas, now: Long) {
            header(c, kid, round, -1, -1)
            kit.title.color = Design.TEXT
            c.drawText(if (newStar) context.getString(R.string.learn_new_star) else points, Design.W / 2, 220f, kit.title)
            val sub = if (newStar) skill.title else line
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
            if (now - stageAt > END_MS) go(Sky(kid))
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
        /** A wrong answer's worked line, alone in the middle of the top band. */
        const val EXPLAIN_Y = 300f
        const val VERDICT_Y = 420f
        const val LINE_X0 = 140f
        const val LINE_X1 = 1140f
        const val LINE_Y = 260f
        const val HOP_MS = 170L
        const val COUNTDOWN_MS = 8000L
        /** The head dot: its target this far under the card, its way up, its size (design px). */
        const val REACH_GAP = 30f
        const val REACH_PX = 60f
        const val REACH_R = 12f
        const val END_MS = 4500L
        const val HINT_AFTER_MS = 7000L
        const val ACTIVE_GAP_MS = 60_000L
        const val IDLE_EXIT_MS = 180_000L
        /** The card with the star while learning the move, and the one the ghost picks. */
        const val STAR = 0
        const val STAR_DEMO = 2
    }
}
