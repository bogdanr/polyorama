package io.github.bogdanr.polyorama.core.muse

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The one head of the Muse screens (owner 2026-12-25: "variant A, everywhere"): a realistic head wearing the band, in a
 * few pen strokes, that moves like the wearer's reflection. Tilt your right ear down and it tilts to your right, look
 * up and it looks up, turn left and it turns to your left; it blinks, looks aside, lifts its brows and clenches.
 *
 * A 3D mesh (`muse/head.bin`, from `tools/muse/head/export.py`; MakeHuman's CC0 base mesh, an average face) is posed
 * and put in a small depth buffer. The lines are its outline and folds, found where the surface turns away from the
 * viewer, and curves pinned to it (lids, nose, mouth, ears, the band); what the buffer hides is left out. A line does
 * not switch on and off: it remembers how much of it showed and swells or thins to it over [EASE_MS] (the owner saw the
 * first version flicker: a head that hardly moves keeps crossing the edge between seen and hidden).
 *
 * Head units: y = 0 at the pupils, the crown 1.05, the chin -0.9; x to the viewer's right (= the wearer's, a mirror),
 * z toward the viewer. [draw] leaves filled shapes in px; the reader only colours them. Pure maths, no Android.
 */
class MuseHead {
    /** Filled outlines, all turning the same way (fill nonzero): piece i = points [ends][i-1] until [ends][i] of [xy]. */
    class Shape {
        var xy = FloatArray(4096); private set
        var ends = IntArray(64); private set
        var pieces = 0; private set
        private var n = 0
        internal fun clear() { n = 0; pieces = 0 }
        internal fun add(x: Float, y: Float) {
            if (2 * n + 2 > xy.size) xy = xy.copyOf(xy.size * 2)
            xy[2 * n] = x; xy[2 * n + 1] = y; n++
        }
        internal fun scale(k: Float) { for (i in 0 until 2 * (if (pieces == 0) 0 else ends[pieces - 1])) xy[i] *= k }
        fun copyLast(o: Shape) { for (i in (if (o.pieces > 1) o.ends[o.pieces - 2] else 0) until o.ends[o.pieces - 1]) add(o.xy[2 * i], o.xy[2 * i + 1]); close() }
        fun close() {
            val from = if (pieces == 0) 0 else ends[pieces - 1]
            if (n - from < 3) { n = from; return }
            var area = 0f; var j = n - 1
            for (i in from until n) { area += xy[2 * j] * xy[2 * i + 1] - xy[2 * i] * xy[2 * j + 1]; j = i }
            if (area < 0) { var a = from; var b = n - 1; while (a < b) { for (k in 0..1) { val t = xy[2 * a + k]; xy[2 * a + k] = xy[2 * b + k]; xy[2 * b + k] = t }; a++; b-- } }
            if (pieces == ends.size) ends = ends.copyOf(2 * pieces)
            ends[pieces++] = n
        }
    }

    /** The head's lines; the band; the pod on the forehead (where the pulse is read); the jaw muscles, only in a clench. */
    val ink = Shape(); val band = Shape(); val pod = Shape(); val muscle = Shape()
    /** Drawn before [ink] in black: what the head hides of the page behind it (from above only). */
    val body = Shape()
    /** Per eye, when [eyeOpen]: the opening to clip to, the iris (light), and pupil and glint on it (black). */
    val opening = Array(2) { Shape() }; val iris = Array(2) { Shape() }; val pupil = Array(2) { Shape() }
    val eyeOpen = BooleanArray(2)
    /** TP9, AF7, AF8, TP10: x, y in px; whether each is on the near side; the size of their dots. */
    val electrodes = FloatArray(8); val electrodeSeen = BooleanArray(4); var electrodeR = 0f; private set
    /** The pod's middle, px, and whether it faces the viewer (never from above). */
    var podX = 0f; private set
    var podY = 0f; private set
    var podSeen = false; private set

    /** What the wearer does, 0..1; [gaze] -1..1, + to the wearer's right. */
    var blink = 0f; var brows = 0f; var clench = 0f; var gaze = 0f
    /** The eyes stay on the viewer while the head turns under them, as the wearer's stay on the wall. */
    var watching = false

    private val d = Model.it
    private val p = FloatArray(3 * d.n)
    private val nz = FloatArray(d.n)
    private val z = FloatArray(GW * GH)
    private val r = FloatArray(9)
    private var cx = 0f; private var cy = 0f; private var s = 1f
    /** Below 1 the lines are worked out larger than they are drawn. */
    private var zoom = 1f
    private var above = false
    private var last = FloatArray(0)
    /** ms since the last call: the reader sets it; how much of the way a line goes now, 1 = at once. */
    var frameMs = 16f
    private var ease = 1f
    private var settling = false
    private var frame = 0
    // how much of each line shows: pinned ones at [BINS] places, the band's edges by their own points, the outline by the skin it runs on
    private val pinnedShows = Array(d.lines.size) { FloatArray(BINS) }
    private val bandShows = FloatArray(2 * d.lines[BAND_LOW].size)
    private val skinShows = FloatArray(d.n); private val skinAt = IntArray(d.n) { -9 }
    private val skinNext = FloatArray(d.n); private val skinNextAt = IntArray(d.n) { -9 }
    private val was = FloatArray(CAP); private val target = FloatArray(CAP); private val shows = FloatArray(CAP)
    private val chainWas = FloatArray(CAP); private val chainNow = FloatArray(CAP)

    // the line being worked on: x y depth facing
    private var a = FloatArray(4 * CAP); private var b = FloatArray(4 * CAP); private val g = FloatArray(4 * CAP)
    private var n = 0
    private val vis = BooleanArray(CAP)
    private val wide = FloatArray(CAP)
    private val linkA = IntArray(d.edges) { -1 }; private val linkB = IntArray(d.edges) { -1 }
    private val touched = IntArray(d.edges); private var touchedN = 0
    private val chain = IntArray(CAP)

