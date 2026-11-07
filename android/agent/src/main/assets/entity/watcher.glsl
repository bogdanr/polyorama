// The Watcher (Red Eye): an ancient machine eye, a lens assembly turned on a lathe and seen through
// a long lens. Outside in: a polished outer chamfer; a blasted-titanium housing with a ring of
// engraved glyphs in an unknown script (they ignite one by one); a groove; a black anodised barrel
// with white graduations; a mirror chamfer; a bezel of steel brushed in circles; a dark lip; then
// coated glass over nine iris blades, two inner lens elements and the core: a hot white centre in
// red light that stays inside the aperture. The whole assembly turns toward the person it watches
// ([uGazeX/Y], the tangent of the angle): parts at different depths shift against each other and
// the studio's highlights slide over the metal. All edges analytic, lines >= 3 px.
uniform float uGazeX;
uniform float uGazeY;
uniform float uGlyphs;  // 0..1 glyphs lit round the ring, from the top, clockwise
uniform float uOpen;    // 0..1 (overshoots) the iris
uniform float uCore;    // 0..1 the core awake
uniform float uLevel;   // 0..1 its voice and breath
uniform float uPupil;   // ~1 the hot centre's size
uniform float uRing;    // rad, the glyph ring's turn
uniform float uThink;   // 0..1
uniform float uTool;    // 0..1 a tool's ring, -1 none
uniform float uWave;    // rad, where its speech runs round the glyphs
uniform float uSpeak;   // 0..1

const float R_OUT = 290.0;
const float R_FACE = 282.0;
const float R_GROOVE = 252.0;
const float R_TICKS = 249.0;
const float R_CHAMFER = 226.0;
const float R_BEZEL = 218.0;
const float R_LIP = 176.0;
const float R_GLASS = 168.0;
const float NG = 44.0;

// the assembly's height over the wall plane at radius r, and its slope
vec2 prof(highp float r) {
    if (r > R_FACE) return vec2(8.0 * (R_OUT - r) / 8.0, -1.0);
    if (r > R_GROOVE) { float u = (r - R_GROOVE) / (R_FACE - R_GROOVE); return vec2(12.0 + 5.0 * sin(PI * u), 5.0 * PI / (R_FACE - R_GROOVE) * cos(PI * u)); }
    if (r > R_TICKS) return vec2(2.0, 0.0);
    if (r > R_CHAMFER) return vec2(6.0, 0.0);
    if (r > R_BEZEL) return vec2(6.0 + 12.0 * (R_CHAMFER - r) / 8.0, -1.5);
    if (r > R_LIP) { float u = (r - R_LIP) / (R_BEZEL - R_LIP); return vec2(18.0 + 9.0 * sin(PI * u), 9.0 * PI / (R_BEZEL - R_LIP) * cos(PI * u)); }
    if (r > R_GLASS) return vec2(18.0 - 26.0 * (R_LIP - r) / 8.0, 26.0 / 8.0);
    // the front element: a deep meniscus (its reflections small, bent and crisp, as on a real lens)
    float u = r / R_GLASS;
    return vec2(-10.0 + 46.0 * (1.0 - u * u), -92.0 * u / R_GLASS);
}

// the engraved glyph band and the graduations, baked once (watcher_atlas.glsl): x = angle from -PI,
// y = radius from R_TICKS_IN over R_ATLAS. R glyph stroke, G the glyph's own brightness, B the ticks.
uniform sampler2D uAtlas;
const float R_TICKS_IN = 226.0;
const float R_ATLAS = 56.0;
// the core's light: a blackbody ramp, white-hot at 1 through yellow and orange to deep red at 0
vec3 bb(float x) { return vec3(1.0, 0.06 + 0.94 * sstep(0.18, 0.9, x), 0.02 + 0.9 * sstep(0.6, 1.0, x)); }


vec4 atlas(highp float a, highp float r) { return texture(uAtlas, vec2((a + PI) / TAU, (r - R_TICKS_IN) / R_ATLAS)); }

