#version 300 es
// One framed picture (art gallery plan, "realistic frames"): the moulding, the passepartout and the
// work, drawn on one quad. The same file runs on the projectors (GalleryDraw, GLES 3.0) and in the
// web UI's preview (WebGL2), so the preview is the real thing.
//
// The moulding is a real cross-section (a profile h(t), t = 0 at the outer edge .. 1 at the sight
// edge), seen from the front and lit by one picture light above and a little to the left. Its
// normal comes from the profile's slope, so coves, beads and bevels catch the light like wood and
// gilding do. Corners are mitred (each pixel belongs to its nearest side). The frame casts a soft
// shadow onto the passepartout and the work below its top edge; a deep frame casts a longer one.
//
// Styles (u_style): 0 gallery black, 1 natural oak, 2 white lacquer, 3 gold leaf, 4 flat colour,
// 5 none (no moulding: u_inset.x = 0), 6 dark walnut, 7 brushed silver, 8 shadow box,
// 9 baroque (wide carved gilding with cartouches, for monumental paintings), 10 ebony (Dutch black
// ripple), 11 cassetta (Italian Renaissance gilt panel), 12 white and gold (Impressionist),
// 13 vignette (no moulding: the work's own edges fade to the projected black over u_fade px).
//
// Inside the frame: the passepartout (u_inset.y), then the slip (u_slip: a narrow linen, gilt or
// black liner that takes a passepartout's place around paintings), then the work. The work's tone
// is adjusted for a projector (u_gain, u_toe, u_sat): a gentle exposure toward a common level and
// a lift of the deepest shadows, which a projector's grey black would otherwise swallow.
precision highp float;

uniform vec4 u_rect;        // the frame's outer edge, px (x, y, w, h), y up as gl_FragCoord
uniform vec2 u_inset;       // moulding width, passepartout width (px)
uniform float u_slip;       // slip width (px)
uniform int u_slipStyle;    // 0 none, 1 linen, 2 gilt, 3 black
uniform vec2 u_gain;        // exposure of the old and the new work (1 = as scanned)
uniform float u_toe;        // shadow lift: 1 = none, < 1 lifts the darks
uniform float u_sat;        // saturation (1 = as scanned)
uniform int u_style;
uniform vec3 u_frameColor;  // style 4
uniform vec3 u_matColor;
uniform float u_edge;       // 1 = a frame or a passepartout around the work (shadows), 0 = bare
uniform float u_light;      // overall light (dims while a work changes)
uniform float u_alpha;
uniform float u_mix;        // old work -> new work
uniform float u_window;     // 1 = leave the work out (the web preview draws it underneath): only its shadow
uniform float u_fade;       // vignette: px over which the work fades to black at its edges (0 = none)
uniform vec4 u_crop0;
uniform vec4 u_crop1;
uniform sampler2D u_tex0;
uniform sampler2D u_tex1;
uniform sampler2D u_oak;
uniform sampler2D u_walnut;
in vec2 v_uv;
out vec4 o;

const vec3 LIGHT = vec3(-0.28, 0.72, 0.64); // normalized below: up-left, in front
const float PI = 3.14159265;
/** The passepartout's light relative to the work's white (projector: the mat must not outshine the work). */
const float MAT_LEVEL = 0.8;

// The side being drawn: its length (px) and the frame's outer size, for ornaments placed on the
// side (a baroque frame's cartouches at the corners and in the middle). Set in main().
float gLen = 1.0;

float sat(float x) { return clamp(x, 0.0, 1.0); }

/**
 * The shadow the moulding casts onto what lies below it in the window: darkest against the
 * frame, holding for most of its length (set by how deep the frame stands), then a soft edge.
 * [below]/[right]: px from the top / left moulding's sight edge; [d] = the frame's depth in px.
 */
