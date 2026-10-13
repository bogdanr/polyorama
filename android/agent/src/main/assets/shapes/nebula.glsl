// Nebula: deep-space clouds folding into each other, a few stars breathing (white lamp).
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 q = w * 1.6;
    vec2 wq = q + 1.4 * vec2(fbm(q + t * 0.01), fbm(q + 5.2 - t * 0.012));
    float n = fbm(wq + t * 0.006);
    float d = fbm(wq * 2.0 - 3.0);
    vec3 col = mix(vec3(0.1, 0.15, 0.55), vec3(0.9, 0.2, 0.6), smoothstep(0.3, 0.7, n));
    col = mix(col, vec3(1.0, 0.75, 0.5), smoothstep(0.55, 0.8, d * n * 1.6));
    float dens = smoothstep(0.25, 0.75, n);
    vec2 cell = floor(w * 90.0);
    float star = step(0.995, hash1(cell)) * (0.55 + 0.45 * sin(t * 0.8 + hash1(cell + 1.0) * TAU));
    return col * dens * 0.9 + vec3(star);
}
