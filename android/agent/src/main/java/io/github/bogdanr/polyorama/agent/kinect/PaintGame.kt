package io.github.bogdanr.polyorama.agent.kinect

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.paint.Brush
import io.github.bogdanr.polyorama.core.paint.ClapDetector
import io.github.bogdanr.polyorama.core.paint.Framing
import io.github.bogdanr.polyorama.core.paint.Palette
import io.github.bogdanr.polyorama.core.paint.PenPlane
import io.github.bogdanr.polyorama.core.paint.HeardClaps
import io.github.bogdanr.polyorama.core.paint.PaintStudio
import io.github.bogdanr.polyorama.core.paint.Pots
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Light painting on the Kinect wall (plan `2026-10-30-polyorama-light-painting-v1`): runs on the
 * unit with the camera, only while [open] (PaintActivity in front), like [FightGame].
 *
 * There is no ticker: the screen's GL thread calls [step] every frame, which reads the hub's
 * bodies predicted only [leadMs] ahead (not the hub's 110 ms: that prediction overshoots every turn
 * and stop, and the line wobbled, owner 2026-11-03) and feeds every hand to the [studio]. The
 * reach (the air canvas) comes from the smoothed depths, never predicted, so the brush doesn't
 * flicker on and off at the plane. Strokes
 * then come at the screen's rate, not the feed's 30 Hz, so curves stay round. Only each person's own
 * right hand paints (the tracker's `rightHand`, held while a stroke is under way so a hand crossing
 * the body doesn't swap brushes mid-line); the left one works the pots. It also feeds the two
 * gestures: both hands above the head (the clear's countdown) and claps (the save), and plays the
 * few sounds ([PaintSfx]) as the studio's counters move.
 *
 * Claps are heard, not seen: painters face the wall with their backs to the Kinect, so the body
 * hides hands that clap in front of the chest. The microphones ([ClapEar], [HeardClaps]) count them;
 * only without mics does the camera's [ClapDetector] stand in.
 *
 * [trace] records the brush hands for a few seconds (`files/paint-trace.csv`): what the camera saw,
 * what was smoothed and predicted, and where the paint went, to tune the lag and shake against real
 * strokes on the host.
 *
 * A save is a PNG of the canvas in `files/artworks/` (the gallery's Atelier collection, plan P3,
 * reads them from there).
 */
class PaintGame(private val svc: AgentService) {
    val studio = PaintStudio()

    @Volatile var open = false
        private set

    /** GL thread only. */
    private val snap = BodySnap()
    private val q = FloatArray(3)
    private val clapDetectors = HashMap<Int, ClapDetector>()
    /** Per person, the point index of the hand that paints (latched while it paints). */
    private val brushHand = HashMap<Int, Int>()
    /** Per person, when the tracker first had them (PK4: a camera clap counts only from someone tracked a while). */
    private val firstSeen = HashMap<Int, Long>()
    private val heardClaps = HeardClaps()
    /** How far ahead the hands are predicted, ms (`POST ?action=lead&ms=`, for tuning at the wall). */
    @Volatile var leadMs = LEAD_MS
    /** Tracing until this elapsedRealtime (0 = not); the lines so far (GL thread). */
    @Volatile private var traceUntil = 0L
    private var trace: StringBuilder? = null
    private val qr = FloatArray(3)
    private val qs = FloatArray(3)
    private val sfx = PaintSfx().apply {
        onPlay = { at, ms -> heardClaps.playing(at, ms) }
        onStrike = { heardClaps.struck(it) }
    }
    private val ear by lazy { ClapEar(svc.kinect) }
    private var heard = 0; private var savesHeard = 0; private var savedAtHeard = 0L; private var undosHeard = 0; private var picksHeard = 0
    private var splatsHeard = 0; private var flungHeard = 0; private var touchesHeard = 0; private var liftsHeard = 0

    @Volatile var savedCount = 0
        private set
    @Volatile var lastSaved: String? = null
        private set

    fun hasCamera() = svc.cluster.kinectSource()

    /** The saved paintings as an art gallery collection, for the other walls ([PaintGallery]). */
    val gallery = PaintGallery(svc)

    /** At start, on the wall with the camera: the collection of what was painted before. */
    fun publishLater() {
        Thread({
            try { Thread.sleep(GALLERY_AFTER_MS); if (hasCamera()) gallery.publish() } catch (_: InterruptedException) {}
        }, "paint-gallery").apply { isDaemon = true }.start()
    }

    /** Starts and stops the sound and the microphones, one after the other, off the screen's threads. */
    private val audio = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "paint-audio") }

    /** The screen's frame timing (owner 2026-11-03: "a significant performance problem"). */
    val frames = PaintFrames()

    @Synchronized
    fun start() {
        if (open) return
        synchronized(studio.lock) {
            studio.clear()
            studio.mouseGone(); studio.painters.remove(PaintStudio.MOUSE_ID)
            mouseIn.clear(); mouseNow = null
            heard = studio.clapsHeard; savesHeard = studio.saves; savedAtHeard = studio.savedAt
            undosHeard = studio.undos; picksHeard = studio.picks
            splatsHeard = studio.splats; flungHeard = studio.flung
            touchesHeard = studio.touches; liftsHeard = studio.lifts
            studio.notes.clear()
        }
        clapDetectors.clear(); brushHand.clear(); firstSeen.clear()
        open = true
        // The synth and the Kinect's microphones take seconds to start (2.4 s of a stuck main
        // thread on p4): off the screen's threads, in order with the stop.
        audio.execute { sfx.start(); ear.start() }
        frames.reset()
        demoNext?.let { demoNext = null; demo(it) }
        AgentLog.add("paint: open")
    }

    @Synchronized
    fun stop() {
        if (!open) return
        open = false
        audio.execute { ear.stop(); sfx.stop() }
        val n = synchronized(studio.lock) { studio.strokes.size }
        AgentLog.add("paint: closed ($n strokes)")
    }

    /** OK on the remote or the API: a fresh black wall. */
    fun clear() {
        if (!open) return
        synchronized(studio.lock) { studio.clear() }
        AgentLog.add("paint: cleared")
    }

    /** Enter on a keyboard, held or let go: the countdown to a fresh wall ([PaintStudio.clearKey]). */
    fun clearKey(held: Boolean) = synchronized(studio.lock) { studio.clearKey(held && open, SystemClock.elapsedRealtime()) }

    // ---- the mouse (plan mouse v1) ----------------------------------------------------------------

    private class MouseAt(val x: Float, val y: Float, val pressed: Boolean, val atMs: Long)
    /** Every point the mouse went through since the last frame (a fast stroke has several a frame). */
    private val mouseIn = java.util.concurrent.ConcurrentLinkedQueue<MouseAt>()
    /** GL thread: where it is now (null = not in use), when it last got there, and the last time the studio was given. */
    private var mouseNow: MouseAt? = null
    private var mouseFed = 0L

    /** The mouse at ([x], [y]) (picture heights), its left button [pressed], at [uptimeMs] (the event's own time). */
    fun mouse(x: Float, y: Float, pressed: Boolean, uptimeMs: Long) {
        if (open) mouseIn.add(MouseAt(x, y, pressed, uptimeMs + SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()))
    }

    /** Under the studio's lock, once a frame: the mouse's way since the last one, then where it rests, until it is left alone. */
    private fun feedMouse(now: Long) {
        while (true) {
            val m = mouseIn.poll() ?: break
            mouseNow = m
            mouseFed = minOf(maxOf(m.atMs, mouseFed + 1), maxOf(now, mouseFed))
            studio.mouse(m.x, m.y, m.pressed, mouseFed)
        }
        val m = mouseNow ?: return
        if (!m.pressed && now - m.atMs > MOUSE_REST_MS) { studio.mouseGone(); mouseNow = null; return }
        if (now > mouseFed) { mouseFed = now; studio.mouse(m.x, m.y, m.pressed, now) }
    }

    /** A frame without the camera (none here, or nothing from it yet): the mouse, the keyboard's clear and the music go on. */
    private fun withoutCamera(w: Int, h: Int) = synchronized(studio.lock) {
        studio.aspect = w / h.toFloat()
        val now = SystemClock.elapsedRealtime()
        feedMouse(now)
        studio.sweep(now)
        sounds()
    }

    /** One drawn frame on a [w] x [h] picture (GL thread): every hand in view into the studio. */
    fun step(w: Int, h: Int) {
        if (!open || w <= 0 || h <= 0) return
        if (demoAt != 0L) {
            synchronized(studio.lock) {
                studio.aspect = w / h.toFloat()
                val now = SystemClock.elapsedRealtime()
                demoStep(now)
                studio.sweep(now)
                sounds()
            }
            return
        }
        val kb = svc.kinect
        if (!kb.enabled || kb.state?.optBoolean("present") != true) return withoutCamera(w, h)
        val hub = kb.body
        hub.lease(2500) // the feed runs while the screen draws, and idles 2.5 s after
        val now = SystemClock.elapsedRealtime()
        if (!hub.snapshot(snap, now + leadMs)) return withoutCamera(w, h)
        frames.feed(snap.frameMs, now)
        val r = snap.room
        val fh = h.toFloat()
        synchronized(studio.lock) {
            studio.aspect = w / fh
            val hearing = ear.live
            while (true) {
                val c = ear.claps.poll() ?: break
                val ok = heardClaps.accept(c.atMs, c.fromSpeaker, snap.n, now)
                if (ok) studio.clap(now)
                AgentLog.add("paint: clap heard" + (if (c.azDeg.isNaN()) "" else " at ${Math.round(c.azDeg)}°") +
                    if (ok) ", ${studio.clapCount(now)}/${PaintStudio.CLAPS_TO_SAVE}" else if (c.fromSpeaker) ", speaker: ignored" else ", ignored")
            }
            for (i in 0 until snap.n) {
                val p = snap.people[i]
                studio.handsUp(p.id, handsUp(p), now)
                val c = clapDetectors.getOrPut(p.id) { ClapDetector() }
                val since = firstSeen.getOrPut(p.id) { now }
                if (!hearing && c.update(p.smooth, Staples.HAND0 * 3, p.seen(Staples.HAND0), p.smooth, Staples.HAND1 * 3, p.seen(Staples.HAND1), now)) {
                    val counted = studio.clap(now, p.id, now - since)
                    AgentLog.add("paint: clap " + (if (counted) "${studio.clapCount(now)}/${PaintStudio.CLAPS_TO_SAVE}" else "ignored (new person)") + " (#${p.id})")
                }
                val body = bodyZ(p)  // smoothed, like the hand's depth below
                if (body.isNaN()) continue
                // The brush hand: the person's own right, unless the current one is mid-stroke.
                val own = if (p.leftHand == Staples.HAND0) Staples.HAND1 else Staples.HAND0
                val painting = studio.hands[p.id * 2]?.stroke != null
                val right = if (painting) brushHand[p.id] ?: own else own
                brushHand[p.id] = right
                for (side in 0..1) {
                    val k = if (side == 0) right else if (right == Staples.HAND0) Staples.HAND1 else Staples.HAND0
                    if (!p.known(k)) continue
                    val o = k * 3
                    if (!r.toWallPx(p.pred[o], p.pred[o + 1], p.pred[o + 2], snap.pitchDeg, w, h, q)) continue
                    val reach = p.smooth[o + 2] - body
                    studio.hand(p.id, side, q[0] / fh, q[1] / fh, reach, p.stature, p.seen(k), now, paints = side == 0)
                    if (side == 0 && trace != null) traceLine(p, o, reach, now, w, h)
                }
            }
            feedMouse(now)
            studio.sweep(now)
            sounds()
        }
        if (trace != null && now >= traceUntil) traceEnd()
        else if (trace == null && traceUntil > now) trace = StringBuilder(TRACE_HEAD)
        if (clapDetectors.size > 16) clapDetectors.keys.retainAll((0 until snap.n).map { snap.people[it].id }.toSet())
        if (brushHand.size > 16) brushHand.keys.retainAll((0 until snap.n).map { snap.people[it].id }.toSet())
        if (firstSeen.size > 16) firstSeen.keys.retainAll((0 until snap.n).map { snap.people[it].id }.toSet())
    }

    /** Under the studio's lock: a sound for whatever the counters say happened since last frame. */
    private fun sounds() {
        val s = studio
        if (s.clapsHeard != heard) { heard = s.clapsHeard; if (!ear.live && s.saves == savesHeard && s.savedAt == savedAtHeard) sfx.clap(s.clapCount(SystemClock.elapsedRealtime())) }
        if (s.savedAt != savedAtHeard) {
            savedAtHeard = s.savedAt
            if (s.saveUnchanged) { sfx.unchanged(); AgentLog.add("paint: unchanged since the last save") } else sfx.saved()
        }
        savesHeard = s.saves
        if (s.undos != undosHeard) { undosHeard = s.undos; sfx.undo() }
        if (s.picks != picksHeard) { picksHeard = s.picks; sfx.picked() }
        if (s.splats != splatsHeard) { splatsHeard = s.splats; sfx.splat(s.splatPower) }
        if (s.flung != flungHeard) { flungHeard = s.flung; sfx.patter() }
        if (s.touches != touchesHeard) { touchesHeard = s.touches; sfx.touch() }
        if (s.lifts != liftsHeard) { liftsHeard = s.lifts; sfx.lift() }
        while (true) { val n = s.notes.removeFirstOrNull() ?: break; sfx.note(n.pitch, n.vel, n.inst) }
    }

    /** Both hands above the head (room y is up). */
    private fun handsUp(p: BodySnap.P): Boolean {
        if (!p.known(Staples.HEAD) || !p.known(Staples.HAND0) || !p.known(Staples.HAND1)) return false
        val head = p.smooth[Staples.HEAD * 3 + 1] + UP_ABOVE_HEAD
        return p.smooth[Staples.HAND0 * 3 + 1] > head && p.smooth[Staples.HAND1 * 3 + 1] > head
    }

    /**
     * Writes the canvas the renderer read back ([rgba], bottom row first, [w] x [h]) as a PNG, off
     * the GL thread, cropped round what was painted ([Framing]).
     */
    fun save(rgba: ByteBuffer, w: Int, h: Int) {
        Thread({
            try {
                val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                // The canvas's alpha is its layers' bookkeeping (core Layers), not the picture's.
                for (i in 3 until w * h * 4 step 4) rgba.put(i, -1)
                rgba.position(0)
                raw.copyPixelsFromBuffer(rgba)
                val bmp = Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { preScale(1f, -1f) }, false)
                raw.recycle()
                val c = crop(bmp)
                val framed = if (c[0] == 0 && c[1] == 0 && c[2] == w && c[3] == h) bmp
                    else Bitmap.createBitmap(bmp, c[0], c[1], c[2] - c[0], c[3] - c[1]).also { bmp.recycle() }
                val dir = File(svc.filesDir, ARTWORKS).apply { mkdirs() }
                val name = "paint-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".png"
                val png = File(dir, name)
                png.outputStream().use { framed.compress(Bitmap.CompressFormat.PNG, 100, it) }
                AgentLog.add("paint: saved $name (${framed.width}x${framed.height} of ${w}x$h)")
                framed.recycle()
                savedCount++
                lastSaved = name
                synchronized(studio.lock) { gallery.record(png, studio, SystemClock.elapsedRealtime()) }
                gallery.publish()
            } catch (t: Throwable) {
                io.github.bogdanr.polyorama.agent.CrashLog.caught("paint save", t)
            }
        }, "paint-save").start()
    }

    /** The frame round [bmp]'s lit pixels (any channel above [LIT]). */
    private fun crop(bmp: Bitmap): IntArray {
        val w = bmp.width; val h = bmp.height
        val row = IntArray(w)
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var first = -1; var last = -1
            for (x in 0 until w) {
                val p = row[x]
                if ((p shr 16 and 0xFF) > LIT || (p shr 8 and 0xFF) > LIT || (p and 0xFF) > LIT) { if (first < 0) first = x; last = x }
            }
            if (first < 0) continue
            if (y < minY) minY = y
            maxY = y
            if (first < minX) minX = first
            if (last > maxX) maxX = last
        }
        return Framing.frame(minX, minY, maxX, maxY, w, h)
    }

    // ---- demo: a ghost paints every brush ----------------------------------------------------------

    @Volatile private var demoAt = 0L
    private var demoMoves = emptyList<Move>()
    /** What a demo asked for before the screen was open paints: every brush, or the colours' layers. */
    @Volatile var demoLayers = false
    /** A demo asked for before the screen was open (quiet or not): it starts with the screen. */
    @Volatile var demoNext: Boolean? = null

    /**
     * `POST /api/games/paint?action=demo`: a ghost paints one stroke with every brush (no camera
     * needed), or with `what=layers` colours over colours until they are white, and over the white.
     */
    fun demo(quiet: Boolean = false): Boolean {
        if (!open) return false
        sfx.muted = quiet
        demoMoves = if (demoLayers) layerMoves else brushMoves
        demoAt = SystemClock.elapsedRealtime()
        AgentLog.add("paint: demo" + if (quiet) " (quiet)" else "")
        return true
    }

    /** One move of the demo: [brush] in [color] for [ms]; [path] gives x, y, down (1/0) at u 0..1. */
    private class Move(val brush: Brush, val color: Int, val ms: Long, val path: (Float) -> FloatArray)

    /** Bands of colour, each laid as a zigzag, one over the other; then lines, a splat and a rainbow on them. */
    private val layerMoves: List<Move> by lazy {
        val c = Palette.COLORS
        fun band(color: Int, x0: Float, x1: Float, y0: Float, y1: Float) = Move(Brush.NEON, color, 1500) { u ->
            val f = (u * 7) % 2f
            floatArrayOf(x0 + (x1 - x0) * (if (f < 1f) f else 2f - f), y0 + (y1 - y0) * u, 1f)
        }
        fun line(b: Brush, color: Int, x: Float) = Move(b, color, 700) { u -> floatArrayOf(x + 0.02f * kotlin.math.sin(u * 9f), 0.15f + 0.7f * u, 1f) }
        listOf(
            band(c[0], 0.1f, 1.4f, 0.25f, 0.5f), band(c[2], 0.1f, 1.4f, 0.3f, 0.55f), band(c[1], 0.1f, 1.4f, 0.35f, 0.6f), band(c[6], 0.7f, 1.4f, 0.4f, 0.65f),
            line(Brush.NEON, c[0], 0.2f), line(Brush.NEON, c[1], 0.35f), line(Brush.NEON, c[2], 0.5f), line(Brush.NEON, c[3], 0.65f),
            line(Brush.NEON, c[4], 0.8f), line(Brush.NEON, c[5], 0.95f), line(Brush.SPLASH, c[2], 1.1f), line(Brush.NEON, Palette.RAINBOW, 1.25f),
            // across them all, on what is white and what is coloured again
            Move(Brush.NEON, c[5], 1200) { u -> floatArrayOf(0.1f + 1.3f * u, 0.45f + 0.03f * kotlin.math.sin(u * 20f), 1f) },
        )
    }

    private val brushMoves: List<Move> by lazy {
        val c = Palette.COLORS
        fun at(x: Float, y: Float, down: Boolean) = floatArrayOf(x, y, if (down) 1f else 0f)
        listOf(
            // a figure eight, top left
            Move(Brush.NEON, c[0], 2600) { u -> val a = u * 6.2832f; at(0.32f + 0.17f * kotlin.math.sin(a), 0.26f + 0.1f * kotlin.math.sin(2 * a), true) },
            // three throws, top right (each: a short lift, then the hand thrown at the wall)
            Move(Brush.SPLASH, c[2], 2400) { u -> val k = (u * 3).toInt().coerceAtMost(2); val f = u * 3 - k
                at(1.0f + 0.14f * k, 0.22f + 0.07f * (k % 2), f > 0.35f) },
            // a fast flick under them
            Move(Brush.SPLASH, c[1], 450) { u -> at(0.8f + 0.55f * u, 0.45f - 0.05f * u, u > 0.1f) },
            // a petal near the canvas's middle, mirrored four ways
            Move(Brush.MIRROR, c[4], 2200) { u -> val a = u * 3.1416f; at(0.74f + 0.06f * kotlin.math.sin(a), 0.44f - 0.2f * u, true) },
            // a wave, bottom left
            Move(Brush.NEON, c[3], 1600) { u -> at(0.15f + 0.4f * u, 0.63f + 0.05f * kotlin.math.sin(u * 9f), true) },
            // a rising zigzag through the scale, bottom middle
            Move(Brush.MUSIC, c[5], 3000) { u -> at(0.65f + 0.45f * u, 0.82f - 0.6f * (if (u < 0.5f) u * 2 else 2 - u * 2) * 0.6f, true) },
            // the eraser through the figure eight
            Move(Brush.ERASER, c[0], 900) { u -> at(0.2f + 0.25f * u, 0.18f + 0.16f * u, true) },
        )
    }

    /** Under the studio's lock: the ghost's hand this frame (a short lift between moves so strokes part). */
    private fun demoStep(now: Long) {
        var t = now - demoAt
        for (m in demoMoves) {
            val all = m.ms + DEMO_LIFT_MS
            if (t >= all) { t -= all; continue }
            val p = studio.painter(DEMO_ID, now)
            p.brush = m.brush; p.color = m.color
            val lifting = t < DEMO_LIFT_MS
            val u = if (lifting) 0f else (t - DEMO_LIFT_MS).toFloat() / m.ms
            val q = m.path(u)
            val down = !lifting && q[2] > 0.5f
            // A splash comes down as a throw: the reach jumps past the plane in a few frames. The
            // hand pushes on and back along each move, so the brush swells and thins with it.
            val arm = PenPlane.armOf(DEMO_STATURE)
            val reach = if (down) arm * (0.4f + 0.4f * kotlin.math.sin(u * 3.1416f)) else 0f
            studio.hand(DEMO_ID, 0, demoX(q[0]), q[1], reach, DEMO_STATURE, true, now)
            return
        }
        studio.hand(DEMO_ID, 0, demoX(0.74f), 0.5f, 0f, DEMO_STATURE, true, now)
        demoAt = 0L
        sfx.muted = false
        AgentLog.add("paint: demo done")
    }

    /** `POST /api/games/paint?action=splash&v=`: Splash's sound ([PaintSfx.SPLASHES]); plays a soft and a hard throw with it. */
    fun splashSound(v: Int): String {
        sfx.splashSound(v)
        sfx.splat(0.3f)
        Thread {
            try { Thread.sleep(900); sfx.splat(0.9f) } catch (_: InterruptedException) {}
        }.start()
        AgentLog.add("paint: splash sound ${PaintSfx.SPLASHES[sfx.splash].id}")
        return PaintSfx.SPLASHES[sfx.splash].id
    }

    /** The demo's paths are laid out on a canvas 0..[DEMO_W] wide: onto the canvas between the rails. */
    private fun demoX(x: Float): Float {
        val l = Pots.canvasX(); val r = Pots.railX(studio.aspect)
        return l + x / DEMO_W * (r - l)
    }

    /** `POST /api/games/paint?action=trace&s=`: record the brush hands for [s] seconds. */
    fun trace(s: Int): Boolean {
        if (!open) return false
        traceUntil = SystemClock.elapsedRealtime() + s.coerceIn(1, 120) * 1000L
        AgentLog.add("paint: tracing ${s}s")
        return true
    }

    /**
     * One brush hand this frame, wall px (raw, smoothed, predicted = what the studio got, painted),
     * reach m, down, stature, and whether the studio held the point back or the brush is parked.
     * Under the studio's lock.
     */
    private fun traceLine(p: BodySnap.P, o: Int, reach: Float, now: Long, w: Int, h: Int) {
        val sb = trace ?: return
        val r = snap.room
        if (!r.toWallPx(p.raw[o], p.raw[o + 1], p.raw[o + 2], snap.pitchDeg, w, h, qr)) return
        if (!r.toWallPx(p.smooth[o], p.smooth[o + 1], p.smooth[o + 2], snap.pitchDeg, w, h, qs)) return
        val hd = studio.hands[p.id * 2] ?: return
        val fh = h.toFloat()
        sb.append(now).append(',').append(snap.frameMs).append(',').append(p.id).append(',').append(if (p.seen(o / 3)) 1 else 0)
        for (v in floatArrayOf(qr[0], qr[1], qs[0], qs[1], q[0], q[1], hd.x * fh, hd.y * fh)) sb.append(',').append(Math.round(v * 10) / 10f)
        sb.append(',').append(Math.round(reach * 1000)).append(',').append(if (hd.pen.down) 1 else 0).append(',').append(h)
        sb.append(',').append(Math.round(p.stature * 100)).append(',').append(if (hd.gateAt != 0L) 1 else 0).append(',').append(if (hd.parkedAt != 0L) 1 else 0)
        sb.append(',').append(Math.round(hd.pen.rest * 1000)).append(',').append(Math.round(hd.pen.downAt * 1000)).append(',').append(Math.round(hd.pen.upAt * 1000)).append('\n')
        if (sb.length > TRACE_MAX) traceUntil = now
    }

    private fun traceEnd() {
        val sb = trace ?: return
        trace = null; traceUntil = 0L
        Thread({
            try {
                val f = File(svc.filesDir, TRACE_FILE)
                f.writeText(sb.toString())
                AgentLog.add("paint: trace saved ${f.path} (${sb.count { it == '\n' } - 1} lines, lead $leadMs ms)")
            } catch (t: Throwable) {
                io.github.bogdanr.polyorama.agent.CrashLog.caught("paint trace", t)
            }
        }, "paint-trace").start()
    }

    /** `POST /api/games/paint?action=save`: as three claps. */
    fun requestSave(): Boolean {
        if (!open) return false
        return synchronized(studio.lock) { studio.requestSave(SystemClock.elapsedRealtime()) }
    }

    /** The body's smoothed depth (room z) the reach is measured from: the shoulders, else the head, else the pelvis. */
    private fun bodyZ(p: BodySnap.P): Float {
        val a = p.known(Staples.SHOULDER0); val b = p.known(Staples.SHOULDER1)
        return when {
            a && b -> (p.smooth[Staples.SHOULDER0 * 3 + 2] + p.smooth[Staples.SHOULDER1 * 3 + 2]) / 2f
            a -> p.smooth[Staples.SHOULDER0 * 3 + 2]
            b -> p.smooth[Staples.SHOULDER1 * 3 + 2]
            p.known(Staples.HEAD) -> p.smooth[Staples.HEAD * 3 + 2]
            p.known(Staples.PELVIS) -> p.smooth[Staples.PELVIS * 3 + 2]
            else -> Float.NaN
        }
    }

    /** `GET /api/games/paint`. */
    fun json(): Json.Obj = synchronized(studio.lock) {
        Json.obj(
            "open" to open, "here" to hasCamera(),
            "painters" to studio.painters.size,
            "brushes" to studio.painters.values.map { it.brush.id },
            "mirror_ways" to studio.mirrorWays,
            "music" to Json.obj("beads" to studio.beats.count { it.erasedBy == null }, "on" to studio.loopOn,
                "playing" to studio.looping(SystemClock.elapsedRealtime())),
            "strokes" to studio.strokes.size, "points" to studio.points, "lead_ms" to leadMs, "splash_sound" to PaintSfx.SPLASHES[sfx.splash].id,
            "tracing" to (traceUntil > SystemClock.elapsedRealtime()), "perf" to frames.json(),
            "gated" to studio.gated, "jumps" to studio.jumps,
            "restored" to studio.restored, "claps_ignored" to studio.clapsIgnored, "near_rail" to studio.nearRail,
            "saved" to savedCount, "last_saved" to lastSaved,
            "clear_progress" to Math.round(studio.clearProgress(SystemClock.elapsedRealtime()) * 100) / 100.0,
            "claps" to studio.clapCount(SystemClock.elapsedRealtime()), "hearing" to ear.live,
            "hands" to studio.hands.values.map { h ->
                Json.obj("person" to h.person, "side" to h.side, "down" to h.pen.down,
                    "approach" to Math.round(h.pen.approach * 100) / 100.0, "pot" to h.pot.takeIf { it >= 0 },
                    "rest_mm" to Math.round(h.pen.rest * 1000), "plane_mm" to Math.round(h.pen.downAt * 1000))
            },
        )
    }

    companion object {
        /** Saved paintings, under the app's files. */
        const val ARTWORKS = "artworks"
        /** The collection is published this long after the agent starts (the cluster has settled). */
        const val GALLERY_AFTER_MS = 30_000L
        /** A pixel brighter than this (any channel) is painted, for the save's frame. */
        const val LIT = 8
        /** Hands this far above the head count as "up", m. */
        const val UP_ABOVE_HEAD = 0.05f
        /** The demo's ghost painter. */
        const val DEMO_ID = 9000
        /** A mouse left alone this long (its button up) leaves the wall, as the arrow does elsewhere. */
        const val MOUSE_REST_MS = io.github.bogdanr.polyorama.agent.launcher.Mouse.HIDE_MS
        const val DEMO_STATURE = 1.75f
        const val DEMO_LIFT_MS = 350L
        const val DEMO_W = 1.51f
        /** Hands predicted this far ahead, ms: a start for tuning with [trace]. */
        const val LEAD_MS = 50L
        const val TRACE_FILE = "paint-trace.csv"
        const val TRACE_HEAD = "t,frame_ms,person,seen,raw_x,raw_y,smooth_x,smooth_y,pred_x,pred_y,paint_x,paint_y,reach_mm,down,wall_h,stature_cm,gated,parked,rest_mm,plane_mm,lift_mm\n"
        /** A trace stops at this many characters (~2 min at 60 frames/s). */
        const val TRACE_MAX = 1_000_000
    }
}
