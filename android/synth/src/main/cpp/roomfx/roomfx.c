/*
 * Polyorama room receiver (room sound v2, RS5): what an AV receiver does to the sound of films and of every
 * other app, inside Android's own mixer.
 *
 * A projector that drives the room's speakers through a USB sound card mixes all its apps into the card's
 * channels. Without this, a film's left and right go to the card's first two outputs, whatever is wired to
 * them, full range and at full level. This is an Android audio effect, loaded by the audio service and put
 * on every music session (audio_effects.xml, <postprocess>): it takes the session's channels in Android's
 * order (front left, front right, centre, LFE, surround left and right, 7.1's two more), and plays them on
 * the outputs the speakers are wired to, with the room's fold-down, crossover to the subwoofer, the sub's
 * cuts, levels, distances and a limiter. The same arithmetic as core/audio/RoomMix.kt, which stays the
 * reference: the agent works everything out (core/audio/ReceiverPlan.kt) and hands over numbers; nothing
 * is designed here.
 *
 * It runs in the mixer's own cycle: no buffer of its own, so no delay but the distances the owner set.
 *
 * One plan for the whole process, set through any instance (the agent keeps one on a session of its own);
 * the agent's room engine, which already writes finished channels, marks its session "bypass".
 * No plan, a bypass, an output that is not the USB card (or a card with only two outputs), another rate,
 * too few channels: sound passes untouched.
 *
 * Plain C, libc and libm only. Host test: src/test/native/run.sh roomfx.
 */
#include <errno.h>
#include <math.h>
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "roomfx.h"
#include "roomfx_abi.h"

#define BUS 6      /* FL FR C LFE RL RR, the order of core/audio Ch */
#define LFE 3
#define MAX_CH 8
#define MAX_EQ 10
#define CHUNK 256
#define LINE_N 4096 /* a distance delay: 50 ms at 48 kHz and room to spare */
#define LATE_N 2048 /* the rears' share of stereo, a little later */
#define MULTI_LEVEL 1e-4f
#define ROOMFX_RT_PRIORITY 3 /* as the mixer's and the writer's (core/audio/AudioCare) */

/*
 * The cost, on a projector's Cortex-A53 (it does this 200 times a second; measured there, a plain version
 * took 140 us a round): filters are most of it, and each is a chain where a sample waits for the one before.
 *  - The bass of all channels is summed first and filtered once (filtering is linear: the same sound as a
 *    low-pass per channel).
 *  - Filters run four to a vector, in single precision. A biquad in single precision is not good enough
 *    this low (its poles sit a hair from the unit circle: 45-85 dB under the signal, measured), so every
 *    filter runs as a state-variable filter (Simper's trapezoidal form: the same bilinear filter as the
 *    plan's biquad, made from its five numbers; 95 dB or more under the signal against the double biquad,
 *    measured, which is under one step of the card's 16 bits).
 *  - The four corner speakers' high-passes sit side by side in a vector. The sub's chain (low-pass twice,
 *    its cuts, its lowest note) sits in a vector too, each filter one sample behind the one before it: the
 *    sub plays up to 3 samples (0.06 ms, 2 cm of distance) later for every four filters. Not made up for.
 *  - Peaks are found on the samples' bits (whole numbers compare like the sizes of floats, and such a
 *    loop is one the compiler can vectorise); what is silent is known from what came in, not looked for.
 */
typedef float v4f __attribute__((vector_size(16)));
typedef uint32_t __attribute__((may_alias)) bits_t;
static const int QUAD[4] = {0, 1, 4, 5}; /* front left, front right, rear left, rear right */
#define CENTRE 2
#define SUB_GROUPS 3 /* of four filters: 2 for the low-pass, MAX_EQ more */
#define MAG 0x7fffffffu
#define BAD_BITS 0x42800000u /* 64.0f: louder than that, infinity or not a number never goes into a filter */

#define PLAN_SUB 1u
#define PLAN_UPMIX 2u
#define PLAN_HEAD 480

typedef struct {
    int valid;
    uint32_t rate, flags, mains, n_eq, late;
    int32_t out[BUS];
    uint32_t delay[BUS];
    float gain[BUS];
    float ceiling, release;
    float a[BUS][MAX_CH], un[BUS][2], ul[BUS][2];
    float hp[6];                         /* a main channel's high-pass, two in a row: a1 a2 a3 m0 m1 m2 */
    float sub[SUB_GROUPS][6][4];         /* the sub's chain, four filters to a group: a1 a2 a3 m0 m1 m2, each a lane */
    int sub_groups, sub_last;            /* groups used, and the lane of the last one its sound leaves by */
    int need;
} plan_t;

typedef struct {
    const struct effect_interface_s *itfe; /* first: an effect_handle_t points here */
    effect_config_t cfg;
    int configured, enabled, bypass, ch;
    uint32_t device;
    unsigned gen;
    plan_t plan;
    int was_use;
    int rt;                      /* this thread was asked to be real-time */
    float zq[2][2][4];           /* the four corners' high-pass: section, integrator, lane */
    float zc[2][2];              /* the centre's */
    float zs[SUB_GROUPS][3][4];  /* the sub's chain: group; the two integrators and what each lane last gave */
    float line[BUS][LINE_N];
    unsigned line_at;
    float late[2][LATE_N];
    unsigned late_at;
    double env;
    float up;
    int multi;
    uint32_t quiet[BUS];
    uint32_t late_quiet;         /* frames since the front pair last had sound (its late copy runs out) */
    float in_pk[MAX_CH], out_pk[MAX_CH], lim;
} inst_t;

