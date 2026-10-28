package io.github.bogdanr.polyorama.core.photos

/**
 * Which photo goes where and when (photo gallery plan v1 D2/D4, 1.2). Pure and deterministic:
 * every wall runs the same code on the same frozen list with the same seed and the shared show
 * clock, so they agree on every change without sending anything to each other.
 *
 *  - [shuffle]/[deal]: the collection's ids, sorted, shuffled with the seed, dealt round-robin to
 *    the walls. No photo is on two walls; a wall's list is reshuffled at each pass ([WallPlaylist]).
 *  - [ChangeSchedule]: one frame changes at a time in the whole cluster, every frame once per
 *    cycle, the order reshuffled each cycle and never the same wall twice in a row when avoidable.
 */
object PhotoSelection {
    /** Sorted union of several searches (Immich ANY = one search per person). */
    fun union(lists: List<List<String>>): List<String> = lists.flatten().toSortedSet().toList()

    /** [ids] without [excluded] (people/album never shown), order kept. */
    fun subtract(ids: List<String>, excluded: Set<String>): List<String> =
        if (excluded.isEmpty()) ids else ids.filter { it !in excluded }

    /**
     * One photo per Immich duplicate group (RAW+JPEG pairs, bursts): the smallest id of each
     * group stays, so every wall keeps the same one. [items] = (id, duplicateId or null).
     */
    fun dedupe(items: List<Pair<String, String?>>): List<String> {
        val keep = HashMap<String, String>()
        val out = ArrayList<String>()
        for ((id, dup) in items) {
            if (dup == null) out += id
            else keep[dup] = keep[dup]?.let { minOf(it, id) } ?: id
        }
        out += keep.values
        return out.sorted()
    }

    /** [ids] sorted, then shuffled with [seed] (same input + seed = same order on every wall). */
    fun shuffle(ids: Collection<String>, seed: Long): List<String> {
        val a = ids.sorted().toMutableList()
        val r = Rng(seed)
        for (i in a.size - 1 downTo 1) {
            val j = r.nextInt(i + 1)
            val t = a[i]; a[i] = a[j]; a[j] = t
        }
        return a
    }

    /** This wall's share: every [walls]-th photo of the shuffled list, from position [wall]. */
    fun deal(ids: Collection<String>, seed: Long, walls: Int, wall: Int): List<String> {
        require(walls >= 1 && wall in 0 until walls)
        return shuffle(ids, seed).filterIndexed { i, _ -> i % walls == wall }
    }

    /** Mixes two values into a new seed (cycle/epoch numbers into the scene seed). */
    fun mix(a: Long, b: Long): Long = Rng.splitmix(a xor Rng.splitmix(b + 0x632BE59BD9B4E019L))

    /** Below this many pixels a photo looks blurry on a wall (thumbnails, messenger copies). */
    const val MIN_PIXELS = 600_000L
    private val SCREENSHOT = Regex("(?i)^(screenshot|screen[ _-]?shot|screen[ _-]?recording|capture d.?[ée]cran|scr_)")

    /**
     * v1 D7: not for a wall: screenshots (by file name) and small images (when the size is known).
     * Immich already leaves out archived and locked photos.
     */
    fun wallWorthy(fileName: String?, width: Int?, height: Int?): Boolean {
        if (fileName != null && SCREENSHOT.containsMatchIn(fileName)) return false
        if (width != null && height != null && width > 0 && height > 0 && width.toLong() * height < MIN_PIXELS) return false
        return true
    }
}

/** SplitMix64: tiny, fast, and the same on the host JVM and on Android (unlike platform RNGs over versions). */
class Rng(seed: Long) {
    private var s = seed

    fun nextLong(): Long { s += GOLDEN; return splitmix0(s) }

    /** Uniform in 0 until [bound] (rejection sampling, no modulo bias). */
    fun nextInt(bound: Int): Int {
        require(bound > 0)
        val b = bound.toLong()
        val limit = Long.MAX_VALUE - (Long.MAX_VALUE % b)
        while (true) {
            val v = nextLong() ushr 1
            if (v < limit) return (v % b).toInt()
        }
    }

    companion object {
        private const val GOLDEN = -0x61c8864680b583ebL
        fun splitmix(x: Long): Long = splitmix0(x + GOLDEN)
        private fun splitmix0(x0: Long): Long {
            var z = x0
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
    }
}

/**
 * A wall's photos in play order, endless: each pass over the list is a new shuffle, or the same
 * order again when [sequence] (an art collection hung in its curator's order).
 */
class WallPlaylist(private val ids: List<String>, private val seed: Long, private val sequence: Boolean = false) {
    private var epoch = -1L
    private var order: List<String> = emptyList()

    val size get() = ids.size

