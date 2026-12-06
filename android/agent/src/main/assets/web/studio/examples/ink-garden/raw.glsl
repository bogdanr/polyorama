// raw.glsl: the whole fragment shader. The previous frame is advected along a slow curl
// field, faded a little, and new ink is dropped at seeded spots (in world space).
vec2 curl(vec2 w, float t) {
    float e = 0.02;
    float n1 = fbm(w * 1.4 + vec2(0.0, e) + t * 0.03);
    float n2 = fbm(w * 1.4 - vec2(0.0, e) + t * 0.03);
    float n3 = fbm(w * 1.4 + vec2(e, 0.0) + t * 0.03);
    float n4 = fbm(w * 1.4 - vec2(e, 0.0) + t * 0.03);
    return vec2(n1 - n2, n4 - n3) / (2.0 * e);
}

void main() {
    vec2 uv = v_uv;
    vec2 w = toW(uv);
    float t = u_time;
    // Move the previous picture along the flow (in picture units).
    vec2 vel = curl(w, t) * 0.0009 * s_flow;
    vec3 c = prev(uv - vel * vec2(1.0 / (u_place.y * WALL_ASPECT), 1.0)) * 0.992;
    // Drops: one every few seconds somewhere in the room, each its own colour.
    float slot = floor(t / 3.0);
    for (int k = 0; k < 3; k++) {
        float id = slot * 3.0 + float(k);
        vec2 at = vec2(worldLeft() + rnd(id) * (worldRight() - worldLeft()), rnd(id + 0.5) - 0.5);
        float age = t - slot * 3.0;
        float r = 0.02 + 0.03 * age;
        float d = length(w - at);
        c += pal(rnd(id + 0.25)) * 0.05 * (1.0 - smoothstep(r * 0.3, r, d)) * step(age, 1.2);
    }
    o_frag = vec4(enc(min(c, vec3(0.9))), 1.0);
}
