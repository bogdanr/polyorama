package io.github.bogdanr.polyorama.agent.scene.gfx

import android.content.Context
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.core.sky.Moon
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Moon as a 3D body from NASA's LRO maps (colour + elevation), lit for a phase: the Moon
 * scene's disc ([io.github.bogdanr.polyorama.agent.scene.MoonDraw]), shared with the Cimitir's
 * realistic sky (plan cemetery v3).
 *
 *  - McEwen's lunar-Lambert reflectance: Lommel-Seeliger (the regolith law: a full Moon stays
 *    bright to the limb) blended with Lambert by phase angle, as fitted to the real Moon. Near full
 *    it is almost pure Lommel-Seeliger; a crescent is mostly Lambert, so its light fades into the
 *    terminator as in a photograph instead of staying flat and stopping dead (owner, 2026-11-03:
 *    "goes from lit to black too abruptly"). The exposure follows the phase like a photographer's:
 *    the brightest lit part of the disc keeps the same level at every phase. Sub-texel roughness
 *    shadows darken the low-Sun band further, as on the real Moon.
 *  - Relief from the elevation map: per-pixel normals, plus shadows marched towards the Sun near
 *    the terminator, so crater walls throw long shadows and peaks catch light past it.
 *  - Earthshine on the night side, libration (the face nods over the month).
 *
 * [draw] draws into whatever target is bound; the caller sets the blend (premultiplied output).
 * [drawCached] keeps the disc in its own texture and only redraws it once something moved half a
 * pixel on the wall (snappy plan v1: the full disc is ~60 ms of GPU a frame at 1080p on the HY450;
 * drift moves it < 1 px/s and the orbit turns its surface ~2 px/s).
 */
class MoonBody(private val ctx: Context) {
    private var prog = 0
    private var vao = 0
    private var albedo = 0
    private var height = 0
    private val u = HashMap<String, Int>()
    private val rot = FloatArray(9)
    private var blitProg = 0
    private var uBlitOff = 0
    private var uBlitRes = 0
    private var cacheTex = 0
    private var cacheFbo = 0
    private var cacheSize = 0
    private var cacheValid = false
    private val key = DoubleArray(9)
    private var cacheX = 0
    private var cacheY = 0
    private val iv = IntArray(4)

    fun created() {
        prog = Gl.program(VS, FS)
        vao = Gfx.vao()
        albedo = Gfx.texture(ctx, "sky/moon_albedo.webp")
        height = Gfx.texture(ctx, "sky/moon_height.webp")
        for (n in listOf("u_body", "u_res", "u_half", "u_rot", "u_Lb", "u_Vb", "u_relief", "u_es", "u_gain", "u_lsw", "u_alb", "u_h")) u[n] = glGetUniformLocation(prog, n)
    }

