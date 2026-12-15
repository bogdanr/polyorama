package io.github.bogdanr.polyorama.core.paint

/**
 * The air canvas (light painting plan v1): a hand paints while it is pushed forward, towards the
 * wall, past an invisible plane in front of the body; pulled back, the brush lifts.
 *
 * - **Reach** = hand depth minus body depth (room z, + = towards the wall), metres.
 * - The plane is [DOWN] of the arm's length in front of the body, the arm from the stature (a kid's
 *   plane is closer), so nobody needs to calibrate anything.
 * - Hysteresis: once down, the brush lifts only below [UP], so a shaky arm at the plane doesn't
 *   break the line into dashes.
 * - **Each painter's own rest (plan light-painting-kids v2 PK1, owner 2026-12-12):** children hold
 *   the arm out without thinking (a child 1.24 m: arm at 0.30 m with v1's plane at 0.19 m), so the
 *   brush never lifted and the wall became one blob. With a clock ([update]'s `now`), the plane
 *   also sits [REST_DOWN] past where this hand rests (the [REST_PCT] low share of its reach over
 *   [REST_WINDOW_MS]), the lift [REST_UP] past it; never closer than v1's, and the rest counts at
 *   most [REST_CAP] of the arm (an arm pushed far keeps painting). An adult who pulls back has a
 *   rest near 0, and only a child (steady stature under [KID_STATURE]) gets it: nothing changes for adults. Tuned on the kids' traces (DATA `spike/paint-kids-2026-12-12-p3`):
 *   brush down 0.82 -> 0.48 for a child, his strokes a minute doubled, an older child's unchanged.
 *   The cost: a hand held at one depth lifts after ~5 s (the rest catches up); push on to keep going.
 * - **A steady arm (PK2):** the tracker's stature wandered 1.04-1.29 m for one child, moving the
 *   plane under his hand; the arm comes from the median of the last [STAT_N] statures (sampled
 *   every [SAMPLE_MS]) when there is a clock.
 * - [approach] drives the ring around the hand: 0 at the body, 1 at the plane.
 * - [margin], while down: 0 at the lift, 1 at [DEEP] of the arm past the plane; the wall shows it, so
 *   a hand drifting back sees the brush about to lift before the line breaks.
 * - [depth], while down: 0 at the plane (or behind it, before the lift), 1 at [FULL] of the arm
 *   (reaching for the wall). The brush grows with it (owner 2026-11-03: a small brush just through
 *   the plane, a much larger one at the wall).
 *
 * [adapt] = false keeps v1's plane (the pots' push: a child's arm already out picks at once, as kids want).
 */
class PenPlane(private val adapt: Boolean = true) {
    var down = false
        private set
    var approach = 0f
        private set
    var margin = 0f
        private set
    var depth = 0f
        private set
    /** Where this hand rests (m in front of the body) and the plane and lift now (m), for the trace and tests. */
    var rest = 0f
        private set
    var downAt = 0f
        private set
    var upAt = 0f
        private set

    private val reaches = FloatArray(REST_N); private var nReach = 0; private var iReach = 0
    private val statures = FloatArray(STAT_N); private var nStat = 0; private var iStat = 0
    private val sort = FloatArray(maxOf(REST_N, STAT_N))
    private var sampledAt = Long.MIN_VALUE
    private var steady = 0f

    /**
     * One frame: [reach] in metres, [stature] in metres (0 = unknown), [now] ms (-1 = no clock: v1's
     * plane from this frame's stature). Returns [down].
     */
    fun update(reach: Float, stature: Float, now: Long = -1L): Boolean {
        var arm = armOf(stature)
        if (now >= 0 && adapt) {
            if (sampledAt == Long.MIN_VALUE || now - sampledAt >= SAMPLE_MS) {
                sampledAt = now
                if (stature in 0.8f..2.3f) {
                    statures[iStat] = stature; iStat = (iStat + 1) % STAT_N; if (nStat < STAT_N) nStat++
                    steady = pick(statures, nStat, 0.5f)
                }
                if (!reach.isNaN()) {
                    reaches[iReach] = reach; iReach = (iReach + 1) % REST_N; if (nReach < REST_N) nReach++
                }
            }
            if (steady > 0f) arm = armOf(steady)
            val kid = steady in 0.8f..KID_STATURE
            rest = if (kid && nReach >= REST_MIN) pick(reaches, nReach, REST_PCT).coerceIn(0f, arm * REST_CAP) else 0f
        } else rest = 0f
        downAt = maxOf(arm * DOWN, rest + REST_DOWN)
        upAt = maxOf(arm * UP, rest + REST_UP)
        if (rest == 0f) { downAt = arm * DOWN; upAt = arm * UP }
        approach = (reach / downAt).coerceIn(0f, 1.5f)
        down = if (down) reach > upAt else reach > downAt
        margin = if (down) ((reach - upAt) / (downAt + arm * DEEP - upAt)).coerceIn(0f, 1f) else 0f
        depth = if (down) ((reach - downAt) / (arm * FULL - downAt).coerceAtLeast(MIN_SPAN)).coerceIn(0f, 1f) else 0f
        return down
    }

    /** The share [q] of the first [n] of [a] (a copy is sorted). */
    private fun pick(a: FloatArray, n: Int, q: Float): Float {
        System.arraycopy(a, 0, sort, 0, n)
        java.util.Arrays.sort(sort, 0, n)
        return sort[((n - 1) * q + 0.5f).toInt().coerceIn(0, n - 1)]
    }

    /** The hand is gone or busy (a pot): the brush lifts. */
    fun lift() { down = false; margin = 0f; depth = 0f }

    companion object {
        /** Paint past this share of the arm in front of the body... */
        const val DOWN = 0.35f
        /** ...and lift below this one. */
        const val UP = 0.25f
        /** [margin] is full this much (share of the arm) past the plane. */
        const val DEEP = 0.1f
        /** [depth] is full at this share of the arm: nearly straight, towards the wall. */
        const val FULL = 0.85f
        /** [depth]'s range never shorter than this, m (a plane raised near [FULL]). */
        const val MIN_SPAN = 0.08f
        /** Shoulder to hand over stature (adults and kids alike, near enough). */
        const val ARM_RATIO = 0.44f
        /** The arm when the stature is unknown (a 1.65 m adult). */
        const val DEFAULT_ARM = 0.72f

        /** PK1: paint this far past the hand's rest, lift this far past it (m). */
        const val REST_DOWN = 0.08f
        const val REST_UP = 0.04f
        /** The rest: this low share of the reaches over the window, after [REST_MIN] samples; at most [REST_CAP] of the arm. */
        const val REST_PCT = 0.2f
        const val REST_WINDOW_MS = 6000L
        const val REST_MIN = 30
        const val REST_CAP = 0.6f
        /** Reach and stature samples this often. */
        const val SAMPLE_MS = 100L
        const val REST_N = (REST_WINDOW_MS / SAMPLE_MS).toInt()
        /**
         * Only children (a steady stature under this, m; seen: 1.20-1.40) get the rest: an adult
         * painting two circles with a quick lift between would have the rest catch up with the brush.
         * No adult trace to tune on yet (owner 2026-12-12: "safe fixes"), so adults keep v1's plane.
         */
        const val KID_STATURE = 1.5f
        /** PK2: the stature's median over this many samples (3.2 s). */
        const val STAT_N = 32

        fun armOf(stature: Float) = if (stature in 0.8f..2.3f) stature * ARM_RATIO else DEFAULT_ARM
    }
}
