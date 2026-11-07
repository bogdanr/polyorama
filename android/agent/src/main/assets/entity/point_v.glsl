#version 300 es
// Points (rim lights, marine snow): AvatarGeometry points in design px from the stage centre.
uniform highp vec2 uC;
uniform highp float uScale;
uniform highp float uH;
uniform highp float uW;
uniform highp float uZoom;
layout(location = 0) in highp vec3 aPos;     // x, y design px; depth 0..1 (near 0)
layout(location = 1) in vec4 aAttr;   // radius px, halo px, brightness, kind
out float vR;
out float vHalo;
out float vB;
flat out float vKind;
out float vHalf;
void main() {
    highp vec2 px = (uC + aPos.xy * uZoom) * uScale;
    gl_Position = vec4(px.x / uW * 2.0 - 1.0, 1.0 - px.y / uH * 2.0, aPos.z * 2.0 - 1.0, 1.0);
    vHalf = aAttr.x + aAttr.y + 1.5;
    gl_PointSize = 2.0 * vHalf * uScale * uZoom;
    vR = aAttr.x; vHalo = aAttr.y; vB = aAttr.z; vKind = aAttr.w;
}
