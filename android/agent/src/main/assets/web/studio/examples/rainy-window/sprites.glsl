// Rain on a window, the glass: drops. A drop on glass is a lens: it shows what is behind it, upside
// down and gathered small. So each drop is a sprite whose look() reads the background with behind():
// drawn at full size, sharp, and paid for only where a drop is.
//
// Three kinds, by index: drops that run (they sit, let go, slide a little way and sit again), the
// beads each leaves on its way (TRAIL a drop, drying), and small drops that stay where they fell.
// As many of each for every wall of the room.
const float RUN = 46.0;      // running drops a wall (at "rain")
const float TRAIL = 4.0;     // beads behind each
const float STAY = 210.0;    // drops that stay, a wall

// How far a running drop has fallen by time tau (in its own periods): it sits, then slides one step.
float fallen(float tau) { return floor(tau) + smoothstep(0.72, 1.0, fract(tau)); }

// Where a running drop is when it has fallen `f` steps: down the glass, back in at the top in a new place.
vec2 place(float id, float f, float stepH) {
    float y = f * stepH + rnd(id + 300.0) * 1.3;
    float lap = floor(y / 1.3);
    float x = mix(worldLeft(), worldRight(), hash1(vec2(id * 0.731 + 2.0, lap * 1.37 + u_seed * 0.01)));
    return vec2(x + 0.006 * sin(y * 37.0 + id), 0.65 - mod(y, 1.3));
}

Sprite sprite(int i, float t) {
    Sprite s = sprite0();
    float walls = u_place.z;
    float run = floor(RUN * s_rain * walls), per = 1.0 + TRAIL;
    float fi = float(i);
    if (fi < run * per) {
        float id = floor(fi / per), k = fi - id * per;           // k = 0: the drop, 1..TRAIL: its beads
        float big = rnd(id + 100.0);
        float period = mix(11.0, 4.5, big) * (0.8 + 0.4 * rnd(id + 200.0));   // heavy drops let go sooner
        float stepH = 0.10 + 0.22 * big;
        float tau = t / period + rnd(id) * 7.0;
        float size = 0.011 + 0.023 * big * big;
        if (k == 0.0) {
            s.pos = place(id, fallen(tau), stepH);
            s.size = size;
            s.color = vec4(1.0);
        } else {
            // A bead is left where the drop was `at` of the way down its last slide, and dries until the next.
            float at = k / per;
            float passed = 0.72 + 0.28 * at;                     // when in its period the drop goes by
            float f = fract(tau), age = f >= passed ? f - passed : f + 1.0 - passed;
            float slide = f >= passed ? floor(tau) : floor(tau) - 1.0;
            s.pos = place(id, slide + at, stepH);
            s.size = size * (0.52 - 0.07 * k) * (1.0 - smoothstep(0.15, 0.95, age));
            s.color = vec4(1.0);
        }
        return s;
    }
    fi -= run * per;
    if (fi >= floor(STAY * (0.6 + 0.4 * s_rain) * walls)) return s;
    // A drop that stays: it lands, sits for a minute or so, dries, and another lands elsewhere.
    float life = 40.0 + 80.0 * rnd(fi + 500.0);
    float tau = t / life + rnd(fi + 600.0);
    float turn = floor(tau), f = fract(tau);
    s.pos = vec2(mix(worldLeft(), worldRight(), hash1(vec2(fi * 0.417 + 9.0, turn * 0.73 + u_seed * 0.01))), hash1(vec2(fi * 0.917 + 4.0, turn * 1.31)) - 0.5);
    float sz = rnd(fi + 700.0);
    s.size = (0.004 + 0.011 * sz * sz) * smoothstep(0.0, 0.03, f) * (1.0 - smoothstep(0.7, 1.0, f));
    s.color = vec4(1.0);
    return s;
}

vec4 look(vec2 q, Sprite s) {
    // A drop hangs: a little longer above its middle than below.
    float r = length(vec2(q.x, q.y > 0.0 ? q.y : q.y * 1.18));
    if (r >= 1.0) return vec4(0.0);
    // The lens: the view through it is upside down and wide, wider still towards the edge.
    vec3 c = behind(-q * (0.12 + 0.26 * r * r)) * 1.9;
    c *= 1.0 - 0.75 * smoothstep(0.55, 1.0, r) * smoothstep(-1.0, 0.6, q.y);                    // darker towards its upper edge
    c += vec3(0.020, 0.024, 0.032) * smoothstep(0.30, 0.90, r) * (1.0 - smoothstep(-0.8, 0.2, q.y));   // light caught at the lower edge
    c += vec3(0.9, 0.95, 1.0) * 0.8 * (1.0 - smoothstep(0.0, 0.22, length(q - vec2(-0.36, 0.40))));   // the glint
    return vec4(c, 1.0 - smoothstep(0.86, 1.0, r));
}
