package io.github.bogdanr.polyorama.agent.launcher

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.graphics.Color
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import io.github.bogdanr.polyorama.core.muse.FerroRing
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/**
 * What the logogram shows next ([FerroRing]'s profile, droplets and ink tendrils, packed for the
 * GPU): the UI thread [put]s, the GL thread draws the latest.
 */
class FerroFrame {
    private val prof = ByteArray(FerroRing.N * 4)
    private val drops = FloatArray(3 * FerroRing.MAX_DROPS)
    private var dropN = 0
    private val tend = FloatArray(6 * FerroRing.MAX_TENDRILS)
    private var tendN = 0
    private val tint = FloatArray(3)
    private var ink = false
    private var chrome = false
    private var visible = false
    private var rMin = 0f
    private var rMax = 0f
    var cx = Design.W / 2; var cy = 340f
    /** The entity's stage (plan entity-v1): [fade] the ring 0..1, [zoom] its size, [veil] the black
     *  over the wall 0..1 (1 = opaque, as Unwind draws). */
    var fade = 1f; var zoom = 1f; var veil = 1f

    @Synchronized
    fun put(ring: FerroRing, color: Int) {
        var lo = Float.MAX_VALUE; var hi = 0f
        for (i in 0 until FerroRing.N) {
            val o = enc(ring.outer[i]); val n = enc(ring.inner[i])
            prof[4 * i] = (o shr 8).toByte(); prof[4 * i + 1] = o.toByte()
            prof[4 * i + 2] = (n shr 8).toByte(); prof[4 * i + 3] = n.toByte()
            if (ring.outer[i] > hi) hi = ring.outer[i]
            if (ring.outer[i] > ring.inner[i] && ring.inner[i] < lo) lo = ring.inner[i]
        }
        dropN = ring.dropXYR(drops)
        tendN = ring.tendrilData(tend)
        // the annulus worth shading: inside it the GPU works, outside it is black at once
        for (k in 0 until dropN) {
            val d = hypot(drops[3 * k], drops[3 * k + 1]); val rr = drops[3 * k + 2]
            hi = maxOf(hi, d + rr); lo = minOf(lo, d - rr)
        }
        for (k in 0 until tendN) for (e in 0..1) {
            val d = hypot(tend[6 * k + 2 * e], tend[6 * k + 2 * e + 1]); val rr = tend[6 * k + 5]
            hi = maxOf(hi, d + rr); lo = minOf(lo, d - rr)
        }
        ink = ring.look == FerroRing.Look.INK
        chrome = ring.look == FerroRing.Look.CHROME
        val margin = if (ink) 48f else 24f   // ink: room for its faint smoke
        rMin = (if (lo == Float.MAX_VALUE) 0f else lo) - margin; rMax = hi + margin
        tint[0] = Color.red(color) / 255f; tint[1] = Color.green(color) / 255f; tint[2] = Color.blue(color) / 255f
        visible = true
    }

    @Synchronized
    fun hide() { visible = false }

    @Synchronized
    fun take(r: FerroRenderer.Uploads): Boolean {
        if (!visible) return false
        r.prof.position(0); r.prof.put(prof); r.prof.position(0)
        System.arraycopy(drops, 0, r.drops, 0, drops.size); r.dropN = dropN
        for (k in 0 until FerroRing.MAX_TENDRILS) {
            for (j in 0..3) r.tendA[4 * k + j] = tend[6 * k + j]
            r.tendB[2 * k] = tend[6 * k + 4]; r.tendB[2 * k + 1] = tend[6 * k + 5]
        }
        r.tendN = tendN
        System.arraycopy(tint, 0, r.tint, 0, 3); r.ink = ink; r.chrome = chrome; r.cx = cx; r.cy = cy; r.rMin = rMin; r.rMax = rMax
        r.fade = fade; r.zoom = zoom; r.veil = veil
        return true
    }

    /** Radius px (0..[MAX_R]) in 16 bits. */
    private fun enc(r: Float) = (r.coerceIn(0f, MAX_R) / MAX_R * 65535f).toInt()

    companion object { const val MAX_R = 512f }
}

