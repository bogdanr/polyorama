package io.github.bogdanr.polyorama.probe

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Kinect lab E1 (presence and people) and E3 step 1 (posture heuristics), plan
 * `2026-10-13-polyorama-kinect-lab-v1` 5.1 / 5.4.
 *
 * Works on a 160x120 grid sampled from the 640x480 depth (mm):
 * 1. Background = per-cell median of ~25 frames of the empty room ("learn empty room").
 * 2. Foreground = valid depth more than 12 cm in front of the background (or where the background
 *    had no data at all), minus isolated cells.
 * 3. Connected components with a depth-continuity rule (neighbours within 20 cm), filtered by real
 *    area (a person is >= ~0.06 m^2 seen from any side).
 * 4. Cells -> metres in a gravity-aligned frame: x right, y up (0 = camera height), z forward on the
 *    floor, using the accelerometer pitch. Tracks by nearest neighbour (<= 0.7 m).
 *
 * Posture: with a mount height, from the head height above the floor; without it, from the
 * blob's vertical/horizontal extent. It is a heuristic: the label says how it was decided.
 */
object KinectPeople {
    const val W = 160
    const val H = 120
    private const val STEP = 4
    /** Depth camera focal length in px at 640x480 is ~580; at 160x120 it is a quarter. */
    private const val F = 580.0 / STEP
    private const val CX = W / 2.0
    private const val CY = H / 2.0
    private const val LEARN_FRAMES = 25
    private const val FG_MM = 120
    private const val JOIN_MM = 200
    private const val MIN_AREA_M2 = 0.06
    private const val TRACK_M = 0.7

    data class Person(
        val id: Int,
        val x: Double, val z: Double, // floor position, metres (camera at x=0,z=0)
        val top: Double, val bottom: Double, // y of highest/lowest cell, metres relative to the camera
        val width: Double, val area: Double, val dist: Double,
        val cells: Int, val u0: Int, val v0: Int, val u1: Int, val v1: Int,
        val posture: String, val postureBy: String,
    )

    private var bgFile: File? = null
    @Volatile private var bg: ShortArray? = null
    private var learn: Array<ShortArray>? = null
    private var learnN = 0
    @Volatile var learning = false
        private set
    /** Mount height above the floor (m), 0 = unknown. Set by the agent from the placement. */
    @Volatile var mountH = 0.0

    @Volatile private var people: List<Person> = emptyList()
    @Volatile private var updatedAt = 0L
    @Volatile private var stepMs = 0.0
    private var nextId = 1
    private val full = ShortArray(640 * 480)
    private val grid = ShortArray(W * H)
    private val fg = BooleanArray(W * H)
    private val label = IntArray(W * H)
    private val queue = IntArray(W * H)
    private var lastCount = -1L

    fun load(f: File) {
        bgFile = f
        runCatching {
            if (f.length() == (W * H * 2).toLong()) {
                val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                bg = ShortArray(W * H).also { b.get(it) }
            }
        }
    }

    /** Starts learning the empty room from the next ~25 frames (5 s at the 5 Hz lab rate). */
    fun learnEmpty(): String {
        learn = Array(LEARN_FRAMES) { ShortArray(W * H) }
        learnN = 0
        learning = true
        return "learning the empty room: keep the view clear for ~5 s\n"
    }

    fun forgetBackground(): String {
        bg = null
        bgFile?.delete()
        return "background forgotten\n"
    }

    fun idle() {
        if (people.isNotEmpty()) people = emptyList()
    }

    /** Samples the latest depth into [grid]; false when no new frame. */
    private fun sample(): Boolean {
        val n = Kinect.depthInto(full)
        if (n <= 0 || n == lastCount) return false
        lastCount = n
        for (v in 0 until H) {
            val row = (v * STEP + STEP / 2) * 640
            for (u in 0 until W) grid[v * W + u] = full[row + u * STEP + STEP / 2]
        }
        return true
    }

    /** One lab step (~5 Hz): learning, or detection + tracking. */
    @Synchronized
    fun step(pitchDeg: Double) {
        val t0 = SystemClock.elapsedRealtime()
        if (!sample()) return
        val lf = learn
        if (learning && lf != null) {
            grid.copyInto(lf[learnN++])
            if (learnN >= LEARN_FRAMES) finishLearning(lf)
            return
        }
        val b = bg
        if (b == null) {
            // No model yet: learn one now (assumes the room is empty when the lab is switched on).
            learnEmpty()
            return
        }
        detect(b, Math.toRadians(pitchDeg))
        updatedAt = SystemClock.elapsedRealtime()
        stepMs = stepMs * 0.9 + (updatedAt - t0) * 0.1
    }

