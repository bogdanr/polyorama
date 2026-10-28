// Aurora curtains drawn in world space: a curtain that starts on wall 1 ripples on to wall 3.
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    vec3 c = vec3(0.0);
    float tt = t * 0.04 * (0.5 + s_energy);
    for (int k = 0; k < 3; k++) {
        float fk = float(k);
        // The curtain's base line wanders across the room.
        float base = 0.05 + 0.12 * fbm(vec2(w.x * 0.35 + fk * 3.1, tt + fk));
        float d = w.y - base;
        // Vertical rays: high-frequency noise along x, slowly moving.
        float rays = vnoise(vec2(w.x * 9.0 + fk * 17.0 + tt * 6.0, fk)) * 0.6 + 0.4;
        float fold = 0.5 + 0.5 * sin(w.x * (2.0 + fk) + tt * 9.0 + fbm(vec2(w.x, tt)) * 4.0);
        float curtain = smoothstep(-0.02, 0.0, d) * exp(-max(d, 0.0) * (5.0 - fk)) * rays * fold;
        c += pal(0.15 + fk * 0.22 + 0.2 * d) * curtain * 0.35 * s_energy;
    }
    // A dark snowy ridge.
    float ridge = -0.3 + 0.08 * fbm(vec2(w.x * 1.2, 3.0));
    float snow = smoothstep(ridge + 0.003, ridge - 0.003, w.y);
    c = mix(c, vec3(0.012, 0.014, 0.02) + c * 0.05, snow);
    return c;
}
