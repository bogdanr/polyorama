package io.github.bogdanr.polyorama.core.kinect

import io.github.bogdanr.polyorama.core.room.Surface
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the Kinects are in the room (plan kinect-lab v1, D4/E2) and the floor geometry built on it.
 *
 * Floor frame, seen from above, metres: the front wall is the line y = 0, the room goes into +y;
 * x runs from the left wall (x = 0) to the right wall (x = [RoomBox.w]); the back wall is y = [RoomBox.d].
 * A position along a wall ([KinectSpot.pos], 0..1) runs from left to right as seen standing in the
 * room facing that wall, the same way round as the unfolded room (left, front, right, back).
 *
 * Cluster document: `kinect.room` = room box, `kinect.<unit id>` = that unit's Kinect spot.
 */
data class RoomBox(val w: Double = 4.0, val d: Double = 4.0) {
    fun encode() = "w=$w&d=$d"

    companion object {
        const val KEY = "kinect.room"
        val RANGE = 1.0..20.0
        fun decode(s: String?): RoomBox {
            val m = form(s)
            val w = m["w"]?.toDoubleOrNull()?.takeIf { it in RANGE } ?: 4.0
            val d = m["d"]?.toDoubleOrNull()?.takeIf { it in RANGE } ?: 4.0
            return RoomBox(w, d)
        }
    }
}

/**
 * One Kinect: on (or just below / above) [wall], at [pos] along it, looking into the room and turned
 * [yawDeg] to its right (negative = to its left). [mirror]: the depth image is mirrored (x flipped)
 * compared to the room; set it if people move the wrong way on the map.
 * Height and pitch are not here: height is the unit's measured mount height, pitch/roll come from the
 * accelerometer, and the probe already gives floor positions.
 */
data class KinectSpot(
    val unitId: String,
    val wall: Surface = Surface.FRONT,
    val pos: Double = 0.5,
    val yawDeg: Double = 0.0,
    val mirror: Boolean = false,
) {
    fun encode() = listOf("wall" to wall.id, "pos" to pos.toString(), "yaw" to yawDeg.toString(), "mirror" to (if (mirror) "1" else "0"))
        .joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }

    companion object {
        const val PREFIX = "kinect."
        fun key(unitId: String) = PREFIX + unitId
        val YAW = -90.0..90.0

        fun decode(unitId: String, s: String?): KinectSpot? {
            if (s.isNullOrBlank()) return null
            val m = form(s)
            val wall = Surface.byId(m["wall"])?.takeIf { it in Surface.WALLS } ?: return null
            return KinectSpot(
                unitId, wall,
                (m["pos"]?.toDoubleOrNull() ?: 0.5).coerceIn(0.0, 1.0),
                (m["yaw"]?.toDoubleOrNull() ?: 0.0).coerceIn(YAW.start, YAW.endInclusive),
                m["mirror"] == "1",
            )
        }

        /** Validates an edit: null = ok, else why not. */
        fun check(wall: String?, pos: Double?, yaw: Double?): String? = when {
            wall != null && Surface.byId(wall)?.takeIf { it in Surface.WALLS } == null -> "wall=left|front|right|back"
            pos != null && (pos !in 0.0..1.0) -> "pos=0..1"
            yaw != null && (yaw !in YAW) -> "yaw=-90..90 (degrees)"
            else -> null
        }
    }
}

/** A point on the floor, metres (see [RoomBox]). */
data class Floor(val x: Double, val y: Double)

/** A person in the room: where, how far from each wall, the nearest wall. */
data class RoomPerson(val id: Int, val at: Floor, val walls: Map<Surface, Double>, val nearest: Surface, val nearestM: Double)

object KinectGeo {
    /** The zone round a wall for E2 enter/leave events. */
    const val NEAR_M = 1.0

    /** Unit vector pointing from [wall] into the room. */
    fun inward(wall: Surface): Floor = when (wall) {
        Surface.FRONT -> Floor(0.0, 1.0)
        Surface.BACK -> Floor(0.0, -1.0)
        Surface.LEFT -> Floor(1.0, 0.0)
        Surface.RIGHT -> Floor(-1.0, 0.0)
        else -> throw IllegalArgumentException("not a wall: $wall")
    }

    /** The point at [pos] along [wall] (left to right facing it). */
    fun onWall(room: RoomBox, wall: Surface, pos: Double): Floor = when (wall) {
        Surface.FRONT -> Floor(pos * room.w, 0.0)
        Surface.RIGHT -> Floor(room.w, pos * room.d)
        Surface.BACK -> Floor(room.w - pos * room.w, room.d)
        Surface.LEFT -> Floor(0.0, room.d - pos * room.d)
        else -> throw IllegalArgumentException("not a wall: $wall")
    }

    /** The Kinect's viewing direction on the floor (unit vector). */
    fun facing(k: KinectSpot): Floor {
        val n = inward(k.wall)
        val r = right(n)
        val a = Math.toRadians(k.yawDeg)
        return Floor(n.x * cos(a) + r.x * sin(a), n.y * cos(a) + r.y * sin(a))
    }

    /** To the right of someone looking along [f] (seen from above, y into the room). */
    fun right(f: Floor) = Floor(-f.y, f.x)

    /**
     * A probe floor position ([x] metres to the camera's right, [z] metres ahead) in room metres.
     */
    fun toRoom(room: RoomBox, k: KinectSpot, x: Double, z: Double): Floor {
        val o = onWall(room, k.wall, k.pos)
        val f = facing(k)
        val r = right(f)
        val sx = if (k.mirror) -x else x
        return Floor(o.x + sx * r.x + z * f.x, o.y + sx * r.y + z * f.y)
    }

    /** Distance from [p] to every wall (negative = outside the room box). */
    fun wallDistances(room: RoomBox, p: Floor): Map<Surface, Double> = linkedMapOf(
        Surface.LEFT to p.x, Surface.FRONT to p.y, Surface.RIGHT to room.w - p.x, Surface.BACK to room.d - p.y,
    )

    fun person(room: RoomBox, k: KinectSpot, id: Int, x: Double, z: Double): RoomPerson {
        val at = toRoom(room, k, x, z)
        val d = wallDistances(room, at)
        val n = d.minByOrNull { it.value }!!
        return RoomPerson(id, at, d, n.key, n.value)
    }

    /** How many people are within [NEAR_M] of each wall (walls with nobody are left out). */
    fun nearCounts(people: List<RoomPerson>): Map<Surface, Int> =
        people.flatMap { p -> p.walls.filter { it.value < NEAR_M }.keys }.groupingBy { it }.eachCount()

    /** Two sightings closer than this are one person in the merged view (D6). */
    const val MERGE_M = 0.4

    /** Merges people seen by several Kinects: points closer than [MERGE_M] become their mean. */
    fun merge(points: List<Floor>): List<Floor> {
        val groups = mutableListOf<MutableList<Floor>>()
        for (p in points) {
            val g = groups.firstOrNull { g -> g.any { hypot(it.x - p.x, it.y - p.y) < MERGE_M } }
            if (g != null) g += p else groups += mutableListOf(p)
        }
        return groups.map { g -> Floor(g.sumOf { it.x } / g.size, g.sumOf { it.y } / g.size) }
    }
}

private fun form(s: String?): Map<String, String> = if (s.isNullOrBlank()) emptyMap() else try {
    s.split('&').filter { it.contains('=') }
        .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
} catch (e: IllegalArgumentException) {
    emptyMap()
}