    /**
     * Works out the picture: [px] a head unit, the middle of the eyes at ([x], [y]). Angles in degrees: + [pitch] chin up,
     * + [roll] right ear down, + [yaw] turned left.
     * False = nothing changed since the last call.
     */
    fun draw(x: Float, y: Float, px: Float, pitch: Double = 0.0, roll: Double = 0.0, yaw: Double = 0.0, fromAbove: Boolean = false): Boolean {
        fun q(v: Number, step: Double) = (v.toDouble() / step).roundToInt().toFloat()
        val now = floatArrayOf(x, y, px, q(pitch, 0.1), q(roll, 0.1), q(yaw, 0.1), q(blink, 0.02), q(brows, 0.02), q(clench, 0.02), q(gaze, 0.02), if (watching) 1f else 0f, if (fromAbove) 1f else 0f)
        if (now.contentEquals(last) && !settling) return false
        // the picture before says nothing about a new place, size or view, or after a break; and a fast turn hides any flicker
        var move = 0f
        if (last.size != now.size || last[2] != px || last[11] != now[11] || frameMs > 400f) move = 1e3f
        else for (k in 3..5) move += abs(now[k] - last[k]) * 0.1f * 0.0175f * 1.3f * px
        ease = max(1 - exp(-frameMs / EASE_MS), step((move - 5f) / 12f))
        settling = false; frame++
        last = now
        zoom = min(1f, px / 140f)
        s = px / zoom; cx = x / zoom; cy = y / zoom; above = fromAbove
        eyesSide = GAZE_RAD * gaze; eyesUp = 0f
        if (watching) {
            eyesSide += Math.toRadians(yaw).toFloat(); eyesUp = -Math.toRadians(pitch).toFloat().coerceIn(-0.6f, 0.6f) * 0.6f
        }
        eyesSide = eyesSide.coerceIn(-GAZE_RAD, GAZE_RAD)
        turn(pitch.coerceIn(-60.0, 60.0), roll.coerceIn(-60.0, 60.0), yaw.coerceIn(-80.0, 80.0))
        pose(); bend(); depth()
        for (q in arrayOf(ink, band, pod, muscle, body)) q.clear()
        eyeOpen.fill(false); podSeen = false
        if (fromAbove) top() else full()
        if (zoom != 1f) {
            for (q in arrayOf(ink, band, pod, muscle, body, opening[0], opening[1], iris[0], iris[1], pupil[0], pupil[1])) q.scale(zoom)
            podX *= zoom; podY *= zoom
        }
        for (e in 0..3) {
            val i = d.lines[ELECTRODES][e]
            electrodes[2 * e] = p[3 * i] * zoom; electrodes[2 * e + 1] = p[3 * i + 1] * zoom
            electrodeSeen[e] = fromAbove || seen(p[3 * i], p[3 * i + 1], p[3 * i + 2], 0.05f)
        }
        for (v in 0 until d.n) if (skinNextAt[v] == frame) { skinShows[v] = skinNext[v]; skinAt[v] = frame }
        electrodeR = max(5f, 0.036f * px)
        return true
    }

    // ---- Pose ------------------------------------------------------------------------------------

    private fun turn(pitch: Double, roll: Double, yaw: Double) {
        // a mirror: each of the wearer's turns is the same turn of the reflection. Rz · Rx · Ry: turn, nod, tilt, as a neck does
        val ax = Math.toRadians(-pitch); val az = Math.toRadians(-roll); val ay = Math.toRadians(-yaw)
        val sx = sin(ax); val cxx = cos(ax); val sy = sin(ay); val cyy = cos(ay); val sz = sin(az); val cz = cos(az)
        val m = doubleArrayOf(cyy, 0.0, sy, sx * sy, cxx, -sx * cyy, -cxx * sy, sx, cxx * cyy)
        for (c in 0..2) {
            r[c] = (cz * m[c] - sz * m[3 + c]).toFloat(); r[3 + c] = (sz * m[c] + cz * m[3 + c]).toFloat(); r[6 + c] = m[6 + c].toFloat()
        }
    }

    private fun pose() {
        System.arraycopy(d.pos, 0, p, 0, p.size)
        morph(0, blink - WIDE * brows * (1 - blink)); morph(1, BROWS_X * brows); morph(2, clench); morph(3, clench)
        val r0 = r[0]; val r1 = r[1]; val r2 = r[2]; val r3 = r[3]; val r4 = r[4]; val r5 = r[5]; val r6 = r[6]; val r7 = r[7]; val r8 = r[8]
        val nn = d.nor; val wt = d.wt
        for (i in 0 until d.n) {
            val k = 3 * i; val w = wt[i]
            var x = p[k]; var y = p[k + 1]; var zz = p[k + 2]
            if (w > 0f) {
                val hx = x; val hy = y - PIVOT_Y; val hz = zz - PIVOT_Z
                x += w * (r0 * hx + r1 * hy + r2 * hz - hx)
                y += w * (r3 * hx + r4 * hy + r5 * hz - hy)
                zz += w * (r6 * hx + r7 * hy + r8 * hz - hz)
            }
            val nx = nn[k]; val ny = nn[k + 1]; val nzz = nn[k + 2]
            if (above) {
                nz[i] = ny + w * (r3 * nx + r4 * ny + r5 * nzz - ny)
                p[k] = cx + x * s; p[k + 1] = cy - (zz - ABOVE_Z) * s; p[k + 2] = y * s
            } else {
                nz[i] = nzz + w * (r6 * nx + r7 * ny + r8 * nzz - nzz)
                p[k] = cx + x * s; p[k + 1] = cy - y * s; p[k + 2] = zz * s
            }
        }
    }

    /** Where the neck gives, the skin's own direction: turned normals alone lose the chin's edge in a nod. */
    private fun bend() {
        for (v in d.bent) nz[v] = 0f
        val t = d.bend; val wt = d.wt
        for (k in t.indices step 3) {
            val i = t[k]; val j = t[k + 1]; val l = t[k + 2]
            val x = p[3 * i]; val y = p[3 * i + 1]
            val q = (p[3 * j] - x) * (p[3 * l + 1] - y) - (p[3 * j + 1] - y) * (p[3 * l] - x)
            if (wt[i] > 0.02f && wt[i] < 0.98f) nz[i] += q
            if (wt[j] > 0.02f && wt[j] < 0.98f) nz[j] += q
            if (wt[l] > 0.02f && wt[l] < 0.98f) nz[l] += q
        }
        val f = (if (above) 1 else -1) / (s * s)
        for (k in d.bent.indices) nz[d.bent[k]] *= f * d.bentScale[k]
    }

