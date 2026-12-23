package io.github.bogdanr.polyorama.agent.sport

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.agent.launcher.Lang
import io.github.bogdanr.polyorama.agent.learn.WallKit
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.Pack
import io.github.bogdanr.polyorama.core.learn.Release
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.sport.ArmSignal
import io.github.bogdanr.polyorama.core.sport.CoachFigure
import io.github.bogdanr.polyorama.core.sport.CoachMoves
import io.github.bogdanr.polyorama.core.sport.DoneSet
import io.github.bogdanr.polyorama.core.sport.Counter
import io.github.bogdanr.polyorama.core.sport.Exercise
import io.github.bogdanr.polyorama.core.sport.Gear
import io.github.bogdanr.polyorama.core.sport.Group
import io.github.bogdanr.polyorama.core.sport.JumpMeter
import io.github.bogdanr.polyorama.core.sport.Level
import io.github.bogdanr.polyorama.core.sport.Load
import io.github.bogdanr.polyorama.core.sport.Mode
import io.github.bogdanr.polyorama.core.sport.Plan
import io.github.bogdanr.polyorama.core.sport.Programme
import io.github.bogdanr.polyorama.core.sport.RepCounter
import io.github.bogdanr.polyorama.core.sport.RepSum
import io.github.bogdanr.polyorama.core.sport.Reserve
import io.github.bogdanr.polyorama.core.sport.SpeedModel
import io.github.bogdanr.polyorama.core.sport.SportAdult
import io.github.bogdanr.polyorama.core.sport.SportRec
import io.github.bogdanr.polyorama.core.sport.SportState
import io.github.bogdanr.polyorama.core.sport.Step
import io.github.bogdanr.polyorama.core.sport.Who
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Sport on the Kinect's wall (plan sport-v1): who trains → today → the jumps → the sets, with the stick man showing
 * the move and then moving with the person → how it was → the end. The remote does everything the body does; standing
 * still never answers.
 */
class SportActivity : Activity() {
    private lateinit var view: SportView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base, Lang.RO))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = SportView(this, intent.getStringExtra(EXTRA_WHO)) { finish() }
        setContentView(view)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_WHO)?.let { view.ask(it) }
    }

    override fun onResume() {
        super.onResume()
        current = this
        KeyBus.attach(this)
        // The room's remote is heard by every wall: while this screen is in front its keys are Sport's, never the menu's under it
        // (2026-12-23: the arrows went to another wall and OK started things while somebody was choosing an exercise).
        AgentService.instance?.cluster?.let { it.quietTarget(it.prefs.wall); it.setOverlay(Overlay.EXTERNAL) }
        view.resume()
        view.postInvalidateOnAnimation()
    }

    override fun onPause() {
        view.pause()
        KeyBus.detach(this)
        if (current === this) current = null
        showing = null to ""
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = view.key(keyCode, event) || super.onKeyDown(keyCode, event)

    companion object {
        const val EXTRA_WHO = "who"

        @Volatile var current: SportActivity? = null
            private set
        /** Who is on the wall and on which screen, for the phone's page. */
        @Volatile var showing: Pair<String?, String> = null to ""
    }
}

