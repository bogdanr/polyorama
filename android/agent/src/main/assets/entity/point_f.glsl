// Points: a crisp disc, and for lights a small halo that ends at its own edge (prepended: common.glsl).
in float vR;
in float vHalo;
in float vB;
flat in float vKind;
in float vHalf;
const vec3 CYAN = vec3(0.247, 0.847, 0.910);
void main() {
    float d = length(gl_PointCoord - 0.5) * 2.0 * vHalf;
    float core = cover(d - vR);
    float halo = vHalo > 0.0 ? exp(-(d - vR) / (vHalo * 0.35)) * (1.0 - sstep(vHalo * 0.5, vHalo, d - vR)) * 0.45 : 0.0;
    // a light organ: its own colour (kind 3 + 0 deep blue .. 1 green-cyan), white-hot only as it flashes
    vec3 organ = mix(vec3(0.12, 0.42, 1.0), vec3(0.25, 1.0, 0.75), fract(vKind));
    vec3 c = vKind > 3.5 ? vec3(1.0, 0.95, 0.84)   // a star (the Eternal's): warm white
        : vKind > 2.5 ? mix(organ, vec3(0.85, 0.95, 1.0), sstep(0.7, 1.0, vB) * 0.7) : vec3(0.72, 0.84, 0.95);
    float k = max(core, halo);
    o = lit(c * (core + halo * (1.0 - core)) * vB, k * vB);
}