    private fun morph(i: Int, v: Float) {
        if (abs(v) < 0.005f) return
        val ids = d.morphIds[i]; val m = d.morphs[i]
        for (j in ids.indices) { val k = 3 * ids[j]; p[k] += v * m[3 * j]; p[k + 1] += v * m[3 * j + 1]; p[k + 2] += v * m[3 * j + 2] }
    }

    // ---- What hides what ---------------------------------------------------------------------------

    private var gx = 0f; private var gy = 0f; private var gs = 1f

    private fun depth() {
        gs = CELLS / s; gx = GW / 2f - cx * gs; gy = GTOP * gs * s - cy * gs
        z.fill(-1e9f)
        var t = d.hide
        var k = 0
        while (k < t.size) {
            val i = t[k]; val j = t[k + 1]; val l = t[k + 2]; k += 3
            if (nz[i] < -0.05f && nz[j] < -0.05f && nz[l] < -0.05f) continue
            raster(i, j, l, 0f)
        }
        t = d.tris; k = 3 * d.meshTris
        // the band a little forward: nothing of the skin shows through
        while (k < t.size) { raster(t[k], t[k + 1], t[k + 2], if (t[k] >= d.band0) 0.035f * s else 0f); k += 3 }
    }

    private fun raster(i: Int, j: Int, l: Int, lift: Float) {
        val ax = p[3 * i] * gs + gx; val ay = p[3 * i + 1] * gs + gy
        val bx = p[3 * j] * gs + gx; val by = p[3 * j + 1] * gs + gy
        val qx = p[3 * l] * gs + gx; val qy = p[3 * l + 1] * gs + gy
        val x0 = max(0, (min(ax, min(bx, qx)) - 0.5f).toInt()); val x1 = min(GW - 1, (max(ax, max(bx, qx)) + 0.5f).toInt())
        val y0 = max(0, (min(ay, min(by, qy)) - 0.5f).toInt()); val y1 = min(GH - 1, (max(ay, max(by, qy)) + 0.5f).toInt())
        if (x0 > x1 || y0 > y1) return
        val det = (bx - ax) * (qy - ay) - (by - ay) * (qx - ax)
        // seen from its edge it hides nothing, and its depth would run away: one hid a whole eye for a frame
        if (abs(det) < 0.02f) return
        val za = p[3 * i + 2]; val zb = p[3 * j + 2] - za; val zc = p[3 * l + 2] - za
        // u, v of b and c at a cell's middle, and their steps
        val ux = (qy - ay) / det; val uy = -(qx - ax) / det; val vx = -(by - ay) / det; val vy = (bx - ax) / det
        val top = max(p[3 * i + 2], max(p[3 * j + 2], p[3 * l + 2])) + lift
        val z = z; val sx = x0 + 0.5f - ax; val wx = -(ux + vx); val dz = ux * zb + vx * zc
        for (y in y0..y1) {
            val py = y + 0.5f - ay
            val u = sx * ux + py * uy + 1e-4f; val v = sx * vx + py * vy + 1e-4f; val w = 1.0003f - u - v
            // the cells of this row inside all three sides
            var from = 0f; var to = (x1 - x0).toFloat()
            if (ux > 0) from = max(from, -u / ux) else if (ux < 0) to = min(to, -u / ux) else if (u < 0) continue
            if (vx > 0) from = max(from, -v / vx) else if (vx < 0) to = min(to, -v / vx) else if (v < 0) continue
            if (wx > 0) from = max(from, -w / wx) else if (wx < 0) to = min(to, -w / wx) else if (w < 0) continue
            if (from > to) continue
            var a0 = from.toInt(); if (a0 < from) a0++ // up: never outside
            var q = za + u * zb + v * zc + lift + a0 * dz
            var o = y * GW + x0 + a0; val end = y * GW + x0 + to.toInt()
            while (o <= end) { val k = if (q < top) q else top; if (k > z[o]) z[o] = k; q += dz; o++ }
        }
    }

    /** In front of the deepest of the cells around it, give or take [bias] head units. */
    private fun seen(x: Float, y: Float, depth: Float, bias: Float): Boolean {
        val i = floor(x * gs + gx).toInt(); val j = floor(y * gs + gy).toInt()
        if (i < 1 || j < 1 || i >= GW - 1 || j >= GH - 1) return false
        var m = Float.MAX_VALUE
        for (v in -1..1) { val o = (j + v) * GW + i; m = min(m, min(z[o - 1], min(z[o], z[o + 1]))) }
        return depth > m - bias * s
    }

    // ---- A line: its points, smoothed, cut where hidden, drawn -----------------------------------------

    private fun swap() { val t = a; a = b; b = t }

    private fun load(ids: IntArray, from: Int = 0, to: Int = ids.size) {
        n = 0
        for (k in from until to) { val i = ids[k]; put(p[3 * i], p[3 * i + 1], p[3 * i + 2], nz[i]) }
    }

    private fun put(x: Float, y: Float, zz: Float, f: Float) { if (n < CAP) { val o = 4 * n++; a[o] = x; a[o + 1] = y; a[o + 2] = zz; a[o + 3] = f } }

