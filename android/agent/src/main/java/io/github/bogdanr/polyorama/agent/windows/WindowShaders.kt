package io.github.bogdanr.polyorama.agent.windows

/**
 * The aluminium window of Ferestre, drawn from a real profile (owner 2026-12-22: "more photorealistic", "the handle in
 * the correct position"). Everything is in millimetres of the real thing ([FRAME_MM] fixed frame, [SASH_MM] sash) and lit
 * by one lamp in the room, up on the left in front of the wall, with the outside's own light on the faces that look out.
 *
 * Local pixels: x from the hinge to the free edge, y up; the lamp and the eye are given in the same ones, so a mirrored
 * sash needs nothing special. Colours are linear until [ENC].
 */
internal object WindowShaders {
    const val FRAME_MM = 58.0
    const val SASH_MM = 78.0
    /** The sash's thickness, seen on its free edge once it turns. */
    const val THICK_MM = 78.0
    /** The handle's axis, from the sash's free edge: the middle of the flat between the edge and the glazing bead. */
    const val HANDLE_MM = 27.5
    /** Handles are drawn a little larger than life: 130 mm on a window metres wide is a few pixels. */
    const val HANDLE_SCALE = 1.35
    /** Looks per pixel: for a picture that is kept, and for one drawn every frame. */
    const val FINE = 6
    const val QUICK = 2

    private const val QUAD = "const vec2 C[4] = vec2[4](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0));"

    /** Any four corners on the picture (strip order), each with its perspective weight: perspective-correct uv. */
    val VS_QUAD4 = """
        #version 300 es
        uniform vec2 u_p[4];
        uniform float u_w[4];
        uniform vec2 u_res;
        out highp vec2 v_uv;
        $QUAD
        void main() {
            int i = gl_VertexID;
            v_uv = C[i];
            float w = u_w[i];
            gl_Position = vec4((u_p[i] / u_res * 2.0 - 1.0) * w, 0.0, w);
        }
    """.trimIndent()

    private const val COMMON = """
        float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
        vec3 enc(vec3 c) { return pow(clamp(c, 0.0, 1.0), vec3(0.4545)); }
        // What satin metal sees in the room: a soft lamp towards l, a paler ceiling, a dark floor.
        vec3 room(vec3 r, vec3 l) {
            float up = r.y * 0.5 + 0.5;
            vec3 c = mix(vec3(0.030, 0.028, 0.026), vec3(0.20, 0.21, 0.23), smoothstep(0.25, 1.0, up));
            float s = dot(r, l);
            return c + vec3(1.0, 0.94, 0.86) * (1.15 * smoothstep(0.80, 0.97, s) + 0.35 * smoothstep(0.2, 0.9, s));
        }
    """

