// Laser scan: beams fanning up from a scanner below the frame and a sheet sweeping up and down,
// through haze: hot cores with wide glows, so the room is lit, not lines on black.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 d = p - vec2(0.0, -0.8);               // the scanner, below the frame
    float ang = atan(d.x, d.y);                 // 0 = straight up
    float dist = length(d);
    float m = 0.0;
    for (int i = 0; i < 5; i++) {
        float fi = float(i);
        float b = 0.8 * sin(t * (0.32 + 0.06 * fi) + fi * 1.9);   // each beam sweeps on its own
        float x = abs(ang - b) * dist;          // ~ distance across the beam
        m += 0.9 * exp(-x * x / 0.0005) + 0.3 * exp(-x / 0.08);
    }
    m *= exp(-dist * 0.3);                      // beams fade a little with distance
    float y = abs(p.y - 0.4 * sin(t * TAU / 11.0));   // the scan sheet, an 11 s round trip
    m += 0.8 * exp(-y * y / 0.0004) + 0.35 * exp(-y / 0.1);
    float haze = fbm(p * 1.8 + vec2(t * 0.02, -t * 0.04));
    m = m * (0.75 + 0.5 * haze) + 0.12 + 0.12 * haze;
    return vec3((1.0 - exp(-1.4 * m)) * frame(uv, 0.03));
}
