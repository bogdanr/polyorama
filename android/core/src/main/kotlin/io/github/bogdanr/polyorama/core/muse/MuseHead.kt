package io.github.bogdanr.polyorama.core.muse

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The mirror head of Muse Live (Muse plan v1, MU2): a line drawing of a head wearing the band that
 * moves like the wearer's reflection. Tilt your right ear down and the head on the wall tilts to
 * your right; look up and it looks up; turn left and it turns to your left.
 *
 * It is a small 3D model, drawn orthographically: a head surface (a skull that tapers through the
 * jaw to a rounded chin), curves on it (brows, closed eyes, nose, mouth, ears, the band and its four
 * electrodes), a neck and fixed shoulders. The outline is the convex hull of the projected surface,
 * so it stays true at every angle; curves on the far side are hidden by their surface normal.
 *
 * Head units, y up, z toward the viewer, x to the viewer's right (= the wearer's right, a mirror).
 * The crown is at y ≈ 1, the chin at y ≈ −1.08, the shoulders at y ≈ −2.4. Pure maths, no Android.
 */
class MuseHead {
    // ---- Surface ---------------------------------------------------------------------------------

    private val surf: FloatArray   // x y z per grid point
    private val surfN: Int

    /** Projected outline (x, y pairs, counter-clockwise), [hullN] points. */
    val hull: FloatArray
    var hullN = 0; private set
    private val proj: FloatArray
    private val order: Array<Int>

    /** Curves drawn on the head, in head coordinates (x y z triplets), with their kind. */
    enum class Kind { BROW, EYE, NOSE, MOUTH, EAR, BAND, JAW }
    class Curve(val kind: Kind, val pts: FloatArray) { val n get() = pts.size / 3 }
    val curves = ArrayList<Curve>()

    /**
     * Face parts that move, drawn by the reader rather than from [curves]: per eye (viewer's left,
     * right) the upper lid open and shut (same points, so a blink is a blend of the two) and the
     * pupil; the mouth at rest and pressed shut; the jaw muscles (masseters) that a clench lights.
     */
    val lidOpen = arrayOfNulls<Curve>(2)
    val lidShut = arrayOfNulls<Curve>(2)
    val pupils = FloatArray(6)
    lateinit var mouthRest: Curve; private set
    lateinit var mouthPressed: Curve; private set
    val masseters = ArrayList<Curve>(4)

    /** Electrodes TP9, AF7, AF8, TP10 (x y z triplets, on the band). */
    val electrodes = FloatArray(12)

    /** Neck: where it leaves the head (head coordinates, moves) and where it meets the shoulders (fixed). */
    val neckTop = floatArrayOf(-0.36f, -0.70f, -0.30f, 0.36f, -0.70f, -0.30f)
    val neckBase = floatArrayOf(-0.44f, -1.62f, 0.44f, -1.62f)
    /** Shoulders (fixed): two curves from the neck base outward, x y pairs. */
    val shoulders: Array<FloatArray>

    // rotation: rows of the 3x3 matrix
    private val m = FloatArray(9)

    init {
        val levels = 52; val around = 48
        surfN = levels * around
        surf = FloatArray(surfN * 3)
        var k = 0
        for (i in 0 until levels) {
            // denser at the crown and the chin, where the outline turns fastest
            val y = Y_TOP - (Y_TOP - Y_CHIN) * (1 - cos(PI * i / (levels - 1))) / 2
            for (j in 0 until around) {
                val phi = 2 * PI * j / around - PI
                surfacePoint(y, phi, 1.0, surf, k); k += 3
            }
        }
        hull = FloatArray(surfN * 2 + 4)
        proj = FloatArray(surfN * 2)
        order = Array(surfN) { it }
        buildCurves()
        shoulders = Array(2) { side ->
            val s = if (side == 0) -1f else 1f
            val n = 24
            FloatArray(n * 2) { idx ->
                val t = (idx / 2) / (n - 1f)
                // from the neck base: a short trapezius slope, then the round of the shoulder
                val x = 0.44f + 1.30f * t
                val y = -1.62f - 0.26f * t * t - 0.50f * smoothF(0.66f, 1f, t) * smoothF(0.66f, 1f, t)
                if (idx % 2 == 0) s * x else y
            }
        }
        pose(0.0, 0.0, 0.0)
    }

