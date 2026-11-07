package io.github.bogdanr.polyorama.agent.scene.gfx

/**
 * Shared GLSL (plan light-fixtures v7, 1.2), concatenated into the scenes' shaders. Coordinates:
 * one wall is [WALL_W] x [WALL_H] design px, **y up**; the GL surface may be any size, NDC hides it.
 */
object Glsl {
    const val WALL_W = 1280.0f
    const val WALL_H = 720.0f

    /** Full-screen triangle strip; `v_wp` = this wall's px (y up). */
    const val VS_FULL = """#version 300 es
out vec2 v_wp;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_wp = c * vec2(1280.0, 720.0);
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""

    /**
     * A screen-space quad bounding one body (plan "BodyQuad"): per-pixel 3D work only where the
     * body is. `u_body` = centre (wall px, y up) and radius px; `u_half` = quad half size in
     * radii. `v_p` = position in body radii from the centre (y up).
     */
    const val VS_BODY = """#version 300 es
uniform vec3 u_body;
uniform float u_half;
out vec2 v_p;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
    v_p = c * u_half;
    vec2 wp = u_body.xy + v_p * u_body.z;
    gl_Position = vec4(wp / vec2(1280.0, 720.0) * 2.0 - 1.0, 0.0, 1.0);
}"""

    /** Common fragment helpers: hashing, dither, sRGB, a projector-friendly tone curve, sphere maths. */
    const val LIB = """
const float PI = 3.14159265;
const float TAU = 6.2831853;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}
float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}
/** Triangular dither of +-1 LSB: no banding in slow gradients on the 8-bit panel. */
vec3 dither(vec2 frag) { return vec3((hash12(frag) + hash12(frag + 17.13) - 1.0) / 255.0); }
float hash11(float x) { return hash12(vec2(x, x * 0.618 + 3.1)); }

vec3 toSrgb(vec3 c) { return pow(max(c, 0.0), vec3(1.0 / 2.2)); }
vec3 fromSrgb(vec3 c) { return pow(max(c, 0.0), vec3(2.2)); }

/**
 * Tone curve: linear up to 0.7 (the projector's useful range), then a soft shoulder that rolls
 * highlights towards white instead of clipping. Per channel, so very hot colours whiten, like
 * film.
 */
vec3 tone(vec3 x) {
    x = max(x, 0.0);
    vec3 s = 0.7 + 0.3 * (1.0 - exp(-(x - 0.7) / 0.3));
    return mix(x, s, step(0.7, x));
}

/**
 * Linear colour -> output (sRGB, tone curve, dither). The dither only goes where there is light:
 * on pure black it lit every other pixel at 1/255, a grey panel on the wall (plan v8, 8.1).
 */
vec3 finish(vec3 lin, vec2 frag) {
    vec3 c = toSrgb(tone(lin));
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
    return max(c + dither(frag) * lit, 0.0);
}

/** The visible hemisphere point for a disc position (radii), z towards the viewer. */
vec3 sphereAt(vec2 p) { return vec3(p, sqrt(max(1.0 - dot(p, p), 0.0))); }

/** Equirect texture coordinates (lon 0 at u = 0.5, north up) for a body-frame unit vector. */
vec2 equirect(vec3 b) {
    return vec2(atan(b.x, b.z) / TAU + 0.5, 0.5 - asin(clamp(b.y, -1.0, 1.0)) / PI);
}

/** Antialiased disc coverage at radius r (radii); aa = screen pixel in radii. */
float coverage(float r, float aa) { return clamp((1.0 - r) / aa + 0.5, 0.0, 1.0); }
"""

    /**
     * Time-lapse surface (plan v8, 8.2), after [LIB]; needs `uniform sampler3D u_noise`.
     * `boil(p, cycles)` = the noise volume's (R, G) at p, renewed once per cycle without ever
     * sliding or jumping: two copies half a cycle apart, each re-seeded while its weight is 0,
     * cross-faded with the contrast kept. One cycle = one granule's life on the wall.
     */
    const val BOIL = """
vec2 boil(vec3 p, float cycles) {
    float ph = fract(cycles), ph2 = fract(cycles + 0.5);
    float c1 = floor(cycles), c2 = floor(cycles + 0.5) + 0.5;
    vec3 o1 = vec3(hash11(c1), hash11(c1 + 7.3), hash11(c1 + 2.9)) * 8.0 + vec3(0.020, 0.0, 0.015) * ph;
    vec3 o2 = vec3(hash11(c2), hash11(c2 + 5.1), hash11(c2 + 9.7)) * 8.0 + vec3(-0.015, 0.012, 0.0) * ph2;
    vec2 a = texture(u_noise, p + o1).rg;
    vec2 b = texture(u_noise, p + o2).rg;
    float w = 1.0 - abs(2.0 * ph - 1.0);
    return 0.5 + (a * w + b * (1.0 - w) - 0.5) / sqrt(w * w + (1.0 - w) * (1.0 - w));
}
"""
}
