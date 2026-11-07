package io.github.bogdanr.polyorama.agent.scene.gfx

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import kotlin.math.cos
import kotlin.math.sin

/**
 * Small 3D planets for the background (plan light-fixtures v7, 3.2): Jupiter (belts, zones,
 * turbulent edges, the Great Red Spot), Saturn (bands, rings with the Cassini division, the
 * planet's shadow on the rings and the rings' shadow on the planet), Mars (dark albedo features,
 * polar cap), Venus (bright cloud deck). Procedural on the sphere from the shared noise volume:
 * no maps in the APK, no seams, and they turn (time-lapse). Lit from the same Sun as the hero, so
 * the whole sky agrees.
 */
class Planets {
    private var prog = 0
    private var vao = 0
    private var uBody = 0
    private var uHalf = 0
    private var uKind = 0
    private var uRot = 0
    private var uL = 0
    private var uRingN = 0
    private var uT = 0
    private var uGain = 0
    private var uNoise = 0
    private val m = FloatArray(9)

    fun created() {
        prog = Gl.program(Glsl.VS_BODY, FS)
        vao = Gfx.vao()
        uBody = glGetUniformLocation(prog, "u_body")
        uHalf = glGetUniformLocation(prog, "u_half")
        uKind = glGetUniformLocation(prog, "u_kind")
        uRot = glGetUniformLocation(prog, "u_rot")
        uL = glGetUniformLocation(prog, "u_L")
        uRingN = glGetUniformLocation(prog, "u_ringN")
        uT = glGetUniformLocation(prog, "u_t")
        uGain = glGetUniformLocation(prog, "u_gain")
        uNoise = glGetUniformLocation(prog, "u_noise")
    }