void main() {
    highp vec2 p = here();
    highp float rp = length(p);
    if (rp > R_OUT + 2.0) { o = none(); return; }
    vec2 g = vec2(uGazeX, uGazeY);
    vec3 V = vec3(0.0, 0.0, -1.0);
    // where on the turned assembly this pixel lands (its raised parts shift toward the gaze)
    highp vec2 q = p;
    q = p - g * prof(length(p)).x;   // one step: the heights are small against the radii
    highp float r = max(length(q), 1e-3);
    vec2 er = q / r;
    vec2 pr = prof(r);
    vec3 n = turn(normalize(vec3(-pr.y * er, 1.0)), g);
    float L = uLight, RIM = uRim;
    float level = uCore * (0.5 + 0.5 * uLevel);
    vec3 red = vec3(1.0, 0.06, 0.02);
    vec3 col = vec3(0.0);
    float angTop = fract(atan(q.x, -q.y) / TAU + 1.0);   // 0 at the top, clockwise

    if (r > R_FACE) {
        // polished outer chamfer: a crisp ring of the rim and key lights
        col = env(reflect(V, n), 0.0) * vec3(0.78, 0.77, 0.75) * 0.9;
    } else if (r > R_GROOVE) {
        // blasted titanium, its fine grain, and the glyph ring engraved into it
        highp float a = atan(q.y, q.x) + uRing;
        float cell = mod(floor((a + PI) / TAU * NG), NG);
        float aw = mod(a + PI, TAU) - PI;
        vec4 at = atlas(aw, r);
        // blasted titanium: grain, and the odd facet of the blast catching the key (it moves as it turns)
        vec3 rd = reflect(V, n);
        col = env(rd, 3.0) * vec3(0.62, 0.6, 0.58) * 0.22 * (0.82 + 0.36 * at.a) + vec3(0.012) * L;
        if (at.a > 0.94) col += env(rd, 1.0) * 0.5;
        // the cut: its wall facing the key is lit, the far one in shadow (the stroke sampled 1.4 px toward the key)
        vec2 kd = normalize(vec2(-0.55, -0.62));
        vec2 et = vec2(-er.y, er.x);
        float sh = atlas(aw + dot(et, kd) * 1.4 / r, r + dot(er, kd) * 1.4).r;
        float stroke = at.r;
        col += vec3(0.55, 0.53, 0.5) * 0.35 * L * max(sh - stroke, 0.0);
        col *= 1.0 - 0.6 * max(stroke - sh, 0.0);
        if (stroke > 0.004) {
            // lit in turn from the top; while lighting they stutter like a powering circuit
            float ig = clamp((uGlyphs * 1.12 - angTop) / 0.08, 0.0, 1.0);
            if (ig > 0.0 && ig < 1.0) ig *= step(0.35, hash(vec2(cell, floor(uT * 24.0))));
            float bump = pow(0.5 + 0.5 * cos(angTop * TAU - uWave), 8.0);
            float b = ig * (0.3 + 0.12 * uThink + 0.55 * uSpeak * bump) * at.g;
            vec3 hot = mix(vec3(0.95, 0.16, 0.05), vec3(1.0, 0.55, 0.3), 0.4 * uSpeak * bump);
            // unlit: a dark engraving
            col = mix(col, col * 0.2 + hot * b, stroke);
        }
    } else if (r > R_TICKS) {
        col = vec3(0.002);   // the groove: no light reaches it
    } else if (r > R_CHAMFER) {
        // black anodised barrel with white graduations and a red index
        col = env(reflect(V, n), 2.0) * 0.05 + vec3(0.004);
        float tick = atlas(atan(q.y, q.x), r).b;
        col = mix(col, vec3(0.62, 0.61, 0.6) * (0.08 + 0.55 * L), tick);
        float dot_ = cover(length(q - vec2(0.0, -236.0)) - 3.6);
        col = mix(col, vec3(0.9, 0.08, 0.04) * (0.2 + 0.7 * L), dot_);
    } else if (r > R_BEZEL) {
        // a mirror chamfer
        col = env(reflect(V, n), 0.0) * vec3(0.92, 0.92, 0.94) * 0.95;
    } else if (r > R_LIP) {
        // steel brushed in circles: its highlights run out radially (five looks across the grain)
        vec3 n0 = normalize(vec3(-pr.y * er, 1.0));
        vec3 acc = vec3(0.0);
        // two looks across the brushing, either side of the true normal: the highlight runs out radially
        acc += env(reflect(V, turn(normalize(n0 + vec3(er * 0.11, 0.0)), g)), 1.0);
        acc += env(reflect(V, turn(normalize(n0 - vec3(er * 0.11, 0.0)), g)), 1.0);
        float lathe = 0.95 + 0.05 * hash(vec2(floor(r * 0.7), 5.0));
        col = acc * 0.5 * vec3(0.86, 0.87, 0.9) * lathe + vec3(0.01) * L;
        col += red * level * 0.14 * sstep(R_LIP + 22.0, R_LIP, r);
    } else if (r > R_GLASS) {
        // the dark lip falling to the glass, its inner face lit red by the core
        col = env(reflect(V, n), 2.0) * 0.08 + red * level * 0.45 * (1.0 - (r - R_GLASS) / 8.0);
    } else {
        // ---- inside the glass --------------------------------------------------------------
        float u = r / R_GLASS;
        float mag = 1.0 + 0.1 * (1.0 - u * u);   // the front element magnifies a little
        // the iris, behind the glass: nine curved blades
        highp vec2 qi = (p + g * 16.0) / mag;
        float open = clamp(uOpen, 0.0, 1.08);
        float a = min(mix(10.0, 158.0, open), 166.0);
        float twist = (1.0 - open) * 1.1 + 0.3;
        float dmax = -1e3, imax = 0.0, seam = 1e3;
        vec2 nn = vec2(cos(twist), sin(twist));
        const mat2 STEP9 = mat2(0.76604444, 0.64278761, -0.64278761, 0.76604444);   // 40 degrees
        // well inside the aperture no blade reaches (every blade's edge is at least [a] out): skip them
        int nb = length(qi) < a - 3.0 ? 0 : 9;
        for (int i = 0; i < nb; i++) {
            vec2 tt = vec2(-nn.y, nn.x);
            float t = dot(qi, tt);
            float di = dot(qi, nn) - a - 0.32 * t * t / max(a, 20.0);
            if (di > dmax) { dmax = di; imax = float(i); }
            if (t > a * 0.36) seam = min(seam, abs(di));
            nn = STEP9 * nn;
        }
        float blades = cover(-dmax);
        // the deep inside: two lens elements' edges and the core, which aims at the person
        vec3 inner = vec3(0.0);
        vec2 qc = p - g * 95.0;
        float rc = length(qc);
        float reach = (56.0 + 40.0 * uLevel) * (0.35 + 0.65 * uCore);
        float glow = exp(-rc * rc / (reach * reach) * 1.7);
        float g2 = glow * glow, g4 = g2 * g2;   // exp(-9x) ~ glow^5.3
        inner += red * glow * level * 1.35 + vec3(1.0, 0.36, 0.1) * g4 * glow * level * 0.75;
        // the hot centre: a blackbody, white at its heart through yellow and orange into the red
        float rh = (5.5 + 6.0 * uLevel) * uPupil * uCore;
        float heat = 1.0 - sstep(0.0, rh * 1.8, rc);
        inner += bb(heat) * heat * min(1.0, level * 1.3) * 1.2;
        float e1 = length((p + g * 33.0) / mag), e2 = length((p + g * 53.0) / mag);
        inner += (red * sqrt(glow) * 0.6 * level + vec3(0.02) * L) * (line(e1 - 128.0, 1.6) + line(e2 - 92.0, 1.6));
        if (uTool >= 0.0) inner += vec3(1.0, 0.5, 0.25) * line(rc - (14.0 + 140.0 * uTool), 2.0) * pow(1.0 - uTool, 1.5);
        // the blades: black, each at its own slight tilt (a different sheen), lit red near the
        // aperture, a bright bevelled edge, the next blade's edge showing as a seam
        vec3 bl = vec3(0.0);
        if (blades > 0.0) {
            float th = imax * TAU / 9.0 + twist;
            vec3 bn = turn(normalize(vec3(vec2(cos(th), sin(th)) * (0.06 + 0.05 * hash1(imax)), 1.0)), g);
            bl = env(reflect(V, bn), 2.0) * 0.07 + vec3(0.006);
            // only the edge nearest the light is warmed by it, as metal would be
            bl += red * exp(-dmax / 7.0) * level * 0.12;
            vec2 nn = vec2(cos(th), sin(th));
            vec3 bev = env(reflect(V, turn(normalize(vec3(-nn * 0.9, 0.45)), g)), 1.0) * 0.6;
            // the bevel: the key's crisp edge, and the core's red where the bevel faces it
            vec2 toCore = normalize(-qi + g * 79.0);
            bev += red * level * 0.28 * max(0.0, dot(-nn, toCore)) * exp(-length(qi - g * 79.0) / 160.0);
            bl += bev * line(dmax - 1.6, 1.6);
            // each blade's own sheen: a broad reflection across its slight tilt, darker toward its pivot
            bl *= 1.1 - 0.45 * sstep(8.0, 110.0, dmax);
            bl *= 1.0 - 0.75 * cover(seam - 0.9);
        }
        col = mix(inner, bl, blades);
        // the glass itself: the window softbox crisp in its front surface, a tinted ghost from its back
        vec3 ng = turn(normalize(vec3(-pr.y * er, 1.0)), g);
        float F = fresnel(0.04, ng.z);
        vec3 rd = reflect(V, ng);
        col += window(rd) * F * 2.4 * 2.2 + env(rd, 1.0) * F * 0.5;
        col *= cover(r - R_GLASS);
    }
    // real parts never meet seamlessly: a dark groove at every boundary
    float gr = max(max(line(r - R_FACE, 1.1), line(r - R_CHAMFER, 1.0)), max(line(r - R_BEZEL, 1.0), line(r - R_LIP, 1.0)));
    col *= 1.0 - 0.85 * gr;
    col = shoulder(col);
    // the body is no darker than the veil around it: it emerges from the dark, never cut out of the wall
    float body = cover(rp - R_OUT) * clamp(uVeil / 0.97, 0.0, 1.0);
    float glow = max(col.r, max(col.g, col.b));
    o = lit(dither(col), max(body, min(glow, 1.0) * cover(rp - R_OUT)));
}
