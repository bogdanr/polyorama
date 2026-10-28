// Parallax stars: near ones fast and big, far ones slow and small. At warp they stretch.
Sprite sprite(int i, float t) {
    Sprite s = sprite0();
    float span = worldRight() - worldLeft();
    float depth = pow(rnd(i + 5), 2.0);          // 0 far .. 1 near
    float v = (0.01 + 0.15 * depth) * s_speed;
    s.pos = vec2(worldLeft() + mod(rnd(i) * span * 31.0 - t * v, span), rnd(i + 1) - 0.5);
    s.size = 0.0015 + 0.006 * depth;
    s.color = vec4(mix(vec3(0.7, 0.8, 1.0), vec3(1.0, 0.9, 0.7), rnd(i + 9)) * (0.6 + 1.6 * depth), 0.9);
    s.frame = v; // speed, for the streak
    return s;
}

vec4 look(vec2 q, Sprite s) {
    float stretch = 1.0 + 25.0 * max(s.frame - 0.15, 0.0);
    float d = length(vec2(q.x / stretch, q.y)) * (stretch > 1.0 ? 1.0 : 1.0);
    float a = exp(-d * d * 5.0);
    return vec4(s.color.rgb, s.color.a * a);
}
