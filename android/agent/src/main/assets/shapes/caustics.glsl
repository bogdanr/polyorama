// Caustics: light through moving water, the net of bright lines on a pool floor.
// One Voronoi layer on a slowly warped domain (static cell points: no sin per cell).
float edge(vec2 x) {
    vec2 n = floor(x);
    vec2 f = fract(x);
    float d1 = 8.0;
    float d2 = 8.0;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 g = vec2(float(i), float(j));
            vec2 r = g + 0.15 + 0.7 * rnd4(n + g).xy - f;
            float d = dot(r, r);
            if (d < d1) { d2 = d1; d1 = d; } else if (d < d2) { d2 = d; }
        }
    }
    return sqrt(d2) - sqrt(d1);
}

vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 q = w * 3.4;
    vec2 warp = vec2(vnoise(q * 0.8 + vec2(t * 0.11, 0.0)), vnoise(q * 0.8 + vec2(7.0, -t * 0.09)));
    q += 0.9 * warp + vec2(t * 0.03, t * 0.02);
    float e = edge(q);
    float m = pow(1.0 - smoothstep(0.0, 0.16, e), 2.0);
    float shimmer = 0.75 + 0.25 * vnoise(q * 2.0 - t * 0.3);
    return vec3(0.12 + 0.1 * warp.y + m * shimmer) * frame(uv, 0.05);
}
