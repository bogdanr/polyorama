// The ground underfoot (plan time-machine v1): what a projector on the floor shows of a world, the
// ground the machine has landed on, in the world's light and kept dim (a bright floor would wash out
// the walls). Each age has its own: mud and moss with the tyrant's tracks across it (rain standing in
// them), snow in wind ripples with slow glints, rippled sand, a meadow with flowers, a lawn with
// fireflies at the blue hour, and the future's glass deck over the city's lights; the trodden ground of
// the stone age's camp in its fire's light, Bucharest's wet stone setts under the street lamps, and the
// laboratory's floor with the chalk dial the machine stands on. No word, no flash.

uniform vec3 u_skyTop;
uniform vec3 u_skyMid;
uniform vec3 u_skyLow;
uniform vec3 u_glowCol;
uniform vec3 u_sunDir;      // towards the sun, in the machine's frame
uniform float u_era;        // TimeMachine.ERAS index: 0 dinosaurs, 1 ice, 2 egypt, 3 castle, 4 home, 5 future,
                            // 6 the stone age, 7 Bucharest between the wars, 8 the laboratory
uniform float u_alpha;
uniform float u_bright;

const float DIM = 0.60;     // the floor against the walls

/** Three octaves of noise, each turned against the last (no grain along the axes). */
float fbm(vec2 p) {
    mat2 m = mat2(1.62, 1.18, -1.18, 1.62);
    float a = vnoise(p) * 0.52; p = m * p + 5.3;
    a += vnoise(p) * 0.30; p = m * p + 1.7;
    a += vnoise(p) * 0.18;
    return a;
}

/** A three-toed print, toes ahead (+y), about 0.35 long: how deep, 0..1. */
float print3(vec2 q) {
    float heel = smoothstep(0.085, 0.045, length((q - vec2(0.0, -0.05)) * vec2(1.0, 0.8)));
    float t = 0.0;
    for (int k = -1; k <= 1; k++) {
        vec2 r = rot(float(k) * 0.40) * q;
        float toe = length(vec2(r.x * (1.0 + 2.5 * sat((r.y - 0.12) / 0.12)), max(abs(r.y - 0.11) - 0.10, 0.0)));
        t = max(t, smoothstep(0.034, 0.012, toe));
    }
    return max(heel, t);
}

/** Grass seen from above: tufts of blades at three sizes, turned every which way. */
float grass(vec2 g) {
    float a = vnoise(rot(0.7) * g * 38.0) * 0.40 + vnoise(rot(2.1) * g * 85.0 + 3.0) * 0.35 + vnoise(rot(4.0) * g * 170.0 + 9.0) * 0.25;
    return a * (0.65 + 0.7 * vnoise(g * 6.0 + 1.0));   // clumps
}

/** Tufts of grass seen from above, one to a cell: blades from a middle, long and short, tapering (0..1). */
float tufts(vec2 c) {
    vec4 r = rnd4(c);
    vec2 f = fract(c) - 0.5 - (r.yz - 0.5) * 0.45;
    float turn = atan(f.y, f.x) / TAU * (6.0 + floor(r.w * 5.0)) + r.x * 5.0;
    float reach = (0.26 + 0.20 * r.x) * (0.55 + 0.45 * hash11(floor(turn) + r.w * 31.0));
    return smoothstep(0.06, -0.06, abs(fract(turn) - 0.5) * 2.0 - 0.62 * (1.0 - length(f) / reach)) * (0.55 + 0.45 * r.w);
}

/** A bare foot's print, toes ahead (+y), one long; [side] -1 left, 1 right (the big toe inside): how far outside its edge. */
float foot(vec2 q, float side) {
    q.x *= side;
    float h = sat((q.y + 0.30) / 0.42);
    float sole = length(vec2(q.x + 0.03 * h, q.y - clamp(q.y, -0.30, 0.12))) - mix(0.135, 0.195, h);
    float i = clamp(floor(q.x / 0.092 + 0.5), -2.0, 2.0);
    float toe = length(q - vec2(i * 0.092, 0.415 - 0.050 * (i + 2.0))) - (0.062 - 0.007 * (i + 2.0));
    return min(sole, toe);
}

/** A wolf's paw, toes ahead (+y), one long, the pad and four toes: how far outside its edge. */
float paw(vec2 q) {
    float ax = abs(q.x);
    float pad = length((q - vec2(0.0, -0.17)) * vec2(0.80, 1.0)) - 0.21;
    float toes = min(length(vec2(ax, q.y) - vec2(0.29, 0.10)), length(vec2(ax, q.y) - vec2(0.11, 0.31))) - 0.115;
    return min(pad, toes);
}

