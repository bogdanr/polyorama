package io.github.bogdanr.polyorama.core.remote

/**
 * The room's volume (volume plan v2, owner 2026-11-03: "the remote's volume keys set every
 * projector on its own; can we set it at the cluster level?"). One level for every wall, carried in
 * the replicated [UiState] so a press shows on every wall within a datagram; each unit plays it at
 * [level] plus its own trim. The cluster setting `volume` keeps the last level across reboots.
 *
 * [level] 0-100 (-1 = not known yet: no wall has said, the agent seeds it from the setting),
 * [muted], [tMs] shared show ms of the change that set it (0 = a seed: nothing to show on the walls).
 */
data class RoomVolume(val level: Int = -1, val muted: Boolean = false, val tMs: Long = 0) {
    val known get() = level >= 0

    /** One press of [key] (VOL_UP / VOL_DOWN / MUTE) at [tMs]; null = not a volume key or nothing to do. */
    fun press(key: Key, repeat: Int, tMs: Long): RoomVolume? = when (key) {
        // Up or down also unmutes, like a TV: the level shown is the level heard.
        Key.VOL_UP -> if (!known) null else copy(level = (level + STEP).coerceAtMost(MAX), muted = false, tMs = tMs)
        Key.VOL_DOWN -> if (!known) null else copy(level = (level - STEP).coerceAtLeast(0), muted = false, tMs = tMs)
        // Held, mute would flicker: only the first frame toggles.
        Key.MUTE -> if (!known || repeat > 0) null else copy(muted = !muted, tMs = tMs)
        else -> null
    }

    /** On the wire: `v:<level>:<0|1>:<t>`. */
    fun wire() = "v:$level:${if (muted) 1 else 0}:$tMs"

    companion object {
        const val STEP = 5
        const val MAX = 100
        val KEYS = setOf(Key.VOL_UP, Key.VOL_DOWN, Key.MUTE)

        fun parse(s: String): RoomVolume? = try {
            val p = s.split(':')
            if (p.size != 4 || p[0] != "v") null else RoomVolume(p[1].toInt().coerceIn(-1, MAX), p[2] == "1", p[3].toLong())
        } catch (e: RuntimeException) {
            null
        }

        /** What this unit plays: the room level plus its [trim], 0 when muted. */
        fun heard(v: RoomVolume, trim: Int): Int = if (v.muted || !v.known) 0 else (v.level + trim).coerceIn(0, MAX)
    }
}
