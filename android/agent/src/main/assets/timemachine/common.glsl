// Time machine (plan time-machine v1): what every pass starts with. The wall (TimeMachineDraw) and
// the preview tool (tools/timemachine/preview.py) put the same text in front of each pass:
//   #version 300 es / precision highp / this file / the pass.
// Colours are linear light; finish() makes the panel value.

uniform vec2 u_res;        // this pass's target in pixels
uniform vec3 u_place;      // x0, span, total: this picture's place in the room's strip, in wall widths
uniform float u_hero;      // centre of the hero picture in the strip: the way the machine flies
uniform float u_time;      // show seconds, the same on every wall (wraps after 6 h)
uniform float u_seed;      // 0..1000, the same on every wall
uniform sampler2D u_noise; // 256x256 RGBA random, REPEAT + LINEAR
uniform vec3 u_wall;       // this picture in the room: its surface's distance from the eye (a wall's, the ceiling's
                           // height, the floor's depth), and the picture's middle to its right and up from the point
                           // straight in front of the eye (wall widths)
uniform mat3 u_basis;      // the picture's right, its up and the way into it, in the machine's frame (Cabin.View.basis)

in vec2 v_uv;              // 0..1 on this picture, y up
out vec4 o_frag;

const float PI = 3.14159265;
const float TAU = 6.28318531;
const float WALL_ASPECT = 1.77777778;

float sat(float x) { return clamp(x, 0.0, 1.0); }
float hash1(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float hash11(float x) { return hash1(vec2(x, x * 0.618 + 3.1)); }
/** Smooth value noise, one texture fetch (period 256). */
float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return texture(u_noise, (i + f + 0.5) / 256.0).r;
}
vec4 rnd4(vec2 cell) { return texture(u_noise, (floor(cell) + 0.5) / 256.0); }
mat2 rot(float a) { float c = cos(a); float s = sin(a); return mat2(c, s, -s, c); }

/**
 * The room as the machine's cabin: the ray from the eye in the middle of the room through this
 * pixel, in the machine's frame (z = the way it flies = through the middle of the hero picture,
 * x right, y up). Each picture is a flat window on its wall, the ceiling or the floor, so straight
 * lines stay straight across the pictures of one surface and turn only at the room's edges.
 */
vec3 roomRay(vec2 uv) {
    vec3 d = vec3((uv.x - 0.5) * u_place.y + u_wall.y, (uv.y - 0.5) * u_place.y * u_res.y / u_res.x + u_wall.z, u_wall.x);
    return normalize(u_basis * d);
}

/** Soft shoulder from 0.7 (the projector's useful range): highlights roll to white, per channel. */
vec3 tone(vec3 x) {
    x = max(x, 0.0);
    vec3 s = 0.7 + 0.3 * (1.0 - exp(-(x - 0.7) / 0.3));
    return mix(x, s, step(0.7, x));
}
/** Linear colour -> panel value: tone, sRGB, and a 1 LSB dither only where there is light. */
vec3 finish(vec3 lin) {
    vec3 c = pow(tone(lin), vec3(1.0 / 2.2));
    float lit = smoothstep(0.5 / 255.0, 3.0 / 255.0, max(c.r, max(c.g, c.b)));
    float d = hash1(gl_FragCoord.xy) + hash1(gl_FragCoord.xy + 17.13) - 1.0;
    return max(c + d / 255.0 * lit, 0.0);
}
