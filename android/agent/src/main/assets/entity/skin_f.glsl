// A rigged god's body (prepended: common.glsl; AvatarLook.defines switch its parts at compile time).
// Two materials:
// - painted (UNLIT, the Eternal): its texture is its light, as the artist painted it;
// - lit (the Visitor): skin in the shared studio: its albedo under the key, bounce and rim, a normal
//   map, a soft sheen; where the albedo is near black (the eyes) a wet gloss that holds the softbox.
// REVEAL: uReveal paints it in from the top (1 = whole) behind a crisp seam of light; uGlow lights the parts
// uGlowLo..uGlowHi (eyes), with a slow chase down them while it thinks (uThink).
uniform highp float uPersp;
uniform sampler2D uBase;
uniform sampler2D uNormal;
uniform float uHasNormal;
uniform float uReveal;
uniform float uGlow;
uniform float uGlowLo;
uniform float uGlowHi;
uniform float uThink;
uniform highp float uLoY;
uniform highp float uHiY;
uniform float uGloss;
uniform float uEyeGlow;   // lit: a cold light deep in the black eyes (it speaks)
uniform float uWave;      // REVEAL: a band of light running down the body, 0 top .. 1 gone; < 0 none
in highp vec3 vP;
in vec3 vN;
in vec3 vT;
in vec3 vB;
in vec2 vUv;
in highp float vY;
flat in float vPart;

void main() {
#ifdef REVEAL
    // the reveal: from the top down; a 2 px seam of light rides its edge
    highp float h = (uHiY - vY) / max(uHiY - uLoY, 1e-4);
    highp float edge = uReveal * 1.08 - 0.04 - h;
    highp float fw = max(fwidth(h), 1e-5);
    float shown = clamp(edge / fw + 0.5, 0.0, 1.0);
    if (shown <= 0.0) discard;
    float seam = uReveal < 0.999 ? clamp(1.0 - abs(edge) / (fw * 2.5), 0.0, 1.0) : 0.0;
    // its voice as light: a crisp seam (as at its summon) running down its body on each phrase
    float band = 0.0;
    if (uWave >= 0.0) band = clamp(1.0 - abs(h - uWave * 1.08) / (fw * 2.5), 0.0, 1.0) * (1.0 - uWave * uWave);
#else
    const float band = 0.0;
    const float shown = 1.0;
    const float seam = 0.0;
#endif
    vec3 base = texture(uBase, vUv).rgb;
    vec3 n = normalize(vN);
    highp vec3 v = normalize(vec3(0.0, 0.0, uPersp) - vP);
    if (!gl_FrontFacing) n = -n;
    vec3 c;
#ifdef UNLIT
    {
        c = base * uLight;
        // a faint cold rim where it turns away: it reads as a body in space, not a decal
        c += vec3(0.05, 0.09, 0.16) * pow(1.0 - abs(dot(n, v)), 3.0) * uRim;
    }
#else
    {
        if (uHasNormal > 0.5) {
            vec3 tn = texture(uNormal, vUv).xyz * 2.0 - 1.0;
            vec3 t = vT - n * dot(n, vT);
            float tl = length(t);
            if (tl > 1e-4) {
                t /= tl;
                vec3 b = normalize(vB - n * dot(n, vB) - t * dot(t, vB));
                n = normalize(t * tn.x + b * tn.y + n * tn.z);
            }
        }
        vec3 alb = base * base;                      // sRGB -> roughly linear
        float lum = dot(base, vec3(0.3, 0.55, 0.15));
        float eye = (1.0 - sstep(0.06, 0.16, lum)) * uGloss;
        float nv = max(dot(n, v), 0.0);
        // diffuse from the studio's own lights (the baked map holds only what reflects): the key up
        // left, the rim strip right and behind, the low bounce; wrapped a little, as skin is
        vec3 lk = vec3(-0.55, -0.62, 0.56) / 0.991, lr = vec3(0.985, -0.1, 0.05) / 0.991, lb = vec3(0.0, 0.85, 0.52) / 0.996;
        float wk = max((dot(n, lk) + 0.08) / 1.08, 0.0), wr = max(dot(n, lr), 0.0), wb = max(dot(n, lb), 0.0);
        // a film key: strong, falling off fast into a dark shadow side; the rim only on the edges
        // that turn away from us (where a strip behind the subject can reach)
        float edge = pow(1.0 - nv, 2.0);
        vec3 irr = uLight * (1.45 * wk * wk * vec3(1.0, 0.96, 0.9) + 0.06 * wb * vec3(0.88, 0.94, 1.0))
            + uRim * 1.6 * wr * edge * vec3(0.88, 0.94, 1.0) + 0.006;
        // the terminator of the key goes a touch warm (light through skin)
        vec3 sss = alb * vec3(0.16, 0.05, 0.03) * sstep(-0.25, 0.1, dot(n, lk)) * (1.0 - sstep(0.1, 0.5, dot(n, lk))) * uLight;
        vec3 diff = alb * irr + sss;
        vec3 r = reflect(-v, n);
        vec3 spec = fresnel(0.03, nv) * env(r, 2.0) * 0.5;
        c = diff + spec;
        if (eye > 0.0) {
            // the eyes: polished black, the softbox and the window crisp in them
            vec3 gloss = fresnel(0.05, nv) * (env(r, 0.0) + window(r)) * 1.4;
            c = mix(c, alb * 0.15 * irr + gloss, eye);
            // its voice: a cold light deep in the eyes, brightest in their middle (the iris of the albedo)
            float deep = 1.0 - sstep(0.015, 0.07, lum);
            c += eye * deep * deep * uEyeGlow * vec3(0.3, 0.55, 0.95) * 0.55;
        }
        c = shoulder(sqrt(c));                       // to display, highlights rolled off
    }
#endif
    // the glowing parts: their own light on top
    if (vPart >= uGlowLo - 0.5 && vPart <= uGlowHi + 0.5) {
        float chase = exp(-pow(fract(uT * 0.45) * (uGlowHi - uGlowLo + 3.0) - (vPart - uGlowLo + 1.0), 2.0) * 0.8);
        float g = clamp(uGlow + uThink * 0.8 * chase, 0.0, 1.6);
        c = c * (0.55 + 0.6 * g) + base * base * g * 0.9;
    }
    c = mix(c, vec3(0.95, 0.92, 0.82), seam * 0.85);
    c = mix(c, vec3(0.95, 0.92, 0.82), band * 0.8);
    // a lit body unlit is not a black cut-out over the wall: it goes as its light goes
#ifdef UNLIT
    float a = shown;
#else
    float a = clamp((uLight + uRim) * 2.5, 0.0, 1.0);
#endif
    o = lit(dither(c * a), a);
}