    /**
     * u_kind 0: the fixed frame; 1: a sash with its glass. [o] is the lit aluminium (premultiplied, encoded), [o2].r how
     * much of the outside's light a face takes: the glow of the picture just there is added with it (u_glow > 0: here;
     * a kept picture keeps the two apart and [FS_LAYER] adds it).
     */
    const val FS_ALU = """#version 300 es
        precision highp float;
        in highp vec2 v_uv;
        uniform vec2 u_size;    // px
        uniform float u_mm;     // px per millimetre
        uniform float u_kind;
        uniform float u_open;   // 0 shut .. 1: the sash is away from the fixed frame
        uniform vec3 u_eye;     // local px
        uniform vec3 u_light;   // local px
        uniform float u_glow;
        uniform float u_flip;   // -1: local x runs leftwards on the picture
        uniform int u_ss;
        uniform sampler2D u_glowTex;
        uniform vec4 u_glowMap; // local uv -> the glow's uv: offset, scale
        layout(location = 0) out vec4 o;
        layout(location = 1) out vec4 o2;
        $COMMON
        const vec3 ANTH = vec3(0.040, 0.048, 0.055);   // RAL 7016, linear
        const vec3 WARM = vec3(1.0, 0.95, 0.88);

        vec3 lit(vec2 p, vec3 n, vec3 alb, float ao, float sh, float gloss) {
            vec3 l = u_light - vec3(p, 0.0);
            float fall = dot(u_light, u_light) > 0.0 ? (u_light.z * u_light.z) / dot(l, l) : 1.0;
            l = normalize(l);
            vec3 v = normalize(u_eye - vec3(p, 0.0));
            vec3 h = normalize(l + v);
            float dif = max(dot(n, l), 0.0) * fall * sh;
            float sky = 0.34 + 0.30 * n.y + 0.10 * n.z;
            // satin powder coat: a broad highlight and a little of the room at grazing angles
            float sp = pow(max(dot(n, h), 0.0), 38.0) * 0.16 * gloss * fall * sh;
            float fr = 0.04 + 0.5 * pow(1.0 - max(dot(n, v), 0.0), 5.0);
            return alb * (WARM * dif * 1.55 + vec3(0.92, 0.97, 1.05) * sky * ao) + WARM * sp + room(reflect(-v, n), l) * fr * gloss * 0.30 * ao;
        }

        // One sample: colour (linear, premultiplied) and the outside light it takes.
        vec4 shade(vec2 q, out float spill) {
            spill = 0.0;
            float dl = q.x; float dr = u_size.x - q.x; float db = q.y; float dt = u_size.y - q.y;
            float dx = min(dl, dr); float dy = min(db, dt);
            if (min(dx, dy) < 0.0) return vec4(0.0);
            bool vert = dx < dy;
            vec2 g = vert ? vec2(dl < dr ? 1.0 : -1.0, 0.0) : vec2(0.0, db < dt ? 1.0 : -1.0);
            float d = min(dx, dy) / u_mm;
            float along = vert ? q.y : q.x;
            // how much of a face that looks into the opening shows from the eye, per mm of its depth
            float see = max(dot(u_eye.xy - q, g), 0.0) / u_eye.z;
            vec3 L = normalize(u_light - vec3(q, 0.0));
            // powder coat: a very fine grain in the normal
            vec2 cell = floor(q * 1.6);
            vec3 grain = vec3((hash(cell) - 0.5) * 0.035, (hash(cell + 17.0) - 0.5) * 0.035, 0.0);
            vec3 n = vec3(0.0, 0.0, 1.0);
            float ao = 1.0; float sh = 1.0; vec3 alb = ANTH; float gloss = 1.0;
            // the mitre: a hairline where two profiles are crimped together
            float mitre = abs(dx - dy) * 0.7071 / u_mm;
            float seam = 1.0 - 0.42 * (1.0 - smoothstep(0.15, 0.95, mitre));

            if (u_kind < 0.5) {
                float lip = 58.0;
                if (d < 3.4) { float t = 1.0 - d / 3.4; n = normalize(vec3(-g * t * 1.5, 1.0)); gloss = 1.6; }
                if (d < lip) {
                    // the sash stands 12 mm proud: it darkens the frame beside it and throws its shadow away from the lamp
                    float shut = 1.0 - u_open;
                    ao = 1.0 - 0.75 * exp(-(lip - d) / 7.0) * shut;
                    float reach = 13.0 * max(dot(L.xy, g), 0.0) / max(L.z, 0.2);
                    sh = mix(1.0, 1.0 - 0.80 * smoothstep(lip - reach * 1.5 - 1.5, lip - reach * 0.6, d), shut);
                    if (d > lip - 1.4) n = normalize(vec3(g * (d - lip + 1.4) * 0.9, 1.0));
                    return vec4(lit(q, normalize(n + grain), alb, ao, sh, gloss) * seam, 1.0);
                }
                if (u_open <= 0.0) return vec4(0.0);
                // the rebate the sash leaves: a step 20 mm back, its rubber seal, then the frame's face towards the outside
                float a = d - lip; float wall = 20.0 * see;
                if (a < wall) { spill = 0.10; return vec4(lit(q, vec3(g, 0.0), alb, 0.5, 0.5, 0.5), 1.0); }
                a -= wall;
                if (a < 13.0) {
                    ao = 0.40 + 0.35 * smoothstep(0.0, 9.0, a);
                    float reach = 20.0 * max(-dot(L.xy, g), 0.0) / max(L.z, 0.2);
                    sh = smoothstep(reach * 0.6, reach * 1.4 + 1.0, a);
                    if (a > 8.0) {
                        float t = (a - 10.5) / 2.5;
                        return vec4(lit(q, normalize(vec3(g * t, 0.9)), vec3(0.006), ao, sh, 0.35), 1.0);
                    }
                    return vec4(lit(q, normalize(n + grain), alb, ao, sh, 0.8) * seam, 1.0);
                }
                a -= 13.0; wall = 46.0 * see;
                if (a < wall) {
                    float t = a / max(wall, 0.01);
                    spill = 0.12 + 0.55 * t * t;
                    // the thermal break: a black strip half way
                    vec3 c = lit(q, vec3(g, 0.0), alb, 0.40, 0.25, 0.5);
                    if (t > 0.42 && t < 0.60) { c = vec3(0.004); spill *= 0.25; }
                    return vec4(c, 1.0);
                }
                return vec4(0.0);
            }

            // ---- the sash
            if (d < 4.0) { float t = 1.0 - d / 4.0; n = normalize(vec3(-g * t * 1.8, 1.0)); ao = 0.30 + 0.70 * sqrt(1.0 - t); gloss = 1.6; }
            if (d < 73.0) {
                float bead = d - 52.0;
                if (bead > -1.0 && bead < 0.0) n = normalize(vec3(g * 0.9 * (1.0 + bead), 1.0));
                else if (bead >= 0.0 && bead < 1.3) { ao = 0.10; sh = 0.10; gloss = 0.15; }
                else if (bead >= 1.3 && bead < 2.5) { n = normalize(vec3(-g * 1.1 * (2.5 - bead) / 1.2, 1.0)); gloss = 1.5; }
                else if (bead > 0.0) {
                    // the bead: a hair lower than the sash, falling slightly to the glass, its edge rounded over
                    float e = max(0.0, (d - 69.0) / 4.0);
                    n = normalize(vec3(g * (0.05 + 1.5 * e * e), 1.0));
                    spill = 0.22 * e * e;
                }
                return vec4(lit(q, normalize(n + grain), alb, ao, sh, gloss) * seam, 1.0);
            }
            float a = d - 73.0;
            float face = 15.0 * see;
            if (a < face) {
                // down into the glass: this face sees the outside
                float t = a / max(face, 0.01);
                spill = 0.30 + 0.35 * t;
                return vec4(lit(q, vec3(g, 0.05), alb, 0.45 * (1.0 - 0.5 * t), 0.35, 0.6), 1.0);
            }
            a -= face;
            if (a < 4.0) {
                // the rubber: a small round bead
                float t = a / 2.0 - 1.0;
                spill = 0.05 * (t + 1.0);
                return vec4(lit(q, normalize(vec3(g * t * 0.9, 0.7)), vec3(0.0045), 0.6, 0.6, 0.45), 1.0);
            }
            a -= 4.0;
            // between the panes: the spacer, and its image in the inner glass
            float bar = 1.6 + 15.0 * see;
            if (a < bar) {
                float t = a / bar;
                spill = 0.10 + 0.30 * t;
                vec3 c = vec3(0.012, 0.0125, 0.013) * (1.0 + 1.2 * t);
                return vec4(c + room(vec3(g * 0.3, 1.0), L) * 0.006, 0.97);
            }
            a -= bar;
            // the glass: low-e double glazing takes a tenth of the light; the room is faintly in it, twice
            vec3 v = normalize(vec3(q, 0.0) - u_eye);
            vec3 r = reflect(v, vec3(0.0, 0.0, 1.0));
            float fr = 0.045 + 0.6 * pow(1.0 - abs(v.z), 5.0);
            vec3 im = room(r, normalize(vec3(L.xy * 0.8, L.z))) * fr * 0.5;
            vec2 w = q / u_size - 0.5; w.x *= u_flip;
            float streak = smoothstep(0.10, 0.0, abs(w.x * 0.72 + w.y * 0.5 + 0.16)) * 0.55 + smoothstep(0.03, 0.0, abs(w.x * 0.72 + w.y * 0.5 - 0.02)) * 0.35;
            im += vec3(0.80, 0.88, 0.92) * 0.0045 * streak;
            float edge = 0.30 * exp(-a / 5.0) + 0.12 * exp(-a / 22.0);
            return vec4(im, 0.09 + edge * (1.0 - 0.09));
        }

        void main() {
            vec2 p = v_uv * u_size;
            vec2 fx = dFdx(p); vec2 fy = dFdy(p);
            // well inside there is nothing (the frame) or only glass (a sash): one look is enough
            vec2 m = min(p, u_size - p);
            float in_mm = min(m.x, m.y) / u_mm;
            int n = in_mm > 125.0 ? 1 : u_ss;
            if (u_kind < 0.5 && in_mm > 125.0) { o = vec4(0.0); o2 = vec4(0.0); return; }
            vec4 c = vec4(0.0); float sp = 0.0;
            for (int i = 0; i < n; i++) {
                // a rotated grid: straight edges get as many steps as there are samples
                float k = (float(i) + 0.5) / float(n);
                vec2 j = n == 1 ? vec2(0.0) : vec2(k, fract(k * float(n) * 0.38196601 + 0.25)) - 0.5;
                float s; c += shade(p + fx * j.x + fy * j.y, s); sp += s;
            }
            c /= float(n); sp /= float(n);
            // the dither keeps the long dark gradients free of steps
            vec3 e = enc(c.rgb) * (c.a > 0.9 ? 1.0 : sqrt(max(c.a, 0.0)));
            e += (hash(gl_FragCoord.xy) - 0.5) / 255.0 * step(0.02, c.a);
            if (u_glow > 0.0 && sp > 0.0) e += texture(u_glowTex, clamp(u_glowMap.xy + v_uv * u_glowMap.zw, 0.0, 1.0)).rgb * sp * u_glow;
            o = vec4(clamp(e, 0.0, 1.0), c.a);
            o2 = vec4(sp, 0.0, 0.0, c.a);
        }
    """

