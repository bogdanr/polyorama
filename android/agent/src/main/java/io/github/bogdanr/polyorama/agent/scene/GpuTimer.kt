package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*

/**
 * GPU time per section of a scene frame (snappy plan v1: make every scene hold its rate at 1080p on
 * the HY450's Mali-G31, and look right at 720p). Off unless `POST /api/perf?action=gpu&on=1`.
 *
 * Sections follow each other, never nest (one `GL_TIME_ELAPSED_EXT` query at a time): [mark] ends the
 * running one and starts the next, [end] closes the frame. Results arrive a few frames later and are
 * read without stalling ([poll]). A Mali tiler shades a render target when it is finished, so work
 * drawn to the screen shows up in the section that ends that pass (the frame's last); passes into
 * their own framebuffers are measured on their own. GL thread only, except [json]/[reset].
 */
object GpuTimer {
    private const val TIME_ELAPSED = 0x88BF // GL_TIME_ELAPSED_EXT
    private const val GPU_DISJOINT = 0x8FBB // GL_GPU_DISJOINT_EXT

    @Volatile var on = false
    /** Passes the bench leaves out ([mark] answers false), to measure each one by its absence. */
    @Volatile var skip: Set<String> = emptySet()
    /** The bench's frame rate (0 = the scene's own): 60 = as fast as the GPU goes. */
    @Volatile var forceFps = 0
    @Volatile private var resetAsked = false

    private val free = ArrayDeque<Int>()
    private val pending = ArrayDeque<Pair<String, Int>>()
    private var current: String? = null
    private var currentId = 0

    private class Stat { val ms = FloatArray(512); var n = 0; var total = 0 }
    private val stats = LinkedHashMap<String, Stat>()

    /** Starts section [label]; false = the bench skips this pass (draw nothing for it). */
    fun mark(label: String): Boolean {
        if (on) {
            close()
            val id = free.removeFirstOrNull() ?: IntArray(1).also { glGenQueries(1, it, 0) }[0]
            glBeginQuery(TIME_ELAPSED, id)
            current = label; currentId = id
        } else if (current != null) close()
        val sk = skip
        return sk.isEmpty() || label !in sk
    }

    fun end() { close(); poll() }

    private fun close() {
        val l = current ?: return
        // A tiler shades when a pass ends: finish here so this section's pixels land in its own query.
        glFinish()
        glEndQuery(TIME_ELAPSED)
        pending.addLast(l to currentId)
        current = null
    }

    private fun poll() {
        if (resetAsked) { synchronized(stats) { stats.clear() }; resetAsked = false }
        val avail = IntArray(1)
        val res = IntArray(1)
        val dis = IntArray(1)
        while (pending.isNotEmpty()) {
            val (label, id) = pending.first()
            glGetQueryObjectuiv(id, GL_QUERY_RESULT_AVAILABLE, avail, 0)
            if (avail[0] == 0) break
            pending.removeFirst()
            glGetQueryObjectuiv(id, GL_QUERY_RESULT, res, 0)
            glGetIntegerv(GPU_DISJOINT, dis, 0)
            free.addLast(id)
            if (dis[0] != 0) continue // the GPU clock jumped: this sample means nothing
            val ms = (res[0].toLong() and 0xFFFFFFFFL) / 1e6f
            synchronized(stats) {
                val s = stats.getOrPut(label) { Stat() }
                s.ms[s.n % s.ms.size] = ms; s.n++; s.total++
            }
        }
    }

    fun reset() { resetAsked = true }

    fun json(): Map<String, Any?> = synchronized(stats) {
        stats.mapValues { (_, s) ->
            val k = minOf(s.n, s.ms.size)
            val a = s.ms.copyOf(k).also { it.sort() }
            if (k == 0) emptyMap<String, Any?>() else mapOf(
                "n" to s.total, "avg" to Math.round(a.average() * 100) / 100.0,
                "p50" to Math.round(a[k / 2] * 100) / 100.0, "p95" to Math.round(a[((k - 1) * 0.95).toInt()] * 100) / 100.0,
                "max" to Math.round(a[k - 1] * 100) / 100.0)
        }
    }
}
