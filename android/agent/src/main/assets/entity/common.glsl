#version 300 es
// The entity's drawn avatars (plan entity-v1, E5b): what every god shares. Prepended to each
// avatar's shader by AvatarRenderer (and by the host look-dev harness). Distances are design px
// (1280x720), y down; z points toward the viewer.
// half precision by default (the Mali-G31 does twice the work in fp16); positions, time and hashes
// stay highp: coverage at ~300 px is still exact to a quarter of a pixel
precision mediump float;
precision highp int;
uniform highp vec2 uC;        // the avatar's centre, design px
uniform highp float uScale;   // surface px per design px
uniform highp float uH;       // surface height, px
uniform highp float uT;       // seconds, wraps every hour
uniform float uFade;    // 0..1 the avatar's presence
uniform float uVeil;    // 0..1 black over the wall
uniform highp float uZoom;    // camera push-in
uniform float uLight;   // 0..1 the studio's key, window and bounce
uniform float uRim;     // 0..1 its rim strip
uniform sampler2D uEnv; // the studio baked for four roughnesses (bake.glsl), 1024x256
out vec4 o;

const float PI = 3.14159265;
const float TAU = 6.2831853;

// premultiplied light [c] at coverage [a]; every pass is blended (ONE, ONE_MINUS_SRC_ALPHA) over the
// veil the renderer clears first, so the wall shows through wherever the god does not cover it
vec4 lit(vec3 c, float a) {
    return vec4(min(c, vec3(1.0)) * uFade, clamp(a, 0.0, 1.0) * uFade);
}
vec4 none() { return vec4(0.0); }

// coverage of a shape [d] design px outside its edge (negative inside): one pixel of antialiasing
float cover(highp float d) { return clamp(0.5 - d * uScale * uZoom, 0.0, 1.0); }
// a line [hw] design px either side of where [d] is 0
float line(highp float d, float hw) { return cover(abs(d) - hw); }
// a band between radii (or any two distances)
float band(highp float x, float a, float b) { return min(cover(a - x), cover(x - b)); }

