// A dark meadow: grass silhouettes against a faint horizon glow, swaying with the wind.
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    float sky = (1.0 - smoothstep(-0.2, 0.5, w.y));
    vec3 c = pal(0.15) * 0.025 * sky;
    // Grass: a ragged edge in world x, so it continues from wall to wall.
    float sway = s_wind * 0.03 * sin(t * 0.7 + w.x * 1.3);
    float h = -0.32 + 0.07 * fbm(vec2(w.x * 6.0 + sway * 8.0, 0.5)) + 0.04 * vnoise(vec2(w.x * 40.0, 1.0));
    float grass = smoothstep(h + 0.004, h - 0.004, w.y);
    c = mix(c, vec3(0.0), grass);
    // A faint mist above the grass.
    c += pal(0.3) * 0.015 * fbm(w * vec2(1.5, 4.0) + vec2(t * 0.02, 0.0)) * (1.0 - smoothstep(-0.3, -0.1, w.y));
    return c;
}
