#version 300 es
// A god's 3D body (AvatarGeometry.Mesh): projected on the CPU, design px + depth.
uniform highp vec2 uC;
uniform highp float uScale;
uniform highp float uH;
uniform highp float uW;
uniform highp float uZoom;
layout(location = 0) in highp vec3 aPos;   // x, y design px; depth 0..1
layout(location = 1) in vec4 aAttr;        // facing |n.z|, u, v, light
out float vFacing;
out vec2 vUv;
void main() {
    highp vec2 px = (uC + aPos.xy * uZoom) * uScale;
    gl_Position = vec4(px.x / uW * 2.0 - 1.0, 1.0 - px.y / uH * 2.0, aPos.z * 2.0 - 1.0, 1.0);
    vFacing = aAttr.x; vUv = aAttr.yz;
}
