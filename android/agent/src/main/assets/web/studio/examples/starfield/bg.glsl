// A faint nebula, sliding slowly across the room.
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 q = w * 0.9 + vec2(t * 0.004 * s_speed, 0.0);
    float n = fbm(q + fbm(q * 1.7 + 4.0));
    float m = smoothstep(0.45, 0.9, n);
    return (pal(n) * 0.05 + pal(0.7) * 0.06 * m * m) * frame(uv, 0.0001);
}