float castShadow(float below, float right, float d) {
    float top = 1.0 - smoothstep(d * 0.25, d * 0.95, below);
    float left = 1.0 - smoothstep(d * 0.05, d * 0.4, right);
    return 0.55 * top + 0.18 * left;
}
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float vnoise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y);
}
// A rounded bump of height 1 centred on c, half-width w.
float bump(float t, float c, float w) { float x = sat(1.0 - abs(t - c) / w); return sqrt(x * (2.0 - x)); }
// A smooth ramp from a (at t0) to b (at t1).
float ramp(float t, float t0, float t1, float a, float b) { return mix(a, b, smoothstep(t0, t1, t)); }

// ---- Profiles: height 0..1 across the moulding, [along] in px for ornaments ------------------------

/**
 * A carved shell (cartouche) whose hinge is at [c] (px, in the side's (along, across) space) and
 * which opens toward [dir], radius [r]: a domed fan of soft ribs with a scalloped rim, and small
 * scrolls curling at both sides of the hinge. 0 outside.
 */
float shell(vec2 q, vec2 c, vec2 dir, float r) {
    vec2 d = q - c;
    float rr = length(d) / r;
    if (rr > 1.15) return 0.0;
    float a = acos(clamp(dot(d / max(length(d), 1e-3), dir), -1.0, 1.0)); // 0 = straight out
    float open = 1.2;
    float fan = 1.0 - smoothstep(open - 0.12, open, a);
    float scallop = 0.9 + 0.06 * cos(a * 10.0);
    float inside = 1.0 - smoothstep(scallop - 0.06, scallop, rr);
    float ribs = 0.5 + 0.5 * cos(a * 10.0);
    float dome = sqrt(sat(1.0 - rr * rr));
    float body = fan * inside * (0.32 * dome + 0.08 * ribs * rr);
    float rim = fan * 0.1 * bump(rr, scallop - 0.03, 0.06);
    // Scrolls: two little volutes either side of the hinge.
    vec2 side = vec2(dir.y, -dir.x);
    float sc = 0.0;
    for (int k = -1; k <= 1; k += 2) {
        vec2 v = d - side * float(k) * r * 0.62 + dir * r * 0.05;
        float vr = length(v) / (r * 0.22);
        float spiral = 0.5 + 0.5 * cos(atan(v.y, v.x) * float(k) + vr * 6.0);
        sc = max(sc, (1.0 - smoothstep(0.85, 1.0, vr)) * (0.18 + 0.1 * spiral));
    }
    return max(body + rim, sc);
}

/**
 * Baroque (Louis XIV style), outer edge to the painting: a rounded outer torus, a small cove, a
 * big convex band carved with slanting acanthus leaves, a matte punched frieze, a twisted rope, a
 * cove, a bead-and-reel row and the slip. Cartouches sit at the corners and mid-sides.
 */
float baroque(float t, float along, float w) {
    float h;
    if (t < 0.07) h = 0.6 + 0.3 * bump(t, 0.035, 0.05);
    else if (t < 0.13) h = 0.62 - 0.08 * sin((t - 0.07) / 0.06 * PI);
    else if (t < 0.46) {
        float u = (t - 0.13) / 0.33;
        float band = 0.62 + 0.36 * sin(u * PI);
        // Acanthus: broad rounded leaves leaning across the band, each with a soft central vein.
        float k = along / max(w * 0.6, 4.0) + u * 0.45;
        float f = fract(k);
        float leaf = pow(0.5 - 0.5 * cos(f * 2.0 * PI), 0.7);
        float vein = smoothstep(0.05, 0.0, abs(f - 0.5)) * 0.35;
        float tip = sin(u * PI);
        h = band - 0.06 + 0.2 * tip * (leaf - vein);
    } else if (t < 0.56) h = 0.64;                       // frieze (texture in the material)
    else if (t < 0.7) {
        float u = (t - 0.56) / 0.14;
        float twist = 0.5 + 0.5 * sin((along / max(w * 0.07, 2.0) + u * 2.2) * PI * 2.0);
        h = 0.62 + 0.12 * sin(u * PI) * (0.7 + 0.3 * twist);
    }
    else if (t < 0.79) h = 0.6 - 0.12 * sin((t - 0.7) / 0.09 * PI);
    else if (t < 0.9) {
        float k = along / max(w * 0.12, 2.0);
        float bead = fract(k) < 0.68 ? bump(fract(k), 0.34, 0.33) : 0.45 * bump(fract(k), 0.84, 0.15);
        h = 0.56 + 0.16 * bead * bump(t, 0.845, 0.055);
    } else h = ramp(t, 0.9, 1.0, 0.56, 0.22);
    // Cartouches: at both corners of this side and in its middle (the corner one is shared by
    // the two sides that meet there, so it is centred on the mitre).
    vec2 q = vec2(min(along, gLen - along), t * w);
    float cs = shell(q, vec2(w * 0.18, w * 0.18), normalize(vec2(1.0)), w * 0.78);
    float ms = shell(vec2(along - gLen * 0.5, t * w), vec2(0.0, w * 0.1), vec2(0.0, 1.0), w * 0.62);
    float orn = max(cs, ms);
    // Cartouches stand proud of everything around them.
    return orn > 0.0 ? max(h, 0.78 + 1.1 * orn) : h;
}

