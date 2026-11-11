package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * How a projector sits, from its tilt sensor (room plan v7, T1). Pure maths, no I/O: the agent
 * feeds it `/sys/devices/platform/prj343x/xyz_data` (the only sensor file it reads, besides the chip's
 * type once: `sensor_type`).
 *
 * Sensor frame (`NOTES-hardware.md`, "Tilt sensor"): the reading is the "up" direction in the
 * projector's own axes, about [ONE_G] counts for 1 g.
 *  - level on a table: z ≈ -1 g; hung upside down (ceiling mount): z ≈ +1 g;
 *  - lens tilted up: y grows towards +1 g (p3 pointing at the ceiling read y = +1.03 g);
 *  - on its side: x ≈ ±1 g.
 *
 * Measured on 2026-10-13: p1/p2 on a table at the front wall (pitch ~21°), p3 at the ceiling
 * (pitch 94°). The x sign, the upside-down mount and the floor are not verified yet (T0): until
 * they are, [Pose.rotation] for a projector on its side is a best guess the user can override.
 */
data class Pose(
    /** What the lens points at. */
    val kind: Kind,
    /**
     * How the picture must be turned so it stands upright on the wall: 0 = normal, 90 / 270 = the
     * projector lies on its side (vertical picture). Only for walls: on the ceiling or the floor
     * "upright" depends on the room, which the sensor can't see.
     */
    val rotation: Int,
    /** Hung upside down: the picture must be flipped (the OEM ceiling mode). Walls only. */
    val upsideDown: Boolean,
) {
    val vertical get() = rotation == 90 || rotation == 270

    fun encode() = "${kind.id},$rotation,${if (upsideDown) 1 else 0}"

    companion object {
        fun decode(s: String?): Pose? {
            val f = s?.split(',') ?: return null
            if (f.size != 3) return null
            val k = Kind.byId(f[0]) ?: return null
            val r = f[1].toIntOrNull()?.takeIf { it in Room.ROTATIONS } ?: return null
            return Pose(k, r, f[2] == "1")
        }
    }
}

/**
 * The sensor files Polyorama ever opens, read only: the reading, and the chip type once. Never `sensor_offset` (any write re-zeroes
 * the tilt sensor and breaks auto keystone, README "Firmware facts and safety"). RoomTest pins it.
 */
object PoseSensor {
    const val PATH = "/sys/devices/platform/prj343x/xyz_data"
    /** Which accelerometer the kernel found (read only, once): 3 = LSM6DSR, 4 = LSM6DSV (later HY450 boards). */
    const val TYPE_PATH = "/sys/devices/platform/prj343x/sensor_type"
    const val LSM6DSV = 4

    /**
     * A HY450 reading ([v], already in the HY300's axes) turned to what the LSM6DSR boards read. The
     * LSM6DSV board (p2) reads 90° off: hung upside down and 10° down like p1 it read
     * (-7694, -40, 1350) where p1 read (48, -1789, 8036) (2026-11-10): its x is our -z, its z our -y.
     * The third axis follows (a turn, not a mirror). Other chips are left as they are.
     */
    fun chipAxes(type: Int?, v: DoubleArray): DoubleArray =
        if (type == LSM6DSV) doubleArrayOf(v[1], -v[2], -v[0]) else v
    /** Readings: every [AWAKE_MS] while awake, every [SLEEP_MS] asleep. */
    const val AWAKE_MS = 500L
    const val SLEEP_MS = 5_000L
}

object PoseClassifier {
    /** Counts for 1 g in `xyz_data` (STK8BA58 at ±4 g, after the driver's FIR). */
    const val ONE_G = 8192.0

    /**
     * Lens elevation beyond which the projector points at the ceiling / the floor: within 30° of
     * straight up / down (owner, 2026-11-11). Elevation is the lens's angle above the horizon
     * whichever way it leans (forward, back, left or right), so this is a 30° cone round vertical.
     * Wall projectors on a table sit at ~21°, far below it...
     */
    const val ENTER_UP_DEG = 60.0
    /** ...and below which it is back on a wall (hysteresis: a projector aimed high never flickers). */
    const val LEAVE_UP_DEG = 50.0
    /** Roll (around the lens) beyond which the projector is on its side, and back. */
    const val ENTER_SIDE_DEG = 55.0
    const val LEAVE_SIDE_DEG = 35.0
    /** Roll beyond which it is upside down (hung from the ceiling), and back. */
    const val ENTER_FLIP_DEG = 145.0
    const val LEAVE_FLIP_DEG = 125.0
    /** Readings far from 1 g are a projector being moved or a bad sample: no pose. */
    const val MIN_G = 0.7
    const val MAX_G = 1.3

    /** Lens elevation in degrees: +90 straight up, -90 straight down. */
    fun elevation(x: Double, y: Double, z: Double): Double {
        val g = sqrt(x * x + y * y + z * z)
        return Math.toDegrees(asin((y / g).coerceIn(-1.0, 1.0)))
    }

    /** Roll around the lens in degrees: 0 level, ±90 on a side, ±180 upside down. */
    fun roll(x: Double, z: Double): Double = Math.toDegrees(atan2(x, -z))

    /**
     * The pose for one reading, or null if it isn't trustworthy. [prev] is the current pose: the
     * thresholds to leave it are wider than the ones to enter it.
     */
    fun classify(x: Double, y: Double, z: Double, prev: Pose? = null): Pose? {
        val g = sqrt(x * x + y * y + z * z) / ONE_G
        if (g < MIN_G || g > MAX_G) return null
        val elev = elevation(x, y, z)
        val upLimit = if (prev?.kind == Kind.CEILING) LEAVE_UP_DEG else ENTER_UP_DEG
        val downLimit = if (prev?.kind == Kind.FLOOR) LEAVE_UP_DEG else ENTER_UP_DEG
        when {
            elev >= upLimit -> return Pose(Kind.CEILING, 0, false)
            elev <= -downLimit -> return Pose(Kind.FLOOR, 0, false)
        }
        val r = roll(x, z)
        val a = abs(r)
        val flipLimit = if (prev?.upsideDown == true) LEAVE_FLIP_DEG else ENTER_FLIP_DEG
        if (a >= flipLimit) return Pose(Kind.WALL, 0, true)
        val sideLimit = if (prev?.vertical == true) LEAVE_SIDE_DEG else ENTER_SIDE_DEG
        if (a >= sideLimit) return Pose(Kind.WALL, if (r > 0) 270 else 90, false)
        return Pose(Kind.WALL, 0, false)
    }
}

/**
 * Turns readings into a pose that only changes once it has held for [stableMs]: a bump, a hand
 * on the projector or a sample taken while carrying it never changes anything.
 */
class PoseFilter(private val stableMs: Long = 3_000) {
    /** The pose everyone sees (null until the first one has held for [stableMs]). */
    var pose: Pose? = null
        private set
    private var candidate: Pose? = null
    private var since = 0L

    /** Feeds one reading; returns true when [pose] changed. */
    fun feed(x: Double, y: Double, z: Double, nowMs: Long): Boolean {
        val p = PoseClassifier.classify(x, y, z, pose ?: candidate) ?: run { candidate = null; return false }
        if (p != candidate) { candidate = p; since = nowMs }
        if (p != pose && nowMs - since >= stableMs) { pose = p; return true }
        return false
    }

    companion object {
        /** `xyz_data` text ("250,3011,-7568") to numbers, or null. */
        fun parse(text: String): DoubleArray? {
            val f = text.trim().split(',').mapNotNull { it.trim().toDoubleOrNull() }
            return if (f.size == 3) f.toDoubleArray() else null
        }
    }
}
