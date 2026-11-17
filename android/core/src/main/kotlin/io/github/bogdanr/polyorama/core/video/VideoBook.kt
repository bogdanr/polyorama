package io.github.bogdanr.polyorama.core.video

/**
 * The ambient video player's playlist (plan `2026-10-19-polyorama-curtain-shadows-v1`, Part B0).
 *
 * Pure data: the unit stores it as one text file (`files/video_book.txt`), the web UI edits it
 * through `/api/video`, and the renderer reads [current]. One line per clip ([VideoClip.encode]),
 * so a hand-edited file and an API-written one are the same format.
 *
 * The book is per unit (each wall has its own playlist); the *pack* of files is shared, because
 * the files live in the agent's private `video/` folder on every unit.
 */
data class VideoBook(
    val clips: List<VideoClip> = emptyList(),
    /** Index of the clip that plays now (wraps). */
    val index: Int = 0,
    /** Pick the next clip at random instead of in order. */
    val shuffle: Boolean = false,
    /** Seconds of black between two clips when [VideoClip.loop] is not used. */
    val gapS: Double = 0.0,
) {
    val size: Int get() = clips.size

    /** The clip that plays now, or null for an empty book (the wall shows the abstract fallback). */
    fun current(): VideoClip? = if (clips.isEmpty()) null else clips[Math.floorMod(index, clips.size)]

    /** The next clip in play order. */
    fun next(): VideoClip? {
        if (clips.isEmpty()) return null
        val i = if (shuffle && clips.size > 1) {
            var n = Math.floorMod(index + 1, clips.size)
            // never repeat the current one on a shuffle step
            if (n == Math.floorMod(index, clips.size)) n = (n + 1) % clips.size
            n
        } else Math.floorMod(index + 1, clips.size)
        return clips[i]
    }

    /** The book advanced by one clip (used when a clip ends and the next one starts). */
    fun advanced(): VideoBook {
        if (clips.isEmpty()) return this
        val n = if (shuffle && clips.size > 1) {
            var k = Math.floorMod(index + 1, clips.size)
            if (k == Math.floorMod(index, clips.size)) k = (k + 1) % clips.size
            k
        } else Math.floorMod(index + 1, clips.size)
        return copy(index = n)
    }

    /**
     * The book seen through [ok] (adult lock plan v3: clips labelled 18+ are skipped while locked):
     * the index moves forward to the first clip [ok] accepts. Null when none is accepted.
     */
    fun playable(ok: (VideoClip) -> Boolean): VideoBook? {
        if (clips.isEmpty()) return this
        for (k in clips.indices) {
            val i = Math.floorMod(index + k, clips.size)
            if (ok(clips[i])) return if (i == Math.floorMod(index, clips.size)) this else copy(index = i)
        }
        return null
    }

    /** [advanced], then on to the next clip [ok] accepts; null when none is accepted. */
    fun advanced(ok: (VideoClip) -> Boolean): VideoBook? {
        if (clips.isEmpty()) return this
        var b = this
        repeat(clips.size) {
            b = b.advanced()
            if (ok(b.current()!!)) return b
        }
        return null
    }

    fun select(i: Int): VideoBook = if (clips.isEmpty()) this else copy(index = Math.floorMod(i, clips.size))

    /** Add a clip; a clip with the same file replaces the existing entry (keeps its position). */
    fun with(clip: VideoClip): VideoBook {
        val i = clips.indexOfFirst { it.file == clip.file }
        return if (i >= 0) copy(clips = clips.toMutableList().also { it[i] = clip }) else copy(clips = clips + clip)
    }

    fun without(file: String): VideoBook {
        val kept = clips.filterNot { it.file == file }
        if (kept.size == clips.size) return this
        return copy(clips = kept, index = index.coerceIn(0, maxOf(0, kept.size - 1)))
    }

    /** The same playlist with every entry of [from] pointing at the file's new name [to]. */
    fun renamed(from: String, to: String): VideoBook =
        if (clips.none { it.file == from }) this else copy(clips = clips.map { if (it.file == from) it.copy(file = to) else it })

    fun moved(from: Int, to: Int): VideoBook {
        if (clips.isEmpty()) return this
        val a = Math.floorMod(from, clips.size)
        val b = to.coerceIn(0, clips.size - 1)
        if (a == b) return this
        val l = clips.toMutableList()
        val c = l.removeAt(a)
        l.add(b, c)
        return copy(clips = l, index = if (index == a) b else index)
    }

    /** Every clip with its times clamped to [durations] (file name -> seconds). */
    fun clamped(durations: Map<String, Double>): VideoBook =
        copy(clips = clips.map { c -> durations[c.file]?.let { c.clamped(it) } ?: c.copy(crop = c.crop.clamped()) })

    // --- text format: one clip per line, then a header line --------------------------------

    fun encode(): String = buildString {
        append("#polyorama-video 1")
        append(" shuffle=").append(if (shuffle) 1 else 0)
        append(" index=").append(index)
        append(" gap=").append(fmt(gapS))
        for (c in clips) append('\n').append(c.encode())
    }

    companion object {
        val EMPTY = VideoBook()

        fun decode(text: String): VideoBook {
            var shuffle = false
            var index = 0
            var gap = 0.0
            val clips = ArrayList<VideoClip>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#")) {
                    for (part in line.removePrefix("#polyorama-video").trim().split(' ')) {
                        val i = part.indexOf('=')
                        if (i <= 0) continue
                        when (part.substring(0, i)) {
                            "shuffle" -> shuffle = part.substring(i + 1) == "1"
                            "index" -> index = part.substring(i + 1).toIntOrNull() ?: 0
                            "gap" -> gap = part.substring(i + 1).toDoubleOrNull() ?: 0.0
                        }
                    }
                    continue
                }
                VideoClip.decode(line)?.let { clips.add(it) }
            }
            return VideoBook(clips, if (clips.isEmpty()) 0 else Math.floorMod(index, clips.size), shuffle, gap.coerceIn(0.0, 30.0))
        }

        private fun fmt(d: Double): String {
            val r = Math.round(d * 1000.0) / 1000.0
            return if (r == Math.floor(r) && !r.isInfinite()) r.toLong().toString() else r.toString()
        }
    }
}