float profile(int style, float t, float along, float w) {
    if (style == 1) {        // oak: a soft half-round with a flat back edge
        float x = 2.0 * t - 1.0;
        return 0.35 + 0.65 * sqrt(sat(1.0 - x * x * x * x));
    }
    if (style == 6) {        // walnut: rounded outer lip, a deep cove, a small bead at the sight edge
        float lip = bump(t, 0.12, 0.14);
        float cove = ramp(t, 0.2, 0.75, 0.95, 0.42) + 0.12 * sin(sat((t - 0.2) / 0.55) * PI);
        float h = t < 0.2 ? mix(0.55, 1.0, lip) : cove;
        h = max(h, 0.5 * bump(t, 0.86, 0.06) + 0.38);
        return t > 0.93 ? ramp(t, 0.93, 1.0, h, 0.25) : h;
    }
    if (style == 3) {        // gold: outer bead, cove, a carved band (egg and dart), a bead row, inner slope
        float h = 0.6 + 0.4 * bump(t, 0.07, 0.07);
        h = t > 0.12 ? ramp(t, 0.12, 0.3, 0.92, 0.62) : h;
        if (t > 0.3 && t < 0.66) {
            float band = 0.62 + 0.3 * sin((t - 0.3) / 0.36 * PI);
            float k = along / max(w * 0.42, 4.0);   // one motif every ~0.4 moulding widths
            float egg = bump(fract(k), 0.5, 0.36);
            band += 0.13 * egg * sin((t - 0.3) / 0.36 * PI);
            h = band;
        }
        if (t >= 0.66) {
            float beads = bump(fract(along / max(w * 0.11, 2.0)), 0.5, 0.5);
            h = ramp(t, 0.66, 0.72, 0.62, 0.66) + 0.14 * beads * bump(t, 0.76, 0.05);
            h = t > 0.82 ? ramp(t, 0.82, 1.0, 0.7, 0.3) : h;
        }
        return h;
    }
    if (style == 9) return baroque(t, along, w);
    if (style == 10) {       // ebony: a stepped Dutch profile, machine-cut ripple bands and a wave in the cove
        float ripple = sin(along / max(w * 0.05, 2.5) * 2.0 * PI);
        float wave = sin((along / max(w * 0.3, 4.0) + 0.6 * sin(t * 9.0)) * 2.0 * PI);
        if (t < 0.08) return ramp(t, 0.0, 0.08, 0.7, 0.95);
        if (t < 0.3) return 0.95 + 0.03 * ripple;
        if (t < 0.38) return ramp(t, 0.3, 0.38, 0.95, 0.7);
        if (t < 0.62) return 0.7 - 0.12 * sin((t - 0.38) / 0.24 * PI) + 0.03 * wave;
        if (t < 0.8) return 0.78 + 0.025 * ripple;
        return ramp(t, 0.8, 1.0, 0.78, 0.3);
    }
    if (style == 11) {       // cassetta: raised gilt mouldings round a flat panel, rosettes at the corners
        float h;
        if (t < 0.16) h = 0.68 + 0.3 * bump(t, 0.08, 0.09);
        else if (t < 0.78) {
            h = 0.55;
            vec2 q = vec2(min(along, gLen - along), t * w);
            vec2 d = q - vec2(w * 0.47, w * 0.47);
            float r = length(d) / (w * 0.2);
            if (r < 1.0) h += 0.09 * (1.0 - r) * (0.6 + 0.4 * cos(atan(d.y, d.x) * 8.0)) + 0.05 * bump(r, 0.15, 0.15);
        } else if (t < 0.93) h = 0.62 + 0.18 * bump(t, 0.855, 0.07);
        else h = ramp(t, 0.93, 1.0, 0.62, 0.32);
        return h;
    }
    if (style == 12) {       // white and gold: a white lacquer cove with a gilt sight edge
        if (t < 0.06) return ramp(t, 0.0, 0.06, 0.75, 0.95);
        if (t < 0.84) return 0.95 - 0.32 * sin((t - 0.06) / 0.78 * PI);
        if (t < 0.95) return 0.66 + 0.16 * bump(t, 0.895, 0.055);
        return ramp(t, 0.95, 1.0, 0.66, 0.4);
    }
    if (style == 7) {        // silver: a flat top falling in a long bevel toward the work
        float h = ramp(t, 0.0, 0.08, 0.7, 1.0);
        return t > 0.3 ? ramp(t, 0.3, 1.0, 1.0, 0.25) : h;
    }
    if (style == 8) {        // shadow box: a narrow flat face, then a deep step down to the liner
        float h = ramp(t, 0.0, 0.06, 0.8, 1.0);
        return t > 0.34 ? ramp(t, 0.34, 0.4, 1.0, 0.0) : h;
    }
    // black, white, flat colour: a flat face with eased edges
    return ramp(t, 0.0, 0.12, 0.72, 1.0) - 0.28 * smoothstep(0.86, 1.0, t);
}

