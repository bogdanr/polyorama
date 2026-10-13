// Rays: shafts of light falling through slow fog from a high window that drifts.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    vec2 s = vec2(0.3 * sin(t * 0.031), 0.9);
    vec2 d = p - s;
    float a = atan(d.x, -d.y);
    float r = length(d);
    float beams = 0.6 * vnoise(vec2(a * 14.0, t * 0.12)) + 0.4 * vnoise(vec2(a * 31.0 + 4.0, -t * 0.09));
    beams = smoothstep(0.35, 0.85, beams);
    float fog = 0.5 + 0.5 * fbm(p * 2.5 + vec2(t * 0.04, -t * 0.02));
    float cone = smoothstep(0.8, 0.05, abs(a));
    float fall = exp(-r * 1.2);
    float m = (beams * fog * 1.5 + 0.15) * cone * fall;
    return vec3(m * frame(uv, 0.04));
}