    private fun finishLearning(lf: Array<ShortArray>) {
        val out = ShortArray(W * H)
        val col = IntArray(LEARN_FRAMES)
        for (i in 0 until W * H) {
            var n = 0
            for (f in lf) {
                val d = f[i].toInt() and 0xffff
                if (d != 0) col[n++] = d
            }
            // A cell needs data in most frames to count as background; else "no data" (0).
            out[i] = if (n < LEARN_FRAMES / 2) 0 else { col.sort(0, n); col[n / 2].toShort() }
        }
        bg = out
        learn = null
        learning = false
        runCatching {
            val bb = ByteBuffer.allocate(W * H * 2).order(ByteOrder.LITTLE_ENDIAN)
            bb.asShortBuffer().put(out)
            bgFile?.writeBytes(bb.array())
        }
        Probes.log("kinect-lab: empty room learned")
    }

    private fun detect(b: ShortArray, pitch: Double) {
        for (i in 0 until W * H) {
            val d = grid[i].toInt() and 0xffff
            val bd = b[i].toInt() and 0xffff
            fg[i] = d in 400..6000 && (bd == 0 || d < bd - FG_MM)
        }
        // Drop isolated cells (fewer than 2 foreground 4-neighbours): depth speckle at edges.
        for (v in 1 until H - 1) for (u in 1 until W - 1) {
            val i = v * W + u
            if (!fg[i]) continue
            var n = 0
            if (fg[i - 1]) n++
            if (fg[i + 1]) n++
            if (fg[i - W]) n++
            if (fg[i + W]) n++
            if (n < 2) label[i] = -1 else label[i] = 0
        }
        for (i in 0 until W * H) if (label[i] == -1) { fg[i] = false; label[i] = 0 } else label[i] = 0
        val cp = cos(pitch)
        val sp = sin(pitch)
        val found = mutableListOf<Person>()
        var next = 1
        for (start in 0 until W * H) {
            if (!fg[start] || label[start] != 0) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            label[start] = next
            var sx = 0.0; var sz = 0.0; var sd = 0.0
            var top = -1e9; var bottom = 1e9; var minX = 1e9; var maxX = -1e9
            var u0 = W; var v0 = H; var u1 = 0; var v1 = 0
            var area = 0.0
            while (head < tail) {
                val i = queue[head++]
                val u = i % W
                val v = i / W
                val d = (grid[i].toInt() and 0xffff) / 1000.0
                // camera frame: X right, Yup, Z forward; then rotate by the pitch (camera looks up by +pitch).
                val xc = (u - CX) * d / F
                val yc = -(v - CY) * d / F
                val wy = yc * cp + d * sp
                val wz = -yc * sp + d * cp
                sx += xc; sz += wz; sd += d
                if (wy > top) top = wy
                if (wy < bottom) bottom = wy
                if (xc < minX) minX = xc
                if (xc > maxX) maxX = xc
                if (u < u0) u0 = u
                if (u > u1) u1 = u
                if (v < v0) v0 = v
                if (v > v1) v1 = v
                area += (d / F) * (d / F)
                fun visit(j: Int) {
                    if (fg[j] && label[j] == 0 &&
                        abs((grid[j].toInt() and 0xffff) - (grid[i].toInt() and 0xffff)) < JOIN_MM
                    ) {
                        label[j] = next
                        queue[tail++] = j
                    }
                }
                if (u > 0) visit(i - 1)
                if (u < W - 1) visit(i + 1)
                if (v > 0) visit(i - W)
                if (v < H - 1) visit(i + W)
            }
            next++
            val n = tail
            if (area < MIN_AREA_M2 || n < 12) continue
            val width = maxX - minX
            val (posture, by) = posture(top, bottom, width, v0, v1)
            found += Person(0, sx / n, sz / n, top, bottom, width, area, sd / n, n, u0, v0, u1, v1, posture, by)
        }
        people = track(found.sortedByDescending { it.area }.take(8))
    }

    private fun posture(top: Double, bottom: Double, width: Double, v0: Int, v1: Int): Pair<String, String> {
        val h = mountH
        if (h > 0.5) {
            val head = h + top
            val cut = v1 >= H - 2 // the blob runs off the bottom of the frame
            return when {
                head > 1.35 -> "standing"
                head > 0.75 -> "sitting"
                head > 0.0 && !cut -> "lying"
                else -> "unknown"
            } to "height"
        }
        val vert = top - bottom
        if (width <= 0.05) return "unknown" to "shape"
        val r = vert / width
        val cut = v0 <= 1 || v1 >= H - 2
        return when {
            r > 1.6 -> "standing"
            r > 0.8 -> if (cut) "unknown" else "sitting"
            else -> if (cut) "unknown" else "lying"
        } to "shape"
    }