    /** A kept sash swinging: its picture, and how the lamp falls on it at this angle; the glass shows more of the room. */
    const val FS_SASH = """#version 300 es
        precision mediump float;
        in highp vec2 v_uv;
        uniform sampler2D u_tex;
        uniform sampler2D u_spill;
        uniform sampler2D u_glowTex;
        uniform highp vec4 u_glowMap;
        uniform float u_glow;
        uniform float u_shade;
        uniform float u_turn;
        layout(location = 0) out vec4 o;
        layout(location = 1) out vec4 o2;
        void main() {
            vec4 c = texture(u_tex, v_uv);
            float glass = 1.0 - smoothstep(0.5, 0.95, c.a);
            c.rgb *= mix(u_shade, 1.0, glass);
            float sheen = glass * u_turn * (0.035 + 0.06 * v_uv.y);
            o = vec4(c.rgb + sheen, c.a + sheen * 0.6);
            float sp = texture(u_spill, v_uv).r * (1.0 - 0.6 * u_turn);
            if (u_glow > 0.0 && sp > 0.0) o.rgb += texture(u_glowTex, clamp(u_glowMap.xy + v_uv * u_glowMap.zw, 0.0, 1.0)).rgb * sp * u_glow;
            o2 = vec4(sp, 0.0, 0.0, o.a);
        }
    """

