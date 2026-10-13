// Aurora: soft curtains of northern light folding slowly across all the walls (white lamp).
// One curtain: a slowly folding lower edge, a long fade upwards, soft rays blurred upwards.
float curtain(vec2 w, float t, float seed, float h0) {
    float fold = vnoise(vec2(w.x * 0.9 + seed, t * 0.04 + seed)) - 0.5;
    float ripple = vnoise(vec2(w.x * 3.2 - t * 0.05, seed + 2.0)) - 0.5;
    float edge = h0 + 0.3 * fold + 0.1 * ripple;
    float y = w.y - edge;
    float xr = w.x * 4.0 + 1.5 * fold + seed * 7.0;
    float rays = 0.6 * vnoise(vec2(xr - t * 0.1, t * 0.04 + seed))
               + 0.4 * vnoise(vec2(xr * 1.9 + t * 0.07, seed + 5.0));
    rays = smoothstep(0.2, 0.85, rays);
    // Each ray has its own height: the top of the curtain is a ragged fringe, not a line.
    float body = smoothstep(-0.05, 0.1, y) * exp(-max(y, 0.0) / (0.08 + 0.4 * rays));
    return body * (0.3 + 0.7 * rays);
}

vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float a = curtain(w, t, 0.0, -0.24);
    float b = curtain(w * vec2(0.8, 1.0) + vec2(3.1, 0.0), t * 0.9, 5.3, -0.06);
    vec3 green = vec3(0.2, 1.0, 0.45);
    vec3 col = a * mix(green, vec3(0.6, 0.25, 0.95), sat((w.y + 0.2) * 1.5))
             + 0.75 * b * mix(green * 0.9, vec3(0.85, 0.25, 0.55), sat((w.y + 0.02) * 1.7));
    col += vec3(0.02, 0.07, 0.06) * smoothstep(0.0, 0.6, a + b);   // the sky glows faintly around it
    return col * frame(uv, 0.06);
}
