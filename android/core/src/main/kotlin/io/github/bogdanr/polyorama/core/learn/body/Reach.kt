package io.github.bogdanr.polyorama.core.learn.body

/**
 * How high the child's head is above their own standing height: the wall draws it as a dot that
 * climbs to the card, and a touch answers (owner, 2026-11-03: "a dot with his head and the target, so
 * he knows how far he is from touching it").
 *
 * The body tracker's take-off missed the children's jumps (p4, 2026-11-03: a 7-year-old's jump lifted
 * the pelvis ~20 cm, "feet down" doubled the rise it needs to 24 cm; its stature then ratcheted from
 * 1.30 to 1.86 m and the child read as crouching for good). This needs neither: only the head's own
 * height, against a base learnt from the child standing.
 *
 * - [base]: the highest *steady stance* (the head within [STEADY_M] for [STEADY_MS]) of the last
 *   [KEEP_MS]. A jump's apex is never steady that long, a crouch is lower than standing, so crouching
 *   and standing up again never counts; when no stance is left the last base stays.
 * - [frac]: the rise above [base] over [needM], 0..1 (the dot's way up).
 * - [move] returns true once when the head reaches [needM] above the base; it re-arms when the head is
 *   back below half of that.
 * - Hands up, waving, leaning sideways: the head barely rises, nothing happens.
 *
 * Pure: fed the head's room height (m) once per tracking frame; times are the caller's clock, ms.
 */
class Reach(val needM: Float = NEED_M) {
    private val ys = FloatArray(HISTORY)
    private val ts = LongArray(HISTORY)
    private var n = 0
    private var head = 0
    private val stanceY = FloatArray(STANCES)
    private val stanceT = LongArray(STANCES)
    private var stances = 0
    private var up = false

    /** The standing head height, m (NaN until the child has stood still once). */
    var base = Float.NaN
        private set
    /** The newest head height, m. */
    var y = Float.NaN
        private set

    /** How far up the dot is: 0 standing (or below), 1 touching. */
    val frac: Float get() = if (base.isNaN() || y.isNaN()) 0f else ((y - base) / needM).coerceIn(0f, 1f)

    /** The head is clearly below standing (the crouch before a jump), m below [base]; 0 when not. */
    val dipM: Float get() = if (base.isNaN() || y.isNaN()) 0f else (base - y).coerceAtLeast(0f)

    /** The head is at [yM] (room height, m) at [tMs]; true once when it reaches the target. */
    fun move(yM: Float, tMs: Long): Boolean {
        ys[head] = yM; ts[head] = tMs
        head = (head + 1) % HISTORY
        if (n < HISTORY) n++
        y = yM
        stance(tMs)
        if (base.isNaN()) return false
        val rise = yM - base
        if (!up && rise >= needM) { up = true; return true }
        if (up && rise < needM / 2) up = false
        return false
    }

    /** Nobody to follow: start again (a different child may come). */
    fun lost() {
        n = 0; stances = 0; up = false
        base = Float.NaN; y = Float.NaN
    }

    /** A steady stance ending now joins the list; the base is the highest one kept. */
    private fun stance(tMs: Long) {
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        var sum = 0f
        var k = 0
        var oldest = tMs
        for (i in 0 until n) {
            val j = (head - 1 - i + HISTORY) % HISTORY
            if (ts[j] < tMs - STEADY_MS) break
            val v = ys[j]
            if (v < lo) lo = v
            if (v > hi) hi = v
            sum += v; k++; oldest = ts[j]
        }
        // Steady: enough frames covering the window, all within STEADY_M.
        if (k >= MIN_FRAMES && tMs - oldest >= STEADY_MS * 3 / 4 && hi - lo <= STEADY_M) {
            val last = (stances - 1).coerceAtLeast(0)
            if (stances > 0 && tMs - stanceT[last] < STANCE_EVERY_MS) {
                // Same stance, newer mean.
                stanceY[last] = maxOf(stanceY[last], sum / k); stanceT[last] = tMs
            } else {
                if (stances == STANCES) { System.arraycopy(stanceY, 1, stanceY, 0, STANCES - 1); System.arraycopy(stanceT, 1, stanceT, 0, STANCES - 1); stances-- }
                stanceY[stances] = sum / k; stanceT[stances] = tMs; stances++
            }
        }
        // Forget stances older than KEEP_MS, but keep the newest so the base never vanishes.
        var drop = 0
        while (drop < stances - 1 && tMs - stanceT[drop] > KEEP_MS) drop++
        if (drop > 0) {
            System.arraycopy(stanceY, drop, stanceY, 0, stances - drop)
            System.arraycopy(stanceT, drop, stanceT, 0, stances - drop)
            stances -= drop
        }
        if (stances > 0) {
            var m = stanceY[0]
            for (i in 1 until stances) if (stanceY[i] > m) m = stanceY[i]
            base = m
        }
    }

    companion object {
        /** The head must rise this far above standing: a child's jump easily, tiptoes not (≈5 cm). */
        const val NEED_M = 0.09f
        const val STEADY_MS = 300L
        const val STEADY_M = 0.04f
        const val KEEP_MS = 8000L
        private const val STANCE_EVERY_MS = 400L
        private const val MIN_FRAMES = 4
        private const val HISTORY = 64
        private const val STANCES = 32
    }
}
