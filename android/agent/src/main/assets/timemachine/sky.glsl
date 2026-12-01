// The sky overhead (plan time-machine v1): what a projector on the ceiling shows of a world. The walls
// show the world's horizon; up here is the same sky looked at from below: its colour climbing to the
// zenith, the glow on the sun's side, clouds drifting on a plane high above, stars where the world has
// them, and who flies over (pterosaurs, hawks circling, birds, craft with their lights). Every age has
// its own; no word, no flash. Per pixel but small: three noise fetches, a star cell and three flyers.
// The stone age's night, Bucharest between the wars and the laboratory (ages 6 to 8) are drawn by
// late(), and nothing of the first six runs for them.

uniform vec3 u_skyTop;
uniform vec3 u_skyMid;
uniform vec3 u_skyLow;
uniform vec3 u_glowCol;
uniform vec3 u_sunCol;
uniform vec3 u_cloud;
uniform vec3 u_sunDir;      // towards the sun, in the machine's frame
uniform float u_stars;      // 0..1
uniform float u_era;        // TimeMachine.ERAS index: 0 dinosaurs, 1 ice, 2 egypt, 3 castle, 4 home, 5 future,
                            // 6 the stone age, 7 Bucharest between the wars, 8 the laboratory
uniform float u_alpha;      // 0..1: how much of the world is there (it comes out of the light)
uniform float u_bright;

const float PLANE = 1.2;    // the clouds' and the flyers' plane, this high (wall widths)

/** Three octaves of noise, each turned against the last (no grain along the axes). */
float fbm(vec2 p) {
    mat2 m = mat2(1.62, 1.18, -1.18, 1.62);
    float a = vnoise(p) * 0.52; p = m * p + 5.3;
    a += vnoise(p) * 0.30; p = m * p + 1.7;
    a += vnoise(p) * 0.18;
    return a;
}

/** A flyer seen from below, heading +y, its half span = 1: the coverage 0..1 at q; [flap] -1..1. */
float wings(vec2 q, float flap, float sweep, float chord0, float aa) {
    float ax = abs(q.x);
    float span = 0.80 + 0.20 * flap;
    float lead = 0.10 - sweep * ax * ax;                       // the leading edge bends back
    float chord = mix(chord0, 0.06, sat(ax / span));
    float w = smoothstep(span + aa, span - aa, ax)
            * smoothstep(-aa, aa, lead - q.y) * smoothstep(-aa, aa, q.y - (lead - chord));
    float body = smoothstep(1.0 + aa * 8.0, 1.0 - aa * 8.0, length(vec2(q.x / 0.075, (q.y + 0.04) / 0.36)));
    return max(w, body);
}

