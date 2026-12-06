// Water: god rays from the surface (fading with depth) and slow caustic shimmer.
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    float light = mix(1.0, 0.15, s_depth) * smoothstep(-0.6, 0.5, w.y);
    vec3 c = pal(0.25 + 0.2 * w.y) * 0.04 * light;
    // Rays: slanted bands in world x, swaying.
    float rx = w.x + w.y * 0.35 + 0.05 * sin(t * 0.13);
    float rays = pow(vnoise(vec2(rx * 5.0, t * 0.05)), 3.0) * smoothstep(-0.5, 0.5, w.y);
    c += pal(0.4) * rays * 0.12 * light;
    // Caustics near the top.
    vec2 q = w * 6.0 + vec2(t * 0.1, t * 0.07);
    float ca = abs(vnoise(q) - vnoise(q * 1.3 + 3.0));
    c += vec3(0.4, 0.8, 1.0) * (1.0 - smoothstep(0.0, 0.08, ca)) * 0.05 * light * smoothstep(0.1, 0.5, w.y);
    return c;
}
