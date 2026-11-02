package io.github.bogdanr.polyorama.core.adult

import kotlin.math.hypot

/**
 * Keeps the couple on the wall when the body tracker drops them (owner 2026-11-02: "it stopped
 * working 3 minutes in"). Lying on a bed, under a blanket, two people pressed together stand out
 * from the mattress by only a few centimetres, so the tracker flickers between 2, 1 and 0 people
 * while the depth still moves plainly.
 *
 * Once the night has seen N people, fewer are reported and the room's depth motion says someone is
 * still there and moving: the people not seen are kept where they were last seen (visible ones
 * always win, matched within [NEAR_M]), and so is the last full silhouette mask when the current
 * one has shrunk to less than half. The hold ends after [QUIET_MS] without motion (they left, or
 * lie still: the afterglow), or [MAX_MS] after the last full sighting. [moving] 0..1 is the motion
 * while holding (a stand-in for the movement the frozen bodies cannot show), else 0.
 */
class BodyHold {
    var holding = false; private set
    var moving = 0f; private set
    private var held: BodyScene? = null
    private var heldCells = 0
    private var heldAt = 0L
    private var lastMotionMs = Long.MIN_VALUE / 2

    fun reset() { held = null; holding = false; moving = 0f; lastMotionMs = Long.MIN_VALUE / 2 }

    /** [s] = the camera's scene at [nowMs]; [motion] 0..1 (depth motion level), < 0 unknown. */
    fun step(nowMs: Long, s: BodyScene, motion: Float): BodyScene {
        if (motion >= MOVING) lastMotionMs = nowMs
        val n = s.realPeople.size
        val h = held
        if (n > 0 && (h == null || n >= h.realPeople.size)) {
            held = s; heldCells = count(s.cells); heldAt = nowMs
            holding = false; moving = 0f
            return s
        }
        if (h == null) { holding = false; moving = 0f; return s }
        val stirring = nowMs - lastMotionMs <= QUIET_MS
        if (!stirring || nowMs - heldAt > MAX_MS) {
            held = if (n > 0) s.also { heldCells = count(it.cells); heldAt = nowMs } else null
            holding = false; moving = 0f
            return s
        }
        holding = true
        moving = motion.coerceIn(0f, 1f)
        val seen = s.realPeople
        val kept = h.realPeople.filter { hp -> seen.none { hypot(it.x - hp.x, it.z - hp.z) < NEAR_M } }
        val cells = if (h.w == s.w && h.h == s.h && count(s.cells) * 2 < heldCells) h.cells else s.cells
        return BodyScene(s.tMs, s.pitchDeg, s.mountH, s.w, s.h, cells, s.people + kept, s.sim)
    }

    private fun count(c: ByteArray): Int { var k = 0; for (b in c) if (b.toInt() != 0) k++; return k }

    companion object {
        /** Depth motion level that counts as someone moving. */
        const val MOVING = 0.15f
        const val QUIET_MS = 90_000L
        const val MAX_MS = 20 * 60_000L
        const val NEAR_M = 0.5f

        /** The Kinect's changed-cell count (160x120 grid, 250 = its own "motion on") as 0..1. */
        fun level(cells: Int): Float = if (cells < 0) -1f else ((cells - 30) / 300f).coerceIn(0f, 1f)
    }
}