/** How deep the moulding stands at its sight edge, in moulding widths (the shadow it casts). */
float depth(int style) {
    return style == 8 ? 1.4 : style == 9 ? 0.95 : style == 10 ? 0.7 : style == 11 ? 0.65 : style == 12 ? 0.55 : style == 3 ? 0.75 : style == 6 ? 0.7 : style == 1 ? 0.6 : 0.5;
}

// ---- Materials ---------------------------------------------------------------------------------------

struct Mat { vec3 albedo; float rough; float metal; };

Mat material(int style, float along, float t, float w, float side, float hh) {
    // Texture space: grain runs along each side; every side starts in another part of the texture.
    vec2 uv = vec2(along / (w * 5.0), side * 0.23 + t * 0.2);
    if (style == 1) {        // oak, oiled: the grain a little stronger than in the scan (it is seen small)
        vec3 c = texture(u_oak, uv).rgb, avg = textureLod(u_oak, uv, 9.0).rgb;
        c = max(avg + (c - avg) * 2.2, 0.0) * vec3(0.92, 0.86, 0.78);
        return Mat(c, 0.5, 0.0);
    }
    if (style == 6) {        // walnut, waxed
        vec3 c = texture(u_walnut, uv).rgb, avg = textureLod(u_walnut, uv, 9.0).rgb;
        return Mat(max(avg + (c - avg) * 1.8, 0.0) * 0.85, 0.38, 0.0);
    }
    if (style == 3) {        // gold leaf: square sheets, slightly different, fine cracks, worn to the red bole
        vec2 leaf = vec2(along, t * w) / max(w * 1.6, 8.0);
        float sheet = hash(floor(leaf));
        float crack = smoothstep(0.02, 0.0, min(fract(leaf.x), fract(leaf.y))) * 0.35;
        float wear = smoothstep(0.82, 0.95, vnoise(vec2(along, t * w) * 0.06)) * 0.6;
        vec3 gold = vec3(1.0, 0.77, 0.36) * (0.93 + 0.07 * sheet);
        vec3 bole = vec3(0.45, 0.17, 0.08);
        return Mat(mix(gold * (1.0 - 0.25 * crack), bole, wear), 0.28 + 0.1 * sheet, 1.0 - wear);
    }
    if (style == 9) {        // antique gilding: burnished high points, darkened recesses, punched frieze
        float sheet = hash(floor(vec2(along, t * w) / max(w * 0.6, 8.0)));
        float high = smoothstep(0.55, 0.95, hh);
        vec3 gold = vec3(1.0, 0.76, 0.34) * (0.93 + 0.07 * sheet);
        vec3 patina = vec3(0.33, 0.22, 0.1);
        vec3 c = mix(patina, gold, 0.35 + 0.65 * high);
        float frieze = step(0.46, t) * step(t, 0.56);
        float punch = frieze * step(0.72, hash(floor(vec2(along, t * w) * 0.9)));
        c *= 1.0 - 0.35 * punch;
        float wear = smoothstep(0.85, 0.97, vnoise(vec2(along, t * w) * 0.05)) * high * 0.5;
        c = mix(c, vec3(0.42, 0.16, 0.08), wear);
        return Mat(c, mix(0.5, 0.2, high) + 0.25 * frieze, 1.0 - wear);
    }
    if (style == 10) return Mat(vec3(0.06, 0.045, 0.035), 0.22, 0.0); // ebonised pearwood, polished
    if (style == 11) {       // gilding: burnished mouldings, a matte punched panel
        float panel = step(0.16, t) * step(t, 0.78);
        float sheet = hash(floor(vec2(along, t * w) / max(w * 1.4, 8.0)));
        float punch = panel * step(0.93, hash(floor(vec2(along, t * w) * 0.7)));
        vec3 gold = vec3(1.0, 0.78, 0.38) * (0.95 + 0.05 * sheet) * (1.0 - 0.12 * punch);
        return Mat(gold, mix(0.22, 0.42, panel), 1.0);
    }
    if (style == 12) {       // white lacquer, gilt sight edge
        if (t < 0.84) return Mat(vec3(0.86, 0.85, 0.82), 0.32, 0.0);
        return Mat(vec3(1.0, 0.8, 0.42), 0.25, 1.0);
    }
    if (style == 7) {        // brushed silver: streaks along the side
        float s = vnoise(vec2(along * 0.02, t * w * 1.6));
        return Mat(vec3(0.9, 0.91, 0.93) * (0.92 + 0.1 * s), 0.38 + 0.12 * s, 1.0);
    }
    if (style == 2) return Mat(vec3(0.86, 0.85, 0.82), 0.3, 0.0);
    if (style == 4) return Mat(u_frameColor, 0.45, 0.0);
    if (style == 8) return Mat(t > 0.38 ? vec3(0.07) : vec3(0.05), t > 0.38 ? 0.85 : 0.3, 0.0);
    return Mat(vec3(0.075, 0.072, 0.07), 0.3, 0.0); // gallery black, satin lacquer
}

