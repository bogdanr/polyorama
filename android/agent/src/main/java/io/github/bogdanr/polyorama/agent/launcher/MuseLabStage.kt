package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.KeyEvent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.muse.MuseHub
import io.github.bogdanr.polyorama.agent.muse.RelaxSound
import io.github.bogdanr.polyorama.core.muse.BreathPlan
import io.github.bogdanr.polyorama.core.muse.EyesPlan
import io.github.bogdanr.polyorama.core.muse.FacePlan
import io.github.bogdanr.polyorama.core.muse.HoldPlan
import io.github.bogdanr.polyorama.core.muse.LabLog
import io.github.bogdanr.polyorama.core.muse.LabPart
import io.github.bogdanr.polyorama.core.muse.MindPlan
import io.github.bogdanr.polyorama.core.muse.MindReader
import io.github.bogdanr.polyorama.core.muse.MuseHistory
import io.github.bogdanr.polyorama.core.muse.MuseProfile
import io.github.bogdanr.polyorama.core.muse.MuseProfiles
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The exercises of the Muse screen (plan 2026-12-11 muse-lab v1, ML; one app with it since ML9): short recordings with
 * markers, one part at a time, over as many sittings as the person likes. [MuseActivity] offers each part on the page it
 * belongs to and hands the screen over with [open]; this asks once who wears the band ([MuseWho]), says what the part
 * asks, waits for contact on the screen's own contact picture, runs it and gives the page back. The raw band data goes to
 * `files/muse/lab/<person>-<part>-<time>.bin` ([MuseHub.recordLab]) and what the wall showed, asked and heard to the
 * `.events.jsonl` next to it ([LabLog]).
 *
 * **Timing.** Every frame is drawn at a vsync the Choreographer reports ([Host.frameMs], on the elapsedRealtime clock
 * the band's packets are stamped with); the markers carry it, so the host lines stimuli up with samples. A frame drawn
 * after a skipped vsync is flagged `late`. Constant delays (display, projector, Bluetooth) are the same for every marker.
 *
 * The parts are planned in core ([MindPlan], [EyesPlan], [FacePlan], [BreathPlan], [HoldPlan]); the mind
 * reader guesses with [MindReader] on the raw history ([MuseHistory]).
 */
internal class MuseLabStage(private val context: Context, private val host: Host) {
    /** What the Muse screen lends: the band, the frame clock, its contact check and the page to go back to. */
    interface Host {
        val hub: MuseHub?
        val snap: MuseSnap
        val frameMs: Double
        val frameLate: Boolean
        val periodMs: Double
        /** ms of good contact per electrode, full at [FIT_MS]. */
        val contactMs: FloatArray
        /** The screen's head, looking ahead, doing what it is told. */
        fun drawModel(c: Canvas, blink: Float = 0f, brows: Float = 0f, clench: Float = 0f, gaze: Float = 0f)
        fun drawContact(c: Canvas, title: String, hint: String, needed: IntArray)
        /** The part is over or was left: back to the page. */
        fun labClosed(part: LabPart)
    }

    private val hub get() = host.hub
    private val snap get() = host.snap
    private val frameMs get() = host.frameMs
    private val frameLate get() = host.frameLate
    private val periodMs get() = host.periodMs
    private val events = ConcurrentLinkedQueue<String>()
    private val sound = RelaxSound()

    fun heard(name: String) { if (isOpen) events.add(name) }

    private enum class Stage { CLOSED, PICK, INTRO, FIT, RUN, DONE }
    private enum class S { READY, SHOW, COUNT, FLASH, ASK, WAIT, GUESS }

    private var stage = Stage.CLOSED
    val isOpen get() = stage != Stage.CLOSED
    /** Nothing but the part belongs on the wall now. */
    val running get() = stage == Stage.RUN
    private var stageAt = 0.0
    /** When the page last changed: pages fade in over [Design.PAGE_MS] (no hard cuts). */
    private var pageAt = 0.0
    private var lastDraw = 0.0

    private val whoPick = MuseWho(context, APP, R.string.lab_pick_title, withLength = false) { p, _ ->
        val n = done[p.id]?.size ?: 0
        if (n == 0) context.getString(R.string.lab_never) else context.getString(R.string.lab_parts_done, n)
    }
    private var who: MuseProfile = MuseWho.GUEST
    /** Asked once a sitting; the phone may have said it. */
    private var known = false
    /** The wearer's name for the header; null = nobody named. */
    val name get() = who.name.takeIf { known && who.id != MuseProfiles.GUEST }
    private val person get() = if (who.id == MuseProfiles.GUEST) MuseProfiles.GUEST else who.id
    /** Per person: how many finished recordings of each part are on this wall. */
    private var done = mapOf<String, Map<LabPart, Int>>()
    private var part = LabPart.EYES
    /** This person's finished recordings of [p]. */
    fun times(p: LabPart) = done[person]?.get(p) ?: 0
    private var outcome: String? = null

    // the part under way
    private var run: PartRun? = null
    private var writer: BufferedWriter? = null
    private var seed = 0L

    private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
    private val pLabelC = paint(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
    private val pBody = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
    private val pDim = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
    private val pClock = paint(Design.CLOCK * 2, Design.TEXT, "sans-serif-thin", Paint.Align.CENTER)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
    }
    private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = SYMBOL_STROKE; color = Design.TEXT
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val r = RectF()
    private val symbols = buildSymbols()

    init { loadDone() }

    private fun clock() = SystemClock.elapsedRealtimeNanos() / 1e6

    fun wearer(id: String) { whoPick.load(); whoPick.select(id)?.let { who = it; known = true } }

    fun open(p: LabPart) {
        part = p; events.clear(); sound.start()
        if (known) go(Stage.INTRO, clock()) else { whoPick.load(); go(Stage.PICK, clock()) }
    }

    private fun close() { stage = Stage.CLOSED; sound.stop(); loadDone(); host.labClosed(part) }

    val colour get() = if (who.id == MuseProfiles.GUEST) Design.accent(0) else Design.accent(who.accent)

    private fun go(s: Stage, now: Double) {
        stage = s; stageAt = now; pageAt = now
    }

    private fun loadDone() {
        val dir = AgentService.instance?.muse?.labDir ?: return
        val out = HashMap<String, HashMap<LabPart, Int>>()
        dir.listFiles()?.filter { it.name.endsWith(".events.jsonl") }?.forEach { f ->
            val bits = f.name.split('-')
            val p = LabPart.of(bits.getOrNull(1)) ?: return@forEach
            val finished = try { f.useLines { l -> l.any { it.contains("\"e\":\"end\"") } } } catch (_: Exception) { false }
            if (finished) out.getOrPut(bits[0]) { HashMap() }.merge(p, 1, Int::plus)
        }
        done = out
    }

    // ---- Keys ---------------------------------------------------------------------------------

    fun key(k: Int): Boolean {
        val ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER
        val back = k == KeyEvent.KEYCODE_BACK
        val now = SystemClock.elapsedRealtimeNanos() / 1e6
        when (stage) {
            Stage.CLOSED -> return false
            Stage.PICK -> if (back) close() else if (!whoPick.key(k)) return false
            Stage.INTRO -> when { ok -> if (settled()) startRun(now) else go(Stage.FIT, now); back -> close(); else -> return false }
            Stage.FIT -> when { back -> go(Stage.INTRO, now); ok && now - stageAt > FIT_SKIP_MS -> startRun(now); else -> return false }
            Stage.RUN -> if (back) finishRun(now, done = false) else return run?.key(k, ok, now) ?: false
            Stage.DONE -> if (ok || back) close() else return false
        }
        return true
    }

    // ---- Recording ----------------------------------------------------------------------------

    private fun startRun(now: Double) {
        val h = hub ?: return
        seed = System.nanoTime() and 0xFFFFFFFFL
        val base = "$person-${part.id}-${h.stamp()}"
        val bin = try { h.recordLab(base, (part.minutes * 60 * 2 + 300).toInt()) } catch (e: Exception) {
            CrashLog.caught("muse lab recording", e); close(); return // no room or no right to write: back to the page
        }
        writer = try { File(h.labDir, "$base.events.jsonl").bufferedWriter() } catch (e: Exception) { CrashLog.caught("muse lab log", e); null }
        val ver = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        writer?.apply {
            write(LabLog.header(part, person, seed, linkedMapOf(
                "rec" to bin.name, "clock" to "t = ms on the recording's clock (its records' t); elapsedRealtime = t + clock_origin_ms",
                "clock_origin_ms" to h.clockOrigin, "started_elapsed_ms" to now,
                "wall" to ((AgentService.instance?.cluster?.prefs?.wall ?: -1) + 1), "app" to ver,
                "band" to h.name, "firmware" to h.firmware, "demo" to h.demo, "upside_down" to snap.upsideDown,
                "refresh_hz" to 1000.0 / periodMs, "eeg_hz" to 256, "lang" to L10n.locale(context).language,
            )))
            newLine(); flush()
        }
        run = when (part) {
            LabPart.MIND -> MindRun()
            LabPart.EYES -> EyesRun()
            LabPart.FACE -> FaceRun()
            LabPart.BREATH -> BreathRun()
            LabPart.HOLD -> HoldRun()
        }
        AgentLog.add("muse lab: $person ${part.id} started (${bin.name})")
        go(Stage.RUN, now)
        run?.start(now)
    }

    fun log(e: String, at: Double, vararg f: Pair<String, Any?>) {
        val w = writer ?: return
        val h = hub ?: return
        try { w.write(LabLog.line(h.recMs(at), e, *f)); w.newLine(); w.flush() } catch (x: Exception) { CrashLog.caught("muse lab log", x) }
    }

    private fun finishRun(now: Double, done: Boolean) {
        log(if (done) "end" else "abort", now)
        try { writer?.close() } catch (_: Exception) {}
        writer = null
        hub?.stopRecording()
        AgentLog.add("muse lab: $person ${part.id} ${if (done) "done" else "stopped"}")
        outcome = run?.outcome(); run = null
        if (done) go(Stage.DONE, now) else close()
    }

    /** The screen goes away. */
    fun leaving() {
        if (stage == Stage.RUN) finishRun(clock(), done = false) else if (isOpen) close()
    }

    // ---- Frames -------------------------------------------------------------------------------

    /** One frame, on the 1280x720 canvas the page set up; [snap] is fresh. */
    fun frame(c: Canvas) {
        val now = if (frameMs > 0) frameMs else clock()
        val dt = if (lastDraw == 0.0) 16f else min(100.0, now - lastDraw).toFloat()
        lastDraw = now
        val fade = ((now - pageAt) / Design.PAGE_MS).coerceIn(0.0, 1.0).let { u -> 1 - (1 - u) * (1 - u) * (1 - u) }
        if (fade < 1) c.saveLayerAlpha(0f, 0f, Design.W, Design.H, (255 * fade).toInt())
        val h = hub
        val evs = ArrayList<String>()
        while (true) evs += events.poll() ?: break
        when (stage) {
            Stage.CLOSED -> {}
            Stage.PICK -> { whoPick.draw(c, snap, dt, bandProblem(h)); whoPick.take()?.let { who = it; known = true; go(Stage.INTRO, now) } }
            Stage.INTRO -> intro(c)
            Stage.FIT -> fit(c, h, now)
            Stage.RUN -> {
                // what the wall's detectors saw, next to the cues: hits and misses without a replay
                for (e in evs) if (e != "beat") log("detected", now, "what" to e)
                run?.frame(c, now, evs)
            }
            Stage.DONE -> {
                c.drawText(context.getString(R.string.lab_saved), Design.W / 2, 330f, pTitle)
                pBody.color = Design.TEXT; outcome?.let { c.drawText(it, Design.W / 2, 410f, pBody) }
                hint(c, context.getString(R.string.lab_saved_hint))
            }
        }
        if (fade < 1) c.restore()
    }

    private fun bandProblem(h: MuseHub?): String? = when {
        h == null || h.state == MuseHub.State.CONNECTING -> context.getString(R.string.muse_connecting)
        h.state == MuseHub.State.NO_HEADBAND -> context.getString(R.string.muse_no_headband)
        h.state == MuseHub.State.UNSUPPORTED -> context.getString(R.string.muse_unsupported)
        !snap.eegLive -> context.getString(R.string.muse_waiting)
        snap.upsideDown -> context.getString(R.string.muse_upside_down)
        else -> null
    }

    private fun hint(c: Canvas, s: String) = c.drawText(s, Design.W / 2, Design.H - Design.SAFE + 8, pDim.also { it.color = if (snap.upsideDown) Design.TEXT else Design.DIM })

    fun partName(p: LabPart): String = context.getString(when (p) {
        LabPart.MIND -> R.string.lab_part_mind
        LabPart.EYES -> R.string.lab_part_eyes
        LabPart.FACE -> R.string.lab_part_face
        LabPart.BREATH -> R.string.lab_part_breath
        LabPart.HOLD -> R.string.lab_part_hold
    })

    // ---- Intro, contact ----------------------------------------------------------------------------

    /** What to do, shown where the page has its own picture: the head does it, or the ring breathes. */
    private fun show(c: Canvas) {
        val t = kotlin.math.max(0.0, (frameMs - stageAt) / 1000 - 0.6)
        /** 0..1..0 over [len] s from [at], quick at both ends. */
        fun act(u: Double, at: Double, len: Double) = (min(u - at, at + len - u) / 0.15).coerceIn(0.0, 1.0).toFloat()
        when (part) {
            LabPart.EYES -> { val u = t % 5.2; host.drawModel(c, gaze = act(u, 0.6, 1.2) - act(u, 3.0, 1.2)) }
            LabPart.FACE -> { val u = t % 6.0; host.drawModel(c, brows = act(u, 0.4, 1.1), clench = act(u, 2.4, 1.1), blink = act(u, 4.4, 0.3)) }
            LabPart.MIND -> host.drawModel(c)
            else -> {
                val u = (1 - kotlin.math.cos(2 * Math.PI * t / 10)).toFloat() / 2
                line.color = Design.FAINT; line.strokeWidth = Design.STROKE; c.drawCircle(340f, 340f, 140f, line)
                fill.color = colour; c.drawCircle(340f, 340f, 48f + 80f * u, fill)
            }
        }
    }

    private fun intro(c: Canvas) {
        show(c)
        pTitle.textAlign = Paint.Align.LEFT; pBody.textAlign = Paint.Align.LEFT; pDim.textAlign = Paint.Align.LEFT
        c.drawText(partName(part), TEXT_X, 236f, pTitle)
        val (a, b) = when (part) {
            LabPart.MIND -> R.string.lab_intro_mind to R.string.lab_intro_mind2
            LabPart.EYES -> R.string.lab_intro_eyes to R.string.lab_intro_eyes2
            LabPart.FACE -> R.string.lab_intro_face to R.string.lab_intro_face2
            LabPart.BREATH -> R.string.lab_intro_breath to R.string.lab_intro_breath2
            LabPart.HOLD -> R.string.lab_intro_hold to R.string.lab_intro_hold2
        }
        var y = 300f
        pBody.color = Design.TEXT; pDim.color = Design.DIM
        for (l in wrap(context.getString(a), pBody, TEXT_W)) { c.drawText(l, TEXT_X, y, pBody); y += 42f }
        y += 16f
        for (l in wrap(context.getString(b), pDim, TEXT_W)) { c.drawText(l, TEXT_X, y, pDim); y += 42f }
        if (part == LabPart.EYES || part == LabPart.HOLD) {
            // a bell ends it with the eyes closed: say so when it could not be heard
            val v = io.github.bogdanr.polyorama.agent.audio.Volume
            if (v.muted() || (v.level() ?: 100) < QUIET_PCT) { y += 16f; for (l in wrap(context.getString(R.string.lab_quiet), pBody, TEXT_W)) { c.drawText(l, TEXT_X, y, pBody); y += 42f } }
        }
        pTitle.textAlign = Paint.Align.CENTER; pBody.textAlign = Paint.Align.CENTER; pDim.textAlign = Paint.Align.CENTER
        hint(c, context.getString(if (snap.upsideDown) R.string.muse_upside_down else R.string.lab_ok_start))
    }

    private val heartNeeded get() = part == LabPart.BREATH || part == LabPart.HOLD
    private val needed get() = if (heartNeeded) intArrayOf(0, 3) else intArrayOf(0, 1, 2, 3)
    private fun contact() = snap.eegLive && !snap.upsideDown && needed.all { host.contactMs[it] >= FIT_MS }
    /** The band already sits well: no second check. */
    private fun settled() = contact() && (!heartNeeded || snap.heartLocked)

    /** Contact on every electrode the part needs, and the heart for breath and holds. */
    private fun fit(c: Canvas, h: MuseHub?, now: Double) {
        if (settled() || contact() && now - stageAt > HEART_WAIT_MS) { startRun(now); return }
        val problem = bandProblem(h)
        val text = problem ?: when {
            snap.humming -> context.getString(R.string.muse_humming)
            host.contactMs[0] < FIT_MS || host.contactMs[3] < FIT_MS -> context.getString(R.string.relax_fit_ears)
            !contact() -> context.getString(R.string.lab_fit_forehead)
            else -> context.getString(R.string.relax_fit_heart)
        }
        host.drawContact(c, context.getString(R.string.lab_settle), if (problem == null && now - stageAt > FIT_SKIP_MS) "$text · OK" else text, needed)
    }

    // ---- Shared drawing -----------------------------------------------------------------------

    private fun drawSymbol(c: Canvas, s: Int, x: Float, y: Float, alpha: Float, scale: Float = 1f, colour: Int = Design.TEXT) {
        if (alpha <= 0f) return
        c.save(); c.translate(x, y); if (scale != 1f) c.scale(scale, scale)
        symbolPaint.color = colour
        symbolPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        symbolPaint.strokeWidth = SYMBOL_STROKE / scale
        c.drawPath(symbols[s], symbolPaint)
        c.restore()
    }

    private fun fixation(c: Canvas) { fill.color = Design.DIM; c.drawCircle(Design.W / 2, Design.H / 2, 5f, fill) }

    /** A ring around the centre that fills to [prog]. */
    private fun ring(c: Canvas, x: Float, y: Float, rad: Float, prog: Float, col: Int) {
        line.strokeWidth = Design.STROKE
        line.color = Design.FAINT; c.drawCircle(x, y, rad, line)
        line.color = col; r.set(x - rad, y - rad, x + rad, y + rad); c.drawArc(r, -90f, 360f * prog.coerceIn(0f, 1f), false, line)
    }

    // ---- The parts ----------------------------------------------------------------------------

    private abstract inner class PartRun {
        abstract fun start(now: Double)
        abstract fun frame(c: Canvas, now: Double, evs: List<String>)
        open fun key(k: Int, ok: Boolean, now: Double): Boolean = false
        /** One line for the end: what the wall saw of it. */
        open fun outcome(): String? = null
    }

    /** Mind reader (ML2): guided runs teach the guess, secret runs test it. */
    private inner class MindRun : PartRun() {
        private val plan = MindPlan.runs(seed)
        private val reader = MindReader()
        private var i = 0
        private var step = S.READY
        private var at = 0.0
        private var t0 = 0.0
        private var hintIdx = 0
        private var onsets = DoubleArray(0)
        private var answer = 0
        private var counted = -1
        private var guess: MindReader.Guess? = null
        @Volatile private var result: (() -> Unit)? = null
        private var busy = false

        private val r0 get() = plan[i]

        private fun to(s: S, now: Double) { step = s; at = now; pageAt = now }

        override fun start(now: Double) {
            log("plan", now, "runs" to plan.size, "guided" to MindPlan.GUIDED, "show_ms" to MindPlan.SHOW_MS, "fade_ms" to MindPlan.FADE_MS,
                "soa_ms" to MindPlan.SOA_MS, "jitter_ms" to MindPlan.JITTER_MS, "symbols" to SYMBOL_NAMES)
            to(S.READY, now)
        }

        override fun frame(c: Canvas, now: Double, evs: List<String>) {
            when (step) {
                S.READY -> {
                    c.drawText(context.getString(R.string.lab_run, i + 1, plan.size), Design.W / 2, 150f, pTitle)
                    if (r0.guided) {
                        c.drawText(context.getString(R.string.lab_count_this), Design.W / 2, 250f, pBody.also { it.color = Design.TEXT })
                        drawSymbol(c, r0.target, Design.W / 2, 420f, 1f)
                    } else c.drawText(context.getString(R.string.lab_secret), Design.W / 2, 360f, pBody.also { it.color = Design.TEXT })
                    hint(c, context.getString(R.string.lab_ok_start))
                }
                S.SHOW -> {
                    c.drawText(context.getString(R.string.lab_secret), Design.W / 2, 220f, pBody.also { it.color = Design.TEXT })
                    row(c, -1)
                    if (now - at > SHOW_ALL_MS) to(S.COUNT, now)
                }
                S.COUNT -> {
                    val u = ((now - at) / COUNT_MS).toFloat()
                    ring(c, Design.W / 2, Design.H / 2, 120f, u, colour)
                    hint(c, context.getString(R.string.lab_blink_hint))
                    if (u >= 1f) startFlashing(now)
                }
                S.FLASH -> flash(c, now)
                S.ASK -> ask(c)
                S.WAIT -> {
                    if (r0.guided) fixation(c) else c.drawText(context.getString(R.string.lab_thinking), Design.W / 2, 360f, pBody.also { it.color = Design.TEXT })
                    result?.let { result = null; it() }
                    if (!busy && step == S.WAIT) compute(now)
                }
                // the wall commits first; only then is the person asked (owner, 2026-12-25)
                S.GUESS -> {
                    val g = guess
                    if (g == null) {
                        c.drawText(context.getString(R.string.lab_guess_learning), Design.W / 2, 360f, pBody.also { it.color = Design.TEXT })
                        if (now - at > GUESS_MS) to(S.ASK, now)
                    } else {
                        c.drawText(context.getString(R.string.lab_guess), Design.W / 2, 200f, pBody.also { it.color = Design.TEXT })
                        drawSymbol(c, g.symbol, Design.W / 2, 400f, 1f, colour = Design.accent(3))
                        hint(c, context.getString(R.string.lab_guess_hint))
                    }
                }
            }
        }

        private fun startFlashing(now: Double) {
            t0 = now; hintIdx = 0
            onsets = DoubleArray(r0.flashes.size) { Double.NaN }
            counted = if (r0.guided) r0.target else if (hub?.demo == true) (0 until MindPlan.SYMBOLS).random() else -1
            log("run_start", now, "run" to i, "guided" to r0.guided, "target" to r0.target.takeIf { it >= 0 }, "rounds" to r0.rounds,
                "demo_pick" to counted.takeIf { hub?.demo == true && !r0.guided })
            to(S.FLASH, now)
        }

        private fun flash(c: Canvas, now: Double) {
            fixation(c)
            val t = now - t0
            val k = MindPlan.showing(r0, t, hintIdx)
            if (k >= 0) {
                hintIdx = k
                val f = r0.flashes[k]
                if (onsets[k].isNaN()) {
                    onsets[k] = now
                    val planned = t0 + f.atMs
                    log("flash", now, "run" to i, "i" to k, "sym" to f.symbol, "plan" to hub?.recMs(planned)?.let { Math.round(it * 100) / 100.0 },
                        "late" to (frameLate || now - planned > periodMs * 1.5))
                    if (f.symbol == counted) hub?.demoErp(now)
                }
                drawSymbol(c, f.symbol, Design.W / 2, Design.H / 2, MindPlan.alpha(f, t))
            }
            if (t >= r0.lengthMs) {
                log("run_end", now, "run" to i, "shown" to onsets.count { !it.isNaN() })
                answer = if (r0.guided) 10 else 0
                to(if (r0.guided) S.ASK else S.WAIT, now)
            }
        }

        private fun row(c: Canvas, selected: Int) {
            for (s in 0 until MindPlan.SYMBOLS) {
                val x = Design.W / 2 + (s - 2.5f) * 170f
                drawSymbol(c, s, x, 400f, 1f, 0.55f, if (s == selected) colour else Design.TEXT)
                if (s == selected) { fill.color = colour; c.drawRoundRect(x - 50, 486f, x + 50, 491f, 3f, 3f, fill) }
            }
        }

        private fun ask(c: Canvas) {
            if (r0.guided) {
                c.drawText(context.getString(R.string.lab_ask_count), Design.W / 2, 200f, pBody.also { it.color = Design.TEXT })
                drawSymbol(c, r0.target, Design.W / 2, 330f, 1f, 0.5f)
                c.drawText(answer.toString(), Design.W / 2, 560f, pClock)
            } else {
                c.drawText(context.getString(R.string.lab_ask_pick), Design.W / 2, 220f, pBody.also { it.color = Design.TEXT })
                row(c, answer)
            }
            hint(c, context.getString(R.string.lab_answer_hint))
        }

        override fun key(k: Int, ok: Boolean, now: Double): Boolean {
            when (step) {
                S.READY -> if (ok) { if (r0.guided) to(S.COUNT, now) else to(S.SHOW, now) } else return false
                S.ASK -> when {
                    k == KeyEvent.KEYCODE_DPAD_LEFT -> answer = if (r0.guided) maxOf(0, answer - 1) else (answer + MindPlan.SYMBOLS - 1) % MindPlan.SYMBOLS
                    k == KeyEvent.KEYCODE_DPAD_RIGHT -> answer = if (r0.guided) minOf(30, answer + 1) else (answer + 1) % MindPlan.SYMBOLS
                    ok -> {
                        answered(now)
                        if (r0.guided) to(S.WAIT, now) else next(now)
                    }
                    else -> return false
                }
                S.GUESS -> {
                    val g = guess
                    when {
                        g == null -> if (ok) to(S.ASK, now) else return false
                        ok -> { answer = g.symbol; answered(now); next(now) }
                        k == KeyEvent.KEYCODE_DPAD_RIGHT -> { answer = (g.symbol + 1) % MindPlan.SYMBOLS; to(S.ASK, now) }
                        k == KeyEvent.KEYCODE_DPAD_LEFT -> { answer = (g.symbol + MindPlan.SYMBOLS - 1) % MindPlan.SYMBOLS; to(S.ASK, now) }
                        else -> return false
                    }
                }
                else -> return false
            }
            return true
        }

        private fun answered(now: Double) =
            log("answer", now, "run" to i, "value" to answer, "true_count" to if (r0.guided) r0.count(r0.target) else null)

        /** No epochs for this run: a secret one still asks, so the recording can be read later. */
        private fun lost(now: Double) { log("epochs_lost", now, "run" to i); if (r0.guided) next(now) else to(S.ASK, now) }

        /** Once the history holds [MindReader.MARGIN_S] past the last flash: epochs, then learn or guess (off the UI thread). */
        private fun compute(now: Double) {
            val h = hub ?: run { next(now); return }
            val rate = 256
            val margin = (MindReader.MARGIN_S * rate).toInt()
            val got = h.withHistory { hist ->
                val shown = onsets.indices.filter { !onsets[it].isNaN() }
                if (shown.isEmpty()) return@withHistory null
                val idx = DoubleArray(shown.size) { hist.indexAt(onsets[shown[it]]) }
                if (hist.end < idx.last() + margin) return@withHistory Unit // not yet
                val from = (idx.first() - margin).toLong()
                val n = (idx.last() - from + margin).toInt()
                val raw = Array(MuseHistory.CH) { DoubleArray(n) }
                if (!hist.copy(from, n, raw)) return@withHistory null
                val filled = BooleanArray(n).also { hist.filledMask(from, n, it) }
                Triple(Triple(raw, from, filled), idx, IntArray(shown.size) { r0.flashes[shown[it]].symbol })
            }
            if (got == Unit) { if (now - at > 15_000) lost(now); return }
            @Suppress("UNCHECKED_CAST")
            val data = got as? Triple<Triple<Array<DoubleArray>, Long, BooleanArray>, DoubleArray, IntArray>
            if (data == null) { lost(now); return }
            busy = true
            val guided = r0.guided; val target = r0.target; val run = i
            Thread {
                val e = reader.epochs(data.first.first, data.first.second, data.second, data.third, data.first.third)
                val g = if (guided) { reader.learn(e, target); null } else reader.guess(e)
                result = {
                    busy = false
                    val t = SystemClock.elapsedRealtimeNanos() / 1e6
                    log("epochs", t, "run" to run, "kept" to e.kept, "of" to data.third.size, "targets" to reader.targetCount, "others" to reader.otherCount)
                    if (guided) next(t) else {
                        guess = g
                        if (g != null) log("guess", t, "run" to run, "sym" to g.symbol, "demo_pick" to counted.takeIf { it >= 0 },
                            "scores" to g.scores.map { if (it.isNaN()) null else Math.round(it * 1000) / 1000.0 }, "counts" to g.counts.toList(),
                            "margin" to Math.round(g.margin * 100) / 100.0)
                        to(S.GUESS, t)
                    }
                }
            }.apply { name = "muse-lab-guess"; isDaemon = true }.start()
        }

        private fun next(now: Double) {
            guess = null
            if (++i >= plan.size) { finishRun(now, done = true); return }
            to(S.READY, now)
        }
    }

    /** Eyes (ML3): a dot jumps left and right of the centre; then eyes closed (a soft note every 5 s) until the bell. */
    private inner class EyesRun : PartRun() {
        private val steps = EyesPlan.steps(seed)
        private var k = -1
        private var at = 0.0
        private var fromX = Design.W / 2
        private var toX = Design.W / 2
        private var notes = 0
        private var asked = 0; private var seen = 0; private var waiting = ""
        override fun outcome() = context.getString(R.string.lab_caught, seen, asked)

        override fun start(now: Double) { log("plan", now, "jumps" to EyesPlan.JUMPS, "hold_ms" to EyesPlan.HOLD_MS, "dx_px" to DOT_DX, "closed_ms" to EyesPlan.CLOSED_MS); next(now) }

        private fun next(now: Double) {
            if (k >= 0 && steps[k].kind == EyesPlan.Kind.CLOSED) { sound.call(); log("bell", now) }
            if (++k >= steps.size) { finishRun(now, done = true); return }
            val s = steps[k]; at = now
            fromX = toX; toX = Design.W / 2 + s.side.dx * DOT_DX
            hub?.demoGaze(now, if (s.kind == EyesPlan.Kind.LOOK) s.side.dx else 0)
            when (s.kind) {
                EyesPlan.Kind.LOOK -> if (s.side.dx == 0) waiting = "" else { waiting = if (s.side.dx < 0) "look_left" else "look_right"; asked++ }
                else -> waiting = ""
            }
            when (s.kind) {
                EyesPlan.Kind.LOOK -> log("dot", now, "side" to s.side.id, "late" to frameLate)
                EyesPlan.Kind.CLOSED -> log("close", now)
                EyesPlan.Kind.OPEN -> log("open", now)
            }
        }

        override fun frame(c: Canvas, now: Double, evs: List<String>) {
            if (waiting.isNotEmpty() && waiting in evs) { seen++; waiting = "" }
            if (now - at >= steps[k].ms) { next(now); if (k >= steps.size) return }
            val s = steps[k]
            val u = ((now - at) / MOVE_MS).coerceIn(0.0, 1.0).toFloat()
            val e = 1 - (1 - u) * (1 - u)
            val x = fromX + (toX - fromX) * e
            when (s.kind) {
                EyesPlan.Kind.LOOK -> {
                    fill.color = Design.TEXT; c.drawCircle(x, Design.H / 2, 14f, fill)
                    if (k < 3) c.drawText(context.getString(R.string.lab_eyes_follow), Design.W / 2, 200f, pBody.also { it.color = Design.DIM })
                }
                EyesPlan.Kind.CLOSED -> {
                    if (now - at >= notes * EyesPlan.NOTE_MS) { sound.note(notes++); log("note", now) }
                    val a = (1 - (now - at) / 3000.0).coerceIn(0.0, 1.0)
                    pBody.color = Design.TEXT; pBody.alpha = (255 * a).toInt()
                    c.drawText(context.getString(R.string.lab_eyes_close), Design.W / 2, 300f, pBody); pBody.alpha = 255
                    fixation(c)
                }
                EyesPlan.Kind.OPEN -> {
                    if (now - at < 3000) c.drawText(context.getString(R.string.lab_eyes_open), Design.W / 2, 260f, pBody.also { it.color = Design.TEXT })
                    fill.color = Design.TEXT; c.drawCircle(Design.W / 2, Design.H / 2, 14f, fill)
                }
            }
        }
    }

    /** Face (ML3): the cue fills a ring, then "now": eyebrows, frown, clench or a blink. */
    private inner class FaceRun : PartRun() {
        private val order = FacePlan.order(seed)
        private var k = 0
        private var at = 0.0
        private var phase = -1 // 0 cue, 1 now, 2 rest
        private var asked = 0; private var seen = 0; private var waiting = false
        override fun outcome() = context.getString(R.string.lab_caught, seen, asked)

        override fun start(now: Double) {
            log("plan", now, "each" to FacePlan.EACH, "cue_ms" to FacePlan.CUE_MS, "do_ms" to FacePlan.DO_MS, "rest_ms" to FacePlan.REST_MS)
            at = now
        }

        override fun frame(c: Canvas, now: Double, evs: List<String>) {
            var t = now - at
            if (t >= FacePlan.TRIAL_MS) {
                if (++k >= order.size) { finishRun(now, done = true); return }
                at = now; t = 0.0; phase = -1
            }
            val g = order[k]
            if (waiting && evs.any { it == g.id || g == FacePlan.Gesture.BLINK && it == "double_blink" }) { seen++; waiting = false }
            val p = when { t < FacePlan.CUE_MS -> 0; t < FacePlan.CUE_MS + FacePlan.DO_MS -> 1; else -> 2 }
            if (p != phase) {
                phase = p
                when (p) {
                    0 -> { waiting = false; log("cue", now, "trial" to k, "gesture" to g.id) }
                    1 -> {
                        if (g != FacePlan.Gesture.FROWN) { asked++; waiting = true } // the band cannot tell a frown
                        log("now", now, "trial" to k, "gesture" to g.id, "late" to frameLate); hub?.demoFace(now, g.id) }
                    2 -> log("rest", now, "trial" to k)
                }
            }
            val text = context.getString(when (g) {
                FacePlan.Gesture.BROWS -> R.string.lab_face_brows
                FacePlan.Gesture.FROWN -> R.string.lab_face_frown
                FacePlan.Gesture.CLENCH -> R.string.lab_face_clench
                FacePlan.Gesture.BLINK -> R.string.lab_face_blink
            })
            when (p) {
                0 -> {
                    c.drawText(text, Design.W / 2, 240f, pLabelC.also { it.color = Design.TEXT })
                    ring(c, Design.W / 2, 420f, 70f, (t / FacePlan.CUE_MS).toFloat(), Design.TEXT)
                }
                1 -> {
                    c.drawText(text, Design.W / 2, 240f, pLabelC.also { it.color = Design.DIM })
                    ring(c, Design.W / 2, 420f, 70f, 1f, colour)
                    c.drawText(context.getString(R.string.lab_face_now), Design.W / 2, 432f, pBody.also { it.color = colour })
                }
                else -> fixation(c)
            }
        }
    }

    /** Breath (ML3): two minutes with the pacer, then a minute free with OK at each breath in. */
    private inner class BreathRun : PartRun() {
        private var at = 0.0
        private var phase = -1
        private var cycle = -1
        private var inhaling = false
        private var pressAt = -1e9

        override fun start(now: Double) {
            log("plan", now, "in_ms" to BreathPlan.IN_MS, "out_ms" to BreathPlan.OUT_MS, "paced_ms" to BreathPlan.PACED_MS, "free_ms" to BreathPlan.FREE_MS)
            at = now
        }

        override fun frame(c: Canvas, now: Double, evs: List<String>) {
            val t = now - at
            if (t >= BreathPlan.PACED_MS + BreathPlan.FREE_MS) { finishRun(now, done = true); return }
            if (t < BreathPlan.PACED_MS) {
                if (phase != 0) { phase = 0; log("paced", now) }
                val period = BreathPlan.IN_MS + BreathPlan.OUT_MS
                val cy = (t / period).toInt()
                val inNow = t % period < BreathPlan.IN_MS
                if (cy != cycle || inNow != inhaling) {
                    cycle = cy; inhaling = inNow
                    log(if (inNow) "inhale" else "exhale", now)
                }
                val rad = (140 + 110 * BreathPlan.lungs(t)).toFloat()
                line.color = colour; line.strokeWidth = Design.STROKE
                c.drawCircle(Design.W / 2, Design.H / 2, rad, line)
                if (cy < 3) c.drawText(context.getString(if (inNow) R.string.lab_breath_in else R.string.lab_breath_out), Design.W / 2, Design.H / 2 + 12, pBody.also { it.color = Design.DIM })
            } else {
                if (phase != 1) { phase = 1; log("free", now) }
                c.drawText(context.getString(R.string.lab_breath_free), Design.W / 2, 160f, pBody.also { it.color = Design.TEXT })
                line.color = Design.FAINT; line.strokeWidth = Design.STROKE
                c.drawCircle(Design.W / 2, Design.H / 2 + 40, 160f, line)
                val u = ((now - pressAt) / 600.0).toFloat()
                if (u in 0f..1f) { line.color = colour; line.alpha = (255 * (1 - u)).toInt(); c.drawCircle(Design.W / 2, Design.H / 2 + 40, 160f + 40 * u, line); line.alpha = 255 }
                ring(c, Design.W / 2, Design.H / 2 + 40, 172f, ((t - BreathPlan.PACED_MS) / BreathPlan.FREE_MS).toFloat(), Design.DIM)
            }
        }

        override fun key(k: Int, ok: Boolean, now: Double): Boolean {
            if (!ok || phase != 1) return false
            pressAt = now; log("inhale_key", now)
            return true
        }
    }

    /** Breath hold (ML3): a quiet minute, a 30 s hold, recovery, a 60 s hold, recovery. */
    private inner class HoldRun : PartRun() {
        private val steps = HoldPlan.steps
        private var k = -1
        private var at = 0.0
        private var holdNo = 0
        private var byTarget = false
        private var waitOkUntil = 0.0

        override fun start(now: Double) {
            log("plan", now, "steps" to steps.map { "${it.kind.id}:${(it.ms / 1000).toInt()}" })
            next(now)
        }

        private fun next(now: Double) {
            if (++k >= steps.size) { finishRun(now, done = true); return }
            at = now
            val s = steps[k]
            when (s.kind) {
                HoldPlan.Kind.HOLD -> { holdNo++; byTarget = false; log("hold_start", now, "hold" to holdNo, "target_s" to (s.ms / 1000).toInt(), "late" to frameLate) }
                else -> log(s.kind.id, now)
            }
        }

        override fun frame(c: Canvas, now: Double, evs: List<String>) {
            val s = steps[k]
            val t = now - at
            if (t >= s.ms) {
                if (s.kind == HoldPlan.Kind.HOLD) {
                    log("hold_target", now, "hold" to holdNo); sound.call(); byTarget = true; waitOkUntil = now + 20_000
                }
                next(now); if (k >= steps.size) return
            }
            val st = steps[k]
            val tt = now - at
            when (st.kind) {
                HoldPlan.Kind.QUIET, HoldPlan.Kind.RECOVER -> {
                    val say = if (st.kind == HoldPlan.Kind.RECOVER && byTarget && tt < 4000) R.string.lab_hold_breathe
                        else if (st.kind == HoldPlan.Kind.QUIET) R.string.lab_hold_quiet else R.string.lab_hold_recover
                    c.drawText(context.getString(say), Design.W / 2, 220f, pBody.also { it.color = Design.TEXT })
                    ring(c, Design.W / 2, 430f, 110f, (tt / st.ms).toFloat(), Design.DIM)
                }
                HoldPlan.Kind.READY -> {
                    c.drawText(context.getString(R.string.lab_hold_ready), Design.W / 2, 220f, pBody.also { it.color = Design.TEXT })
                    val left = ((st.ms - tt) / 1000).toInt() + 1
                    c.drawText(left.toString(), Design.W / 2, 470f, pClock)
                }
                HoldPlan.Kind.HOLD -> {
                    c.drawText(context.getString(R.string.lab_hold_hold), Design.W / 2, 220f, pBody.also { it.color = Design.TEXT })
                    ring(c, Design.W / 2, 430f, 130f, (tt / st.ms).toFloat(), colour)
                    c.drawText((tt / 1000).toInt().toString(), Design.W / 2, 470f, pClock)
                }
            }
        }

        override fun key(k: Int, ok: Boolean, now: Double): Boolean {
            if (!ok) return false
            val s = steps[this.k]
            when {
                s.kind == HoldPlan.Kind.HOLD -> { log("hold_end", now, "hold" to holdNo, "held_ms" to Math.round(now - at)); next(now) }
                now < waitOkUntil -> { log("breath_ok", now, "hold" to holdNo); waitOkUntil = 0.0 }
                else -> return false
            }
            return true
        }
    }

    companion object {
        /** ms of steady contact that count as settled, on every Muse page. */
        const val FIT_MS = 2000f
        private const val TEXT_X = 640f
        private const val TEXT_W = Design.W - Design.SAFE - TEXT_X
        /** The app name the profiles' sessions use (MuseWho). */
        const val APP = "lab"
        val SYMBOL_NAMES = listOf("circle", "triangle", "square", "star", "cross", "wave")
        const val QUIET_PCT = 20
        const val FIT_SKIP_MS = 20_000.0
        const val HEART_WAIT_MS = 25_000.0
        const val SHOW_ALL_MS = 4000.0
        const val COUNT_MS = 3000.0
        const val GUESS_MS = 4000.0
        const val MOVE_MS = 80.0
        const val DOT_DX = 420
        const val SYMBOL_STROKE = 6f
        /** Every symbol is drawn with the same line length, so none is brighter than another. */
        const val SYMBOL_LENGTH = 600f

        private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }

        private fun wrap(s: String, p: Paint, maxW: Float): List<String> {
            val out = ArrayList<String>(); var cur = ""
            for (w in s.split(' ')) {
                val t = if (cur.isEmpty()) w else "$cur $w"
                if (p.measureText(t) > maxW && cur.isNotEmpty()) { out += cur; cur = w } else cur = t
            }
            if (cur.isNotEmpty()) out += cur
            return out
        }

        /** The six symbols around (0, 0), each scaled to [SYMBOL_LENGTH] of line. */
        private fun buildSymbols(): List<Path> {
            val raw = ArrayList<Path>()
            raw += Path().apply { addCircle(0f, 0f, 100f, Path.Direction.CW) }
            raw += Path().apply {
                for (i in 0..2) { val a = -PI / 2 + i * 2 * PI / 3; val x = (100 * cos(a)).toFloat(); val y = (100 * sin(a)).toFloat() + 15f; if (i == 0) moveTo(x, y) else lineTo(x, y) }
                close()
            }
            raw += Path().apply { addRect(-80f, -80f, 80f, 80f, Path.Direction.CW) }
            raw += Path().apply {
                for (i in 0 until 10) {
                    val a = -PI / 2 + i * PI / 5; val rr = if (i % 2 == 0) 100.0 else 42.0
                    val x = (rr * cos(a)).toFloat(); val y = (rr * sin(a)).toFloat() + 8f
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            raw += Path().apply { moveTo(-100f, 0f); lineTo(100f, 0f); moveTo(0f, -100f); lineTo(0f, 100f) }
            raw += Path().apply {
                for (i in 0..60) { val x = -110f + 220f * i / 60; val y = (45 * sin(2 * PI * 2 * i / 60)).toFloat(); if (i == 0) moveTo(x, y) else lineTo(x, y) }
            }
            return raw.map { p ->
                val pm = PathMeasure(p, false)
                var len = 0f
                do { len += pm.length } while (pm.nextContour())
                val k = if (len > 0) SYMBOL_LENGTH / len else 1f
                Path(p).apply { transform(Matrix().apply { setScale(k, k) }) }
            }
        }
    }
}
