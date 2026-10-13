// Stained glass: a gothic rose window, laid out ring by ring, sun drifting across it (white lamp).
// Centre medallion with a quatrefoil, 12 ruby petals, 12 roundels, 24 outer lancets; lead between
// every pane, the colour of a pane set by its ring and sector.
// Life outside the window, seen as light and shadow through the glass: clouds drifting over the
// sun, a branch swaying in front of it, birds flying past now and then, and every ~45 s somebody
// walking by (a soft shadow crossing the whole window; w, so they cross from wall to wall).
float behind(vec2 w, float t) {
    float clouds = 0.72 + 0.45 * fbm(w * 1.3 + vec2(t * 0.035, t * 0.008));
    vec2 sway = vec2(0.06 * sin(t * 0.6) + 0.03 * sin(t * 1.7), 0.02 * sin(t * 0.9));
    float leaves = smoothstep(0.52, 0.66, fbm(w * 3.0 + sway + vec2(4.0, 0.0)));
    float branch = leaves * smoothstep(0.1, 0.6, w.x * 0.6 + w.y);     // top right only
    float span = u_wall.y * u_res.x / u_res.y;                         // all walls, side by side
    float walker = fract(t / 45.0) * (span + 1.6) - 0.5 * span - 0.8;
    float body = exp(-pow((w.x - walker) / 0.16, 2.0)) * smoothstep(0.5, -0.1, w.y);
    float birds = 0.0;
    for (int i = 0; i < 3; i++) {
        float fi = float(i);
        float bx = fract(t / 17.0 + fi * 0.21) * (span + 1.0) - 0.5 * span - 0.5;
        vec2 d = (w - vec2(bx, 0.32 + 0.05 * fi + 0.02 * sin(t * 1.3 + fi * 2.0))) / vec2(1.0, 0.45 + 0.35 * abs(sin(t * 5.0 + fi)));
        birds += exp(-dot(d, d) / 0.0015);
    }
    return clouds * (1.0 - 0.45 * branch) * (1.0 - 0.55 * body) * (1.0 - 0.7 * sat(birds));
}

vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 q = p / 0.48;                          // window radius = 1
    float r = length(q);
    float a = atan(q.y, q.x) + PI * 0.5;        // a mullion points straight up
    const float N = 12.0;
    float sec = TAU / N;
    float k = floor(a / sec + 0.5);             // sector index
    float al = a - k * sec;                     // angle inside the sector
    vec2 s = r * vec2(cos(al), sin(al));        // sector frame: x along the sector's axis
    float odd = mod(k, 2.0);
    float spoke = r * sin(sec * 0.5 - abs(al)); // distance to the sector's mullions

    float lead = min(min(abs(r - 0.2), abs(r - 0.56)), min(abs(r - 0.8), abs(r - 1.0)));
    vec3 col = vec3(0.0);
    if (r > 1.0) {
        // Around the rose: pale diamond quarries, the bulk of the light in the room.
        vec2 dq = rot(PI * 0.25) * w * 9.0;
        vec2 g = abs(fract(dq) - 0.5);
        lead = max(abs(r - 1.0) - 0.035, 0.0) > 0.0 ? 0.5 - max(g.x, g.y) : 0.0;
        lead *= 0.48 * 1.4;                     // grid units -> window units
        col = mix(vec3(0.95, 0.9, 0.75), vec3(0.8, 0.88, 0.95), rnd4(floor(dq) + 40.0).y) * 0.85;
    } else if (r < 0.2) {
        float qf = 0.13 + 0.035 * cos(4.0 * a);
        lead = min(lead, min(abs(r - qf) * 0.8, abs(r - 0.05)));
        col = r < 0.05 ? vec3(1.0, 0.95, 0.75) : (r < qf ? vec3(1.0, 0.68, 0.12) : vec3(0.1, 0.22, 0.9));
    } else if (r < 0.56) {
        float pe = length((s - vec2(0.38, 0.0)) / vec2(0.15, 0.085));
        float pi = length((s - vec2(0.40, 0.0)) / vec2(0.06, 0.035));
        lead = min(lead, min(spoke, min(abs(pe - 1.0) * 0.085, abs(pi - 1.0) * 0.035)));
        col = pe < 1.0 ? (pi < 1.0 ? vec3(1.0, 0.8, 0.3) : vec3(0.85, 0.06, 0.1)) : vec3(0.05, 0.6, 0.3);
    } else if (r < 0.8) {
        float c = length(s - vec2(0.68, 0.0));
        lead = min(lead, min(spoke, min(abs(c - 0.085), abs(c - 0.035))));
        col = c < 0.035 ? vec3(1.0, 0.75, 0.2)
            : c < 0.085 ? (odd > 0.5 ? vec3(0.8, 0.05, 0.15) : vec3(0.05, 0.55, 0.3))
            : (odd > 0.5 ? vec3(0.1, 0.2, 0.85) : vec3(0.45, 0.12, 0.75));
    } else if (r < 1.0) {
        float c = length(s - vec2(0.9, sign(al) * 0.115));
        lead = min(lead, min(min(spoke, abs(s.y)), abs(c - 0.05)));
        float side = step(0.0, al);
        col = c < 0.05 ? vec3(1.0, 0.85, 0.4)
            : (abs(odd - side) > 0.5 ? vec3(0.85, 0.1, 0.12) : vec3(0.12, 0.3, 0.9));
    }
    float came = smoothstep(0.012, 0.02, lead);
    float pane = 0.9 + 0.2 * rnd4(vec2(k + 20.0, floor(r * 5.0))).x;     // each pane a touch different
    float grain = 0.88 + 0.2 * vnoise(q * 9.0);
    float sun = 0.75 + 0.25 * sin(t * TAU / 30.0 + q.x * 1.4 - q.y * 0.9);
    return col * came * pane * grain * sun * behind(w, t) * frame(uv, 0.04);
}
