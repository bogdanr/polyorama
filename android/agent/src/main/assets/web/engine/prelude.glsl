// Polyorama mood engine, shared prelude (content packs v5). The projector (GLES 3.0) and the
// Studio (WebGL2) put the very same text in front of every pack shader:
//   #version 300 es / precision / #define POLY_BG|POLY_RAW|POLY_VS|POLY_FS / this file /
//   uniform float s_<key>; per mood setting / #line 1 / the pack's file / the engine's main().
//
// Coordinates (the same on 1 or 6 walls, 720p or 1080p):
//   uv  0..1 on this projector's picture, y up
//   p   centred on this picture, 1.0 = picture height, x scaled by its aspect
//   w   the room's world: y -0.5..0.5, x across all walls (0 = middle of the room, one wall is
//       WALL_ASPECT wide). Draw in w and things flow from one wall onto the next.
//   t   show seconds, shared by every wall (wraps after 6 h)
// Colours are linear light, 0..1 (above 1 is clipped). The engine adds the Polyorama look.

uniform vec2 u_res;      // render target in pixels
uniform float u_time;    // = t
uniform vec3 u_place;    // x0, span, total: this picture's place in the world strip, in wall widths
uniform float u_seed;    // 0..1000, the same on every wall; changes with every start
uniform sampler2D u_noise; // 256x256 RGBA random, REPEAT + LINEAR
uniform vec3 u_pal[4];   // this mood's palette (from its grade): pal(x)
uniform sampler2D u_atlas; // sprites: the pack's atlas image (sprites.atlas)
uniform vec3 u_grid;     // atlas columns, rows, frame aspect (width / height)
uniform sampler2D u_prev; // raw.glsl: the previous frame (feedback effects)

const float PI = 3.14159265;
const float TAU = 6.28318531;
const float WALL_ASPECT = 1.77777778;

float hash1(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
vec2 hash2(vec2 p) { float n = hash1(p); return vec2(n, hash1(p + n + 17.17)); }
/** Stable random 0..1 per integer (a sprite index, a cell), different for every seed. */
float rnd(float i) { return hash1(vec2(i * 0.6180339 + 0.37, u_seed * 0.001 + 1.7)); }
float rnd(int i) { return rnd(float(i)); }
/** Smooth value noise, one texture fetch. */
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
/** 1 inside, fading to 0 within k of the picture's edges. */
float frame(vec2 uv, float k) {
    vec2 e = smoothstep(vec2(0.0), vec2(k), uv) * smoothstep(vec2(0.0), vec2(k), 1.0 - uv);
    return e.x * e.y;
}
/** The mood's palette, x 0..1 (a cosine palette chosen by the grade). */
vec3 pal(float x) { return max(u_pal[0] + u_pal[1] * cos(TAU * (u_pal[2] * x + u_pal[3])), 0.0); }
/** World x of the left / right end of the whole room, and of this picture. */
float worldLeft() { return -u_place.z * 0.5 * WALL_ASPECT; }
float worldRight() { return u_place.z * 0.5 * WALL_ASPECT; }
/** p and w for a picture uv (what bg() receives; raw.glsl calls these itself). */
vec2 toP(vec2 uv) { return (uv - 0.5) * vec2(u_place.y * WALL_ASPECT, 1.0); }
vec2 toW(vec2 uv) { return vec2((u_place.x + uv.x * u_place.y - u_place.z * 0.5) * WALL_ASPECT, uv.y - 0.5); }

/** One sprite (sprites.glsl): where, how big, which way, what colour, which atlas frame. */
struct Sprite {
    vec2 pos;    // centre, world coordinates (like w)
    float size;  // half height, world units (0.05 = a tenth of the wall height); 0 = hidden
    float rot;   // radians
    vec4 color;  // linear rgb, alpha
    float frame; // atlas frame (row-major), ignored without an atlas
};
Sprite sprite0() { Sprite s; s.pos = vec2(0.0); s.size = 0.0; s.rot = 0.0; s.color = vec4(1.0); s.frame = 0.0; return s; }

/** Atlas texel for sprite-local q (-1..1, y up) in [frame] (row-major from the top left). */
vec4 atlas(vec2 q, float frame) {
    float f = floor(mod(max(frame, 0.0), max(u_grid.x * u_grid.y, 1.0)));
    vec2 cell = vec2(mod(f, u_grid.x), floor(f / u_grid.x));
    vec2 t = (cell + vec2(q.x * 0.5 + 0.5, 0.5 - q.y * 0.5)) / u_grid.xy;
    return texture(u_atlas, t);
}
#ifdef POLY_SPRITE
uniform sampler2D u_back; // sprites.glsl look(): the background as it was drawn (behind())
/**
 * sprites.glsl look(): the background's linear colour behind this pixel, moved [d] to the side (world
 * units, like w and a sprite's size; vec2(0.0) = straight through). What glass shows: a drop or a
 * lens (behind(-q * s.size * k): the view upside down), a bubble, hot air, ripples. The sprite is
 * drawn at full size whatever size the background is, so its edges are sharp.
 */
vec3 behind(vec2 d) {
    vec3 e = texture(u_back, gl_FragCoord.xy / u_res + d * vec2(1.0 / (u_place.y * WALL_ASPECT), 1.0)).rgb;
    return e * e;
}
#endif
#ifdef POLY_VS_SPRITE
// sprites.glsl is in the vertex shader too (sprite() runs there); its look() is only called per pixel.
vec3 behind(vec2 d) { return vec3(0.0); }
#endif
/** raw.glsl: the previous frame's linear colour at uv (buffers store sqrt(linear)). */
vec3 prev(vec2 uv) { vec3 e = texture(u_prev, uv).rgb; return e * e; }
