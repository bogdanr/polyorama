package io.github.bogdanr.polyorama.agent.entity

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.paint.OneEuro

/**
 * The head of the person the entity watches (plan entity-v1, E5b): metres from the wall's centre
 * (x right, y up), through a 1€ filter (Kinect points shake by centimetres), as Archaeology's
 * parallax reads it (`ArcheologyDraw.head`). The nearest-to-centre person when several are there.
 * Main thread; a snapshot costs microseconds.
 */
class KinectHead {
    private val snap = BodySnap()
    private val q = FloatArray(3)
    private val filter = OneEuro(1.0f, 0.4f)
    private var frameMs = 0L
    private var seenMs = 0L
    var x = 0.0; private set
    var y = 0.0; private set

    /** Reads the latest frame; false when nobody is seen (for [HOLD_MS], the last head is kept). */
    fun read(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val got = runCatching { sample() }.getOrDefault(false)
        if (got) seenMs = now else if (now - seenMs > HOLD_MS) filter.reset()
        return now - seenMs <= HOLD_MS && seenMs > 0
    }

    private fun sample(): Boolean {
        val kb = AgentService.instance?.kinect ?: return false
        if (!kb.enabled || kb.state?.optBoolean("present") != true) return false
        val hub = kb.body
        hub.lease(2500)
        if (!hub.snapshot(snap) || snap.n < 1) return false
        if (snap.frameMs == frameMs) return true
        val w = 1280; val h = 720
        var best = Float.MAX_VALUE; var bx = 0f; var by = 0f
        for (i in 0 until snap.n) {
            val person = snap.people[i]
            val o = BodyFrame.Staples.HEAD * 3
            if (!person.known(BodyFrame.Staples.HEAD) || person.cutTop) continue
            if (!snap.room.toWallPx(person.pred[o], person.pred[o + 1], person.pred[o + 2], snap.pitchDeg, w, h, q)) continue
            val ppm = q[2].takeIf { it > 1f } ?: continue
            val hx = ((q[0] - w / 2f) / ppm).coerceIn(-3f, 3f); val hy = ((h / 2f - q[1]) / ppm).coerceIn(-2f, 2f)
            if (kotlin.math.abs(hx) < best) { best = kotlin.math.abs(hx); bx = hx; by = hy }
        }
        if (best == Float.MAX_VALUE) return false
        frameMs = snap.frameMs
        filter.filter(bx, by, snap.frameMs)
        x = filter.x.toDouble(); y = filter.y.toDouble()
        return true
    }

    companion object { const val HOLD_MS = 1500L }
}