    /**
     * As [draw] (same arguments, same blend expected), from a cached picture of the disc: redrawn
     * when the centre, the surface (libration, orbit), the terminator or the size moved by half a
     * pixel or more, or the brightness changed; otherwise copied pixel for pixel. Give it back
     * with [release].
     */
    fun drawCached(cx: Float, cy: Float, rPx: Float, resX: Float, resY: Float, half: Float,
                   angle: Double, waxing: Boolean, lonDeg: Double, latDeg: Double, gain: Float) {
        val size = kotlin.math.ceil(2.0 * half * rPx).toInt() + 4
        if (size > 4096 || size < 8) { draw(cx, cy, rPx, resX, resY, half, angle, waxing, lonDeg, latDeg, gain); return }
        val toPx = Math.PI / 180.0 * rPx // degrees of surface -> px at the disc centre
        val stale = !cacheValid || size != cacheSize ||
            kotlin.math.abs(cx - key[0]) >= 0.5 || kotlin.math.abs(cy - key[1]) >= 0.5 ||
            kotlin.math.abs(rPx - key[2]) >= 0.25 ||
            kotlin.math.abs(angle - key[3]) * toPx >= 0.5 || (if (waxing) 1.0 else 0.0) != key[4] ||
            kotlin.math.abs(lonDeg - key[5]) * toPx >= 0.5 || kotlin.math.abs(latDeg - key[6]) * toPx >= 0.5 ||
            gain.toDouble() != key[7] || half.toDouble() != key[8]
        if (stale) {
            glGetIntegerv(GL_FRAMEBUFFER_BINDING, iv, 0)
            val prevFbo = iv[0]
            if (size != cacheSize) allocCache(size)
            glGetIntegerv(GL_VIEWPORT, iv, 0)
            val blend = glIsEnabled(GL_BLEND)
            // The disc at the same sub-pixel position as on the target, so the copy lands exactly.
            cacheX = kotlin.math.floor(cx - size / 2f).toInt()
            cacheY = kotlin.math.floor(cy - size / 2f).toInt()
            glBindFramebuffer(GL_FRAMEBUFFER, cacheFbo)
            glViewport(0, 0, size, size)
            glDisable(GL_BLEND)
            glClearColor(0f, 0f, 0f, 0f)
            glClear(GL_COLOR_BUFFER_BIT)
            draw(cx - cacheX, cy - cacheY, rPx, size.toFloat(), size.toFloat(), half, angle, waxing, lonDeg, latDeg, gain)
            glBindFramebuffer(GL_FRAMEBUFFER, prevFbo)
            glViewport(iv[0], iv[1], iv[2], iv[3])
            if (blend) glEnable(GL_BLEND)
            key[0] = cx.toDouble(); key[1] = cy.toDouble(); key[2] = rPx.toDouble(); key[3] = angle
            key[4] = if (waxing) 1.0 else 0.0; key[5] = lonDeg; key[6] = latDeg; key[7] = gain.toDouble(); key[8] = half.toDouble()
            cacheValid = true
        }
        // The copy: one texel per target pixel at the cached integer offset (< 0.5 px from now).
        glUseProgram(blitProg)
        glUniform4f(uBlitOff, cacheX.toFloat(), cacheY.toFloat(), cacheSize.toFloat(), 0f)
        glUniform2f(uBlitRes, resX, resY)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, cacheTex)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
    }

    private fun allocCache(size: Int) {
        release()
        val t = IntArray(1)
        glGenTextures(1, t, 0); cacheTex = t[0]
        glBindTexture(GL_TEXTURE_2D, cacheTex)
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, size, size)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glGenFramebuffers(1, t, 0); cacheFbo = t[0]
        glBindFramebuffer(GL_FRAMEBUFFER, cacheFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, cacheTex, 0)
        cacheSize = size
        if (blitProg == 0) {
            blitProg = Gl.program(VS_BLIT, FS_BLIT)
            uBlitOff = glGetUniformLocation(blitProg, "u_off")
            uBlitRes = glGetUniformLocation(blitProg, "u_res")
        }
    }

    /** Gives the cached disc's texture back (scene stopped). GL thread. */
    fun release() {
        val live = android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT
        if (live && cacheTex != 0) glDeleteTextures(1, intArrayOf(cacheTex), 0)
        if (live && cacheFbo != 0) glDeleteFramebuffers(1, intArrayOf(cacheFbo), 0)
        cacheTex = 0; cacheFbo = 0; cacheSize = 0; cacheValid = false
    }

    /**
     * The disc centred at ([cx], [cy]) px (y up) of radius [rPx] on a [resX] x [resY] px target,
     * the quad [half] radii wide; Sun-Moon-Earth [angle] degrees, [waxing]; libration [lonDeg],
     * [latDeg]; brightness [gain].
     */
    fun draw(cx: Float, cy: Float, rPx: Float, resX: Float, resY: Float, half: Float,
             angle: Double, waxing: Boolean, lonDeg: Double, latDeg: Double, gain: Float) {
        val L = Moon.sunDir(angle, waxing)
        // view -> body = Ry(libration lon) · Rx(libration lat): the disc centre shows (lon, lat).
        val a = Math.toRadians(lonDeg); val b = Math.toRadians(latDeg)
        val ca = cos(a); val sa = sin(a); val cb = cos(b); val sb = sin(b)
        // Rows of Ry(a)·Rx(b); the view axis (0, 0, 1) lands on (lon a, lat b).
        val m = arrayOf(
            doubleArrayOf(ca, -sa * sb, sa * cb),
            doubleArrayOf(0.0, cb, sb),
            doubleArrayOf(-sa, -ca * sb, ca * cb),
        )
        for (c in 0..2) for (r in 0..2) rot[c * 3 + r] = m[r][c].toFloat()
        fun body(v: DoubleArray) = FloatArray(3) { r -> (m[r][0] * v[0] + m[r][1] * v[1] + m[r][2] * v[2]).toFloat() }
        val lb = body(L)
        val vb = body(doubleArrayOf(0.0, 0.0, 1.0))

        glUseProgram(prog)
        glUniform3f(u["u_body"]!!, cx, cy, rPx)
        glUniform2f(u["u_res"]!!, resX, resY)
        glUniform1f(u["u_half"]!!, half)
        glUniformMatrix3fv(u["u_rot"]!!, 1, false, rot, 0)
        glUniform3f(u["u_Lb"]!!, lb[0], lb[1], lb[2])
        glUniform3f(u["u_Vb"]!!, vb[0], vb[1], vb[2])
        glUniform1f(u["u_relief"]!!, RELIEF_EXAG)
        glUniform1f(u["u_es"]!!, Moon.earthshine(angle).toFloat())
        glUniform1f(u["u_gain"]!!, gain * exposure(angle).toFloat())
        glUniform1f(u["u_lsw"]!!, lsShare(angle).toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, albedo)
        glUniform1i(u["u_alb"]!!, 0)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, height)
        glUniform1i(u["u_h"]!!, 1)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glActiveTexture(GL_TEXTURE0)
    }

    private companion object {
        /** McEwen (1991) lunar-Lambert: the Lommel-Seeliger share at phase angle [g] degrees. */
        fun lsShare(g: Double): Double {
            val a = kotlin.math.abs(g)
            return (1 - 0.019 * a + 2.42e-4 * a * a - 1.46e-6 * a * a * a).coerceIn(0.0, 1.0)
        }

        /**
         * The photographer's exposure: 1 / the brightest reflectance on the visible disc (the
         * Lommel-Seeliger part peaks at 1, the Lambert part at the most sunward visible point).
         */
        fun exposure(g: Double): Double {
            val l = lsShare(g)
            val lambertPeak = cos(Math.toRadians((kotlin.math.abs(g) - 90).coerceAtLeast(0.0)))
            return 1.0 / (l + (1 - l) * lambertPeak).coerceAtLeast(0.3)
        }

        /**
         * Relief exaggeration: the map is ~10 km per texel, so true slopes are averaged away;
         * x3 brings back what a telescope shows at the terminator.
         */
        const val RELIEF_EXAG = 3.0f

        /** The cached disc's square: u_off = (x, y, size) px on a u_res target (y up). */
        const val VS_BLIT = """#version 300 es
uniform vec4 u_off;
uniform vec2 u_res;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    gl_Position = vec4((u_off.xy + c * u_off.z) / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS_BLIT = """#version 300 es
precision highp float;
uniform vec4 u_off;
uniform sampler2D u_tex;
out vec4 o;
void main() { o = texelFetch(u_tex, ivec2(gl_FragCoord.xy - u_off.xy), 0); }"""

        /** [Glsl.VS_BODY] on a target of any size: `u_body` in px of `u_res` (y up). */
        const val VS = """#version 300 es
uniform vec3 u_body;
uniform vec2 u_res;
uniform float u_half;
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
    v_p = c * u_half;
    vec2 wp = u_body.xy + v_p * u_body.z;
    gl_Position = vec4(wp / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** Must match make_sky_assets.py: metres per height step, map width in texels, Moon radius. */
    const val FS = """#version 300 es
precision highp float;
in vec2 v_p;
uniform mat3 u_rot;     // view -> body
uniform vec3 u_Lb;      // towards the Sun, body frame
uniform vec3 u_Vb;      // towards the viewer, body frame
uniform float u_relief;
uniform float u_es;
uniform float u_gain;    // brightness x the phase's exposure
uniform float u_lsw;     // the Lommel-Seeliger share of the reflectance (lunar-Lambert)
uniform sampler2D u_alb;
uniform sampler2D u_h;
out vec4 o;
""" + Glsl.LIB + """
const float RELIEF_M = 40.0;
const float TEXEL_M = 10660.0;      // 2 pi R / 1024
const float R_M = 1737400.0;
const float DU = 1.0 / 1024.0;
const float DV = 1.0 / 512.0;

/**
 * Local height in metres (exaggerated) at equirect uv. Level 0 always: the map is magnified on
 * the disc, and inside the shadow march (a branch, an early break) the implicit mip level is
 * undefined: on the Mali it read a coarse level, the march found "mountains" everywhere and the
 * whole low-Sun band below sinE 0.3 went black, ending in a hard line (owner, 2026-11-03: "goes
 * from lit to black too abruptly").
 */
float hgt(vec2 uv) { return (textureLod(u_h, uv, 0.0).r * 255.0 - 128.0) * RELIEF_M * u_relief; }

void main() {
    float aa = fwidth(v_p.x) * 1.2;
    float r = length(v_p);
    float cov = coverage(r, aa);
    if (cov <= 0.0) { o = vec4(0.0); return; }
    vec3 n = sphereAt(v_p);
    vec3 b = normalize(u_rot * n);
    vec2 uv = equirect(b);
    float mu = max(dot(b, u_Vb), 0.0);
    float sinE = dot(b, u_Lb);       // the Sun's elevation over the mean surface
    vec3 alb = fromSrgb(texture(u_alb, uv).rgb);
    // Earthshine: the Earth (near the viewer) lights the night side, faint and a little blue.
    // ~1/10 000 of the day side in reality; 0.008 keeps it a faint ghost after the tone curve
    // (0.045 showed a grey full moon at a 2-day crescent on p2).
    vec3 night = alb * u_es * 0.008 * mu * vec3(0.85, 0.92, 1.1);
    // Past the terminator the day term below is exactly 0 (its last smoothstep): only the
    // earthshine, without the relief and the shadow march (most of a crescent's disc).
    if (sinE <= -0.035) { o = vec4(finish(night * cov * u_gain, gl_FragCoord.xy) * step(0.001, cov), cov); return; }
    float clat = max(sqrt(1.0 - b.y * b.y), 0.05);
    vec3 east = normalize(vec3(b.z, 0.0, -b.x) + 1e-6);
    vec3 north = cross(b, east);

    // Normal from the elevation map (slopes in metres per metre).
    float h0 = hgt(uv);
    float se = (hgt(uv + vec2(DU / clat * 0.5, 0.0)) - hgt(uv - vec2(DU / clat * 0.5, 0.0))) / (TEXEL_M);
    float sn = (hgt(uv - vec2(0.0, DV)) - hgt(uv + vec2(0.0, DV))) / (2.0 * TEXEL_M);
    vec3 nb = normalize(b - se * east - sn * north);

    // Shadows only show where the Sun is off the line of sight (none at full phase).
    float side = smoothstep(0.9995, 0.985, dot(u_Lb, u_Vb));
    // At the limb the surface is seen edge-on, and at full phase there is no relief shading at
    // all: the relief normal there only made dark specks around the rim (p2, 2026-10-12 23:40).
    float mu0 = mix(sinE, dot(nb, u_Lb), smoothstep(0.05, 0.35, mu) * side);

    // Shadows near the terminator: march towards the Sun over the relief and the curvature.
    float shadow = 1.0;
    if (side > 0.0 && sinE > -0.08 && sinE < 0.3 && mu0 > 0.0) {
    vec3 lt = u_Lb - b * sinE;
    float ll = length(lt);
    if (ll > 1e-4) {
        lt /= ll;
        vec2 dir = vec2(dot(lt, east) / clat / 6.2831853, -dot(lt, north) / 3.14159265);
        // 2.5 .. 62.5 km. The march went on to 250 km, and on the Mali those far samples shaded the
        // whole band below sinE 0.3 black, ending in a hard line at the branch's edge (the
        // crescent "goes from lit to black too abruptly", owner 2026-11-03; measured on p3: with
        // 5 steps the light fades into the terminator, crater shadows kept). Past ~60 km the
        // curvature hides real lunar relief anyway.
        for (int k = 1; k <= 5; k++) {
            float dm = float(k * k) * 2500.0;
            vec2 q = uv + dir * (dm / R_M);
            float rise = dm * sinE / max(ll, 0.05) + dm * dm / (2.0 * R_M);
            float over = hgt(q) - h0 - rise;
            shadow = min(shadow, clamp(1.0 - over / (250.0 + dm * 0.004), 0.0, 1.0));
            if (shadow <= 0.0) break;                       // fully shadowed: nothing left to find
        }
    }
    shadow = mix(1.0, shadow, side * smoothstep(0.0, 0.08, mu));
    }

    // Lunar-Lambert: Lommel-Seeliger (normalized so the full disc centre = albedo) + Lambert.
    float m0 = max(mu0, 0.0);
    float ls = u_lsw * 2.0 * m0 / (m0 + max(mu, 0.02)) + (1.0 - u_lsw) * m0;
    // Roughness below a texel (Hapke's macroscopic roughness): where the Sun is low, ever more of
    // the ground lies in tiny shadows, so the light fades through a twilight band into the
    // terminator, crater rims facing the Sun staying lit (their relief normal). Hidden at full
    // phase (opposition: the shadows sit behind what they shade), hence the Lambert share.
    ls *= mix(1.0, 1.0 - exp(-m0 / 0.15), 1.0 - u_lsw);
    ls *= mix(1.0, smoothstep(-0.02, 0.03, mu0), side);
    // Peaks past the terminator catch light only just beyond it (a few degrees): the x3 relief
    // otherwise lit hundreds of sparkles deep in the night side (seen on p2, 2026-10-12).
    ls *= smoothstep(-0.035, 0.01, sinE);
    // 1.6 (was 2.1): the highlands blew out to flat white on the wall.
    vec3 day = alb * ls * shadow * 1.6;
    vec3 col = (day + night) * cov;
    o = vec4(finish(col * u_gain, gl_FragCoord.xy) * step(0.001, cov), cov);
}"""
    }
}
