/*
 * Host test of the room receiver effect (roomfx.c), through the same calls Android's audio service makes.
 * argv[1]: the plan core's ReceiverPlanTest holds (a 5.1 set wired centre, right, left, sub, -, -, rear left,
 * rear right; crossover 100 Hz; wide; rear left 1 m nearer and 2 dB down). `bench` after it: what a cycle costs.
 */
#include "../../main/cpp/roomfx/roomfx.c"

#include <stdio.h>

#define RATE 48000
#define FRAMES 240
static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL %s:%d: ", __FILE__, __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)

static int cmd(effect_handle_t h, uint32_t c, uint32_t size, void *data)
{
    int32_t st = -1;
    uint32_t rs = sizeof st;
    int r = (*h)->command(h, c, size, data, &rs, &st);
    return r ? r : st;
}

static int t_set(effect_handle_t h, uint32_t id, const void *v, uint32_t n)
{
    uint8_t buf[2048];
    effect_param_t *p = (effect_param_t *)buf;
    p->status = 0; p->psize = 4; p->vsize = n;
    memcpy(p->data, &id, 4);
    if (n) memcpy(p->data + 4, v, n);
    return cmd(h, EFFECT_CMD_SET_PARAM, sizeof *p + 4 + n, p);
}

static int t_get(effect_handle_t h, uint32_t id, void *v, uint32_t n)
{
    uint8_t buf[512], rep[512];
    effect_param_t *p = (effect_param_t *)buf, *r = (effect_param_t *)rep;
    uint32_t rs = sizeof *p + 4 + n;
    p->status = 0; p->psize = 4; p->vsize = n;
    memcpy(p->data, &id, 4);
    if ((*h)->command(h, EFFECT_CMD_GET_PARAM, sizeof *p + 4, p, &rs, r) != 0 || r->status != 0) return -1;
    memcpy(v, r->data + 4, r->vsize);
    return (int)r->vsize;
}

static effect_handle_t make(int ch, int acc, uint32_t device)
{
    effect_handle_t h = NULL;
    effect_config_t c;
    memset(&c, 0, sizeof c);
    c.inputCfg.samplingRate = c.outputCfg.samplingRate = RATE;
    c.inputCfg.channels = c.outputCfg.channels = 0x80000000u | ((1u << ch) - 1); /* an index mask, as a USB card's mixer has */
    c.inputCfg.format = c.outputCfg.format = AUDIO_FORMAT_PCM_FLOAT;
    c.inputCfg.accessMode = EFFECT_BUFFER_ACCESS_READ;
    c.outputCfg.accessMode = acc ? EFFECT_BUFFER_ACCESS_ACCUMULATE : EFFECT_BUFFER_ACCESS_WRITE;
    if (AELI.create_effect(&IMPL_UUID, 1, 2, &h) != 0) return NULL;
    if (cmd(h, EFFECT_CMD_INIT, 0, NULL) != 0 || cmd(h, EFFECT_CMD_SET_CONFIG, sizeof c, &c) != 0) return NULL;
    if (device) (*h)->command(h, EFFECT_CMD_SET_DEVICE, 4, &device, NULL, NULL);
    if (cmd(h, EFFECT_CMD_ENABLE, 0, NULL) != 0) return NULL;
    return h;
}

/* [secs] of sound through [h]: `fill(frame, in)` writes one frame of [ch] channels; rms and peak per output of the last [tail] s. */
typedef void (*fill_t)(long frame, float *in, int ch);
static double g_rms[MAX_CH], g_peak[MAX_CH];
static float *g_keep; static long g_kept; /* every output frame, when asked for */