    /**
     * The free edge of an open sash, as a real one is: the aluminium lip with its rubber, the groove with the steel
     * lock rail and its bolts, the plastic of the thermal break, the outer shell. x: 0 = the room's side.
     */
    const val FS_EDGE = """#version 300 es
        precision highp float;
        in highp vec2 v_uv;      // x along the height, y into the thickness
        uniform vec2 u_size;     // mm: height, thickness
        uniform float u_light1;
        layout(location = 0) out vec4 o;
        layout(location = 1) out vec4 o2;
        $COMMON
        vec3 at(float y, float d) {
            vec3 alu = vec3(0.040, 0.048, 0.055);
            float up = 0.75 + 0.45 * y / u_size.x;
            if (d < 3.0) return alu * (0.6 + 1.3 * smoothstep(3.0, 0.0, d)) * up;
            if (d < 12.0) return alu * 0.9 * up;
            if (d < 17.0) return vec3(0.005) + vec3(0.010) * smoothstep(2.5, 0.0, abs(d - 13.6));
            if (d < 23.0) return alu * 0.75 * up;
            if (d < 25.0) return vec3(0.004);
            if (d < 41.0) {
                // the lock rail: zinc-plated steel, a bolt every 600 mm, screws between
                float r = (d - 33.0) / 8.0;
                vec3 c = vec3(0.24, 0.245, 0.25) * (0.75 + 0.35 * (1.0 - r * r)) * up * (0.94 + 0.12 * hash(vec2(floor(y * 0.7), 3.0)));
                float b = mod(y - 150.0, 600.0);
                float slot = max(abs(b - 60.0) - 42.0, abs(d - 33.0) - 4.2);
                c = mix(vec3(0.010), c, smoothstep(-0.6, 0.6, slot));
                float bolt = length(vec2(b - 60.0, d - 33.0)) - 5.2;
                c = mix(vec3(0.42) * (0.8 + 0.4 * smoothstep(3.0, -4.0, d - 33.0)) * up, c, smoothstep(-0.6, 0.6, bolt));
                float scr = length(vec2(mod(y, 200.0) - 100.0, d - 33.0)) - 3.4;
                c *= 1.0 - 0.55 * smoothstep(1.4, 0.0, abs(scr)) - 0.25 * smoothstep(0.0, -1.0, scr);
                return c;
            }
            if (d < 43.0) return vec3(0.004);
            if (d < 58.0) return vec3(0.0075) * up;                                  // the thermal break
            if (d < 62.0) return vec3(0.004) + vec3(0.008) * smoothstep(2.0, 0.0, abs(d - 60.0)); // the middle seal
            return alu * 0.55 * up * (1.0 - 0.4 * smoothstep(72.0, 78.0, d));
        }
        void main() {
            vec2 p = v_uv * u_size; vec2 f = fwidth(p);
            vec3 c = vec3(0.0);
            for (int i = 0; i < 4; i++) c += at(p.x + (float(i / 2) - 0.5) * 0.5 * f.x, p.y + (float(i) - 1.5) * 0.25 * f.y);
            vec2 e = min(p, u_size - p) / max(f, vec2(1e-4));
            float a = clamp(min(e.x, e.y) + 0.5, 0.0, 1.0);
            o = vec4(enc(c * 0.25 * u_light1) * a, a);
            o2 = vec4(0.0, 0.0, 0.0, a);
        }
    """

