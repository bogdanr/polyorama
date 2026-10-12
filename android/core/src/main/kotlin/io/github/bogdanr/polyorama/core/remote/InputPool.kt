package io.github.bogdanr.polyorama.core.remote

import kotlin.math.abs

/**
 * Turns the presses heard by several units into one stream of physical presses (plan L5 #3).
 *
 *  - The same message twice (same origin and seq, the transport's double send) is dropped.
 *  - Presses from **different** origins with the same key and repeat index, less than
 *    [windowMs] apart, are one physical press.
 *  - Presses from the **same** origin are never merged: a fast double press stays two presses.
 *
 * Every node runs a pool over everything it hears or receives, so the node that takes over as
 * active wall can replay what the previous one may not have applied ([since]).
 */
class InputPool(val windowMs: Long = 120, private val keepMs: Long = 10_000) {
    private class Entry(val press: Press) {
        val origins = HashSet<Int>().apply { add(press.origin) }
    }

    private val accepted = ArrayDeque<Entry>()
    private val seen = HashMap<Int, ArrayDeque<Long>>()

    var duplicates = 0
        private set
    var copies = 0
        private set

    /** True if [p] is a new physical press. */
    fun offer(p: Press): Boolean {
        val seqs = seen.getOrPut(p.origin) { ArrayDeque() }
        if (p.seq in seqs) { copies++; return false }
        seqs.addLast(p.seq)
        if (seqs.size > 64) seqs.removeFirst()

        val twin = accepted
            .filter { it.press.key == p.key && it.press.repeat == p.repeat && p.origin !in it.origins && abs(it.press.tMs - p.tMs) <= windowMs }
            .minByOrNull { abs(it.press.tMs - p.tMs) }
        if (twin != null) {
            twin.origins += p.origin
            duplicates++
            return false
        }
        accepted.addLast(Entry(p))
        val newest = accepted.maxOf { it.press.tMs }
        while (accepted.isNotEmpty() && newest - accepted.first().press.tMs > keepMs) accepted.removeFirst()
        return true
    }

    /** Accepted presses with shared time after [tMs], oldest first. */
    fun since(tMs: Long): List<Press> = accepted.map { it.press }.filter { it.tMs > tMs }.sortedBy { it.tMs }
}
