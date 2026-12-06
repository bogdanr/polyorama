// Polyorama mood engine: the passes (content packs v5). One file, the pass picked by a #define;
// assembled the same way on the projector (MoodShaders.kt) and in the Studio (studio/engine.js):
//
//   POLY_VS_FULL  full-screen quad                           (vertex)
//   POLY_BG       bg.glsl  -> background buffer               (fragment, after the pack)
//   POLY_RAW      raw.glsl -> background buffer, pack's main  (fragment, after the pack)
//   POLY_VS_SPRITE / POLY_SPRITE  sprites.glsl, instanced     (vertex / fragment, after the pack)
//   POLY_COPY     background buffer -> scene buffer           (fragment; only when sprites are drawn over it)
//   POLY_BRIGHT   scene -> small bloom buffer (bright parts)  (fragment)
//   POLY_BLUR     9-tap blur of the bloom buffer, u_dir       (fragment)
//   POLY_FINAL    scene + bloom -> panel, the Polyorama look  (fragment, after look.glsl)
//
// Buffers hold sqrt(linear) in RGBA8 (enc/dec in look.glsl).

#ifdef POLY_VS_FULL
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}
#endif

#ifdef POLY_BG
void main() {
    vec2 uv = v_uv;
    vec3 c = bg(uv, toP(uv), toW(uv), u_time);
    o_frag = vec4(sqrt(clamp(c, 0.0, 1.0)), 1.0);
}
#endif

#ifdef POLY_VS_SPRITE
uniform float u_count;
out vec2 v_q;
flat out vec4 v_color;
flat out float v_frame;
flat out float v_size;
flat out int v_id;
void main() {
    Sprite s = sprite(gl_InstanceID, u_time);
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1)) * 2.0 - 1.0;
    float asp = u_grid.z > 0.0 ? u_grid.z : 1.0;
    vec2 q = c * vec2(asp, 1.0);
    vec2 wp = s.pos + rot(-s.rot) * (q * s.size);
    // World -> this picture's uv.
    float wx = wp.x / WALL_ASPECT + u_place.z * 0.5;
    vec2 uv = vec2((wx - u_place.x) / u_place.y, wp.y + 0.5);
    v_q = c;
    v_color = s.color;
    v_frame = s.frame;
    v_size = s.size;
    v_id = gl_InstanceID;
    bool hidden = s.size <= 0.0 || s.color.a <= 0.0;
    gl_Position = hidden ? vec4(2.0, 2.0, 2.0, 1.0) : vec4(uv * 2.0 - 1.0, 0.0, 1.0);
}
#endif

#ifdef POLY_SPRITE
in vec2 v_q;
flat in vec4 v_color;
flat in float v_frame;
flat in float v_size;
flat in int v_id;
void main() {
    Sprite s = sprite0();
    s.color = v_color; s.frame = v_frame; s.size = v_size;
#if defined(POLY_HAS_LOOK)
    vec4 c = look(v_q, s);
#elif defined(POLY_ATLAS)
    vec4 c = atlas(v_q, v_frame) * v_color;
#else
    // No atlas, no look(): a soft round glow.
    float d = length(v_q);
    float a = 1.0 - smoothstep(0.0, 1.0, d);
    vec4 c = vec4(v_color.rgb, v_color.a * a * a);
#endif
    if (c.a <= 0.002) discard;
    // Premultiplied; blending happens in the buffer's sqrt space.
    o_frag = vec4(sqrt(clamp(c.rgb, 0.0, 1.0)) * c.a, c.a);
}
#endif

#ifdef POLY_COPY
uniform sampler2D u_src;
void main() { o_frag = vec4(texture(u_src, v_uv).rgb, 1.0); }
#endif

#ifdef POLY_BRIGHT
uniform sampler2D u_src;
uniform vec2 u_texel; // 1 / source size
void main() {
    // 4 taps, a box over the 8x larger source: cheap, no shimmer on small lights.
    vec3 s = vec3(0.0);
    s += dec(texture(u_src, v_uv + u_texel * vec2(-1.5, -1.5)).rgb);
    s += dec(texture(u_src, v_uv + u_texel * vec2(1.5, -1.5)).rgb);
    s += dec(texture(u_src, v_uv + u_texel * vec2(-1.5, 1.5)).rgb);
    s += dec(texture(u_src, v_uv + u_texel * vec2(1.5, 1.5)).rgb);
    s *= 0.25;
    float l = max(s.r, max(s.g, s.b));
    o_frag = vec4(enc(s * smoothstep(0.25, 0.8, l)), 1.0);
}
#endif

#ifdef POLY_BLUR
uniform sampler2D u_src;
uniform vec2 u_dir; // texel step, horizontal or vertical
void main() {
    // 9 taps from 5 bilinear fetches (Gaussian weights).
    vec3 s = dec(texture(u_src, v_uv).rgb) * 0.227;
    s += dec(texture(u_src, v_uv + u_dir * 1.385).rgb) * 0.316;
    s += dec(texture(u_src, v_uv - u_dir * 1.385).rgb) * 0.316;
    s += dec(texture(u_src, v_uv + u_dir * 3.231).rgb) * 0.070;
    s += dec(texture(u_src, v_uv - u_dir * 3.231).rgb) * 0.070;
    o_frag = vec4(enc(s), 1.0);
}
#endif

#ifdef POLY_FINAL
uniform sampler2D u_src;
uniform sampler2D u_bloom;
uniform float u_bloom_k; // 0 = no bloom (not even sampled)
uniform float u_alpha;   // fade in/out of the whole picture
void main() {
    vec3 c = dec(texture(u_src, v_uv).rgb);
    if (u_bloom_k > 0.0) c += dec(texture(u_bloom, v_uv).rgb) * u_bloom_k;
    o_frag = vec4(look_finish(c, v_uv) * u_alpha, 1.0);
}
#endif
