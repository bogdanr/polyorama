// The Watcher's engraved glyphs and graduations, baked once into a polar atlas (2048 x 64): x = the
// angle from -PI, y = the radius from 226 over 56 design px. R: a glyph stroke (antialiased at the
// design scale), G: that glyph's own brightness (0 = it never lights), B: a graduation.
const float NG = 44.0;
const float GLYPH_HW = 1.6;   // strokes 3.2 design px wide

float seg(vec2 p, vec2 a, vec2 b) {
    vec2 pa = p - a, ba = b - a;
    return length(pa - ba * clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0));
}

// The script (curated by tools: look/glyphs.py, every glyph inspected): a spine on the baseline and
// at most a top (hook left / right, or a loop), a bar on ONE side (never crossing the spine: no
// crosses), and a dot or a foot tick. Bits: 0-1 top, 2-3 bar height, 4 side, 5-6 mark, 7 split spine.
const int CODES[32] = int[32](92, 178, 148, 42, 27, 190, 73, 71, 103, 45, 230, 106, 198, 113, 81, 156, 15, 116, 177, 158, 211, 141, 85, 123, 104, 94, 7, 130, 74, 41, 68, 134);

// distance (design px) to glyph [code]'s strokes; uv: x across the ring, y outward, cell 22 x 26
float glyph(vec2 uv, int code) {
    int top = code & 3, bar = (code >> 2) & 3, mark = (code >> 5) & 3;
    float side = ((code >> 4) & 1) == 1 ? 1.0 : -1.0;
    bool split = ((code >> 7) & 1) == 1;
    float ytop = top == 3 ? 3.5 : 8.0;
    float d = split ? min(seg(uv, vec2(0.0, -9.0), vec2(0.0, -3.8)), seg(uv, vec2(0.0, 3.0), vec2(0.0, ytop)))
                    : seg(uv, vec2(0.0, -9.0), vec2(0.0, ytop));
    if (top == 1 || top == 2) {
        float s = top == 1 ? -1.0 : 1.0;
        vec2 c = vec2(s * 5.0, 8.0);
        vec2 q = uv - c;
        d = min(d, q.y >= 0.0 ? abs(length(q) - 5.0) : length(uv - (c + vec2(s * 5.0, 0.0))));
    } else if (top == 3) {
        d = min(d, abs(length(uv - vec2(0.0, 7.5)) - 4.0));
    }
    if (bar > 0) {
        float h = bar == 1 ? 4.5 : bar == 2 ? 0.0 : -5.5;
        d = min(d, seg(uv, vec2(0.0, h), vec2(side * 8.0, h)));
    }
    if (mark == 1) d = min(d, length(uv - vec2(0.0, 13.5)) - 0.4);
    else if (mark == 2) d = min(d, length(uv - vec2(side * 5.0, -11.5)) - 0.4);
    else if (mark == 3) d = min(d, seg(uv, vec2(0.0, -9.0), vec2(side * 6.5, -12.5)));
    return d;
}

void main() {
    float a = gl_FragCoord.x / 2048.0 * TAU - PI;
    float r = 226.0 + gl_FragCoord.y / 64.0 * 56.0;
    // the glyphs: their own cells round the ring
    float f = (a + PI) / TAU * NG;
    float cell = mod(floor(f), NG);
    vec2 uv = vec2((fract(f) - 0.5) * TAU * r / NG, r - 267.0);
    float lit_ = step(0.3, hash(vec2(cell, 7.0)));
    int code = CODES[int(mod(cell * 13.0 + 5.0, 32.0))];
    float stroke = r > 252.0 ? clamp(0.5 - (glyph(uv, code) - GLYPH_HW), 0.0, 1.0) * lit_ : 0.0;
    float bright = lit_ * (0.8 + 0.2 * hash(vec2(cell, 3.0)));
    // graduations: 120 round, every fifth long
    float step3 = TAU / 120.0;
    float idx = floor(a / step3 + 0.5);
    float da = (a - idx * step3) * r;
    bool long_ = mod(idx + 120.0, 5.0) < 0.5;
    float tick = r < 249.0 ? clamp(0.5 - (abs(da) - 1.6), 0.0, 1.0)
        * min(clamp(0.5 - ((long_ ? 229.5 : 238.0) - r), 0.0, 1.0), clamp(0.5 - (r - 246.0), 0.0, 1.0)) : 0.0;
    // the blasted finish: fine grain, two scales
    vec2 gq = vec2(a * r, r);
    float grain = 0.6 * hash(floor(gq * 0.9)) + 0.4 * hash(floor(gq * 0.35) + 7.0);
    o = vec4(stroke, bright, tick, grain);
}
