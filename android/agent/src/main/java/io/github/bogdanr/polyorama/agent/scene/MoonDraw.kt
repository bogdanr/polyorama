package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.gfx.FrameFade
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.agent.scene.gfx.Glsl
import io.github.bogdanr.polyorama.agent.scene.gfx.Planets
import io.github.bogdanr.polyorama.agent.scene.gfx.StarField
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.Moon
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import kotlin.math.cos
import kotlin.math.sin

/**
 * Light Studio "Luna & cerul" (plan light-fixtures v7, replaces "Planete"): the Moon as a 3D
 * body from NASA's LRO maps (colour + elevation), in tonight's phase or a chosen one.
 *
 *  - Lommel-Seeliger reflectance (the real regolith law: a full Moon stays bright to the limb, the
 *    terminator is sharp), not Lambert.
 *  - Relief from the elevation map: per-pixel normals, plus shadows marched towards the Sun near
 *    the terminator, so crater walls throw long shadows and peaks catch light past it.
 *  - Earthshine on the night side, libration (the face nods over the month).
 *  - Stars at infinity and small 3D planets on the other walls, lit by the same Sun; an optional
 *    slow camera drift moves the Moon more than the planets and the stars not at all (parallax).
 */
class MoonDraw(private val ctx: Context) : SceneDraw {
    private val def = Scenes.MOON
    private val stars = StarField()
    private val frame = FrameFade()
    private val planets = Planets()
    private var prog = 0
    private var vao = 0
    private var albedo = 0
    private var height = 0
    private var noise = 0
    private val u = HashMap<String, Int>()
    private val rot = FloatArray(9)

    override fun created() {
        stars.created()
        frame.created()
        planets.created()
        prog = Gl.program(Glsl.VS_BODY, FS)
        vao = Gfx.vao()
        albedo = Gfx.texture(ctx, "sky/moon_albedo.webp")
        height = Gfx.texture(ctx, "sky/moon_height.webp")
        noise = Gfx.noise3D()
        for (n in listOf("u_body", "u_half", "u_rot", "u_Lb", "u_Vb", "u_relief", "u_es", "u_gain", "u_alb", "u_h")) u[n] = glGetUniformLocation(prog, n)
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val now = System.currentTimeMillis()
        val real = Moon.phase(now)
        val fixed = Moon.fixedAngle(def.option(p, "phase"))
        val angle = fixed ?: real.angleDeg
        val waxing = if (fixed != null) true else real.waxing
        val L = Moon.sunDir(angle, waxing)
        val lib = Moon.libration(now)
        val rPx = SkyLayout.heroRadius(def.option(p, "size"), 0.89) * s.heroFit // clear of the frame fade
        val motion = def.option(p, "motion")
        val drift = motion != "still"
        // Orbiter view (plan v8, 8.4, the default): the Moon turns under a fixed Sun, so craters
        // move through the terminator. "Tonight" keeps the real pose.
        val orbit = if (motion == "orbit" && fixed != null) 360.0 * (tS % ORBIT_S) / ORBIT_S else 0.0
        val density = when (def.option(p, "stars")) { "off" -> 0f; "many" -> 1f; else -> 0.45f }
        val left = s.left(SkyLayout.W)

        // As a lamp: eased brightness x the replicated fade in/out (plan light-fixtures v7, 5.1/5.2).
        val gain = if (s.light != null) Lamp.current.level.toDouble() else 1.0

        val (mx, my) = if (drift) SkyLayout.drift(tS, 1.0) else Pair(0.0, 0.0)
        val cx = (s.hero * SkyLayout.W - left + mx).toFloat()
        val cy = (SkyLayout.HERO_Y + my).toFloat()

        // Stars, with the Moon's small glow (scaled by how much of it is lit).
        val lit = ((1 + cos(Math.toRadians(angle))) / 2).toFloat()
        val glow = 0.018f * lit
        stars.draw(left.toFloat(), density, 0f, 0f, cx, cy, rPx.toFloat(), floatArrayOf(glow * 0.9f, glow * 0.93f, glow), gain.toFloat())
        var count = 0

        if (def.option(p, "planets") == "on") {
            val (px, py) = if (drift) SkyLayout.drift(tS, 0.35) else Pair(0.0, 0.0)
            for (pl in SkyLayout.planets(kotlin.math.ceil(s.total - 1e-9).toInt())) {
                val x = pl.x - left + px
                val reach = pl.r * 2.4
                if (x + reach < 0 || x - reach > s.span * SkyLayout.W) continue
                val pL = SkyLayout.planetLight(pl.kind, L[0].toDouble())
                val lf = floatArrayOf(pL[0].toFloat(), pL[1].toFloat(), pL[2].toFloat())
                planets.draw(pl, x.toFloat(), (pl.y + py).toFloat(), tS, lf, noise, gain.toFloat() * 0.9f)
                count++
            }
        }

        val half = 1.03f
        if (cx + half * rPx < 0 || cx - half * rPx > SkyLayout.W) { frame.draw(); return count }
        // view -> body = Ry(libration lon) · Rx(libration lat): the disc centre shows (lon, lat).
        val a = Math.toRadians(lib.lonDeg + orbit); val b = Math.toRadians(lib.latDeg)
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

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(prog)
        glUniform3f(u["u_body"]!!, cx, cy, rPx.toFloat())
        glUniform1f(u["u_half"]!!, half)
        glUniformMatrix3fv(u["u_rot"]!!, 1, false, rot, 0)
        glUniform3f(u["u_Lb"]!!, lb[0], lb[1], lb[2])
        glUniform3f(u["u_Vb"]!!, vb[0], vb[1], vb[2])
        glUniform1f(u["u_relief"]!!, RELIEF_EXAG)
        glUniform1f(u["u_es"]!!, Moon.earthshine(angle).toFloat())
        glUniform1f(u["u_gain"]!!, gain.toFloat())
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
        glDisable(GL_BLEND)
        frame.draw()
        return count + 1
    }