    /** A curve through the points, [k] pieces between each two. */
    private fun curve(k: Int, closed: Boolean = false) {
        if (n < 3) return
        val m = if (closed) n else n - 1; var o = 0
        for (i in 0 until m) for (j in 0 until k) {
            if (o >= CAP - 1) break
            val t = j / k.toFloat()
            for (c in 0..3) {
                val p1 = a[4 * i + c]; val i2 = if (closed) (i + 1) % n else i + 1; val p2 = a[4 * i2 + c]
                val p0 = if (i > 0) a[4 * (i - 1) + c] else if (closed) a[4 * (n - 1) + c] else 2 * p1 - p2
                val p3 = if (i + 2 < n) a[4 * (i + 2) + c] else if (closed) a[4 * ((i + 2) % n) + c] else 2 * p2 - p1
                b[4 * o + c] = 0.5f * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (3 * p1 - p0 - 3 * p2 + p3) * t * t * t)
            }
            o++
        }
        System.arraycopy(a, if (closed) 0 else 4 * (n - 1), b, 4 * o, 4)
        n = o + 1; swap()
    }

    /** Even steps of [STEP] px. */
    private fun even() {
        if (n < 2) return
        var len = 0f
        for (i in 1 until n) len += hypot(a[4 * i] - a[4 * i - 4], a[4 * i + 1] - a[4 * i - 3])
        if (len < 1e-3f) { n = 1; return }
        val m = min(CAP - 1, max(1, (len / STEP).roundToInt())); val step = len / m
        var i = 1; var at = 0f; var seg = hypot(a[4] - a[0], a[5] - a[1])
        for (k in 0..m) {
            val want = k * step
            while (i < n - 1 && at + seg < want) { at += seg; i++; seg = hypot(a[4 * i] - a[4 * i - 4], a[4 * i + 1] - a[4 * i - 3]) }
            val t = if (seg > 0f) ((want - at) / seg).coerceIn(0f, 1f) else 0f
            for (c in 0..3) b[4 * k + c] = a[4 * i - 4 + c] + (a[4 * i + c] - a[4 * i - 4 + c]) * t
        }
        n = m + 1; swap()
    }

    /** [a] smoothed along itself into [out]; [sig] in points. Open ends stay. */
    private fun smooth(sig: Float, closed: Boolean, out: FloatArray) {
        val rr = (3 * sig).toInt() + 1
        if (sig < 0.3f || n <= rr + 1) { System.arraycopy(a, 0, out, 0, 4 * n); return }
        val k = kernel(sig, rr); val m = if (closed) n - 1 else n
        for (i in 0 until n) {
            var x = 0f; var y = 0f; var zz = 0f; var f = 0f
            for (j in -rr..rr) {
                val w = k[j + rr]; var q = i + j
                if (closed) { q %= m; if (q < 0) q += m }
                if (q < 0) { val o = -4 * q; x += w * (2 * a[0] - a[o]); y += w * (2 * a[1] - a[o + 1]); zz += w * (2 * a[2] - a[o + 2]); f += w * (2 * a[3] - a[o + 3]) }
                else if (q >= n) { val o = 4 * (2 * n - 2 - q); val e = 4 * n - 4; x += w * (2 * a[e] - a[o]); y += w * (2 * a[e + 1] - a[o + 1]); zz += w * (2 * a[e + 2] - a[o + 2]); f += w * (2 * a[e + 3] - a[o + 3]) }
                else { val o = 4 * q; x += w * a[o]; y += w * a[o + 1]; zz += w * a[o + 2]; f += w * a[o + 3] }
            }
            out[4 * i] = x; out[4 * i + 1] = y; out[4 * i + 2] = zz; out[4 * i + 3] = f
        }
    }

    private val kernels = HashMap<Float, FloatArray>()
    private fun kernel(sig: Float, rr: Int) = kernels[sig] ?: run {
        if (kernels.size > 16) kernels.clear()
        val k = FloatArray(2 * rr + 1) { exp(-0.5f * ((it - rr) / sig).pow(2)) }; val sum = k.sum()
        for (i in k.indices) k[i] /= sum
        k.also { kernels[sig] = it }
    }

    private fun soft(sig: Float, closed: Boolean = false) { smooth(sig, closed, b); swap() }

    /** Marks what shows: not hidden and turned to the viewer by more than [facing]; what showed before ([was]) stays a little longer. */
    private fun look(bias: Float, facing: Float = -2f) {
        for (i in 0 until n) { val o = 4 * i; val k = if (was[i] > 0.5f) 1f else 0f; vis[i] = a[o + 3] > facing - 0.04f * k && seen(a[o], a[o + 1], a[o + 2], bias + 0.014f * k) }
    }

    private fun wasIn(state: FloatArray) { for (i in 0 until n) was[i] = at(state, i / max(1f, n - 1f) * (state.size - 1)) }
    private fun at(state: FloatArray, x: Float): Float { val i = min(x.toInt(), state.size - 2); return state[i] + (state[i + 1] - state[i]) * (x - i) }

    /** [vis] without gaps of a few px and pieces under [least] px (half that for one that showed before), its ends softened: [target]. */
    private fun aim(least: Float) {
        var i = 0
        while (i < n) {
            if (vis[i]) { i++; continue }
            var j = i; while (j < n && !vis[j]) j++
            if (i > 0 && j < n && (j - i) * STEP < 8f) for (k in i until j) vis[k] = true
            i = j
        }
        i = 0
        while (i < n) {
            if (!vis[i]) { i++; continue }
            var j = i; var before = 0f; while (j < n && vis[j]) before += was[j++]
            val len = (j - i - 1) * STEP
            if (len < least && !(before > 0.5f * (j - i) && len >= 0.5f * least)) for (k in i until j) vis[k] = false
            i = j
        }
        for (k in 0 until n) {
            var c = 0; var m = 0
            for (q in max(0, k - SOFT)..min(n - 1, k + SOFT)) { m++; if (vis[q]) c++ }
            target[k] = if (vis[k]) c / m.toFloat() else 0f
        }
    }

    private fun eased(from: Float, to: Float): Float { val v = from + (to - from) * ease; if (abs(v - to) > 0.03f) settling = true; return v }

    /** A line with a place of its own on the head: [state] is eased to what shows now, then drawn. */
    private fun pen(to: Shape, state: FloatArray, w: Float, least: Float, from: Float, until: Float, lo: Float) {
        if (n < 2) return
        aim(least)
        for (k in state.indices) state[k] = eased(state[k], target[(k * (n - 1f) / (state.size - 1)).roundToInt()])
        for (i in 0 until n) shows[i] = at(state, i / (n - 1f) * (state.size - 1))
        stroke(to, w, from, until, lo)
    }

    /** Draws what [shows]: [w] wide, thinner to [lo] of it over the shares [from], [until] at the line's ends. */
    private fun stroke(to: Shape, w: Float, from: Float, until: Float, lo: Float) {
        var i = 0
        while (i < n) {
            if (shows[i] < FAINT) { i++; continue }
            var j = i; while (j < n && shows[j] >= FAINT) j++
            if (j - i > 1) {
                for (k in i until j) {
                    val t = k / (n - 1f)
                    val u = min(if (from > 0) step(t / from) else 1f, if (until > 0) step((1 - t) / until) else 1f)
                    wide[k] = max(w * (lo + (1 - lo) * u), min(w, THIN)) * step(shows[k])
                }
                ribbon(to, i, j)
            }
            i = j
        }
    }

    private fun step(t: Float): Float { val u = t.coerceIn(0f, 1f); return u * u * (3 - 2 * u) }

    private fun ribbon(to: Shape, i: Int, j: Int) {
        for (back in 0..1) for (m in 0 until j - i) {
            val k = if (back == 0) i + m else j - 1 - m
            val e = 4 * max(i, k - 1); val f = 4 * min(j - 1, k + 1)
            var dx = a[f] - a[e]; var dy = a[f + 1] - a[e + 1]
            if (back == 1) { dx = -dx; dy = -dy }
            val l = sqrt(dx * dx + dy * dy) + 1e-6f; val h = wide[k] / 2 / l
            val x = a[4 * k]; val y = a[4 * k + 1]
            to.add(x - dy * h, y + dx * h)
            // a round end
            if (k == (if (back == 0) j - 1 else i)) for (q in 1..3) {
                val c = cos(PI * q / 4).toFloat(); val o = sin(PI * q / 4).toFloat()
                to.add(x + (-dy * c + dx * o) * h, y + (dx * c + dy * o) * h)
            }
        }
        to.close()
    }

    private fun pinned(l: Int, w: Float, bias: Float, from: Float, until: Float, lo: Float, least: Float = 8f, sig: Float = 0f, facing: Float = -2f, to: Shape = ink) {
        load(d.lines[l]); curve(5); even(); if (sig > 0) soft(sig * 2 / STEP); wasIn(pinnedShows[l]); look(bias, facing); pen(to, pinnedShows[l], w, least, from, until, lo)
    }

    /** Where the surface turns away from the viewer: the outline and the folds in front of it, joined edge by edge. */
    private fun outline(w: Float, sig: Float, least: Float, side: Float, low: Float) {
        val quiet = if (r[8] > 0.75f) 3 else 1
        val t = d.tris; val te = d.triEdges; val fl = d.flags
        touchedN = 0
        for (k in 0 until 3 * d.meshTris step 3) {
            val i = t[k]; val j = t[k + 1]; val l = t[k + 2]
            val pi = nz[i] > 0; val pj = nz[j] > 0; val pl = nz[l] > 0
            if (pi == pj && pj == pl) continue
            if ((fl[i].toInt() or fl[j].toInt() or fl[l].toInt()) and quiet != 0) continue
            val e1: Int; val e2: Int
            if (pi == pj) { e1 = te[k + 1]; e2 = te[k + 2] } else if (pj == pl) { e1 = te[k]; e2 = te[k + 2] } else { e1 = te[k]; e2 = te[k + 1] }
            link(e1, e2); link(e2, e1)
        }
        // open chains from an end first, then the rings
        for (pass in 0..1) for (q in 0 until touchedN) {
            val e = touched[q]
            if (linkA[e] < 0 || (pass == 0 && linkB[e] >= 0)) continue
            var m = 0; var c = e; var before = -1; var ring = false
            while (true) {
                if (m < CAP) chain[m++] = c
                val x = linkA[c]; val y = linkB[c]
                linkA[c] = -1; linkB[c] = -1
                val nx = if (x >= 0 && x != before) x else y
                before = c
                if (nx < 0) break
                if (linkA[nx] < 0) { ring = nx == e; break }
                c = nx
            }
            if (m > 2) fold(m, ring, w, sig, least, side, low)
        }
        for (q in 0 until touchedN) { linkA[touched[q]] = -1; linkB[touched[q]] = -1 }
    }

    private fun link(e: Int, to: Int) {
        if (linkA[e] < 0) { linkA[e] = to; touched[touchedN++] = e } else if (linkB[e] < 0) linkB[e] = to
    }

    private fun fold(m: Int, ring: Boolean, w: Float, sig: Float, least: Float, side: Float, low: Float) {
        n = 0
        for (q in 0 until m) edgePoint(chain[q], q)
        val points = if (ring) { edgePoint(chain[0], m); m + 1 } else m
        even()
        if ((n - 1) * STEP < 0.5f * least) return
        // how much showed here a moment ago: by the skin under each point, or by its neighbours along the line
        for (q in 0 until points) {
            val e = chain[q % m]; val i = d.edgeA[e]; val j = d.edgeB[e]
            chainWas[q] = max(if (skinAt[i] == frame - 1) skinShows[i] else -1f, if (skinAt[j] == frame - 1) skinShows[j] else -1f)
        }
        var near = -1f; var far = 99
        for (q in 0 until points) if (chainWas[q] >= 0) { near = chainWas[q]; far = 0 } else if (++far <= 3 && near >= 0) chainWas[q] = -2 - near
        near = -1f; far = 99
        for (q in points - 1 downTo 0) if (chainWas[q] >= 0) { near = chainWas[q]; far = 0 } else { if (++far <= 3 && near >= 0) chainWas[q] = max(near, -2 - chainWas[q]) else chainWas[q] = max(0f, -2 - chainWas[q]) }
        // long calm curves get calmer, corners stay
        smooth(sig * 2 / STEP, ring, g); smooth(0.05f * s / STEP, ring, b)
        for (i in 0 until n) {
            val o = 4 * i; val k = exp(-(hypot(g[o] - b[o], g[o + 1] - b[o + 1]) / 2.4f).pow(2))
            for (c in 0..2) b[o + c] = g[o + c] * (1 - k) + b[o + c] * k
            b[o + 3] = a[o + 3]
            was[i] = chainWas[a[o + 3].roundToInt()]
        }
        swap()
        if (ring) { // starts where it is hidden
            var k = 0; while (k < n && (was[k] > FAINT || seen(a[4 * k], a[4 * k + 1], a[4 * k + 2], 0.034f))) k++
            if (k in 1 until n) {
                for (i in 0 until n) { val o = (i + k) % (n - 1); System.arraycopy(a, 4 * o, b, 4 * i, 4); target[i] = was[o] }
                System.arraycopy(target, 0, was, 0, n); swap()
            }
        }
        look(0.02f)
        if (!above) for (i in 0 until n) if (vis[i]) {
            val x = abs(a[4 * i] - cx); val y = a[4 * i + 1] - cy
            vis[i] = (x < side * s || y < 1.1f * s) && y < low * s
        }
        aim(least)
        for (q in 0 until points) chainNow[q] = -1f
        for (i in 0 until n) { shows[i] = eased(was[i], target[i]); val q = a[4 * i + 3].roundToInt(); chainNow[q] = max(chainNow[q], shows[i]) }
        for (q in 0 until points) {
            val e = chain[q % m]; val v = if (chainNow[q] >= 0) chainNow[q] else { var k = q; while (k > 0 && chainNow[k] < 0) k--; max(0f, chainNow[k]) }
            for (t in 0..1) { val i = if (t == 0) d.edgeA[e] else d.edgeB[e]; if (skinNextAt[i] != frame || skinNext[i] < v) { skinNext[i] = v; skinNextAt[i] = frame } }
        }
        stroke(ink, w, 0f, 0f, 1f)
    }

    private fun edgePoint(e: Int, q: Int) {
        val i = d.edgeA[e]; val j = d.edgeB[e]
        val t = nz[i] / (nz[i] - nz[j])
        put(p[3 * i] + (p[3 * j] - p[3 * i]) * t, p[3 * i + 1] + (p[3 * j + 1] - p[3 * i + 1]) * t, p[3 * i + 2] + (p[3 * j + 2] - p[3 * i + 2]) * t, q.toFloat())
    }

    // ---- The pictures ----------------------------------------------------------------------------------

    private fun full() {
        outline(4.5f, 2.2f, 10f, 0.93f, 1.70f)
        pinned(JAW, 3.6f, 0.012f, 0.4f, 0.4f, 0.55f, 0.25f * s, 4f, 0.12f)
        for (e in 0..1) {
            pinned(NECK + e, 3.4f, 0.015f, 0.5f, 0.3f, 0.6f, 0.15f * s, facing = 0.1f)
            for (l in intArrayOf(HELIX, ANTI, TRAGUS)) pinned(l + e, 3.4f, 0.012f, 0.3f, 0.3f, 0.6f, 0.12f * s, 1.5f, 0.05f)
            pinned(NOSTRIL + e, 5.4f, 0.03f, 0.45f, 0.45f, 0.4f, 0.05f * s, 1.5f, -0.25f)
            pinned(WING + e, 3.6f, 0.014f, 0.4f, 0.3f, 0.5f, 0.08f * s, 1.5f)
            brow(e)
            eye(e)
            pinned(UPPER + e, 4.8f, 0.03f, 0.3f, 0.2f, 0.6f)
            if (blink < 0.75f) pinned(LOWER + e, 3.2f, 0.03f, 0.5f, 0.15f, 0.6f)
            pinned(FOLD + e, 3.2f, 0.012f, 0.4f, 0.4f, 0.55f, 0.08f * s, facing = 0.12f)
        }
        mouth()
        pinned(LIP, 3.4f, 0.015f, 0.35f, 0.35f, 0.6f, sig = 1f)
        bandEdges()
        var px = 0f; var py = 0f; var pz = 0f; val pl = d.lines[POD]
        for (i in pl) { px += p[3 * i]; py += p[3 * i + 1]; pz += p[3 * i + 2] }
        podX = px / pl.size; podY = py / pl.size; podSeen = r[8] > 0.35f && seen(podX, podY, pz / pl.size, 0.12f)
        load(d.lines[POD]); curve(3, true); even(); wasIn(pinnedShows[POD]); look(0.08f, 0.2f); pen(pod, pinnedShows[POD], 3.2f, 8f, 0f, 0f, 1f)
        if (clench > 0.05f) for (m in 0..3) pinned(MASS + m, 5.5f, 0.02f, 0.3f, 0.3f, 0.5f, 10f, to = muscle)
    }

    /** The mouth at rest, its corners a touch up (a flat line looks sad from the sofa); a clench presses it flat. */
    private fun mouth() {
        val l = d.lines[MOUTH]; load(l); val m = n
        val up = SMILE * (1 - clench) * s
        for (k in 0 until m) { val u = 2f * k / (m - 1) - 1; val v = up * u * u; a[4 * k] -= r[1] * -v; a[4 * k + 1] -= r[4] * v }
        curve(5); even(); soft(3f / STEP); wasIn(pinnedShows[MOUTH]); look(0.045f); pen(ink, pinnedShows[MOUTH], 5.2f, 8f, 0.35f, 0.35f, 0.55f)
    }

    /** From above, nose up: the band is the head's rim, with the nose and the ears outside it. */
    private fun top() {
        outline(4.5f, 2.2f, 10f, 9f, 9f)
        ring(BAND_MID, 9f); for (i in 0 until n) body.add(a[4 * i], a[4 * i + 1]); body.close()
        shows.fill(1f, 0, n); stroke(band, 7f, 0f, 0f, 1f)
    }

    private fun ring(l: Int, bias: Float) { load(d.lines[l]); curve(2, true); even(); wasIn(pinnedShows[l]); if (bias < 1) look(bias) }

    private fun brow(e: Int) {
        val lo = d.lines[BROW + 3 * e]; val up = d.lines[BROW + 3 * e + 1]; val mid = d.lines[BROW + 3 * e + 2]
        val st = pinnedShows[BROW + 3 * e]
        for (k in mid.indices) {
            val i = mid[k]; val h = if (st[k] > 0.5f) 0.014f else 0f
            st[k] = eased(st[k], if (nz[i] > 0.05f - h && seen(p[3 * i], p[3 * i + 1], p[3 * i + 2], 0.03f + h)) 1f else 0f)
        }
        // each edge drawn towards the middle where the brow turns away
        fun side(ids: IntArray, dy: Float, back: Boolean) {
            n = 0
            for (k in ids.indices) { val i = 3 * ids[k]; val m = 3 * mid[k]; val v = step(st[k]); put(p[m] + (p[i] - p[m]) * v, p[m + 1] + (p[i + 1] + dy - p[m + 1]) * v, 0f, 0f) }
            curve(4)
            for (q in 0 until n) { val i = if (back) n - 1 - q else q; ink.add(a[4 * i], a[4 * i + 1]) }
        }
        side(up, -0.7f, false); side(lo, 0.7f, true)
        ink.close()
        if (brows > 0.05f) muscle.copyLast(ink)
    }

    private val tmp = FloatArray(3)

    /** The point ([x], [y], [zz]) from the middle of eye [e], on the picture. */
    private fun eyeAt(e: Int, x: Float, y: Float, zz: Float): FloatArray {
        val hx = d.eyes[3 * e] + x; val hy = d.eyes[3 * e + 1] + y - PIVOT_Y; val hz = d.eyes[3 * e + 2] + zz - PIVOT_Z
        tmp[0] = cx + (r[0] * hx + r[1] * hy + r[2] * hz) * s
        tmp[1] = cy - (r[3] * hx + r[4] * hy + r[5] * hz + PIVOT_Y) * s
        tmp[2] = (r[6] * hx + r[7] * hy + r[8] * hz + PIVOT_Z) * s
        return tmp
    }

    private val eyeWas = BooleanArray(2)
    private var eyesSide = 0f; private var eyesUp = 0f

    private fun eye(e: Int) {
        val before = eyeWas[e]; eyeWas[e] = false
        if (blink > 0.8f) return
        val cg = cos(eyesSide); val sg = sin(eyesSide); val cu = cos(eyesUp); val su = sin(eyesUp)
        var count = 0
        fun disc(to: Shape, rad: Float, ox: Float, oy: Float, look: Boolean) {
            for (k in 0 until DISC) {
                val x = rad * COS[k] + ox; val y = rad * SIN[k] + oy; val zz = sqrt(max(0f, d.eyeR * d.eyeR - x * x - y * y))
                val yy = y * cu + zz * su; val zu = zz * cu - y * su
                val t = eyeAt(e, x * cg + zu * sg, yy, zu * cg - x * sg)
                if (look && seen(t[0], t[1], t[2], 0.05f)) count++
                to.add(t[0], t[1])
            }
            to.close()
        }
        for (q in arrayOf(opening[e], iris[e], pupil[e])) q.clear()
        disc(iris[e], 0.078f, 0f, 0f, true)
        if (count < (if (before) DISC / 5 else DISC / 3)) return
        eyeWas[e] = true
        disc(pupil[e], 0.036f, 0f, 0f, false); disc(pupil[e], 0.017f, -0.030f, 0.034f, false)
        for (i in d.lines[RIM + e]) opening[e].add(p[3 * i], p[3 * i + 1])
        opening[e].close()
        eyeOpen[e] = true
    }

    /** The two edges of the band where it faces the viewer, joined where it turns out of sight. */
    private fun bandEdges() {
        val lo = d.lines[BAND_LOW]; val hi = d.lines[BAND_HIGH]; val m = lo.size
        fun faces(k: Int): Boolean {
            val i = 3 * lo[(k + 1) % m]; val j = 3 * lo[(k + m - 1) % m]; val u = 3 * hi[k % m]; val v = 3 * lo[k % m]
            return (p[i] - p[j]) * (p[u + 1] - p[v + 1]) - (p[i + 1] - p[j + 1]) * (p[u] - p[v]) < 0
        }
        // the longest stretch that faces the viewer, a place or two of doubt in it closed: where the band is seen edge-on
        // the sign wavers, and half of it went missing for a frame
        var from = -1; var len = 0; var k = 0
        while (k < m && faces(k)) k++
        val first = k; if (first == m) return
        while (k < first + m) {
            if (!faces(k)) { k++; continue }
            val a0 = k; var end = k; while (k < first + m && k - end <= 3) { if (faces(k)) end = k; k++ }
            if (end - a0 + 1 > len) { len = end - a0 + 1; from = a0 % m }
        }
        if (len < 3) return
        n = 0
        fun own(q: Int) = if (q % (2 * len) < len) (from + q % (2 * len)) % m else m + (from + 2 * len - 1 - q) % m
        for (q in 0..2 * len) { val o = own(q); val i = if (o < m) lo[o] else hi[o - m]; put(p[3 * i], p[3 * i + 1], p[3 * i + 2], q.toFloat()) }
        even(); smooth(5f / STEP, true, b)
        for (i in 0 until n) { b[4 * i + 3] = a[4 * i + 3]; was[i] = bandShows[own(a[4 * i + 3].roundToInt())] }
        swap(); look(0.035f); aim(8f)
        for (q in 0 until 2 * len) bandShows[own(q)] = -1 - bandShows[own(q)]
        for (i in 0 until n) { val o = own(a[4 * i + 3].roundToInt()); val v = eased(was[i], target[i]); shows[i] = v; bandShows[o] = max(bandShows[o], v) }
        for (o in bandShows.indices) if (bandShows[o] < 0) bandShows[o] = -1 - bandShows[o]
        stroke(band, 4.2f, 0f, 0f, 1f)
    }

    // ---- The model ---------------------------------------------------------------------------------------

    /** `muse/head.bin`, read once; its layout is in `tools/muse/head/export.py`. */
    private class Model(b: ByteBuffer) {
        val n: Int; val meshTris: Int; val band0: Int
        val eyes = FloatArray(6); val eyeR: Float
        val pos: FloatArray; val nor: FloatArray; val wt: FloatArray; val flags: ByteArray
        /** The mesh, four times coarser: what hides ([tris] would take 5 ms where this takes one). */
        val hide: IntArray
        /** The triangles and vertices where the neck gives: their normals are worked out in each pose. */
        val bend: IntArray; val bent: IntArray; val bentScale: FloatArray
        val tris: IntArray; val morphIds: Array<IntArray>; val morphs: Array<FloatArray>; val lines: Array<IntArray>
        /** Per mesh triangle its edges 0-1, 1-2, 2-0; per edge its two ends. */
        val triEdges: IntArray; val edgeA: IntArray; val edgeB: IntArray; val edges: Int

        init {
            fun u16() = b.short.toInt() and 0xFFFF
            require(b.int == 0x3144484D) { "not a head" }
            n = b.int; val quads = b.int; val more = b.int; val coarse = b.int; band0 = b.int; val nl = b.int
            for (i in 0..5) eyes[i] = b.float
            eyeR = b.float
            pos = FloatArray(3 * n) { b.short / 10000f }
            nor = FloatArray(3 * n) { b.short / 32000f }
            wt = FloatArray(n) { (b.get().toInt() and 0xFF) / 255f }
            flags = ByteArray(n) { b.get() }
            meshTris = 2 * quads
            tris = IntArray(3 * (meshTris + more))
            for (q in 0 until quads) {
                val i = u16(); val j = u16(); val k = u16(); val l = u16(); val o = 6 * q
                tris[o] = i; tris[o + 1] = j; tris[o + 2] = k; tris[o + 3] = i; tris[o + 4] = k; tris[o + 5] = l
            }
            for (i in 3 * meshTris until tris.size) tris[i] = u16()
            hide = IntArray(6 * coarse)
            for (q in 0 until coarse) {
                val i = u16(); val j = u16(); val k = u16(); val l = u16(); val o = 6 * q
                hide[o] = i; hide[o + 1] = j; hide[o + 2] = k; hide[o + 3] = i; hide[o + 4] = k; hide[o + 5] = l
            }
            val m = List(4) { val c = b.int; IntArray(c) { u16() } to FloatArray(3 * c) { b.short / 10000f } }
            morphIds = Array(4) { m[it].first }; morphs = Array(4) { m[it].second }
            lines = Array(nl) { IntArray(u16()) { u16() } }
            // edges: every side of every triangle, sorted by its ends (15 bits each)
            val sides = LongArray(3 * meshTris) { k ->
                val v = tris[k]; val w = tris[if (k % 3 == 2) k - 2 else k + 1]
                ((min(v, w).toLong() shl 15) or max(v, w).toLong() shl 32) or k.toLong()
            }
            sides.sort()
            triEdges = IntArray(sides.size); val ea = IntArray(sides.size); val eb = IntArray(sides.size); var c = -1; var was = -1L
            for (v in sides) {
                val ends = v ushr 32
                if (ends != was) { was = ends; c++; ea[c] = (ends ushr 15).toInt(); eb[c] = (ends and 0x7FFF).toInt() }
                triEdges[(v and 0xFFFFFFFFL).toInt()] = c
            }
            val soft = BooleanArray(n); for (i in 0 until 3 * meshTris) { val v = tris[i]; if (wt[v] > 0.02f && wt[v] < 0.98f) soft[v] = true }
            bend = (0 until meshTris).filter { soft[tris[3 * it]] || soft[tris[3 * it + 1]] || soft[tris[3 * it + 2]] }.flatMap { listOf(tris[3 * it], tris[3 * it + 1], tris[3 * it + 2]) }.toIntArray()
            bent = (0 until n).filter { soft[it] }.toIntArray()
            val sum = FloatArray(3 * n)
            for (k in bend.indices step 3) {
                val i = 3 * bend[k]; val j = 3 * bend[k + 1]; val l = 3 * bend[k + 2]
                val ax = pos[j] - pos[i]; val ay = pos[j + 1] - pos[i + 1]; val az = pos[j + 2] - pos[i + 2]
                val bx = pos[l] - pos[i]; val by = pos[l + 1] - pos[i + 1]; val bz = pos[l + 2] - pos[i + 2]
                for (v in intArrayOf(i, j, l)) { sum[v] += ay * bz - az * by; sum[v + 1] += az * bx - ax * bz; sum[v + 2] += ax * by - ay * bx }
            }
            bentScale = FloatArray(bent.size) { val v = 3 * bent[it]; 1 / (sqrt(sum[v] * sum[v] + sum[v + 1] * sum[v + 1] + sum[v + 2] * sum[v + 2]) + 1e-9f) }
            edges = c + 1; edgeA = ea.copyOf(edges); edgeB = eb.copyOf(edges)
        }

        companion object {
            val it by lazy { Model(ByteBuffer.wrap(MuseHead::class.java.getResourceAsStream("/muse/head.bin")!!.use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)) }
        }
    }

    companion object {
        /** Reads the model ahead of the first [draw] (some tens of ms on a wall): call it off the UI thread. */
        fun warm() { Model.it }

        /** Nods and tilts turn about the top of the neck. */
        private const val PIVOT_Y = -0.62f
        private const val PIVOT_Z = 0.30f
        /** From above, the z of the picture's middle. */
        private const val ABOVE_Z = 0.45f
        private const val GAZE_RAD = 0.70f
        /** Raised brows go higher than the model's own: seen from the sofa. */
        private const val BROWS_X = 1.7f
        /** and open the eyes wider, a share of a whole blink. */
        private const val WIDE = 0.45f
        private const val SMILE = 0.035f
        /** Cells of the depth buffer a head unit, and its size: a head turned any way fits. */
        private const val CELLS = 72f
        private const val GW = 250
        private const val GTOP = 1.5f
        private const val GH = 236
        private const val CAP = 3000
        private const val STEP = 2.5f
        /** No stroke gets thinner than this, px. */
        private const val THIN = 2.4f
        private const val DISC = 28
        private const val EASE_MS = 110f
        private const val BINS = 48
        /** Points over which a line thins at a hidden end; below [FAINT] it is not drawn. */
        private const val SOFT = 3
        private const val FAINT = 0.12f
        private val COS = FloatArray(DISC) { cos(2 * PI * it / DISC).toFloat() }
        private val SIN = FloatArray(DISC) { sin(2 * PI * it / DISC).toFloat() }

        // the lines of the file: two each (the viewer's left, right) unless said
        private const val RIM = 0; private const val UPPER = 2; private const val LOWER = 4; private const val FOLD = 6
        private const val NOSTRIL = 8; private const val WING = 10; private const val HELIX = 12; private const val ANTI = 14; private const val TRAGUS = 16
        private const val MOUTH = 18 // one
        private const val LIP = 19 // one
        private const val BROW = 20 // lower edge, upper edge, middle; twice
        private const val JAW = 26 // one
        private const val NECK = 27
        private const val MASS = 29 // four
        private const val BAND_LOW = 33; private const val BAND_HIGH = 34; private const val BAND_MID = 35
        private const val POD = 36; private const val ELECTRODES = 37
    }
}
