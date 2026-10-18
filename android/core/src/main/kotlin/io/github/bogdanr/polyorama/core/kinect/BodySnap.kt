package io.github.bogdanr.polyorama.core.kinect

/**
 * A copy of the tracker's state for a render thread (body tracking v2, 2.4): filled under the hub's
 * lock in microseconds, then drawn without it, so drawing never holds up the feed and the feed never
 * holds up a frame. Reused frame after frame (no allocation once warm).
 */
class BodySnap {
    class P {
        var id = 0
        var kid: Boolean? = null
        var stature = 0f
        var crouching = false
        var inAir = false
        var facing = Facing.UNKNOWN
        var posture = 0
        var cutTop = false
        var cutBottom = false
        var leftHand = BodyFrame.Staples.HAND0
        /** Per point ([BodyFrame.Staples] index): visibility, raw / smoothed / predicted room metres. */
        val vis = arrayOfNulls<Visibility>(BodyFrame.Staples.POINTS)
        val raw = FloatArray(BodyFrame.Staples.POINTS * 3)
        val smooth = FloatArray(BodyFrame.Staples.POINTS * 3)
        val pred = FloatArray(BodyFrame.Staples.POINTS * 3)
        val speed = FloatArray(BodyFrame.Staples.POINTS)
        /** Outline cells (160x120 grid) and depth, mm: the tracker's arrays (replaced, never changed, per frame). */
        var outlineU: IntArray = EMPTY
        var outlineV: IntArray = EMPTY
        var outlineMm: IntArray = EMPTY

        fun known(k: Int) = vis[k] != null && vis[k] != Visibility.OUT
        fun seen(k: Int) = vis[k] == Visibility.SEEN
    }

    val people = Array(MAX) { P() }
    var n = 0
        private set
    /** CLOCK_BOOTTIME ms of the frame, its pitch, and the time the predictions are for. */
    var frameMs = 0L
        private set
    var pitchDeg = 0f
        private set
    var predMs = 0L
        private set
    var room: RoomFrame = RoomFrame.DEFAULT
        private set

    private val tmp = FloatArray(3)

    /** Copies [t]'s people, predicted for [atMs]; call under the owner's lock. */
    fun fill(t: BodyTracker, frameMs: Long, pitchDeg: Float, atMs: Long) {
        this.frameMs = frameMs; this.pitchDeg = pitchDeg; predMs = atMs
        if (room !== t.room && !sameRoom(room, t.room)) room = t.room.copy()
        n = 0
        for (bp in t.people) {
            if (n == MAX) break
            val p = people[n++]
            p.id = bp.id; p.kid = bp.kid; p.stature = bp.stature
            p.crouching = bp.crouching; p.inAir = bp.inAir; p.facing = bp.facing; p.posture = bp.posture
            p.cutTop = bp.cutTop; p.cutBottom = bp.cutBottom; p.leftHand = bp.leftHand
            p.outlineU = bp.outlineU; p.outlineV = bp.outlineV; p.outlineMm = bp.outlineMm
            for (k in 0 until BodyFrame.Staples.POINTS) {
                val tr = bp.points[k]
                p.vis[k] = tr.visibility
                p.speed[k] = tr.speed
                val o = k * 3
                tr.pos.copyInto(p.raw, o); tr.smooth.copyInto(p.smooth, o)
                if (tr.known) { tr.predictAt(atMs, tmp); tmp.copyInto(p.pred, o) } else tr.smooth.copyInto(p.pred, o)
            }
        }
    }

    private fun sameRoom(a: RoomFrame, b: RoomFrame) =
        a.sx == b.sx && a.sz == b.sz && a.mountH == b.mountH && a.source == b.source && a.cal === b.cal

    companion object {
        const val MAX = 6
        private val EMPTY = IntArray(0)
    }
}
