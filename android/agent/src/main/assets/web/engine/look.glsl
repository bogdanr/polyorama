// Polyorama mood engine: the shared look (content packs v5), after prelude.glsl in every engine
// shader. Packs don't call these; the engine applies them after the pack's colour.
//
// Offscreen buffers are RGBA8: they store sqrt(linear) so dark gradients keep their steps
// (linear 8-bit bands badly in the dark, where most moods live).

vec3 enc(vec3 c) { return sqrt(clamp(c, 0.0, 1.0)); }
vec3 dec(vec3 e) { return e * e; }

#ifdef POLY_FINAL
// The look, for a linear colour c (its definition: MoodShaders.lookColour on the projector, lookColour
// in studio/engine.js; a grade's numbers are in grades.json):
//   l = luminance(c);  c = max(mix(l, c, saturation), 0)
//   c = c * mix(shadow tint, bright tint, smoothstep(0, 0.5, l)) * exposure
//   c = max(c - black, 0) / (1 - black)        true black: the last few steps above 0 go to 0, the panel stays dark
//   c = c < 0.7 ? c : 0.7 + 0.3 * (1 - exp(-(c - 0.7) / 0.3))    a soft shoulder: highlights roll to white
//   c = pow(c, 1 / 2.2)                         the panel's value
//
// Worked out like that for every pixel of the panel it took 14.8 ms of a 35 ms frame on a Mali-G31 at
// 1280x720 (p1, 2026-12-06: the grade 2.9, the shoulder 0.6, the gamma 2.0, the dither's two hashes 6.7),
// more than most moods' own drawing. So only what must be exact is worked out here: the saturation, and
// the black level, taken off each channel where that channel meets it (black over its shadow tint and
// the exposure), so black is exactly black. The rest (tints, exposure, shoulder, gamma) is smooth, and is
// read from a small table (MoodShaders.lookLut), asked at the square root of the colour, where the
// panel's value is nearly a straight line (x^0.91): 8 bits and linear filtering lose nothing there.
uniform mediump sampler3D u_look_lut; // sqrt(colour past its black level / the most it can be) -> the panel's value
uniform vec3 u_look_at;     // x: 1 / the most the colour can be; lookup = sqrt(c * x) * y + z
uniform vec4 u_look_black;  // rgb: the black level where each channel meets it (linear), a: saturation
uniform int u_look_on;      // 0 = "look": "none": the pack's colours go out as they are
uniform float u_look_cut;   // a colour whose brightest channel is at or under this ends black (0: only true black)
uniform vec2 u_look_dither; // the dither's two numbers times the picture's size in pixels

/**
 * Linear colour -> panel value, with a dither of half a step either way; uv = 0..1 across the picture.
 *
 * This runs for every pixel of the panel, and most of a mood is black. So a pixel that is known to
 * end black is given its answer at once (MoodShaders.lookCut), and only a lit one pays for the rest.
 */
vec3 look_finish(vec3 lin, vec2 uv) {
    if (u_look_on == 0) return clamp(lin, 0.0, 1.0);
    if (max(lin.r, max(lin.g, lin.b)) <= u_look_cut) return vec3(0.0);
    float l = dot(lin, vec3(0.2126, 0.7152, 0.0722));
    vec3 c = max(mix(vec3(l), lin, u_look_black.a) - u_look_black.rgb, 0.0);
    c = texture(u_look_lut, sqrt(c * u_look_at.x) * u_look_at.y + u_look_at.z).rgb;
    // An ordered dither (the R2 sequence, fract(0.7549 x + 0.5698 y) in pixels: one dot, one fract). A
    // value that is a whole step, black above all, is not moved by half a step, so the dark stays dark
    // and still. From uv and not gl_FragCoord: reading that alone cost 1.6 ms a frame on the Mali-G31.
    return c + (fract(dot(uv, u_look_dither)) - 0.5) * 0.0039216;
}
#endif
