// Candle: a warm pool low on the wall with a gentle, never flashing flicker.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float f = 0.9 + 0.1 * (0.7 * vnoise(vec2(t * 2.2, 0.0)) + 0.3 * vnoise(vec2(t * 4.1, 3.0)));
    vec2 q = p - vec2(0.04 * (vnoise(vec2(t * 0.9, 5.0)) - 0.5), -0.18);
    float r = length(q / vec2(0.6, 0.55));
    float m = pow(smoothstep(1.0, 0.0, r), 1.8) * f;
    vec3 col = mix(vec3(1.0, 0.5, 0.2), vec3(1.0, 0.88, 0.7), smoothstep(0.25, 0.9, m));
    return col * m;
}
