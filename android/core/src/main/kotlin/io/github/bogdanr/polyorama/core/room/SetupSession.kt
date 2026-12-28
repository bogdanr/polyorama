package io.github.bogdanr.polyorama.core.room

/**
 * Is a room's setup session (the walls' tags, or the alignment grid) open? The room's entry says until when, in
 * show time: `<until ms> <unit or -> [align]`. That alone can't end it: a projector without a network starts with a
 * clock months behind, and an entry left from its last home stood in the future for good, the grid over the menu.
 *
 * So what a room holds when it is first looked at (the start) is left over and never opens anything: an open screen
 * renews its entry within half a minute. One written later is open until its time, and at most [maxMs] of this
 * projector's own running time, whatever the clocks say. Thread-safe.
 */
class SetupSession(private val maxMs: Long) {
    private class Seen(val value: String?, val atMs: Long, val leftOver: Boolean)
    private val seen = HashMap<String, Seen>()

    /** The unit being moved ("" = none), or null when closed. [monoMs]: time since the start; [showMs]: the walls' clock. */
    @Synchronized
    fun focus(room: String, value: String?, monoMs: Long, showMs: Long): String? {
        val was = seen[room]
        val s = if (was != null && was.value == value) was else Seen(value, monoMs, leftOver = was == null).also { seen[room] = it }
        if (value == null || s.leftOver || monoMs - s.atMs > maxMs) return null
        val f = value.split(' ')
        val until = f[0].toLongOrNull() ?: return null
        if (showMs > until) return null
        return f.getOrNull(1)?.takeIf { it != "-" }.orEmpty()
    }
}