/**
 * What a surface mirrors (a gallery seen from the wall): the bright ceiling and the picture light
 * above, the dim room straight ahead, a dark floor below. Blurred by roughness.
 */
vec3 room(vec3 r, float rough) {
    float up = smoothstep(-0.35 - rough * 0.4, 0.85 + rough * 0.3, r.y);
    return mix(vec3(0.3, 0.29, 0.27), vec3(1.05, 0.98, 0.88), up);
}

vec3 shade(Mat m, vec3 n) {
    vec3 l = normalize(LIGHT);
    vec3 v = vec3(0.0, 0.0, 1.0);
    vec3 h = normalize(l + v);
    vec3 r = reflect(-v, n);
    float nl = max(dot(n, l), 0.0);
    float shin = mix(220.0, 10.0, m.rough);
    float spec = pow(max(dot(n, h), 0.0), shin) * (shin + 8.0) / 30.0 * nl;
    float fres = 0.04 + 0.5 * pow(1.0 - max(n.z, 0.0), 5.0);
    if (m.metal > 0.5) {
        // Metal: all reflection, tinted by the metal; the picture light as a hot highlight.
        return m.albedo * (room(r, m.rough) * (0.95 - 0.3 * m.rough) + spec * 0.9);
    }
    vec3 diffuse = m.albedo * (0.2 + 0.9 * nl);
    // Lacquer and wax: a clear coat mirroring the room faintly, and the light's highlight.
    vec3 coat = room(r, m.rough) * fres * (1.0 - m.rough) * 1.4 + vec3(spec * 0.12 * (1.0 - 0.6 * m.rough));
    return diffuse + coat;
}

