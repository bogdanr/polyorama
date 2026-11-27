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

vec2 view(vec4 v, float xs, float y) {
    float cx = u_place.x + u_place.y * 0.5;
    return vec2((cx + (xs - cx) / v.y + v.x - v.z) * v.w, u_horizon + (y - u_horizon) / v.y);
}

void main() {
    float xs = u_place.x + v_uv.x * u_place.y;
    float y = v_uv.y;
    vec2 pq = view(u_pv, xs, y);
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

    o_frag = vec4(col * (u_alpha * u_bright), 1.0);
}
