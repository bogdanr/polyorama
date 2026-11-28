// A world's back plate (plan time-machine v1): the sky and the far layers with the air between
// them, drawn ONCE per world into a picture of this wall's stretch. A Mali-G31 cannot do this for
// every pixel of every frame (it ran at 10 frames a second); live.glsl then shows the plate under
// the near layers and adds what moves. Colours are paint (the panel's own gamma).

uniform sampler2D u_l0;  // far ... the far shore
uniform sampler2D u_l1;
uniform sampler2D u_l2;
uniform vec2 u_tex;         // where the layers' pictures start along the room (wall widths) and 1 / their width
uniform vec4 u_haze[3];     // per layer: the colour of the air in front of it, and how much
uniform vec2 u_hazeY[3];    // per layer: the height the air is thickest at, and how far up it thins out
uniform vec3 u_skyTop;
uniform vec3 u_skyMid;
uniform vec3 u_skyLow;
uniform vec3 u_skyHor;
uniform float u_horizon;
uniform vec3 u_sun;         // where: along the room (wall widths), height, and its size in heights
uniform vec3 u_sunCol;
uniform vec3 u_glowCol;
uniform vec3 u_cloud;
uniform float u_stars;
uniform vec2 u_water;       // a lake in front of the far shore: its far edge and near edge (heights); 0 = none
uniform float u_strip;      // the room's whole strip, in wall widths (the sky closes around it)

/** The short way around the room from a to b, in wall widths. */
float around(float a, float b) {
    float d = a - b;
    return d - u_strip * floor(d / u_strip + 0.5);
}

vec4 layer(sampler2D tex, float xs, float y) { return texture(tex, vec2((xs - u_tex.x) * u_tex.y, 1.0 - y)); }

/** The air in front of a layer: thickest at its foot, warmer and brighter towards the sun. */
vec4 air(vec4 c, int i, float y, float sunward) {
    float k = u_haze[i].a * smoothstep(u_hazeY[i].x + u_hazeY[i].y, u_hazeY[i].x, y);
    vec3 h = mix(u_haze[i].rgb, u_glowCol, 0.35 * sunward);
    k = min(1.0, k * (1.0 + 0.6 * sunward));
    return vec4(mix(c.rgb, h * c.a, k), c.a);
}

