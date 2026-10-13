// Breathe: one big round pool of light, slowly breathing (8 s), as calm as a sleeping room.
// An ellipse that just touches the frame and fades to black there: bright, but no rectangle.
vec3 shape(vec2 uv, vec2 p, vec2 w, float t) {
    float b = 0.5 + 0.5 * sin(t * TAU / 8.0);
    b = b * b * (3.0 - 2.0 * b);                  // linger a little at full and at rest
    float asp = u_res.x / u_res.y;
    float r = length(p / vec2(0.5 * asp, 0.5)) / (0.93 + 0.07 * b);
    float m = 1.0 - smoothstep(0.5, 1.1, r);      // a wide bright plateau, a long soft rim
    return vec3(m * (0.8 + 0.2 * b));
}
