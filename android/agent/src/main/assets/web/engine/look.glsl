// Polyorama mood engine: the shared look (content packs v5), after prelude.glsl in every engine
// shader. Packs don't call these; the engine applies them after the pack's colour.
//
// Offscreen buffers are RGBA8: they store sqrt(linear) so dark gradients keep their steps
// (linear 8-bit bands badly in the dark, where most moods live).

uniform vec3 u_look_shadow; // grade tint where it is dark
uniform vec3 u_look_high;   // grade tint where it is bright
uniform vec3 u_look_sat;    // x saturation, y exposure, z black level (linear)
uniform int u_look_on;      // 0 = "look": "none": the pack's colours go out as they are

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
    vec3 s = 0.7 + 0.3 * (1.0 - exp(-(x - 0.7) / 0.3));
    return mix(x, s, step(0.7, x));
}

/** Linear colour -> panel value: grade, tone, sRGB, and a 1 LSB dither only where there is light. */
vec3 look_finish(vec3 lin, vec2 frag) {
    if (u_look_on == 0) return clamp(lin, 0.0, 1.0);
    vec3 c = pow(look_tone(look_grade(lin)), vec3(1.0 / 2.2));
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
    float d = hash1(frag) + hash1(frag + 17.13) - 1.0;
    return max(c + d / 255.0 * lit, 0.0);
}
