package io.github.bogdanr.polyorama.core.vms

/**
 * What a wall is for while the room plays VMS-1 (plan vms-room-layout v1): the walls follow the life of a sound,
 * clockwise from the far left. Left and front belong to the machine in hand; right and back to all of them.
 */
enum class VmsRole {
    /** The only picture: it follows the hands, as a room of one wall always did. */
    ALONE,
    /** Played: what the pads hold. The machine's pattern, the sampler's pads, the Session, the Songs. The main wall. */
    FRONT,
    /** Shaped: the sound picture of the machine in hand that was last looked at. */
    SHAPED,
    /** Born: what the machine in hand's sound is made of. */
    BORN,
    /** Mixed: the mixer. */
    MIXER,
    /** Heard: sand that everything shakes. */
    HEARD,
    /** Heard: the drums' sand, the bass's sand. */
    HEARD_DRUMS, HEARD_BASS;

    val sand: Boolean get() = this == HEARD || this == HEARD_DRUMS || this == HEARD_BASS
}

/** Deals the room's wall pictures their roles from where each is, seen from the middle of the room. */
object VmsRoles {
    /** Beyond this many degrees off straight ahead a picture is behind the player. */
    const val BEHIND = 135f

    /**
     * A role for each picture, given the angle of each from straight ahead in degrees (positive = to the right,
     * ±180 = behind). The picture nearest straight ahead is the front. On the left, the nearest is where the sound is
     * shaped and the next where it is born; on the right, the nearest is the mixer and the next the sand of all. What
     * is behind, and whatever a side has beyond its two, is sand. A room with pictures on one side only still gets the
     * two that matter most after the front: the shaping first, then the mixer.
     */
    fun deal(angles: FloatArray): Array<VmsRole> {
        val n = angles.size
        val out = Array(n) { VmsRole.ALONE }
        if (n <= 1) return out
        val a = FloatArray(n) { wrap(angles[it]) }
        val front = (0 until n).minByOrNull { Math.abs(a[it]) }!!
        out[front] = VmsRole.FRONT
        val rest = (0 until n).filter { it != front }
        val left = rest.filter { a[it] < 0 && Math.abs(a[it]) <= BEHIND }.sortedBy { Math.abs(a[it]) }
        val right = rest.filter { a[it] >= 0 && Math.abs(a[it]) <= BEHIND }.sortedBy { Math.abs(a[it]) }
        // behind, clockwise: from the right-hand end of the back wall to its left-hand end
        val back = rest.filter { Math.abs(a[it]) > BEHIND }.sortedBy { if (a[it] > 0) a[it] else a[it] + 360f }
        val leftRoles: List<VmsRole>; val rightRoles: List<VmsRole>
        when {
            left.isNotEmpty() && right.isNotEmpty() -> { leftRoles = listOf(VmsRole.SHAPED, VmsRole.BORN); rightRoles = listOf(VmsRole.MIXER, VmsRole.HEARD) }
            right.isEmpty() -> { leftRoles = listOf(VmsRole.SHAPED, VmsRole.MIXER, VmsRole.BORN); rightRoles = emptyList() }
            else -> { leftRoles = emptyList(); rightRoles = if (right.size == 1) listOf(VmsRole.SHAPED) else listOf(VmsRole.MIXER, VmsRole.SHAPED, VmsRole.HEARD) }
        }
        var extra = 0
        fun more() = if (extra++ % 2 == 0) VmsRole.HEARD_DRUMS else VmsRole.HEARD_BASS
        for ((k, i) in left.withIndex()) out[i] = leftRoles.getOrNull(k) ?: more()
        for ((k, i) in right.withIndex()) out[i] = rightRoles.getOrNull(k) ?: more()
        val behind = when (back.size) {
            0 -> emptyList()
            1 -> listOf(VmsRole.HEARD)
            2 -> listOf(VmsRole.HEARD_DRUMS, VmsRole.HEARD_BASS)
            // the drums' at one end, the bass's at the other, the sand of everything between them
            else -> List(back.size) { k -> if (k == 0) VmsRole.HEARD_DRUMS else if (k == back.size - 1) VmsRole.HEARD_BASS else VmsRole.HEARD }
        }
        for ((k, i) in back.withIndex()) out[i] = behind[k]
        return out
    }

    /**
     * A picture's angle for [deal], in degrees: where its middle is seen from the middle of the room, on a wall whose
     * normal is turned [wallYaw] radians from straight ahead, [dist] away, the picture's middle [across] to the right on
     * it. What wall it is on decides whether it is behind: a picture of the back wall is, however far to a side it
     * hangs, and one of a side wall is not, however deep the room.
     */
    fun angle(wallYaw: Double, across: Double, dist: Double): Float {
        val a = wrap(Math.toDegrees(wallYaw + Math.atan2(across, dist)).toFloat())
        val wall = Math.abs(wrap(Math.toDegrees(wallYaw).toFloat()))
        return when {
            wall > 135f && Math.abs(a) <= BEHIND -> if (a < 0) -(BEHIND + 1f) else BEHIND + 1f
            wall <= 135f && Math.abs(a) > BEHIND -> if (a < 0) -(BEHIND - 1f) else BEHIND - 1f
            else -> a
        }
    }

    /**
     * The angles of [count] pictures that stand in a row with no room known (the order a room is read: left, front,
     * right, back): spread evenly round the player, the middle one ahead.
     */
    fun row(count: Int): FloatArray = FloatArray(count) { i -> if (count <= 1) 0f else wrap((i - (count - 1) / 2) * minOf(60f, 360f / count)) }

    private fun wrap(deg: Float): Float { var d = deg % 360f; if (d > 180f) d -= 360f; if (d <= -180f) d += 360f; return d }
}
