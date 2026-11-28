package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.MaskDef
import io.github.bogdanr.polyorama.core.light.ShapeLint

/**
 * A shape pushed for a trial on *this* wall only (plan light-shapes v2, S2): `POST /api/light/shape`.
 * It is not replicated and doesn't touch the cluster's light, so a candidate can be judged on one
 * unit while the others carry on. It ends by itself after [ttlMs] (or `stop`).
 */
object ShapePreview {
    class Trial(
        val gen: Int,
        val name: String,
        val source: String,
        val fps: Int,
        val light: LightState,
        val t0Ms: Long,
        val untilMs: Long,
        /** Offscreen size vs the panel (0.25..1): to find what a shape needs. */
        val scale: Float = ShapeDraw.SCALE,
    )

    @Volatile var trial: Trial? = null
        private set
    /** Compile result of [Trial.gen] (written by the GL thread): null = not compiled yet. */
    @Volatile var compiledGen = 0
    @Volatile var error = ""
    private var gen = 0

    @Synchronized
    fun start(name: String, source: String, fps: Int, light: LightState, t0Ms: Long, ttlMs: Long, scale: Float): Trial {
        gen++
        error = ""
        return Trial(gen, name, source, fps, light, t0Ms, t0Ms + ttlMs, scale).also { trial = it }
    }

    fun stop() { trial = null }

    /** The running trial, or null once it has expired. */
    fun active(nowMs: Long): Trial? = trial?.takeIf { nowMs < it.untilMs }
}

/**
 * Animated light shapes (plan light-shapes v2): a [ShapeLint] fragment rendered into a small
 * offscreen buffer ([SCALE] of the panel: the light is soft, a quarter of the pixels is enough
 * for the Mali-G31), then stretched onto the wall with the lamp's colour, brightness, fade and
 * entrance wipe, plus a 1/255 dither so slow gradients don't band.
 *
 * A shape that fails to compile is remembered as broken and [draw] returns 0: [LightDraw] then
 * falls back to the plain glow, the wall is never left dark.
 */
class ShapeDraw(private val ctx: Context) {
    private class Prog(val id: Int, val uRes: Int, val uTime: Int, val uWall: Int, val uNoise: Int)

    private val progs = HashMap<String, Prog?>() // key -> program (null = broken)
    private var comp = 0
    private var cTex = 0
    private var cColor = 0
    private var cLevel = 0
    private var cAlpha = 0
    private var cTrans = 0
    private var cWipe = 0
    private var cRoom = 0
    private var vao = 0
    private var fbo = 0
    private var tex = 0
    private var noise = 0
    private var fw = 0
    private var fh = 0
    private var scale = SCALE
    /** Last error per shape key, for the API. */
    val errors = HashMap<String, String>()

    fun created() {
        progs.clear()
        fw = 0; fh = 0
        comp = Gl.program(VS, COMPOSITE)
        cTex = glGetUniformLocation(comp, "u_tex")
        cColor = glGetUniformLocation(comp, "u_color")
        cLevel = glGetUniformLocation(comp, "u_level")
        cAlpha = glGetUniformLocation(comp, "u_alpha")
        cTrans = glGetUniformLocation(comp, "u_trans")
        cWipe = glGetUniformLocation(comp, "u_wipe")
        cRoom = glGetUniformLocation(comp, "u_room")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenFramebuffers(1, ids, 0); fbo = ids[0]
        glGenTextures(1, ids, 0); tex = ids[0]
        glGenTextures(1, ids, 0); noise = ids[0]
        uploadNoise()
    }

    /**
     * 256x256 random bytes, REPEAT + LINEAR: `vnoise` is one fetch instead of four ALU hashes.
     * Measured on p3 (2026-10-13): ALU noise made a 5-fbm shape cost ~35 ms a frame on the G31.
     */
    private fun uploadNoise() {
        val n = NOISE_SIZE
        val rnd = java.util.Random(0x5EED)
        val buf = java.nio.ByteBuffer.allocateDirect(n * n * 4)
        repeat(n * n * 4) { buf.put(rnd.nextInt(256).toByte()) }
        buf.position(0)
        glBindTexture(GL_TEXTURE_2D, noise)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, n, n, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
    }

