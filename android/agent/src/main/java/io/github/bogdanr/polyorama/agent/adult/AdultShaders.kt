package io.github.bogdanr.polyorama.agent.adult

/**
 * GLSL of the adult scenes ([AdultDraw]). Everything is smooth light: the 80x60 body grid is
 * only ever read through bilinear filtering and Gaussian fields, never drawn as cells.
 */
internal object AdultShaders {
    private const val NOISE = """
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float vnoise(vec2 p) {
    vec2 i = floor(p); vec2 f = fract(p); vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), u.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x), u.y);
}
float fbm(vec2 p) {
    float s = 0.0; float a = 0.5;
    for (int i = 0; i < 3; i++) { s += a * vnoise(p); p = p * 2.03 + vec2(1.7, 9.2); a *= 0.5; }
    return s / 0.875;
}
"""

    private const val RAMP = """
uniform sampler2D u_ramp;
vec3 rampA(float k) { return texture(u_ramp, vec2(clamp(k, 0.0, 1.0) * 0.984 + 0.008, 0.25)).rgb; }
vec3 rampB(float k) { return texture(u_ramp, vec2(clamp(k, 0.0, 1.0) * 0.984 + 0.008, 0.75)).rgb; }
vec3 rampRow(float k, float row) { return texture(u_ramp, vec2(clamp(k, 0.0, 1.0) * 0.984 + 0.008, row)).rgb; }
"""

    /** A quad (unit square, triangle strip) placed on [u_rect] px of a [u_res] target. */
    const val QUAD_VS = """#version 300 es
layout(location = 0) in vec2 a_q;
uniform vec4 u_rect;
uniform vec2 u_res;
uniform float u_flipU;
out vec2 v_q;
out vec2 v_uv;
void main() {
    v_q = a_q;
    v_uv = vec2(mix(a_q.x, 1.0 - a_q.x, u_flipU), 1.0 - a_q.y);
    vec2 p = u_rect.xy + a_q * u_rect.zw;
    gl_Position = vec4(p / u_res * 2.0 - 1.0, 0.0, 1.0);
}
"""

    /** 9-tap Gaussian (sigma = 2 taps) along [u_dir]. */
    const val BLUR_FS = """#version 300 es
precision highp float;
uniform sampler2D u_tex;
uniform vec2 u_dir;
in vec2 v_q;
out vec4 o;
void main() {
    vec4 s = texture(u_tex, v_q) * 0.2042;
    s += (texture(u_tex, v_q + u_dir) + texture(u_tex, v_q - u_dir)) * 0.1802;
    s += (texture(u_tex, v_q + 2.0 * u_dir) + texture(u_tex, v_q - 2.0 * u_dir)) * 0.1238;
    s += (texture(u_tex, v_q + 3.0 * u_dir) + texture(u_tex, v_q - 3.0 * u_dir)) * 0.0663;
    s += (texture(u_tex, v_q + 4.0 * u_dir) + texture(u_tex, v_q - 4.0 * u_dir)) * 0.0276;
    o = s;
}
"""