static void play(effect_handle_t h, int ch, double secs, double tail, fill_t fill, int keep)
{
    const long total = (long)(secs * RATE), from = total - (long)(tail * RATE);
    float buf[FRAMES * MAX_CH];
    double sum[MAX_CH] = {0};
    long f, n = 0;
    int c, i;
    memset(g_peak, 0, sizeof g_peak);
    if (keep) { free(g_keep); g_keep = calloc((size_t)total * MAX_CH, sizeof(float)); g_kept = 0; }
    for (f = 0; f < total; f += FRAMES) {
        audio_buffer_t b = {.frameCount = FRAMES, .f32 = buf};
        memset(buf, 0, sizeof buf);
        for (i = 0; i < FRAMES; i++) fill(f + i, buf + i * ch, ch);
        if ((*h)->process(h, &b, &b) != 0) { CHECK(0, "process failed"); return; }
        for (i = 0; i < FRAMES; i++) {
            for (c = 0; c < ch; c++) {
                const double v = buf[i * ch + c];
                if (keep) g_keep[(g_kept + i) * MAX_CH + c] = (float)v;
                if (f + i >= from) { sum[c] += v * v; if (fabs(v) > g_peak[c]) g_peak[c] = fabs(v); }
            }
            if (f + i >= from) n++;
        }
        if (keep) g_kept += FRAMES;
    }
    for (c = 0; c < MAX_CH; c++) g_rms[c] = n ? sqrt(sum[c] / (double)n) : 0;
}

static double g_hz = 1000, g_amp = 0.25;
static int g_in = 0;
static void tone(long f, float *in, int ch) { if (g_in < ch) in[g_in] = (float)(g_amp * sin(2 * M_PI * g_hz * (double)f / RATE)); }
static void two(long f, float *in, int ch) { in[0] = (float)(g_amp * sin(2 * M_PI * 1000 * (double)f / RATE)); if (ch > 2 && f >= RATE / 2) in[2] = 0.1f * (float)sin(2 * M_PI * 700 * (double)f / RATE); }
static void click(long f, float *in, int ch) { (void)ch; if (f == 4800) in[0] = 0.5f; }
/* For the sub alone: its channel of a film, with what its cuts and its lowest note work on. */
static void lfe_mix(long f, float *in, int ch)
{
    static unsigned seed;
    if (f == 0) seed = 7;
    seed = seed * 1664525u + 1013904223u;
    if (ch > 3) in[3] = (float)(0.3 * sin(2 * M_PI * 48 * (double)f / RATE) + 0.2 * sin(2 * M_PI * 27 * (double)f / RATE)) + ((float)(seed >> 8) / 8388608.f - 1.f) * 0.05f;
}
static unsigned g_seed = 1;
static void music(long f, float *in, int ch)
{
    int c;
    (void)f;
    for (c = 0; c < 2 && c < ch; c++) { g_seed = g_seed * 1664525u + 1013904223u; in[c] = ((float)(g_seed >> 8) / 8388608.f - 1.f) * 0.2f; }
}
static void film(long f, float *in, int ch)
{
    int c;
    (void)f;
    for (c = 0; c < 6 && c < ch; c++) { g_seed = g_seed * 1664525u + 1013904223u; in[c] = ((float)(g_seed >> 8) / 8388608.f - 1.f) * 0.2f; }
}
static void bad(long f, float *in, int ch) { (void)ch; in[0] = f < 2400 ? NAN : (float)(0.25 * sin(2 * M_PI * 1000 * (double)f / RATE)); in[1] = f < 2400 ? INFINITY : 0; }

static double db(double x) { return 20 * log10(x > 1e-12 ? x : 1e-12); }

