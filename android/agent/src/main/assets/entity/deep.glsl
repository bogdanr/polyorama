// The Deep One (Abyss): its bell. Two shells (the outer exumbrella and the inner subumbrella), each
// an ellipsoid cap cut at the rim plane, seen through an orthographic camera (a projector's wall)
// tilted by its roll and pitch. The jelly glows by the length of jelly the eye looks through, so
// its edges, where the eye grazes the wall, are bright and its hollow middle is dark, as a real
// jellyfish photographs. On it: eight comb rows with travelling rainbow light (seen on the near
// side and, fainter, through it on the far side), four radial canals and a ring canal, the
// four-lobed heart on the inner shell, and the studio's highlight crisp on its wet surface.
// Tentacles, arms, rim lights and marine snow are geometry (AvatarRenderer's ribbon and point passes).
uniform highp float uBX;    // rim centre, design px from the stage centre
uniform highp float uBY;
uniform highp float uA;     // horizontal semi-axis
uniform highp float uBh;    // height of the bell over the rim
uniform float uRollC;
uniform float uRollS;
uniform float uPitchC;
uniform float uPitchS;
uniform float uGlow;        // the jelly's own light
uniform float uCombs;       // comb rows' light
uniform highp float uCombT; // where their waves are
uniform float uHeart;
uniform float uCanal;
uniform float uTool;        // 0..1 a tool's ring, -1 none

// Design.accent(0) cyan, (4) violet, (2) magenta
const vec3 CYAN = vec3(0.247, 0.847, 0.910);
const vec3 VIOLET = vec3(0.659, 0.545, 1.0);
const vec3 MAGENTA = vec3(1.0, 0.361, 0.659);

highp vec3 toLocal(highp vec3 v) {
    highp vec3 a = vec3(uRollC * v.x + uRollS * v.y, -uRollS * v.x + uRollC * v.y, v.z);
    return vec3(a.x, uPitchC * a.y + uPitchS * a.z, -uPitchS * a.y + uPitchC * a.z);
}
vec3 toView(vec3 l) {
    vec3 a = vec3(l.x, uPitchC * l.y - uPitchS * l.z, uPitchS * l.y + uPitchC * l.z);
    return vec3(uRollC * a.x - uRollS * a.y, uRollS * a.x + uRollC * a.y, a.z);
}

// where the ray o + t d is inside the ellipsoid of semi-axes s, above the rim plane (y <= 0);
// empty when x >= y
highp vec2 shell(highp vec3 o, highp vec3 d, highp vec3 s) {
    highp vec3 O = o / s, D = d / s;
    highp float A = dot(D, D), B = dot(O, D), C = dot(O, O) - 1.0;
    highp float disc = B * B - A * C;
    if (disc <= 0.0) return vec2(1.0, 0.0);
    highp float sq = sqrt(disc);
    highp vec2 t = vec2(-B - sq, -B + sq) / A;
    if (abs(d.y) > 1e-5) {
        highp float tc = -o.y / d.y;
        if (d.y > 0.0) t.y = min(t.y, tc); else t.x = max(t.x, tc);
    } else if (o.y > 0.0) return vec2(1.0, 0.0);
    return t;
}

// the comb rows at a point of the outer shell
vec3 combs(highp vec3 P) {
    highp float rho = length(P.xz);
    highp float phi = atan(P.z, P.x);
    float v = 1.0 + P.y / uBh;   // 0 at the top, 1 at the rim
    highp float k = floor(phi / (TAU / 8.0) + 0.5);
    float m = line((phi - k * TAU / 8.0) * rho, 1.6) * sstep(0.12, 0.22, v) * (1.0 - sstep(0.84, 0.94, v));
    // a row is a line of comb plates, not a wire: short plates with gaps
    m *= cover(abs(fract(v * 15.0) - 0.5) * uBh / 15.0 - 2.4);
    if (m <= 0.0) return vec3(0.0);
    // ctenophore light: waves running down each row, the hue shifting along it (thin-film colour)
    float wave = 0.5 + 0.5 * cos(TAU * (v * 2.2 - uCombT * 1.2 + k * 0.17));
    vec3 hue = 0.5 + 0.5 * cos(TAU * (v * 1.3 - uCombT * 0.5 + k * 0.125 + vec3(0.0, 0.33, 0.67)));
    hue = hue * hue;   // saturated: thin-film colour, not white
    return hue * m * (0.12 + 0.88 * wave * wave * wave) * uCombs * 1.3;
}

