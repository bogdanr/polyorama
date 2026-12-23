// What is soft in a view of an era (plan time-machine v3), drawn small (a quarter of the wall's width and height) before film.glsl:
// o_frag = the light round each place and how thick the mist is there, o_two = how near it is (what slides), the fires' flicker,
// how the leaves stir, the light behind the rain.
uniform sampler2D u_plate;  // the picture, with mipmaps
uniform sampler2D u_aux;    // r nearness (square root), g water or ice, b light of its own
uniform vec4 u_crop;        // the part of the picture shown: left, bottom, width, height
uniform vec2 u_pan;         // how far what is nearest slides (picture widths, heights)
uniform float u_push;       // how much nearer the nearest still is (the arrival)
uniform vec4 u_light;       // dim, glow, flicker, mist
uniform float u_wind;

vec2 T(vec2 q) { return vec2(q.x, 1.0 - q.y); }     // the pictures have their first row at the top
float near1(vec2 q) { return texture(u_aux, T(q)).r; }

void main() {
    vec2 p = u_crop.xy + v_uv * u_crop.zw;
    vec2 slide = u_pan + (p - vec2(0.5)) * u_push;
    vec2 px = vec2(0.6) / u_res;
    // the near slides over the far: the nearest of what stands round where this place looks
    float n = max(max(near1(p + px), near1(p - px)), max(near1(p + vec2(px.x, -px.y)), near1(p + vec2(-px.x, px.y))));
    n = max(n, near1(p - slide * n));
    vec2 q = p - slide * n;
    vec3 air = textureLod(u_plate, T(q), 5.5).rgb;
    // mist, each depth drifting at its own pace
    float m = vnoise(vec2(q.x * 3.0 - u_time * (0.020 + 0.05 * n), q.y * 5.0 + n * 9.0)) * 0.65
            + vnoise(vec2(q.x * 8.0 - u_time * (0.045 + 0.09 * n), q.y * 11.0 + n * 23.0 + 40.0)) * 0.35;
    m = smoothstep(0.35, 0.85, m) * smoothstep(1.0, 0.25, q.y) * u_light.w * 0.75;
    // fires and lamps: each place at its own moment
    float f = vnoise(vec2(q.x * 5.0 + u_time * 0.7, q.y * 3.0 - u_time * 4.5)) * 0.7
            + vnoise(vec2(u_time * 11.0, q.x * 3.0)) * 0.3;
    o_frag = vec4(air, m * 0.5);
    float gain = max(u_light.y, 1.0) * (1.0 + u_light.z * 0.55 * (f - 0.5) * min(u_light.y, 1.0));
    // leaves and hanging things near us stir
    float stir = u_wind * n * n * n * 0.35 * sin(u_time * 0.9 + q.y * 4.0 + q.x * 7.0) * q.y;
    // (and how much light there is behind the rain)
    o_two = vec4(n, gain * 0.5, 0.5 + stir, smoothstep(0.04, 0.45, dot(air, vec3(0.3, 0.55, 0.15))));
}
