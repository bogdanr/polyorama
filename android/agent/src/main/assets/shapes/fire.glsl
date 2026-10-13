// Fire: flames licking up from the floor along every wall (tinted: best with a white lamp).
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float n = fbm(vec2(w.x * 4.0, uv.y * 2.5 - t * 1.4));
    float n2 = vnoise(vec2(w.x * 9.0 + 3.0, uv.y * 6.0 - t * 2.6));
    float h = uv.y * 1.25 + (0.7 * n + 0.3 * n2) * 0.6 - 0.2;
    float m = 1.0 - smoothstep(0.1, 0.85, h);
    m *= m;
    float m2 = m * m;
    return vec3(1.0, 0.28, 0.06) * m + vec3(0.0, 0.5, 0.25) * m2 + vec3(0.0, 0.0, 0.3) * m2 * m2;
}
