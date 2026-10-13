package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.MaskDef
import io.github.bogdanr.polyorama.core.light.Masks
import io.github.bogdanr.polyorama.core.light.Transition

/**
 * The projector as a lamp (plan light-fixtures v3): a full-screen wash rendered *through a mask*
 * (never a bare rectangle), coloured by the light's [LightState]. Procedural masks (glow, wash,
 * beam, panel) are computed in the shader; image masks are an ALPHA_8 field from [MaskLoader].
 *
 * The on/off fade and the entrance transition (fade / sweep / wave) are a property of switching:
 * the alpha or a directional wipe ramps over `fade_ms` (0 = instant) from the shared start time.
 * Cheap on this SoC: one full-screen quad, no per-object work.
 */
class LightDraw(private val ctx: Context) : SceneDraw {
    private var prog = 0
    private var vao = 0
    private var uRes = 0
    private var uColor = 0
    private var uLevel = 0
    private var uAlpha = 0
    private var uKind = 0
    private var uTrans = 0
    private var uWipe = 0
    private var uMask = 0
    private var tex = 0
    private var texFor = ""
    val shapes = ShapeDraw(ctx)

    /** Frame rate the last drawn light needs while settled: an animated shape's own, else 0. */
    var shapeFps = 0
        private set

    override fun created() {
        shapes.created()
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uColor = glGetUniformLocation(prog, "u_color")
        uLevel = glGetUniformLocation(prog, "u_level")
        uAlpha = glGetUniformLocation(prog, "u_alpha")
        uKind = glGetUniformLocation(prog, "u_kind")
        uTrans = glGetUniformLocation(prog, "u_trans")
        uWipe = glGetUniformLocation(prog, "u_wipe")
        uMask = glGetUniformLocation(prog, "u_mask")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenTextures(1, ids, 0); tex = ids[0]
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val l = s.light ?: return 0
        val def = Masks.byId(l.mask) ?: Masks.GLOW
        // The replicated envelope and the eased colour/brightness (plan light-fixtures v7, 5.1/5.2).
        val lamp = Lamp.current
        val fade = lamp.envelope.toDouble()
        // Fade ramps the alpha; sweep/wave ramp a directional wipe on the way in. Out is always a fade.
        val wiped = l.on && l.transition != Transition.FADE
        val alpha = if (wiped) 1.0 else fade
        val wipe = if (wiped) fade else 1.0
        val trans = if (!wiped) 0 else if (l.transition == Transition.SWEEP) 1 else 2

        // An animated shape (plan light-shapes v2): a trial pushed to this wall, or a catalogue
        // shape. One that doesn't compile falls through to the plain glow below.
        val trial = s.trial
        val key = if (trial != null) shapes.forTrial(trial)
            else if (def.kind == MaskDef.Kind.SHADER) shapes.forMask(def) else null
        if (key != null) {
            shapeFps = trial?.fps ?: def.fps
            return shapes.draw(key, s, tS, w, h, lamp, alpha.toFloat(), trans, wipe.toFloat(), finish = trial != null)
        }
        shapeFps = 0

        val kind = when (def.id) {
            "wash" -> 1
            "beam" -> 2
            "panel" -> 3
            else -> if (def.kind == MaskDef.Kind.IMAGE) 4 else 0 // a broken shape: the glow
        }
        if (kind == 4) uploadMask(def, w, h)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        glUniform3f(uColor, lamp.rgb[0], lamp.rgb[1], lamp.rgb[2])
        glUniform1f(uLevel, lamp.bright)
        glUniform1f(uAlpha, alpha.toFloat())
        glUniform1i(uKind, kind)
        glUniform1i(uTrans, trans)
        glUniform1f(uWipe, wipe.toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(uMask, 0)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return 1
    }

    /** Upload the panel-sized ALPHA_8 field as a single-channel (R8) texture, once per mask. */
    private fun uploadMask(def: MaskDef, w: Int, h: Int) {
        if (texFor == def.id) return
        val buf = MaskLoader.load(ctx, def, w, h) ?: return
        glBindTexture(GL_TEXTURE_2D, tex)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, w, h, 0, GL_RED, GL_UNSIGNED_BYTE, buf)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        texFor = def.id
    }

    private companion object {
        const val VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform vec3 u_color;
uniform float u_level;
uniform float u_alpha;
uniform int u_kind;
uniform int u_trans;
uniform float u_wipe;
uniform sampler2D u_mask;
out vec4 o;

float ell(vec2 p, vec2 c, vec2 r) { return length((p - c) / r); }
float rrect(vec2 p, vec2 c, vec2 h, float r) {
    vec2 q = abs(p - c) - h + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
void main() {
    vec2 p = v_uv;
    float m;
    if (u_kind == 0) {          // glow: a soft ellipse, the default pool of light
        m = pow(smoothstep(1.0, 0.0, ell(p, vec2(0.5, 0.5), vec2(0.42, 0.42))), 1.4);
    } else if (u_kind == 1) {   // wash: a vertical gradient, brighter at the floor
        m = 0.1 + 0.9 * smoothstep(0.0, 1.0, 1.0 - p.y);
    } else if (u_kind == 2) {   // beam: light entering from the top-left corner
        m = smoothstep(0.0, 1.4, p.x * 0.7 + (1.0 - p.y) * 0.7);
    } else if (u_kind == 3) {   // panel: a soft rounded rectangle
        m = smoothstep(0.02, -0.02, rrect(p, vec2(0.5, 0.5), vec2(0.44, 0.42), 0.12));
    } else {                    // image: the alpha field (black margins are 0)
        m = texture(u_mask, vec2(p.x, 1.0 - p.y)).r;
    }
    // Entrance transition: a soft directional wipe (sweep across, wave with a gentle ripple).
    float wipe = 1.0;
    if (u_trans == 1) wipe = 1.0 - smoothstep(u_wipe - 0.06, u_wipe + 0.06, p.x);
    else if (u_trans == 2) {
        float x = p.x + 0.12 * sin(p.y * 12.0);
        wipe = 1.0 - smoothstep(u_wipe - 0.08, u_wipe + 0.08, x);
    }
    float a = m * u_level * u_alpha * wipe;
    o = vec4(u_color * a, a);
}"""
    }
}