// canals and the heart on the inner shell
vec3 inner(highp vec3 S, highp vec3 si) {
    highp float rho = length(S.xz);
    highp float phi = atan(S.z, S.x);
    float v = 1.0 + S.y / si.y;
    highp float k = floor(phi / (PI / 2.0) + 0.5);
    float canal = line((phi - k * PI / 2.0) * rho, 1.6) * sstep(0.08, 0.2, v) * (1.0 - sstep(0.8, 0.95, v));
    // four horseshoe lobes between the canals, open toward the rim
    highp float k2 = floor((phi - PI / 4.0) / (PI / 2.0) + 0.5);
    highp vec2 hq = vec2((phi - PI / 4.0 - k2 * PI / 2.0) * rho, (v - 0.4) * si.y * 1.25);
    float lobe = line(length(hq) - 19.0, 3.2) * (1.0 - sstep(-2.0, 8.0, hq.y));
    return CYAN * canal * 0.45 * uCanal + MAGENTA * lobe * uHeart;
}

void main() {
    highp vec2 p = here();
    vec3 col = vec3(0.0);
    float a = 0.0;
    highp vec2 q = p - vec2(uBX, uBY);
    // a tool: a ring of light running out from the bell's heart
    if (uTool >= 0.0) {
        float ring = line(length(q - vec2(0.0, -uBh * 0.45)) - (50.0 + 420.0 * uTool), 1.8) * pow(1.0 - uTool, 1.5);
        col += CYAN * ring; a = max(a, ring);
    }
    highp vec3 ro = toLocal(vec3(q, 600.0));
    highp vec3 d = toLocal(vec3(0.0, 0.0, -1.0));
    highp vec3 so = vec3(uA, uBh, uA);
    highp vec2 to = shell(ro, d, so);
    if (to.x >= to.y) { o = lit(dither(col), a); return; }
    // the jelly: thick near the top, thin at the margin
    highp vec3 si = vec3(uA - 26.0, uBh - 34.0, uA - 26.0);
    highp vec2 ti = shell(ro, d, si);
    highp float len = to.y - to.x - max(0.0, min(to.y, ti.y) - max(to.x, ti.x));
    highp vec3 P0 = ro + d * to.x;
    float v0 = clamp(1.0 + P0.y / uBh, 0.0, 1.0);
    float op = 1.0 - exp(-len / 70.0);
    // its own light: violet in the body, cyan toward the margin
    vec3 body = mix(VIOLET * 0.75, CYAN, sstep(0.5, 1.0, v0)) * op * uGlow * 0.6;
    col += body;
    // what is seen through it: the inner shell's canals and heart, the far side's comb rows
    float through = 1.0 - 0.45 * op;
    if (ti.x < ti.y) col += inner(ro + d * ti.x, si) * through;
    col += combs(ro + d * to.y) * 0.4 * through;
    // its near side: comb rows, and the studio on its wet skin
    // on its skin (not where the ray came in through the opening, cut by the rim plane)
    float frontOnCap = step(0.996, length(P0 / so));
    // looking up into the bell: a darker hollow with fine radial muscle lines
    if (frontOnCap < 0.5) {
        highp vec3 Q = ro + d * ti.x;
        highp float rq = length(Q.xz);
        float stria = 0.5 + 0.5 * cos(atan(Q.z, Q.x) * 48.0);
        col *= 0.55;
        col += VIOLET * 0.06 * stria * sstep(si.x * 0.25, si.x * 0.9, rq) * uGlow;
    }
    col += combs(P0) * frontOnCap;
    vec3 nL = normalize(P0 / (so * so));
    vec3 nV = toView(nL);
    vec3 rd = reflect(vec3(0.0, 0.0, -1.0), nV);
    float F = fresnel(0.02, abs(nV.z));
    col += (env(rd, 0.0) * 0.9 + window(rd) * 1.8) * F * frontOnCap * uGlow;
    a = max(a, clamp(op * 0.9 + max(col.r, max(col.g, col.b)) * 0.5, 0.0, 1.0));
    o = lit(dither(col), a);
}
