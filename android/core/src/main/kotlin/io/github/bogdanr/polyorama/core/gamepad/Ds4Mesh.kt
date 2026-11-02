package io.github.bogdanr.polyorama.core.gamepad

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The DualShock 4 drawn by Controller Live (Controller Live plan, CL3): a real 3D model, "PS4
 * Dualshock Controller" by Jeppe Hove-Nyborg (Sketchfab, CC BY 4.0), turned into pad axes and split
 * into its parts by `android/tools/ds4_mesh.py` (asset `models/ds4.mesh`, format in that script).
 *
 * Pad units: x right, y up out of the face, z toward the player; the pad is 2 wide. Each part knows
 * how it moves: sticks lean about the bottom of their shaft, triggers swing about their hinge,
 * buttons sink a little. Share, Options and PS are moulded into the top shell: [SPOTS] marks them
 * (an ellipse on the face) so they can light too. Pure Kotlin, no Android.
 */
class Ds4Mesh(bytes: ByteArray) {
    /** The part kinds, in the file's order (`ROLES` in ds4_mesh.py). */
    enum class Role(val button: Ds4Report.Button?) {
        SHELL_TOP(null), SHELL_BOTTOM(null), STICK_L(Ds4Report.Button.L3), STICK_R(Ds4Report.Button.R3),
        L2(Ds4Report.Button.L2), R2(Ds4Report.Button.R2), L1(Ds4Report.Button.L1), R1(Ds4Report.Button.R1),
        UP(Ds4Report.Button.UP), DOWN(Ds4Report.Button.DOWN), LEFT(Ds4Report.Button.LEFT), RIGHT(Ds4Report.Button.RIGHT),
        TRIANGLE(Ds4Report.Button.TRIANGLE), CIRCLE(Ds4Report.Button.CIRCLE), CROSS(Ds4Report.Button.CROSS), SQUARE(Ds4Report.Button.SQUARE),
        TOUCHPAD(Ds4Report.Button.PAD), LIGHTSTRIP(null), OTHER(null),
        /** The lightbar's window on the front, under the touchpad. */
        LIGHTBAR(null),
    }

    class Part(val role: Role, val pos: FloatArray, val idx: ShortArray) {
        val min = FloatArray(3) { Float.MAX_VALUE }
        val max = FloatArray(3) { -Float.MAX_VALUE }
        init {
            for (v in 0 until pos.size / 3) for (a in 0..2) { min[a] = min(min[a], pos[3 * v + a]); max[a] = max(max[a], pos[3 * v + a]) }
        }
        fun centre(a: Int) = (min[a] + max[a]) / 2
    }

    /** A lit area on the shell: centre x, z and half sizes on the face (pad units). */
    class Spot(val button: Ds4Report.Button, val x: Float, val z: Float, val rx: Float, val rz: Float)

    val parts: List<Part>

