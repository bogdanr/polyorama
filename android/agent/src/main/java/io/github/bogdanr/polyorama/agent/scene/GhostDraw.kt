package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.scene.GhostPose
import io.github.bogdanr.polyorama.core.scene.GhostSynth
import io.github.bogdanr.polyorama.core.scene.Ghosts
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Halloween H2 "Fantome" (art plan v3): translucent ghosts with crisp edges on pure black,
 * drifting through the room from wall to wall. Positions come from [Ghosts] (core, f(seed, i, t));
 * each ghost is one instanced quad whose shape is a signed-distance field in the fragment
 * shader. Only the few ghost quads are shaded, the rest of the frame stays black and free.
 *
 * Two styles (owner 2026-10-12): "cute" (round head, soft hem, oval eyes) and "scary" (taller,
 * thinner, ragged hem, trailing arms, slanted glowing eyes, a long gaping mouth, a rare flicker).
 * The shader morphs between them, so switching the style is a ~1.5 s transformation.
 *
 * Edges: head, body and arms are joined with a smooth union (no notch where they meet) and
 * antialiased over ~1.5 screen pixels from the true gradient of the distance field.
 *
 * Settings ease in locally (~1.5 s): a new ghost fades in, a removed one fades out, boldness,
 * brightness and style glide. The poses themselves never jump.
 */