/** The frame's cast shadow at a point inside it ([dt]/[dl]: px from the top/left outer edge). */
float inShadow(float dt, float dl, float m) {
    return m > 0.0 ? castShadow(max(dt - m, 0.0), max(dl - m, 0.0), depth(u_style) * m) : 0.0;
}

/**
 * The vignette at a point [q] px from the work's corner, in a work of [size] px: 1 inside, falling
 * to 0 at the edge over u_fade px. The fade follows a rounded rectangle, so the corners round off
 * instead of pinching, and eases out (smoothstep) so the work melts into the black.
 */
float vignette(vec2 q, vec2 size) {
    if (u_fade <= 0.0) return 1.0;
    float r = min(u_fade, 0.5 * min(size.x, size.y));
    vec2 d = abs(q - 0.5 * size) - (0.5 * size - vec2(r));
    float inside = r - (length(max(d, 0.0)) + min(max(d.x, d.y), 0.0)); // px in from the rounded edge
    return smoothstep(0.0, 1.0, sat(inside / r));
}

/**
 * The work's colour for a projector: exposure [g], the deepest shadows lifted (u_toe) so they stay
 * above the projector's grey black, and saturation (u_sat).
 */
vec3 tone(vec3 c, float g) {
    c *= g;
    float l = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(pow(max(c, 0.0), vec3(u_toe)), c, smoothstep(0.0, 0.55, l));
    l = dot(c, vec3(0.299, 0.587, 0.114));
    return max(mix(vec3(l), c, u_sat), 0.0);
}