    private companion object {
        /**
         * Relief exaggeration: the map is ~10 km per texel, so true slopes are averaged away;
         * x3 brings back what a telescope shows at the terminator.
         */
        const val RELIEF_EXAG = 3.0f

        /** One turn of the orbiter view: ~1.5 px/s at the centre of a wall-high Moon, visibly alive. */
        const val ORBIT_S = 1440.0

        /** Must match make_sky_assets.py: metres per height step, map width in texels, Moon radius. */
        const val FS = """#version 300 es
precision highp float;
in vec2 v_p;
uniform mat3 u_rot;     // view -> body
uniform vec3 u_Lb;      // towards the Sun, body frame
uniform vec3 u_Vb;      // towards the viewer, body frame
uniform float u_relief;
uniform float u_es;
uniform float u_gain;
uniform sampler2D u_alb;
uniform sampler2D u_h;
out vec4 o;
""" + Glsl.LIB + """
const float RELIEF_M = 40.0;
const float TEXEL_M = 10660.0;      // 2 pi R / 1024
const float R_M = 1737400.0;
const float DU = 1.0 / 1024.0;
const float DV = 1.0 / 512.0;

/** Local height in metres (exaggerated) at equirect uv. */
float hgt(vec2 uv) { return (texture(u_h, uv).r * 255.0 - 128.0) * RELIEF_M * u_relief; }

void main() {
    float aa = fwidth(v_p.x) * 1.2;
    float r = length(v_p);
    float cov = coverage(r, aa);
    if (cov <= 0.0) { o = vec4(0.0); return; }
    vec3 n = sphereAt(v_p);
    vec3 b = normalize(u_rot * n);
    vec2 uv = equirect(b);
    float clat = max(sqrt(1.0 - b.y * b.y), 0.05);
    vec3 east = normalize(vec3(b.z, 0.0, -b.x) + 1e-6);
    vec3 north = cross(b, east);

    // Normal from the elevation map (slopes in metres per metre).
    float h0 = hgt(uv);
    float se = (hgt(uv + vec2(DU / clat * 0.5, 0.0)) - hgt(uv - vec2(DU / clat * 0.5, 0.0))) / (TEXEL_M);
    float sn = (hgt(uv - vec2(0.0, DV)) - hgt(uv + vec2(0.0, DV))) / (2.0 * TEXEL_M);
    vec3 nb = normalize(b - se * east - sn * north);

    float mu = max(dot(b, u_Vb), 0.0);
    float sinE = dot(b, u_Lb);       // the Sun's elevation over the mean surface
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
            for (int k = 1; k <= 10; k++) {
                float dm = float(k * k) * 2500.0;              // 2.5 .. 250 km
                vec2 q = uv + dir * (dm / R_M);
                float rise = dm * sinE / max(ll, 0.05) + dm * dm / (2.0 * R_M);
                float over = hgt(q) - h0 - rise;
                shadow = min(shadow, clamp(1.0 - over / (250.0 + dm * 0.004), 0.0, 1.0));
            }
        }
        shadow = mix(1.0, shadow, side * smoothstep(0.0, 0.08, mu));
    }

    vec3 alb = fromSrgb(texture(u_alb, uv).rgb);
    // Lommel-Seeliger with a gentle opposition lift; normalized so the full disc centre = albedo.
    float ls = mu0 > 0.0 ? 2.0 * mu0 / (mu0 + max(mu, 0.02)) : 0.0;
    ls *= mix(1.0, smoothstep(-0.02, 0.03, mu0), side);
    // Peaks past the terminator catch light only just beyond it (a few degrees): the x3 relief
    // otherwise lit hundreds of sparkles deep in the night side (seen on p2, 2026-10-12).
    ls *= smoothstep(-0.035, 0.01, sinE);
    // 1.6 (was 2.1): the highlands blew out to flat white on the wall.
    vec3 day = alb * ls * shadow * 1.6;
    // Earthshine: the Earth (near the viewer) lights the night side, faint and a little blue.
    // ~1/10 000 of the day side in reality; 0.008 keeps it a faint ghost after the tone curve
    // (0.045 showed a grey full moon at a 2-day crescent on p2).
    vec3 night = alb * u_es * 0.008 * mu * vec3(0.85, 0.92, 1.1);
    vec3 col = (day + night) * cov;
    o = vec4(finish(col * u_gain, gl_FragCoord.xy) * step(0.001, cov), cov);
}"""
    }
}
