// A world on the wall, every frame (plan time-machine v1): the back plate (plate.glsl, drawn once)
// and what moves over it (the lake's glitter, a drift of mist). The creatures and the two near
// layers (near.glsl) are drawn over this. Kept small: a Mali-G31 has 30 frames a second to do it.

uniform sampler2D u_plate;
uniform vec4 u_pv;          // the plate's view: slide (wall widths), zoom, where its picture starts, 1 / its width
uniform vec2 u_hazeY;       // the grove's air: thickest at this height (the mist lies just above it)
uniform vec4 u_mist;        // the drifting mist behind the grove: colour, amount
uniform float u_horizon;
uniform vec3 u_sun;         // along the room (wall widths), height, size
uniform vec3 u_sunCol;
uniform vec2 u_water;       // the lake's far and near edge (heights); 0 = none
uniform float u_strip;
uniform float u_alpha;      // 0..1: how much of the world is there (it comes out of the light)
uniform float u_bright;
uniform vec2 u_fw;          // fireworks: where they go up along the strip (wall widths), and 1 = this world has them

/**
 * Fireworks (2026-11-28): a show of about forty seconds every two and a half minutes, a shell every
 * second or so to either side of the landmark, each a ring of sparks flying out, falling a little
 * and fading, gold, red, green or white. Constant work per pixel: a spark is found by its angle.
 * Small and never a flash: each burst lights a few hundred pixels.
 */
vec3 fireworks(float xs, float y) {
    vec3 c = vec3(0.0);
    float cyc = mod(u_time, 150.0);
    if (u_fw.y < 0.5 || cyc > 42.0) return c;
    float dx0 = xs - u_fw.x;
    dx0 -= u_strip * floor(dx0 / u_strip + 0.5);
    if (abs(dx0) > 1.3) return c;
    for (int k = 0; k < 3; k++) {
        float slot = floor(u_time / 1.15) - float(k);
        float age = u_time - slot * 1.15;
        vec4 r = rnd4(vec2(slot, 91.0));
        if (r.w < 0.12) continue;
        // to one side of the landmark or the other, never right on it
        float side = r.x < 0.5 ? -1.0 : 1.0;
        vec2 ctr = vec2((0.40 + 0.40 * fract(r.x * 7.0)) * side, 0.74 + 0.15 * r.y);
        vec2 d = vec2((dx0 - ctr.x) * WALL_ASPECT, y - ctr.y);
        float rise = 0.7;
        if (age < rise) {
            // the shell going up: a short bright trail
            float hy = ctr.y - 0.28 * (1.0 - age / rise);
            float tr = smoothstep(0.003, 0.0, abs(d.x)) * smoothstep(0.05, 0.0, abs(y - hy + 0.025)) * step(y, hy);
            c += vec3(1.0, 0.85, 0.6) * tr * 0.8;
            continue;
        }
        float t = age - rise;
        if (t > 2.4) continue;
        d.y += 0.045 * t * t;                               // the sparks fall as they fly
        float R = (0.13 + 0.09 * r.z) * (1.0 - exp(-t * 3.2));
        float rr = length(d);
        if (rr > R + 0.03) continue;
        float N = 26.0;
        float a = atan(d.y, d.x);
        float idx = floor(a / TAU * N + 0.5);
        float across = abs(sin(a - idx / N * TAU)) * rr;
        vec4 h = rnd4(vec2(idx + slot * 3.0, 17.0));
        float rad = R * (0.82 + 0.25 * h.x);
        float len = 0.025 + 0.03 * t;
        float along = smoothstep(rad - len, rad, rr) * smoothstep(rad + 0.004, rad, rr);
        float w = smoothstep(0.0075, 0.001, across);
        // each spark's head: a brighter bead at its tip
        float bead = smoothstep(0.012, 0.0, abs(rr - rad)) * smoothstep(0.011, 0.002, across);
        float fade = smoothstep(2.4, 0.9, t) * (t > 1.4 ? 0.5 + 0.5 * step(0.4, fract(u_time * 7.0 + h.y)) : 1.0);
        vec3 col = r.z < 0.3 ? vec3(1.0, 0.72, 0.25) : r.z < 0.55 ? vec3(1.0, 0.25, 0.15) : r.z < 0.8 ? vec3(0.35, 1.0, 0.45) : vec3(0.85, 0.92, 1.0);
        c += col * (along * w * 1.8 + bead * 1.6) * fade;
    }
    return c;
}

vec2 view(vec4 v, float xs, float y) {
    float cx = u_place.x + u_place.y * 0.5;
    return vec2((cx + (xs - cx) / v.y + v.x - v.z) * v.w, u_horizon + (y - u_horizon) / v.y);
}

void main() {
    float xs = u_place.x + v_uv.x * u_place.y;
    float y = v_uv.y;
    vec2 pq = view(u_pv, xs, y);
    // the lake is never still: what it mirrors shivers a little, more towards the room
    if (pq.y < u_water.x && pq.y > u_water.y - 0.03) {
        float dp = (u_water.x - pq.y) / (u_water.x - u_water.y);
        pq.x += (0.0006 + 0.0022 * dp) * sin(pq.y * 420.0 / (0.6 + dp) - u_time * 1.9 + xs * 9.0) * u_pv.w;
    }
    vec3 col = texture(u_plate, pq).rgb;

    if (pq.y < u_water.x && pq.y > u_water.y - 0.03) {
        // the sun's road across the lake: soft dashes that come and go, in cells that fan out from
        // under the sun and grow towards the room
        float dpt = (u_water.x - pq.y) / (u_water.x - u_water.y);
        float d = xs - u_sun.x;
        float sx = (d - u_strip * floor(d / u_strip + 0.5)) * WALL_ASPECT;
        float road = exp(-sx * sx / (0.006 + 0.05 * dpt * dpt));
        vec2 gc = vec2(sx * mix(150.0, 55.0, dpt), pow(dpt, 0.55) * 34.0);
        vec4 g = rnd4(gc);
        vec2 gf = fract(gc) - 0.5;
        float shape = smoothstep(0.46, 0.10, abs(gf.x + 0.3 * (g.w - 0.5))) * smoothstep(0.30, 0.06, abs(gf.y));
        float ph = fract(g.x + u_time * (0.25 + 0.4 * g.y));
        float tw = smoothstep(0.55, 0.75, ph) * smoothstep(1.0, 0.85, ph);
        col += u_sunCol * step(0.80 - 0.55 * road, g.z) * tw * shape * (0.07 + 0.80 * road) * smoothstep(0.0, 0.05, dpt);
    } else if (y < u_hazeY.x + 0.20) {
        // mist drifting low in front of the far shore
        float m = vnoise(vec2(xs * 1.9 - u_time * 0.016, y * 6.0 + 29.0));
        col = mix(col, u_mist.rgb, u_mist.a * m * smoothstep(u_hazeY.x + 0.20, u_hazeY.x + 0.02, y));
    }

    // fireworks behind the near layers, never over the land in front (it is drawn over them)
    col += fireworks(xs, y) * step(u_horizon + 0.05, pq.y);

    o_frag = vec4(col * (u_alpha * u_bright), 1.0);
}
