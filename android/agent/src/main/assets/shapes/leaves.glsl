// Leaves: sunlight through a tree swaying in a light breeze (komorebi).
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 sway = 0.03 * vec2(sin(t * 0.7 + w.y * 2.0), cos(t * 0.53 + w.x * 1.5))
              + vec2(0.05 * sin(t * 0.23), 0.0);
    vec2 q = w * 3.2 + sway;
    float n = fbm(q + vec2(0.0, t * 0.01));
    float n2 = fbm(q * 2.3 + 5.0 - sway * 2.0);
    float gaps = smoothstep(0.56, 0.63, 0.7 * n + 0.3 * n2);
    float soft = smoothstep(0.45, 0.7, n);
    float m = gaps * 0.85 + soft * 0.15;
    float sun = 0.15 + 0.85 * smoothstep(-0.7, 0.6, p.x * 0.4 + p.y * 0.6);
    return vec3(1.0, 0.95, 0.82) * m * sun * frame(uv, 0.05);
}
