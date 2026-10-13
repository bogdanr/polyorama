// Fireflies: a dark summer night, small lights drifting and glowing on and off.
// One firefly per occupied cell, kept inside it: no loop over all of them.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 q = w * 5.0;
    vec4 h = rnd4(q);
    if (h.x < 0.45) return vec3(0.0);
    vec2 f = fract(q) - 0.5;
    vec2 c = 0.2 * vec2(sin(t * (0.11 + 0.07 * h.y) + h.z * TAU), sin(t * (0.09 + 0.05 * h.z) + h.w * TAU));
    float pulse = 0.5 + 0.5 * sin(t * (0.5 + 0.4 * h.y) + h.w * 40.0);
    pulse *= pulse;
    pulse *= pulse * pulse;
    vec2 d = f - c;
    float r2 = dot(d, d);
    return vec3(0.85, 1.0, 0.4) * pulse * (exp(-r2 / 0.0035) + 0.25 * exp(-r2 / 0.02));
}
