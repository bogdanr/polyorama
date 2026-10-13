// Kaleidoscope: six mirrored slices of a slowly flowing pattern, turning (white lamp).
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float r = length(p);
    float seg = TAU / 6.0;
    float a = mod(atan(p.y, p.x) + t * 0.05, seg);
    a = abs(a - seg * 0.5);
    vec2 q = vec2(cos(a), sin(a)) * r;
    q = rot(t * 0.03) * q * 3.0 + vec2(t * 0.05, 0.0);
    float n = fbm(q);
    float n2 = fbm(q * 2.0 + n * 2.0);
    float m = smoothstep(0.35, 0.75, n2);
    float lines = 1.0 - smoothstep(0.0, 0.05, abs(n2 - 0.55));
    vec3 col = 0.5 + 0.5 * cos(TAU * (n * 1.2 + vec3(0.0, 0.33, 0.67) + t * 0.01));
    return (col * m * 0.8 + vec3(lines) * 0.5) * smoothstep(0.55, 0.2, r);
}
