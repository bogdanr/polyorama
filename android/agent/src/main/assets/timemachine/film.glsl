// One view of an era (plan time-machine v3): a photographed picture with its depth, alive. The near slides over the far, mist
// drifts between the trees, water carries rings and shivers, fires flicker, and all its light can go out. What is soft in it
// comes from filmair.glsl. WATER, RAIN, DARK (lights going out) and MORE (a window kept
// lit, light behind a door, a crack) are compiled in only where needed: a HY300 has 33 ms for all of a frame.
uniform sampler2D u_plate;  // the picture, with mipmaps
uniform mediump sampler2D u_soft; // filmair.glsl: the light round here, the mist
uniform mediump sampler2D u_two;  // filmair.glsl: nearness, flicker
uniform sampler2D u_aux;    // r nearness (square root), g water or ice, b light of its own
uniform vec4 u_crop;        // the part of the picture shown: left, bottom, width, height
uniform vec2 u_pan;         // how far what is nearest slides (picture widths, heights)
uniform float u_push;       // how much nearer the nearest still is (the arrival)
uniform float u_alpha;
uniform vec4 u_light;       // dim, glow, flicker, mist
uniform vec3 u_night;       // the colour left without the light
uniform vec4 u_keep;        // x, y, radius (heights), 1 = there is one
uniform vec4 u_seam;        // a door's edges: x0, y0, x1, y1
uniform float u_seamA;
uniform vec4 u_water;       // tremor, wave, crack, rain
uniform float u_wind;

vec2 T(vec2 q) { return vec2(q.x, 1.0 - q.y); }     // the pictures have their first row at the top