    /** Puts the head at [pitchDeg] (+ chin up), [rollDeg] (+ right ear down), [yawDeg] (+ turned left). */
    fun pose(pitchDeg: Double, rollDeg: Double, yawDeg: Double) {
        // mirror: each of the wearer's turns is the same turn of the reflection (see the class doc)
        val ax = Math.toRadians(-pitchDeg.coerceIn(-60.0, 60.0))
        val az = Math.toRadians(-rollDeg.coerceIn(-60.0, 60.0))
        val ay = Math.toRadians(-yawDeg.coerceIn(-80.0, 80.0))
        // R = Rz(az) · Rx(ax) · Ry(ay): turn, then nod, then tilt, as a neck does
        val cx = cos(ax); val sx = sin(ax); val cy = cos(ay); val sy = sin(ay); val cz = cos(az); val sz = sin(az)
        // Rx·Ry
        val a = doubleArrayOf(cy, 0.0, sy, sx * sy, cx, -sx * cy, -cx * sy, sx, cx * cy)
        for (r in 0..2) {
            // Rz row r times (Rx·Ry)
            val z0 = if (r == 0) cz else if (r == 1) sz else 0.0
            val z1 = if (r == 0) -sz else if (r == 1) cz else 0.0
            val z2 = if (r == 2) 1.0 else 0.0
            for (c in 0..2) m[3 * r + c] = (z0 * a[c] + z1 * a[3 + c] + z2 * a[6 + c]).toFloat()
        }
        for (i in 0 until surfN) {
            val b = 3 * i
            val x = surf[b] - PIVOT_X; val y = surf[b + 1] - PIVOT_Y; val z = surf[b + 2] - PIVOT_Z
            proj[2 * i] = m[0] * x + m[1] * y + m[2] * z + PIVOT_X
            proj[2 * i + 1] = m[3] * x + m[4] * y + m[5] * z + PIVOT_Y
        }
        convexHull()
    }

    /** Rotates the head point at [src][at..at+2] into [dst][to] (x, y) and returns its depth (z). */
    fun place(src: FloatArray, at: Int, dst: FloatArray, to: Int): Float {
        val x = src[at] - PIVOT_X; val y = src[at + 1] - PIVOT_Y; val z = src[at + 2] - PIVOT_Z
        dst[to] = m[0] * x + m[1] * y + m[2] * z + PIVOT_X
        dst[to + 1] = m[3] * x + m[4] * y + m[5] * z + PIVOT_Y
        return m[6] * x + m[7] * y + m[8] * z + PIVOT_Z
    }

    /** How much the surface at head point [src][at] faces the viewer (−1 away .. 1 toward). */
    fun facing(src: FloatArray, at: Int, kind: Kind? = null): Float {
        var nx: Float; var ny: Float; var nz: Float
        if (kind == Kind.EAR) {
            // the ear's own plane faces out and a little forward
            nx = sign(src[at]) * 0.8f; ny = 0f; nz = 0.6f
        } else {
            nx = src[at] / (0.76f * 0.76f); ny = (src[at + 1] - 0.1f) / 1.2f; nz = src[at + 2] / (0.9f * 0.9f)
        }
        val l = sqrt(nx * nx + ny * ny + nz * nz)
        nx /= l; ny /= l; nz /= l
        return m[6] * nx + m[7] * ny + m[8] * nz
    }

    // ---- Shape -----------------------------------------------------------------------------------

    /** Half width of the head at height [y]: a round skull, cheekbones at y≈0.1, a jaw that narrows to the chin. */
    private fun width(y: Double): Double = when {
        y >= 0.1 -> 0.76 * sqrt(max(0.0, 1 - ((y - 0.1) / (Y_TOP - 0.1)).pow(2)))
        y >= JAW_END -> { val t = (0.1 - y) / (0.1 - JAW_END); 0.76 - 0.06 * t - 0.30 * t.pow(2.6) }
        else -> 0.40 * sqrt(max(0.0, 1 - ((JAW_END - y) / (JAW_END - Y_CHIN)).pow(2)))
    }

