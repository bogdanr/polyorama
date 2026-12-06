// Rain on a window, the far side of the glass: a city at night, far out of focus. Its lights are large
// soft discs (bokeh), one a cell in two layers, over wide patches of warm and cold glow; misted glass
// blurs them further and lays a faint veil over the dark. The drops are sprites (sprites.glsl): each
// shows this picture through it with behind(), so this can stay soft and cheap while they are sharp.
// Every smoothstep(a, b, x) here has a < b: the other way round is undefined, and some GPUs draw blocks.
vec3 bg(vec2 uv, vec2 p, vec2 w, float t) {
    float focus = mix(0.30, 0.0, s_mist);           // 0 = far out of focus (a big dim disc), 1 = a small bright point
    vec3 c = vec3(0.0);
    for (int k = 0; k < 2; k++) {
        vec2 g = w * (k == 0 ? 3.3 : 5.9) + float(k) * 17.3;
        vec2 id = floor(g);
        vec4 r = rnd4(id + u_seed + float(k) * 71.0);
        float rad = mix(0.46, 0.09, focus) * (0.35 + 0.65 * r.z);
        vec2 at = id + 0.5 + (r.xy - 0.5) * (1.0 - 2.0 * rad);   // a disc never leaves its cell: one lookup a layer
        float d = length(g - at);
        float disc = (1.0 - smoothstep(rad * 0.72, rad, d)) * (0.55 + 0.45 * smoothstep(rad * 0.35, rad, d));
        vec3 col = r.w < 0.22 ? vec3(1.0, 0.55, 0.16) : r.w < 0.34 ? vec3(1.0, 0.16, 0.10)
                 : r.w < 0.48 ? vec3(0.45, 0.70, 1.0) : r.w < 0.56 ? vec3(0.30, 1.0, 0.55) : vec3(1.0, 0.86, 0.62);
        float on = step(r.w, s_city) * (0.75 + 0.25 * sin(t * (0.2 + r.z) + r.w * 40.0));
        float power = 0.45 + 1.55 * r.y * r.y;                   // many faint lights, a few strong ones
        c += col * col * on * disc * power * 0.042 / (0.045 + rad * rad);
    }
    // The lights sit along the skyline: above it the night, below it the street.
    float band = (1.0 - smoothstep(-0.05, 0.34, w.y)) * smoothstep(-0.75, -0.28, w.y);
    float warm = vnoise(w * 1.3 + 3.0), lum = vnoise(w * 2.1 + 11.0);
    vec3 glow = mix(vec3(0.95, 0.42, 0.14), vec3(0.16, 0.34, 0.95), smoothstep(0.35, 0.65, warm)) * (0.010 + 0.11 * lum * lum);
    return (c + glow) * band + vec3(0.0016, 0.0022, 0.0040) * (1.0 - smoothstep(-0.5, 0.5, w.y)) + vec3(0.0010, 0.0013, 0.0020) * s_mist;
}