int main(int argc, char **argv)
{
    uint8_t plan[2048];
    uint32_t plan_n = 0;
    plan_t p;
    effect_handle_t h, ctl, h2;
    effect_descriptor_t d;
    uint8_t st[ROOMFX_STATS_SIZE];
    uint32_t v;
    const double rms = 0.25 / sqrt(2.0);
    int c;

    if (argc < 2) { printf("usage: roomfx_test plan.hex [bench]\n"); return 2; }
    {
        FILE *f = fopen(argv[1], "r");
        unsigned x;
        if (!f) { printf("no plan at %s\n", argv[1]); return 2; }
        while (plan_n < sizeof plan && fscanf(f, "%2x", &x) == 1) plan[plan_n++] = (uint8_t)x;
        fclose(f);
    }
    CHECK(plan_parse(plan, plan_n, &p) == 0, "the plan core makes is read (%u bytes)", plan_n);
    CHECK(p.out[0] == 2 && p.out[1] == 1 && p.out[2] == 0 && p.out[3] == 3 && p.out[4] == 6 && p.out[5] == 7 && p.need == 8, "outputs");
    CHECK(p.flags == 3 && p.n_eq == 3 && p.late == 576 && p.rate == RATE, "flags %u eq %u late %u", p.flags, p.n_eq, p.late);

    /* The library as the effects factory sees it. */
    CHECK(AELI.tag == 0x41454c54 && AELI.version == 0x30000 && sizeof(audio_effect_library_t) == 8 * sizeof(void *) - (sizeof(void *) - 4) * 2, "library record");
    CHECK(AELI.get_descriptor(&IMPL_UUID, &d) == 0 && d.apiVersion == 0x20000 && (d.flags & 3) == 0 && strcmp(d.name, "Polyorama room receiver") == 0, "descriptor");
    CHECK(sizeof(effect_descriptor_t) == 16 + 16 + 4 + 4 + 2 + 2 + 64 + 64, "descriptor size");
    { effect_uuid_t other = IMPL_UUID; other.timeLow ^= 1; h = NULL; CHECK(AELI.create_effect(&other, 0, 0, &h) != 0 && h == NULL, "another effect's id is refused"); }
    {
        effect_config_t c16;
        memset(&c16, 0, sizeof c16);
        h = NULL;
        AELI.create_effect(&IMPL_UUID, 0, 0, &h);
        c16.inputCfg.samplingRate = c16.outputCfg.samplingRate = RATE;
        c16.inputCfg.channels = c16.outputCfg.channels = 3;
        c16.inputCfg.format = c16.outputCfg.format = 1; /* 16-bit: Android then converts and asks again in float */
        CHECK(cmd(h, EFFECT_CMD_SET_CONFIG, sizeof c16, &c16) == -EINVAL, "16-bit samples are refused");
        AELI.release_effect(h);
    }

    h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    ctl = make(8, 0, 0); /* the agent's own: commands only */
    CHECK(h && ctl, "two instances");
    CHECK(t_get(ctl, ROOMFX_PARAM_VERSION, &v, 4) == 4 && v == ROOMFX_VERSION, "version");

    /* No plan: untouched. */
    g_in = 0; g_hz = 1000; play(h, 8, 0.2, 0.1, tone, 0);
    CHECK(fabs(g_rms[0] - rms) < 1e-4 && g_rms[2] == 0, "no plan: the sound passes untouched (%.4f)", g_rms[0]);

    CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, plan, plan_n - 1) == -EINVAL, "a short plan is refused");
    CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, plan, plan_n) == 0, "the plan is taken");

    /* Front left, 1 kHz: the output its speaker is wired to (2), its level; a softer, later share on rear left (6). */
    play(h, 8, 1.0, 0.5, tone, 0);
    CHECK(fabs(db(g_rms[2] / rms) - db(fabs(p.gain[0]))) < 0.05, "front left on output 2 at %.2f dB (plan %.2f)", db(g_rms[2] / rms), db(fabs(p.gain[0])));
    CHECK(fabs(db(g_rms[6] / rms) - db(0.6 * fabs(p.gain[4]))) < 0.05, "its share on rear left %.2f dB", db(g_rms[6] / rms));
    CHECK(g_rms[0] < 1e-6 && g_rms[1] < 1e-6 && g_rms[7] < 1e-6 && g_rms[4] == 0 && g_rms[5] == 0, "nothing on the others");
    CHECK(db(g_rms[3] / rms) < -70, "1 kHz is not the sub's (%.1f dB)", db(g_rms[3] / rms));

    /* A click: when each speaker plays it. Fronts at once (they are the farthest), the rear late by 12 ms and its distance. */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    play(h, 8, 0.5, 0.5, click, 1);
    {
        long at2 = -1, at6 = -1, f;
        /* The crossover's high-pass rings: the click is the largest sample. */
        float m2 = 0, m6 = 0;
        for (f = 0; f < g_kept; f++) {
            if (fabsf(g_keep[f * MAX_CH + 2]) > m2) { m2 = fabsf(g_keep[f * MAX_CH + 2]); at2 = f; }
            if (fabsf(g_keep[f * MAX_CH + 6]) > m6) { m6 = fabsf(g_keep[f * MAX_CH + 6]); at6 = f; }
        }
        CHECK(at2 == 4800 + (long)p.delay[0], "front left plays the click at %ld", at2);
        CHECK(at6 == 4800 + (long)p.late + (long)p.delay[4], "rear left plays it %ld samples later (12 ms + %u)", at6 - at2, p.delay[4]);
    }

    /* Bass: 40 Hz from front left is the sub's; at the crossover the two add up to what came in. */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    g_hz = 40; play(h, 8, 2.0, 1.0, tone, 0);
    CHECK(db(g_rms[3] / g_rms[2]) > 25, "40 Hz: the sub over the front by %.1f dB", db(g_rms[3] / g_rms[2]));
    {
        uint8_t flat[PLAN_HEAD];
        uint32_t zero = 0, size = PLAN_HEAD, f;
        float one = 1.f;
        long i;
        double worst = 0;
        memcpy(flat, plan, PLAN_HEAD);
        memcpy(flat + 4, &size, 4); memcpy(flat + 20, &zero, 4); /* without the sub's own cuts and lowest note... */
        for (c = 0; c < BUS; c++) { memcpy(flat + 52 + 4 * c, &zero, 4); memcpy(flat + 76 + 4 * c, &one, 4); }
        f = 1; memcpy(flat + 12, &f, 4); /* ...and without the spread, levels and distances */
        CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, flat, PLAN_HEAD) == 0, "a flat plan");
        for (g_hz = 50; g_hz <= 200; g_hz *= 1.26) {
            AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
            play(h, 8, 1.0, 0.5, tone, 1);
            {
                double s = 0;
                for (i = g_kept / 2; i < g_kept; i++) { const double x = g_keep[i * MAX_CH + 2] + g_keep[i * MAX_CH + 3]; s += x * x; }
                s = sqrt(s / (double)(g_kept - g_kept / 2));
                if (fabs(db(s / rms)) > worst) worst = fabs(db(s / rms));
            }
        }
        CHECK(worst < 0.05, "front + sub around the crossover: flat within %.3f dB", worst);
        CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, plan, plan_n) == 0, "the plan again");
    }

    /* The sub's chain against the plan's own biquads in double precision, run here one after the other:
       the same sound (the chain runs in single precision, four filters at a time, each a sample behind). */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    play(h, 8, 3.0, 1.0, lfe_mix, 1);
    {
        double z[2 + MAX_EQ][2] = {{0}}, se = 0, ss = 0;
        const int n_sub = 2 + (int)p.n_eq, skew = (n_sub - 1) - (n_sub - 1) / 4;
        long f;
        for (f = 0; f + skew < g_kept; f++) {
            float one[8] = {0};
            double x;
            int q;
            lfe_mix(f, one, 8);
            x = one[3];
            for (q = 0; q < n_sub; q++) {
                const uint8_t *src = q < 2 ? plan + 440 : plan + PLAN_HEAD + 40 * (q - 2);
                const double b0 = rdd(src), b1 = rdd(src + 8), b2 = rdd(src + 16), a1 = rdd(src + 24), a2 = rdd(src + 32);
                const double yy = b0 * x + z[q][0];
                z[q][0] = b1 * x - a1 * yy + z[q][1];
                z[q][1] = b2 * x - a2 * yy;
                x = yy;
            }
            x *= p.gain[3];
            if (f > RATE) { const double e = g_keep[(f + skew) * MAX_CH + 3] - x; ss += x * x; se += e * e; }
        }
        CHECK(ss > 0 && db(sqrt(se / ss)) < -85, "the sub's chain is its biquads, %d samples later: off by %.1f dB", skew, db(sqrt(se / ss)));
    }

    /* Surround: a centre channel arrives half a second in. It plays on output 0, and stereo is no longer spread. */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    play(h, 8, 1.5, 0.5, two, 0);
    CHECK(fabs(db(g_rms[0] / (0.1 / sqrt(2.0))) - db(fabs(p.gain[2]))) < 0.05, "the centre on output 0");
    CHECK(g_rms[6] < 1e-6, "no stereo share on the rears of a film in surround (%.6f)", g_rms[6]);
    CHECK(t_get(ctl, ROOMFX_PARAM_STATS, st, sizeof st) == ROOMFX_STATS_SIZE && (rd32(st + 44) & 1), "it says so");

    /* Too loud: held under the ceiling, all speakers together. */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    g_hz = 1000; g_amp = 4.0; play(h, 8, 0.5, 0.25, tone, 0); g_amp = 0.25;
    CHECK(g_peak[2] <= p.ceiling + 1e-4 && g_peak[2] > 0.9, "limited to %.3f", g_peak[2]);
    t_get(ctl, ROOMFX_PARAM_STATS, st, sizeof st);
    CHECK(rdf(st + 52) < 0.5f && rdf(st + 56) > 3.9f && rdf(st + 88 + 8) > 0.9f, "the counters saw it (limiter %.2f, in %.2f, out %.2f)", rdf(st + 52), rdf(st + 56), rdf(st + 88 + 8));
    t_get(ctl, ROOMFX_PARAM_STATS, st, sizeof st);
    CHECK(rdf(st + 56) > 3.9f, "a second reader sees the same (nothing is cleared by a read)");
    CHECK(rd32(st + 124) >= 1, "the output device was named %u times", rd32(st + 124));
    CHECK(rd32(st + 8) == 2 && rd32(st + 12) > 0 && rd32(st + 32) == 8 && rd32(st + 36) == RATE && rd32(st + 120) == FRAMES, "instances %u", rd32(st + 8));

    /* Not a number in: silence out, and the next sound is whole. */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    play(h, 8, 1.0, 0.5, bad, 1);
    {
        long i; int ok = 1;
        for (i = 0; i < g_kept * MAX_CH; i++) if (!isfinite(g_keep[i])) ok = 0;
        CHECK(ok && fabs(db(g_rms[2] / rms) - db(fabs(p.gain[0]))) < 0.05, "survives NaN and infinity");
    }

    /* What must pass untouched: the agent's own engine (bypass), the loudspeaker, a mixer of two channels. */
    v = 1; CHECK(t_set(h, ROOMFX_PARAM_BYPASS, &v, 4) == 0, "bypass");
    g_hz = 1000; play(h, 8, 0.2, 0.1, tone, 0);
    CHECK(fabs(g_rms[0] - rms) < 1e-4 && g_rms[2] == 0, "bypass: untouched");
    h2 = make(8, 0, 0x2);
    play(h2, 8, 0.2, 0.1, tone, 0);
    CHECK(fabs(g_rms[0] - rms) < 1e-4 && g_rms[2] == 0, "the loudspeaker: untouched");
    AELI.release_effect(h2); h2 = make(2, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    play(h2, 2, 0.2, 0.1, tone, 0);
    CHECK(fabs(g_rms[0] - rms) < 1e-4, "two channels: untouched");
    AELI.release_effect(h2);
    /* As on the projector: nobody names the device. Eight channels are the card; two are not. */
    h2 = make(8, 0, 0);
    play(h2, 8, 0.2, 0.1, tone, 0);
    CHECK(g_rms[0] < 1e-6 && g_rms[2] > 0.05, "a device nobody named, eight channels: the card");
    AELI.release_effect(h2);
    {
        /* A pair on the card's first two outputs needs only two channels: still not for a mixer of two. */
        uint8_t two[PLAN_HEAD + 400];
        int32_t none = -1, o0 = 0, o1 = 1;
        memcpy(two, plan, plan_n);
        memcpy(two + 28, &o0, 4); memcpy(two + 32, &o1, 4);
        for (c = 2; c < BUS; c++) memcpy(two + 28 + 4 * c, &none, 4);
        CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, two, plan_n) == 0, "a plan for a pair");
        h2 = make(2, 0, 0);
        g_amp = 0.25; play(h2, 2, 0.2, 0.1, tone, 0);
        CHECK(fabs(g_rms[0] - rms) < 1e-4, "a mixer of two channels nobody named: untouched (%.4f)", g_rms[0]);
        AELI.release_effect(h2);
        h2 = make(2, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
        play(h2, 2, 0.2, 0.1, tone, 0);
        CHECK(fabs(g_rms[0] - rms) > 1e-3, "the same, named as the card: handled");
        AELI.release_effect(h2);
        CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, plan, plan_n) == 0, "the plan again");
    }

    /* A session's buffer apart from the mix (Android's way for the last effect of a session): added to it. */
    h2 = make(8, 1, AUDIO_DEVICE_OUT_USB_DEVICE);
    {
        float in[FRAMES * 8], out[FRAMES * 8];
        audio_buffer_t bi = {.frameCount = FRAMES, .f32 = in}, bo = {.frameCount = FRAMES, .f32 = out};
        long f; int i;
        for (f = 0; f < RATE / 2; f += FRAMES) {
            memset(in, 0, sizeof in);
            for (i = 0; i < FRAMES; i++) in[i * 8] = (float)(0.25 * sin(2 * M_PI * 1000 * (double)(f + i) / RATE));
            for (i = 0; i < FRAMES * 8; i++) out[i] = 0.125f;
            (*h2)->process(h2, &bi, &bo);
        }
        CHECK(out[0] == 0.125f && out[5] == 0.125f && fabsf(out[2] - 0.125f) > 1e-3f && fabsf(in[8] - (float)(0.25 * sin(2 * M_PI * 1000 * (double)(RATE / 2 - FRAMES + 1) / RATE))) < 1e-6f,
              "added to what the mix already holds, the session's own buffer left alone");
    }
    AELI.release_effect(h2);

    /* No plan again. */
    AELI.release_effect(h); h = make(8, 0, AUDIO_DEVICE_OUT_USB_DEVICE);
    v = 0; CHECK(t_set(ctl, ROOMFX_PARAM_PLAN, &v, 4) == 0, "the plan is dropped");
    play(h, 8, 0.2, 0.1, tone, 0);
    CHECK(fabs(g_rms[0] - rms) < 1e-4 && g_rms[2] == 0, "dropped: untouched");
    t_set(ctl, ROOMFX_PARAM_PLAN, plan, plan_n);

    if (argc > 2 && strcmp(argv[2], "bench") == 0) {
        struct { const char *what; fill_t fill; } runs[] = {{"stereo, spread to the rears", music}, {"5.1 film", film}};
        int r;
        for (r = 0; r < 2; r++) {
            struct timespec t0, t1;
            double ms;
            AELI.release_effect(h); h = make(8, 1, AUDIO_DEVICE_OUT_USB_DEVICE);
            {
                /* As on the wall: 5 ms cycles, the session's buffer added to the mix. Only the effect is timed. */
                float in[FRAMES * 8], out[FRAMES * 8];
                audio_buffer_t bi = {.frameCount = FRAMES, .f32 = in}, bo = {.frameCount = FRAMES, .f32 = out};
                long f, cycles = 0; int i;
                double us = 0, worst = 0, cpu;
                struct timespec c0, c1;
                clock_gettime(CLOCK_THREAD_CPUTIME_ID, &c0);
                for (f = 0; f < 30L * RATE; f += FRAMES) { memset(in, 0, sizeof in); memset(out, 0, sizeof out); for (i = 0; i < FRAMES; i++) runs[r].fill(f + i, in + i * 8, 8); }
                clock_gettime(CLOCK_THREAD_CPUTIME_ID, &c1);
                cpu = -((double)(c1.tv_sec - c0.tv_sec) * 1e6 + (double)(c1.tv_nsec - c0.tv_nsec) / 1e3);
                clock_gettime(CLOCK_THREAD_CPUTIME_ID, &c0);
                for (f = 0; f < 30L * RATE; f += FRAMES) {
                    double one;
                    memset(in, 0, sizeof in); memset(out, 0, sizeof out);
                    for (i = 0; i < FRAMES; i++) runs[r].fill(f + i, in + i * 8, 8);
                    clock_gettime(CLOCK_MONOTONIC, &t0);
                    (*h)->process(h, &bi, &bo);
                    clock_gettime(CLOCK_MONOTONIC, &t1);
                    one = (double)(t1.tv_sec - t0.tv_sec) * 1e6 + (double)(t1.tv_nsec - t0.tv_nsec) / 1e3;
                    us += one; cycles++; if (one > worst) worst = one;
                }
                clock_gettime(CLOCK_THREAD_CPUTIME_ID, &c1);
                /* This thread's own time, less what making the noise takes (measured just before): what a busy projector's clock cannot say. */
                cpu = (cpu + (double)(c1.tv_sec - c0.tv_sec) * 1e6 + (double)(c1.tv_nsec - c0.tv_nsec) / 1e3) / (double)cycles;
                ms = us / (double)cycles;
                printf("bench %-28s %.1f us of work a cycle of 5 ms (%.2f %% of one core); by the clock %.1f us, the slowest %.0f us\n", runs[r].what, cpu, cpu / 50.0, ms, worst);
            }
        }
    }

    AELI.release_effect(h);
    AELI.release_effect(ctl);
    printf(fails ? "roomfx: %d FAILED\n" : "roomfx: all passed\n", fails);
    return fails ? 1 : 0;
}
