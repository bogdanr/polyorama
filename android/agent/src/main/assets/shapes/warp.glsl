// Warp: flying through a field of stars, layers rushing towards you.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 4; i++) {
        float fi = float(i);
        float k = fi * 0.25 + t * 0.06;
        float z = fract(k);
        float sc = mix(18.0, 1.0, z);
        vec2 q = p * sc + rnd4(vec2(fi * 37.0, floor(k))).xy * 50.0;
        vec4 h = rnd4(q);
        vec2 f = fract(q) - 0.5 - (h.xy - 0.5) * 0.7;
        float size = 0.02 + 0.03 * h.z;
        float fade = smoothstep(0.0, 0.3, z) * smoothstep(1.0, 0.85, z) * step(0.6, h.w);
        acc += vec3(0.8 + 0.2 * h.z, 0.9, 1.0) * (smoothstep(size, 0.0, length(f)) * fade);
    }
    return acc + vec3(0.5, 0.6, 1.0) * (0.12 * sat(1.0 - dot(p, p) * 3.0));
}
