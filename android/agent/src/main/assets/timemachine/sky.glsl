// The sky overhead (plan time-machine v1): what a projector on the ceiling shows of a world. The walls
// show the world's horizon; up here is the same sky looked at from below: its colour climbing to the
// zenith, the glow on the sun's side, clouds drifting on a plane high above, stars where the world has
// them, and who flies over (pterosaurs, hawks circling, birds, craft with their lights). Every age has
// its own; no word, no flash. Per pixel but small: three noise fetches, a star cell and three flyers.

uniform vec3 u_skyTop;
uniform vec3 u_skyMid;
uniform vec3 u_skyLow;
uniform vec3 u_glowCol;
uniform vec3 u_sunCol;
uniform vec3 u_cloud;
uniform vec3 u_sunDir;      // towards the sun, in the machine's frame
uniform float u_stars;      // 0..1
uniform float u_era;        // TimeMachine.ERAS index: 0 dinosaurs, 1 ice, 2 egypt, 3 castle, 4 home, 5 future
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
