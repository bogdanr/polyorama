package io.github.bogdanr.polyorama.synth

/**
 * Incremental reader of the synth's analysis tap: each [pullNew] returns only the samples
 * rendered since the previous call (mono, -1..1, oldest first), so a consumer that polls once
 * per video frame (a visualizer, a scope, an onset detector) sees every sample exactly once.
 * If the consumer falls behind by more than dst.size, the oldest samples are skipped.
 * Not thread-safe: one reader per instance.
 *
 * Example (the app, not this module): `Visualizer(source = PcmSource { tap.pullNew(it) })`.
 */
class SynthTap {
    private var lastEnd = -1L
    private val end = LongArray(1)

    fun pullNew(dst: FloatArray): Int {
        // Ask for the newest dst.size samples, then keep only the part we haven't seen.
        val n = Synth.tap(dst, dst.size, end)
        if (n <= 0) return 0
        val e = end[0]
        val fresh = if (lastEnd < 0 || e < lastEnd) n else (e - lastEnd).coerceAtMost(n.toLong()).toInt()
        lastEnd = e
        if (fresh <= 0) return 0
        if (fresh < n) System.arraycopy(dst, n - fresh, dst, 0, fresh)
        return fresh
    }

    fun reset() {
        lastEnd = -1
    }
}
