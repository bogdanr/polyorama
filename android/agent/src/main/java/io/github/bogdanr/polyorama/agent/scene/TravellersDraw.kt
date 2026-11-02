package io.github.bogdanr.polyorama.agent.scene

import android.graphics.Color
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.Travellers
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow

/**
 * "Travellers" (plan travellers v1, T3), the default scene: points of light with short crisp
 * trails on pure black. Positions come from [Travellers] (core, f(seed, t)); this wall draws its
 * own slice of the virtual strip, so a traveller in the dark between two pictures is simply on
 * no wall. Design system: solid accent colours, a 1 px antialiased edge, no glow; the trail
 * tapers 5 -> 3 px and fades out behind the head.
 *
 * One triangle list per frame (trails, then heads). Every vertex carries its offset from the
 * line's centre (or the disc's) in px, so the fragment shader computes coverage exactly: crisp
 * at any scale, no textures.
 */
class TravellersDraw : SceneDraw {
    private val def = Scenes.TRAVELLERS
    private val buf = ByteBuffer.allocateDirect(MAX_VERTS * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var uRes = 0

    private var field: Travellers.Field? = null
    private var fieldKey = ""
    private val presence = DoubleArray(Travellers.MAX)
    private var lastT = Double.NaN

    override fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, MAX_VERTS * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, STRIDE, 0)
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 3, GL_FLOAT, false, STRIDE, 8)
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 4, GL_FLOAT, false, STRIDE, 20)
        glBindVertexArray(0)
    }

    override fun stopped() {
        lastT = Double.NaN
        presence.fill(0.0)
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val count = Travellers.countOf(def.option(p, "count"))
        val trailS = Travellers.trailOf(def.option(p, "trail"))
        val colours = def.option(p, "colour")
        val meet = def.option(p, "meet") == "on"
        val racerSlot = Travellers.racerSlotOf(def.option(p, "racers"))
        // The travel clock: the speed setting changes how fast it runs from its anchor on (T9).
        val rate = def.pace?.rate(def, p) ?: 1.0
        val pace = s.pace
        val t0 = s.t0Ms
        val key = "${s.seed}|${s.total}|${s.strips}|$count|$rate|$pace|$meet|$racerSlot"
        val f = field?.takeIf { fieldKey == key } ?: Travellers.Field(s.seed, s.total, s.strips, count, meet, racerSlot) { t ->
            pace.travelMs(t0, t0 + t * 1000, rate) / 1000
        }.also {
            field = it; fieldKey = key
        }

        // Travellers fade in and out locally (start, count changes): nothing pops in one frame.
        val dt = if (lastT.isNaN()) 0.0 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val k = min(1.0, dt / EASE_S)
        for (i in presence.indices) presence[i] += ((if (i < count) 1.0 else 0.0) - presence[i]) * k

        // This picture on the virtual strip (wall widths): one gap (0 for now) per picture to its left in the
        // room's strip order (not the launcher's wall number), and px per design px.
        val strip = s.strip.coerceIn(0, maxOf(0, s.strips - 1))
        val u0 = Travellers.virtualX0(s.x0, strip)
        val pxPerU = w / s.span
        val sc = h / Travellers.WALL_H.toFloat()
        fun py(y: Double) = (y * sc).toFloat()
        fun onWall(x: Float) = x > -MARGIN * sc && x < w + MARGIN * sc

        buf.clear()
        var verts = 0
        var drawn = 0
        val xs = FloatArray(SAMPLES + 1)
        val ys = FloatArray(SAMPLES + 1)
        val cs = IntArray(SAMPLES + 1)
        var heads = 0

        /** Fills xs/ys from [at] (j = 0 head .. SAMPLES tail) shifted by [shift]; true if any is on this wall. */
        fun sample(shift: Double, at: (Int) -> Travellers.Pos): Boolean {
            var on = false
            for (j in 0..SAMPLES) {
                val q = at(j)
                xs[j] = ((q.u + shift - u0) * pxPerU).toFloat()
                ys[j] = py(q.y)
                if (onWall(xs[j])) on = true
            }
            return on
        }

        fun trail(alpha: Double, colour: (Double) -> Int, w0: Float, w1: Float, head: Boolean = true) {
            for (j in 0..SAMPLES) cs[j] = colour(j.toDouble() / SAMPLES)
            for (j in 0 until SAMPLES) {
                val a0 = (alpha * (1.0 - j.toDouble() / SAMPLES).pow(1.4)).toFloat()
                val a1 = (alpha * (1.0 - (j + 1.0) / SAMPLES).pow(1.4)).toFloat()
                if (a0 < 0.004f) break
                val hw0 = (w0 + (w1 - w0) * j / SAMPLES) * sc / 2
                val hw1 = (w0 + (w1 - w0) * (j + 1) / SAMPLES) * sc / 2
                verts += segment(xs, ys, j, hw0, hw1, a0, a1, cs[j], cs[j + 1])
            }
            if (head && heads < headX.size) {
                headX[heads] = xs[0]; headY[heads] = ys[0]; headC[heads] = cs[0]; headA[heads] = (alpha / TRAIL_A).toFloat().coerceAtMost(1f)
                heads++
            }
        }

        for (i in 0 until Travellers.MAX) {
            val pres = presence[i]
            if (pres < 0.003) continue
            // The trail is the same path sampled back in time: no state, continuous across gaps.
            // One wrap for the whole trail (the head's), so it never splits across the strip's end.
            val head = f.at(i, tS)
            val shift = Travellers.wrap(head.u, u0 + s.span / 2, f.len) - head.u
            if (!sample(shift) { j -> if (j == 0) head else f.at(i, tS - trailS * j / SAMPLES) }) continue
            drawn++
            trail(TRAIL_A * pres, { fr -> colour(colours, i, strip, fr, tS) }, TRAIL_W0, TRAIL_W1)
        }

        // Racers lap the room: a trail may sit on this wall at either side of the strip's end.
        var racing = false
        for (racer in f.racers(tS)) {
            if (tS < racer.start - RACER_WAKE_S || tS > racer.end + Travellers.RACER_TRAIL_S) continue
            racing = true
            val ri = (racer.id % 6).toInt() + 3
            if (tS >= racer.start) {
                // Done: no head, the trail shrinks into the edge it left from and fades (with no
                // gaps there is no dark to hide in).
                val done = tS > racer.end
                val fade = if (done) 1.0 - (tS - racer.end) / Travellers.RACER_TRAIL_S else 1.0
                val head = f.racerAt(racer, tS)
                val base = Travellers.wrap(head.u, u0 + s.span / 2, f.len) - head.u
                for (shift in doubleArrayOf(base - f.len, base, base + f.len)) {
                    if (!sample(shift) { j -> f.racerAt(racer, tS - Travellers.RACER_TRAIL_S * j / SAMPLES) }) continue
                    drawn++
                    trail(RACER_A * fade, { fr -> colour(colours, ri, strip, fr, tS) }, RACER_W0, TRAIL_W1, !done)
                }
            }
        }

        // Heads after every trail, so a passing trail never cuts a disc.
        val r = (Travellers.HEAD_R * sc).toFloat()
        for (j in 0 until heads) verts += disc(headX[j], headY[j], r, headA[j], headC[j])
        if (verts == 0) return if (racing) 1 else 0
        buf.flip()

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, buf.limit() * 4, buf, GL_STREAM_DRAW)
        glDrawArrays(GL_TRIANGLES, 0, verts)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        // A racer about to arrive keeps this wall at full frame rate (an empty wall idles at 5 fps).
        return maxOf(drawn, if (racing) 1 else 0)
    }

    private val headX = FloatArray(MAX_HEADS)
    private val headY = FloatArray(MAX_HEADS)
    private val headC = IntArray(MAX_HEADS)
    private val headA = FloatArray(MAX_HEADS)

    /**
     * Colour of traveller [i] at [fr] along its trail (0 head .. 1 tail), on strip picture [strip]:
     * - `accents`: its accent, the trail turning into the next accent;
     * - `tunnels`: an accent that changes in every gap (picture [strip] shifts it);
     * - `spectrum`: a hue that turns slowly over the room, the trail a short rainbow behind it;
     * - `ember` / `ice`: a pale hot head over an amber-magenta-red / cyan-blue-violet trail.
     * Solid colours on black (Design): no glow, only the hue changes along the line.
     */
    private fun colour(option: String, i: Int, strip: Int, fr: Double, tS: Double): Int = when (option) {
        "tunnels" -> Design.accent(i + strip)
        "spectrum" -> {
            val h = (i / 7.0 + tS / SPECTRUM_S + 0.22 * fr).let { it - kotlin.math.floor(it) }
            Color.HSVToColor(floatArrayOf((h * 360).toFloat(), 0.72f, 1f))
        }
        "ember" -> ramp(fr, EMBER_HEAD, Design.accent(1), Design.accent(2), EMBER_TAIL)
        "ice" -> ramp(fr, ICE_HEAD, Design.accent(0), Design.accent(5), Design.accent(4))
        else -> mix(Design.accent(i), Design.accent(i + 1), (fr * 0.9).toFloat())
    }

    /** Four stops at 0, 0.25, 0.6, 1. */
    private fun ramp(fr: Double, a: Int, b: Int, c: Int, d: Int): Int = when {
        fr < 0.25 -> mix(a, b, (fr / 0.25).toFloat())
        fr < 0.6 -> mix(b, c, ((fr - 0.25) / 0.35).toFloat())
        else -> mix(c, d, ((fr - 0.6) / 0.4).toFloat().coerceAtMost(1f))
    }

    private fun mix(a: Int, b: Int, k: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt(),
    )

    private fun vertex(x: Float, y: Float, lx: Float, ly: Float, hw: Float, c: Int, a: Float) {
        buf.put(x).put(y).put(lx).put(ly).put(hw)
        buf.put(Color.red(c) / 255f).put(Color.green(c) / 255f).put(Color.blue(c) / 255f).put(a)
    }

    /** The trail between samples [j] and [j]+1 as a quad (2 triangles), mitred by the neighbours. */
    private fun segment(xs: FloatArray, ys: FloatArray, j: Int, hw0: Float, hw1: Float, a0: Float, a1: Float, c0: Int, c1: Int): Int {
        if (buf.remaining() < 6 * FLOATS) return 0
        fun normal(k: Int): Pair<Float, Float> {
            val a = maxOf(0, k - 1); val b = minOf(SAMPLES, k + 1)
            val dx = xs[b] - xs[a]; val dy = ys[b] - ys[a]
            val l = hypot(dx, dy)
            return if (l < 1e-4f) 0f to 1f else (-dy / l) to (dx / l)
        }
        val (n0x, n0y) = normal(j)
        val (n1x, n1y) = normal(j + 1)
        // 1 px beyond the edge for the antialiasing ramp.
        val e0 = hw0 + 1f; val e1 = hw1 + 1f
        val ax = xs[j] + n0x * e0; val ay = ys[j] + n0y * e0
        val bx = xs[j] - n0x * e0; val by = ys[j] - n0y * e0
        val cx = xs[j + 1] + n1x * e1; val cy = ys[j + 1] + n1y * e1
        val dx = xs[j + 1] - n1x * e1; val dy = ys[j + 1] - n1y * e1
        vertex(ax, ay, 0f, e0, hw0, c0, a0); vertex(bx, by, 0f, -e0, hw0, c0, a0); vertex(cx, cy, 0f, e1, hw1, c1, a1)
        vertex(cx, cy, 0f, e1, hw1, c1, a1); vertex(bx, by, 0f, -e0, hw0, c0, a0); vertex(dx, dy, 0f, -e1, hw1, c1, a1)
        return 6
    }

    /** A solid disc of radius [r] px as a quad; the shader cuts the circle with a 1 px edge. */
    private fun disc(x: Float, y: Float, r: Float, a: Float, c: Int): Int {
        if (buf.remaining() < 6 * FLOATS) return 0
        val e = r + 1.5f
        vertex(x - e, y - e, -e, -e, r, c, a); vertex(x + e, y - e, e, -e, r, c, a); vertex(x + e, y + e, e, e, r, c, a)
        vertex(x + e, y + e, e, e, r, c, a); vertex(x - e, y + e, -e, e, r, c, a); vertex(x - e, y - e, -e, -e, r, c, a)
        return 6
    }

    private companion object {
        const val SAMPLES = 28
        const val FLOATS = 9
        const val STRIDE = FLOATS * 4
        /** Travellers plus up to three copies of each racer (either side of the strip's end). */
        const val MAX_HEADS = Travellers.MAX + 3 * Travellers.RACER_PACK
        const val MAX_VERTS = MAX_HEADS * (SAMPLES * 6 + 6)
        const val EASE_S = 1.2
        /** Trail width (design px) at the head and at the tail: never under 3 px (Design rule). */
        const val TRAIL_W0 = 5f
        const val TRAIL_W1 = 3f
        const val TRAIL_A = 0.85
        /** Racers: brighter, a little thicker at the head; a wall wakes this long before one starts. */
        const val RACER_A = 0.95
        const val RACER_W0 = 6f
        const val RACER_WAKE_S = 0.6
        /** Spectrum: seconds for the hues to turn once around. */
        const val SPECTRUM_S = 40.0
        /** Pale hot heads (ember, ice) and ember's deep red tail: hues outside the accents, by design rule only on a few px. */
        val EMBER_HEAD = Color.rgb(0xFF, 0xE2, 0xB0)
        val EMBER_TAIL = Color.rgb(0xD2, 0x28, 0x3C)
        val ICE_HEAD = Color.rgb(0xE6, 0xFB, 0xFF)
        /** A trail this close to the edge (design px) still counts as on this wall. */
        const val MARGIN = 24f

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
layout(location = 1) in vec3 a_local;
layout(location = 2) in vec4 a_col;
uniform vec2 u_res;
out vec3 v_local;
out vec4 v_col;
void main() {
    v_local = a_local;
    v_col = a_col;
    gl_Position = vec4(a_pos / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** Coverage from the exact distance to the line's centre (or disc's), 1 px edge. */
        const val FS = """#version 300 es
precision mediump float;
in vec3 v_local;
in vec4 v_col;
out vec4 o;
void main() {
    float d = length(v_local.xy);
    float cov = clamp(v_local.z - d + 0.5, 0.0, 1.0);
    float a = v_col.a * cov;
    if (a < 0.002) discard;
    o = vec4(v_col.rgb * a, a);
}"""
    }
}
