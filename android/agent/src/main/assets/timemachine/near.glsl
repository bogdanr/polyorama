// One near layer of a world (plan time-machine v1), over the back plate and the creatures behind it:
// this wall's own painted picture, moved by the view, behind its air.

uniform sampler2D u_tex;
uniform vec4 u_v;           // the view: slide (wall widths), zoom, where the picture starts, 1 / its width
uniform vec4 u_haze;        // the air in front of it: colour, amount
uniform vec2 u_hazeY;       // ... thickest at this height, thinning out this far up
uniform float u_horizon;
uniform float u_alpha;      // 0..1: how much of the world is there
uniform float u_bright;
uniform vec2 u_wind;        // the wind in what is painted here: how far its tops lean (heights), from which height up

void main() {
    float xs = u_place.x + v_uv.x * u_place.y;
    float cx = u_place.x + u_place.y * 0.5;
    vec2 q = vec2((cx + (xs - cx) / u_v.y + u_v.x - u_v.z) * u_v.w, u_horizon + (v_uv.y - u_horizon) / u_v.y);
    if (u_wind.x > 0.0) {
        // a slow gust going along the room and a quicker shiver; long waves, so a tree leans as one thing
        float lean = sin(u_time * 0.62 + xs * 2.3) + 0.45 * sin(u_time * 1.57 + xs * 5.1 + 1.3);
        q.x += u_wind.x * lean * clamp((q.y - u_wind.y) * 3.0, 0.0, 1.0) * u_v.w / WALL_ASPECT;
    }
    vec4 c = texture(u_tex, vec2(q.x, 1.0 - q.y));
    c.rgb = mix(c.rgb, u_haze.rgb * c.a, u_haze.a * smoothstep(u_hazeY.x + u_hazeY.y, u_hazeY.x, q.y));
    // premultiplied: it covers what is behind it even while the world is still coming out of the light
    o_frag = vec4(c.rgb * (u_alpha * u_bright), c.a);
}
