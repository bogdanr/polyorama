// Lava lamp: slow blobs rising and sinking; they squash flat against the edges instead of leaving.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float asp = u_res.x / u_res.y;
    vec2 lim = vec2(asp * 0.5, 0.5) - 0.02;
    float f = 0.0;
    for (int i = 0; i < 7; i++) {
        float fi = float(i);
        vec2 h = hash2(vec2(fi, 3.7));
        float r = 0.09 + 0.07 * h.y;
        // The centre's path overshoots the edges a little: that is where the blob squashes.
        vec2 c = vec2((h.x - 0.5) * asp * 0.85 + 0.12 * sin(t * 0.11 + fi * 1.7),
                      0.56 * sin(t * (0.045 + 0.05 * h.y) + h.x * TAU));
        vec2 pen = max(abs(c) + r - lim, 0.0);              // how far past the edge it would go
        vec2 k = min(1.0 + 1.8 * pen / r, 2.6);             // squash per axis
        vec2 sq = vec2(k.x / sqrt(k.y), k.y / sqrt(k.x));   // flat along the hit axis, bulging across
        c = sign(c) * min(abs(c), lim - r / sq);            // resting against the edge
        vec2 d = (p - c) * sq;
        f += r * r / (dot(d, d) + 0.0001);
    }
    float m = smoothstep(0.9, 1.15, f);
    vec3 col = mix(vec3(1.0, 0.35, 0.1), vec3(1.0, 0.78, 0.35), sat(f - 1.3)) * m;
    return (col + vec3(0.55, 0.14, 0.05) * sat(f * 0.35) * 0.4) * frame(uv, 0.015);
}