    init {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 24 && String(bytes, 0, 4, Charsets.US_ASCII) == "DS4M") { "not a DS4 mesh" }
        b.position(4)
        val version = b.short.toInt(); require(version == 1) { "DS4 mesh version $version" }
        val n = b.short.toInt() and 0xFFFF
        val lo = floatArrayOf(b.float, b.float, b.float); val step = b.float
        val out = ArrayList<Part>(n)
        repeat(n) {
            val role = Role.entries[b.get().toInt() and 0xFF]
            val nv = b.short.toInt() and 0xFFFF; val nt = b.short.toInt() and 0xFFFF
            val pos = FloatArray(nv * 3)
            for (i in 0 until nv * 3) pos[i] = lo[i % 3] + (b.short + 32768) * step
            val idx = ShortArray(nt * 3) { b.short }
            out += Part(role, pos, idx)
        }
        require(b.remaining() == 0) { "DS4 mesh: ${b.remaining()} bytes left over" }
        parts = out
    }

    fun part(r: Role) = parts.first { it.role == r }

    // ---- How parts move ------------------------------------------------------------------------

    /**
     * The part's own transform this frame (row-major 3×4, pad units) into [m]: a stick leaning to
     * [ax], [ay] (−1..1, y toward the player) and sinking when [pressed]; a trigger pulled to [v];
     * a button sunk by [press] (0..1).
     */
    fun stickMatrix(right: Boolean, ax: Float, ay: Float, pressed: Boolean, m: FloatArray) {
        val p = part(if (right) Role.STICK_R else Role.STICK_L)
        // pivot: the bottom of the shaft, under the cap
        val px = p.centre(0); val py = p.min[1]; val pz = p.centre(2)
        // lean up to STICK_DEG toward the push: rotate about the axis (ay, 0, −ax)
        val l = sqrt(ax * ax + ay * ay)
        val ang = Math.toRadians(STICK_DEG * min(1f, l).toDouble()).toFloat()
        if (l < 1e-4f) identity(m) else rotation(ay / l, 0f, -ax / l, ang, m)
        around(m, px, py, pz)
        if (pressed) m[7] -= 0.02f
    }

    fun triggerMatrix(right: Boolean, v: Float, m: FloatArray) {
        val p = part(if (right) Role.R2 else Role.L2)
        // hinge: along x at the top rear of the paddle; pulling swings its tip back toward the player
        rotation(1f, 0f, 0f, -Math.toRadians(TRIGGER_DEG * v.coerceIn(0f, 1f).toDouble()).toFloat(), m)
        around(m, p.centre(0), p.max[1], p.max[2])
    }

    fun pressMatrix(press: Float, m: FloatArray) { identity(m); m[7] = -PRESS * press.coerceIn(0f, 1f) }

    /** Height of a part's top at x, z (finger rings on the touchpad, hold rings on the shell). */
    fun topY(role: Role, x: Float, z: Float): Float {
        val p = part(role)
        var best = -Float.MAX_VALUE; var bestD = Float.MAX_VALUE; var nearY = p.max[1]
        for (v in 0 until p.pos.size / 3) {
            val dx = p.pos[3 * v] - x; val dz = p.pos[3 * v + 2] - z
            val d = dx * dx + dz * dz
            if (d < 0.0025f) best = max(best, p.pos[3 * v + 1])
            if (d < bestD) { bestD = d; nearY = p.pos[3 * v + 1] }
        }
        return if (best > -Float.MAX_VALUE) best else nearY
    }

    /** A touch (0..1919, 0..941) to pad x, z on the touchpad's top. */
    fun touchXZ(tx: Int, ty: Int, dst: FloatArray) {
        val p = part(Role.TOUCHPAD)
        val inset = 0.03f
        dst[0] = p.min[0] + inset + (p.max[0] - p.min[0] - 2 * inset) * (tx / (Ds4Report.TOUCH_W - 1f)).coerceIn(0f, 1f)
        dst[1] = p.min[2] + inset + (p.max[2] - p.min[2] - 2 * inset) * (ty / (Ds4Report.TOUCH_H - 1f)).coerceIn(0f, 1f)
    }

    companion object {
        const val STICK_DEG = 22.0
        const val TRIGGER_DEG = 24.0
        const val PRESS = 0.012f
        /** Share, Options and PS on the top shell (read off the model's top view). */
        val SPOTS = listOf(
            Spot(Ds4Report.Button.SHARE, -0.36f, -0.31f, 0.026f, 0.055f),
            Spot(Ds4Report.Button.OPTIONS, 0.355f, -0.31f, 0.026f, 0.055f),
            Spot(Ds4Report.Button.PS, 0.0f, 0.17f, 0.058f, 0.04f),
        )

        fun identity(m: FloatArray) { m.fill(0f); m[0] = 1f; m[5] = 1f; m[10] = 1f }

        /** Rotation by [a] radians about the unit axis (x, y, z), into a 3×4 [m] (no translation). */
        fun rotation(x: Float, y: Float, z: Float, a: Float, m: FloatArray) {
            val c = cos(a); val s = sin(a); val t = 1 - c
            m[0] = t * x * x + c; m[1] = t * x * y - s * z; m[2] = t * x * z + s * y; m[3] = 0f
            m[4] = t * x * y + s * z; m[5] = t * y * y + c; m[6] = t * y * z - s * x; m[7] = 0f
            m[8] = t * x * z - s * y; m[9] = t * y * z + s * x; m[10] = t * z * z + c; m[11] = 0f
        }

        /** Makes the 3×4 [m] act about the point (x, y, z) instead of the origin. */
        fun around(m: FloatArray, x: Float, y: Float, z: Float) {
            for (r in 0..2) m[4 * r + 3] += (if (r == 0) x else if (r == 1) y else z) - (m[4 * r] * x + m[4 * r + 1] * y + m[4 * r + 2] * z)
        }

        /** Applies the 3×4 [m] to the point at [src] index [at], into [dst] index [to]. */
        fun apply(m: FloatArray, src: FloatArray, at: Int, dst: FloatArray, to: Int) {
            val x = src[at]; val y = src[at + 1]; val z = src[at + 2]
            dst[to] = m[0] * x + m[1] * y + m[2] * z + m[3]
            dst[to + 1] = m[4] * x + m[5] * y + m[6] * z + m[7]
            dst[to + 2] = m[8] * x + m[9] * y + m[10] * z + m[11]
        }
    }
}

/**
 * Where the pad is drawn (Controller Live plan, CL3): the pad's rotation ([PadPose.matrix]) seen
 * from the player's seat [ELEVATION] above, with a mild perspective, centred at [cx], [cy] (design
 * px) at [scale] px per pad unit. The GL renderer and the Canvas overlay both use it, so rings and
 * labels sit exactly on the model.
 */
class PadCamera {
    var cx = 640f; var cy = 352f; var scale = 262f
    /** Pad → view rotation (row-major 3×3), after [pose]. */
    val m = FloatArray(9)
    private val view = FloatArray(9)

    init {
        val e = Math.toRadians(ELEVATION)
        view[0] = 1f
        view[4] = cos(e).toFloat(); view[5] = -sin(e).toFloat()
        view[7] = sin(e).toFloat(); view[8] = cos(e).toFloat()
        pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
    }

    fun pose(r: FloatArray) {
        for (a in 0..2) for (b in 0..2) {
            var s = 0f
            for (k in 0..2) s += view[3 * a + k] * r[3 * k + b]
            m[3 * a + b] = s
        }
    }

    /** Pad point → design px x, y into [dst]; returns the depth (+ toward the viewer). */
    fun project(x: Float, y: Float, z: Float, dst: FloatArray): Float {
        val px = x - CENTRE_X; val py = y - CENTRE_Y; val pz = z - CENTRE_Z
        val vx = m[0] * px + m[1] * py + m[2] * pz
        val vy = m[3] * px + m[4] * py + m[5] * pz
        val vz = m[6] * px + m[7] * py + m[8] * pz
        val p = CAMERA / (CAMERA - vz)
        dst[0] = cx + vx * p * scale; dst[1] = cy - vy * p * scale
        return vz
    }

    /** How much a pad direction faces the viewer (−1 away .. 1 toward). */
    fun facing(nx: Float, ny: Float, nz: Float) = m[6] * nx + m[7] * ny + m[8] * nz

    companion object {
        const val ELEVATION = 48.0
        const val CAMERA = 7f
        /** The pad turns about its middle. */
        const val CENTRE_X = 0f
        const val CENTRE_Y = -0.05f
        const val CENTRE_Z = 0.15f
    }
}
