package io.github.bogdanr.polyorama.core.audio

/**
 * What waits between a sound's writer and the room's mix (`RoomAudio.Line`): a ring of mono frames and, for a sound
 * that has one, a second track for the subwoofer (plan anaglyph v1, AN2). One place in the ring is one moment for
 * both, so they stay together to the sample through a gap, a flush and the start.
 *
 * One writer thread, one reader thread. [size] is a power of two and [block] what the reader takes at a time; the
 * writer keeps [ahead] + what it writes within [size].
 */
class LineRing(private val size: Int, private val block: Int) {
    private val ring = FloatArray(size)
    /** The subwoofer's track, from the first time there is one. Silence wherever the writer gave none. */
    @Volatile private var deep: FloatArray? = null
    @Volatile private var w = 0L
    @Volatile private var r = 0L
    @Volatile private var drop = false
    /** Reading starts (and starts again after a gap) once two blocks wait. */
    private var primed = false
    /** Blocks the reader wanted and did not find (the writer was late). */
    @Volatile var late = 0; private set

    init { require(size and (size - 1) == 0) { "a power of two: $size" } }

    /** Frames written and not read yet. */
    val ahead: Long get() = w - r

    /** [n] frames of [src], and of [sub] beside them. */
    fun write(src: FloatArray, n: Int, sub: FloatArray? = null) {
        val d = deep ?: if (sub != null) FloatArray(size).also { deep = it } else null
        val at = (w and (size - 1L)).toInt()
        val first = minOf(n, size - at)
        System.arraycopy(src, 0, ring, at, first)
        if (first < n) System.arraycopy(src, first, ring, 0, n - first)
        if (d != null && sub != null) {
            System.arraycopy(sub, 0, d, at, first)
            if (first < n) System.arraycopy(sub, first, d, 0, n - first)
        } else if (d != null) {
            // no bass this time: what an earlier round left here must not sound again
            d.fill(0f, at, at + first)
            if (first < n) d.fill(0f, 0, n - first)
        }
        w += n
    }

    /** Drops what waits, on both tracks. Any thread. */
    fun flush() { drop = true }

    /**
     * The next [block] frames into [dst], and the subwoofer's into [sub]; or [NOTHING] when they are not all there yet
     * (nothing is taken). [MONO]: this sound never had a second track, and [sub] was not touched.
     */
    fun read(dst: FloatArray, sub: FloatArray): Int {
        val n = block
        if (drop) { r = w; drop = false; primed = false; return NOTHING }
        if (!primed) { if (w - r < 2 * n) return NOTHING; primed = true }
        if (w - r < n) { late++; primed = false; return NOTHING }
        val d = deep
        val at = (r and (size - 1L)).toInt()
        val first = minOf(n, size - at)
        System.arraycopy(ring, at, dst, 0, first)
        if (first < n) System.arraycopy(ring, 0, dst, first, n - first)
        if (d != null) {
            System.arraycopy(d, at, sub, 0, first)
            if (first < n) System.arraycopy(d, 0, sub, first, n - first)
        }
        r += n
        return if (d != null) BOTH else MONO
    }

    companion object { const val NOTHING = 0; const val MONO = 1; const val BOTH = 2 }
}