    private fun track(now: List<Person>): List<Person> {
        val prev = people.toMutableList()
        return now.map { p ->
            val best = prev.minByOrNull { hypot(it.x - p.x, it.z - p.z) }
            if (best != null && hypot(best.x - p.x, best.z - p.z) <= TRACK_M) {
                prev.remove(best)
                // light smoothing of the floor position
                p.copy(id = best.id, x = best.x * 0.4 + p.x * 0.6, z = best.z * 0.4 + p.z * 0.6)
            } else {
                p.copy(id = nextId++)
            }
        }
    }

    /** E1/E3 output for the agent (loopback only). */
    fun json(): JSONObject = JSONObject().apply {
        val list = people
        put("enabled", KinectLab.experiments.contains("people"))
        put("background", if (learning) "learning" else if (bg != null) "learned" else "none")
        put("mount_h_m", mountH)
        put("count", list.size)
        put("age_ms", if (updatedAt == 0L) -1 else SystemClock.elapsedRealtime() - updatedAt)
        put("step_ms", (stepMs * 10).roundToInt() / 10.0)
        put("list", JSONArray(list.map { p ->
            JSONObject().apply {
                put("id", p.id)
                put("x", r2(p.x)); put("z", r2(p.z)); put("dist", r2(p.dist))
                put("top", r2(p.top)); put("bottom", r2(p.bottom))
                if (mountH > 0.5) put("head_h", r2(mountH + p.top))
                put("width", r2(p.width)); put("area", r2(p.area))
                if (KinectLab.experiments.contains("posture")) {
                    put("posture", p.posture); put("posture_by", p.postureBy)
                }
                put("box", JSONArray(listOf(p.u0, p.v0, p.u1, p.v1)))
            }
        }))
    }

    private fun r2(v: Double) = (v * 100).roundToInt() / 100.0

    private val colors = intArrayOf(Color.WHITE, Color.CYAN, Color.YELLOW, Color.MAGENTA, Color.GREEN)

    /** Draws boxes + ids on a frame whose width is 160 * [scale]. */
    fun draw(c: Canvas, scale: Float) {
        val list = people
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * scale.coerceAtLeast(1f) }
        val txt = KinectLab.labelPaint(scale)
        for (p in list) {
            box.color = colors[p.id % colors.size]
            c.drawRect(p.u0 * scale, p.v0 * scale, (p.u1 + 1) * scale, (p.v1 + 1) * scale, box)
            val tag = buildString {
                append('#').append(p.id).append(' ').append("%.1f m".format(p.dist))
                if (KinectLab.experiments.contains("posture")) append(' ').append(p.posture)
            }
            c.drawText(tag, p.u0 * scale + 2, (p.v0 * scale - 3).coerceAtLeast(txt.textSize), txt)
        }
        if (learning) c.drawText("learning empty room...", 4f, txt.textSize + 2, txt)
    }

    /** E5: how much of the view has depth, and how far (coarse bins). */
    @Synchronized
    fun coverage(): JSONObject? {
        if (Kinect.depthInto(full) <= 0) return null
        val bins = IntArray(5)
        var valid = 0
        var total = 0
        var y = 2
        while (y < 480) {
            var x = 2
            while (x < 640) {
                val mm = full[y * 640 + x].toInt() and 0xffff
                total++
                if (mm != 0) {
                    valid++
                    bins[(mm / 1000).coerceAtMost(4)]++
                }
                x += 8
            }
            y += 8
        }
        val pct = { n: Int -> (n * 100.0 / total).roundToInt() }
        return JSONObject().apply {
            put("valid_pct", pct(valid))
            put("bins_pct", JSONArray(bins.map(pct))) // <1, 1-2, 2-3, 3-4, >=4 m
        }
    }

    /**
     * "Measure floor": the most common height among cells well below the camera, in the
     * gravity-aligned frame. Returns the mount height in metres, or null without a clear floor.
     */
    @Synchronized
    fun measureFloor(pitchDeg: Double): Double? {
        if (Kinect.depthInto(full) <= 0) return null
        val p = Math.toRadians(pitchDeg)
        val cp = cos(p)
        val sp = sin(p)
        val hist = IntArray(200) // 2 cm bins from 0.3 to 4.3 m below the camera
        var n = 0
        for (v in 0 until H) for (u in 0 until W) {
            val d = (full[(v * STEP + 2) * 640 + u * STEP + 2].toInt() and 0xffff) / 1000.0
            if (d == 0.0) continue
            val yc = -(v - CY) * d / F
            val wy = yc * cp + d * sp
            val below = -wy
            if (below < 0.3 || below >= 4.3) continue
            hist[((below - 0.3) / 0.02).toInt()]++
            n++
        }
        // Smooth over 3 bins and take the peak; it must hold >= 3 % of all cells.
        var best = -1
        var bestN = 0
        for (i in 1 until 199) {
            val s = hist[i - 1] + hist[i] + hist[i + 1]
            if (s > bestN) { bestN = s; best = i }
        }
        if (best < 0 || bestN < W * H * 0.03) return null
        return 0.3 + best * 0.02 + 0.01
    }
}
