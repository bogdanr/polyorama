// A god's body as living tissue in the dark (prepended: common.glsl): nearly black, so its own
// lights carry it, with a crisp cold rim where it turns away from us (its silhouette, its fins).
in float vFacing;
in vec2 vUv;
void main() {
    float rim = pow(1.0 - clamp(vFacing, 0.0, 1.0), 3.0);
    vec3 c = vec3(0.006, 0.010, 0.022) + vec3(0.10, 0.22, 0.42) * rim * uRim;
    o = lit(c, 0.93);
}