/** A trail along [dir] through [o]: the print's own place (xy, in strides' lengths of [size]), which foot (z) and the step's number (w). */
vec4 trail(vec2 g, vec2 o, vec2 dir, float stride, float apart, float size) {
    vec2 l = vec2(dot(g - o, vec2(dir.y, -dir.x)), dot(g - o, dir));
    float k = floor(l.y / stride + 0.5);
    float lr = mod(k, 2.0) < 0.5 ? -1.0 : 1.0;
    return vec4((l.x - lr * apart) / size, (l.y - k * stride) / size, lr, k);
}

void main() {
    vec3 d = roomRay(v_uv);
    // the ground plane, the floor's depth below the eye; distances in wall widths
    vec2 g = d.xz / max(-d.y, 0.08) * u_wall.x;
    // the light that falls on it: the sky's, warmer towards the sun (no direction straight down)
    float sunward = dot(normalize(d.xz + 1e-4), normalize(u_sunDir.xz + 1e-4)) * min(1.0, length(d.xz) * 3.0);
    // by night (2026-11-28, Polyorama is light on black): the ground under the moon, dim and cool
    vec3 light = vec3(0.16, 0.19, 0.27) * (1.0 + 0.25 * sunward);
    vec2 sunXZ = normalize(u_sunDir.xz + 1e-4);
    float era = u_era;
    vec3 col;
    if (era < 0.5) {
        // dinosaurs: wet mud and moss, pebbles, and a tyrant's tracks across it, rain standing in them
        float n = fbm(g * 4.0);
        float moss = smoothstep(0.45, 0.62, fbm(g * 1.6 + 11.0));
        col = mix(vec3(0.30, 0.22, 0.15), vec3(0.20, 0.30, 0.11), moss) * (0.70 + 0.55 * n);
        col *= 0.85 + 0.30 * vnoise(rot(1.1) * g * 60.0);
        vec4 pb = rnd4(g * 26.0);
        vec2 pf = fract(g * 26.0) - 0.5 - (pb.yz - 0.5) * 0.4;
        col = mix(col, vec3(0.42, 0.38, 0.32) * (0.8 + 0.4 * pb.w), step(0.90, pb.x) * smoothstep(0.20, 0.12, length(pf)) * (1.0 - moss));
        vec2 dir = normalize(vec2(0.55, 1.0));
        vec2 l = vec2(dot(g, vec2(dir.y, -dir.x)), dot(g, dir));
        float stride = 0.66;
        float k = floor(l.y / stride + 0.5);
        float lr = mod(k, 2.0) < 0.5 ? -1.0 : 1.0;
        vec2 q = vec2(l.x - lr * 0.14, l.y - k * stride);
        float deep = print3(q);
        // the rim catches the light on the far side from the sun, the floor of the print is in shade
        float rim = print3(q - vec2(dot(sunXZ, vec2(dir.y, -dir.x)), dot(sunXZ, dir)) * 0.02) - deep;
        col *= 1.0 - 0.45 * deep;
        col += vec3(0.20, 0.16, 0.12) * max(rim, 0.0) * 0.8;
        // rain in some of them: the sky's colour, a slow shiver on the water
        float wet = step(0.45, fract(sin(k * 12.9898) * 43758.5453)) * smoothstep(0.4, 0.8, deep);
        vec3 pool = mix(u_skyMid, u_glowCol, 0.45) * (0.75 + 0.30 * vnoise(g * 30.0 + vec2(u_time * 0.20, -u_time * 0.13)));
        col = mix(col, pool, wet * 0.85);
    } else if (era < 1.5) {
        // the ice age: snow in wind ripples, blue in their lee, and glints that come and go slowly
        vec2 w = rot(0.35) * g;
        float rip = w.y * 9.0 + fbm(g * 2.0) * 3.0;
        float ripple = fract(rip);
        float face = smoothstep(0.0, 0.75, ripple) * smoothstep(1.0, 0.85, ripple);   // long sunny face, steep shady lee
        float drift = fbm(g * 1.3 + 4.0);
        col = mix(vec3(0.55, 0.64, 0.86), vec3(0.93, 0.95, 1.0), sat(face * 0.55 + drift * 0.6));
        vec4 r = rnd4(g * 70.0);
        vec2 f = fract(g * 70.0) - 0.5 - (r.yz - 0.5) * 0.5;
        float glint = step(0.975, r.x) * exp(-dot(f, f) * 50.0) * face;
        float ph = fract(r.y + u_time * (0.07 + 0.07 * r.z));
        col += vec3(0.95, 0.97, 1.0) * glint * smoothstep(0.0, 0.5, ph) * smoothstep(1.0, 0.5, ph) * 1.2;
        light = mix(light, vec3(0.20, 0.24, 0.34), 0.5);
    } else if (era < 2.5) {
        // Egypt: sand in wind ripples (a gentle face and a steep one), grains, and a drift running over it
        vec2 w = rot(-0.25) * g;
        float rip = w.y * 15.0 + fbm(g * 1.8) * 2.5 + 0.3 * sin(w.x * 4.0);
        float r1 = fract(rip);
        float face = smoothstep(0.0, 0.8, r1) * smoothstep(1.0, 0.88, r1);
        col = mix(vec3(0.58, 0.42, 0.26), vec3(0.88, 0.72, 0.50), face * 0.75 + 0.25 * fbm(g * 3.0));
        col *= 0.90 + 0.18 * vnoise(g * 240.0);
        float drift = fbm(vec2(w.x * 2.0, w.y * 18.0 - u_time * 0.30)) * fbm(vec2(w.x * 0.8 + u_time * 0.02, w.y * 0.8));
        col += vec3(0.95, 0.82, 0.60) * smoothstep(0.30, 0.50, drift) * 0.12;
    } else if (era < 4.5) {
        // a meadow below the castle, a lawn at home: grass in tufts, flowers in the meadow, fireflies over the lawn
        bool home = era > 3.5;
        float b = grass(g);
        col = home ? mix(vec3(0.05, 0.12, 0.10), vec3(0.20, 0.34, 0.22), b) : mix(vec3(0.12, 0.22, 0.05), vec3(0.42, 0.56, 0.16), b);
        col *= 0.80 + 0.40 * fbm(g * 2.5 + 7.0);
        if (!home) {
            vec4 r = rnd4(g * 16.0 + 7.0);
            vec2 f = fract(g * 16.0) - 0.5 - (r.yz - 0.5) * 0.5;
            float petal = step(0.84, r.x) * smoothstep(0.13, 0.06, length(f)) * (0.6 + 0.4 * smoothstep(0.08, 0.0, length(f)));
            vec3 flower = r.w < 0.4 ? vec3(0.96, 0.94, 0.88) : (r.w < 0.75 ? vec3(1.0, 0.84, 0.25) : vec3(0.72, 0.40, 0.86));
            col = mix(col, flower, petal * 0.9);
            col *= light * 1.25;
        } else {
            col *= mix(light, vec3(0.10, 0.14, 0.24), 0.6) * 1.2;
            // fireflies drifting just above the lawn, each glowing up and down slowly
            vec3 dc = roomRay(vec2(0.5));
            vec2 mid = dc.xz / max(-dc.y, 0.08) * u_wall.x;
            for (int i = 0; i < 10; i++) {
                vec4 r = rnd4(vec2(float(i) * 5.0 + 3.0, 77.0));
                vec2 at = mid + (r.xy - 0.5) * vec2(1.1, 0.7)
                    + 0.18 * vec2(sin(u_time * (0.11 + 0.07 * r.z) + r.w * 9.0), cos(u_time * (0.09 + 0.06 * r.w) + r.z * 7.0));
                float pulse = smoothstep(0.15, 1.0, 0.5 + 0.5 * sin(u_time * (0.7 + 0.5 * r.z) + r.w * 20.0));
                vec2 dd = g - at;
                float q = dot(dd, dd);
                col += vec3(1.0, 0.86, 0.38) * pulse * (exp(-q * 26000.0) * 1.6 + exp(-q * 700.0) * 0.16) / DIM;
            }
        }
        o_frag = vec4(max(col * (u_alpha * u_bright * DIM), 0.0), 1.0);
        return;
    } else if (era < 5.5) {
        // the future: a glass deck in hexagons, faint light running along some seams, the city's lights far below
        vec2 h = g * 4.0;
        vec2 rr = vec2(1.0, 1.7320508);
        vec2 ha = mod(h, rr) - rr * 0.5;
        vec2 hb = mod(h - rr * 0.5, rr) - rr * 0.5;
        vec2 hx = dot(ha, ha) < dot(hb, hb) ? ha : hb;
        vec2 ax = abs(hx);
        float edge = 0.5 - max(dot(ax, normalize(rr)), ax.x);
        float seam = smoothstep(0.035, 0.0, edge);
        float run = smoothstep(0.92, 1.0, sin(g.y * 3.0 - u_time * 0.6 + floor(g.x * 2.0) * 1.7));
        // below the glass: the city, far down (its own plane, so it slides under the deck as you look about)
        vec2 deep = d.xz / max(-d.y, 0.08) * (u_wall.x + 6.0) * 0.35;
        vec4 r = rnd4(deep * 40.0);
        vec2 f = fract(deep * 40.0) - 0.5;
        float lamp = step(0.93, r.x) * exp(-dot(f, f) * 40.0);
        vec3 city = mix(vec3(1.0, 0.55, 0.85), vec3(0.45, 0.85, 1.0), r.y) * lamp * (0.6 + 0.4 * vnoise(deep * 3.0 + u_time * 0.05));
        // the city's glow through the glass, in streets
        float streets = smoothstep(0.08, 0.0, abs(fract(deep.x * 2.0) - 0.5) - 0.40) + smoothstep(0.08, 0.0, abs(fract(deep.y * 2.0 + 0.3) - 0.5) - 0.40);
        col = vec3(0.03, 0.03, 0.08) + vec3(0.25, 0.10, 0.35) * streets * 0.25 + city * 0.9 + vec3(0.30, 0.80, 1.0) * seam * (0.20 + 0.55 * run);
        o_frag = vec4(max(col * (u_alpha * u_bright * DIM), 0.0), 1.0);
        return;
    } else if (era < 6.5) {
        // the stone age: the camp's trodden ground, grass worn down to earth, in the light of the fire
        // ahead (a slow breath, never a flicker); prints of bare feet and of the wolf's paws, flint flakes
        // where the knapper sat, fireflies over the grass
        vec2 toFire = vec2(0.0, 0.50) - g;
        float fd = dot(toFire, toFire);
        float fire = (0.87 + 0.08 * sin(u_time * 1.7) + 0.05 * sin(u_time * 2.9 + 1.3)) * exp(-fd * 5.5);
        float b = max(tufts(g * 17.0 + 57.0), tufts(rot(0.9) * g * 23.0 + 11.0));
        float bare = smoothstep(0.50, 0.64, vnoise(g * 3.1 + 5.0) * 0.75 + vnoise(g * 11.0 + 1.0) * 0.25 + 0.16 * exp(-fd * 2.0));
        vec3 turf = vec3(0.70, 0.95, 0.26) * b;
        vec3 earth = vec3(0.42, 0.29, 0.18) * (0.70 + 0.50 * vnoise(rot(1.1) * g * 120.0));
        col = mix(turf, earth, bare);
        vec3 lit = light * 0.55 + vec3(1.0, 0.56, 0.20) * fire * 1.9;
        // the prints: a walker towards the fire and the wolf beside him, each pressed dark with a pale rim
        vec2 d1 = normalize(vec2(0.42, 1.0));
        vec4 t1 = trail(g, vec2(-0.20, 0.0), d1, 0.150, 0.034, 0.090);
        vec4 t2 = trail(g, vec2(0.02, -0.04), d1, 0.082, 0.020, 0.040);
        float pd = 1.0;
        if (abs(t1.w) < 2.5 && dot(t1.xy, t1.xy) < 0.6) pd = foot(t1.xy, t1.z);
        else if (abs(t2.w - 1.0) < 3.5 && dot(t2.xy, t2.xy) < 0.6) pd = paw(t2.xy) * 0.45;
        col = mix(col, earth * 0.22, smoothstep(0.012, -0.012, pd));
        col = mix(col, vec3(1.0, 0.80, 0.56), smoothstep(0.0, 0.016, pd) * smoothstep(0.075, 0.050, pd));
        // flint flakes: sharp little shards, one face to the light
        vec2 fc = g * 15.0;
        vec4 r = rnd4(fc + 31.0);
        vec2 kn = g - vec2(0.24, 0.10);
        vec2 f = rot(r.w * TAU) * (fract(fc) - 0.5 - (r.yz - 0.5) * 0.5) * vec2(1.5, 1.0);
        float shard = max(max(-f.y, dot(f, vec2(0.866, 0.5))), dot(f, vec2(-0.866, 0.5))) - (0.07 + 0.07 * r.y);
        float flake = step(r.x, 0.05 + 0.60 * exp(-dot(kn, kn) * 16.0)) * smoothstep(0.012, -0.012, shard);
        col *= lit;
        col = mix(col, vec3(0.62, 0.66, 0.74) * (f.x > 0.0 ? 1.0 : 0.45) * (light * 2.2 + vec3(1.0, 0.60, 0.26) * fire * 1.3), flake);
        vec3 dc = roomRay(vec2(0.5));
        vec2 mid = dc.xz / max(-dc.y, 0.08) * u_wall.x;
        for (int i = 0; i < 8; i++) {
            vec4 rf = rnd4(vec2(float(i) * 5.0 + 3.0, 113.0));
            vec2 at = mid + (rf.xy - 0.5) * vec2(1.1, 0.7) - vec2(0.0, 0.08)
                + 0.18 * vec2(sin(u_time * (0.11 + 0.07 * rf.z) + rf.w * 9.0), cos(u_time * (0.09 + 0.06 * rf.w) + rf.z * 7.0));
            float pulse = smoothstep(0.15, 1.0, 0.5 + 0.5 * sin(u_time * (0.7 + 0.5 * rf.z) + rf.w * 20.0));
            vec2 dd = g - at;
            float q = dot(dd, dd);
            col += vec3(0.80, 1.0, 0.36) * pulse * (exp(-q * 26000.0) * 1.6 + exp(-q * 700.0) * 0.16) / DIM;
        }
        o_frag = vec4(max(col * (u_alpha * u_bright * DIM), 0.0), 1.0);
        return;
    } else if (era < 7.5) {
        // Bucharest in 1930: wet stone setts laid in fans (piatra cubica), black but where the street
        // lamps lie on them; rain standing in the hollows, the tram's two rails running ahead
        const float W = 0.264;                        // a fan's width; its rows are half as far apart
        float j = floor(g.y / (W * 0.5));
        vec2 c0 = vec2((floor(g.x / W - 0.5 * mod(j, 2.0)) + 0.5 + 0.5 * mod(j, 2.0)) * W, j * W * 0.5);
        vec2 c1 = vec2((floor(g.x / W - 0.5 * mod(j + 1.0, 2.0)) + 0.5 + 0.5 * mod(j + 1.0, 2.0)) * W, (j + 1.0) * W * 0.5);
        vec2 fc = length(g - c0) < W * 0.5 ? c0 : c1;
        vec2 fq = g - fc;
        const float S = 0.022;                        // a sett
        float ring = floor(length(fq) / S);
        float count = floor((ring + 0.5) * TAU + 0.5);
        float turn = (atan(fq.x, -fq.y) / TAU + 0.5) * count;          // the rows start under the next fan
        vec2 sf = vec2(fract(length(fq) / S), fract(turn)) - 0.5;
        if (ring < 0.5) { sf = vec2(max(length(fq) / S - 0.5, 0.0), 0.0); turn = 0.0; }   // the one stone a fan grows from
        vec4 r = rnd4(vec2(floor(turn) + ring * 13.0 + fc.x * 61.0, ring + fc.y * 97.0));
        float sett = smoothstep(0.47, 0.36, max(abs(sf.x), abs(sf.y))) * (1.0 - 0.9 * dot(sf, sf));
        // the lamps stand on both sides of the street, every wall's width along it
        vec2 lq = vec2(abs(g.x) - 0.34, mod(g.y + 0.38, 1.0) - 0.5);
        float ld = dot(lq, lq);
        float lamp = exp(-ld * 34.0);
        float wide = exp(-ld * 5.0);
        vec3 warm = vec3(1.0, 0.70, 0.34);
        col = (warm * (lamp * 0.95 + wide * 0.07) + vec3(0.030, 0.036, 0.050)) * sett * (0.30 + 0.85 * r.x * r.x);
        // wet: every sett has the lamp on its shoulder, a small hard light, where the rain has not dried
        vec2 er = fq / max(length(fq), 1e-4);
        vec2 to = -lq / max(sqrt(ld), 1e-4);
        vec2 hl = sf - 0.20 * vec2(dot(to, er), dot(to, vec2(-er.y, er.x)));
        float wet = smoothstep(0.38, 0.52, vnoise(g * 4.3 + 8.0));
        col += warm * smoothstep(0.17, 0.10, length(hl)) * step(0.5, ring) * wet * (0.35 + 0.65 * r.y) * (lamp * 0.55 + wide * 0.85);
        // the rails: bright steel with a dark groove beside each
        float rx = abs(abs(g.x) - 0.085);
        col *= smoothstep(0.0075, 0.0105, rx);
        col += (vec3(0.30, 0.34, 0.42) * 0.55 + warm * (wide * 0.75 + lamp * 0.4)) * smoothstep(0.0048, 0.0036, rx);
        o_frag = vec4(max(col * (u_alpha * u_bright * DIM), 0.0), 1.0);
        return;
    } else {
        // the laboratory: a dark floor of big flags, one lamp's warm pool on it, and chalked under the
        // middle of the room the dial the machine stands on: two circles, sixty ticks, a pointer that
        // goes round like a slow clock; cables in copper run from it towards the front
        float rr = length(g);
        vec2 pq = g - vec2(0.0, 0.04);
        float pool = exp(-dot(pq, pq) * 13.0);
        vec2 tq = g / 0.26 + 0.5;
        vec2 tf = abs(fract(tq) - 0.5);
        float joint = smoothstep(0.490, 0.494, max(tf.x, tf.y));
        vec4 tr = rnd4(tq + 40.0);
        col = vec3(0.38, 0.24, 0.115) * pool * (0.55 + 0.25 * tr.x + 0.30 * vnoise(g * vec2(40.0, 150.0) + tr.yz * 30.0)) * (1.0 - joint)
            + vec3(0.050, 0.050, 0.056) * joint;
        // the cables: three, in slow curves, a bright strand along each
        if (g.y > 0.0 && rr > 0.236) {
            for (int i = 0; i < 3; i++) {
                float fi = float(i);
                float x0 = -0.105 + 0.105 * fi;
                float ph = g.y * (5.0 + 1.5 * fi) + fi * 2.2;
                float cx = x0 + (0.022 + 0.006 * fi) * (sin(ph) - sin(fi * 2.2 + 1.2)) * sat((g.y - 0.20) * 4.0);
                float cd = abs(g.x - cx) / sqrt(1.0 + 0.02 * cos(ph) * cos(ph));
                col = mix(col, vec3(0.40, 0.17, 0.055), smoothstep(0.0062, 0.0050, cd));
                col = mix(col, vec3(0.95, 0.52, 0.20), smoothstep(0.0022, 0.0012, cd));
            }
        }
        // chalk
        float ang = atan(g.x, g.y);                    // 0 ahead, clockwise
        float chalk = min(abs(rr - 0.200), abs(rr - 0.170)) - 0.0026;
        float tk = abs(mod(ang + TAU / 120.0, TAU / 60.0) - TAU / 120.0) * rr - 0.0021;
        float five = step(abs(mod(ang + TAU / 24.0, TAU / 12.0) - TAU / 24.0), TAU / 120.0);
        chalk = min(chalk, max(tk, max(rr - 0.200, (0.170 - 0.022 * five) - rr)));
        // the pointer: once round in three minutes, a shaft, a head and the pin it turns on
        vec2 pp = rot(u_time * TAU / 180.0) * g;
        float shaft = max(abs(pp.x) - 0.0030, abs(pp.y - 0.062) - 0.062);
        float tip = max(abs(pp.x) - (0.136 - pp.y) * 0.42, 0.108 - pp.y);
        chalk = min(chalk, min(min(shaft, tip), abs(rr - 0.016) - 0.0030));
        float grain = 0.62 + 0.38 * smoothstep(0.25, 0.55, vnoise(g * 330.0));
        col = mix(col, vec3(0.93, 0.94, 0.90) * grain, smoothstep(0.0008, -0.0008, chalk));
        // the plan's lines in cyan round it: a dashed circle and the four marks of the compass
        float dash = step(0.5, fract(ang * 36.0 / TAU + 0.25));
        float plan = max(abs(rr - 0.228) - 0.0020, 0.5 - dash);
        float axis = max(min(abs(g.x), abs(g.y)) - 0.0020, abs(rr - 0.250) - 0.016);
        col = mix(col, vec3(0.20, 0.82, 0.98) * 0.85, smoothstep(0.0008, -0.0008, min(plan, axis)));
        o_frag = vec4(max(col * (u_alpha * u_bright * DIM), 0.0), 1.0);
        return;
    }
    col *= light;
    o_frag = vec4(max(col * (u_alpha * u_bright * DIM) + (hash1(gl_FragCoord.xy) - 0.5) / 255.0, 0.0), 1.0);
}