#ifndef ROOMFX_CORE /* pse_room.c includes this file for its arithmetic alone (plan_parse, state_reset, run) */
/* One plan and one set of counters for the process: instances come and go with the sessions. */
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static plan_t g_plan;
static atomic_uint g_gen;
/* What a second of work was: several may read the counters, so nothing is cleared by a read. */
typedef struct {
    uint32_t max_us, sum_us, n;
    float lim, in_pk[MAX_CH], out_pk[MAX_CH];
} second_t;
static struct {
    uint32_t instances, blocks, pass, ch, rate, device, flags, frames, device_cmds;
    float up;
    long sec;            /* the second [cur] counts */
    second_t cur, prev;  /* [prev]: the whole second before, or nothing */
} g_st;

static const effect_uuid_t TYPE_UUID = {0xb49e9161, 0x3f27, 0x48f4, 0xacc5, {0x54, 0x2a, 0x2a, 0x97, 0xea, 0xba}};
static const effect_uuid_t IMPL_UUID = {0x652d4d2f, 0xc23c, 0x43de, 0xa584, {0xdc, 0x79, 0xdb, 0x9d, 0x2e, 0x7b}};

static const effect_descriptor_t DESCRIPTOR = {
    .type = {0xb49e9161, 0x3f27, 0x48f4, 0xacc5, {0x54, 0x2a, 0x2a, 0x97, 0xea, 0xba}},
    .uuid = {0x652d4d2f, 0xc23c, 0x43de, 0xa584, {0xdc, 0x79, 0xdb, 0x9d, 0x2e, 0x7b}},
    .apiVersion = EFFECT_CONTROL_API_VERSION,
    .flags = EFFECT_FLAG_TYPE_INSERT | EFFECT_FLAG_INSERT_LAST | EFFECT_FLAG_DEVICE_IND,
    /* What Android's effect budget counts (0.1 MIPS, KB): small, so that many sessions fit in it. */
    .cpuLoad = 20,
    .memoryUsage = 8,
    .name = "Polyorama room receiver",
    .implementor = "Polyorama",
};

#endif

/* ---- the plan, as bytes (little-endian; ReceiverPlan.kt writes them) ---------------------------------- */

