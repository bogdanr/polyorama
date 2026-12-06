// Sprites 0..19: jellyfish (custom look); the rest: drifting plankton specks.
const int JELLIES = 20;

Sprite sprite(int i, float t) {
    Sprite s = sprite0();
    float span = worldRight() - worldLeft();
    if (i < JELLIES) {
        if (float(i) >= s_jellies) return s;
        float r = rnd(i);
        // Rise slowly, wrap from bottom to top; pulse as they swim.
        float period = 70.0 + 50.0 * rnd(i + 3);
        float y = -0.7 + 1.4 * fract(t / period + r);
        float x = worldLeft() + mod(r * 13.0 * span + 0.02 * t * (rnd(i + 5) - 0.5), span);
        x += 0.04 * sin(t * 0.2 + r * TAU);
        float pulse = 0.5 + 0.5 * sin(t * (1.2 + rnd(i + 9)) + r * 30.0);
        s.pos = vec2(x, y);
        s.size = 0.05 + 0.05 * rnd(i + 7);
        s.rot = 0.15 * sin(t * 0.3 + r * 10.0);
        s.color = vec4(pal(0.6 + 0.3 * rnd(i + 11)) * 1.6, 0.6 + 0.4 * pulse);
        s.frame = pulse; // passed to look() as the pulse phase
        return s;
    }
    float r = rnd(i);
    s.pos = vec2(worldLeft() + mod(r * 71.0 * span + t * 0.004, span), -0.5 + mod(rnd(i + 1) - t * 0.003, 1.0));
    s.size = 0.002 + 0.003 * rnd(i + 2);
    s.color = vec4(vec3(0.5, 0.9, 1.0), 0.25 + 0.3 * rnd(i + 4));
    return s;
}

// A jellyfish: a soft glowing bell with trailing tentacles; plain glow for plankton.
vec4 look(vec2 q, Sprite s) {
    if (s.size < 0.02) {
        float d = length(q);
        return vec4(s.color.rgb, s.color.a * (1.0 - smoothstep(0.0, 1.0, d)));
    }
    float pulse = s.frame;
    vec2 b = q - vec2(0.0, 0.35);
    b.x *= 1.0 + 0.15 * pulse;
    float bell = length(b * vec2(1.0, 1.5));
    float dome = (1.0 - smoothstep(0.45, 0.55, bell)) * step(-0.05, b.y);
    float rim = (1.0 - smoothstep(0.0, 0.08, abs(bell - 0.5))) * step(-0.05, b.y);
    float ten = 0.0;
    for (int k = 0; k < 5; k++) {
        float fk = float(k) - 2.0;
        float x = fk * 0.1 + 0.04 * sin(q.y * 8.0 + pulse * 3.0 + fk);
        ten += (1.0 - smoothstep(0.0, 0.025, abs(q.x - x))) * (1.0 - smoothstep(-0.9, 0.3, q.y)) * step(q.y, 0.3);
    }
    float a = dome * 0.35 + rim * 0.9 + ten * 0.35;
    return vec4(s.color.rgb, a * s.color.a);
}
