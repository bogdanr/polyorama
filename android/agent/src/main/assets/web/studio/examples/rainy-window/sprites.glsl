// Drops on the glass: each sits still for a while, then runs down (sticky, uneven).
Sprite sprite(int i, float t) {
    if (float(i) >= s_rain) return sprite0();
    Sprite s = sprite0();
    float span = worldRight() - worldLeft();
    float life = 6.0 + 10.0 * rnd(i + 3);
    float k = floor(t / life + rnd(i));            // which life of this drop
    float a = fract(t / life + rnd(i));            // 0..1 within it
    float seed = float(i) + k * 7.31;
    float x = worldLeft() + rnd(seed * 1.7) * span;
    float y0 = 0.5 - rnd(seed + 0.3) * 1.1;
    float run = smoothstep(0.55, 1.0, a);          // still, then sliding
    float y = y0 - run * run * (0.3 + 0.6 * rnd(seed + 0.9));
    x += 0.004 * sin(y * 60.0 + seed);
    s.pos = vec2(x, y);
    s.size = 0.004 + 0.007 * rnd(seed + 0.5);
    float fade = smoothstep(0.0, 0.05, a) * smoothstep(1.0, 0.92, a);
    s.color = vec4(vec3(0.55, 0.65, 0.8), 0.5 * fade);
    s.frame = run;
    return s;
}

// A drop: a bright rim at the bottom, darker body, a short trail while it runs.
vec4 look(vec2 q, Sprite s) {
    float d = length(q * vec2(1.0, 0.85));
    float body = smoothstep(1.0, 0.8, d);
    float rim = smoothstep(0.3, 0.0, abs(d - 0.8)) * smoothstep(0.3, -0.6, q.y);
    float spec = smoothstep(0.25, 0.0, length(q - vec2(-0.3, 0.35)));
    float a = body * 0.15 + rim * 0.6 + spec * 0.9;
    return vec4(s.color.rgb * (1.0 + s.frame), a * s.color.a);
}
