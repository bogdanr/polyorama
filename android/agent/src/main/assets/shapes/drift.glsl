// Drift: big, fluffy clouds of light wandering slowly across every wall, on a soft round glow.
// Everything fades to black inside an ellipse that touches the frame: no rectangle shows.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float asp = u_res.x / u_res.y;
    float span = 0.5 * u_wall.y * asp;              // half the width of the whole picture
    // The cloud texture bends the space: the pools' outlines billow instead of being circles.
    vec2 warp = vec2(fbm(w * 1.6 + vec2(t * 0.02, 3.0)), fbm(w * 1.6 + vec2(7.0, -t * 0.02))) - 0.5;
    vec2 ww = w + 0.2 * warp;
    float m = 0.0;
    for (int i = 0; i < 5; i++) {
        float fi = float(i);
        // Two pools per wall on average, each on its own slow path.
        vec2 c = vec2(span * 0.85 * sin(t * 0.035 * (1.0 + fi * 0.29) + fi * 2.4),
                      0.14 * cos(t * 0.05 * (1.0 + fi * 0.23) + fi * 1.3));
        vec2 d = (ww - c) / vec2(1.2, 1.0);
        m += 0.9 * exp(-dot(d, d) / 0.12);
    }
    m = 1.0 - exp(-1.8 * (m + 0.12));               // a faint base glow, then a soft shoulder
    float r = length(p / vec2(0.5 * asp, 0.5));
    return vec3(m * (1.0 - smoothstep(0.55, 1.1, r)));
}
