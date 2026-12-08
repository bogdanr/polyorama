package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.FocusMotor

/**
 * The focus motor moving on its own thread while the camera streams (plan focus-v2): [CHUNK]-step writes back
 * to back (a write while the motor moves is dropped, so the next goes once the count has moved the whole
 * chunk), and every change of the driver's count with its time, so each camera frame can be placed on the
 * lens's path by its own capture time ([at]).
 *
 * The count is relative and goes on counting where the lens has stopped (p3, 2026-12-08), so it only places
 * frames along one run; where the lens really is comes from the picture. A chunk the driver refuses (no step
 * in [STALL_MS]) ends the move: [refused].
 */
class LensDrive {
    private val ts = LongArray(MAX); private val cs = IntArray(MAX)
    @Volatile private var n = 0
    @Volatile var done = true; private set
    @Volatile var refused = false; private set
    @Volatile private var stop = false
    private var thread: Thread? = null

    private fun log(c: Int) { synchronized(this) { if (n < MAX) { ts[n] = System.nanoTime(); cs[n] = c; n++ } } }

    /** The count now (also logged). */
    fun count(): Int? = FocusMotor.count()?.also { log(it) }

    /** Starts [steps] steps [up] or down in [chunk]-step writes in the background; [onDone] runs on its thread when it ends. */
    fun go(up: Boolean, steps: Int, chunk: Int = CHUNK, fast: Int? = null, onDone: (() -> Unit)? = null) {
        halt()
        stop = false; refused = false; done = false
        thread = Thread({
            try { run(up, steps, chunk.coerceIn(1, CHUNK), fast) } finally { done = true; onDone?.invoke() }
        }, "lens-drive").apply { isDaemon = true; start() }
    }

    /** Waits for the move to go its whole way (a short one). */
    fun await() { thread?.join(5000); thread = null }

    /** Ends the move after the chunk in flight, and waits for it. */
    fun halt() { stop = true; thread?.join(1500); thread = null }

    /** [fast]: the driver's pace ([FocusMotor.setCycle]) once the first write is half done (a stepper started at full pace loses steps). */
    private fun run(up: Boolean, steps: Int, chunk: Int, fast: Int?) {
        var left = steps
        var first = true
        val slow = FocusMotor.cycle()
        if (fast != null) FocusMotor.cycleWritable()
        try { while (left > 0 && !stop) {
            val c0 = count() ?: return
            val k = minOf(chunk, left)
            if (FocusMotor.start(up, k) != null) { refused = true; return }
            var cur = c0; var changed = System.nanoTime()
            while (true) {
                Thread.sleep(POLL_MS)
                val c = FocusMotor.count() ?: return
                if (c != cur) { cur = c; changed = System.nanoTime(); log(c) }
                if (first && fast != null && Math.abs(cur - c0) * 2 >= k) { first = false; FocusMotor.setCycle(fast) }
                if (Math.abs(cur - c0) >= k) break
                if (System.nanoTime() - changed > STALL_MS * 1_000_000L) break
            }
            val moved = Math.abs(cur - c0)
            if (moved == 0) { refused = true; return }
            left -= moved
        } } finally { if (fast != null && slow != null) FocusMotor.setCycle(slow) }
    }

    /** The count at [tNs] (linear between the logged changes; before the first / after the last: those). */
    fun at(tNs: Long): Double? = synchronized(this) {
        if (n == 0) return null
        if (tNs <= ts[0]) return cs[0].toDouble()
        for (i in 1 until n) if (ts[i] >= tNs) {
            val f = (tNs - ts[i - 1]).toDouble() / maxOf(1L, ts[i] - ts[i - 1])
            return cs[i - 1] + f * (cs[i] - cs[i - 1])
        }
        cs[n - 1].toDouble()
    }

    /** The log, for a trace: (ns, count). */
    fun log(): List<Pair<Long, Int>> = synchronized(this) { (0 until n).map { ts[it] to cs[it] } }

    companion object {
        const val CHUNK = FocusMotor.CHUNK
        private const val POLL_MS = 2L
        /** No step for this long = the driver is not moving (a step is ~18 ms). */
        private const val STALL_MS = 120L
        private const val MAX = 20000
    }
}