    /**
     * The handle, a solid thing: a ray through every pixel into the sash's own space (mm: x to the free edge, y up, z
     * out of its face), marched into an oval rose, its neck and a flat lever hanging from it, turned [u_turn] radians.
     * Where the ray lands on the sash instead, the handle's soft shadow.
     */
    const val FS_HANDLE = """#version 300 es
        precision highp float;
        in highp vec2 v_uv;
        uniform vec4 u_quad;     // l, b, r, t px on the picture
        uniform vec3 u_o;        // the eye, in the sash's space (mm)
        uniform mat3 u_m;        // picture px (x, y, 1) -> the ray's direction in the sash's space
        uniform vec3 u_l;        // the lamp, in the sash's space (mm)
        uniform float u_turn;
        uniform int u_ss;
        layout(location = 0) out vec4 o;
        layout(location = 1) out vec4 o2;
        $COMMON
        float rbox(vec3 p, vec3 h, float r) { vec3 d = abs(p) - h + r; return length(max(d, 0.0)) + min(max(d.x, max(d.y, d.z)), 0.0) - r; }
        float smin(float a, float b, float k) { float h = max(k - abs(a - b), 0.0) / k; return min(a, b) - h * h * k * 0.25; }
        float map(vec3 p) {
            float rose = rbox(p - vec3(0.0, 0.0, 4.0), vec3(14.5, 34.0, 5.0), 4.5);
            float c = cos(u_turn); float s = sin(u_turn);
            vec3 q = vec3(c * p.x + s * p.y, -s * p.x + c * p.y, p.z);
            float neck = max(length(q.xy) - 9.0, abs(q.z - 22.0) - 20.0);
            // the lever leans back to the window towards its end, and narrows a little
            float t = clamp(-q.y / 122.0, 0.0, 1.0);
            vec3 k = q - vec3(0.0, -54.0, 41.0 - 7.0 * t * t);
            float lever = rbox(k, vec3(10.8 - 1.6 * t, 66.0, 5.6 - 1.2 * t), 4.6 - 1.0 * t);
            return min(rose, smin(neck, lever, 7.0));
        }
        vec3 nrm(vec3 p) {
            vec2 e = vec2(0.35, -0.35);
            return normalize(e.xyy * map(p + e.xyy) + e.yyx * map(p + e.yyx) + e.yxy * map(p + e.yxy) + e.xxx * map(p + e.xxx));
        }
        float shadow(vec3 p, vec3 l) {
            float r = 1.0; float t = 1.5;
            for (int i = 0; i < 18; i++) { float d = map(p + l * t); r = min(r, 5.0 * d / t); t += clamp(d, 2.5, 14.0); if (r < 0.02 || t > 130.0) break; }
            return clamp(r, 0.0, 1.0);
        }
        vec4 look(vec2 px) {
            vec3 rd = normalize(u_m * vec3(px, 1.0));
            // start at the front of the handle's bounds
            float t = (62.0 - u_o.z) / min(rd.z, -1e-3);
            float d = 1.0; vec3 p = u_o;
            for (int i = 0; i < 44; i++) { p = u_o + rd * t; d = map(p); if (d < 0.08 || p.z < 0.0) break; t += d * 0.92; }
            if (d < 0.25 && p.z > -0.5) {
                vec3 n = nrm(p); vec3 l = normalize(u_l - p);
                float sh = 0.35 + 0.65 * shadow(p + n * 0.6, l);
                float ao = clamp(0.45 + map(p + n * 9.0) / 15.0, 0.35, 1.0);
                // satin stainless steel: the room, blurred by looking a little to every side
                vec3 r = reflect(rd, n);
                vec3 e = room(r, l) * 0.4 + room(normalize(r + vec3(0.0, 0.32, 0.0)), l) * 0.2 + room(normalize(r - vec3(0.0, 0.32, 0.0)), l) * 0.2
                    + room(normalize(r + vec3(0.30, 0.0, 0.0)), l) * 0.1 + room(normalize(r - vec3(0.30, 0.0, 0.0)), l) * 0.1;
                vec3 c = vec3(0.56, 0.555, 0.54) * (e * 0.95 * ao * sh + vec3(0.30) * max(dot(n, l), 0.0) * sh + 0.05 * ao);
                return vec4(enc(c), 1.0);
            }
            // on the sash: its shadow, dark where the handle touches
            t = -u_o.z / min(rd.z, -1e-3); p = u_o + rd * t + vec3(0.0, 0.0, 0.2);
            float near = map(p);
            float ao = 0.45 * exp(-max(near, 0.0) / 4.5);
            float s = near < 70.0 ? (1.0 - shadow(p, normalize(u_l - p))) * 0.55 : 0.0;
            // glass takes next to no shadow; beyond the free edge there is only what lies further back
            float on = p.x < -33.0 ? 0.05 : p.x > 20.4 ? 0.45 : 1.0;
            ao *= on; s *= on;
            return vec4(0.0, 0.0, 0.0, 1.0 - (1.0 - ao) * (1.0 - s));
        }
        void main() {
            vec2 px = mix(u_quad.xy, u_quad.zw, v_uv);
            vec4 c = vec4(0.0);
            for (int i = 0; i < u_ss; i++) {
                float k = (float(i) + 0.5) / float(u_ss);
                c += look(px + (u_ss == 1 ? vec2(0.0) : vec2(k, fract(float(i) * 0.38196601 + 0.35)) - 0.5));
            }
            o = c / float(u_ss);
            o.rgb = min(o.rgb, vec3(o.a));
            o2 = vec4(0.0, 0.0, 0.0, o.a);
        }
    """

    /** A kept picture, pixel for pixel, with the outside's light as it is now on the faces that take it. */
    const val FS_LAYER = """#version 300 es
        precision mediump float;
        in highp vec2 v_uv;
        uniform sampler2D u_tex;
        uniform sampler2D u_spill;
        uniform sampler2D u_glowTex;
        uniform highp vec2 u_off;
        uniform highp vec4 u_glowMap;   // px -> the glow's uv: offset, scale
        uniform float u_glow;
        layout(location = 0) out vec4 o;
        layout(location = 1) out vec4 o2;
        void main() {
            highp vec2 q = gl_FragCoord.xy - u_off;
            o = texelFetch(u_tex, ivec2(q), 0);
            float sp = texelFetch(u_spill, ivec2(q), 0).r;
            if (u_glow > 0.0 && sp > 0.0) o.rgb += texture(u_glowTex, clamp(u_glowMap.xy + q * u_glowMap.zw, 0.0, 1.0)).rgb * sp * u_glow;
            o2 = vec4(sp, 0.0, 0.0, o.a);
        }
    """
}
