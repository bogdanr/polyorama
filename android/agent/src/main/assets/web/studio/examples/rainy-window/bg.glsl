// Out-of-focus city lights (bokeh) on a dark blue night: cells in world space.
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    vec3 c = vec3(0.004, 0.006, 0.012) * (1.0 + w.y);
    vec2 g = w * 7.0;
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            vec2 cell = floor(g) + vec2(float(dx), float(dy));
            vec4 r = rnd4(cell + u_seed);
            if (r.w > 0.45) continue;
            vec2 at = cell + r.xy;
            float d = length(g - at);
            float size = 0.25 + 0.35 * r.z;
            float on = 0.6 + 0.4 * sin(t * 0.3 * r.z + r.w * 50.0);
            vec3 col = mix(vec3(1.0, 0.6, 0.25), vec3(0.4, 0.6, 1.0), step(0.25, r.w));
            c += col * 0.12 * on * smoothstep(size, size * 0.8, d) * (1.0 - 0.3 * smoothstep(size * 0.7, size, d));
        }
    }
    return c * smoothstep(0.55, -0.1, w.y);
}