    /** Depth in front of the head's axis: forehead, face, chin. */
    private fun front(y: Double): Double = when {
        y >= 0.1 -> 0.86 * sqrt(max(0.0, 1 - ((y - 0.1) / (Y_TOP - 0.1)).pow(2)))
        y >= JAW_END -> { val t = (0.1 - y) / (0.1 - JAW_END); 0.86 - 0.08 * t - 0.06 * t * t }
        else -> 0.72 * sqrt(max(0.0, 1 - ((JAW_END - y) / (JAW_END - Y_CHIN)).pow(2))).let { 0.22 + 0.50 * it }
    }

    /** Depth behind the axis: the back of the skull, then the nape running into the neck. */
    private fun back(y: Double): Double = when {
        y >= 0.0 -> 1.0 * sqrt(max(0.0, 1 - (y / Y_TOP).pow(2)))
        else -> { val t = (-y / -Y_CHIN).coerceIn(0.0, 1.0); 1.0 - 0.72 * t.pow(1.3) }
    }

    /** The surface point at height [y], angle [phi] (0 = front, + toward the viewer's right), pushed out by [out]. */
    private fun surfacePoint(y: Double, phi: Double, out: Double, dst: FloatArray, at: Int) {
        val s = sin(phi); val c = cos(phi)
        // a slightly squared cross-section (superellipse, n = 2.4)
        val e = 2.0 / 2.4
        val w = width(y) * out
        val d = (if (c >= 0) front(y) else back(y)) * out
        dst[at] = (w * sign(s) * abs(s).pow(e)).toFloat()
        // the underside of the jaw rises toward the back, to the angle of the jaw below the ear
        dst[at + 1] = (if (c < 0 && y < -0.5) -0.5 + (y + 0.5) * (1 + 0.6 * c) else y).toFloat()
        dst[at + 2] = (d * sign(c) * abs(c).pow(e)).toFloat()
    }

    private fun curve(kind: Kind, n: Int, f: (Double, FloatArray, Int) -> Unit): Curve {
        val p = FloatArray(n * 3)
        for (i in 0 until n) f(i / (n - 1.0), p, 3 * i)
        return Curve(kind, p).also { curves += it }
    }

    private fun loose(kind: Kind, n: Int, f: (Double, FloatArray, Int) -> Unit): Curve {
        val p = FloatArray(n * 3)
        for (i in 0 until n) f(i / (n - 1.0), p, 3 * i)
        return Curve(kind, p)
    }