highp float hash(highp vec2 q) {
    highp vec3 p3 = fract(vec3(q.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}
highp float hash1(highp float x) { return hash(vec2(x, 17.31)); }

// the angle between a and b, 0..PI
float adiff(float a, float b) { return abs(mod(a - b + PI, TAU) - PI); }
float sstep(float a, float b, float x) { return smoothstep(a, b, x); }

// the design-px point under this fragment, from the avatar's centre, through the camera's push-in
highp vec2 here() { return (vec2(gl_FragCoord.x, uH - gl_FragCoord.y) / uScale - uC) / uZoom; }

// 8-bit output without banding in the dark gradients: an ordered 4x4 pattern (cheap on the Mali)
vec3 dither(vec3 c) {
    ivec2 i = ivec2(gl_FragCoord.xy) & 3;
    int b = ((i.x ^ i.y) & 1) * 8 + (i.y & 1) * 4 + ((i.x ^ i.y) & 2) + ((i.y >> 1) & 1);
    return c + (float(b) / 16.0 - 0.47) / 255.0;
}

// ---- The studio: one designed light set every god sits in --------------------------------------
// A dark stage. A large key softbox high left; a tall rim strip right and slightly behind; a small
// window softbox beside the lens (it shows as the crisp window in glass and polished metal); a
// low dim bounce card. [rough] widens every edge (a prefiltered look for rough metal). [key] and
// [rim] scale the lights (the summon brings them up).
float softbox(vec3 d, vec3 c, vec2 half_, float e) {
    float f = dot(d, c);
    if (f <= 0.0) return 0.0;
    vec3 r = normalize(cross(vec3(0.0, 1.0, 0.0), c)), u = cross(c, r);
    vec2 q = abs(vec2(dot(d, r), dot(d, u)) / f);
    return (1.0 - sstep(half_.x - e, half_.x + e, q.x)) * (1.0 - sstep(half_.y - e, half_.y + e, q.y));
}

vec3 studio(vec3 d, float rough, float key, float rim) {
    float e = 0.012 + rough * 0.45;
    float k = 1.0 / (1.0 + rough * 2.5);
    // key: a big softbox up-left, slightly warm
    float s1 = softbox(d, normalize(vec3(-0.55, -0.62, 0.56)), vec2(0.55, 0.32), e);
    // its frame: two thin mullions show in polished surfaces only
    if (rough < 0.12 && s1 > 0.0) {
        vec3 c = normalize(vec3(-0.55, -0.62, 0.56));
        vec3 r = normalize(cross(vec3(0.0, 1.0, 0.0), c)), u = cross(c, r);
        vec2 q = vec2(dot(d, r), dot(d, u)) / dot(d, c);
        s1 *= sstep(0.012, 0.03, abs(q.x)) * sstep(0.012, 0.03, abs(q.y + 0.05));
    }
    // rim: a tall strip right, a little behind the subject: it draws the right-hand edges
    float s2 = softbox(d, normalize(vec3(0.985, -0.1, 0.05)), vec2(0.09, 1.2), e * 0.8);
    // window: small, near the camera, high left: the crisp highlight on glass
    float s3 = softbox(d, normalize(vec3(-0.36, -0.5, 0.79)), vec2(0.2, 0.05), e * 0.6);
    // a low bounce card, dim and wide
    float s4 = softbox(d, normalize(vec3(0.0, 0.85, 0.52)), vec2(1.3, 0.16), e);
    vec3 warm = vec3(1.0, 0.96, 0.9), cool = vec3(0.88, 0.94, 1.0);
    return k * (key * (4.2 * s1 * warm + 2.2 * s3 * warm + 0.35 * s4 * cool) + rim * 3.4 * s2 * cool) + vec3(0.004);
}

// The baked studio: [layer] 0..3 = roughness 0.03, 0.12, 0.3, 0.6. Stereographic over the directions
// in front (z > -0.6), sqrt-encoded radiance / 6; the rim strip apart in alpha so the summon can
// bring it up first. One texture read instead of four softboxes per pixel (the Mali-G31's budget).
vec3 env(vec3 d, float layer) {
    vec2 s = d.xy / max(1.0 + d.z, 0.4);
    vec2 uv = clamp(s * 0.25 + 0.5, 0.004, 0.996);
    vec4 t = texture(uEnv, vec2((layer + uv.x) * 0.25, uv.y));
    t *= t;
    return 6.0 * (t.rgb * uLight + t.a * vec3(0.88, 0.94, 1.0) * uRim) + vec3(0.004);
}

// the window softbox alone, analytic: crisp in polished glass however small it is there
vec3 window(vec3 d) {
    // a wide strip softbox, brighter at its top edge (as a real one is, its diffusion stretched)
    // its frame, precomputed: centre vec3(-0.359336, -0.499078, 0.788543) (normalize(-0.36, -0.5, 0.79))
    const vec3 c = vec3(-0.359336, -0.499078, 0.788543);
    const vec3 r = vec3(0.909972, -0.000000, 0.414671);
    const vec3 u = vec3(-0.206953, 0.866557, 0.454146);
    float f = dot(d, c);
    if (f <= 0.0) return vec3(0.0);
    vec2 q = vec2(dot(d, r), dot(d, u)) / f;
    float w = (1.0 - sstep(0.192, 0.208, abs(q.x))) * (1.0 - sstep(0.042, 0.058, abs(q.y)));
    if (w <= 0.0) return vec3(0.0);
    w *= 0.6 + 0.4 * sstep(0.05, -0.05, q.y) * (1.0 - 0.3 * abs(q.x) / 0.2);
    return uLight * 2.2 * vec3(1.0, 0.96, 0.9) * w;
}

// highlights roll off into a shoulder instead of clipping flat white
vec3 shoulder(vec3 c) { return mix(c, 0.72 + 0.24 * (1.0 - exp(-(c - 0.72) / 0.24)), step(0.72, c)); }

// Schlick
float fresnel(float f0, float cosT) { return f0 + (1.0 - f0) * pow(1.0 - clamp(cosT, 0.0, 1.0), 5.0); }

// a normal tilted with the whole object: its axis turned toward the gaze [g] (tangent of the angle)
vec3 turn(vec3 n, vec2 g) { return normalize(vec3(n.xy + g * n.z, n.z - dot(n.xy, g))); }
