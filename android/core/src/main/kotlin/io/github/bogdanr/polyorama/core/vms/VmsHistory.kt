package io.github.bogdanr.polyorama.core.vms

/**
 * Undo and redo for VMS-1 (SMC-PAD plan PD3): the last [depth] edits of the patterns and the sounds, each kept as the
 * whole of what it changed before it ([take]: settings, tempo, swing and every slot of both machines, a few kilobytes
 * at most).
 *
 * An edit is what a person does in one go: a handle dragged, a stroke drawn, a key held, a recording pass. So the
 * state before is taken when an edit begins ([edit]) and kept only when the edit is over (another one begins, or
 * [undo]/[redo] is asked) and something really changed: moving the cursor about costs nothing. Calls of the same kind
 * ([edit]'s key) that follow each other within [GROUP_MS] (a recording pass: [TAKE_MS]) are one edit.
 */
class VmsHistory(
    private val take: () -> ByteArray,
    private val put: (ByteArray) -> Unit,
    private val depth: Int = DEPTH,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val undos = ArrayDeque<ByteArray>()
    private val redos = ArrayDeque<ByteArray>()
    private var before: ByteArray? = null       // the state before the edit going on; null = none
    private var key = 0L
    private var lastMs = 0L

    /** Something that may change the patterns or the sounds is about to be done; [key] says of what kind (same key, same edit). */
    @Synchronized fun edit(key: Long) {
        val now = clockMs()
        if (before != null && key == this.key && now - lastMs < (if (key == TAKE) TAKE_MS else GROUP_MS)) { lastMs = now; return }
        close()
        before = take(); this.key = key; lastMs = now
    }

    /** The edit going on is over: kept if it changed anything. */
    @Synchronized fun close() {
        val b = before ?: return
        before = null
        if (b.contentEquals(take())) return
        undos.addLast(b); if (undos.size > depth) undos.removeFirst()
        redos.clear()
    }

    /**
     * An edit that was made in one go, from the state [before] to the one that is now (a song gone back to how it was
     * loaded, on a bar line): kept if it changed anything, after whatever edit was going on.
     */
    @Synchronized fun edited(before: ByteArray) {
        close()
        if (before.contentEquals(take())) return
        undos.addLast(before); if (undos.size > depth) undos.removeFirst()
        redos.clear()
    }

    /** Puts back the state before the last edit; false when there is none. */
    @Synchronized fun undo(): Boolean {
        close()
        val b = undos.removeLastOrNull() ?: return false
        redos.addLast(take()); if (redos.size > depth) redos.removeFirst()
        put(b)
        return true
    }

    /**
     * What the edit going on changed is taken back, if it is one of [keys] (nothing since was another edit), and
     * forgotten: neither [undo] nor [redo] knows of it. False when it is not, or changed nothing.
     */
    @Synchronized fun takeBack(keys: LongRange): Boolean {
        val b = before ?: return false
        if (key !in keys) return false
        before = null
        if (b.contentEquals(take())) return false
        put(b)
        return true
    }

    /** Does again what the last [undo] took back; false when there is nothing. */
    @Synchronized fun redo(): Boolean {
        close()
        val b = redos.removeLastOrNull() ?: return false
        undos.addLast(take()); if (undos.size > depth) undos.removeFirst()
        put(b)
        return true
    }

    /** True when [undo] has something to take back (an edit going on counts: it may have changed something). */
    val canUndo: Boolean @Synchronized get() = undos.isNotEmpty() || before != null
    val canRedo: Boolean @Synchronized get() = redos.isNotEmpty() && before == null
    /** How many edits can be taken back, the one going on not counted. */
    val undoCount: Int @Synchronized get() = undos.size

    /** Forgets everything (a session loaded from a file). */
    @Synchronized fun reset() { undos.clear(); redos.clear(); before = null }

    companion object {
        const val DEPTH = 32
        /** Calls of one kind closer together than this are one edit. */
        const val GROUP_MS = 1200L
        /** [edit]'s key for what Record keeps while the beat runs: a whole pass is one edit, unless it pauses this long. */
        const val TAKE = -1L
        const val TAKE_MS = 4000L
    }
}