void main() {
    vec2 p = gl_FragCoord.xy - u_rect.xy;
    vec2 sz = u_rect.zw;
    float dl = p.x, db = p.y, dr = sz.x - p.x, dt = sz.y - p.y;
    float e = min(min(dl, db), min(dr, dt));
    float m = u_inset.x;
    float mat = u_inset.y;
    float win = m + mat + u_slip;   // where the work's window starts
    float cover = 1.0;
    vec3 c;
    if (u_style == 13 && e < m) {
        // A vignette has no moulding; a band here (the web preview only) is plain black, so the
        // browser's scaling of the two preview canvases can't let the work's edge show through.
        o = u_window > 0.5 ? vec4(0.0, 0.0, 0.0, u_alpha) : vec4(0.0);
        return;
    } else if (e < m) {
        // Which side (mitred corners), the inward direction on screen, and where along it we are.
        float side; vec2 inward; float along;
        if (e == db) { side = 0.0; inward = vec2(0.0, 1.0); along = p.x; }
        else if (e == dr) { side = 1.0; inward = vec2(-1.0, 0.0); along = p.y; }
        else if (e == dt) { side = 2.0; inward = vec2(0.0, -1.0); along = sz.x - p.x; }
        else { side = 3.0; inward = vec2(1.0, 0.0); along = sz.y - p.y; }
        float t = e / m;
        gLen = (side == 0.0 || side == 2.0) ? sz.x : sz.y;
        float dtt = 0.5 / m;
        float slope = (profile(u_style, t + dtt, along, m) - profile(u_style, t - dtt, along, m)) / (2.0 * dtt);
        float da = 0.75;
        float slopeA = (profile(u_style, t, along + da, m) - profile(u_style, t, along - da, m)) / (2.0 * da) * m;
        // Height in px = profile * depth * width: the slope across the side and along it.
        float k = depth(u_style) * 0.9;
        vec2 along2 = vec2(-inward.y, inward.x);
        vec2 grad = (slope * inward + slopeA * along2) * k;
        vec3 n = normalize(vec3(-grad, 1.0));
        Mat mt = material(u_style, along, t, m, side, profile(u_style, t, along, m));
        c = shade(mt, n);
        // The very outer edge falls into darkness (the frame's side, seen almost edge-on).
        c *= smoothstep(0.0, 1.6, e);
    } else if (e < m + mat) {
        // Passepartout: a matte board, its 45° bevel cut showing the white core at the window.
        // Kept below the work's white (MAT_LEVEL): on a projector it must never outshine the work.
        float toWindow = m + mat - e;
        vec3 mc = u_matColor;
        float bevelW = clamp(mat * 0.035, 1.2, 4.0);
        if (toWindow < bevelW) {
            // The bevel faces the work: the bottom one looks up into the light, the top one away.
            float up = (e == db) ? 1.0 : (e == dt) ? -1.0 : 0.0;
            float lr = (e == dl) ? 1.0 : (e == dr) ? -1.0 : 0.0;
            float lit = 0.92 + 0.16 * up - 0.06 * lr;
            mc = mix(vec3(0.95, 0.94, 0.9), mc, 0.15) * lit;
        }
        c = mc * (0.92 + 0.08 * (p.y / sz.y)) * MAT_LEVEL;
        float contact = m > 0.0 ? exp(-(e - m) / max(m * 0.08, 1.2)) : 0.0;
        c *= sat(1.0 - inShadow(dt, dl, m) - 0.3 * contact);
    } else if (e < win) {
        // The slip: a narrow liner between the frame (or passepartout) and the painting.
        float toWindow = win - e;
        float up = (e == db) ? 1.0 : (e == dt) ? -1.0 : 0.0;
        vec3 n = vec3(0.0, 0.0, 1.0);
        if (toWindow < 1.6) n = normalize(vec3(0.0, 0.55 * up, 1.0)); // the slip's bevel into the work
        if (u_slipStyle == 2) c = shade(Mat(vec3(1.0, 0.78, 0.38), 0.3, 1.0), n);
        else if (u_slipStyle == 3) c = shade(Mat(vec3(0.05), 0.4, 0.0), n);
        else {
            float weave = 0.5 + 0.5 * sin(p.x * 2.4) * sin(p.y * 2.4);
            c = shade(Mat(vec3(0.86, 0.81, 0.7) * (0.94 + 0.06 * weave) * 0.88, 0.9, 0.0), n);
        }
        float contact = (m + mat) > 0.0 ? exp(-(e - m - mat) / 1.2) : 0.0;
        c *= sat(1.0 - inShadow(dt, dl, m) - 0.35 * contact);
    } else if (u_window > 0.5) {
        // The work is drawn underneath (web preview): only darken it where the frame shades it.
        float s = 0.28 * u_edge * exp(-(e - win) / 2.0) + inShadow(dt, dl, m);
        s = 1.0 - (1.0 - sat(s)) * vignette(p - vec2(win), sz - 2.0 * vec2(win));
        o = vec4(0.0, 0.0, 0.0, sat(s) * u_alpha);
        return;
    } else {
        vec2 inner = sz - 2.0 * vec2(win);
        vec2 uv = (p - vec2(win)) / inner;
        vec2 t0 = vec2(mix(u_crop0.x, u_crop0.z, uv.x), mix(u_crop0.y, u_crop0.w, 1.0 - uv.y));
        vec2 t1 = vec2(mix(u_crop1.x, u_crop1.z, uv.x), mix(u_crop1.y, u_crop1.w, 1.0 - uv.y));
        c = mix(tone(texture(u_tex0, t0).rgb, u_gain.x), tone(texture(u_tex1, t1).rgb, u_gain.y), u_mix) * (0.92 + 0.08 * uv.y);
        // The work sits in the window: a hairline of shadow all round, and the frame's cast shadow.
        c *= sat(1.0 - 0.28 * u_edge * exp(-(e - win) / 2.0) - inShadow(dt, dl, m));
        // Vignette: the work's cover falls off toward its edges, so it fades into the wall (the
        // projected black) and into whatever hangs beneath during a change. Dithered against banding.
        cover = vignette(p - vec2(win), inner);
        if (cover < 1.0) cover = sat(cover + (hash(gl_FragCoord.xy) - 0.5) / 255.0 * sign(cover));
    }
    c *= u_light;
    float a = u_alpha * cover;
    o = vec4(c * a, a);
}