/** One flyer of this age: coverage (x) and its own light (y, the future's craft). */
vec2 flyer(vec2 p, float i, vec2 centre) {
    vec4 r = rnd4(vec2(17.0 + i * 3.0, 5.0 + u_era * 7.0));
    float era = u_era;
    vec2 at; float head; float size; float flap; float sweep = 0.35; float chord = 0.30;
    if (era > 1.5 && era < 2.5) {
        // Egypt: hawks circling high on the warm air
        float rad = 0.35 + 0.35 * r.x;
        float a = u_time * (0.10 + 0.06 * r.y) * (r.z < 0.5 ? -1.0 : 1.0) + r.w * TAU;
        at = centre + vec2(r.y - 0.5, r.w - 0.5) * 0.8 + rad * vec2(cos(a), sin(a));
        head = a + (r.z < 0.5 ? -PI * 0.5 : PI * 0.5);
        size = 0.07;
        flap = sin(u_time * 1.3 + i) > 0.92 ? sin(u_time * 9.0) : 1.0;   // mostly gliding, a few beats now and then
        sweep = 0.20; chord = 0.26;
    } else {
        // the others cross the sky on a straight line, now and then
        float L = 16.0;
        float v = era > 4.5 ? 0.22 : (era < 0.5 ? 0.10 : 0.16);
        float s = mod(u_time * v + r.x * L, L) - L * 0.5;
        head = r.y * TAU;
        vec2 dir = vec2(sin(head), cos(head));
        at = centre + vec2(dir.y, -dir.x) * (r.z - 0.5) * 1.2 + dir * s;
        head = -head;
        if (era < 0.5) { size = 0.20; flap = sin(u_time * 1.6 + i * 2.0); sweep = 0.30; chord = 0.34; }
        else if (era > 4.5) { size = 0.10; flap = 0.0; }
        else { size = 0.06; flap = sin(u_time * (7.0 + 2.0 * r.w) + i); }
    }
    vec2 q = rot(head) * (p - at) / size;
    if (dot(q, q) > 2.5) return vec2(0.0);
    float aa = fwidth(q.x) * 1.2 + 0.004;
    if (era > 4.5) {
        // a craft: a long hull and its lights (white ahead, red and green at the tips, a slow blink-free pulse)
        float hull = smoothstep(1.0 + aa * 6.0, 1.0 - aa * 6.0, length(vec2(q.x / 0.22, q.y / 0.75)));
        float fins = smoothstep(aa, -aa, abs(q.y + 0.35 - 0.3 * abs(q.x)) - 0.08) * smoothstep(0.62 + aa, 0.62 - aa, abs(q.x));
        float lights = 0.0;
        lights += exp(-dot(q - vec2(0.0, 0.72), q - vec2(0.0, 0.72)) * 300.0);
        lights += exp(-dot(vec2(abs(q.x), q.y) - vec2(0.58, -0.25), vec2(abs(q.x), q.y) - vec2(0.58, -0.25)) * 300.0);
        return vec2(max(hull, fins), lights * (0.75 + 0.25 * sin(u_time * 1.5 + i)));
    }
    float c = wings(q, flap, sweep, chord, aa);
    if (era < 0.5) {
        // a pterosaur: the long beak ahead and the crest behind its head
        float beak = smoothstep(aa, -aa, abs(q.x) - 0.04 * sat((0.95 - q.y) / 0.6)) * step(0.3, q.y) * step(q.y, 0.95);
        float crest = smoothstep(aa, -aa, abs(q.x) - 0.03) * step(0.10, q.y) * step(q.y, 0.42);
        c = max(c, max(beak, crest));
    } else {
        // a bird's tail
        float tail = smoothstep(aa, -aa, abs(q.x) - 0.04 - 0.10 * sat(-q.y - 0.25)) * step(q.y, -0.25) * step(-0.55, q.y);
        c = max(c, tail);
    }
    return vec2(c, 0.0);
}

/** A star cell: [scale] cells to the plane's unit, one cell in [density] lit, [sharp] the point's tightness; a slow breath, never a blink. */
vec3 starCell(vec2 p, float scale, float density, float sharp, float salt) {
    vec2 sc = p * scale;
    vec4 r = rnd4(sc + salt);
    vec2 f = fract(sc) - 0.5 - (r.yz - 0.5) * 0.6;
    float star = step(1.0 - density, r.x) * exp(-dot(f, f) * sharp) * (0.35 + 0.65 * r.w * r.w);
    return mix(vec3(0.74, 0.84, 1.0), vec3(1.0, 0.90, 0.74), step(0.72, r.w)) * star * (0.80 + 0.20 * sin(u_time * (0.4 + r.w) + r.x * 40.0));
}

/**
 * The ceilings of the three later ages; [col] comes in as the sky's colour with the moon's glow.
 * Six noise fetches in the stone age, five over Bucharest, one in the laboratory.
 */
