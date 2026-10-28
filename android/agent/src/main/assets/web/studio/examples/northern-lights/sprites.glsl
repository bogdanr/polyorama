// Stars above the ridge, twinkling; fixed in the room, so they stay put across walls.
Sprite sprite(int i, float t) {
    Sprite s = sprite0();
    float span = worldRight() - worldLeft();
    s.pos = vec2(worldLeft() + rnd(i) * span, -0.2 + 0.7 * rnd(i + 500));
    float tw = 0.6 + 0.4 * sin(t * (1.0 + 3.0 * rnd(i + 900)) + rnd(i + 77) * TAU);
    s.size = 0.002 + 0.004 * pow(rnd(i + 300), 3.0);
    s.color = vec4(vec3(0.8, 0.9, 1.0) * (0.5 + 1.5 * rnd(i + 41)), tw);
    return s;
}