    /** A catalogue shape, compiled once from its asset. */
    fun forMask(def: MaskDef): String? {
        val key = "mask:${def.id}"
        if (key !in progs) {
            val src = try {
                ctx.assets.open(def.asset).use { String(it.readBytes(), Charsets.UTF_8) }
            } catch (e: Exception) {
                fail(key, "asset ${def.asset}: ${e.message}"); return null
            }
            compile(key, src)
        }
        return key.takeIf { progs[key] != null }
    }

    /** A trial shape; its compile result goes to [ShapePreview]. */
    fun forTrial(t: ShapePreview.Trial): String? {
        val key = "trial:${t.gen}"
        if (key !in progs) {
            progs.keys.filter { it.startsWith("trial:") }.forEach { k -> progs.remove(k)?.let { glDeleteProgram(it.id) } }
            val ok = compile(key, t.source)
            ShapePreview.error = if (ok) "" else errors[key].orEmpty()
            ShapePreview.compiledGen = t.gen
        }
        return key.takeIf { progs[key] != null }
    }

    /**
     * Draws shape [key] on this wall; [trans]/[wipe] are [LightDraw]'s entrance wipe. [finish]
     * waits for the GPU, so `draw_ms` measures the real cost (trials only).
     */
    fun draw(key: String, s: SceneSnap, tS: Double, w: Int, h: Int, lamp: Lamp,
             alpha: Float, trans: Int, wipe: Float, room: FloatArray, finish: Boolean): Int {
        val p = progs[key] ?: return 0
        scale = s.trial?.scale ?: SCALE
        ensureTarget(w, h)
        glDisable(GL_BLEND)
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glViewport(0, 0, fw, fh)
        glUseProgram(p.id)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, noise)
        glUniform1i(p.uNoise, 1)
        glUniform2f(p.uRes, fw.toFloat(), fh.toFloat())
        glUniform1f(p.uTime, (tS % WRAP_S).toFloat())
        glUniform2f(p.uWall, s.wall.toFloat(), maxOf(s.walls, 1).toFloat())
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        // Onto the scene's target, not the screen: on a warped or turned wall the target is the
        // upright buffer the warp puts on the panel, and a shape drawn on the screen was wiped by
        // it (owner 2026-11-28: 'Some of the shapes only show on one of the walls').
        Gl.bindTarget()