vec3 late(vec3 d, float e, vec2 p, vec2 centre, vec3 col) {
    float high = smoothstep(0.15, 0.6, e);
    if (u_era < 6.5) {
        // the stone age: a clear summer night with no lamp for a thousand miles. The Milky Way crosses
        // the sky, made of stars (the smallest only in it) over a faint light with dark lanes of dust
        vec2 w = rot(0.55) * p + vec2(0.0, 0.12);
        float band = exp(-w.y * w.y * 15.0);
        float lanes = vnoise(vec2(w.x * 1.7 + 20.0, w.y * 5.0)) * 0.65 + vnoise(w * vec2(5.0, 11.0) + 3.0) * 0.35;
        float mw = band * smoothstep(0.30, 0.62, lanes + 0.25 * exp(-w.y * w.y * 60.0));
        col += vec3(0.050, 0.060, 0.105) * mw * high;
        vec3 stars = starCell(p, 30.0, 0.16, 260.0, 91.0) * 1.15
            + starCell(p, 58.0, 0.10 + 0.34 * mw, 150.0, 37.0) * 0.62
            + starCell(p, 96.0, 0.62 * mw, 70.0, 59.0) * 0.40;
        col += stars * u_stars * high;
        // the moon where the walls have it, when the ceiling reaches that low
        float md = 1.0 - dot(d, u_sunDir);
        col = mix(col, u_sunCol * 0.92, smoothstep(0.00070, 0.00058, md) * step(0.0, d.y));
        // a shooting star now and then, slow: it draws its line in two seconds and fades in two more
        float T = 41.0;
        float n = floor(u_time / T);
        float u = u_time - n * T;
        if (u < 4.2) {
            vec4 r = rnd4(vec2(n * 3.0 + 2.0, 143.0));
            float ang = r.z * TAU;
            vec2 dir = vec2(cos(ang), sin(ang));
            vec2 q = p - (centre + (r.xy - 0.5) * vec2(1.2, 0.6) - dir * 0.35);
            float along = dot(q, dir);
            float head = 0.70 * smoothstep(0.0, 2.2, u);
            float tail = sat((along - head + 0.42) / 0.42) * step(along, head);
            float across = abs(dot(q, vec2(-dir.y, dir.x)));
            float line = smoothstep(0.0042, 0.0022, across) * tail * tail;
            col += vec3(0.90, 0.95, 1.0) * line * smoothstep(0.0, 1.1, u) * smoothstep(4.2, 2.6, u) * 0.85;
        }
    } else if (u_era < 7.5) {
        // Bucharest in 1930: the town's lamps warm the sky low down and put out the small stars
        col += vec3(0.34, 0.19, 0.07) * (1.0 - e) * (1.0 - e) * (1.0 - e) * 0.55;
        col += starCell(p, 30.0, 0.055, 260.0, 91.0) * u_stars * high;
        // thin cloud in long streaks, drifting, lit from below by the streets
        vec2 cp = rot(0.35) * p * vec2(1.1, 7.5) + vec2(0.016, 0.004) * u_time;
        float c = fbm(cp);
        float cover = smoothstep(0.595, 0.622, c);
        col = mix(col, vec3(0.22, 0.135, 0.065) * (0.60 + 3.0 * sat(c - 0.595)), cover * 0.85);
        // one biplane crossing slowly, the town's light on its wings and its lamps lit
        vec4 r = rnd4(vec2(23.0, 61.0));
        float L = 9.0;
        float s = mod(u_time * 0.045 + r.x * L, L) - L * 0.5;
        float head = 0.9 + r.y * 1.4;
        vec2 dir = vec2(sin(head), cos(head));
        vec2 q = rot(-head) * (p - (centre + vec2(dir.y, -dir.x) * (r.z - 0.5) * 0.5 + dir * s)) / 0.105;
        if (dot(q, q) < 2.5) {
            float aa = fwidth(q.x) * 1.2 + 0.004;
            float plane = wings(q, 1.0, 0.0, 0.30, aa);
            float tail = smoothstep(0.34 + aa, 0.34 - aa, abs(q.x)) * smoothstep(aa, -aa, abs(q.y + 0.52) - 0.07);
            float boom = smoothstep(aa, -aa, abs(q.x) - 0.05) * step(q.y, 0.0) * step(-0.56, q.y);
            col = mix(col, vec3(0.34, 0.25, 0.15), max(plane, max(tail, boom)) * 0.95);
            vec2 tip = vec2(abs(q.x), q.y) - vec2(0.93, -0.03);
            col += mix(vec3(1.0, 0.16, 0.10), vec3(0.15, 1.0, 0.35), step(0.0, q.x)) * smoothstep(0.075, 0.045, length(tip));
            col += vec3(1.0, 0.92, 0.75) * smoothstep(0.085, 0.055, length(q - vec2(0.0, 0.30)));
        }
    } else {
        // the laboratory: a glass roof on iron ribs, sixteen spokes from the hub and straight bars from
        // spoke to spoke, the lamps' light on their edges; the stars beyond the glass
        col = vec3(0.004, 0.006, 0.013) + starCell(p, 30.0, 0.11, 260.0, 91.0) * 0.9;
        float rr = length(p);
        float sect = TAU / 16.0;
        float da = abs(mod(atan(p.y, p.x) + sect * 0.5, sect) - sect * 0.5);     // from the nearest spoke
        float spoke = rr * sin(da);
        float ap = rr * cos(sect * 0.5 - da);                                     // across the bars
        float bar = abs(mod(ap + 0.17, 0.34) - 0.17);
        float ribD = min(min(spoke - 0.0085, bar - 0.0060), abs(rr - 0.062) - 0.012);   // and the hub's ring
        ribD = rr < 0.05 ? 0.014 - rr : ribD;                                     // its boss
        float rib = smoothstep(0.0012, -0.0012, ribD);
        float edge = rib * smoothstep(-0.0058, -0.0034, ribD);
        col = mix(col, vec3(0.050, 0.034, 0.022), rib);
        col += vec3(0.50, 0.31, 0.13) * edge * (0.45 + 0.55 / (1.0 + rr * rr * 2.5));
        // a scale etched in the glass round the hub, turning as slowly as a clock's hand
        float ta = atan(p.y, p.x) + u_time * 0.012;
        float tk = abs(mod(ta + TAU / 96.0, TAU / 48.0) - TAU / 96.0) * rr;
        float longer = step(abs(mod(ta + TAU / 16.0, TAU / 8.0) - TAU / 16.0), TAU / 96.0);
        float scale = smoothstep(0.0036, 0.0020, tk) * step(0.196 - 0.022 * longer, rr) * step(rr, 0.232);
        scale = max(scale, smoothstep(0.0036, 0.0020, abs(rr - 0.235)));
        col = mix(col, vec3(0.22, 0.80, 0.95), scale * (1.0 - rib) * 0.80);
        // four lamps hanging under the roof, seen from below: the bulb, its shade's dark hollow and the rim
        for (int i = 0; i < 4; i++) {
            float fi = float(i);
            float la = PI * 0.25 + fi * PI * 0.5;
            vec2 at = vec2(cos(la), sin(la)) * 0.52 + 0.010 * vec2(sin(u_time * 0.50 + fi * 1.9), cos(u_time * 0.43 + fi * 2.7));
            float ld = length(p - at);
            if (ld < 0.09) {
                float glow = 0.97 + 0.03 * sin(u_time * 0.7 + fi * 2.1);
                col = mix(col, vec3(0.045, 0.026, 0.012), smoothstep(0.070, 0.067, ld));
                col = mix(col, vec3(0.80, 0.45, 0.17), smoothstep(0.0012, -0.0012, abs(ld - 0.062) - 0.0065));
                col = mix(col, vec3(1.0, 0.80, 0.46) * glow, smoothstep(0.034, 0.031, ld));
                col = mix(col, vec3(1.0, 0.95, 0.80) * glow, smoothstep(0.014, 0.011, ld));
            }
        }
    }
    return col;
}

