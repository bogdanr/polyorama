// Ribbons: a lit thread inside translucent tissue, crisp at its edges (prepended: common.glsl).
in float vAcross;
in float vHw;
in float vAlong;
in float vBright;
flat in float vKind;
const vec3 CYAN = vec3(0.247, 0.847, 0.910);
const vec3 VIOLET = vec3(0.659, 0.545, 1.0);
const vec3 MAGENTA = vec3(1.0, 0.361, 0.659);
void main() {
    float d = abs(vAcross) * (vHw + 1.2) - vHw;
    float cov = cover(d);
    vec3 c = vKind < 0.5 ? mix(CYAN, VIOLET, vAlong) : mix(MAGENTA, VIOLET, vAlong * 0.8);
    float b = vBright * (1.0 - 0.55 * abs(vAcross));
    o = lit(c * b * cov, cov * min(1.0, vBright) * 0.8);
}
