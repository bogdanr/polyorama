// Polyorama mood engine: the shared look (content packs v5), after prelude.glsl in every engine
// shader. Packs don't call these; the engine applies them after the pack's colour.
//
// Offscreen buffers are RGBA8: they store sqrt(linear) so dark gradients keep their steps
// (linear 8-bit bands badly in the dark, where most moods live).

uniform vec3 u_look_shadow; // grade tint where it is dark
uniform vec3 u_look_high;   // grade tint where it is bright
uniform vec3 u_look_sat;    // x saturation, y exposure, z black level (linear)
uniform int u_look_on;      // 0 = "look": "none": the pack's colours go out as they are
uniform float u_look_cut;   // a colour whose brightest channel is at or under this ends black after the grade (0: only true black)

vec3 enc(vec3 c) { return sqrt(clamp(c, 0.0, 1.0)); }
vec3 dec(vec3 e) { return e * e; }

vec3 look_grade(vec3 c) {
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    c = max(mix(vec3(l), c, u_look_sat.x), 0.0);
    c *= mix(u_look_shadow, u_look_high, smoothstep(0.0, 0.5, l));
    c *= u_look_sat.y;
    // True black: the last few steps above 0 go to 0, so the panel stays dark.
    return max(c - u_look_sat.z, 0.0) / (1.0 - u_look_sat.z);
}

/** Soft shoulder from 0.7: highlights roll to white instead of clipping. */
vec3 look_tone(vec3 x) {
    x = max(x, 0.0);
    // Under 0.7 nothing changes: only a highlight pays for the exp().
    if (max(x.r, max(x.g, x.b)) < 0.7) return x;
    vec3 s = 0.7 + 0.3 * (1.0 - exp(-(x - 0.7) / 0.3));
    return mix(x, s, step(0.7, x));
}

/**
 * Linear colour -> panel value: grade, tone, sRGB, and a 1 LSB dither only where there is light.
 *
 * This runs for every pixel of the panel, and most of a mood is black. So a pixel that is known to
 * end black is given its answer at once, and only a lit one pays for the grade, the gamma and the
 * dither's two hashes (measured on an ADT-3 wall at 1280x720, 2026-12-05: a picture with 3 % of it
 * lit, 13.5 ms of look before, 0.7 ms now; one lit everywhere, 13.6 ms before, 12.7 ms now). The
 * picture is the same to the last bit: under u_look_cut the grade's "true black" step gives 0
 * whatever the tints do (MoodShaders.lookCut), and where nothing is lit the dither adds nothing.
 */
vec3 look_finish(vec3 lin, vec2 frag) {
    if (u_look_on == 0) return clamp(lin, 0.0, 1.0);
    if (max(lin.r, max(lin.g, lin.b)) <= u_look_cut) return vec3(0.0);
    vec3 c = pow(look_tone(look_grade(lin)), vec3(1.0 / 2.2));
    float m = max(c.r, max(c.g, c.b));
    if (m <= 0.5 / 255.0) return c;
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, m);
    float d = hash1(frag) + hash1(frag + 17.13) - 1.0;
    return max(c + d / 255.0 * lit, 0.0);
}