void main() {
    vec3 d = roomRay(v_uv);
    float up = sat(d.y);
    // the sky's colour by how high you look: the zenith is the world's top colour, lower down its middle
    float e = asin(up) / (PI * 0.5);
    vec3 col = mix(u_skyMid, u_skyTop, smoothstep(0.20, 0.95, e));
    col = mix(mix(u_skyLow, u_skyMid, 0.5), col, smoothstep(0.0, 0.25, e));
    float sd = max(dot(d, u_sunDir), 0.0);
    float sd2 = sd * sd; float sd4 = sd2 * sd2;
    col += u_glowCol * (sd4 * sd2 * 0.30 + sd2 * 0.06);

    // the plane of the clouds and of the flyers, high above
    vec2 p = d.xz / max(d.y, 0.10) * PLANE;
    vec3 dc = roomRay(vec2(0.5));
    vec2 centre = dc.xz / max(dc.y, 0.10) * PLANE;

    // the three later ages have their own ceiling
    if (u_era > 5.5) {
        col = late(d, e, p, centre, col) * (u_alpha * u_bright);
        o_frag = vec4(max(col + (hash1(gl_FragCoord.xy) - 0.5) / 255.0 * step(0.004, col.b + col.g), 0.0), 1.0);
        return;
    }

    // stars, fixed in the sky and slowly breathing (never a blink)
    if (u_stars > 0.0) {
        vec2 sc = p * 30.0;
        vec4 r = rnd4(sc + 91.0);
        vec2 f = fract(sc) - 0.5 - (r.yz - 0.5) * 0.6;
        float star = step(1.0 - 0.10 * u_stars, r.x) * exp(-dot(f, f) * 260.0) * (0.35 + 0.65 * r.w * r.w);
        col += vec3(0.80, 0.86, 1.0) * star * (0.80 + 0.20 * sin(u_time * (0.4 + r.w) + r.x * 40.0)) * u_stars * smoothstep(0.15, 0.6, e);
    }

    // the northern lights over the ice: curtains folding slowly across the sky
    if (u_era > 0.5 && u_era < 1.5) {
        float fold = vnoise(vec2(p.x * 0.6 + u_time * 0.008, 3.0)) * 0.9 + vnoise(vec2(p.x * 1.7 - u_time * 0.012, 9.0)) * 0.3;
        float band = p.y * 0.7 + fold - 0.55;
        float rays = 0.45 + 0.55 * vnoise(vec2(p.x * 14.0 + fold * 6.0, u_time * 0.05));
        float curtain = exp(-band * band * 14.0) * rays;
        col += mix(vec3(0.06, 0.70, 0.40), vec3(0.35, 0.25, 0.75), sat(-band * 3.0 + 0.3)) * curtain * 0.42;
    }

    // clouds drifting, lit from the sun's side: where the cloud thins towards the sun its edge is bright
    vec2 wind = vec2(0.012, 0.005) * u_time;
    vec2 cp = p * 3.6 + wind;
    vec2 toSun = normalize(u_sunDir.xz + 1e-4) * 0.05;
    float c = fbm(cp);
    float cs = fbm(cp + toSun);
    // how much sky the clouds cover: the desert sky is nearly clear, the dinosaurs' heavy with them
    float th = u_era < 0.5 ? 0.50 : u_era < 1.5 ? 0.60 : u_era < 2.5 ? 0.68 : u_era < 3.5 ? 0.53 : u_era < 4.5 ? 0.58 : 0.64;
    float cover = smoothstep(th, th + 0.14, c);
    float lit = sat((c - cs) * 7.0 + 0.45);
    float sun = sat(dot(normalize(d.xz + 1e-4), normalize(u_sunDir.xz + 1e-4)) * min(1.0, length(d.xz) * 4.0) * 0.5 + 0.5);
    vec3 cl = mix(u_cloud * 0.30 + u_skyTop * 0.25, u_cloud * (0.75 + 0.35 * sun) + u_glowCol * (0.10 + 0.30 * sd2), lit);
    col = mix(col, cl, cover * 0.88);

    // who flies over: dark against the sky, lit at the edges on the sun's side
    vec3 shade = col * 0.28 + u_skyTop * 0.10;
    for (int i = 0; i < 3; i++) {
        vec2 fl = flyer(p, float(i), centre);
        col = mix(col, shade, fl.x * 0.92);
        col += mix(vec3(1.0, 0.95, 0.85), vec3(0.4, 0.9, 1.0), float(i) * 0.5) * fl.y * 0.8;
    }

    // the world's colours are panel values already (as on the walls' plate); a 1 LSB dither against banding
    col *= u_alpha * u_bright;
    o_frag = vec4(max(col + (hash1(gl_FragCoord.xy) - 0.5) / 255.0 * step(0.004, col.b + col.g), 0.0), 1.0);
}