void main() {
    vec2 p = u_crop.xy + v_uv * u_crop.zw;
    mediump vec4 soft = texture(u_soft, v_uv);
    mediump vec4 two = texture(u_two, v_uv);
    // the near slides over the far; leaves and hanging things near us stir
    vec2 t = p - (u_pan + (p - vec2(0.5)) * u_push) * two.r;
    vec2 q = vec2(t.x + (two.b - 0.5) * 0.01, t.y);
    t = vec2(q.x, 1.0 - q.y);
    mediump vec3 a = texture(u_aux, t).rgb;
#ifdef WATER
    // the water: a slow shiver, and rings from every heavy step
    mediump float ring = 0.0;
    if (a.g > 0.02) {
        vec2 off;
        off.x = (texture(u_noise, vec2(q.x * 30.0 - 7.0, q.y * 70.0 + u_time * 0.45) * (1.0 / 256.0)).g - 0.5) * 0.004 * u_water.y;
        off.y = (texture(u_noise, vec2(q.x * 26.0 + u_time * 0.25, q.y * 90.0 - u_time * 0.5) * (1.0 / 256.0)).r - 0.5) * -0.010 * u_water.y;
        if (u_water.x > 0.003) {
            float r = length((q - vec2(0.5, 0.17)) * vec2(1.78, 4.2));
            ring = sin(r * 62.0 - u_time * 11.0) * exp(-r * 1.6) * u_water.x;
            off.y -= ring * 0.010;
        }
        t += off * a.g;
    }
#endif
    mediump vec3 col = texture(u_plate, t).rgb;
#ifdef WATER
    col += soft.rgb * (max(ring, 0.0) * 0.5 * a.g);
#endif
    // mist takes its light from what is round it, and lies on what is far
    mediump float far = 1.0 - a.r;
    col = mix(col, soft.rgb * 1.18 + 0.02, min(soft.a * 2.0 * far * far, 1.0));
#ifdef DARK
    mediump float lum = dot(col, vec3(0.30, 0.55, 0.15));
    mediump float glow = min(u_light.y, 1.0);
    // a fire that sinks turns to embers (an electric lamp just goes out)
    mediump float cold = a.b * (1.0 - glow) * smoothstep(0.45, 0.9, lum) * smoothstep(0.2, 0.6, u_light.z);
    col = mix(col, vec3(1.0, 0.30, 0.06) * lum * 1.6, cold * step(col.b * 1.15, col.r));
    // (a lamp that goes out leaves its wall as dark as the wall beside it, not a black hole)
    mediump vec3 out1 = col * (0.17 / (0.17 + 0.62 * lum));
    col = mix(col, mix(out1, col, glow) * (two.g * 2.0), a.b);
    // the light going out
    mediump float dim = u_light.x;
#ifdef MORE
    if (u_keep.w > 0.5) dim = max(dim, smoothstep(u_keep.z, u_keep.z * 0.45, length((q - u_keep.xy) * vec2(1.78, 1.0))));
#endif
    col = mix(u_night * mix(lum, lum * 0.24 / (0.24 + 0.7 * lum), a.b), col, dim);
#else
    // fires and lamps
    col *= 1.0 + a.b * (two.g * 2.0 - 1.0);
#endif
#ifdef MORE
    // light behind a door: thin and uneven round its edges, strongest at the sill, and lying on the floor before it
    if (u_seamA > 0.002) {
        vec2 size = u_seam.zw - u_seam.xy;
        vec2 d = abs(q - (u_seam.xy + u_seam.zw) * 0.5) - size * 0.5;
        d.x *= 1.78;
        float e = abs(max(d.x, d.y));
        float up = clamp((q.y - u_seam.y) / size.y, 0.0, 1.0);
        float some = (0.35 + 1.0 * vnoise(q * vec2(46.0, 30.0) + vec2(0.0, u_time * 0.25))) * mix(1.15, 0.45, up);
        float floorLight = step(q.y, u_seam.y) * exp(-(u_seam.y - q.y) * 11.0)
            * smoothstep(size.x * 0.5 + (u_seam.y - q.y) * 0.9 + 0.012, size.x * 0.28, abs(q.x - (u_seam.x + u_seam.z) * 0.5));
        col += vec3(1.0, 0.70, 0.30) * u_seamA * (smoothstep(0.0042, 0.0006, e) * some + 0.24 * exp(-e * 30.0) * (0.6 + 0.4 * some) + 0.40 * floorLight);
    }
    // a crack running through the ice, with two that leave it
    if (u_water.z > 0.0 && a.g > 0.05) {
        float x = q.x - 0.08;
        float jag = 0.060 * (vnoise(vec2(x * 17.0, 3.0)) - 0.5) + 0.030 * (vnoise(vec2(x * 63.0, 9.0)) - 0.5) + 0.010 * (vnoise(vec2(x * 190.0, 5.0)) - 0.5);
        float y0 = 0.20 + jag + 0.10 * x;
        float w = 0.0005 + 0.0016 * vnoise(vec2(x * 34.0, 1.0));
        float run = step(x, u_water.z) * step(0.0, x);
        float l = smoothstep(w * 2.0, w * 0.6, abs(q.y - y0)) * run;
        float x1 = x - 0.27;
        l += 0.75 * smoothstep(0.0020, 0.0005, abs(q.y - (0.227 - 0.42 * x1 + jag * 0.7))) * run * step(0.0, x1) * step(x1, 0.24);
        float x2 = x - 0.52;
        l += 0.75 * smoothstep(0.0018, 0.0005, abs(q.y - (0.252 + 0.30 * x2 + jag * 0.6))) * run * step(0.0, x2) * step(x2, 0.20);
        col += vec3(0.70, 0.92, 1.0) * (min(l, 1.0) * 0.8 + 0.10 * exp(-abs(q.y - y0) * 90.0) * run) * a.g;
    }
#endif
#ifdef RAIN
    // rain: two sheets of fine slanted threads (the noise pulled long), seen only where there is light behind them
    {
        float x = q.x + q.y * 0.035;
        mediump float r1 = texture(u_noise, vec2(x * 1.05, (q.y * 2.6 + u_time * 4.6) * (1.0 / 256.0))).b;
        mediump float r2 = texture(u_noise, vec2(x * 1.70 + 0.37, (q.y * 3.6 + u_time * 5.4) * (1.0 / 256.0))).a;
        col += (soft.rgb * 0.6 + 0.05) * ((max(r1 - 0.76, 0.0) + 0.8 * max(r2 - 0.78, 0.0)) * two.a * u_water.w * u_light.x);
    }
#endif
    o_frag = vec4(col * u_alpha, 1.0);
}
