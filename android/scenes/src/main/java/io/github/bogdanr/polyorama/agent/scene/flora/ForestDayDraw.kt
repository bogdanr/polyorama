package io.github.bogdanr.polyorama.agent.scene.flora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Rect
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import io.github.bogdanr.polyorama.core.flora.FloraCatalog
import io.github.bogdanr.polyorama.core.flora.FloraScene
import io.github.bogdanr.polyorama.core.flora.ForestDay
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * The Forest by day (plan flora-jungle v4, J15): shows this wall's view of the offline-rendered
 * panorama ([ForestDay]), and what moves in it.
 *
 * The panorama (pack [FloraCatalog.PANO]) is 360 degrees round the room; a wall decodes only its own
 * [ForestDay.window] of it (about 100 degrees, wrapping past the seam), once, off the GL thread, and
 * reprojects it every frame through its camera (wide lens, tilted up: the trunks lean in as in the
 * owner's photo). What moves is drawn live, so it costs a texture fetch or two per pixel:
 * - the canopy sways: the panorama is warped by the sway field (forest_sway.webp: how much each
 *   pixel's crown moves and its tree's phase), in gusts that roll round the room (they follow the
 *   bearing, so a gust crosses from one wall to the next);
 * - the bright mist breathes: slow drifting noise over the panorama's blurred light;
 * - dust motes catch the light where the picture is bright;
 * - film grain, new every frame.
 */
class ForestDayDraw {
    private class P(val id: Int) {
        private val m = HashMap<String, Int>()
        fun u(n: String) = m.getOrPut(n) { glGetUniformLocation(id, n) }
    }

    private var view: P? = null
    private var dust: P? = null
    private var vao = 0
    private var panoTex = 0
    private var swayTex = 0

    private class Decoded(val key: String, val pano: Bitmap, val sway: Bitmap?, val win: ForestDay.Window)
    private val pending = AtomicReference<Decoded?>(null)
    @Volatile private var decoding = ""
    private var key = ""
    private var shownKey = ""
    private var win: ForestDay.Window? = null
    private var cam: ForestDay.Camera? = null
    private var fade = 0f
    private var lastT = -1.0

    var wantFps = 20
        private set

    /** A new GL context: every GL name is gone. */
    fun created() {
        view = null; dust = null; vao = 0; panoTex = 0; swayTex = 0
        key = ""; shownKey = ""; win = null; fade = 0f
    }

    fun stopped() {
        if (android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) freeTextures()
        pending.getAndSet(null)?.let { it.pano.recycle(); it.sway?.recycle() }
        key = ""; shownKey = ""; win = null; fade = 0f; lastT = -1.0
    }

    private fun freeTextures() {
        val ids = intArrayOf(panoTex, swayTex).filter { it != 0 }
        if (ids.isNotEmpty()) glDeleteTextures(ids.size, ids.toIntArray(), 0)
        panoTex = 0; swayTex = 0
    }

    /** Draws this wall's view; returns 1 once the panorama shows, 0 while it is being decoded. */
    fun draw(s: SceneSnap, tS: Double, w: Int, h: Int, windIdx: Int): Int {
        val dt = if (lastT < 0.0) 0f else (tS - lastT).toFloat().coerceIn(0f, 0.1f)
        lastT = tS
        if (vao == 0) {
            val ids = IntArray(1); glGenVertexArrays(1, ids, 0); vao = ids[0]
        }
        if (view == null) { view = P(Gl.program(QUAD_VS, VIEW_FS)); return 0 }
        if (dust == null) { dust = P(Gl.program(DUST_VS, DUST_FS)); return 0 }
        val store = SceneHost.current.flora ?: return 0
        val strips = maxOf(1, s.strips)
        val hero = kotlin.math.floor(s.hero).toInt().coerceIn(0, strips - 1)
        val pack = store.file(FloraCatalog.PANO, FloraCatalog.PANO_FILE)
        val k = "${s.strip}/$strips|$hero|$w|$h|${pack.length()}|${pack.lastModified()}"
        if (k != key) {
            key = k
            val c = ForestDay.Camera(FloraScene.viewDeg(s.strip, strips), w, h)
            cam = c
            decode(k, pack, store.file(FloraCatalog.PANO, FloraCatalog.SWAY_FILE), ForestDay.window(c, ForestDay.sunDeg(strips, hero)), h)
        }
        pending.getAndSet(null)?.let { d ->
            if (d.key != key) { d.pano.recycle(); d.sway?.recycle(); return@let }
            upload(d)
            shownKey = d.key
            fade = 0f
            SceneHost.current.log("flora: forest window ${d.pano.width}x${d.pano.height} " +
                "lon ${d.win.lon0.toInt()}..${d.win.lon1.toInt()} lat ${d.win.lat0.toInt()}..${d.win.lat1.toInt()}")
            d.pano.recycle(); d.sway?.recycle()
        }
        if (panoTex == 0 || shownKey.isEmpty()) { wantFps = 10; return 0 }
        if (fade < 1f) fade = (fade + dt / FADE_IN_S).coerceAtMost(1f)
        wantFps = if (fade < 1f) 30 else 24
        render(tS, windIdx, w, h)
        return 1
    }

    // ---- the window ------------------------------------------------------------------------

    /**
     * Decodes [win] of the panorama (and of its half-size sway field) on a thread: one region, or two
     * when it runs past the panorama's seam. Downscaled when the window has many more rows than the
     * wall ([wallH]): a wall never needs more than about its own pixels.
     */
    private fun decode(k: String, pano: File, sway: File, win: ForestDay.Window, wallH: Int) {
        if (!pano.isFile || decoding == k) return
        decoding = k
        Thread({
            try {
                val p = region(pano, win, wallH) ?: run { SceneStats.err("flora: cannot decode ${pano.name}"); return@Thread }
                val sw = if (sway.isFile) region(sway, win, wallH / 2) else null
                if (key != k) { p.recycle(); sw?.recycle(); return@Thread }
                pending.getAndSet(Decoded(k, p, sw, win))?.let { it.pano.recycle(); it.sway?.recycle() }
            } catch (e: Throwable) {
                SceneStats.err("flora: forest window $e")
            } finally { if (decoding == k) decoding = "" }
        }, "flora-forest").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    @Suppress("DEPRECATION")
    private fun region(f: File, win: ForestDay.Window, wantRows: Int): Bitmap? {
        val dec = BitmapRegionDecoder.newInstance(f.path, false) ?: return null
        try {
            val pw = dec.width; val ph = dec.height
            val (x0, x1) = win.cols(pw).let { it[0] to it[1] }
            val (y0, y1) = win.rows(ph).let { it[0] to it[1] }
            val rows = y1 - y0
            var sample = 1
            while (rows / (sample * 2) >= wantRows * 1.2f) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            // The window's columns, split at the seam: each piece (panorama x range, offset in the window).
            val pieces = ArrayList<Triple<Int, Int, Int>>()
            var x = x0
            while (x < x1) {
                val px = Math.floorMod(x, pw)
                val n = minOf(x1 - x, pw - px)
                pieces += Triple(px, px + n, x - x0)
                x += n
            }
            if (pieces.size == 1) return dec.decodeRegion(Rect(pieces[0].first, y0, pieces[0].second, y1), opts)
            val out = Bitmap.createBitmap((x1 - x0) / sample, rows / sample, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            for ((a, b, off) in pieces) {
                val part = dec.decodeRegion(Rect(a, y0, b, y1), opts) ?: continue
                cv.drawBitmap(part, (off / sample).toFloat(), 0f, null)
                part.recycle()
            }
            return out
        } finally { dec.recycle() }
    }

    private fun upload(d: Decoded) {
        fun tex(b: Bitmap, mip: Boolean): Int {
            val ids = IntArray(1)
            glGenTextures(1, ids, 0)
            glBindTexture(GL_TEXTURE_2D, ids[0])
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            if (mip) {
                glGenerateMipmap(GL_TEXTURE_2D)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            } else glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            return ids[0]
        }
        freeTextures()
        panoTex = tex(d.pano, true)
        swayTex = d.sway?.let { tex(it, false) } ?: 0
        win = d.win
    }

    // ---- a frame ---------------------------------------------------------------------------

    private fun setView(p: P, c: ForestDay.Camera, wn: ForestDay.Window, w: Int, h: Int) {
        glUniform3f(p.u("u_fwd"), c.fwd[0], c.fwd[1], c.fwd[2])
        glUniform3f(p.u("u_right"), c.right[0], c.right[1], c.right[2])
        glUniform3f(p.u("u_up"), c.up[0], c.up[1], c.up[2])
        glUniform2f(p.u("u_tan"), c.tanX, c.tanY)
        glUniform1f(p.u("u_view"), c.viewDeg)
        glUniform1f(p.u("u_c"), wn.c)
        glUniform4f(p.u("u_win"), wn.lon0, wn.lon1, wn.lat0, wn.lat1)
        glUniform2f(p.u("u_res"), w.toFloat(), h.toFloat())
    }

    private fun render(tS: Double, windIdx: Int, w: Int, h: Int) {
        val c = cam ?: return
        val wn = win ?: return
        val t = (tS % 3600.0).toFloat()
        val wind = WIND[windIdx.coerceIn(0, WIND.size - 1)]
        val f = fade * fade * (3f - 2f * fade)
        glDisable(GL_BLEND)
        glBindVertexArray(vao)
        val vp = view!!
        glUseProgram(vp.id)
        setView(vp, c, wn, w, h)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, panoTex)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, swayTex)
        glUniform1i(vp.u("u_pano"), 0); glUniform1i(vp.u("u_sway"), 1)
        glUniform1f(vp.u("u_hasSway"), if (swayTex != 0) 1f else 0f)
        // Sway in panorama degrees per unit of the field: the crown tops move ~0.35 degrees in a breeze.
        glUniform1f(vp.u("u_amp"), SWAY_DEG * wind)
        glUniform1f(vp.u("u_t"), t)
        glUniform1f(vp.u("u_wind"), wind)
        glUniform1f(vp.u("u_fade"), f)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        val dp = dust!!
        glUseProgram(dp.id)
        setView(dp, c, wn, w, h)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, panoTex)
        glUniform1i(dp.u("u_pano"), 0)
        glUniform1f(dp.u("u_t"), t)
        glUniform1f(dp.u("u_wind"), wind)
        glUniform1f(dp.u("u_px"), h / 720f)
        glUniform1f(dp.u("u_fade"), f)
        glDrawArrays(GL_POINTS, 0, DUST)
        glDisable(GL_BLEND)
        glBindVertexArray(0)
    }

    companion object {
        const val FADE_IN_S = 1.2f
        const val DUST = 220
        /** How far the crown tops sway at Breeze, panorama degrees. */
        const val SWAY_DEG = 0.35f
        /** Calm, Breeze, Gusty. */
        val WIND = floatArrayOf(0.35f, 1f, 1.9f)

        const val QUAD_VS = """#version 300 es
out vec2 v_p;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_p = q;
    gl_Position = vec4(q * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** Picture point (0..1, y up) to the panorama window's texture coordinates; also its longitude and elevation. */
        const val PROJ = """
uniform vec3 u_fwd;
uniform vec3 u_right;
uniform vec3 u_up;
uniform vec2 u_tan;
uniform float u_view;
uniform float u_c;
uniform vec4 u_win;
uniform vec2 u_res;
vec2 lonLat(vec2 p) {
    vec3 d = u_fwd + u_right * ((p.x * 2.0 - 1.0) * u_tan.x) + u_up * ((p.y * 2.0 - 1.0) * u_tan.y);
    float rel = degrees(atan(d.x, d.z)) - u_view;
    rel -= 360.0 * floor((rel + 180.0) / 360.0);
    return vec2(u_c + rel, degrees(atan(d.y, length(d.xz))));
}
vec2 winUv(vec2 ll) {
    return vec2((ll.x - u_win.x) / (u_win.y - u_win.x), (u_win.w - ll.y) / (u_win.w - u_win.z));
}
float h21(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float vn(vec2 p) {
    vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(h21(i), h21(i + vec2(1, 0)), f.x), mix(h21(i + vec2(0, 1)), h21(i + vec2(1, 1)), f.x), f.y);
}
"""

        const val VIEW_FS = """#version 300 es
precision highp float;
in vec2 v_p;
out vec4 o;
uniform sampler2D u_pano;
uniform sampler2D u_sway;
uniform float u_hasSway;
uniform float u_amp;
uniform float u_t;
uniform float u_wind;
uniform float u_fade;
$PROJ
void main() {
    vec2 ll = lonLat(v_p);
    vec2 uv = winUv(ll);
    // The canopy in the wind: gusts roll round the room (by bearing), between them the crowns only
    // breathe; each tree at its own phase, the tops more than the lower branches (the field's weight).
    vec4 s = texture(u_sway, uv) * u_hasSway;
    float A = s.r, ph = s.g * 6.2832;
    float t = u_t;
    float g = vn(vec2(ll.x / 40.0 - t * 0.16 * u_wind, t * 0.045));
    float gust = 0.3 + 1.4 * smoothstep(0.35, 0.85, g);
    float sw = sin(t * 1.05 + ph + ll.x * 0.04) * 0.65 + sin(t * 1.83 + ph * 1.7) * 0.25 + sin(t * 3.1 + ph * 2.9 + ll.y * 0.1) * 0.1;
    // needle flutter: a fast small shiver, from the tree's phase (no noise: the 1080p walls are slow)
    float fl = sin(t * 7.3 + ph * 5.0 + ll.y * 0.9) * sin(t * 4.1 + ll.x * 0.7);
    vec2 dDeg = vec2(sw * gust + fl * 0.18 * gust, 0.35 * sin(t * 1.31 + ph * 2.1) * gust) * A * u_amp;
    vec2 duv = vec2(dDeg.x / (u_win.y - u_win.x), -dDeg.y / (u_win.w - u_win.z));
    vec3 c = texture(u_pano, uv + duv).rgb;
    // The mist breathes: the bright haze brightens and dims slowly in drifting patches.
    vec3 m = textureLod(u_pano, uv, 5.0).rgb;
    float L = dot(m, vec3(0.3, 0.6, 0.1));
    float bright = smoothstep(0.2, 0.75, L);
    if (bright > 0.0) {
        float n = vn(vec2(ll.x / 6.0 - t * 0.06 * u_wind, ll.y / 4.5 + t * 0.013));
        c += m * (n - 0.5) * 0.24 * bright;
    }
    // Grain, new every frame, finer in the light.
    c += (h21(gl_FragCoord.xy + fract(t * 7.13) * 311.0) - 0.5) * (0.035 - 0.02 * L);
    o = vec4(max(c, 0.0) * u_fade, 1.0);
}"""

        const val DUST_VS = """#version 300 es
precision highp float;
uniform float u_t;
uniform float u_wind;
uniform float u_px;
out float v_tw;
float hh(float n) { return fract(sin(n * 12.9898) * 43758.5453); }
void main() {
    float i = float(gl_VertexID);
    float k = 0.4 + 1.2 * hh(i + 3.1);
    vec2 s = vec2(hh(i), hh(i + 1.7) * 0.8);
    vec2 q = s + vec2(u_t * 0.0035 * k * u_wind + 0.012 * sin(u_t * 0.21 * k + s.x * 31.0),
                      -u_t * 0.0045 * k + 0.01 * cos(u_t * 0.17 + s.y * 23.0));
    q = fract(q);
    v_tw = 0.55 + 0.45 * sin(u_t * (0.6 + k) + s.x * 50.0);
    gl_PointSize = (1.4 + 2.6 * hh(i + 5.3)) * u_px;
    gl_Position = vec4(q * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val DUST_FS = """#version 300 es
precision highp float;
in float v_tw;
out vec4 o;
uniform sampler2D u_pano;
uniform float u_fade;
uniform float u_t;
uniform float u_wind;
$PROJ
void main() {
    vec2 c = gl_PointCoord - 0.5;
    float a = exp(-dot(c, c) * 12.0);
    vec3 L = textureLod(u_pano, winUv(lonLat(gl_FragCoord.xy / u_res)), 4.0).rgb;
    float l = dot(L, vec3(0.3, 0.6, 0.1));
    float v = smoothstep(0.3, 0.85, l) * a * v_tw * 0.5 * u_fade;
    o = vec4(vec3(1.0, 0.95, 0.85) * v, 1.0);
}"""
    }
}
