package io.github.bogdanr.polyorama.core.cast

/** How a wall knows that someone just opened the screen mirroring list on a phone. */
object MirrorSearch {
    /** Google Cast's own "screen mirroring" app: Smart View asks the network for it each time its list opens (S25 Ultra, 2026-12-22). */
    private val APP = "_674a0243".toByteArray()

    /** Is this mDNS packet a question about it (an answer by some TV is not)? */
    fun isQuestion(d: ByteArray, len: Int): Boolean {
        if (len < 12 + APP.size || d[2].toInt() and 0x80 != 0) return false
        for (i in 12..len - APP.size) if (APP.indices.all { k -> lower(d[i + k]) == APP[k] }) return true
        return false
    }

    private fun lower(b: Byte) = if (b in 0x41..0x5A) (b + 0x20).toByte() else b
}
