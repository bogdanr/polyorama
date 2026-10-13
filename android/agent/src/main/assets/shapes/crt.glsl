// CRT: the glowing raster of a big old tube screen in a dark room: curved glass, scanlines,
// a faint aperture grille, a hum bar rolling down and the phosphor glow bleeding past the bezel.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float asp = u_res.x / u_res.y;
    vec2 c = p / vec2(asp * 0.5, 0.5);                  // -1..1 on both axes
    vec2 b = c * (1.0 + 0.06 * dot(c, c)) / 0.9;        // barrel bulge, screen = 90% of the frame
    vec2 e = max(abs(b) - (1.0 - 0.14), 0.0);
    float sd = length(e) - 0.14;                        // rounded rectangle: < 0 inside
    float screen = 1.0 - smoothstep(-0.03, 0.0, sd);
    float yn = b.y * 0.5 + 0.5;
    float sl = sin(PI * yn * 100.0);                    // 100 scanlines
    float scan = 0.6 + 0.4 * sl * sl;
    float gx = (b.x * 0.5 + 0.5) * 110.0;               // aperture grille: 110 RGB triads
    vec3 grille = 0.88 + 0.12 * cos(TAU * (gx - vec3(0.0, 0.333, 0.667)));
    float hb = fract(yn + t / 6.0) - 0.5;               // hum bar rolling down, every 6 s
    float hum = 1.0 + 0.14 * exp(-hb * hb * 30.0);
    float flick = 1.0 + 0.012 * sin(t * 5.0);           // < 1 Hz, barely there
    float vign = 1.0 - 0.3 * dot(b * b, vec2(0.5, 0.7));
    vec3 col = vec3(0.92, 0.97, 1.0) * 0.85 * scan * grille * hum * flick * vign * screen;
    col += vec3(0.28, 0.32, 0.36) * exp(-max(sd, 0.0) * 22.0) * (1.0 - screen);   // bloom past the bezel
    return col * frame(uv, 0.02);
}
