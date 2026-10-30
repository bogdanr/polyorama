package io.github.bogdanr.polyorama.agent.kinect

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.paint.ClapDetector
import io.github.bogdanr.polyorama.core.paint.HeardClaps
import io.github.bogdanr.polyorama.core.paint.PaintStudio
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
 * predicted bodies (as the jungle does, 110 ms ahead) and feeds every hand to the [studio]. Strokes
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
    private val heardClaps = HeardClaps()
    private val sfx = PaintSfx().apply { onPlay = { at, ms -> heardClaps.playing(at, ms) } }
    private val ear by lazy { ClapEar(svc.kinect) }
    private var heard = 0; private var savesHeard = 0; private var savedAtHeard = 0L; private var undosHeard = 0; private var picksHeard = 0

    @Volatile var savedCount = 0
        private set
    @Volatile var lastSaved: String? = null
        private set

    fun hasCamera() = svc.cluster.kinectSource()

    @Synchronized
    fun start() {
        if (open) return
        synchronized(studio.lock) {
            studio.clear()
            heard = studio.clapsHeard; savesHeard = studio.saves; savedAtHeard = studio.savedAt
            undosHeard = studio.undos; picksHeard = studio.picks
        }
        clapDetectors.clear(); brushHand.clear()
        open = true
        sfx.start()
        ear.start()
        AgentLog.add("paint: open")
    }

    @Synchronized
    fun stop() {
        if (!open) return
        open = false
        ear.stop()
        sfx.stop()
        val n = synchronized(studio.lock) { studio.strokes.size }
        AgentLog.add("paint: closed ($n strokes)")
    }

    /** OK on the remote or the API: a fresh black wall. */
    fun clear() {
        if (!open) return
        synchronized(studio.lock) { studio.clear() }
        AgentLog.add("paint: cleared")
    }

    /** One drawn frame on a [w] x [h] picture (GL thread): every hand in view into the studio. */
    fun step(w: Int, h: Int) {
        if (!open || w <= 0 || h <= 0) return
        val kb = svc.kinect
        if (!kb.enabled || kb.state?.optBoolean("present") != true) return
        val hub = kb.body
        hub.lease(2500) // the feed runs while the screen draws, and idles 2.5 s after
        if (!hub.snapshot(snap)) return
        val r = snap.room
        val now = SystemClock.elapsedRealtime()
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
                if (!hearing && c.update(p.smooth, Staples.HAND0 * 3, p.seen(Staples.HAND0), p.smooth, Staples.HAND1 * 3, p.seen(Staples.HAND1), now)) {
                    studio.clap(now)
                    AgentLog.add("paint: clap ${studio.clapCount(now)}/${PaintStudio.CLAPS_TO_SAVE} (#${p.id})")
                }
                val body = bodyZ(p)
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
                    studio.hand(p.id, side, q[0] / fh, q[1] / fh, p.pred[o + 2] - body, p.stature, p.seen(k), now, paints = side == 0)
                }
            }
            studio.sweep(now)
            sounds()
        }
        if (clapDetectors.size > 16) clapDetectors.keys.retainAll((0 until snap.n).map { snap.people[it].id }.toSet())
        if (brushHand.size > 16) brushHand.keys.retainAll((0 until snap.n).map { snap.people[it].id }.toSet())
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
    }

    /** Both hands above the head (room y is up). */
    private fun handsUp(p: BodySnap.P): Boolean {
        if (!p.known(Staples.HEAD) || !p.known(Staples.HAND0) || !p.known(Staples.HAND1)) return false
        val head = p.smooth[Staples.HEAD * 3 + 1] + UP_ABOVE_HEAD
        return p.smooth[Staples.HAND0 * 3 + 1] > head && p.smooth[Staples.HAND1 * 3 + 1] > head
    }

    /**
     * Writes the canvas the renderer read back ([rgba], bottom row first, [w] x [h]) as a PNG, off
     * the GL thread.
     */
    fun save(rgba: ByteBuffer, w: Int, h: Int) {
        Thread({
            try {
                val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                rgba.position(0)
                raw.copyPixelsFromBuffer(rgba)
                val bmp = Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { preScale(1f, -1f) }, false)
                raw.recycle()
                val dir = File(svc.filesDir, ARTWORKS).apply { mkdirs() }
                val name = "paint-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".png"
                File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
                savedCount++
                lastSaved = name
                AgentLog.add("paint: saved $name")
            } catch (t: Throwable) {
                io.github.bogdanr.polyorama.agent.CrashLog.caught("paint save", t)
            }
        }, "paint-save").start()
    }

    /** `POST /api/games/paint?action=save`: as three claps. */
    fun requestSave(): Boolean {
        if (!open) return false
        return synchronized(studio.lock) { studio.requestSave(SystemClock.elapsedRealtime()) }
    }

    /** The body's depth (room z) the reach is measured from: the shoulders, else the head, else the pelvis. */
    private fun bodyZ(p: BodySnap.P): Float {
        val a = p.known(Staples.SHOULDER0); val b = p.known(Staples.SHOULDER1)
        return when {
            a && b -> (p.pred[Staples.SHOULDER0 * 3 + 2] + p.pred[Staples.SHOULDER1 * 3 + 2]) / 2f
            a -> p.pred[Staples.SHOULDER0 * 3 + 2]
            b -> p.pred[Staples.SHOULDER1 * 3 + 2]
            p.known(Staples.HEAD) -> p.pred[Staples.HEAD * 3 + 2]
            p.known(Staples.PELVIS) -> p.pred[Staples.PELVIS * 3 + 2]
            else -> Float.NaN
        }
    }

    /** `GET /api/games/paint`. */
    fun json(): Json.Obj = synchronized(studio.lock) {
        Json.obj(
            "open" to open, "here" to hasCamera(),
            "painters" to studio.painters.size,
            "strokes" to studio.strokes.size, "points" to studio.points,
            "saved" to savedCount, "last_saved" to lastSaved,
            "clear_progress" to Math.round(studio.clearProgress(SystemClock.elapsedRealtime()) * 100) / 100.0,
            "claps" to studio.clapCount(SystemClock.elapsedRealtime()), "hearing" to ear.live,
            "hands" to studio.hands.values.map { h ->
                Json.obj("person" to h.person, "side" to h.side, "down" to h.pen.down,
                    "approach" to Math.round(h.pen.approach * 100) / 100.0, "pot" to h.pot.takeIf { it >= 0 })
            },
        )
    }

    companion object {
        /** Saved paintings, under the app's files. */
        const val ARTWORKS = "artworks"
        /** Hands this far above the head count as "up", m. */
        const val UP_ABOVE_HEAD = 0.05f
    }
}