    private fun buildCurves() {
        for (s in doubleArrayOf(-1.0, 1.0)) {
            // brows: a soft arch
            curve(Kind.BROW, 12) { u, p, at -> surfacePoint(0.17 + 0.05 * sin(PI * u) - 0.02 * u, s * (0.16 + 0.44 * u), 1.01, p, at) }
            // eyes: the lower lid stays; the upper lid is an almond arch open, and lies just above
            // the lower one shut (a blink blends the two)
            val side = if (s < 0) 0 else 1
            fun eyeX(u: Double) = s * (0.21 + 0.34 * u)
            fun eyeY(u: Double) = -0.03 + 0.012 * u
            curve(Kind.EYE, 12) { u, p, at -> surfacePoint(eyeY(u) - 0.032 * sin(PI * u), eyeX(u), 1.01, p, at) }
            lidOpen[side] = loose(Kind.EYE, 12) { u, p, at -> surfacePoint(eyeY(u) + 0.075 * sin(PI * u).pow(0.85), eyeX(u), 1.01, p, at) }
            lidShut[side] = loose(Kind.EYE, 12) { u, p, at -> surfacePoint(eyeY(u) - 0.022 * sin(PI * u), eyeX(u), 1.01, p, at) }
            surfacePoint(eyeY(0.5) + 0.012, eyeX(0.5), 1.01, pupils, 3 * side)
            // jaw muscles: two short strokes on the cheek above the angle of the jaw, lit by a clench
            for (k in 0..1) masseters += loose(Kind.JAW, 8) { u, p, at ->
                val y = -0.40 - 0.30 * u - 0.04 * k
                surfacePoint(y, s * (1.02 + 0.10 * k + 0.06 * u), 1.01, p, at)
            }
            // ear: a C from the top of its root, out and back, down to the lobe
            curve(Kind.EAR, 20) { u, p, at ->
                val t = Math.toRadians(118.0 - 236.0 * u)
                val b = 0.07 + 0.09 * cos(t)         // back from the root
                val v = -0.15 + 0.27 * sin(t)       // up
                val y = v
                val w = width(y) * 0.97
                p[at] = (s * (w + 0.01 + 0.55 * b)).toFloat()
                p[at + 1] = y.toFloat()
                p[at + 2] = (-0.04 - 0.80 * b).toFloat()
            }
        }
        // nose: the bridge, down the side to the tip, under it to the nostrils
        curve(Kind.NOSE, 14) { u, p, at ->
            val y: Double; val x: Double; val dz: Double
            if (u < 0.72) { val t = u / 0.72; y = -0.04 - 0.38 * t; x = 0.05 + 0.05 * t; dz = 0.02 + 0.17 * t * t }
            else { val t = (u - 0.72) / 0.28; y = -0.42 - 0.05 * sin(PI / 2 * t); x = 0.10 - 0.20 * t; dz = 0.19 - 0.13 * t }
            p[at] = x.toFloat(); p[at + 1] = y.toFloat(); p[at + 2] = (front(y) + dz).toFloat()
        }
        // mouth: a short, quiet line, the corners a touch up
        mouthRest = loose(Kind.MOUTH, 10) { u, p, at -> surfacePoint(-0.66 + 0.03 * (2 * u - 1).pow(2), 0.26 * (2 * u - 1), 1.01, p, at) }
        // pressed: straight, a touch wider and lower, the corners pulled down
        mouthPressed = loose(Kind.MOUTH, 10) { u, p, at -> surfacePoint(-0.675 - 0.012 * (2 * u - 1).pow(4), 0.29 * (2 * u - 1), 1.01, p, at) }
        // the band: across the forehead, over the ears, down behind them
        curve(Kind.BAND, 64) { u, p, at ->
            val phi = -2.05 + 4.1 * u
            surfacePoint(bandY(phi), phi, 1.035, p, at)
        }
        // TP9 (wearer's left = viewer's left), AF7, AF8, TP10
        val phis = doubleArrayOf(-1.95, -0.55, 0.55, 1.95)
        for (i in 0..3) surfacePoint(bandY(phis[i]), phis[i], 1.06, electrodes, 3 * i)
    }

    private fun bandY(phi: Double): Double = 0.42 - 0.05 * phi * phi.coerceIn(-0.6, 0.6) * sign(phi) - 0.50 * smooth(0.6, 1.95, abs(phi))

    // ---- Outline ---------------------------------------------------------------------------------

    /** Monotone chain convex hull of the projected surface, into [hull]. */
    private fun convexHull() {
        val p = proj
        java.util.Arrays.sort(order) { a, b -> val d = p[2 * a] - p[2 * b]; if (d != 0f) d.sign.toInt() else (p[2 * a + 1] - p[2 * b + 1]).sign.toInt() }
        val h = IntArray(2 * surfN)
        var k = 0
        fun cross(o: Int, a: Int, b: Int) = (p[2 * a] - p[2 * o]) * (p[2 * b + 1] - p[2 * o + 1]) - (p[2 * a + 1] - p[2 * o + 1]) * (p[2 * b] - p[2 * o])
        for (i in 0 until surfN) {
            val q = order[i]
            while (k >= 2 && cross(h[k - 2], h[k - 1], q) <= 0) k--
            h[k++] = q
        }
        val lower = k + 1
        for (i in surfN - 2 downTo 0) {
            val q = order[i]
            while (k >= lower && cross(h[k - 2], h[k - 1], q) <= 0) k--
            h[k++] = q
        }
        hullN = k - 1
        for (i in 0 until hullN) { hull[2 * i] = p[2 * h[i]]; hull[2 * i + 1] = p[2 * h[i] + 1] }
    }

    companion object {
        /** A point is drawn when [facing] is above this; lines on the head are also clipped to [hull]. */
        const val VISIBLE = 0.12f
        const val Y_TOP = 1.0
        const val JAW_END = -0.86
        const val Y_CHIN = -1.08
        /** Nods and tilts turn about the top of the neck, not the middle of the head. */
        const val PIVOT_X = 0f
        const val PIVOT_Y = -0.85f
        const val PIVOT_Z = -0.2f

        private fun smooth(a: Double, b: Double, x: Double): Double { val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
        private fun smoothF(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
    }
}
