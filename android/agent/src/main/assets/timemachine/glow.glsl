// The tunnel's light (plan time-machine v1): the bright way ahead, a faint ember behind and the deep
// colour of the tube, per pixel but cheap. The strands, sparks, rings and dials are real lines in
// space (TimeTunnel), drawn over this.

uniform vec3 u_hot;
uniform vec3 u_warm;
uniform vec3 u_deep;
uniform float u_power;   // 0..1: the tunnel's strength
uniform float u_core;    // 0..1: the light at the end, swelling at the arrival

void main() {
    float ahead = roomRay(v_uv).z;                   // 1 = dead ahead, -1 = dead behind
    float f = sat(ahead);
    float f2 = f * f; float f4 = f2 * f2; float f8 = f4 * f4; float f16 = f8 * f8;
    float f64 = f16 * f16; f64 *= f64;
    vec3 col = u_deep * (0.012 + 0.08 * f4);
    col += u_hot * (f64 * f64 * 1.8 + f16 * 0.20) * (0.6 + 2.5 * u_core);
    float b = sat(-ahead); float b4 = b * b; b4 *= b4; float b16 = b4 * b4; b16 *= b16;
    col += u_warm * b16 * b16 * 0.12;
    // the arrival: the light ahead opens over the whole room
    float wide = ahead * 0.5 + 0.5;
    col += u_hot * u_core * u_core * (0.2 + 0.8 * wide * wide);
    o_frag = vec4(finish(col * u_power), 1.0);
}
