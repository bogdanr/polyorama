// Bakes the studio into the env atlas (AvatarRenderer, once per surface): four 256x256 tiles,
// roughness 0.03 / 0.12 / 0.3 / 0.6, stereographic directions, sqrt(radiance / 6); alpha = the rim.
void main() {
    vec2 f = gl_FragCoord.xy;
    float layer = floor(f.x / 256.0);
    vec2 uv = vec2(fract(f.x / 256.0), f.y / 256.0);
    vec2 s = (uv - 0.5) * 4.0;
    float s2 = dot(s, s);
    vec3 d = vec3(2.0 * s, 1.0 - s2) / (1.0 + s2);
    float rough = layer < 0.5 ? 0.03 : layer < 1.5 ? 0.12 : layer < 2.5 ? 0.3 : 0.6;
    vec3 key = max(studio(d, rough, 1.0, 0.0) - vec3(0.004), vec3(0.0));
    float rim = max(studio(d, rough, 0.0, 1.0).b - 0.004, 0.0);
    o = vec4(sqrt(clamp(key / 6.0, 0.0, 1.0)), sqrt(clamp(rim / 6.0, 0.0, 1.0)));
}