void main() {
    float xs = u_place.x + v_uv.x * u_place.y;       // along the room, wall widths
    float xh = xs * WALL_ASPECT;                      // the same in heights
    float y = v_uv.y;

    // ---- the sky
    float up = (y - u_horizon) / (1.0 - u_horizon);
    vec3 col = mix(u_skyHor, u_skyLow, smoothstep(0.0, 0.16, up));
    col = mix(col, u_skyMid, smoothstep(0.10, 0.52, up));
    col = mix(col, u_skyTop, smoothstep(0.45, 1.0, up));

    vec2 toSun = vec2(around(xs, u_sun.x) * WALL_ASPECT, y - u_sun.y);
    float ds = length(toSun);
    float sunward = exp(-ds * ds / 0.9);

    // stars, where the sky is dark
    vec2 sc = vec2(xh, y) * 46.0;
    vec4 sr = rnd4(sc + u_seed);
    vec2 sp = fract(sc) - 0.25 - 0.5 * sr.xy;
    float star = smoothstep(0.085, 0.0, length(sp)) * step(0.80, sr.z);
    col += u_stars * star * smoothstep(0.50, 0.95, up) * (0.3 + 0.7 * sr.w) * (1.0 - sunward);

    // the sun's light in the air, then the sun
    col += u_glowCol * (0.50 * exp(-ds / 0.22) + 0.22 * exp(-ds / 0.75));
    float r = u_sun.z * 0.5;
    col = mix(col, u_sunCol, smoothstep(r + 0.004, r - 0.004, ds));

    // long thin clouds low in the sky, lit from below
    float cn = vnoise(vec2(xh * 0.55, y * 6.0 + 3.0)) * 0.65 + vnoise(vec2(xh * 1.7, y * 17.0)) * 0.35;
    float cl = smoothstep(0.60, 0.74, cn) * smoothstep(0.05, 0.20, up) * smoothstep(0.80, 0.38, up);
    col = mix(col, mix(u_cloud, u_sunCol, 0.6 * sunward), cl * (0.22 + 0.55 * sunward));
    vec3 skyAtHorizon = mix(u_skyHor, u_glowCol, 0.5 * sunward);

    // ---- the far layers, each behind its own air
    vec4 c;
    c = air(layer(u_l0, xs, y), 0, y, sunward); col = col * (1.0 - c.a) + c.rgb;
    c = air(layer(u_l1, xs, y), 1, y, sunward); col = col * (1.0 - c.a) + c.rgb;
    // mist lying in the valley between the hills and the shore
    float m1 = vnoise(vec2(xh * 0.7, y * 5.0 + 11.0));
    col = mix(col, mix(u_haze[1].rgb, u_glowCol, 0.4 * sunward), 0.55 * m1 * smoothstep(u_hazeY[1].x + 0.11, u_hazeY[1].x - 0.02, y));
    c = air(layer(u_l2, xs, y), 2, y, sunward); col = col * (1.0 - c.a) + c.rgb;
    // the lake: the sky upside down, darker, with the far shore's reflection along its edge
    // (its ripples and the sun's road of glitter move: live.glsl)
    if (u_water.x > 0.0 && y < u_water.x) {
        float dpt = (u_water.x - y) / (u_water.x - u_water.y);            // 0 = far edge, 1 = near edge
        vec3 wat = mix(mix(u_haze[2].rgb, skyAtHorizon, 0.35) * 0.92, mix(u_skyMid, u_skyLow, 0.25) * 0.85, smoothstep(0.0, 1.0, dpt));
        wat = mix(wat, u_haze[2].rgb * 0.45, 0.55 * smoothstep(0.22, 0.0, dpt));
        float sx = around(xs, u_sun.x) * WALL_ASPECT;
        wat += u_glowCol * exp(-sx * sx / (0.006 + 0.05 * dpt * dpt)) * 0.22;
        // the far shore, the hills and what stands on them upside down in the water (plan time-machine v3),
        // broken by ripples into streaks, darker and fading towards the room
        // (2026-11-28: a gentle sway and rows of calm and rippled water, not a zigzag; two taps down the
        // mirrored line stretch the lights into streaks, as lights on water at night are)
        float ym = 2.0 * u_water.x - y;
        float rip = (vnoise(vec2(xh * 1.3 + 7.0, y * 38.0)) - 0.5) * 0.004 * (0.5 + dpt);
        float streak = smoothstep(0.25, 0.70, vnoise(vec2(xh * 0.9, y * 70.0)));
        vec3 refl = vec3(0.0);
        float ra = 0.0;
        for (int tap = 0; tap < 2; tap++) {
            float yy = ym + float(tap) * 0.012 * (0.3 + dpt);
            vec4 r2 = layer(u_l2, xs + rip, yy);
            vec4 r1 = layer(u_l1, xs + rip, yy);
            vec4 r0 = layer(u_l0, xs + rip, yy);
            refl += 0.5 * (r2.rgb + (r1.rgb + r0.rgb * (1.0 - r1.a)) * (1.0 - r2.a));
            ra += 0.5 * (1.0 - (1.0 - r2.a) * (1.0 - r1.a) * (1.0 - r0.a));
        }
        wat = mix(wat, mix(wat, refl * 0.78 + wat * 0.12, ra), 0.75 * (1.0 - 0.55 * dpt) * (0.55 + 0.45 * streak));
        col = mix(col, wat, smoothstep(u_water.x, u_water.x - 0.004, y));
    }

    // paint -> panel: a dither against banding in the long gradients (it is baked in: the plate is still)
    float d = hash1(gl_FragCoord.xy) + hash1(gl_FragCoord.xy + 17.13) - 1.0;
    o_frag = vec4(clamp(col + d / 255.0, 0.0, 1.0), 1.0);
}
