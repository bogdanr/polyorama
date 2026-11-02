package io.github.bogdanr.polyorama.core.muse

/**
 * Unwind's words (Muse plan v3): where the session is, in plain language. Three bars, each 0..1 from
 * its left word to its right one, and one sentence for now, which stays at least [DWELL_S] so it
 * never flickers (except when the eyes open or close, or the session ends: those change it at once).
 */
class RelaxCoach {
    enum class Say { LEARNING, BREATHE, JAW, TOGETHER, CLOSE_EYES, EYES_CLOSED, ENDING }

    /** Muscles: tight 0 … loose 1. */
    var muscles = 0.5; private set
    /** Heart and breath: apart 0 … together 1. */
    var heartBreath = 0.0; private set
    /** Mind: busy 0 … quiet 1. */
    var mind = 0.2; private set
    var say = Say.LEARNING; private set
    private var since = Double.NaN

    fun update(t: Double, r: MuseRelax) {
        muscles = (1 - r.tensionShow).coerceIn(0.0, 1.0)
        heartBreath = r.sync.coerceIn(0.0, 1.0)
        mind = r.mind
        val want = when {
            r.phase != MuseRelax.Phase.BREATHE -> Say.ENDING
            r.eyesClosed -> Say.EYES_CLOSED
            r.elapsed < MuseRelax.BASELINE_S -> Say.LEARNING
            r.tension > MuseRelax.TENSION_GOAL -> Say.JAW
            r.sync >= MuseRelax.SYNC_GOAL -> if (r.elapsed >= MuseRelax.HINT_S) Say.CLOSE_EYES else Say.TOGETHER
            r.elapsed >= MuseRelax.HINT_S && r.closedS == 0.0 -> Say.CLOSE_EYES
            else -> Say.BREATHE
        }
        val urgent = want == Say.ENDING || want == Say.EYES_CLOSED || say == Say.EYES_CLOSED
        if (want != say && (since.isNaN() || urgent || t - since >= DWELL_S)) { say = want; since = t }
        if (since.isNaN()) since = t
    }

    companion object {
        const val DWELL_S = 8.0
    }
}