/**
 * Unwind's logogram on the GPU (Muse plan v3): one full-screen pass over the annulus the ring can
 * reach. The ring is a polar shape (outer and inner radius per angle from a 1024×1 texture);
 * droplets and ink tendrils merge into it with a smooth minimum (the liquid neck as they touch). The
 * field carries its exact gradient, so the edge is antialiased over a pixel and a half and the light
 * follows the true surface. Two looks:
 * - **ferrofluid**: a thick, oily metal: a dark body, a soft wide meniscus, a hard highlight, a
 *   studio band across it and a rim in the person's colour;
 * - **ink** (after the logograms of the film Arrival, not copied): flat white ink with grain and
 *   mottling, ragged edges, dry-brush streaks along parts of the stroke, splatter tendrils with
 *   droplet tips and a faint smoke around it.
 */
/** [label] names it in the log; with a translucent surface, where nothing is drawn the wall shows through. */
/** [before] runs on the GL thread right before each frame (the entity's stage shapes the ring for the time it is drawn). */
class FerroRenderer(private val frame: FerroFrame, private val label: String = "relax logogram", private val before: () -> Unit = {},
                    private val broken: () -> Unit) : GLSurfaceView.Renderer {
    class Uploads {
        val prof: ByteBuffer = ByteBuffer.allocateDirect(FerroRing.N * 4).order(ByteOrder.nativeOrder())
        val drops = FloatArray(3 * FerroRing.MAX_DROPS)
        var dropN = 0
        val tendA = FloatArray(4 * FerroRing.MAX_TENDRILS)
        val tendB = FloatArray(2 * FerroRing.MAX_TENDRILS)
        var tendN = 0
        val tint = FloatArray(3)
        var ink = false
        var chrome = false
        var cx = 0f; var cy = 0f
        var rMin = 0f; var rMax = 0f
        var fade = 1f; var zoom = 1f; var veil = 1f
    }

    private val up = Uploads()
    private var prog = 0
    private var tex = 0
    private var w = 0
    private var h = 0
    private val u = HashMap<String, Int>()
    private var fails = 0
    private var frames = 0
    private var since = 0L
    private var logged = 0
    private val t0 = SystemClock.elapsedRealtime()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        prog = program(VERT, FRAG)
        for (n in listOf("uProf", "uC", "uScale", "uH", "uDrops", "uN", "uTA", "uTB", "uTN", "uTint", "uInk", "uR", "uT", "uRing", "uChrome", "uFade", "uZoom", "uVeil"))
            u[n] = glGetUniformLocation(prog, n)
        val t = IntArray(1); glGenTextures(1, t, 0); tex = t[0]
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, FerroRing.N, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height; glViewport(0, 0, w, h) }

    override fun onDrawFrame(gl: GL10?) {
        try {
            before()
            draw()
            fails = 0
        } catch (t: Throwable) {
            fails++
            if (fails == 1 || fails % 100 == 0) SceneHost.current.caught("$label frame ($fails in a row)", t)
            runCatching { glClearColor(0f, 0f, 0f, up.veil); glClear(GL_COLOR_BUFFER_BIT) }
            if (fails == MAX_FAILS) broken()
        }
    }

    private fun draw() {
        val shown = frame.take(up)
        // nothing to show: black (Unwind) or, on the entity's stage, the veil only
        glClearColor(0f, 0f, 0f, up.veil)
        glClear(GL_COLOR_BUFFER_BIT)
        if (!shown || w == 0) return
        glUseProgram(prog)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, FerroRing.N, 1, GL_RGBA, GL_UNSIGNED_BYTE, up.prof)
        glUniform1i(u["uProf"]!!, 0)
        glUniform2f(u["uC"]!!, up.cx, up.cy)
        glUniform1f(u["uScale"]!!, w / Design.W)
        glUniform1f(u["uH"]!!, h.toFloat())
        glUniform3fv(u["uDrops"]!!, FerroRing.MAX_DROPS, up.drops, 0)
        glUniform1i(u["uN"]!!, up.dropN)
        glUniform4fv(u["uTA"]!!, FerroRing.MAX_TENDRILS, up.tendA, 0)
        glUniform2fv(u["uTB"]!!, FerroRing.MAX_TENDRILS, up.tendB, 0)
        glUniform1i(u["uTN"]!!, up.tendN)
        glUniform3f(u["uTint"]!!, up.tint[0], up.tint[1], up.tint[2])
        glUniform1f(u["uInk"]!!, if (up.ink) 1f else 0f)
        // where the ring light shows (the reflected direction's z): wide for ferrofluid (arcs on every
        // 25° slope), near the lens for chrome (small rings at the crests)
        if (up.chrome) glUniform4f(u["uRing"]!!, 0.86f, 0.9f, 0.95f, 0.975f) else glUniform4f(u["uRing"]!!, 0.50f, 0.55f, 0.66f, 0.71f)
        glUniform1f(u["uChrome"]!!, if (up.chrome) 1f else 0f)
        glUniform1f(u["uFade"]!!, up.fade)
        glUniform1f(u["uZoom"]!!, up.zoom)
        glUniform1f(u["uVeil"]!!, up.veil)
        glUniform2f(u["uR"]!!, up.rMin, up.rMax)
        glUniform1f(u["uT"]!!, (SystemClock.elapsedRealtime() - t0) / 1000f % 3600f)
        glDrawArrays(GL_TRIANGLES, 0, 3)
        // how fast the Mali draws it: logged a few times per screen
        frames++
        val now = SystemClock.elapsedRealtime()
        if (since == 0L) since = now
        if (now - since >= 10_000) {
            if (logged++ < 3) SceneHost.current.log("$label: ${if (up.ink) "ink" else if (up.chrome) "chrome" else "ferrofluid"} ${frames * 1000 / (now - since)} fps")
            frames = 0; since = now
        }
    }

    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = glCreateShader(type)
            glShaderSource(s, src); glCompileShader(s)
            val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("shader: " + glGetShaderInfoLog(s))
            return s
        }
        val p = glCreateProgram()
        glAttachShader(p, shader(GL_VERTEX_SHADER, vs)); glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("link: " + glGetProgramInfoLog(p))
        return p
    }

    private companion object {
        const val MAX_FAILS = 30

        const val VERT = """#version 300 es
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    gl_Position = vec4(p, 0.0, 1.0);
}"""

        const val FRAG = """#version 300 es
precision highp float;
uniform highp sampler2D uProf;
uniform vec2 uC;
uniform float uScale;
uniform float uH;
uniform vec3 uDrops[12];
uniform int uN;
uniform vec4 uTA[20];
uniform vec2 uTB[20];
uniform int uTN;
uniform vec3 uTint;
uniform float uInk;
uniform vec2 uR;
uniform float uT;
uniform vec4 uRing;
uniform float uChrome;
uniform float uFade;
uniform float uZoom;
uniform float uVeil;
out vec4 o;

// premultiplied: [c] light at coverage [a] over the veil (Unwind: veil 1, so alpha is always 1)
vec4 lit(vec3 c, float a) { a *= uFade; return vec4(c * uFade, a + uVeil * (1.0 - a)); }

const float PI2 = 6.2831853;

vec2 texR(int j) {
    vec4 t = texelFetch(uProf, ivec2(j, 0), 0) * 255.0;
    return vec2(t.r * 256.0 + t.g, t.b * 256.0 + t.a) / 65535.0 * 512.0;
}

// outer and inner radius at angle a (turns), and their change per turn
vec4 prof(float a) {
    float x = a * 1024.0 - 0.5;
    float i0 = floor(x);
    vec2 r0 = texR(int(mod(i0, 1024.0)));
    vec2 r1 = texR(int(mod(i0 + 1.0, 1024.0)));
    return vec4(mix(r0, r1, x - i0), (r1 - r0) * 1024.0);
}

// smooth minimum of two fields with their gradients (the blend term's own derivative cancels out)
vec3 smin(vec3 a, vec3 b, float k) {
    float h = clamp(0.5 + 0.5 * (b.x - a.x) / k, 0.0, 1.0);
    return vec3(mix(b.x, a.x, h) - k * h * (1.0 - h), mix(b.yz, a.yz, h));
}

// a cheap arithmetic hash (no sin: it is slow on the Mali)
float hash(vec2 q) {
    vec3 p3 = fract(vec3(q.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}
float vnoise(vec2 q) {
    vec2 i = floor(q), f = fract(q);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}

// distance-like field to the fluid's edge, design px (negative inside), and its exact gradient
vec3 field(vec2 p, float r, float a) {
    vec4 io = prof(a);
    float mid = 0.5 * (io.x + io.y), hw = 0.5 * (io.x - io.y);
    float dmid = 0.5 * (io.z + io.w), dhw = 0.5 * (io.z - io.w);
    vec2 ga = vec2(-p.y, p.x) / (r * r * PI2);   // how the angle (turns) changes across the wall
    float s = r >= mid ? 1.0 : -1.0;
    vec3 f = hw < 0.05 ? vec3(1000.0, 0.0, 0.0)
        : vec3(s * (r - mid) - hw, s * (p / r - dmid * ga) - dhw * ga);
    for (int i = 0; i < 12; i++) {
        if (i >= uN) break;
        vec2 q = p - uDrops[i].xy;
        float lq = max(length(q), 1e-3);
        f = smin(f, vec3(lq - uDrops[i].z, q / lq), 22.0);
    }
    // ink tendrils: a thin stroke thinning toward a round drop at its tip
    for (int i = 0; i < 20; i++) {
        if (i >= uTN) break;
        vec2 a0 = uTA[i].xy, b0 = uTA[i].zw;
        // far from this tendril's box: it cannot change anything here
        vec2 lo = min(a0, b0) - uTB[i].y - 10.0, hi = max(a0, b0) + uTB[i].y + 10.0;
        if (any(lessThan(p, lo)) || any(greaterThan(p, hi))) continue;
        vec2 ba = b0 - a0, pa = p - a0;
        float hh = clamp(dot(pa, ba) / max(dot(ba, ba), 1e-3), 0.0, 1.0);
        vec2 q = pa - ba * hh;
        float lq = max(length(q), 1e-3);
        vec3 stroke = vec3(lq - uTB[i].x * (1.0 - 0.45 * hh), q / lq);
        vec2 qt = p - b0;
        float lt = max(length(qt), 1e-3);
        stroke = smin(stroke, vec3(lt - uTB[i].y, qt / lt), 4.0);
        f = smin(f, stroke, 7.0);
    }
    return f;
}

// the light the metal sees in direction d (x right, y down, z toward the viewer)
// a soft-edged rectangular light seen in direction d: centre c, half-sizes (sx, sy), soft edge e
float softbox(vec3 d, vec3 c, float sx, float sy, float e) {
    vec3 r = normalize(cross(vec3(0.0, 1.0, 0.0), c)), u = cross(c, r);
    float f = dot(d, c);
    if (f <= 0.0) return 0.0;
    float x = abs(dot(d, r) / f), y = abs(dot(d, u) / f);
    return (1.0 - smoothstep(sx - e, sx + e, x)) * (1.0 - smoothstep(sy - e, sy + e, y));
}

// a product-photo studio for black liquid metal: a big, very strong softbox overhead (its
// reflection clips to pure white), a ring light round the camera, a weaker white bounce low in
// front, and a dark room
vec3 studio(vec3 d) {
    float top = softbox(d, normalize(vec3(0.0, -0.55, 0.84)), 1.35, 0.38, 0.12);
    float low = softbox(d, normalize(vec3(0.0, 0.62, 0.78)), 1.1, 0.12, 0.08);
    // a ring light round the lens, as ferrofluid is photographed: near the crest of every rounded
    // part (a slope of about 10°), whichever way it faces, it shows as a small crisp white ring
    float ring = smoothstep(uRing.x, uRing.y, d.z) * (1.0 - smoothstep(uRing.z, uRing.w, d.z));
    // no grey fill: dark greys are lost on a projector, the white reflections carry the shape
    return vec3(3.2 * top + 1.1 * low + 2.2 * ring + 0.012);
}

// the liquid's height over the wall at radius r, angle a (turns): a half-round across the stroke
float tubeH(float r, float a) {
    vec4 io = prof(a);
    float hw = 0.5 * (io.x - io.y);
    if (hw < 0.3) return 0.0;
    float u = (r - 0.5 * (io.x + io.y)) / hw;
    return hw * sqrt(max(1.0 - u * u, 0.0));
}

void main() {
    vec2 p = (vec2(gl_FragCoord.x, uH - gl_FragCoord.y) / uScale - uC) / uZoom;
    float r = length(p);
    if (r > uR.y || r < max(uR.x, 1.0)) { o = vec4(0.0, 0.0, 0.0, uVeil); return; }
    float a = atan(p.x, -p.y) / PI2;
    if (a < 0.0) a += 1.0;
    vec3 f = field(p, r, a);
    bool ink = uInk > 0.5;
    float d = f.x;
    if (d > (ink ? 44.0 : 12.0)) { o = vec4(0.0, 0.0, 0.0, uVeil); return; }
    // a ragged, inky edge (only where an edge is)
    if (ink && abs(d) < 10.0) d += (vnoise(p * 0.09) - 0.5) * 5.0 + (vnoise(p * 0.27) - 0.5) * 2.0;
    vec2 g = f.yz;
    float gl = max(length(g), 1e-3);
    float dist = d / gl;
    // edge softness: ink a pixel and a half; the ferrofluid's rounded lip a little more
    float cov = clamp(0.5 - dist * uScale * uZoom / (ink ? 1.5 : 2.4), 0.0, 1.0);

    if (ink) {
        if (cov <= 0.0) {
            // smoke: a faint haze drifting just outside the ink, thinning out where the stroke thins
            // (measured to the stroke's own line, so the opening has no hard edges)
            vec4 io = prof(a);
            float hw = 0.5 * (io.x - io.y);
            float rd = abs(r - 0.5 * (io.x + io.y)) - max(hw, 0.0);
            float haze = exp(-max(min(dist, rd), 0.0) / 16.0) * 0.16 * smoothstep(0.0, 12.0, hw)
                * vnoise(p * 0.02 + vec2(uT * 0.05, -uT * 0.04));
            o = lit(vec3(0.85) * haze, haze);
            return;
        }
        // the ink: white, mottled and grainy
        float body = 0.90 + 0.10 * vnoise(p * 0.04 + 11.0) - 0.06 * hash(floor(gl_FragCoord.xy));
        // dry brush: along some stretches the stroke breaks into streaks that follow the ring
        float dry = smoothstep(0.58, 0.78, vnoise(vec2(a * 9.0, 3.7)));
        if (dry > 0.0) {
            // bristle marks: uneven in spacing, broken along their length, never fully empty
            float streak = 0.5 + 0.5 * sin(r * (1.1 + 0.6 * vnoise(vec2(a * 7.0, 9.1))) + 6.0 * vnoise(vec2(a * 40.0, 1.3)));
            float broken = vnoise(vec2(a * 160.0, r * 0.15));
            body *= mix(1.0, 0.15 + 0.85 * smoothstep(0.3, 0.75, streak * (0.55 + 0.6 * broken)), dry);
        }
        o = lit(vec3(min(body * 1.04, 1.0)) * cov, cov);   // white ink, as in the film
        return;
    }
    if (cov <= 0.0) { o = vec4(0.0, 0.0, 0.0, uVeil); return; }
    vec3 n;
    if (uChrome < 0.5) {
        // ferrofluid: a round lip from the distance to the edge over the stroke's half-width w (slope
        // x / h, no crease), its tilt capped near 50° so spike flanks catch the light
        vec2 gn = g / gl;
        vec4 io = prof(a);
        float w = max(0.5 * (io.x - io.y), 6.0);
        float dd = max(dist, -w);
        float hgt = sqrt(max(-dd * (2.0 * w + dd), 0.0) + 4.0);
        n = normalize(vec3(gn * min((w + dd) / hgt * 1.05, 1.2), 1.0));
    } else {
    // chrome: a real surface: at every angle the cross-section is a half-round dome as wide as the
    // liquid there (height sqrt(w² - x²)), so a calm stroke is a round tube and each lobe tension
    // pushes out is a taller rounded mound. Its slope is measured along the radius and along the
    // ring, one pixel each way: smooth everywhere, no crease, volume all through
    float hr = (tubeH(r + 1.0, a) - tubeH(r - 1.0, a)) * 0.5;
    float da = 1.0 / (PI2 * r);
    float ht = (tubeH(r, fract(a + da)) - tubeH(r, fract(a - da + 1.0))) * 0.5;
    vec2 er = p / r, et = vec2(-p.y, p.x) / r;
    vec2 gh = hr * er + ht * et;
    float gm = length(gh);
    if (gm > 3.5) gh *= 3.5 / gm;   // the very edge: steep, not vertical
    // droplets merging in: their own round shape where they lead
    for (int i = 0; i < 12; i++) {
        if (i >= uN) break;
        vec2 q = p - uDrops[i].xy;
        float rr = uDrops[i].z, lq = length(q);
        if (lq < rr) { float hz = sqrt(rr * rr - lq * lq); gh = mix(gh, -q / max(hz, 1.0), 1.0 - smoothstep(rr * 0.6, rr, lq)); }
    }
    n = normalize(vec3(-gh, 1.0));   // x right, y down, z toward the viewer
    }
    vec3 rf = reflect(vec3(0.0, 0.0, -1.0), n);
    vec3 col = vec3(0.045) + studio(rf) * (0.45 + 0.55 * pow(1.0 - clamp(n.z, 0.0, 1.0), 5.0));
    o = lit(min(col, vec3(1.0)) * cov, cov);
}"""
    }
}
