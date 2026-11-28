package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.MaskDef
import io.github.bogdanr.polyorama.core.light.Masks
import io.github.bogdanr.polyorama.core.light.Transition

/**
 * The projector as a lamp (plan light-fixtures v3): a full-screen wash rendered *through a mask*
 * (never a bare rectangle), coloured by the light's [LightState]. Procedural masks (flood, wash,
 * panel) are computed in the shader; image masks are an ALPHA_8 field from [MaskLoader].
 * The brightness is driven in light, not in pixel values ([LightState.drive]).
 *
 * The on/off fade and the entrance transition (fade / sweep) are a property of switching: the
 * alpha, or a wipe across the whole room ([room]), ramps over `fade_ms` (0 = instant) from the
 * shared start time.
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
    private var uEdge = 0
    private var uRoom = 0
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
        uEdge = glGetUniformLocation(prog, "u_edge")
        uRoom = glGetUniformLocation(prog, "u_room")
        uMask = glGetUniformLocation(prog, "u_mask")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenTextures(1, ids, 0); tex = ids[0]
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val l = s.light ?: return 0
        val def = Masks.byId(l.mask) ?: Masks.FLOOD
        // The replicated envelope and the eased colour/brightness (plan light-fixtures v7, 5.1/5.2).
        val lamp = Lamp.current
        val fade = lamp.envelope.toDouble()
        // Fade ramps the alpha; sweep ramps a wipe across the room on the way in. Out is always a fade.
        val wiped = l.on && l.transition == Transition.SWEEP
        val alpha = if (wiped) 1.0 else fade
        val wipe = if (wiped) fade else 1.0
        val trans = if (wiped) 1 else 0
        val room = room(s)

        // An animated shape (plan light-shapes v2): a trial pushed to this wall, or a catalogue
        // shape. One that doesn't compile falls through to the plain glow below.
        val trial = s.trial
        val key = if (trial != null) shapes.forTrial(trial)
            else if (def.kind == MaskDef.Kind.SHADER) shapes.forMask(def) else null
        if (key != null) {
            shapeFps = trial?.fps ?: def.fps
            return shapes.draw(key, s, tS, w, h, lamp, alpha.toFloat(), trans, wipe.toFloat(), room, finish = trial != null)
        }
        shapeFps = 0

        val kind = when (def.id) {
            "wash" -> 1
            "panel" -> 3
            else -> if (def.kind == MaskDef.Kind.IMAGE) 4 else 0 // a broken shape: the flood
        }
        if (kind == 4) uploadMask(def, w, h)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        glUniform3f(uColor, lamp.rgb[0], lamp.rgb[1], lamp.rgb[2])
        glUniform1f(uLevel, LightState.drive(lamp.bright))
        glUniform1f(uAlpha, alpha.toFloat())
        glUniform1i(uKind, kind)
        glUniform1i(uTrans, trans)
        glUniform1f(uWipe, wipe.toFloat())
        glUniform1f(uEdge, edge() * minOf(w, h))
        glUniform2f(uRoom, room[0], room[1])
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex)
        glUniform1i(uMask, 0)
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return 1
    }

    /** This picture in the room's strip, 0..1: where it starts and how wide it is (the sweep's path). */
    private fun room(s: SceneSnap): FloatArray {
        val total = if (s.total > 0) s.total else maxOf(s.walls, 1).toDouble()
        return floatArrayOf((s.x0 / total).toFloat(), (s.span / total).toFloat())
    }

    /** The flood's soft edge in this frame's pixels: [Masks.EDGE_KEY] percent of the shorter side. */
    private fun edge(): Float {
        val pct = SceneHost.current.setting(Masks.EDGE_KEY)?.toIntOrNull() ?: Masks.EDGE_DEFAULT
        return pct.coerceIn(0, Masks.EDGE_MAX) / 100f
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
uniform float u_edge;
uniform vec2 u_room;
uniform vec2 u_res;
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
    if (u_kind == 0) {          // flood: the whole picture at full level, a soft band at its edges
        vec2 px = p * u_res;
        float e = max(u_edge, 1.0);
        // Distance inside a rectangle whose corners are rounded by the band: 0 at the frame, e inside.
        float d = -rrect(px, u_res * 0.5, u_res * 0.5, e);
        m = smoothstep(0.0, 1.0, clamp(d / e, 0.0, 1.0));
    } else if (u_kind == 1) {   // wash: a vertical gradient, brighter at the floor
        m = 0.1 + 0.9 * smoothstep(0.0, 1.0, 1.0 - p.y);
    } else if (u_kind == 3) {   // panel: a soft rounded rectangle
        m = smoothstep(0.02, -0.02, rrect(p, vec2(0.5, 0.5), vec2(0.44, 0.42), 0.12));
    } else {                    // image: the alpha field (black margins are 0)
        m = texture(u_mask, vec2(p.x, 1.0 - p.y)).r;
    }
    // Entrance: a soft edge sweeping across the whole room, from before the first wall to past the last.
    float wipe = 1.0;
    if (u_trans == 1) {
        float x = u_room.x + p.x * u_room.y;
        float b = max(0.08 * u_room.y, 0.01);
        float e = -b + u_wipe * (1.0 + 2.0 * b);
        wipe = 1.0 - smoothstep(e - b, e + b, x);
    }
    float a = m * u_level * u_alpha * wipe;
    o = vec4(u_color * a, a);
}"""
    }
}