class GhostDraw : SceneDraw {
    private val def = Scenes.GHOSTS
    private val max = Ghosts.MAX_POPULATION + 1 // + the pass ghost
    private val inst = ByteBuffer.allocateDirect(max * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var uRes = 0
    private var uTint = 0
    private var uScary = 0

    private val presence = DoubleArray(Ghosts.MAX_POPULATION)
    private var bold = -1.0
    private var bright = -1.0
    private var scary = -1.0
    private var lastT = Double.NaN

    override fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uTint = glGetUniformLocation(prog, "u_tint")
        uScary = glGetUniformLocation(prog, "u_scary")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, max * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE, 0)
        glVertexAttribDivisor(0, 1)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE, 16)
        glVertexAttribDivisor(1, 1)
        glBindVertexArray(0)
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val count = def.option(p, "count").toInt()
        val boldT = if (def.option(p, "boldness") == "curious") 1.0 else 0.0
        val brightT = when (def.option(p, "brightness")) { "low" -> 0.55; "high" -> 1.0; else -> 0.8 }
        val passes = def.settings[def.index("passes")].options.indexOf(def.option(p, "passes"))
        val scaryT = if (def.option(p, "style") == "scary") 1.0 else 0.0
        val style = if (scaryT > 0.5) GhostSynth.SCARY else GhostSynth.CUTE

        // The room's world strip (room plan v7): this picture's left edge and the strip's width.
        val worldW = s.worldW(Ghosts.WALL_W)
        val left = s.left(Ghosts.WALL_W)
        val sliceW = s.span * Ghosts.WALL_W
        // "count" is per wall: the room holds enough ghosts for that many on each wall.
        val population = Ghosts.population(count, worldW)

        // Local easing of the settings (first frame: jump straight to them).
        val dt = if (lastT.isNaN()) 1e9 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val k = min(1.0, dt / EASE_S)
        for (i in presence.indices) presence[i] += ((if (i < population) 1.0 else 0.0) - presence[i]) * k
        bold = if (bold < 0) boldT else bold + (boldT - bold) * k
        bright = if (bright < 0) brightT else bright + (brightT - bright) * k
        scary = if (scary < 0) scaryT else scary + (scaryT - scary) * k

        val poses = ArrayList<GhostPose>(max)
        for (i in presence.indices) {
            if (presence[i] < 0.002) continue
            val g = Ghosts.ghost(s.seed, i, tS, worldW, bold)
            poses += g.copy(alpha = g.alpha * presence[i])
        }
        // The pass ghost's mouth follows its voice (same timeline as SceneAudio, even when muted).
        Ghosts.pass(s.seed, passes, tS, worldW, style)?.let { poses += it }
        // This wall's slice only; far (small) ghosts first so near ones cover them.
        val mine = poses.filter { it.alpha > 0.002 && it.x > left - SLACK && it.x < left + sliceW + SLACK }.sortedBy { it.size }
        if (mine.isEmpty()) return 0

        val sx = (w / sliceW).toFloat()
        val sy = h / Ghosts.WALL_H.toFloat()
        inst.clear()
        for (g in mine) {
            inst.put(((g.x - left) * sx).toFloat()).put((g.y * sy).toFloat()).put((g.size * sx).toFloat()).put((g.alpha * bright).toFloat())
            inst.put(g.tilt.toFloat()).put((g.phase % PHASE_WRAP).toFloat()).put(g.flip.toFloat()).put(g.mouth.toFloat())
        }
        inst.flip()

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied: faces darken what is behind
        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        val sc = scary.toFloat()
        glUniform3f(uTint, 0.80f - 0.08f * sc, 0.92f + 0.04f * sc, 1.0f - 0.12f * sc) // scary: a colder, greener grey
        glUniform1f(uScary, sc)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, inst.limit() * 4, inst, GL_STREAM_DRAW) // orphan, like the probe
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, mine.size)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return mine.size
    }

    private companion object {
        const val STRIDE = 8 * 4
        const val EASE_S = 1.5
        /** Half the widest ghost quad (pass ghost, 0.85 units x 270 px) plus tilt. */
        const val SLACK = 320.0
        /** Keeps the wave phase small for float precision; wraps (a tiny hem jump) every few hours. */
        const val PHASE_WRAP = 16384.0

        const val VS = """#version 300 es
layout(location = 0) in vec4 a_g; // centre x, y (px, y down), px per ghost unit, alpha
layout(location = 1) in vec4 a_h; // tilt (rad), phase, flip (+-1), mouth 0..1
uniform vec2 u_res;
out vec2 v_p;
out float v_a;
out vec2 v_ph;
out float v_upp;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vec2 p = mix(vec2(-0.85, -1.45), vec2(0.85, 0.6), c); // ghost units, y up, head centre at 0
    v_p = p;
    v_a = a_g.w;
    v_ph = a_h.yw;
    v_upp = 1.0 / a_g.z; // ghost units per screen pixel
    vec2 q = vec2(p.x * a_h.z, p.y);
    float s = sin(a_h.x), co = cos(a_h.x);
    q = vec2(co * q.x - s * q.y, s * q.x + co * q.y);
    vec2 px = a_g.xy + vec2(q.x, -q.y) * a_g.z;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in vec2 v_p;
in float v_a;
in vec2 v_ph;
in float v_upp;
uniform vec3 u_tint;
uniform float u_scary;
out vec4 o;

float ell(vec2 p, vec2 c, vec2 r) { return (length((p - c) / r) - 1.0) * min(r.x, r.y); }
float smin(float a, float b, float k) { float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0); return mix(b, a, h) - k * h * (1.0 - h); }
// Tapered capsule from a (radius ra) to b (radius rb).
float seg(vec2 p, vec2 a, vec2 b, float ra, float rb) {
    vec2 pa = p - a, ba = b - a;
    float h = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0);
    return length(pa - ba * h) - mix(ra, rb, h);
}
vec2 rot(vec2 p, float a) { float s = sin(a), c = cos(a); return vec2(c * p.x - s * p.y, s * p.x + c * p.y); }
// Antialiasing width: the field's true gradient (not fwidth's 2x2 L1 blocks), at least ~0.7 px.
float aaw(float d) { return max(length(vec2(dFdx(d), dFdy(d))), 0.7 * v_upp); }

void main() {
    vec2 p = v_p;
    float ph = v_ph.x;
    float S = u_scary;

    // Body: widens and sways towards the hem; cute = soft waves, scary = longer, ragged tatters.
    // The body's flat top (y = 0) stays well inside the head, so its corners never reach the
    // outline: the side meets the head in a concave crease that the smooth union rounds off.
    // Sway and ripple fade out near the neck for the same reason.
    float yy = clamp(-p.y, 0.0, 1.5);
    float nk = smoothstep(0.15, 0.55, yy);
    float xo = (0.07 + 0.03 * S) * yy * sin(yy * 3.0 - ph * 1.3) * nk;
    // Top corners at least the union radius (0.14) inside the head outline, or they push a bump.
    float hw = mix(0.16, 0.125, S) + mix(0.29, 0.205, S) * yy + 0.025 * sin(yy * 7.0 - ph * 2.1) * nk;
    float cuteHem = -0.86 - 0.08 * sin(p.x * 15.0 + ph * 3.0) - 0.04 * sin(p.x * 7.0 - ph * 1.7);
    float rag = abs(sin(p.x * 9.0 + ph * 1.1 + 0.6 * sin(p.x * 4.0 - ph)));
    float scaryHem = -1.02 - 0.22 * (1.0 - rag) - 0.04 * sin(p.x * 23.0 - ph * 2.3);
    float body = max(abs(p.x - xo) - hw, max(mix(cuteHem, scaryHem, S) - p.y, p.y));
    // Head: a circle (cute) or a taller skull-like oval (scary), melted smoothly into the body.
    float head = mix(length(p) - 0.32, ell(p, vec2(0.0, 0.03), vec2(0.27, 0.34)), S);
    float d = smin(head, body, 0.14);
    // Scary: two arms trailing down and out, swaying.
    float sw = 0.05 * sin(ph * 1.4);
    // They start inside the body and join with a wide union (no notch at the shoulder); the tips
    // stay a few pixels thick so they never break up into aliased threads.
    float arms = min(seg(p, vec2(-0.08, -0.25), vec2(-0.55, -0.64 + sw), 0.09, 0.03),
                     seg(p, vec2(0.08, -0.25), vec2(0.52, -0.74 - sw), 0.09, 0.03));
    d = smin(d, arms + (1.0 - S) * 0.6, 0.12);
    float aa = aaw(d);
    float inside = 1.0 - smoothstep(-aa, aa, d);

    // Crisp: an opaque-ish head fading to a thin hem, a bright rim, a tight halo (no haze).
    float fade = smoothstep(0.0, mix(0.9, 1.2, S), yy);
    float fill = mix(mix(0.70, 0.55, S), 0.12, fade) * inside;
    float rw = max(0.035, 2.5 * aa);
    float rim = (1.0 - smoothstep(0.0, rw, -d)) * inside * mix(0.5, 0.7, S) * (1.0 - 0.6 * fade);
    float halo = 0.20 * exp(-max(d, 0.0) * 45.0) * (1.0 - inside) * (1.0 - smoothstep(0.1, 0.8, yy));

    // Face. Cute: oval eyes, a small round mouth. Scary: slanted eyes, a long wobbling gape.
    float m = v_ph.y;
    float cuteEyes = min(ell(p, vec2(-0.115, 0.03), vec2(0.055, 0.085)), ell(p, vec2(0.115, 0.03), vec2(0.055, 0.085)));
    float scaryEyes = min(ell(rot(p - vec2(-0.105, 0.06), 0.45), vec2(0.0), vec2(0.085, 0.04)),
                          ell(rot(p - vec2(0.105, 0.06), -0.45), vec2(0.0), vec2(0.085, 0.04)));
    float cuteMouth = ell(p, vec2(0.0, -0.13 - 0.03 * m), vec2(0.04 + 0.03 * m, 0.04 + 0.09 * m));
    vec2 mp = p - vec2(0.012 * sin(p.y * 28.0 + ph * 2.0), -0.20 - 0.04 * m);
    float scaryMouth = ell(mp, vec2(0.0), vec2(0.045 + 0.03 * m, 0.11 + 0.10 * m));
    float eyes = mix(cuteEyes, scaryEyes, S);
    float f = min(eyes, mix(cuteMouth, scaryMouth, S));
    float fa = aaw(f);
    float face = 1.0 - smoothstep(-fa, fa, f);
    // Scary eyes: a faint cold glow deep inside, slowly breathing.
    float eyeIn = 1.0 - smoothstep(-fa, fa, eyes);
    float glow = S * eyeIn * inside * (0.28 + 0.12 * sin(ph * 0.7));

    // Scary: a rare, short dip in brightness (a few per minute, far below 3 flashes/s).
    float flick = 1.0 - 0.15 * S * step(0.97, fract(sin(floor(ph * 8.0) * 12.9898) * 43758.5453));

    float cover = clamp(fill + rim, 0.0, 1.0);
    vec3 col = u_tint * (cover * (1.0 - face) + halo) + vec3(0.70, 1.0, 0.82) * glow;
    float a = v_a * flick;
    o = vec4(col * a, cover * a);
}"""
    }
}