        glUseProgram(comp)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(cTex, 0)
        glUniform3f(cColor, lamp.rgb[0], lamp.rgb[1], lamp.rgb[2])
        glUniform1f(cLevel, LightState.drive(lamp.bright)) // in light, like the plain lamp
        glUniform1f(cAlpha, alpha)
        glUniform1i(cTrans, trans)
        glUniform1f(cWipe, wipe)
        glUniform2f(cRoom, room[0], room[1])
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        if (finish) glFinish()
        return 1
    }

    private fun ensureTarget(w: Int, h: Int) {
        val tw = maxOf(1, (w * scale).toInt())
        val th = maxOf(1, (h * scale).toInt())
        if (tw == fw && th == fh) return
        fw = tw; fh = th
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, fw, fh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
        val st = glCheckFramebufferStatus(GL_FRAMEBUFFER)
        if (st != GL_FRAMEBUFFER_COMPLETE) SceneStats.err("shape fbo: 0x${st.toString(16)}")
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    private fun fail(key: String, msg: String) {
        progs[key] = null
        errors[key] = msg
        SceneHost.current.log("shape $key: ${msg.lineSequence().firstOrNull().orEmpty().take(160)}")
    }

    /** Lint, then compile and link; the error log names lines of the shape's own source. */
    private fun compile(key: String, src: String): Boolean {
        val lint = ShapeLint.check(src)
        if (lint.isNotEmpty()) { fail(key, "lint: " + lint.joinToString("; ")); return false }
        val vs = shader(GL_VERTEX_SHADER, VS)
        val fs = shader(GL_FRAGMENT_SHADER, PRELUDE + src + "\n" + MAIN)
        val log = listOf(vs, fs).mapNotNull { it.second }.joinToString("\n")
        if (log.isNotEmpty()) {
            glDeleteShader(vs.first); glDeleteShader(fs.first)
            fail(key, "compile: $log"); return false
        }
        val p = glCreateProgram()
        glAttachShader(p, vs.first)
        glAttachShader(p, fs.first)
        glLinkProgram(p)
        glDeleteShader(vs.first); glDeleteShader(fs.first)
        val ok = IntArray(1).also { glGetProgramiv(p, GL_LINK_STATUS, it, 0) }
        if (ok[0] == 0) {
            val l = glGetProgramInfoLog(p)
            glDeleteProgram(p)
            fail(key, "link: $l"); return false
        }
        progs[key] = Prog(p, glGetUniformLocation(p, "u_res"), glGetUniformLocation(p, "u_time"),
            glGetUniformLocation(p, "u_wall"), glGetUniformLocation(p, "u_noise"))
        errors.remove(key)
        return true
    }

    private fun shader(type: Int, src: String): Pair<Int, String?> {
        val s = glCreateShader(type)
        glShaderSource(s, src)
        glCompileShader(s)
        val ok = IntArray(1).also { glGetShaderiv(s, GL_COMPILE_STATUS, it, 0) }
        return s to if (ok[0] == 0) glGetShaderInfoLog(s).ifEmpty { "failed" } else null
    }

    companion object {
        /** Offscreen size vs the panel: 0.5 = a quarter of the pixels. */
        const val SCALE = 0.5f
        const val NOISE_SIZE = 256
        /** `t` wraps every 6 h: keeps fp32 time precise to ~2 ms. */
        const val WRAP_S = 6 * 3600.0

        const val VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** What every shape can use (the contract in [ShapeLint]). `#line 1 1`: errors cite the shape's lines. */
        const val PRELUDE = """#version 300 es
precision highp float;
in vec2 v_uv;
out vec4 o_frag;
uniform vec2 u_res;
uniform float u_time;
uniform vec2 u_wall;
uniform sampler2D u_noise;
const float PI = 3.14159265;
const float TAU = 6.28318531;
float hash1(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
vec2 hash2(vec2 p) { float n = hash1(p); return vec2(n, hash1(p + n + 17.17)); }
float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return texture(u_noise, (i + f + 0.5) / 256.0).r;
}
vec4 rnd4(vec2 cell) { return texture(u_noise, (floor(cell) + 0.5) / 256.0); }
float fbm(vec2 p) {
    float s = 0.5 * vnoise(p);
    p = mat2(1.6, 1.2, -1.2, 1.6) * p;
    s += 0.25 * vnoise(p);
    p = mat2(1.6, 1.2, -1.2, 1.6) * p;
    s += 0.125 * vnoise(p);
    p = mat2(1.6, 1.2, -1.2, 1.6) * p;
    s += 0.0625 * vnoise(p);
    return s / 0.9375;
}
mat2 rot(float a) { float c = cos(a); float s = sin(a); return mat2(c, s, -s, c); }
float sat(float x) { return clamp(x, 0.0, 1.0); }
float frame(vec2 uv, float k) {
    vec2 e = smoothstep(vec2(0.0), vec2(k), uv) * smoothstep(vec2(0.0), vec2(k), 1.0 - uv);
    return e.x * e.y;
}
#line 1 1
"""

        const val MAIN = """
void main() {
    vec2 uv = v_uv;
    float asp = u_res.x / u_res.y;
    vec2 p = (uv - 0.5) * vec2(asp, 1.0);
    vec2 w = vec2((u_wall.x + uv.x - u_wall.y * 0.5) * asp, uv.y - 0.5);
    o_frag = vec4(clamp(shape(uv, p, w, u_time), 0.0, 1.0), 1.0);
}"""

        const val COMPOSITE = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_tex;
uniform vec3 u_color;
uniform float u_level;
uniform float u_alpha;
uniform int u_trans;
uniform float u_wipe;
uniform vec2 u_room;
out vec4 o;
void main() {
    vec3 m = texture(u_tex, v_uv).rgb;
    // LightDraw's sweep: across the whole room, this picture is [u_room.x, + u_room.y].
    float wipe = 1.0;
    if (u_trans == 1) {
        float x = u_room.x + v_uv.x * u_room.y;
        float b = max(0.08 * u_room.y, 0.01);
        float e = -b + u_wipe * (1.0 + 2.0 * b);
        wipe = 1.0 - smoothstep(e - b, e + b, x);
    }
    float a = u_level * u_alpha * wipe;
    vec3 c = u_color * m * a;
    // 1/255 dither where there is light (black stays exactly black).
    float d = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) - 0.5;
    if (max(c.r, max(c.g, c.b)) > 0.003) c += d / 255.0;
    o = vec4(c, 1.0);
}"""
    }
}