    /** The [index]-th photo shown on this wall (null if the list is empty). */
    fun at(index: Long): String? {
        if (ids.isEmpty() || index < 0) return null
        val e = index / ids.size
        if (e != epoch) { order = if (e == 0L || sequence) ids else PhotoSelection.shuffle(ids, PhotoSelection.mix(seed, e)); epoch = e }
        return order[(index % ids.size).toInt()]
    }
}

/**
 * When each frame changes. [frames] = frames per wall (index = wall position 0..n-1). Changes
 * happen at `startMs + k * intervalMs` for k = 1, 2, …; change k (0-based: the k-th change) is
 * one frame, in a per-cycle shuffled order of all frames.
 */
class ChangeSchedule(
    private val seed: Long,
    val startMs: Long,
    val intervalMs: Long,
    private val frames: IntArray,
) {
    init { require(intervalMs > 0) }

    val total = frames.sum()
    private val wallOf = IntArray(total)
    private val frameOf = IntArray(total)

    init {
        var g = 0
        for (w in frames.indices) for (f in 0 until frames[w]) { wallOf[g] = w; frameOf[g] = f; g++ }
    }

    private var cachedCycle = -1L
    private var cachedOrder = IntArray(0)
    private var cachedPos = IntArray(0)

    data class Change(val k: Long, val atMs: Long, val wall: Int, val frame: Int)

    /** Changes done by [nowMs] (0 before the first one). */
    fun changesBy(nowMs: Long): Long = if (nowMs < startMs) 0 else (nowMs - startMs) / intervalMs

    /** The k-th change (0-based), happening at `startMs + (k + 1) * intervalMs`. */
    @Synchronized fun change(k: Long): Change? {
        if (total == 0 || k < 0) return null
        val g = order(k / total)[(k % total).toInt()]
        return Change(k, startMs + (k + 1) * intervalMs, wallOf[g], frameOf[g])
    }

    /** The next change after [nowMs]. */
    fun next(nowMs: Long): Change? = change(changesBy(nowMs))

    /** How often frame [frame] of [wall] has changed once [changes] changes are done. */
    @Synchronized fun generation(wall: Int, frame: Int, changes: Long): Long {
        if (total == 0) return 0
        val g = globalIndex(wall, frame)
        val c = changes / total
        val rem = (changes % total).toInt()
        order(c)
        return c + if (cachedPos[g] < rem) 1 else 0
    }

    /**
     * Index into the wall's [WallPlaylist] for that frame after [changes] changes: frame j shows
     * `j + framesOnWall * generation`, so the frames of a wall never show the same entry at once.
     */
    fun playIndex(wall: Int, frame: Int, changes: Long): Long = frame + frames[wall].toLong() * generation(wall, frame, changes)

    private fun globalIndex(wall: Int, frame: Int): Int {
        require(wall in frames.indices && frame in 0 until frames[wall])
        var g = 0
        for (w in 0 until wall) g += frames[w]
        return g + frame
    }

    @Synchronized private fun order(cycle: Long): IntArray {
        if (cycle == cachedCycle) return cachedOrder
        val r = Rng(PhotoSelection.mix(seed, cycle))
        // Each wall's frames in a shuffled order, then the walls interleaved: a random wall
        // (weighted by what it has left) other than the previous one, unless one wall must go
        // now for the rest to stay alternating. Never the same wall twice in a row if avoidable.
        val queues = frames.indices.map { w ->
            val q = (0 until frames[w]).map { globalIndex(w, it) }.toMutableList()
            for (i in q.size - 1 downTo 1) { val j = r.nextInt(i + 1); val t = q[i]; q[i] = q[j]; q[j] = t }
            q
        }
        val a = IntArray(total)
        var prev = -1
        for (i in 0 until total) {
            val rem = total - i
            val cand = queues.indices.filter { queues[it].isNotEmpty() && it != prev }
            val forced = cand.firstOrNull { queues[it].size * 2 > rem }
            val w = when {
                cand.isEmpty() -> prev
                forced != null -> forced
                else -> {
                    var pick = r.nextInt(cand.sumOf { queues[it].size })
                    cand.first { c -> (pick < queues[c].size).also { if (!it) pick -= queues[c].size } }
                }
            }
            a[i] = queues[w].removeAt(queues[w].size - 1)
            prev = w
        }
        val pos = IntArray(total)
        for (i in 0 until total) pos[a[i]] = i
        cachedCycle = cycle; cachedOrder = a; cachedPos = pos
        return a
    }
}

/** The last [capacity] photos shown (whole-library random mode: don't repeat soon). */
class RecentIds(private val capacity: Int) {
    private val order = ArrayDeque<String>()
    private val set = HashSet<String>()

    operator fun contains(id: String) = id in set

    fun add(id: String) {
        if (!set.add(id)) return
        order.addLast(id)
        while (order.size > capacity) set.remove(order.removeFirst())
    }

    val size get() = order.size
}