    /**
     * Draws [p] centred at ([x], [y]) in this wall's px (y up). [light] = unit vector towards the
     * Sun in view space; [noise] = the [Gfx.noise3D] texture.
     */
    fun draw(p: SkyLayout.Planet, x: Float, y: Float, tS: Double, light: FloatArray, noise: Int, gain: Float) {
        val kind = p.kind.ordinal
        val spinS = when (p.kind) {
            SkyLayout.Kind.JUPITER -> 240.0; SkyLayout.Kind.SATURN -> 300.0
            SkyLayout.Kind.MARS -> 420.0; SkyLayout.Kind.VENUS -> 900.0
        }
        // view -> body: undo the axis tilt in the image plane, tip the north pole 12° towards us, spin.
        val a = -p.tilt
        val tip = -0.21
        val s = 2 * Math.PI * tS / spinS
        val rz = arrayOf(doubleArrayOf(cos(a), -sin(a), 0.0), doubleArrayOf(sin(a), cos(a), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        val rx = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(tip), -sin(tip)), doubleArrayOf(0.0, sin(tip), cos(tip)))
        val ry = arrayOf(doubleArrayOf(cos(s), 0.0, sin(s)), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(-sin(s), 0.0, cos(s)))
        val mm = mul(ry, mul(rx, rz))
        for (c in 0..2) for (r in 0..2) m[c * 3 + r] = mm[r][c].toFloat()
        // Ring plane normal in view space = the body's y axis = row 1 of (rx·rz), transposed.
        val tilt = mul(rx, rz)
        val ringN = floatArrayOf(tilt[1][0].toFloat(), tilt[1][1].toFloat(), tilt[1][2].toFloat())

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(prog)
        glUniform3f(uBody, x, y, p.r.toFloat())
        glUniform1f(uHalf, if (p.kind == SkyLayout.Kind.SATURN) 2.35f else 1.08f)
        glUniform1i(uKind, kind)
        glUniformMatrix3fv(uRot, 1, false, m, 0)
        glUniform3f(uL, light[0], light[1], light[2])
        glUniform3f(uRingN, ringN[0], ringN[1], ringN[2])
        glUniform1f(uT, (tS % 3600.0).toFloat())
        glUniform1f(uGain, gain)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_3D, noise)
        glUniform1i(uNoise, 0)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
    }

    private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>) =
        Array(3) { r -> DoubleArray(3) { c -> (0..2).sumOf { a[r][it] * b[it][c] } } }

    private companion object {
        const val FS = """#version 300 es
precision highp float;
precision highp sampler3D;
in vec2 v_p;
uniform int u_kind;          // 0 Jupiter, 1 Saturn, 2 Mars, 3 Venus
uniform mat3 u_rot;          // view -> body
uniform vec3 u_L;            // towards the Sun, view space
uniform vec3 u_ringN;        // Saturn's ring-plane normal, view space
uniform float u_t;
uniform float u_gain;
uniform sampler3D u_noise;
out vec4 o;
""" + Glsl.LIB + """
float fbm(vec3 p) { return texture(u_noise, p).r; }

/** Jupiter / Saturn: zones and belts by latitude, edges stirred by the noise. */
vec3 gasGiant(vec3 b, bool saturn) {
    float lat = asin(clamp(b.y, -1.0, 1.0));
    float turb = fbm(b * vec3(0.9, 2.5, 0.9) + vec3(0.0, 0.0, u_t * 0.0015)) - 0.5;
    float y = lat + turb * (saturn ? 0.03 : 0.035);
    vec3 col;
    if (saturn) {
        float band = 0.5 + 0.5 * sin(y * 15.0);
        col = mix(vec3(0.78, 0.68, 0.48), vec3(0.93, 0.85, 0.64), band);
        col = mix(col, vec3(0.62, 0.62, 0.58), smoothstep(1.05, 1.35, abs(lat))); // greyish poles
    } else {
        // Real belts (degrees): NEB +7..+17, SEB -7..-21, NTB +24..+30, STB -27..-32; the
        // equatorial zone and the tropical zones are bright cream, the poles a grey-brown haze.
        float yd = degrees(y);
        float belt = 0.0;
        belt += smoothstep(5.5, 8.5, yd) * smoothstep(18.5, 15.0, yd);           // NEB
        belt += smoothstep(-5.5, -8.5, yd) * smoothstep(-22.5, -19.0, yd) * 0.9; // SEB
        belt += smoothstep(22.5, 25.0, yd) * smoothstep(31.0, 28.5, yd) * 0.55;  // NTB
        belt += smoothstep(-25.5, -28.0, yd) * smoothstep(-33.5, -31.0, yd) * 0.5; // STB
        belt += smoothstep(38.0, 55.0, abs(yd)) * 0.35;                          // temperate haze
        float fine = fbm(b * vec3(3.0, 9.0, 3.0) + vec3(u_t * 0.003, 0.0, 0.0));
        col = mix(vec3(0.93, 0.87, 0.76), vec3(0.60, 0.42, 0.30), clamp(belt, 0.0, 1.0));
        col *= 0.93 + 0.14 * fine;
        // Great Red Spot: 22° S, an oval drifting with its belt.
        float lon = atan(b.x, b.z);
        vec2 d = vec2((lon - 1.2) * cos(lat) / 0.22, (lat + 0.384) / 0.09);
        float grs = smoothstep(1.0, 0.55, length(d));
        col = mix(col, vec3(0.78, 0.40, 0.27), grs);
        col = mix(col, vec3(0.70, 0.66, 0.62), smoothstep(1.15, 1.45, abs(lat)));
    }
    return col;
}

vec3 mars(vec3 b) {
    float n = fbm(b * 0.8 + 3.1);
    float n2 = fbm(b * 2.4 + 7.7);
    vec3 col = mix(vec3(0.76, 0.42, 0.24), vec3(0.40, 0.24, 0.17), smoothstep(0.48, 0.62, n * 0.7 + n2 * 0.3));
    float lat = abs(b.y);
    return mix(col, vec3(0.95, 0.94, 0.92), smoothstep(0.93, 0.96, lat + 0.02 * n2));
}

vec3 venus(vec3 b) {
    float n = fbm(b * vec3(0.7, 2.0, 0.7) + vec3(0.0, 0.0, u_t * 0.001));
    return vec3(0.96, 0.91, 0.80) * (0.92 + 0.12 * n);
}

/** Saturn's rings by radius (planet radii): C ring, B ring, Cassini division, A ring, Encke gap. */
vec4 ringAt(float rr) {
    if (rr < 1.24 || rr > 2.27) return vec4(0.0);
    float a;
    if (rr < 1.53) a = 0.18 + 0.1 * smoothstep(1.24, 1.53, rr);
    else if (rr < 1.95) a = 0.75 + 0.15 * sin(rr * 90.0) * 0.3;
    else if (rr < 2.03) a = 0.08;
    else a = 0.55 * (1.0 - 0.9 * smoothstep(0.004, 0.0, abs(rr - 2.214)));
    a *= smoothstep(1.24, 1.26, rr) * smoothstep(2.27, 2.25, rr);
    vec3 c = mix(vec3(0.78, 0.70, 0.56), vec3(0.92, 0.86, 0.72), smoothstep(1.5, 1.9, rr));
    return vec4(c, a);
}

void main() {
    float aa = fwidth(v_p.x) * 1.2;
    float r = length(v_p);
    vec3 n = sphereAt(v_p);
    vec4 planet = vec4(0.0);
    float cov = coverage(r, aa);
    if (cov > 0.0) {
        vec3 b = u_rot * n;
        vec3 alb = u_kind <= 1 ? gasGiant(b, u_kind == 1) : u_kind == 2 ? mars(b) : venus(b);
        float mu0 = dot(n, u_L);
        float mu = n.z;
        // Minnaert-style limb darkening for the cloudy ones; a soft terminator (atmosphere).
        float k = u_kind == 2 ? 0.75 : 0.9;
        float lit = pow(max(mu0, 0.0), k) * pow(max(mu, 0.02), k - 1.0) * smoothstep(-0.06, 0.08, mu0);
        // Shadow of the rings on Saturn.
        if (u_kind == 1) {
            float dn = dot(u_ringN, u_L);
            if (abs(dn) > 1e-3) {
                float t = -dot(u_ringN, n) / dn;
                if (t > 0.0) lit *= 1.0 - 0.85 * ringAt(length(n + u_L * t)).a;
            }
        }
        planet = vec4(fromSrgb(alb) * lit * 1.15, 1.0) * cov;
    }
    vec4 col = planet;
    if (u_kind == 1) {
        // Ring plane point under this pixel (orthographic view along -z).
        if (abs(u_ringN.z) > 1e-3) {
            float z = -(u_ringN.x * v_p.x + u_ringN.y * v_p.y) / u_ringN.z;
            vec3 q = vec3(v_p, z);
            vec4 ring = ringAt(length(q));
            if (ring.a > 0.0) {
                // The planet hides the ring behind it; the ring covers the planet in front.
                bool behind = cov > 0.0 && z < n.z;
                // Planet's shadow on the rings (the ring side away from the Sun).
                float d = dot(q, u_L);
                float sh = (d < 0.0 && length(q - u_L * d) < 1.0) ? 0.06 : 1.0;
                float lit = (0.35 + 0.65 * abs(dot(u_ringN, u_L))) * sh;
                vec4 rc = vec4(fromSrgb(ring.rgb) * lit, 1.0) * ring.a;
                if (!behind) col = rc + col * (1.0 - rc.a);
            }
        }
    }
    vec3 c = toSrgb(tone(col.rgb * u_gain));
    o = vec4(c * step(0.002, col.a) + dither(gl_FragCoord.xy) * col.a, col.a);
}"""
    }
}