static uint32_t rd32(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static float rdf(const uint8_t *p) { float v; memcpy(&v, p, 4); return v; }
static double rdd(const uint8_t *p) { double v; memcpy(&v, p, 8); return v; }

/*
 * A biquad (b0 b1 b2 a1 a2: a low-pass, a high-pass or a bell, as RoomMix.kt's Biquad makes them) as a
 * state-variable filter: its denominator gives g = tan(w/2) and k = 1/Q, its numerator the mix of the
 * three taps (m0 the input, m1 the band-pass, m2 the low-pass). The same filter, kinder to single precision.
 */
static int svf_make(const double *c, float *o)
{
    const double a1 = c[3], a2 = c[4], lo = 1 + a1 + a2, hi = 1 - a1 + a2;
    double g2, g, kg, k, d, b0, b1, b2, h, l, bnd;
    int i;
    for (i = 0; i < 5; i++) if (!isfinite(c[i])) return -EINVAL;
    if (!(lo > 0 && hi > 0 && a2 < 1)) return -EINVAL; /* not a stable filter below half the rate */
    g2 = lo / hi;
    g = sqrt(g2);
    kg = 2 * (1 - a2) / hi;
    k = kg / g;
    d = 1 / (1 + kg + g2);
    b0 = c[0] / d; b1 = c[1] / d; b2 = c[2] / d;
    h = (b0 - b1 + b2) / 4;
    l = (b0 + b1 + b2) / (4 * g2);
    bnd = (b0 - b2) / (2 * g);
    o[0] = (float)d;
    o[1] = (float)(g * d);
    o[2] = (float)(g2 * d);
    o[3] = (float)h;
    o[4] = (float)(bnd - h * k);
    o[5] = (float)(l - h);
    for (i = 0; i < 6; i++) if (!isfinite(o[i])) return -EINVAL;
    return 0;
}

static int plan_parse(const uint8_t *p, uint32_t n, plan_t *o)
{
    int b, c, k;
    memset(o, 0, sizeof *o);
    if (n < PLAN_HEAD || rd32(p) != ROOMFX_PLAN_MAGIC || rd32(p + 4) != n) return -EINVAL;
    o->rate = rd32(p + 8);
    o->flags = rd32(p + 12);
    o->mains = rd32(p + 16);
    o->n_eq = rd32(p + 20);
    o->late = rd32(p + 24);
    if (o->rate < 8000 || o->rate > 192000 || o->n_eq > MAX_EQ || o->late >= LATE_N) return -EINVAL;
    if (n != PLAN_HEAD + 40 * o->n_eq) return -EINVAL;
    for (b = 0; b < BUS; b++) {
        o->out[b] = (int32_t)rd32(p + 28 + 4 * b);
        o->delay[b] = rd32(p + 52 + 4 * b);
        o->gain[b] = rdf(p + 76 + 4 * b);
        if (o->out[b] < -1 || o->out[b] >= MAX_CH || o->delay[b] >= LINE_N - CHUNK || !isfinite(o->gain[b])) return -EINVAL;
        for (c = 0; c < b; c++) if (o->out[b] >= 0 && o->out[b] == o->out[c]) return -EINVAL;
        if (o->out[b] + 1 > o->need) o->need = o->out[b] + 1;
    }
    o->ceiling = rdf(p + 100);
    o->release = rdf(p + 104);
    if (!(o->ceiling > 0.f && o->ceiling <= 1.f) || !(o->release > 0.f && o->release <= 1.f)) return -EINVAL;
    for (b = 0; b < BUS; b++) {
        for (c = 0; c < MAX_CH; c++) if (!isfinite(o->a[b][c] = rdf(p + 108 + 4 * (b * MAX_CH + c)))) return -EINVAL;
        for (c = 0; c < 2; c++) {
            if (!isfinite(o->un[b][c] = rdf(p + 300 + 4 * (b * 2 + c)))) return -EINVAL;
            if (!isfinite(o->ul[b][c] = rdf(p + 348 + 4 * (b * 2 + c)))) return -EINVAL;
        }
    }
    {
        double c[5];
        int n_sub = 2 + (int)o->n_eq, g, lane;
        for (k = 0; k < 5; k++) c[k] = rdd(p + 400 + 8 * k);
        if (svf_make(c, o->hp) != 0) return -EINVAL;
        /* The sub's filters in a row, four to a group; a lane with none passes its sound on untouched. */
        for (g = 0; g < SUB_GROUPS; g++) for (lane = 0; lane < 4; lane++) {
            const int at = g * 4 + lane;
            float f[6] = {0, 0, 0, 1, 0, 0};
            if (at < n_sub) {
                const uint8_t *src = at < 2 ? p + 440 : p + PLAN_HEAD + 40 * (at - 2);
                for (k = 0; k < 5; k++) c[k] = rdd(src + 8 * k);
                if (svf_make(c, f) != 0) return -EINVAL;
            }
            for (k = 0; k < 6; k++) o->sub[g][k][lane] = f[k];
        }
        o->sub_groups = (n_sub + 3) / 4;
        o->sub_last = (n_sub - 1) % 4;
    }
    if (o->need == 0) return -EINVAL;
    o->valid = 1;
    return 0;
}

/* ---- the sound ------------------------------------------------------------------------------------------ */

/* One state-variable section: c = a1 a2 a3 m0 m1 m2, z = the two integrators. */
static inline float svf_f(const float *c, float *z, float v0)
{
    const float v3 = v0 - z[1];
    const float v1 = c[0] * z[0] + c[1] * v3;
    const float v2 = z[1] + c[1] * z[0] + c[2] * v3;
    z[0] = 2.f * v1 - z[0];
    z[1] = 2.f * v2 - z[1];
    return c[3] * v0 + c[4] * v1 + c[5] * v2;
}

/* The same, four channels at once (one filter for all four). */
static inline v4f svf_v(const float *c, v4f *z0, v4f *z1, v4f v0)
{
    const v4f v3 = v0 - *z1;
    const v4f v1 = c[0] * *z0 + c[1] * v3;
    const v4f v2 = *z1 + c[1] * *z0 + c[2] * v3;
    *z0 = 2.f * v1 - *z0;
    *z1 = 2.f * v2 - *z1;
    return c[3] * v0 + c[4] * v1 + c[5] * v2;
}

static int lane_of(int b)
{
    int k;
    for (k = 0; k < 4; k++) if (QUAD[k] == b) return k;
    return -1;
}

/* A channel went quiet: its filters start clean the next time. */
static void filters_clear(inst_t *s, int b)
{
    const int lane = lane_of(b);
    int i, j;
    if (lane >= 0) for (i = 0; i < 2; i++) for (j = 0; j < 2; j++) s->zq[i][j][lane] = 0.f;
    if (b == CENTRE) memset(s->zc, 0, sizeof s->zc);
    if (b == LFE) memset(s->zs, 0, sizeof s->zs);
}

static void state_reset(inst_t *s)
{
    int b;
    memset(s->zq, 0, sizeof s->zq);
    memset(s->zc, 0, sizeof s->zc);
    memset(s->zs, 0, sizeof s->zs);
    memset(s->line, 0, sizeof s->line);
    memset(s->late, 0, sizeof s->late);
    s->line_at = s->late_at = 0;
    s->env = 1.0;
    s->up = 1.f;
    s->multi = 0;
    s->late_quiet = LATE_N;
    for (b = 0; b < BUS; b++) s->quiet[b] = UINT32_MAX / 2;
}

/* The largest size among [n] samples, as bits (see MAG). */
static inline uint32_t peak_bits(const float *x, int n)
{
    const bits_t *w = (const bits_t *)x;
    uint32_t m = 0;
    int i;
    for (i = 0; i < n; i++) { const uint32_t a = w[i] & MAG; if (a > m) m = a; }
    return m;
}

static inline float bits_float(uint32_t u) { float f; memcpy(&f, &u, 4); return f; }

/* [src] times [g] into a ring at [at]; the largest size written comes back, as bits. */
static inline uint32_t ring_put_scaled(float *restrict ring, unsigned size, unsigned at, const float *restrict src, float g, int n)
{
    const unsigned first = size - at < (unsigned)n ? size - at : (unsigned)n;
    const bits_t *w;
    uint32_t m = 0;
    unsigned i;
    float *restrict d = ring + at;
    for (i = 0; i < first; i++) d[i] = src[i] * g;
    for (w = (const bits_t *)d, i = 0; i < first; i++) { const uint32_t a = w[i] & MAG; if (a > m) m = a; }
    if (first < (unsigned)n) {
        const unsigned rest = (unsigned)n - first;
        for (i = 0; i < rest; i++) ring[i] = src[first + i] * g;
        for (w = (const bits_t *)ring, i = 0; i < rest; i++) { const uint32_t a = w[i] & MAG; if (a > m) m = a; }
    }
    return m;
}

/* [n] samples into a ring of [size] (a power of two) at [at], and out of it from [from]. */
static inline void ring_put(float *ring, unsigned size, unsigned at, const float *src, int n)
{
    const unsigned first = size - at < (unsigned)n ? size - at : (unsigned)n;
    memcpy(ring + at, src, first * sizeof(float));
    if (first < (unsigned)n) memcpy(ring, src + first, ((unsigned)n - first) * sizeof(float));
}

static inline void ring_get(const float *ring, unsigned size, unsigned from, float *dst, int n)
{
    const unsigned first = size - from < (unsigned)n ? size - from : (unsigned)n;
    memcpy(dst, ring + from, first * sizeof(float));
    if (first < (unsigned)n) memcpy(dst + first, ring, ((unsigned)n - first) * sizeof(float));
}

/* [n] frames (at most CHUNK) of [in] to [out]; they may be the same buffer. */
static void run(inst_t *s, const float *in, float *out, int n, int acc)
{
    const plan_t *p = &s->plan;
    const int ch = s->ch;
    const uint32_t hold = p->rate; /* a channel silent this long sleeps: no filter rings, no line holds, that long */
    /* [ex]: stereo's share for the other speakers. Apart from the bus because none of it is the sub's: the rears'
       share comes 12 ms late, and added to the sub it would cancel the bass around 42 Hz. */
    float bus[BUS][CHUNK], ex[BUS][CHUNK], y[BUS][CHUNK];
    uint32_t pk[MAX_CH] = {0}, pko[BUS] = {0};
    int live[BUS] = {0}, awake[BUS] = {0}, idx[BUS], has_ex[BUS] = {0}, na = 0, mains_awake = 0, mute = 0;
    int b, c, i, k;

    /* What came in: how loud each channel is, and whether any of it is fit to play. */
    {
        const bits_t *w = (const bits_t *)in;
        if (ch == MAX_CH) for (i = 0; i < n; i++) for (c = 0; c < MAX_CH; c++) { const uint32_t a = w[i * MAX_CH + c] & MAG; if (a > pk[c]) pk[c] = a; }
        else for (i = 0; i < n; i++) for (c = 0; c < ch; c++) { const uint32_t a = w[i * ch + c] & MAG; if (a > pk[c]) pk[c] = a; }
        for (c = 0; c < ch; c++) {
            if (pk[c] >= BAD_BITS) mute = 1;
            else { const float m = bits_float(pk[c]); if (m > s->in_pk[c]) s->in_pk[c] = m; }
        }
        if (mute) memset(pk, 0, sizeof pk);
    }
    /* Sound on a channel past the first two: this is a film in surround, not stereo to spread. */
    if (!s->multi) for (c = 2; c < ch; c++) if (bits_float(pk[c]) > MULTI_LEVEL) { s->multi = 1; break; }

    for (b = 0; b < BUS; b++) {
        float *restrict d = bus[b];
        for (c = 0; c < ch; c++) {
            const float g = p->a[b][c];
            const float *x = in + c;
            if (g == 0.f || pk[c] == 0) continue;
            if (!live[b]) for (i = 0; i < n; i++) d[i] = g * x[i * ch];
            else for (i = 0; i < n; i++) d[i] += g * x[i * ch];
            live[b] = 1;
        }
        if (!live[b]) memset(d, 0, (size_t)n * sizeof(float));
    }

    if (p->flags & PLAN_UPMIX) {
        const float tgt = s->multi ? 0.f : 1.f;
        float l[CHUNK], r[CHUNK], ld[CHUNK], rd[CHUNK];
        if (pk[0] == 0) memset(l, 0, (size_t)n * sizeof(float)); else for (i = 0; i < n; i++) l[i] = in[i * ch];
        if (ch < 2) memcpy(r, l, (size_t)n * sizeof(float));
        else if (pk[1] == 0) memset(r, 0, (size_t)n * sizeof(float)); else for (i = 0; i < n; i++) r[i] = in[i * ch + 1];
        ring_put(s->late[0], LATE_N, s->late_at, l, n);
        ring_put(s->late[1], LATE_N, s->late_at, r, n);
        ring_get(s->late[0], LATE_N, (s->late_at - p->late) & (LATE_N - 1), ld, n);
        ring_get(s->late[1], LATE_N, (s->late_at - p->late) & (LATE_N - 1), rd, n);
        s->late_at = (s->late_at + (unsigned)n) & (LATE_N - 1);
        if (pk[0] || (ch > 1 && pk[1])) s->late_quiet = 0; else if (s->late_quiet < LATE_N) s->late_quiet += (uint32_t)n;
        /* Nothing to spread once the pair, and its late copy, are silent; or once this is known to be surround. */
        if (s->late_quiet < LATE_N && (s->up > 0.f || tgt > 0.f)) {
            float u[CHUNK];
            const int ramp = s->up != tgt;
            if (ramp) {
                const float step = 1.f / (0.05f * (float)p->rate);
                float up = s->up;
                for (i = 0; i < n; i++) {
                    if (up < tgt) { up += step; if (up > tgt) up = tgt; } else if (up > tgt) { up -= step; if (up < tgt) up = tgt; }
                    u[i] = up;
                }
                s->up = up;
            }
            for (b = 0; b < BUS; b++) {
                const float *src[4] = {l, r, ld, rd};
                const float g[4] = {p->un[b][0], p->un[b][1], p->ul[b][0], p->ul[b][1]};
                float *d = ex[b];
                int t, first = 1;
                for (t = 0; t < 4; t++) {
                    const float gg = ramp ? g[t] : g[t] * s->up;
                    const float *x = src[t];
                    if (g[t] == 0.f) continue;
                    if (first) for (i = 0; i < n; i++) d[i] = gg * x[i];
                    else for (i = 0; i < n; i++) d[i] += gg * x[i];
                    first = 0;
                }
                if (first) continue;
                if (ramp) for (i = 0; i < n; i++) d[i] *= u[i];
                has_ex[b] = 1;
            }
        } else s->up = tgt;
    }

    /* Which channels have sound (or had, within the hold): the others cost nothing. The sub last: it also
       wakes for the others' bass. */
    for (k = 0; k < BUS; k++) {
        b = k < BUS - 1 ? (k < LFE ? k : k + 1) : LFE;
        if (p->out[b] < 0) { has_ex[b] = 0; continue; }
        if (live[b] || has_ex[b] || (b == LFE && (p->flags & PLAN_SUB) && mains_awake)) s->quiet[b] = 0;
        else if (s->quiet[b] <= hold) {
            s->quiet[b] += (uint32_t)n;
            if (s->quiet[b] > hold) filters_clear(s, b);
        }
        awake[b] = s->quiet[b] <= hold;
        if (!awake[b]) has_ex[b] = 0;
        if (awake[b] && b != LFE && ((p->mains >> b) & 1)) mains_awake = 1;
    }

    /* Bass management: below the crossover every channel's sound is the sub's. */
    if ((p->flags & PLAN_SUB) && awake[LFE]) {
        float *low = bus[LFE];
        int quad = 0, g;
        for (b = 0; b < BUS; b++) {
            const float *d = bus[b];
            if (b == LFE || !awake[b] || !((p->mains >> b) & 1)) continue;
            if (live[b]) for (i = 0; i < n; i++) low[i] += d[i];
            if (lane_of(b) >= 0) quad = 1;
        }
        /* Stereo's share joins its speakers here, past the sum: none of it is the sub's. */
        for (b = 0; b < BUS; b++) if (has_ex[b]) {
            for (i = 0; i < n; i++) bus[b][i] += ex[b][i];
            has_ex[b] = 0;
        }
        if (quad) {
            float *b0 = bus[QUAD[0]], *b1 = bus[QUAD[1]], *b2 = bus[QUAD[2]], *b3 = bus[QUAD[3]];
            v4f z00, z01, z10, z11;
            memcpy(&z00, s->zq[0][0], sizeof z00); memcpy(&z01, s->zq[0][1], sizeof z01);
            memcpy(&z10, s->zq[1][0], sizeof z10); memcpy(&z11, s->zq[1][1], sizeof z11);
            for (i = 0; i < n; i++) {
                v4f x = {b0[i], b1[i], b2[i], b3[i]};
                x = svf_v(p->hp, &z10, &z11, svf_v(p->hp, &z00, &z01, x));
                b0[i] = x[0]; b1[i] = x[1]; b2[i] = x[2]; b3[i] = x[3];
            }
            memcpy(s->zq[0][0], &z00, sizeof z00); memcpy(s->zq[0][1], &z01, sizeof z01);
            memcpy(s->zq[1][0], &z10, sizeof z10); memcpy(s->zq[1][1], &z11, sizeof z11);
        }
        if (awake[CENTRE] && ((p->mains >> CENTRE) & 1)) {
            float *d = bus[CENTRE];
            for (i = 0; i < n; i++) d[i] = svf_f(p->hp, s->zc[1], svf_f(p->hp, s->zc[0], d[i]));
        }
        /* The sub's chain: in each group, lane k filters what lane k-1 gave one sample ago. */
        for (g = 0; g < p->sub_groups; g++) {
            const int last = g == p->sub_groups - 1 ? p->sub_last : 3;
            v4f a1, a2, a3, m0, m1, m2, z0, z1, prev;
            memcpy(&a1, p->sub[g][0], sizeof a1); memcpy(&a2, p->sub[g][1], sizeof a2); memcpy(&a3, p->sub[g][2], sizeof a3);
            memcpy(&m0, p->sub[g][3], sizeof m0); memcpy(&m1, p->sub[g][4], sizeof m1); memcpy(&m2, p->sub[g][5], sizeof m2);
            memcpy(&z0, s->zs[g][0], sizeof z0); memcpy(&z1, s->zs[g][1], sizeof z1); memcpy(&prev, s->zs[g][2], sizeof prev);
            for (i = 0; i < n; i++) {
                const v4f v0 = {low[i], prev[0], prev[1], prev[2]};
                const v4f v3 = v0 - z1;
                const v4f v1 = a1 * z0 + a2 * v3;
                const v4f v2 = z1 + a2 * z0 + a3 * v3;
                z0 = 2.f * v1 - z0;
                z1 = 2.f * v2 - z1;
                prev = m0 * v0 + m1 * v1 + m2 * v2;
                low[i] = prev[last];
            }
            memcpy(s->zs[g][0], &z0, sizeof z0); memcpy(s->zs[g][1], &z1, sizeof z1); memcpy(s->zs[g][2], &prev, sizeof prev);
        }
    }

    /* No sub: the speakers play all of it. */
    for (b = 0; b < BUS; b++) if (has_ex[b]) for (i = 0; i < n; i++) bus[b][i] += ex[b][i];

    for (b = 0; b < BUS; b++) if (awake[b]) idx[na++] = b;
    if (!acc) memset(out, 0, (size_t)n * (size_t)ch * sizeof(float));
    if (na == 0) {
        s->env = 1.0;
        s->line_at = (s->line_at + (unsigned)n) & (LINE_N - 1);
        return;
    }

    /* Levels and distances, then one limiter for all (the image stays where it is). */
    {
        uint32_t top = 0;
        for (k = 0; k < na; k++) {
            const unsigned dl = p->delay[idx[k]];
            float *ln = s->line[idx[k]];
            /* A speaker with no distance to make up plays what was just written: its peak is known already. */
            uint32_t m = ring_put_scaled(ln, LINE_N, s->line_at, bus[idx[k]], p->gain[idx[k]], n);
            ring_get(ln, LINE_N, (s->line_at - dl) & (LINE_N - 1), y[k], n);
            if (dl) m = peak_bits(y[k], n);
            pko[k] = m;
            if (m > top) top = m;
        }
        s->line_at = (s->line_at + (unsigned)n) & (LINE_N - 1);
        /* Nothing near the ceiling and nothing held down: the samples are left as they are. */
        if (s->env < 1.0 || bits_float(top) > p->ceiling) {
            double env = s->env;
            const double ceiling = p->ceiling, release = p->release;
            float lim = s->lim;
            for (i = 0; i < n; i++) {
                float peak = 0;
                for (k = 0; k < na; k++) { const float a = fabsf(y[k][i]); if (a > peak) peak = a; }
                {
                    const double want = (double)peak * env > ceiling ? ceiling / (double)peak : 1.0;
                    env = want < env ? want : env + (1.0 - env) * release;
                }
                if (env < 1.0) {
                    for (k = 0; k < na; k++) y[k][i] = (float)(y[k][i] * env);
                    if ((float)env < lim) lim = (float)env;
                }
            }
            if (env > 0.99999) env = 1.0;
            s->env = env;
            s->lim = lim;
            for (k = 0; k < na; k++) pko[k] = peak_bits(y[k], n);
        }
    }
    for (k = 0; k < na; k++) {
        const int o = p->out[idx[k]];
        float *d = out + o;
        const float m = bits_float(pko[k]);
        if (acc) for (i = 0; i < n; i++) d[i * ch] += y[k][i];
        else for (i = 0; i < n; i++) d[i * ch] = y[k][i];
        if (m > s->out_pk[o]) s->out_pk[o] = m;
    }
}

#ifndef ROOMFX_CORE
static int usb(uint32_t device) { return device == AUDIO_DEVICE_OUT_USB_DEVICE || device == AUDIO_DEVICE_OUT_USB_HEADSET; }

static int32_t fx_process(effect_handle_t self, audio_buffer_t *in, audio_buffer_t *out)
{
    inst_t *s = (inst_t *)self;
    size_t n, off;
    int acc, use, c;
    struct timespec t0, t1;
    uint32_t us;

    if (!s || !in || !out || !in->f32 || !out->f32 || in->frameCount != out->frameCount || !s->configured) return -EINVAL;
    if (!s->enabled) return -ENODATA;
    if (!s->rt) {
        /* The mixer waits for this thread in each of its rounds, and on a rooted projector the mixer is
           real-time: so is this, from the first round (the audio service may, up to priority 10). */
        s->rt = 1;
#ifdef __ANDROID__
        {
            struct sched_param sp = {.sched_priority = ROOMFX_RT_PRIORITY};
            sched_setscheduler(0, SCHED_FIFO | 0x40000000 /* SCHED_RESET_ON_FORK */, &sp);
        }
#endif
    }
    n = in->frameCount;
    acc = s->cfg.outputCfg.accessMode == EFFECT_BUFFER_ACCESS_ACCUMULATE;

    if (s->gen != atomic_load(&g_gen) && pthread_mutex_trylock(&g_lock) == 0) {
        s->plan = g_plan;
        s->gen = atomic_load(&g_gen);
        pthread_mutex_unlock(&g_lock);
    }
    /* The plan is for the USB card. Android 14 on these projectors never names the device to a session's
       effect (measured: no SET_DEVICE arrives), so an unnamed one is taken as the card when the mixer has
       more than two channels, which the loudspeaker, the jack and Bluetooth never have. A card with only
       two outputs is therefore left alone. */
    use = s->plan.valid && !s->bypass && s->plan.rate == s->cfg.inputCfg.samplingRate && s->ch >= s->plan.need &&
          (s->device == 0 ? s->ch > 2 : usb(s->device));
    if (use && !s->was_use) state_reset(s);
    s->was_use = use;

    if (!use) {
        const size_t count = n * (size_t)s->ch;
        size_t i;
        if (in->f32 != out->f32) {
            if (acc) for (i = 0; i < count; i++) out->f32[i] += in->f32[i];
            else memcpy(out->f32, in->f32, count * sizeof(float));
        }
        if (pthread_mutex_trylock(&g_lock) == 0) { g_st.pass++; pthread_mutex_unlock(&g_lock); }
        return 0;
    }

    clock_gettime(CLOCK_MONOTONIC, &t0);
    for (off = 0; off < n; off += CHUNK) {
        const size_t m = n - off < CHUNK ? n - off : CHUNK;
        run(s, in->f32 + off * (size_t)s->ch, out->f32 + off * (size_t)s->ch, (int)m, acc);
    }
    clock_gettime(CLOCK_MONOTONIC, &t1);
    us = (uint32_t)((t1.tv_sec - t0.tv_sec) * 1000000L + (t1.tv_nsec - t0.tv_nsec) / 1000L);

    if (pthread_mutex_trylock(&g_lock) == 0) {
        if (t1.tv_sec != g_st.sec) {
            if (t1.tv_sec == g_st.sec + 1) g_st.prev = g_st.cur; else memset(&g_st.prev, 0, sizeof g_st.prev);
            memset(&g_st.cur, 0, sizeof g_st.cur);
            g_st.cur.lim = 1.f;
            g_st.sec = t1.tv_sec;
        }
        g_st.blocks++;
        g_st.cur.n++;
        g_st.cur.sum_us += us;
        if (us > g_st.cur.max_us) g_st.cur.max_us = us;
        g_st.ch = (uint32_t)s->ch;
        g_st.rate = s->cfg.inputCfg.samplingRate;
        g_st.device = s->device;
        g_st.flags = (s->multi ? 1u : 0u) | (acc ? 2u : 0u);
        g_st.frames = (uint32_t)n;
        g_st.up = s->up;
        if (s->lim < g_st.cur.lim) g_st.cur.lim = s->lim;
        for (c = 0; c < MAX_CH; c++) {
            if (s->in_pk[c] > g_st.cur.in_pk[c]) g_st.cur.in_pk[c] = s->in_pk[c];
            if (s->out_pk[c] > g_st.cur.out_pk[c]) g_st.cur.out_pk[c] = s->out_pk[c];
        }
        pthread_mutex_unlock(&g_lock);
        memset(s->in_pk, 0, sizeof s->in_pk);
        memset(s->out_pk, 0, sizeof s->out_pk);
        s->lim = 1.f;
    }
    return 0;
}

/* ---- commands ------------------------------------------------------------------------------------------- */

static int channels(uint32_t mask)
{
    int n = 0;
    for (mask &= 0x3fffffffu; mask; mask &= mask - 1) n++;
    return n;
}

static int set_config(inst_t *s, const effect_config_t *c)
{
    const int ni = channels(c->inputCfg.channels), no = channels(c->outputCfg.channels);
    if (c->inputCfg.format != AUDIO_FORMAT_PCM_FLOAT || c->outputCfg.format != AUDIO_FORMAT_PCM_FLOAT) return -EINVAL;
    if (c->inputCfg.samplingRate != c->outputCfg.samplingRate) return -EINVAL;
    if (ni != no || ni < 1 || ni > MAX_CH) return -EINVAL;
    if (c->outputCfg.accessMode != EFFECT_BUFFER_ACCESS_WRITE && c->outputCfg.accessMode != EFFECT_BUFFER_ACCESS_ACCUMULATE) return -EINVAL;
    s->cfg = *c;
    s->ch = ni;
    s->configured = 1;
    s->was_use = 0;
    return 0;
}

static void put32(uint8_t *p, uint32_t v) { memcpy(p, &v, 4); }
static void putf(uint8_t *p, float v) { memcpy(p, &v, 4); }

/*
 * The counters as bytes (ReceiverPlan.Stats reads them). The load is that of the last whole second; the
 * peaks, the slowest cycle and the limiter are of that second and the one running. Silent since: zeros.
 */
static void stats_write(uint8_t *p)
{
    int c;
    struct timespec now;
    second_t last, both;
    memset(p, 0, ROOMFX_STATS_SIZE);
    memset(&last, 0, sizeof last);
    memset(&both, 0, sizeof both);
    both.lim = 1.f;
    clock_gettime(CLOCK_MONOTONIC, &now);
    pthread_mutex_lock(&g_lock);
    if (now.tv_sec == g_st.sec || now.tv_sec == g_st.sec + 1) {
        const second_t *a = now.tv_sec == g_st.sec ? &g_st.prev : &g_st.cur, *b = &g_st.cur;
        last = *a;
        both = *a;
        if (both.n == 0) both.lim = 1.f;
        if (b != a && b->n) {
            if (b->max_us > both.max_us) both.max_us = b->max_us;
            if (b->lim < both.lim) both.lim = b->lim;
            for (c = 0; c < MAX_CH; c++) {
                if (b->in_pk[c] > both.in_pk[c]) both.in_pk[c] = b->in_pk[c];
                if (b->out_pk[c] > both.out_pk[c]) both.out_pk[c] = b->out_pk[c];
            }
        }
    }
    put32(p, ROOMFX_VERSION);
    put32(p + 4, g_plan.valid ? atomic_load(&g_gen) : 0);
    put32(p + 8, g_st.instances);
    put32(p + 12, g_st.blocks);
    put32(p + 16, g_st.pass);
    put32(p + 20, both.max_us);
    put32(p + 24, last.sum_us);
    put32(p + 28, last.n);
    put32(p + 32, g_st.ch);
    put32(p + 36, g_st.rate);
    put32(p + 40, g_st.device);
    put32(p + 44, g_st.flags | (g_plan.valid ? 4u : 0u));
    putf(p + 48, g_st.up);
    putf(p + 52, both.lim);
    for (c = 0; c < MAX_CH; c++) { putf(p + 56 + 4 * c, both.in_pk[c]); putf(p + 88 + 4 * c, both.out_pk[c]); }
    put32(p + 120, g_st.frames);
    put32(p + 124, g_st.device_cmds);
    pthread_mutex_unlock(&g_lock);
}

static int set_param(inst_t *s, const effect_param_t *ep, uint32_t size)
{
    uint32_t pad, id;
    const uint8_t *v;
    if (size < sizeof *ep || ep->psize < 4) return -EINVAL;
    pad = (ep->psize + 3u) & ~3u;
    if (size < sizeof *ep + pad + ep->vsize) return -EINVAL;
    memcpy(&id, ep->data, 4);
    v = (const uint8_t *)ep->data + pad;
    if (id == ROOMFX_PARAM_PLAN) {
        plan_t next;
        if (ep->vsize < 8) memset(&next, 0, sizeof next); /* no plan: every session passes untouched */
        else if (plan_parse(v, ep->vsize, &next) != 0) return -EINVAL;
        pthread_mutex_lock(&g_lock);
        g_plan = next;
        atomic_fetch_add(&g_gen, 1);
        pthread_mutex_unlock(&g_lock);
        return 0;
    }
    if (id == ROOMFX_PARAM_BYPASS && ep->vsize >= 4) {
        s->bypass = rd32(v) != 0;
        return 0;
    }
    return -EINVAL;
}

static int get_param(const effect_param_t *ep, uint32_t size, effect_param_t *rep, uint32_t *rsize)
{
    uint32_t pad, id, need;
    uint8_t *v;
    if (size < sizeof *ep || ep->psize < 4) return -EINVAL;
    pad = (ep->psize + 3u) & ~3u;
    if (size < sizeof *ep + ep->psize) return -EINVAL;
    memcpy(&id, ep->data, 4);
    need = id == ROOMFX_PARAM_VERSION ? 4u : id == ROOMFX_PARAM_STATS ? ROOMFX_STATS_SIZE : 0u;
    if (*rsize < sizeof *ep + pad + (need ? need : 0u)) return -EINVAL;
    memcpy(rep, ep, sizeof *ep + ep->psize);
    v = (uint8_t *)rep->data + pad;
    if (need == 0 || ep->vsize < need) {
        rep->status = -EINVAL;
        rep->vsize = 0;
        *rsize = (uint32_t)sizeof *ep + pad;
        return 0;
    }
    if (id == ROOMFX_PARAM_VERSION) put32(v, ROOMFX_VERSION);
    else stats_write(v);
    rep->status = 0;
    rep->vsize = need;
    *rsize = (uint32_t)sizeof *ep + pad + need;
    return 0;
}

static int32_t fx_command(effect_handle_t self, uint32_t cmd, uint32_t size, void *data, uint32_t *rsize, void *reply)
{
    inst_t *s = (inst_t *)self;
    int status = 0;
    if (!s) return -EINVAL;
    switch (cmd) {
    case EFFECT_CMD_INIT:
        state_reset(s);
        break;
    case EFFECT_CMD_SET_CONFIG:
        if (!data || size != sizeof(effect_config_t)) return -EINVAL;
        status = set_config(s, (const effect_config_t *)data);
        break;
    case EFFECT_CMD_GET_CONFIG:
        if (!reply || !rsize || *rsize != sizeof(effect_config_t)) return -EINVAL;
        memcpy(reply, &s->cfg, sizeof(effect_config_t));
        return 0;
    case EFFECT_CMD_RESET:
        state_reset(s);
        return 0;
    case EFFECT_CMD_ENABLE:
        if (!s->configured) status = -ENOSYS; else { s->enabled = 1; s->was_use = 0; }
        break;
    case EFFECT_CMD_DISABLE:
        s->enabled = 0;
        break;
    case EFFECT_CMD_SET_PARAM:
        if (!data) return -EINVAL;
        status = set_param(s, (const effect_param_t *)data, size);
        break;
    case EFFECT_CMD_GET_PARAM:
        if (!data || !reply || !rsize) return -EINVAL;
        return get_param((const effect_param_t *)data, size, (effect_param_t *)reply, rsize);
    case EFFECT_CMD_SET_DEVICE:
        if (!data || size < 4) return -EINVAL;
        memcpy(&s->device, data, 4);
        pthread_mutex_lock(&g_lock);
        g_st.device_cmds++;
        pthread_mutex_unlock(&g_lock);
        return 0;
    case EFFECT_CMD_SET_VOLUME:
    case EFFECT_CMD_SET_AUDIO_MODE:
        return 0;
    default:
        return -EINVAL;
    }
    if (!reply || !rsize || *rsize != sizeof(int32_t)) return -EINVAL;
    *(int32_t *)reply = status;
    return 0;
}

static int32_t fx_get_descriptor(effect_handle_t self, effect_descriptor_t *d)
{
    if (!self || !d) return -EINVAL;
    *d = DESCRIPTOR;
    return 0;
}

static const struct effect_interface_s INTERFACE = {fx_process, fx_command, fx_get_descriptor, NULL};

static int32_t lib_create(const effect_uuid_t *uuid, int32_t session, int32_t io, effect_handle_t *handle)
{
    inst_t *s;
    (void)session;
    (void)io;
    if (!uuid || !handle) return -EINVAL;
    if (memcmp(uuid, &IMPL_UUID, sizeof *uuid) != 0) return -ENOENT;
    s = calloc(1, sizeof *s);
    if (!s) return -ENOMEM;
    s->itfe = &INTERFACE;
    s->lim = 1.f;
    state_reset(s);
    pthread_mutex_lock(&g_lock);
    g_st.instances++;
    pthread_mutex_unlock(&g_lock);
    *handle = (effect_handle_t)s;
    return 0;
}

static int32_t lib_release(effect_handle_t handle)
{
    if (!handle) return -EINVAL;
    pthread_mutex_lock(&g_lock);
    if (g_st.instances) g_st.instances--;
    pthread_mutex_unlock(&g_lock);
    free(handle);
    return 0;
}

static int32_t lib_get_descriptor(const effect_uuid_t *uuid, effect_descriptor_t *d)
{
    if (!uuid || !d) return -EINVAL;
    if (memcmp(uuid, &IMPL_UUID, sizeof *uuid) != 0 && memcmp(uuid, &TYPE_UUID, sizeof *uuid) != 0) return -ENOENT;
    *d = DESCRIPTOR;
    return 0;
}

__attribute__((visibility("default")))
audio_effect_library_t AUDIO_EFFECT_LIBRARY_INFO_SYM = {
    .tag = AUDIO_EFFECT_LIBRARY_TAG,
    .version = EFFECT_LIBRARY_API_VERSION,
    .name = "Polyorama room receiver",
    .implementor = "Polyorama",
    .create_effect = lib_create,
    .release_effect = lib_release,
    .get_descriptor = lib_get_descriptor,
    .create_effect_3_1 = NULL,
};
#endif /* ROOMFX_CORE */