@SuppressLint("ViewConstructor")
class SportView(ctx: Context, private var asked: String?, private val exit: () -> Unit) : View(ctx) {
    private val kit = WallKit()
    private val fig = CoachFigure()
    private val sfx = SportSfx()
    /** The voice speaks Romanian (fono's `language: ro`), whatever the wall's texts are in. */
    private val ro = L10n.wrap(ctx, Lang.RO)
    private val number = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); color = Design.TEXT
    }
    private val path = Path()

    private var svc: AgentService? = null
    /** A picture's made-up people ([shot]). */
    private var family: List<Who> = emptyList()
    private var body: SportBody? = null
    private var active = false
    private var failures = 0
    private var stage: Stage = Blank()
    private var stageAt = 0L
    /** A key, a repetition, someone moving: the idle exit counts from here. */
    private var touchedAt = 0L
    /** What the feed thread saw, handled on the drawing thread. */
    private val fromBody = ConcurrentLinkedQueue<Any>()

    /** The voice only repeats what is written: it may be late, not heard, or not there (owner 2026-12-23). */
    private var voiceOn = false
    private var pictured = false

    // ---- the session -------------------------------------------------------------------------------

    private var who: Who? = null
    private var before = SportState(emptyList())
    private var plan: Plan? = null
    private var steps: List<Step> = emptyList()
    private var at = -1
    private var session = 0L
    private var begun = false
    private var activeFrom = 0L
    private val chosen = HashMap<Group, Level>()
    /** The exercise he picked to begin with. */
    private var first: Group? = null
    private var gear = Gear()
    private val done = ArrayList<DoneSet>()
    private val jumps = ArrayList<Int>()
    /** The set just done, kept until the count can no longer be corrected. */
    private var pending: DoneSet? = null
    /** About how many more he had in him after that set, from how it slowed down; NaN = not known. */
    private var pendingLeft = Float.NaN

    private val accent get() = who?.let { Design.accent(it.accent) } ?: Design.TEXT
    private val statureM get() = (body?.knownCm?.takeIf { !it.isNaN() } ?: who?.heightCm(System.currentTimeMillis())?.toFloat() ?: 170f) / 100f

    init { setBackgroundColor(Color.BLACK) }

    fun resume() { active = true; touchedAt = now(); sfx.start(); attach() }

    fun pause() {
        active = false
        endSession(0)
        svc?.learn?.voice?.stop()
        body?.stop(); body = null
        sfx.stop()
        svc?.sport?.publish()
        svc = null
    }

    fun ask(id: String) { if (svc == null) asked = id else svc?.sport?.person(id)?.let { if (it.id != who?.id) { endSession(0); choose(it) } } }

    private fun now() = SystemClock.elapsedRealtime()

    private fun attach(): AgentService? {
        svc?.let { return it }
        if (!active) return null
        val s = AgentService.instance ?: return null
        svc = s
        body = SportBody(s).also { it.start() }
        voiceOn = s.learn.releases().state(Pack.VOICE) == Release.RELEASED
        val a = asked; asked = null
        val p = s.sport.person(a)
        if (p != null) choose(p) else go(Pick(null))
        return s
    }

    /** [w] trains now; a session they left less than [RESUME_MS] ago goes on where it stopped. */
    private fun choose(w: Who) {
        val s = svc ?: return
        val nowMs = System.currentTimeMillis()
        who = w
        done.clear(); jumps.clear(); chosen.clear(); pending = null; begun = false; at = -1; first = null
        voiceOn = w is Who.Adult || s.learn.releases().state(Pack.VOICE) == Release.RELEASED
        val b = body
        b?.choose(w.heightCm(nowMs)?.toFloat() ?: Float.NaN)
        val all = s.sport.state(w)
        before = all
        gear = s.sport.gear()
        session = nowMs
        activeFrom = now()
        if (!w.trains) {
            plan = Programme.play((w as? Who.Kid)?.c?.grade).also { steps = it.steps }
            go(Today())
            return
        }
        val open = all.sessions.lastOrNull()?.takeIf { nowMs - it.endMs < RESUME_MS && it.mode != Mode.PLAY }
        if (open != null) {
            val was = SportState(all.sessions.dropLast(1))
            // The weights he had in his hands, also those changed on the way.
            (open.picks + open.sets.filter { it.index >= 0 }.map { it.level }).forEach { chosen[it.ex.group] = it }
            val p = Programme.plan(was, open.id, gear, open.jumpMm, chosen)
            val rest = p.steps.filter { st -> st is Step.Work && open.sets.none { it.ex == st.ex && it.index == st.index && it.side == st.side } }
            if (rest.isNotEmpty() && open.sets.isNotEmpty()) {
                before = was; plan = p; steps = rest; session = open.id; begun = true
                done += open.sets; jumps += open.jumpsMm
                AgentLog.add("sport: the session goes on (${rest.size} sets left)")
                go(Today())
                return
            }
            chosen.clear()
        }
        replan(0)
        go(Today())
    }

    private fun replan(jumpMm: Int) {
        plan = Programme.plan(before, System.currentTimeMillis(), gear, jumpMm, chosen).from(first).also { steps = it.steps }
        ahead()
    }

    /** The session's sentences recorded while he looks at it: fono takes one to three seconds for each, and a late one is skipped. */
    private fun ahead() {
        if (!voiceOn) return
        val l = LinkedHashSet<String>()
        l += roStr(R.string.sport_hop); l += roStr(R.string.sport_jumps_test)
        for (st in steps) if (st is Step.Work) {
            l += roStr(nameOf(st.ex)) + "."; l += roStr(cueOf(st.ex)); l += roStr(R.string.sport_next_is, roStr(nameOf(st.ex)).lowercase())
            if (st.max && st.side == 0) { l += roStr(if (st.ex.stopShort) R.string.sport_go_max_short else R.string.sport_go_max); if (st.goal > 0) l += roStr(R.string.sport_goal_is, st.goal) }
            if (st.side == 1) l += roStr(R.string.sport_other_leg)
        }
        l += roStr(R.string.sport_three_more); l += roStr(R.string.sport_last_one); l += roStr(R.string.sport_lost)
        svc?.learn?.voice?.prefetch(l)
    }

    /** Nothing is written before something was done, and nothing at all for a guest. */
    private fun write(make: (seq: Long, id: String) -> SportRec) {
        val w = who ?: return
        val s = svc ?: return
        if (!w.kept) return
        if (!begun) {
            begun = true
            // Measured now, at work in front of the wall, not when a name was picked from wherever the remote was.
            // The tallest he was seen: crouched, or under another number, he reads up to 27 cm less.
            body?.takeIf { it.present(now()) }?.let { b -> listOf(b.statureCm, b.knownCm).filter { !it.isNaN() }.maxOrNull() }?.let { s.sport.confirmHeight(w, it.roundToInt()) }
            s.sport.log.add { SportRec.Begin(it, System.currentTimeMillis(), w.id, session, plan?.mode ?: Mode.PLAY) }
            for (e in chosen.values) s.sport.log.add { SportRec.Pick(it, System.currentTimeMillis(), w.id, session, e) }
        }
        s.sport.log.add { make(it, w.id) }
    }

    /** The set waiting for its last correction goes into the log. */
    private fun flush() {
        val d = pending ?: return
        pending = null
        if (d.reps <= 0) return
        done += d
        write { q, id -> SportRec.Did(q, System.currentTimeMillis(), id, session, d) }
    }

    private fun endSession(effort: Int) {
        flush()
        if (begun) write { q, id -> SportRec.End(q, System.currentTimeMillis(), id, session, effort, now() - activeFrom) }
        begun = false
        who = null
        body?.release()
    }

    private fun next() {
        at++
        val st = steps.getOrNull(at)
        go(when (st) {
            is Step.Jumps -> Jumps(st)
            is Step.Work -> Work(st)
            null -> { flush(); if (who?.trains == true && done.isNotEmpty()) Effort() else End(0) }
        })
    }

    private fun go(s: Stage) {
        stage.leave()
        stage = s
        stageAt = now()
        fromBody.clear()
        body?.let { it.onHead = null; it.arms = null; it.raw = false; it.low = false; it.strict = false }
        SportActivity.showing = who?.id to s.name
        svc?.sport?.publish()
        s.enter()
    }

    // ---- voice ------------------------------------------------------------------------------------

    private fun say(line: String) { if (voiceOn && line.isNotEmpty()) svc?.learn?.voice?.say(line) }
    private fun then(line: String) { if (voiceOn && line.isNotEmpty()) svc?.learn?.voice?.then(line) }
    private fun roStr(res: Int, vararg a: Any): String = ro.getString(res, *a)
    private fun str(res: Int, vararg a: Any): String = context.getString(res, *a)
    private val saying get() = voiceOn && (svc?.learn?.voice?.busyUntil ?: 0L) > now()

    // ---- frames -----------------------------------------------------------------------------------

    override fun onDraw(c: Canvas) {
        if (!active) return
        try {
            attach()
            frame(c)
            failures = 0
        } catch (e: Exception) {
            CrashLog.caught("sport screen", e)
            if (++failures >= 5) { exit(); return }
        }
        postInvalidateOnAnimation()
    }

    private fun frame(c: Canvas) {
        val now = now()
        while (true) stage.body(fromBody.poll() ?: break, now)
        c.save()
        c.scale(width / Design.W, height / Design.H)
        c.drawColor(Color.BLACK)
        stage.draw(c, now)
        if (stage.eye) eye(c, now)
        kit.veil(c, 1 - WallKit.ease((now - stageAt) / Design.PAGE_MS.toFloat()))
        c.restore()
        if (now - touchedAt > IDLE_MS && body?.present(now) != true) exit()
    }

    private fun touched() { touchedAt = now(); svc?.lamp?.touch("sport") }

    fun key(code: Int, e: KeyEvent): Boolean {
        touched()
        val now = now()
        val st = stage
        return when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { st.side(-1); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { st.side(1); true }
            KeyEvent.KEYCODE_DPAD_UP -> { st.updown(1); true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { st.updown(-1); true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (e.repeatCount == 0) body.let { b -> if (b != null && b.stranger && st.eye) { b.accept(); sfx.ready() } else st.ok(now) }
                true
            }
            KeyEvent.KEYCODE_BACK -> st.back()
            else -> false
        }
    }

    private abstract inner class Stage {
        abstract val name: String
        /** Does the wall show what the camera sees here? */
        open val eye get() = true
        abstract fun draw(c: Canvas, now: Long)
        open fun enter() {}
        open fun leave() {}
        open fun side(d: Int) {}
        open fun updown(d: Int) {}
        open fun ok(now: Long) {}
        open fun back(): Boolean = false
        /** Not seeing him now is worth saying. */
        open fun needsHim(now: Long) = true
        open fun body(e: Any, now: Long) {}
    }

    private inner class Blank : Stage() {
        override val name = ""
        override fun draw(c: Canvas, now: Long) {}
    }

    // ---- parts ------------------------------------------------------------------------------------

    private val eyeBox = RectF()

    /** The camera's own picture, small: him as it sees him, and in words whether it does. Whoever stands badly sees it at once. */
    private fun eye(c: Canvas, now: Long) {
        val b = body
        if (b == null && !pictured) return
        // Resting he may go for his weights or a glass of water: only the last seconds need him.
        val here = (b?.present(now) ?: true) || !stage.needsHim(now)
        if (b != null && !b.present(now) && here) return
        val w = 144f; val h = 108f; val x0 = Design.W - Design.SAFE - w; val y0 = Design.SAFE - 12f
        fun shape(u: IntArray, v: IntArray, me: Boolean, flip: Boolean) {
            path.rewind()
            for (i in u.indices) { val x = x0 + (if (flip) 640 - u[i] else u[i]) / 640f * w; val y = y0 + v[i] / 480f * h; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            path.close()
            kit.fill.color = if (me) (if (who == null) Design.TEXT else accent) else Design.DIM
            c.drawPath(path, kit.fill)
        }
        if (b != null) b.shapes(now, ::shape) else shape(MAN_U, MAN_V, true, false)
        eyeBox.set(x0, y0, x0 + w, y0 + h)
        kit.line.strokeWidth = 3f; kit.line.color = if (here) Design.DIM else Design.ALERT
        c.drawRoundRect(eyeBox, 14f, 14f, kit.line)
        kit.hint.color = if (here) Design.TEXT else Design.ALERT
        kit.fitted(c, str(if (b?.stranger == true) R.string.sport_eye_other else if (!here) R.string.sport_eye_no else if (b?.cutTop == true) R.string.sport_eye_back else R.string.sport_eye_yes), minOf(x0 + w / 2, Design.W - 30f - (w + 60f) / 2), y0 + h + 32f, kit.hint, Design.BODY, w + 60f)
    }

    /** What the remote does here, along the bottom: 'h' ◀ ▶, 'v' ▲ ▼, 'o' OK, 'b' Back, each with its words. */
    private fun keys(c: Canvas, vararg k: Pair<Char, Int>) {
        val p = kit.small
        p.textAlign = Paint.Align.LEFT; p.textSize = Design.BODY; p.color = Design.TEXT
        val signs = k.map { (s, _) -> when (s) { 'o' -> "OK"; 'b' -> str(R.string.sport_key_back); else -> "" } }
        val words = k.map { str(it.second) }
        fun sign(i: Int) = if (signs[i].isEmpty()) 52f else p.measureText(signs[i]) + 28f
        var x = 640f - (k.indices.sumOf { (sign(it) + 14f + p.measureText(words[it])).toDouble() }.toFloat() + 56f * (k.size - 1)) / 2
        for (i in k.indices) {
            val w = sign(i)
            kit.line.strokeWidth = 3f; kit.line.color = Design.TEXT
            when (k[i].first) {
                'h' -> for (d in intArrayOf(-1, 1)) { val ax = x + 26f + d * 12f; c.drawLine(ax, KEYS_Y - 19f, ax + d * 9f, KEYS_Y - 10f, kit.line); c.drawLine(ax + d * 9f, KEYS_Y - 10f, ax, KEYS_Y - 1f, kit.line) }
                'v' -> for (d in intArrayOf(-1, 1)) { val ax = x + 26f + d * 13f; c.drawLine(ax - 9f, KEYS_Y - 10f - d * 5f, ax, KEYS_Y - 10f + d * 5f, kit.line); c.drawLine(ax, KEYS_Y - 10f + d * 5f, ax + 9f, KEYS_Y - 10f - d * 5f, kit.line) }
                else -> { eyeBox.set(x, KEYS_Y - 30f, x + w, KEYS_Y + 9f); c.drawRoundRect(eyeBox, 10f, 10f, kit.line); c.drawText(signs[i], x + 14f, KEYS_Y, p) }
            }
            c.drawText(words[i], x + w + 14f, KEYS_Y, p)
            x += w + 14f + p.measureText(words[i]) + 56f
        }
        p.textAlign = Paint.Align.CENTER; p.textSize = Design.LABEL
    }

    /** The top left: what this screen is, and a word on it. */
    private fun heading(c: Canvas, s: String, more: String, color: Int = accent) {
        kit.titleLeft.color = color
        kit.fitted(c, s, Design.SAFE, 92f, kit.titleLeft, Design.TITLE, 940f)
        kit.small.color = Design.TEXT; kit.small.textAlign = Paint.Align.LEFT
        kit.fitted(c, more, Design.SAFE, 142f, kit.small, Design.LABEL, 940f)
        kit.small.textAlign = Paint.Align.CENTER
    }

    /** [s] in lines around [x] from [y] down, at most [max] wide. */
    private fun lines(c: Canvas, s: String, x: Float, y: Float, max: Float, color: Int = Design.TEXT) {
        kit.msg.textSize = 32f; kit.msg.color = color
        for ((i, l) in kit.wrap(kit.msg, s, max).withIndex()) c.drawText(l, x, y + i * 40f, kit.msg)
        kit.msg.textSize = Design.LABEL
    }

    /** Paints the stick man: white, the far side dimmer, what works in the person's colour. */
    private inner class Painter : CoachFigure.Sink {
        var c: Canvas? = null
        var x = 0f; var ground = 0f; var u = 0f; var alpha = 1f; var d = 1f
        private val p = Path()

        private fun outline(q: FloatArray, n: Int, closed: Boolean) {
            p.rewind()
            p.moveTo(x + d * q[0] * u, ground - q[1] * u)
            for (i in 1 until n) p.lineTo(x + d * q[2 * i] * u, ground - q[2 * i + 1] * u)
            if (closed) p.close()
        }

        private fun color(ink: CoachFigure.Ink, shade: Float, work: Float) = if (ink == CoachFigure.Ink.GAP) Design.BLACK else Design.mix(Design.BLACK, when (ink) {
            CoachFigure.Ink.BODY -> if (work > 0f) Design.mix(Design.TEXT, accent, 0.85f * work) else Design.TEXT
            CoachFigure.Ink.JOINT -> accent
            CoachFigure.Ink.WEIGHT -> WEIGHT
            else -> Design.DIM
        }, shade * alpha)

        override fun fill(p: FloatArray, n: Int, ink: CoachFigure.Ink, shade: Float, work: Float) {
            outline(p, n, true)
            kit.fill.color = color(ink, shade, work)
            c?.drawPath(this.p, kit.fill)
        }

        override fun stroke(p: FloatArray, n: Int, closed: Boolean, w: Float, ink: CoachFigure.Ink, shade: Float, work: Float) {
            outline(p, n, closed)
            kit.line.strokeWidth = maxOf(3f, w * u); kit.line.color = color(ink, shade, work)
            c?.drawPath(this.p, kit.line)
        }

        override fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, ink: CoachFigure.Ink) {
            kit.line.strokeWidth = maxOf(3f, w * u)
            kit.line.color = Design.mix(Design.BLACK, when (ink) {
                CoachFigure.Ink.BAND -> accent
                CoachFigure.Ink.PATH -> Design.mix(Design.BLACK, accent, 0.6f)
                CoachFigure.Ink.FLOOR -> Design.FAINT
                else -> Design.DIM
            }, alpha)
            c?.drawLine(x + d * x1 * u, ground - y1 * u, x + d * x2 * u, ground - y2 * u, kit.line)
        }
    }

    private val painter = Painter()

    /** The figure as posed, seen from [look], the middle of its mat at [x], the floor at [ground], [u] px tall; [flip]: the other leg. */
    private fun figure(c: Canvas, look: Float, x: Float, ground: Float, u: Float, alpha: Float = 1f, flip: Boolean = false) {
        painter.c = c; painter.x = x; painter.ground = ground; painter.u = u; painter.alpha = alpha; painter.d = if (flip) -1f else 1f
        fig.draw(painter, look)
        painter.c = null
    }

    /** Poses the figure showing [lv] at [t] ms: with [entry], first how he takes his place (and his weights). Returns where to look from. */
    private fun demo(lv: Level, t: Long, entry: Boolean = false): Float =
        CoachMoves.show(fig, lv.ex, t.coerceAtLeast(0) / 1000f, entry, lv.ex.load == Load.VEST && lv.kg > 0f)

    /** "2 × 10 kg" as this wall writes numbers. */
    private fun kg(lv: Level) = lv.text(comma = L10n.locale(context).language == "ro")

    /** "zece kilograme" for the voice: 1 un kilogram, 19 kilograme, 20 de kilograme. */
    private fun kilos(v: Float): String {
        val n = v.toInt()
        return when {
            v != n.toFloat() -> Gear.num(v).replace('.', ',') + " kilograme"
            n == 1 -> "un kilogram"
            n % 100 in 1..19 -> "$n kilograme"
            else -> "$n de kilograme"
        }
    }

    /** What to pick up for [lv], said; "" = nothing. */
    private fun fetch(lv: Level): String = if (lv.kg <= 0f) "" else roStr(when (lv.ex.load) {
        Load.ONE -> if (gear.adjust) R.string.sport_set_one else R.string.sport_take_one
        Load.PAIR -> if (gear.adjust) R.string.sport_set_pair else R.string.sport_take_pair
        Load.BAR -> R.string.sport_take_bar
        else -> R.string.sport_take_vest
    }, kilos(lv.each))

    /**
     * A set as a mountain ridge: a peak per repetition, as high as it was deep and fast, so tiredness shows as the
     * ridge coming down. [live] 0..1: the repetition under way.
     */
    private fun ridge(c: Canvas, reps: List<RepSum>, slots: Int, x0: Float, x1: Float, base: Float, h: Float, color: Int, width: Float, live: Float = 0f) {
        if (reps.isEmpty() && live <= 0.02f) return
        val w = (x1 - x0) / slots
        val best = reps.take(3).maxOfOrNull { it.speedCms }?.takeIf { it > 0 }
        fun peak(r: RepSum) = h * (r.depthPct / 100f).coerceIn(0.3f, 1.15f) * (0.35f + 0.65f * (if (best == null || r.speedCms <= 0) 1f else (r.speedCms / best.toFloat()).coerceAtMost(1.1f)))
        path.rewind()
        path.moveTo(x0, base)
        for ((i, r) in reps.withIndex()) {
            val p = peak(r)
            // Each peak leans a little, now one way and now the other, as mountains do.
            path.lineTo(x0 + (i + if (i % 2 == 0) 0.44f else 0.56f) * w, base - p)
            val n = reps.getOrNull(i + 1)?.let { peak(it) }
            path.lineTo(x0 + (i + 1f) * w, base - if (n == null) 0f else (0.34f + 0.1f * (i * 7 % 3)) * minOf(p, n))
        }
        val px = x0 + (reps.size + 0.5f) * w
        val py = base - h * live.coerceAtMost(1.15f)
        if (live > 0.02f) path.lineTo(px, py)
        if (width > 4f && reps.isNotEmpty() && live <= 0.02f) { kit.fill.color = Design.mix(Design.BLACK, color, 0.16f); c.drawPath(path, kit.fill) }
        kit.line.strokeWidth = width
        kit.line.color = color
        c.drawPath(path, kit.line)
        if (live > 0.02f) { kit.fill.color = color; c.drawCircle(px, py, 9f, kit.fill) }
    }

    private fun centred(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = Design.TEXT, max: Float = Design.W - 2 * Design.SAFE) {
        kit.title.color = color
        kit.fitted(c, s, x, y, kit.title, size, max)
        kit.title.textSize = Design.TITLE
    }

    private fun big(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = Design.TEXT) {
        number.textSize = size; number.color = color
        c.drawText(s, x, y, number)
    }

    private fun chevron(c: Canvas, x: Float, y: Float, up: Boolean, on: Boolean) {
        val d = if (up) -1f else 1f
        kit.line.strokeWidth = Design.STROKE; kit.line.color = if (on) Design.TEXT else Design.FAINT
        c.drawLine(x - 18f, y - d * 7f, x, y + d * 7f, kit.line); c.drawLine(x, y + d * 7f, x + 18f, y - d * 7f, kit.line)
    }

    /**
     * Choosing with the body: walk under a card and stay there. It answers only after a move from where the person
     * stood when the question came, so somebody catching their breath never answers by accident.
     */
    private inner class Lanes(val centres: FloatArray, val dwellMs: Float = DWELL_MS) {
        private var first = -1
        private var lane = -1
        private var since = 0L
        /** Moved to another card (its index), or -1. */
        var moved = -1
            private set
        var frac = 0f
            private set

        fun step(now: Long): Boolean {
            moved = -1; frac = 0f
            val x = body?.px() ?: Float.NaN
            if (x.isNaN()) { since = now; return false }
            var k = centres.indices.minByOrNull { abs(centres[it] - x) } ?: return false
            // A step past the middle, not a sway around it.
            if (lane >= 0 && k != lane && abs(centres[lane] - x) - abs(centres[k] - x) < 40f) k = lane
            if (first < 0) { first = k; lane = k; since = now; return false }
            if (k != lane) { lane = k; since = now; moved = k; first = -2; touched() }
            if (first != -2) return false
            frac = ((now - since - 400) / dwellMs).coerceIn(0f, 1f)
            return frac >= 1f
        }
    }

    /**
     * Choosing as in the lessons (owner 2026-12-23): walk under a card, and jump to choose it. Standing still only lights
     * the card. The remote's word stays until the person walks to another card.
     */
    private inner class Hop(val centres: FloatArray) {
        private var ln: io.github.bogdanr.polyorama.core.learn.body.Lanes? = null
        private var keyed = false
        private var up = 0f
        private var shown = 0f
        /** Came under another card (its index), or -1. */
        var moved = -1
            private set
        /** ...and from another one, not on coming into view. */
        var walked = false
            private set
        val at get() = if (keyed) -1 else if (body == null && pictured) 1.coerceAtMost(centres.size - 1) else ln?.focus ?: -1

        fun key() { keyed = true }

        /** The card jumped at, or -1. */
        fun step(now: Long): Int {
            moved = -1
            val b = body ?: return -1
            val x = b.px()
            if (x.isNaN()) { ln?.lost(); b.jumped(); return -1 }
            val m = b.pxPerM
            val l = ln ?: io.github.bogdanr.polyorama.core.learn.body.Lanes(FloatArray(centres.size - 1) { (centres[it] + centres[it + 1]) / 2 / m }).also { ln = it; it.arm(now) }
            val was = l.focus
            l.move(x / m, b.crouching, now)
            walked = was >= 0 && l.focus != was
            if (l.focus != was) { if (walked) keyed = false; if (!keyed) moved = l.focus; touched() }
            val t = b.jumped()
            return if (t > 0 && !keyed) l.reach(t) else -1
        }

        /** The dot of their head, climbing to the bar at [top] under the card at [x]. */
        fun meter(c: Canvas, x: Float, top: Float, col: Int, now: Long) {
            val f = body?.rise ?: if (pictured) 0.3f else Float.NaN
            if (at < 0 || f.isNaN() || body != null && ln?.ready(now) != true) { shown = 0f; up = 0f; return }
            shown = if (body == null) 1f else minOf(1f, shown + 0.12f)
            up += (f - up) * (if (body == null) 1f else 0.6f)
            kit.reach(c, x, top, col, WallKit.ease(shown), up)
        }
    }

    private fun spread(n: Int): FloatArray {
        if (n == 1) return floatArrayOf(640f)
        val step = minOf(236f, (Design.W - 2 * (Design.SAFE + 96f)) / (n - 1))
        return FloatArray(n) { 640f + (it - (n - 1) / 2f) * step }
    }

    // ---- who --------------------------------------------------------------------------------------

    /**
     * Who trains. The wall proposes by height and shows the name filling; only when it is sure does it go on by
     * itself, otherwise it waits. [reassign]: at the end, the session goes to the person picked.
     */
    private inner class Pick(val reassign: (() -> Unit)?) : Stage() {
        override val name = "who"
        private val all: List<Who?> = (svc?.sport?.people() ?: family).let { p ->
            p + (if (reassign == null) listOf(Who.Guest(str(R.string.sport_guest))) else emptyList()) + listOf(null)
        }
        private val shown = minOf(5, all.size)
        private var focus = 0
        /** The first card shown: the row moves only when the choice leaves it, so a card stays above who stands under it. */
        private var first = 0
        private val centres = spread(shown)
        private val hop = Hop(centres)
        private var guessed = false
        private var ringFrom = 0L
        private var keyed = false
        private var hinted = false

        override fun enter() {
            body?.release()
            say(roStr(if (reassign == null) R.string.sport_who else R.string.sport_who_really))
        }

        override fun draw(c: Canvas, now: Long) {
            val b = body
            if (reassign == null && !guessed && !keyed && b != null && !b.statureCm.isNaN() && now - stageAt > 900) {
                guessed = true
                val g = Who.guess(b.statureCm.toDouble(), all.filterNotNull(), System.currentTimeMillis())
                g.best?.let { w -> focusTo(all.indexOfFirst { it?.id == w.id }); if (g.sure) ringFrom = now }
            }
            val from = first
            val hopped = hop.step(now)
            if (hopped >= 0) { pick(all[from + hopped]); return }
            // Being recognised beats where they happen to stand; walking to a card beats that.
            if (hop.moved >= 0 && (ringFrom == 0L || hop.walked)) focusTo(from + hop.moved)
            val there = if (b != null) b.present(now) else pictured
            if (there && !hinted && now - stageAt > 2500) { hinted = true; if (reassign == null) then(roStr(R.string.learn_who_hint_body)) }
            centred(c, str(if (reassign == null) R.string.sport_who else R.string.sport_who_really), 640f, 130f, Design.TITLE, max = 760f)
            for (i in 0 until shown) {
                val w = all[first + i]
                val col = if (w == null || !w.kept) Design.TEXT else Design.accent(w.accent)
                kit.card(c, centres[i], CARD_Y, if (w == null || !w.kept) Design.LIT else col, if (first + i == focus) 1f else 0f, w?.name ?: "", rest = col)
                if (w == null) {
                    kit.line.strokeWidth = 6f; kit.line.color = if (first + i == focus) WallKit.ON_LIT else Design.TEXT
                    c.drawLine(centres[i] - 30f, CARD_Y, centres[i] + 30f, CARD_Y, kit.line); c.drawLine(centres[i], CARD_Y - 30f, centres[i], CARD_Y + 30f, kit.line)
                    if (first + i != focus) { kit.hint.color = Design.TEXT; kit.fitted(c, str(R.string.sport_new_adult), centres[i], 500f, kit.hint, Design.BODY, 220f) }
                }
            }
            val k = focus - first
            val frac = if (ringFrom > 0) (now - ringFrom) / SURE_MS else 0f
            if (frac > 0f) kit.ring(c, centres[k], CARD_Y, Design.CARD / 2 + 22f, frac, all[focus]?.let { Design.accent(it.accent) } ?: Design.TEXT)
            if (ringFrom > 0 && frac >= 1f) { ringFrom = 0; pick(all[focus]); return }
            centred(c, all[focus]?.name ?: str(R.string.sport_new_adult), centres[k], 562f, WallKit.NAME, max = 420f)
            if (ringFrom == 0L) hop.meter(c, centres[k], CARD_Y + Design.CARD / 2 + 26f, all[focus]?.let { Design.accent(it.accent) } ?: Design.TEXT, now)
            kit.hint.color = Design.TEXT
            kit.fitted(c, if (there) str(R.string.learn_who_hint_body) else str(when (all[focus]) { null -> R.string.sport_new_hint; is Who.Adult -> R.string.sport_adult_hint; is Who.Kid -> R.string.sport_kid_hint; is Who.Guest -> R.string.sport_guest_hint }), 640f, 612f, kit.hint, 32f, 1180f)
            keys(c, 'h' to R.string.sport_key_choose, 'o' to R.string.sport_key_on)
        }

        private fun focusTo(k: Int) { val n = k.coerceIn(0, all.size - 1); if (n != focus) { focus = n; first = first.coerceIn(n - shown + 1, n); ringFrom = 0; sfx.focus() } }
        override fun side(d: Int) { keyed = true; hop.key(); ringFrom = 0; focusTo(focus + d) }
        override fun ok(now: Long) = pick(all[focus])

        private fun pick(w: Who?) {
            sfx.ready()
            val s = svc ?: return
            val x = w ?: s.sport.putAdult(null, all.count { it is Who.Adult }.let { n -> if (n == 0) str(R.string.sport_me) else str(R.string.sport_adult_n, n + 1) }, null)?.let { a: SportAdult -> Who.Adult(a) } ?: return
            if (reassign != null) { s.sport.move(movedFrom, session, x.id); reassign.invoke(); return }
            choose(x)
        }

        override fun back(): Boolean { if (reassign != null) { reassign.invoke(); return true }; exit(); return true }
    }

    // ---- today ------------------------------------------------------------------------------------

    /**
     * What today holds: the exercises with their weights and sets; the one in focus moves. Walk under one and jump, and the
     * session begins with it; or ◀ ▶ and OK. ▲ ▼ heavier or lighter (past the last weight, a harder or an easier exercise).
     * Nothing begins by itself.
     */
    private inner class Today : Stage() {
        override val name = "today"
        private var focus = 0
        private var chosenAt = now()
        private var hop: Hop? = null
        private var hinted = false
        private val works get() = steps.filterIsInstance<Step.Work>().filter { it.index >= 0 }.distinctBy { it.ex }
        /** The cards: a child's jumps are one of them, a grown-up's are only the warm-up. */
        private val cards get() = (if (who?.trains == true) emptyList() else listOf(Level(Exercise.JUMP))) + works.map { it.level }

        override fun enter() { say(roStr(whyLine(plan?.why))); plan?.toMax?.let { then(roStr(R.string.sport_why_max, roStr(nameOf(it)).lowercase())) } }

        override fun draw(c: Canvas, now: Long) {
            val w = who ?: return
            val other = body?.stranger == true
            heading(c, plan?.let { "${w.name} · ${str(R.string.sport_minutes, it.minutes)}" } ?: w.name, if (other) str(R.string.sport_other, w.name) else plan?.toMax?.let { str(R.string.sport_why_max, str(nameOf(it)).lowercase()) } ?: str(whyLine(plan?.why)))
            val lv = cards
            val cell = (Design.W - 2 * Design.SAFE) / maxOf(2, lv.size)
            val u = minOf(188f, cell / (2 * CoachFigure.HALF_W) * 1.05f)
            val xs = FloatArray(lv.size) { if (lv.size == 1) 640f else 640f + (it - (lv.size - 1) / 2f) * cell }
            val there = body?.present(now) ?: pictured
            val h = hop?.takeIf { it.centres.size == lv.size } ?: Hop(xs).also { hop = it }
            if (!begun) {
                val k = h.step(now)
                if (k >= 0) { focus = k; sfx.ready(); begin(); return }
                if (h.moved >= 0 && h.moved != focus) { focus = h.moved; chosenAt = now; sfx.focus() }
            }
            if (there && !hinted && now - stageAt > 1500 && !saying) { hinted = true; if (!begun) then(roStr(R.string.sport_hop)) }
            kit.small.textAlign = Paint.Align.LEFT; kit.small.color = Design.TEXT
            if (there && !begun && !other) kit.fitted(c, str(R.string.sport_hop), Design.SAFE, 186f, kit.small, Design.BODY, 900f)
            kit.small.textAlign = Paint.Align.CENTER
            for ((i, e) in lv.withIndex()) {
                val x = xs[i]
                val on = i == focus
                if (on) figure(c, demo(e, now - chosenAt), x, 436f, u) else still(c, e.ex, x, 436f, u)
                val sets = steps.filterIsInstance<Step.Work>().filter { it.ex == e.ex && it.side == 0 && it.index >= 0 }
                val label = when {
                    e.ex == Exercise.JUMP -> steps.filterIsInstance<Step.Jumps>().let { j -> str(R.string.sport_sets_of, j.size, "${j.first().n}") }
                    sets.any { it.max } -> str(R.string.sport_sets_max, sets.size)
                    sets.isNotEmpty() -> str(R.string.sport_sets_of, sets.size, sets.map { it.goal }.filter { it > 0 }.let { g -> if (g.isEmpty()) "?" else if (g.min() == g.max()) "${g.max()}" else "${g.min()}–${g.max()}" })
                    else -> ""
                }
                kit.hint.color = if (on) accent else Design.TEXT
                kit.fitted(c, str(nameOf(e.ex)), x, 478f, kit.hint, 32f, cell - 20f)
                centred(c, label, x, 518f, Design.BODY + 2f, max = cell - 20f)
                if (e.kg > 0f) centred(c, kg(e), x, 560f, Design.LABEL, if (w.trains && on) accent else Design.TEXT, cell - 120f)
                if (w.trains && on && !begun) { chevron(c, x - cell * 0.42f, 548f, false, Programme.lighter(e, gear) != null); chevron(c, x + cell * 0.42f, 548f, true, Programme.heavier(e, gear) != null) }
            }
            if (w.trains && !gear.any && before.trained.size < 6) { kit.hint.color = Design.TEXT; kit.fitted(c, str(R.string.sport_no_gear), 520f, 226f, kit.hint, Design.BODY, 900f) }
            // The button stands under the chosen exercise, and fills as he jumps.
            val word = str(if (begun) R.string.sport_go_on else if (there && h.at >= 0) R.string.sport_hop_begin else R.string.sport_begin)
            val bx = if (begun) 640f else xs[focus.coerceIn(0, xs.size - 1)]
            kit.label.textSize = Design.LABEL + 2f
            val half = maxOf(110f, kit.label.measureText(word) / 2 + 30f)
            val hopping = there && h.at >= 0 && !begun
            val up = if (hopping) (body?.rise ?: 0.3f).let { if (it.isNaN()) 0f else it } else 1f
            eyeBox.set(bx - half, 580f, bx + half, 634f)
            kit.fill.color = if (hopping) Design.mix(Design.BLACK, accent, 0.4f) else accent
            c.drawRoundRect(eyeBox, 27f, 27f, kit.fill)
            if (hopping && up > 0.05f) { eyeBox.right = eyeBox.left + maxOf(54f, 2 * half * up); kit.fill.color = accent; c.drawRoundRect(eyeBox, 27f, 27f, kit.fill) }
            kit.label.color = if (hopping && up < 0.5f) Design.TEXT else WallKit.ON_LIT
            c.drawText(word, bx, 607f - (kit.label.descent() + kit.label.ascent()) / 2, kit.label)
            if (w.trains && !begun) keys(c, 'h' to R.string.sport_key_exercise, 'v' to R.string.sport_key_weight, 'o' to R.string.sport_key_begin, 'b' to R.string.sport_key_other)
            else if (!begun) keys(c, 'h' to R.string.sport_key_exercise, 'o' to R.string.sport_key_begin, 'b' to R.string.sport_key_other)
            else keys(c, 'o' to R.string.sport_key_begin, 'b' to R.string.sport_key_other)
        }

        override fun side(d: Int) {
            if (begun) return
            hop?.key()
            focus = (focus + d).coerceIn(0, cards.size - 1); chosenAt = now(); sfx.focus()
        }

        override fun updown(d: Int) {
            if (who?.trains != true || begun) return
            val e = works.getOrNull(focus)?.level ?: return
            val n = (if (d > 0) Programme.heavier(e, gear) else Programme.lighter(e, gear)) ?: return
            chosen[n.ex.group] = n
            replan(0)
            if (n.ex != e.ex) chosenAt = now()
            hop?.key(); sfx.focus()
        }

        override fun ok(now: Long) = begin()

        private val stills = HashMap<Exercise, Bitmap>()
        /** The ones not chosen stand still: drawn once and kept (four figures drawn every frame held p3 at 30 frames a second). */
        private fun still(c: Canvas, ex: Exercise, x: Float, ground: Float, u: Float) {
            val half = CoachFigure.HALF_W * u * 1.2f; val up = 1.45f * u; val down = 0.3f * u
            val b = stills.getOrPut(ex) {
                val s = width / Design.W
                Bitmap.createBitmap((2 * half * s).toInt(), ((up + down) * s).toInt(), Bitmap.Config.ARGB_8888).also { b ->
                    val k = Canvas(b); k.scale(s, s)
                    fig.pose(ex, if (ex == Exercise.JUMP) 0.6f else 0.5f)
                    figure(k, CoachMoves.look(ex), half, up, u, 0.6f)
                }
            }
            eyeBox.set(x - half, ground - up, x + half, ground + down)
            c.drawBitmap(b, null, eyeBox, stillPaint)
        }
        private val stillPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        /** The one he picked comes first; the others follow. */
        private fun begin() {
            if (!begun) cards.getOrNull(focus)?.ex?.let { e ->
                if (who?.trains == true) first = e.group
                plan = (if (who?.trains == true) plan?.from(first) else plan?.playFrom(e))?.also { steps = it.steps }
            }
            next()
        }
        override fun back(): Boolean { endSession(0); go(Pick(null)); return true }
    }

    // ---- jumps ------------------------------------------------------------------------------------

    private inner class Jumps(val st: Step.Jumps) : Stage() {
        override val name = "jumps"
        private val meter = JumpMeter()
        private val got = ArrayList<Int>()
        private var lastAt = 0L
        private val usual = before.usualJumpMm
        private val best = maxOf(before.bestJumpMm, jumps.maxOrNull() ?: 0)
        private var endAt = 0L
        private var record = false

        override fun enter() {
            say(roStr(if (st.test) R.string.sport_jumps_test else R.string.sport_jumps_play))
            var last = 0L
            body?.let { b ->
                b.raw = true
                b.onHead = SportBody.Head { _, y, _, seen, t ->
                    if (last > 0 && t - last > 700) meter.lost()
                    last = t
                    val v = meter.move(y, seen, t)
                    if (v > 0f) fromBody.add(v)
                }
            }
        }

        override fun body(e: Any, now: Long) {
            if (e !is Float || endAt > 0) return
            got += (e * 1000).roundToInt()
            lastAt = now
            touched()
            if (best > 0 && got.last() > best + Programme.JUMP_NOISE_MM && !record) { record = true; sfx.record() } else sfx.rep(got.size, st.n)
            if (got.size >= st.n) finish(now)
        }

        private fun finish(now: Long) {
            endAt = now + 2600
            if (got.isEmpty()) { endAt = now; return }
            jumps += got
            write { q, id -> SportRec.Jumps(q, System.currentTimeMillis(), id, session, got.toList()) }
            if (!st.test) return
            val was = plan?.why
            replanAfter(got.average().roundToInt())
            if (plan?.why == Plan.Why.TIRED && was != Plan.Why.TIRED) { say(roStr(R.string.sport_why_tired)); endAt = now + 5200 }
        }

        private fun replanAfter(mean: Int) {
            // The session's kind is written once: a day that turned out tired says so with its own line.
            val mode = plan?.mode
            val from = at
            replan(mean)
            at = from
            if (plan?.mode != mode) write { q, id -> SportRec.Begin(q, System.currentTimeMillis(), id, session, plan?.mode ?: Mode.BEAT) }
        }

        override fun draw(c: Canvas, now: Long) {
            heading(c, str(R.string.sport_ex_jump), str(if (st.test) R.string.sport_jumps_test else R.string.sport_jumps_play))
            figure(c, demo(Level(Exercise.JUMP), now - stageAt), 300f, 575f, 270f)
            val base = 560f
            keys(c, 'o' to R.string.sport_key_skip, 'b' to R.string.sport_key_stop)
            val scale = 300f / maxOf(best, usual, got.maxOrNull() ?: 0, 300) // the wall's own picture of the height
            val n = st.n
            for (i in 0 until n) {
                val x = 720f + i * 170f
                kit.line.strokeWidth = Design.STROKE; kit.line.color = Design.FAINT
                c.drawLine(x - 50f, base, x + 50f, base, kit.line)
                val v = got.getOrNull(i) ?: continue
                val up = if (i == got.size - 1) WallKit.ease((now - lastAt) / 350f) else 1f
                kit.line.strokeWidth = 10f; kit.line.color = accent
                c.drawLine(x, base, x, base - v * scale * up, kit.line)
                kit.fill.color = accent
                c.drawCircle(x, base - v * scale * up, 12f, kit.fill)
                centred(c, "${v / 10}", x, 625f, Design.LABEL)
            }
            if (best > 0) dashed(c, 650f, Design.W - Design.SAFE, base - best * scale, if (record) accent else Design.DIM)
            if (endAt > 0 && now >= endAt && !saying) next()
            else if (endAt == 0L && now - maxOf(stageAt, lastAt) > JUMP_WAIT_MS) finish(now)
        }

        private fun dashed(c: Canvas, x0: Float, x1: Float, y: Float, color: Int) {
            kit.line.strokeWidth = 3f; kit.line.color = color
            var x = x0
            while (x < x1) { c.drawLine(x, y, minOf(x + 14f, x1), y, kit.line); x += 30f }
        }

        override fun ok(now: Long) { if (endAt == 0L) finish(now) else endAt = now }
        override fun back(): Boolean { toEnd(); return true }
    }

    /** Back in the middle: what was done is kept and shown; nothing done = back to who. */
    private fun toEnd() {
        flush()
        if (done.isEmpty() && jumps.isEmpty()) { endSession(0); go(Pick(null)) } else go(End(0))
    }

    // ---- a set ------------------------------------------------------------------------------------

    /**
     * The stick man shows how to take the place and the move, then moves with the person; the ridge grows under him,
     * last time's behind it. In the set to the max the wall says how many it thinks are in it, as the speed tells it.
     */
    private inner class Work(val st: Step.Work) : Stage() {
        override val name = "set"
        private val lv = st.level
        private val ex = st.ex
        private val hands = ex.liftsFirst
        private val full = Counter.fullM(ex, statureM)
        private val rc = Counter.of(ex, statureM)
        private val last = before.lastTime(lv, st.index, st.side, st.max)
        private val firstTime = done.none { it.ex == ex } && st.side == 0
        private val showMs = (((if (firstTime) CoachMoves.entryS(ex) + CoachMoves.Tempo.REP_S else 0f) + CoachMoves.Tempo.REP_S) * 1000).toLong()
        /** The figure's depth for each twentieth of the way (worked out once: the search is slow). */
        private val follow = FloatArray(27) { CoachFigure.depthFor(ex, it / 20f) }
        /** What his past says is in this set, and how far off that may be. */
        private val hope = before.expected(lv, st.index == 0)
            ?: Programme.guess(before, lv)?.let { g -> (if (st.index == 0) g / before.tiredShare else g).let { it to 0.3f * it } }
        private val reps = ArrayList<RepSum>()
        private val speeds = ArrayList<Int>()
        private var byHand = 0
        private var going = false
        private var ready = false
        private var repAt = 0L
        private var goAt = 0L
        private var over = 0L
        private var lostSaid = false
        private val sets = steps.filterIsInstance<Step.Work>().filter { it.ex == ex && it.side == 0 && it.index >= 0 }.size.coerceAtLeast(st.index + 1)
        private var can: Reserve? = null
        /** The count when the wall said to put the weight down; 0 = not said. */
        private var told = 0
        @Volatile private var live = 0f
        @Volatile private var movedAt = 0L
        private var drawn = 0f
        private var late = 0f
        private var effort = 0f
        private var look = CoachMoves.look(ex)
        /** The second leg does what the first did. */
        private val goal = if (st.side == 1) pending?.reps ?: done.lastOrNull { it.ex == ex && it.index == st.index && it.side == 0 }?.reps ?: st.goal else st.goal
        private val count get() = reps.size + byHand
        /** The set he goes on with for as long as he can (the second leg only does as many as the first). */
        private val toTheMax = st.max && st.side == 0

        override fun enter() {
            if (firstTime) { say(roStr(nameOf(ex)) + "."); then(roStr(cueOf(ex))) }
            if (st.index < 0) then(roStr(R.string.sport_warm_up_say))
            if (toTheMax) {
                then(roStr(if (ex.stopShort) R.string.sport_go_max_short else R.string.sport_go_max))
                if (st.goal > 0) then(roStr(R.string.sport_goal_is, st.goal))
            }
            if (st.side == 1) say(roStr(R.string.sport_other_leg))
            var last = 0L
            body?.let { b ->
                // Bent over a row nobody is as tall as he is: he is found by his place.
                b.low = ex.low || ex.group == Group.PULL && ex.load != Load.BAND; b.strict = !b.low
                if (hands) b.arms = ArmSignal(ex.track, full, statureM)
                val gap = Counter.gapMs(ex)
                b.onHead = SportBody.Head { x, y, z, _, t ->
                    if (last > 0 && t - last > gap) rc.lost()
                    last = t
                    val e = rc.move(x, y, z, t)
                    live = rc.depth
                    if (rc.depth > 0.15f) movedAt = now()
                    if (e == RepCounter.Event.REP) fromBody.add(rc.reps.last()) else if (e != RepCounter.Event.NONE) fromBody.add(e)
                }
            }
        }

        override fun body(e: Any, now: Long) {
            if (over > 0) return
            when (e) {
                RepCounter.Event.READY -> {
                    ready = true
                    if (going && count == 0) sfx.ready()
                }
                // Stood up from the floor after the repetitions: the set is over.
                RepCounter.Event.UP -> if (count > 0 && now - repAt > 800) end(now)
                RepCounter.Event.SHALLOW -> { if (going || now - stageAt > 2500) sfx.shallow() }
                is RepCounter.Rep -> {
                    // Weights being lifted off the floor while he still shows how: not a repetition yet.
                    if (!going && CoachMoves.carries(ex) && now - stageAt < showMs / 2) return
                    if (!going) start(now)
                    val r = RepSum.of(e, full)
                    reps += r
                    if (r.speedCms > 0) speeds += r.speedCms
                    counted(now)
                }
            }
        }

        private fun start(now: Long) { going = true; goAt = now; if (ready) sfx.ready() }

        private fun counted(now: Long) {
            repAt = now
            touched()
            val n = count
            can = before.speed.estimate(ex, speeds, n, hope?.first, hope?.second ?: 0f)
            sfx.rep(n, if (goal > 0) goal else 20)
            if (goal > 0 && n >= goal && !toTheMax || n >= Programme.STOP_AT) { end(now); return }
            if (told == 0 && ex.stopShort && st.side == 0 && (toTheMax || hope != null) && before.speed.nearEnd(ex, speeds, n, hope?.first, hope?.second ?: 0f)) {
                told = n
                say(roStr(if (ex.load == Load.BAR) R.string.sport_enough_bar else R.string.sport_enough)); sfx.done()
                return
            }
            if (told > 0) return
            // Short words come out wrong from the voice, so it says whole sentences: every fifth, and the last ones.
            val left = goal - n
            when {
                left == 3 -> say(roStr(R.string.sport_three_more))
                left == 1 -> say(roStr(R.string.sport_last_one))
                toTheMax && goal > 0 && n == goal -> say(roStr(if (ex.stopShort) R.string.sport_reached else R.string.sport_beaten))
                n % 5 == 0 && (ex.low || goal == 0 || n > goal) -> say(roStr(R.string.sport_so_far, n))
            }
        }

        private fun end(now: Long) {
            if (over > 0) return
            over = now + if (count > 0) 1400 else 0
            if (count > 0 && told == 0) sfx.done()
        }

        /** He goes as deep as the person does; the arms and the weights a moment later, the working parts lit while lifting. */
        private fun moveAlong() {
            val was = drawn
            drawn += (live - drawn) * 0.5f
            late += (drawn - late) * 0.45f
            val v = drawn - was
            val lifting = if (hands) v > 0.004f else v < -0.004f
            effort += ((if (lifting) 1f else if (drawn > 0.12f) 0.4f else 0f) - effort) * 0.2f
            look += (CoachMoves.look(ex) - look) * 0.05f
            fig.pose(ex, depthOf(drawn), depthOf(late), effort, ex.load == Load.VEST && lv.kg > 0f)
        }

        private fun depthOf(share: Float): Float {
            val k = (share * 20).coerceIn(0f, 25.99f); val i = k.toInt()
            return follow[i] + (follow[i + 1] - follow[i]) * (k - i)
        }

        override fun draw(c: Canvas, now: Long) {
            val b = body
            val here = b?.present(now) == true
            if (!going && now - stageAt > showMs && !saying) start(now)
            val seen = here || b == null
            heading(c, str(nameOf(ex)), when {
                st.index < 0 -> str(R.string.sport_warm_up_title)
                st.side == 1 -> str(R.string.sport_set_n_other, st.index + 1, sets)
                else -> str(R.string.sport_set_n, st.index + 1, sets)
            })
            val floor = 530f; val u = 315f; val x = 330f
            val left = st.side == 1
            if (!going) { look = demo(lv, now - stageAt, firstTime); figure(c, look, x, floor, u, flip = left) }
            else { moveAlong(); figure(c, look, x, floor, u, if (seen) 1f else 0.45f, flip = left) }
            // The number, and what to reach.
            val pop = 1f + 0.12f * (1 - WallKit.ease((now - repAt) / 260f))
            val shown = going || !toTheMax
            if (!going && !toTheMax) big(c, "$goal", 850f, 300f, 200f)
            if (going) big(c, "$count", 850f, 310f, 220f * (if (repAt > 0) pop else 1f), if (goal in 1..count) accent else Design.TEXT)
            val sure = can?.takeIf { going && toTheMax && speeds.size >= SURE_REPS && it.sure }?.range
            val r = st.range
            val aim = when {
                told > 0 -> str(R.string.sport_put_down)
                sure != null -> if (sure.first == sure.last) str(R.string.sport_can_one, sure.first) else str(R.string.sport_can, sure.first, sure.last)
                toTheMax && r != null -> str(R.string.sport_today_range, r.first, r.last)
                toTheMax -> str(R.string.sport_as_many)
                going -> str(R.string.sport_of, goal)
                else -> str(R.string.sport_reps)
            }
            var y = if (shown) 374f else 270f
            centred(c, aim, 850f, y, Design.TITLE, if (told > 0 || sure != null) accent else Design.TEXT, 700f)
            if (lv.kg > 0f) { y += 60f; centred(c, kg(lv), 850f, y, Design.TITLE, max = 700f) }
            // Whose turn it is, always in words; the one thing that matters more is not being seen.
            y += 60f
            when {
                b?.stranger == true -> { centred(c, str(R.string.sport_eye_other), 850f, y, Design.LABEL + 4f, Design.ALERT, 700f); lines(c, str(R.string.sport_other, who?.name ?: ""), 850f, y + 46f, 700f) }
                !seen && now - stageAt > 1200 && (b?.lostMs(now) ?: 0L) > 1200 -> { centred(c, str(R.string.sport_eye_no), 850f, y, Design.LABEL + 4f, Design.ALERT, 700f); lines(c, str(R.string.sport_come), 850f, y + 46f, 700f) }
                !going -> { centred(c, str(R.string.sport_watch), 850f, y, Design.LABEL + 4f, accent, 700f); lines(c, str(cueOf(ex)), 850f, y + 46f, 700f) }
                count == 0 -> { centred(c, str(R.string.sport_your_turn), 850f, y, Design.LABEL + 4f, accent, 700f); lines(c, str(cueOf(ex)), 850f, y + 46f, 700f) }
            }
            if (count == 0) keys(c, 'o' to if (going) R.string.sport_key_skip else R.string.sport_key_ready, 'b' to R.string.sport_key_stop)
            // Last time behind, today in front; his guessed end as a mark on the ground.
            val slots = maxOf(goal, last?.detail?.size ?: 0, count, r?.last ?: 0, sure?.last ?: 0) + 1
            if (count > 0) {
                last?.let { ridge(c, it.detail, slots, Design.SAFE, Design.W - Design.SAFE, 640f, 62f, Design.DIM, 3f) }
                ridge(c, reps, slots, Design.SAFE, Design.W - Design.SAFE, 640f, 62f, accent, 6f, if (over > 0) 0f else drawn)
                keys(c, 'o' to R.string.sport_key_done, 'v' to R.string.sport_key_count)
            }
            if (sure != null && told == 0) {
                val w = (Design.W - 2 * Design.SAFE) / slots
                kit.line.strokeWidth = 6f; kit.line.color = accent
                c.drawLine(Design.SAFE + (sure.first - 0.5f) * w, 650f, Design.SAFE + (sure.last + 0.5f).coerceAtMost(slots.toFloat()) * w, 650f, kit.line)
            }
            if (over > 0) { if (now >= over) close() ; return }
            if (!going) return
            if (!here && b != null && !lostSaid && now - goAt > 4000 && b.lostMs(now) > 3000) { lostSaid = true; say(roStr(R.string.sport_lost)) }
            // Finished: nothing moves for a while after the last repetition, or he left.
            if (count > 0 && now - maxOf(repAt, movedAt) > (if (told > 0) TOLD_MS else END_MS)) end(now)
            else if (count > 0 && !ex.low && b != null && b.lostMs(now) > 5000) end(now)
            else if (count == 0 && now - maxOf(goAt, movedAt, touchedAt) > NOTHING_MS) end(now)
        }

        // Asked to keep one in hand he did not reach his end, unless he went on well after being told.
        private fun set() = DoneSet(ex, st.kg, st.index, st.side, goal, st.max, count, byHand != 0, ex.stopShort && toTheMax && (told == 0 || count <= told + 1), reps.toList())

        private fun close() {
            val d = set()
            if (st.side == 0) pendingLeft = if (st.max && speeds.size >= SpeedModel.MIN) before.leftAfter(d, hope?.first, hope?.second ?: 0f) else Float.NaN
            go(Rest(st, d))
        }

        /** ▲ counts one the camera missed, ▼ takes one back. */
        override fun updown(d: Int) {
            if (over > 0 || count + d < 0) return
            if (!going) start(now())
            byHand += d
            if (d > 0) counted(now()) else repAt = now()
        }

        override fun ok(now: Long) { if (!going) start(now) else end(now) }
        /** Broken off: what he did stays, but it says nothing of what he can do. */
        override fun back(): Boolean { if (count > 0) { flush(); pending = set().copy(goal = 0, max = false) }; toEnd(); return true }
    }

    // ---- rest -------------------------------------------------------------------------------------

    /**
     * Between sets: the next move inside the ring of the time left, with its weight; what was just done, and about
     * how many more there were. ▲ ▼ put the count right. After the first set ever of an exercise the next ones may
     * get another weight, and this is where it is said.
     */
    private inner class Rest(val was: Step.Work, d: DoneSet) : Stage() {
        override val name = "rest"
        override fun needsHim(now: Long) = total - (now - stageAt) < 10_000
        private val more = pendingLeft
        /** The weight changes for the sets still to come. */
        private val changed: Level?
        private val nextWork: Step.Work?
        private val fresh: Boolean
        /** Another weight than at the last set of it, or than the one pair of dumbbells is set to. */
        private val other: Boolean
        /** The vest comes off. */
        private val off: Boolean
        private val total: Long
        private var ticked = 6L

        init {
            if (pending !== d) { flush(); pending = d }
            if (d.reps == 0) pending = null
            changed = if (d.reps > 0) refit(d) else null
            nextWork = steps.getOrNull(at + 1) as? Step.Work
            // A new exercise: time to fetch its weights.
            val before = nextWork?.let { n -> pending?.takeIf { it.ex == n.ex } ?: done.lastOrNull { it.ex == n.ex } }
            fresh = nextWork != null && nextWork.side == 0 && before == null
            val held = nextWork?.takeIf { gear.adjust && it.ex.hands }?.let { (listOfNotNull(pending) + done.asReversed()).firstOrNull { it.ex.hands && it.kg > 0f } }
            other = nextWork != null && nextWork.kg > 0f && (before == null || abs((held ?: before).level.each - nextWork.level.each) > 0.01f)
            off = was.ex.load == Load.VEST && was.kg > 0f && nextWork != null && (nextWork.ex.load != Load.VEST || nextWork.kg <= 0f)
            total = 1000L * when {
                nextWork != null && nextWork.side == 1 -> Programme.SWITCH_S
                who?.trains != true -> KID_REST_S
                other || nextWork?.ex == was.ex -> Programme.SETUP_S
                else -> Programme.REST_S
            }
        }

        private fun refit(d: DoneSet): Level? {
            if (who?.trains != true || !was.max || was.index != 0 || was.ex.oneSided && was.side == 0 || before.expected(was.level, true) != null) return null
            val first = if (was.side == 0) d else done.lastOrNull { it.ex == was.ex && it.index == 0 && it.side == 0 } ?: return null
            val had = first.worth + if (more.isNaN()) (if (first.cut) 1f else 0f) else more
            val to = Programme.refit(was.level, had, gear) ?: return null
            steps = Programme.refitted(steps, at, was.level, to, had)
            return to
        }

        override fun enter() {
            changed?.let { say(roStr(if (it.kg > was.kg) R.string.sport_too_light else R.string.sport_too_heavy)) }
            if (off) then(roStr(R.string.sport_vest_off))
            // A new exercise is announced now, so there is time to fetch the chair or the weights.
            if (fresh && nextWork != null) then(roStr(R.string.sport_next_is, roStr(nameOf(nextWork.ex)).lowercase()))
            if (other && nextWork != null) then(fetch(nextWork.level))
        }

        override fun draw(c: Canvas, now: Long) {
            val gone = now - stageAt
            val left = total - gone
            // Nothing comes after the last set: only a moment to put its count right.
            if (nextWork == null && gone > 4000) { nextStep(); return }
            heading(c, str(R.string.sport_rest), nextWork?.let { "" } ?: str(R.string.sport_last_set))
            kit.ring(c, 640f, 322f, 236f, gone / total.toFloat(), accent)
            nextWork?.let { figure(c, demo(it.level, gone, fresh), 640f, 440f, 232f, flip = it.side == 1) }
            val s = (left + 999) / 1000
            centred(c, "$s s", 640f, 520f, Design.LABEL)
            if (s in 1..3 && s < ticked) { ticked = s; sfx.tick() }
            nextWork?.let {
                kit.hint.color = Design.TEXT
                kit.fitted(c, str(R.string.sport_next_is_w, listOf(str(nameOf(it.ex)).lowercase(), kg(it.level)).filter { t -> t.isNotEmpty() }.joinToString(" · ")), 640f, 616f, kit.hint, Design.LABEL + 4f, 1100f)
                val note = when {
                    changed == null -> null
                    changed.kg > was.kg -> str(R.string.sport_too_light)
                    else -> str(R.string.sport_too_heavy)
                }
                if (note != null) lines(c, note, 210f, 210f, 320f, accent)
            }
            keys(c, 'v' to R.string.sport_key_count, 'o' to R.string.sport_key_next, 'b' to R.string.sport_key_stop)
            count(c)
            if (left <= 0) nextStep()
        }

        /** The count just done, with its small arrows, and what was left in him. */
        private fun count(c: Canvas) {
            val d = pending ?: return
            val x = Design.W - 170f
            val y = 400f
            kit.hint.color = Design.TEXT; kit.fitted(c, str(R.string.sport_you_did), x, y - 158f, kit.hint, Design.BODY, 280f)
            big(c, "${d.reps}", x, y, 130f)
            chevron(c, x, y - 128f, true, true); chevron(c, x, y + 34f, false, d.reps > 1)
            val n = if (more.isNaN()) 0 else more.roundToInt()
            if (was.max && n > 0) for ((i, l) in kit.wrap(kit.msg, str(R.string.sport_had_left, n), 270f).withIndex()) { kit.msg.color = Design.TEXT; c.drawText(l, x, y + 100f + i * 42f, kit.msg) }
        }

        private fun nextStep() { if (nextWork?.side != 1) flush(); next() }

        override fun updown(d: Int) { pending?.let { if (it.reps + d >= 1) { pending = it.copy(reps = it.reps + d, byHand = true); sfx.focus() } } }
        override fun ok(now: Long) = nextStep()
        override fun back(): Boolean { toEnd(); return true }
        override fun leave() { if (nextWork?.side != 1) flush() }
    }

    // ---- how it was -------------------------------------------------------------------------------

    private inner class Effort : Stage() {
        override val name = "effort"
        private val words = intArrayOf(R.string.sport_effort_1, R.string.sport_effort_2, R.string.sport_effort_3, R.string.sport_effort_4, R.string.sport_effort_5)
        private var focus = -1
        private val centres = spread(5)
        private val lanes = Lanes(centres)
        private var keyed = false
        override val eye get() = false

        override fun enter() { flush(); say(roStr(R.string.sport_effort)) }

        override fun draw(c: Canvas, now: Long) {
            if (!keyed) {
                if (lanes.step(now) && focus >= 0) { answer(focus); return }
                if (lanes.moved >= 0) { focus = lanes.moved; sfx.focus() }
            }
            keys(c, 'h' to R.string.sport_key_choose, 'o' to R.string.sport_key_on)
            centred(c, str(R.string.sport_effort), 640f, 130f, Design.TITLE)
            for (i in 0..4) {
                kit.card(c, centres[i], CARD_Y, accent, if (i == focus) 1f else 0f, "")
                // As many bars as it was hard.
                kit.line.strokeWidth = 8f; kit.line.color = if (i == focus) WallKit.ON_LIT else Design.TEXT
                for (k in 0..i) { val bx = centres[i] - 40f + k * 20f; c.drawLine(bx, CARD_Y + 34f, bx, CARD_Y + 22f - k * 14f, kit.line) }
                kit.hint.color = Design.TEXT
                kit.fitted(c, str(words[i]), centres[i], 505f, kit.hint, Design.BODY, 220f)
            }
            if (!keyed && lanes.frac > 0 && focus >= 0) kit.ring(c, centres[focus], CARD_Y, Design.CARD / 2 + 22f, lanes.frac, accent)
            if (now - stageAt > EFFORT_MS && focus < 0) go(End(0))
        }

        private fun answer(i: Int) { sfx.ready(); touched(); go(End((i + 1) * 2)) }
        override fun side(d: Int) { keyed = true; focus = if (focus < 0) 2 else (focus + d).coerceIn(0, 4); sfx.focus() }
        override fun ok(now: Long) { if (focus >= 0) answer(focus) else go(End(0)) }
        override fun back(): Boolean { go(End(0)); return true }
    }

    // ---- the end ----------------------------------------------------------------------------------

    private var movedFrom = ""

    /** What today gave next to last time, when to come back, and a way out for a session that was somebody else's. */
    private inner class End(val effort: Int) : Stage() {
        override val name = "end"
        override val eye get() = false
        private val w = who
        private val col = accent
        private val mode = plan?.mode ?: Mode.PLAY
        private val sum = done.filter { it.side == 0 && it.ex.group != Group.JUMP }.groupBy { it.ex }.map { (_, l) -> l.lastOrNull { it.max } ?: l.maxBy { it.reps } }.take(4)
        private val jump = jumps.maxOrNull() ?: 0
        private val jumpBest = before.bestJumpMm
        private val was = before
        var after: SportState? = null
        private var focus = 0
        private var said = false
        private val buttons = if (w?.kept == true) intArrayOf(R.string.sport_done, R.string.sport_not_me, R.string.sport_delete) else intArrayOf(R.string.sport_done)
        private var sure = false
        /** The vest became too light and nothing heavier comes after it. */
        private var more = false

        override fun enter() {
            movedFrom = w?.id ?: ""
            val b = begun
            endSession(effort)
            if (b && w != null) after = svc?.sport?.state(w)
            more = w?.trains == true && after?.let { a -> sum.any { it.ex.load == Load.VEST && it.kg > 0f && Programme.outgrown(a, it.level, gear) } } == true
            who = w // its colour and name stay on the screen; nothing is written any more
        }

        private fun better(d: DoneSet) = d.max && was.record(d)
        private val jumped get() = jumpBest > 0 && jump > jumpBest + Programme.JUMP_NOISE_MM

        override fun draw(c: Canvas, now: Long) {
            if (!said && now - stageAt > 500) {
                said = true
                if (sum.any(::better) || jumped) { sfx.record(); say(roStr(R.string.sport_end_record)) } else { sfx.done(); say(roStr(R.string.sport_end_fine)) }
                if (w?.trains == true) then(roStr(R.string.sport_next_day, day(L10n.locale(ro))))
                if (more) then(roStr(R.string.sport_vest_more))
            }
            kit.titleLeft.color = col
            c.drawText(w?.name ?: "", Design.SAFE, 92f, kit.titleLeft)
            if (w?.trains == true) {
                kit.small.color = Design.TEXT; kit.small.textAlign = Paint.Align.RIGHT
                c.drawText(str(R.string.sport_next_day, day(L10n.locale(context))), Design.W - Design.SAFE, 88f, kit.small)
                kit.small.textAlign = Paint.Align.CENTER
            }
            // Two exercises have room; four stand closer.
            val many = sum.size > 2
            val y0 = if (many) 212f else 270f; val dy = if (many) 112f else 180f; val h = if (many) 66f else 110f
            val x1 = if (many) 500f else 600f
            for ((i, d) in sum.withIndex()) {
                val y = y0 + i * dy
                val last = was.lastTime(d.level, d.index, 0, d.max)
                val slots = maxOf(d.detail.size, last?.detail?.size ?: 0) + 1
                ridge(c, d.detail, slots, Design.SAFE, x1, y, h, col, if (many) 5f else 6f)
                last?.let { ridge(c, it.detail, slots, Design.SAFE, x1, y, h, Design.DIM, 3f) }
                big(c, "${d.reps}", x1 + 90f, y, if (many) 88f else 130f, if (better(d)) col else Design.TEXT)
                kit.msg.textAlign = Paint.Align.LEFT
                val tx = x1 + 180f; val room = Design.W - Design.SAFE - tx
                kit.msg.color = Design.TEXT
                kit.fitted(c, listOf(str(nameOf(d.ex)), kg(d.level)).filter { it.isNotEmpty() }.joinToString(" · "), tx, y - if (many) 40f else 52f, kit.msg, 32f, room)
                val diff = last?.let { d.reps - it.reps }
                val kgs = was.lastKg(d.ex)?.let { d.kg - it } ?: 0f
                val said = when {
                    diff == null -> if (kgs > 0.01f) str(R.string.sport_kg_more, Gear.num(kgs)) else null
                    diff > 0 -> str(R.string.sport_more, diff)
                    diff == 0 -> str(R.string.sport_as_last)
                    else -> str(R.string.sport_fewer, -diff)
                }
                val then = after?.outlook(d.level, 2f, System.currentTimeMillis())?.let { o -> str(R.string.sport_in_two_weeks, o.first, o.last) }
                kit.fitted(c, listOfNotNull(said, then).joinToString(" · "), tx, y, kit.msg, 30f, room)
                kit.msg.textAlign = Paint.Align.CENTER
            }
            if (jump > 0) {
                kit.msg.color = if (jumped) col else Design.TEXT; kit.msg.textSize = Design.LABEL
                c.drawText(str(R.string.sport_jump_cm, jump / 10), 640f, 88f, kit.msg)
            }
            for ((i, b) in buttons.withIndex()) {
                val x = if (buttons.size == 1) 640f else 240f + i * 400f
                val t = str(if (i == 2 && sure) R.string.sport_delete_sure else b)
                centred(c, t, x, 665f, Design.LABEL, if (i == focus) (if (i == 2) Design.ALERT else col) else Design.TEXT, 380f)
                if (i == focus) { kit.line.strokeWidth = Design.STROKE; kit.line.color = if (i == 2) Design.ALERT else col; c.drawLine(x - 60f, 682f, x + 60f, 682f, kit.line) }
            }
            if (now - maxOf(stageAt, touchedAt) > END_SHOW_MS) exit()
        }

        override fun side(d: Int) { focus = (focus + d).coerceIn(0, buttons.size - 1); sure = false; sfx.focus() }

        override fun ok(now: Long) {
            when (focus) {
                0 -> exit()
                1 -> go(Pick { exit() })
                else -> if (!sure) sure = true else { svc?.sport?.move(movedFrom, session, Who.GUEST); exit() }
            }
        }

        override fun back(): Boolean { exit(); return true }

        private fun day(l: java.util.Locale) = SimpleDateFormat("EEEE", l).format(Date(Programme.nextMs(System.currentTimeMillis(), mode)))
    }

    // ---- words ------------------------------------------------------------------------------------

    private fun whyLine(w: Plan.Why?) = when (w) {
        Plan.Why.FIRST -> R.string.sport_why_first
        Plan.Why.LONG_AWAY -> R.string.sport_why_long_away
        Plan.Why.RESTED -> R.string.sport_why_rested
        Plan.Why.WEEK_AWAY -> R.string.sport_why_week_away
        Plan.Why.AWAY -> R.string.sport_why_away
        Plan.Why.TOO_SOON -> R.string.sport_why_too_soon
        Plan.Why.TIRED -> R.string.sport_why_tired
        Plan.Why.PLAY, null -> R.string.sport_why_play
    }

    private fun nameOf(e: Exercise) = when (e) {
        Exercise.SQUAT -> R.string.sport_ex_squat
        Exercise.GOBLET -> R.string.sport_ex_goblet
        Exercise.SPLIT -> R.string.sport_ex_split
        Exercise.RDL -> R.string.sport_ex_rdl
        Exercise.RDL_BAR -> R.string.sport_ex_rdl_bar
        Exercise.PUSH_TABLE -> R.string.sport_ex_push_table
        Exercise.PUSH_CHAIR -> R.string.sport_ex_push_chair
        Exercise.PUSH -> R.string.sport_ex_push
        Exercise.PUSH_FEET_UP -> R.string.sport_ex_push_feet_up
        Exercise.BAND_APART -> R.string.sport_ex_band_apart
        Exercise.ROW -> R.string.sport_ex_row
        Exercise.ROW_BAR -> R.string.sport_ex_row_bar
        Exercise.PRESS -> R.string.sport_ex_press
        Exercise.CURL -> R.string.sport_ex_curl
        Exercise.CURL_BAR -> R.string.sport_ex_curl_bar
        Exercise.JUMP -> R.string.sport_ex_jump
    }

    private fun cueOf(e: Exercise) = when (e) {
        Exercise.SQUAT -> R.string.sport_cue_squat
        Exercise.GOBLET -> R.string.sport_cue_goblet
        Exercise.SPLIT -> R.string.sport_cue_split
        Exercise.RDL, Exercise.RDL_BAR -> R.string.sport_cue_rdl
        Exercise.PUSH_TABLE -> R.string.sport_cue_push_table
        Exercise.PUSH_CHAIR -> R.string.sport_cue_push_chair
        Exercise.PUSH -> R.string.sport_cue_push
        Exercise.PUSH_FEET_UP -> R.string.sport_cue_push_feet_up
        Exercise.BAND_APART -> R.string.sport_cue_band_apart
        Exercise.ROW, Exercise.ROW_BAR -> R.string.sport_cue_row
        Exercise.PRESS -> R.string.sport_cue_press
        Exercise.CURL, Exercise.CURL_BAR -> R.string.sport_cue_curl
        Exercise.JUMP -> R.string.sport_jumps_play
    }

    /** One screen as a picture, with a made-up person: to look at the design with every lamp off. */
    private fun shot(name: String): ByteArray {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        fun rep(i: Int, n: Int) = RepSum(100 - 2 * i % 7, 600 + 30 * i, 110 - 50 * i / n)
        fun set(ex: Exercise, kg: Float, i: Int, max: Boolean, n: Int) = DoneSet(ex, kg, i, 0, n, max, n, false, ex.stopShort, List(n) { rep(it, n) })
        val what = name.removeSuffix("_voice")
        gear = if (what.endsWith("_bare")) Gear() else Gear(hand = Gear.parse("2.5-22.5/1, 24"), bar = listOf(25f), vest = listOf(10f), band = true, adjust = true)
        var q = 0L
        val recs = (1..6).flatMap { k ->
            val s = now - (21 - 3 * k) * day
            listOf(SportRec.Begin(++q, s, "me", s, if (k == 1) Mode.TEST else Mode.BEAT), SportRec.Jumps(++q, s, "me", s, listOf(286, 301, 295)),
                SportRec.Did(++q, s, "me", s, if (what.endsWith("_bare")) set(Exercise.SQUAT, 0f, 2, true, 14 + k / 2) else set(Exercise.GOBLET, 20f, 2, true, 9 + k / 2)),
                SportRec.Did(++q, s, "me", s, set(Exercise.PUSH, 0f, 2, true, 8 + k / 2)), SportRec.Did(++q, s, "me", s, set(Exercise.RDL_BAR, 40f, 2, true, 9 + k / 2)),
                SportRec.Did(++q, s, "me", s, set(Exercise.ROW, 24f, 2, true, 9 + k / 2)), SportRec.Did(++q, s, "me", s, set(Exercise.PRESS, 16f, 2, true, 8 + k / 2)),
                SportRec.Did(++q, s, "me", s, set(Exercise.CURL, 16f, 2, true, 8 + k / 2)), SportRec.End(++q, s, "me", s, 7, 1))
        }.dropLast(9)
        who = Who.Adult(SportAdult("me", "Test", 0))
        pictured = true; voiceOn = false
        before = SportState.rebuild(recs)["me"]!!
        replan(0)
        val w = steps.filterIsInstance<Step.Work>()
        fun work(ex: Exercise, kg: Float, max: Boolean = true, side: Int = 0, range: IntRange? = null) = Step.Work(ex, kg, if (max) 2 else 0, side, 10, max, range)
        /** [n] repetitions done, each slower than the one before. */
        fun Work.did(n: Int, by: Float) = also { s -> s.ok(now()); repeat(n) { i -> s.body(RepCounter.Rep(0, 9f, 900, 600 + 20 * i, 1.0f - by * i, true), now() - 2000) } }
        var ago = 1500L
        stage = when (what) {
            "who" -> { family = listOf(who!!, Who.Adult(SportAdult("b", "Alt adult", 3)), Who.Kid(Child("k", "Copil", 2, 1))); Pick(null).also { it.side(1) } }
            "today", "today_bare" -> Today().also { it.side(1) }
            "today_first" -> { before = SportState(emptyList()); replan(0); Today() }
            "today_kid" -> { who = Who.Kid(Child("k", "Copil", 2, 1)); plan = Programme.play(2).also { steps = it.steps }; Today() }
            "leg" -> Work(work(Exercise.SPLIT, 20f, max = false)).also { ago = 6200 }
            "leg2" -> Work(work(Exercise.SPLIT, 20f, max = false, side = 1)).did(4, 0.03f)
            "jumps" -> Jumps(Step.Jumps(3, true)).also { it.body(0.291f, now() - 3000); it.body(0.318f, now() - 1000) }
            "show" -> Work(work(Exercise.ROW, 24f)).also { ago = 1350 }
            "show_press" -> Work(work(Exercise.PRESS, 16f)).also { ago = 5000 }
            "set_push" -> Work(work(Exercise.PUSH, 0f, range = 9..12)).did(7, 0.05f)
            "set" -> Work(work(Exercise.GOBLET, 20f, range = 10..13)).did(8, 0.03f)
            "stop" -> Work(work(Exercise.GOBLET, 20f, range = 10..13)).did(12, 0.038f)
            "rest" -> { at = steps.indexOfFirst { it is Step.Work && it.ex.group == Group.PULL } - 1; pendingLeft = 2f; Rest((steps[at] as Step.Work).copy(max = true), set(Exercise.PUSH, 0f, 2, true, 12)).also { ago = 9000 } }
            "rest_heavier" -> {
                before = SportState(emptyList()); replan(0)
                at = steps.indexOfFirst { it is Step.Work && it.ex.group == Group.PULL }; val st = steps[at] as Step.Work; pendingLeft = 3f
                Rest(st, set(st.ex, st.kg, 0, true, 21)).also { ago = 9000 }
            }
            "effort" -> Effort().also { it.side(1); it.side(1) }
            "end_bare" -> { done += set(Exercise.SQUAT, 0f, 3, true, 18); done += set(Exercise.PUSH, 0f, 3, true, 12); jumps += 318; End(8).also { it.after = before } }
            else -> {
                done += set(Exercise.GOBLET, 20f, 3, true, 13); done += set(Exercise.PUSH, 0f, 3, true, 12); done += set(Exercise.ROW, 28f, 3, true, 10); done += set(Exercise.PRESS, 16f, 3, true, 10)
                jumps += 318; End(8).also { it.after = before }
            }
        }
        stageAt = now() - ago
        val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        stage.draw(c, now())
        if (stage.eye) eye(c, now())
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    companion object {
        private const val CARD_Y = 350f
        private const val KEYS_Y = 684f
        /** A person as the camera would draw them, for the pictures. */
        private val MAN_U = intArrayOf(300, 312, 330, 342, 340, 372, 392, 388, 372, 364, 362, 352, 344, 330, 322, 314, 300, 290, 280, 276, 268, 252, 248, 268, 300)
        private val MAN_V = intArrayOf(120, 98, 98, 120, 142, 152, 220, 286, 286, 220, 280, 400, 440, 440, 330, 330, 440, 440, 400, 280, 220, 286, 220, 152, 142)
        private const val IDLE_MS = 180_000L
        /** A session left this recently goes on. */
        private const val RESUME_MS = 45 * 60_000L
        private const val DWELL_MS = 2200f
        private const val SURE_MS = 2500f
        private const val JUMP_WAIT_MS = 25_000L
        /** Nothing moved this long after the last repetition: the set is over (the hard ones have long breaths between). */
        private const val END_MS = 7000L
        private const val NOTHING_MS = 45_000L
        /** Told to put the weight down: this long without another repetition. */
        private const val TOLD_MS = 3500L
        /** So many repetitions before the wall says how many it thinks there are. */
        private const val SURE_REPS = 5
        /** Each exercise of the day shows itself for this long: two repetitions. */
        private val WEIGHT = Color.rgb(0x9A, 0x9A, 0x9A)
        private const val EFFORT_MS = 40_000L
        private const val END_SHOW_MS = 60_000L
        private const val KID_REST_S = 25

        /** `GET /api/sport/preview?screen=who|today|today_bare|today_first|today_kid|jumps|show|show_press|leg|leg2|set|set_push|stop|rest|rest_heavier|effort|end|end_bare` (dev builds): drawn off screen, nothing shows, nothing is written. */
        fun preview(ctx: Context, screen: String): ByteArray = SportView(ctx, null) {}.shot(screen)
    }
}
