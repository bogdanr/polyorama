// Disco: a mirror ball turning, its spots sweeping around the room across every wall.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 q = vec2(w.x + t * 0.08, w.y) * 9.0;
    q.x += 0.5 * mod(floor(q.y), 2.0);
    vec4 h = rnd4(q);
    vec2 f = fract(q) - 0.5 - (h.xy - 0.5) * 0.35;
    float sz = 0.12 + 0.08 * h.z;
    float spot = smoothstep(sz, sz * 0.4, length(f)) * step(0.25, h.w);
    float tw = 0.6 + 0.4 * sin(t * (1.0 + 2.0 * h.z) + h.x * TAU);
    vec3 col = mix(vec3(1.0), 0.5 + 0.5 * cos(TAU * (h.y + vec3(0.0, 0.33, 0.67))), 0.35);
    return col * (spot * tw * (0.35 + 0.65 * frame(uv, 0.2)));
}
