#version 300 es
// Ribbons (tentacles, arms): AvatarGeometry vertices in design px from the stage centre.
uniform highp vec2 uC;
uniform highp float uScale;
uniform highp float uH;
uniform highp float uW;
uniform highp float uZoom;
layout(location = 0) in highp vec2 aPos;
layout(location = 1) in vec4 aAttr;   // across -1..1, half width px, along 0..1, brightness
layout(location = 2) in float aKind;
out float vAcross;
out float vHw;
out float vAlong;
out float vBright;
flat out float vKind;
void main() {
    highp vec2 px = (uC + aPos * uZoom) * uScale;
    gl_Position = vec4(px.x / uW * 2.0 - 1.0, 1.0 - px.y / uH * 2.0, 0.0, 1.0);
    vAcross = aAttr.x; vHw = aAttr.y; vAlong = aAttr.z; vBright = aAttr.w; vKind = aKind;
}
