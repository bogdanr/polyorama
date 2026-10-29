package io.github.bogdanr.polyorama.agent.scene

/**
 * The Fantome ghost (art plan v3, H2) as a signed-distance field: one instanced quad per ghost.
 * Shared by [GhostDraw] and the Cimitir's passing ghosts ([CemeteryDraw], plan cemetery v3).
 *
 * Instance layout (8 floats): centre x, y (screen px, y down), px per ghost unit, alpha; tilt
 * (radians), phase, flip (+-1), mouth 0..1. Uniforms: `u_res`, `u_tint`, `u_scary` (0 cute .. 1
 * scary, morphs). Output is premultiplied.
 */
object GhostShader {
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