    const val BLIT_FS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
in vec2 v_q;
out vec4 o;
void main() { o = vec4(texture(u_tex, v_q).rgb, 1.0); }
"""

    /** Multiplied over everything: the edges fall to black, so the light seems to come from the wall. */
    const val VIGNETTE_FS = """#version 300 es
precision mediump float;
in vec2 v_q;
out vec4 o;
void main() {
    float r = length((v_q - 0.5) * 2.0) * 0.7071;
    o = vec4(vec3(1.0 - smoothstep(0.55, 1.02, r)), 1.0);
}
"""

    /**
     * The backdrop (drawn at a quarter of the size, filtered up): slow folds of warm silk, domain
     * warped, rising heat from the floor; continuous over the walls ([u_x0], [u_span] in walls).
     */
    const val BACK_FS = """#version 300 es
precision highp float;
""" + RAMP + NOISE + """
uniform float u_t, u_lv, u_amt, u_beat, u_surge, u_x0, u_span, u_aspect;
in vec2 v_q;
out vec4 o;
void main() {
    vec2 p = vec2((u_x0 + v_q.x * u_span) * u_aspect, v_q.y) * 1.5;
    float t = u_t * (0.035 + 0.05 * u_lv);
    vec2 q = vec2(fbm(p + vec2(0.0, t)), fbm(p + vec2(5.2, 1.3) - vec2(t * 0.8, 0.0)));
    float f = fbm(p + 1.7 * q + vec2(t * 0.6, -t * 0.9));
    float folds = 0.5 + 0.5 * sin(f * 10.0 + q.x * 5.0 - t * 3.0);
    folds *= folds;
    float floorH = exp(-v_q.y * 2.4);
    float k = clamp(0.20 + 0.45 * f * folds + 0.28 * floorH + 0.32 * u_lv, 0.0, 1.0);
    vec3 c = mix(rampA(k), rampB(k * 0.95), smoothstep(0.35, 0.65, q.y));
    float inten = u_amt * (0.30 + 0.95 * f * folds + 0.60 * floorH) * u_beat;
    o = vec4(c * inten + rampA(0.86) * u_surge, 1.0);
}
"""

    /**
     * Embers: each body a heat image in its own hue, hottest deep inside, rim light on the
     * curves, an aura around it, a white-hot seam where the two touch, heat left by hands and by
     * earlier touches. [u_n] = narrow field (r = A, g = B, b = hand heat), [u_w] = wide field
     * (a = heat marks).
     */
    const val EMBERS_FS = """#version 300 es
precision highp float;
""" + RAMP + NOISE + """
uniform sampler2D u_n, u_w;
uniform float u_t, u_lv, u_bright, u_beat;
in vec2 v_uv;
out vec4 o;
void main() {
    vec4 n = texture(u_n, v_uv);
    vec4 w = texture(u_w, v_uv);
    float ma = smoothstep(0.30, 0.56, n.r);
    float mb = smoothstep(0.30, 0.56, n.g);
    float ra = smoothstep(0.14, 0.40, n.r) * (1.0 - smoothstep(0.40, 0.72, n.r));
    float rb = smoothstep(0.14, 0.40, n.g) * (1.0 - smoothstep(0.40, 0.72, n.g));
    vec2 p = v_uv * vec2(26.0, 19.5);
    float sh = vnoise(p + vec2(0.0, u_t * 0.9)) * 0.6 + vnoise(p * 2.1 + vec2(u_t * 0.4, u_t * 1.6)) * 0.4;
    float flick = (0.10 + 0.10 * u_lv) * (sh - 0.5) * 2.0;
    float ha = (0.28 + 0.62 * smoothstep(0.30, 1.0, w.r) + 0.18 * u_lv + flick) * u_beat + 0.45 * n.b;
    float hb = (0.28 + 0.62 * smoothstep(0.30, 1.0, w.g) + 0.18 * u_lv + flick) * u_beat + 0.45 * n.b;
    vec3 c = rampA(ha) * ma * (0.55 + 0.45 * ha) + rampB(hb) * mb * (0.55 + 0.45 * hb);
    c += rampA(0.80 + 0.15 * u_lv) * ra * 0.85 + rampB(0.80 + 0.15 * u_lv) * rb * 0.85;
    float aura = 0.32 + 0.28 * u_lv;
    c += rampA(0.50) * w.r * (1.0 - ma) * aura + rampB(0.50) * w.g * (1.0 - mb) * aura;
    float seam = smoothstep(0.12, 0.40, min(n.r, n.g));
    c += rampA(0.97) * seam * (0.85 + 0.15 * sin(u_t * 6.0));
    c += rampA(0.55) * w.a * 0.65;
    o = vec4(c * u_bright, 1.0);
}
"""

    /**
     * Skin light, on one body ([u_chan] picks it, [u_row] its ramp): slow bands of light that
     * stroke it, an oily sheen on the curves with droplets glinting, a lace or net that
     * dissolves with the level, the other's hands' trail, a hot spot at the touch.
     * A full-wall pass: the fields are already in wall space (the body lab's outline, through the
     * calibration), so the light lands where the body is. [u_body] = the body's pelvis on the wall
     * (px, y down) and wall px per metre there: the pattern is laid out in metres on the body.
     */
    const val SKIN_FS = """#version 300 es
precision highp float;
""" + RAMP + NOISE + """
uniform sampler2D u_n;
uniform vec4 u_chan;
uniform float u_row, u_t, u_lv, u_bright, u_beat, u_lace, u_net, u_sheen, u_drop;
uniform vec3 u_touch, u_body;
uniform vec2 u_res;
in vec2 v_uv;
out vec4 o;
void main() {
    vec4 n = texture(u_n, v_uv);
    float f = dot(n, u_chan);
    float body = smoothstep(0.30, 0.56, f);
    if (body < 0.004) discard;
    float edge = smoothstep(0.16, 0.42, f) * (1.0 - smoothstep(0.42, 0.74, f));
    vec2 px = v_uv * u_res;
    vec3 m = vec3((px.x - u_body.x) / u_body.z, (u_body.y - px.y) / u_body.z, 0.0);
    float band = pow(0.5 + 0.5 * sin(6.2832 * (m.y * 1.25 + m.x * 0.35 - u_t / 8.0)), 3.0);
    float band2 = pow(0.5 + 0.5 * sin(6.2832 * (m.x * 0.9 - m.y * 0.4 + u_t / 13.0)), 4.0);
    float light = (0.22 + 0.22 * u_lv) + (0.52 + 0.25 * u_lv) * band + 0.30 * band2 * (0.3 + u_lv);
    if (u_lace > 0.0) {
        // Fine threads on the body (metres, so the pattern sits on the skin, not on the wall):
        // the light falls through the open mesh and the thin threads cast it in shadow.
        float thread;
        if (u_net > 0.5) {
            // Fishnet: a 4.5 cm diamond net of thin cords.
            float k = 3.1416 / 0.045;
            float g1 = abs(sin((m.x + m.y * 0.6) * k));
            float g2 = abs(sin((m.x - m.y * 0.6) * k));
            thread = 1.0 - smoothstep(0.0, 0.16, min(g1, g2));
        } else {
            // Chantilly lace (owner 2026-10-19: the old rosettes read as atom symbols): a faint
            // hexagonal tulle (1.6 cm) under scattered flowers (each cell 13 cm: jittered spot,
            // own size, own turn, 5 FILLED petals with a darker vein, no concentric rings) tied
            // together by wavy scalloped vines.
            vec2 g = m.xy / 0.016;
            float a1 = abs(sin(3.1416 * g.x));
            float a2 = abs(sin(3.1416 * (0.5 * g.x + 0.866 * g.y)));
            float a3 = abs(sin(3.1416 * (0.5 * g.x - 0.866 * g.y)));
            float tulle = 1.0 - smoothstep(0.0, 0.10, min(a1, min(a2, a3)));
            vec2 cell = floor(m.xy / 0.13);
            vec2 cf = fract(m.xy / 0.13) - 0.5;
            float hj = hash(cell);
            vec2 jit = vec2(hash(cell + 7.1), hash(cell + 3.3)) - 0.5;
            vec2 d = cf - 0.22 * jit;
            float sz = 0.20 + 0.10 * hj;
            float r = length(d) / sz;
            float th = atan(d.y, d.x) + 6.2832 * hj;
            // Petal: r < |cos(2.5 th)|^0.6 (5 rounded petals), filled, with a soft rim.
            float pr = pow(abs(cos(2.5 * th)), 0.6);
            float fill = 1.0 - smoothstep(pr - 0.10, pr, r);
            float rimP = 1.0 - smoothstep(0.0, 0.07, abs(r - pr));
            float vein = (1.0 - smoothstep(0.0, 0.05, abs(sin(2.5 * th)) * r)) * step(r, pr);
            float heart = 1.0 - smoothstep(0.10, 0.16, r);
            float flower = max(0.75 * fill - 0.45 * vein, max(rimP, heart));
            // Vines: two wavy scalloped stems crossing the field.
            float v1 = abs(m.y - 0.035 * sin(m.x / 0.05 + 2.0 * hash(vec2(floor(m.y / 0.13), 1.0))) - (floor(m.y / 0.13) + 0.5) * 0.13);
            float vine = 1.0 - smoothstep(0.002, 0.005, v1);
            // Picot dots along the vine (every 2 cm), the scalloped edge of real lace.
            vec2 pd = vec2((fract(m.x / 0.02) - 0.5) * 0.02, v1 - 0.009);
            float picot = 1.0 - smoothstep(0.002, 0.0035, length(pd));
            thread = max(0.35 * tulle, max(flower, 0.8 * max(vine, picot)));
        }
        // It burns away in patches as the level rises (u_lace 1 -> 0), with an ember edge.
        float burn = vnoise(m.xy * 7.0 + vec2(3.7, 1.1)) * 0.75 + vnoise(m.xy * 23.0) * 0.25;
        float keep = 1.0 - smoothstep(u_lace - 0.06, u_lace + 0.06, burn);
        float rim = (1.0 - smoothstep(0.0, 0.06, abs(burn - u_lace))) * step(u_lace, 0.97);
        light *= 1.0 - 0.80 * thread * keep;
        light += 0.55 * rim * thread;
    }
    light += u_sheen * edge;
    if (u_drop > 0.0) {
        vec2 g = m.xy / 0.045;
        vec2 cell = floor(g);
        float ph = fract(u_t * 0.22 + hash(cell + 3.1) * 7.0);
        if (hash(cell) < u_drop) {
            float d = length(fract(g) - 0.5);
            light += 0.75 * pow(1.0 - ph, 3.0) * (1.0 - smoothstep(0.08, 0.32, d));
        }
    }
    light += 0.85 * n.b;
    if (u_touch.z > 0.0) {
        float d = length((v_uv - u_touch.xy) * vec2(u_res.x / u_res.y, 1.0));
        light += 0.75 * u_touch.z * exp(-d * d * 90.0) * (0.85 + 0.15 * u_beat);
    }
    light = clamp(light * u_bright, 0.0, 1.0);
    vec3 c = rampRow(0.35 + 0.6 * light, u_row) * clamp(light * 1.4, 0.0, 1.0) * body;
    o = vec4(c, 1.0);
}
"""

    /** Soft discs and ribbons (additive, premultiplied colour); length(local) = distance from the centre line. */
    const val GLOW_VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
layout(location = 1) in vec2 a_l;
layout(location = 2) in vec4 a_c;
uniform vec2 u_res;
out vec2 v_l;
out vec4 v_c;
void main() {
    v_l = a_l; v_c = a_c;
    gl_Position = vec4(a_pos / u_res * 2.0 - 1.0, 0.0, 1.0);
}
"""

    const val GLOW_FS = """#version 300 es
precision mediump float;
in vec2 v_l;
in vec4 v_c;
out vec4 o;
void main() {
    float f = clamp(1.0 - length(v_l), 0.0, 1.0);
    o = vec4(v_c.rgb * pow(f, 1.6), 1.0);
}
"""
}
