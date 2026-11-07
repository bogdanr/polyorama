#version 300 es
// A rigged god's body (GodModel), skinned here: its bones' 3x4 matrices in a float texture (64
// bones a row, 3 texels each, Rig.palette's own layout), up to four per vertex; then placed on the
// stage (uPlace: model units -> design px from the stage centre, y down, z toward us) and seen
// through the stage's perspective camera (uPersp px away), as RigLook.project.
uniform highp vec2 uC;
uniform highp float uScale;
uniform highp float uH;
uniform highp float uW;
uniform highp float uZoom;
uniform highp float uPersp;
uniform highp mat4 uPlace;
#ifdef BONES_U
uniform highp vec4 uBoneU[BONES_U * 3];   // few bones: uniforms (much cheaper than texture reads on the Mali)
#else
uniform highp sampler2D uBones;
#endif
layout(location = 0) in highp vec3 aPos;
layout(location = 1) in vec3 aNrm;
layout(location = 2) in vec4 aTan;
layout(location = 3) in vec2 aUv;
layout(location = 4) in mediump uvec4 aJnt;
layout(location = 5) in vec4 aWgt;
layout(location = 6) in float aPart;
out highp vec3 vP;     // stage position, design px
out mediump vec3 vN;
out mediump vec3 vT;
out mediump vec3 vB;
out mediump vec2 vUv;
out highp float vY;    // model height (units), for the reveal
flat out float vPart;

highp mat4 bone(uint j) {
#ifdef BONES_U
    int i = int(j) * 3;
    highp vec4 r0 = uBoneU[i], r1 = uBoneU[i + 1], r2 = uBoneU[i + 2];
#else
    ivec2 c = ivec2(int(j & 63u) * 3, int(j >> 6));
    highp vec4 r0 = texelFetch(uBones, c, 0);
    highp vec4 r1 = texelFetch(uBones, c + ivec2(1, 0), 0);
    highp vec4 r2 = texelFetch(uBones, c + ivec2(2, 0), 0);
#endif
    // rows -> a column-major mat4
    return mat4(r0.x, r1.x, r2.x, 0.0, r0.y, r1.y, r2.y, 0.0, r0.z, r1.z, r2.z, 0.0, r0.w, r1.w, r2.w, 1.0);
}

void main() {
    highp mat4 m = bone(aJnt.x) * aWgt.x;
    if (aWgt.y > 0.0) m += bone(aJnt.y) * aWgt.y;
    if (aWgt.z > 0.0) m += bone(aJnt.z) * aWgt.z;
    if (aWgt.w > 0.0) m += bone(aJnt.w) * aWgt.w;
    highp vec4 mp = m * vec4(aPos, 1.0);
    vY = mp.y;
    highp vec4 p = uPlace * mp;
    mat3 r = mat3(uPlace) * mat3(m);
    vN = normalize(r * aNrm);
    vT = r * aTan.xyz;
    vB = r * (cross(aNrm, aTan.xyz) * aTan.w);
    vUv = aUv;
    vPart = aPart;
    vP = p.xyz;
    highp float k = uPersp / (uPersp - p.z);
    highp vec2 px = (uC + p.xy * k * uZoom) * uScale;
    gl_Position = vec4(px.x / uW * 2.0 - 1.0, 1.0 - px.y / uH * 2.0, clamp(0.5 - p.z / 6000.0, 0.0, 1.0) * 2.0 - 1.0, 1.0);
}
