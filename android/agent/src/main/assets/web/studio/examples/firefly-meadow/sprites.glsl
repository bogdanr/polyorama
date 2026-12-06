// Fireflies: each drifts slowly across the whole room and blinks on its own rhythm.
Sprite sprite(int i, float t) {
    if (float(i) >= s_count) return sprite0();
    Sprite s = sprite0();
    float r = rnd(i);
    float span = worldRight() - worldLeft();
    float speed = (0.01 + 0.03 * rnd(i + 7)) * (rnd(i + 3) < 0.5 ? -1.0 : 1.0) * (1.0 + 2.0 * s_wind);
    float x = worldLeft() + mod(r * 97.0 * span + t * speed, span);
    float y = -0.35 + 0.55 * pow(rnd(i + 11), 1.6);
    x += 0.05 * sin(t * (0.2 + 0.3 * rnd(i + 5)) + r * TAU);
    y += 0.03 * sin(t * (0.3 + 0.4 * rnd(i + 9)) + r * 40.0);
    s.pos = vec2(x, y);
    // Blink: mostly dark, a slow pulse now and then.
    float ph = fract(t * (0.08 + 0.12 * rnd(i + 13)) + r);
    float blink = smoothstep(0.0, 0.15, ph) * (1.0 - smoothstep(0.2, 0.45, ph));
    s.size = 0.006 + 0.008 * rnd(i + 17);
    s.color = vec4(mix(vec3(1.0, 0.85, 0.3), vec3(0.6, 1.0, 0.3), rnd(i + 19)) * 2.2, blink);
    return s;
}
