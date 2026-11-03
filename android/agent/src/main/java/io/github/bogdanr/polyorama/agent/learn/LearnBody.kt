package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The Kinect for Învățăm (plan learn-v1 §6): who stands in front, where on the wall, and their jumps.
 *
 * - One child at a time: the person nearest the wall is followed until they leave the view.
 * - Their pelvis is mapped onto the picture (`RoomFrame.toWallPx`): [px] on the design canvas and
 *   [xm] in wall metres, so lanes and the line keep their hysteresis in real centimetres.
 * - Take-offs come from the tracker's own events ([takeoffs]), on the feed thread, queued for the view.
 * - Never required: without a camera, a calibration or a person [present] is false and the remote
 *   keeps working.
 */
class LearnBody(private val svc: AgentService) {
    private val snap = BodySnap()
    private val q = FloatArray(3)
    private val jumps = ConcurrentLinkedQueue<LongArray>()
    private val listener = BodyHub.Listener { _, evs ->
        for (e in evs) if (e.kind == BodyEvent.Kind.TAKEOFF) jumps.add(longArrayOf(e.personId.toLong(), e.tMs))
    }
    private var hub: BodyHub? = null

    var track = -1
        private set
    /** The followed person's pelvis on the design canvas, px (NaN = nobody). */
    var px = Float.NaN
        private set
    /** ...in wall metres (px over this frame's px per metre). */
    var xm = Float.NaN
        private set
    var crouching = false
        private set
    /** Their stature from the tracker, cm (NaN = not known yet). */
    var statureCm = Float.NaN
        private set
    /** CLOCK_BOOTTIME ms of the last frame read. */
    var frameMs = 0L
        private set
    /** Anyone in view at all (the wall greets, the hints speak of jumping). */
    var anyone = false
        private set

    val present get() = !px.isNaN()

    fun start() {
        val kb = svc.kinect
        if (!kb.enabled || hub != null) return
        hub = kb.body.also { it.listen(listener) }
    }

    fun stop() {
        hub?.unlisten(listener)
        hub = null
        lose()
        jumps.clear()
    }

    /** Reads the newest frame (once per drawn frame); false = nobody to follow. */
    fun update(): Boolean {
        val h = hub ?: return false
        val kb = svc.kinect
        if (kb.state?.optBoolean("present") != true) { lose(); return false }
        h.lease(2500)
        if (!h.snapshot(snap)) return present
        frameMs = snap.frameMs
        anyone = snap.n > 0
        val pel = BodyFrame.Staples.PELVIS
        var best: BodySnap.P? = null
        for (i in 0 until snap.n) {
            val p = snap.people[i]
            if (!p.known(pel)) continue
            if (p.id == track) { best = p; break }
            // Nearest the wall: the largest room z.
            if (best == null || p.smooth[pel * 3 + 2] > best.smooth[pel * 3 + 2]) best = p
        }
        if (best == null) { lose(); return false }
        val o = pel * 3
        if (!snap.room.toWallPx(best.smooth[o], best.smooth[o + 1], best.smooth[o + 2], snap.pitchDeg, Design.W.toInt(), Design.H.toInt(), q) || q[2] <= 1f) {
            lose(); return false
        }
        track = best.id
        px = q[0]
        xm = q[0] / q[2]
        pxPerM = q[2]
        crouching = best.crouching
        statureCm = if (best.stature in 0.8f..2.2f) best.stature * 100f else Float.NaN
        return true
    }

    /** Wall px per metre where the child stands. */
    var pxPerM = Float.NaN
        private set

    /** The followed person's take-offs since the last call (CLOCK_BOOTTIME ms). */
    fun takeoffs(): List<Long> {
        val out = ArrayList<Long>(2)
        while (true) {
            val j = jumps.poll() ?: break
            if (j[0].toInt() == track) out += j[1]
        }
        return out
    }

    private fun lose() {
        track = -1; px = Float.NaN; xm = Float.NaN; pxPerM = Float.NaN; crouching = false; statureCm = Float.NaN; anyone = false
    }
}
