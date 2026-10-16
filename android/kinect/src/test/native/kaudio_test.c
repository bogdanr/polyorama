/*
 * Host test of kaudio.c (plan kinect-sound v1, 1.3): synthetic room with 4 mics at MIC_X.
 *  - claps (noise bursts, 2 ms attack, ~25 ms decay) from known azimuths -> CLAP events, direction;
 *  - a knock-like thud (low, slow decay) and a door slam tail -> no CLAP;
 *  - voice-like signal (harmonics, syllable modulation) from +20 deg -> VOICE_START/VOICE/END, az;
 *  - steady music-like tones -> no VOICE;
 *  - onsets either at the true position + jitter, or (with AFX) from aubio via afx.c, as on the unit.
 * Sources are far field; a small diffuse reverb tail (uncorrelated per mic) is added.
 */
#include "kaudio.h"
#ifdef WITH_AFX
#include "afx.h"
#endif

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define RATE 16000
#define C_SOUND 343.0
static const double MIC_X[4] = { -0.113, 0.036, 0.076, 0.113 };

static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL: "); printf(__VA_ARGS__); printf("\n"); } \
                           else { printf("ok:   "); printf(__VA_ARGS__); printf("\n"); } } while (0)

static double frand(void) { return rand() / (double)RAND_MAX * 2 - 1; }
static double gauss(void) { double s = 0; for (int i = 0; i < 6; i++) s += frand(); return s / 2.45; }

typedef struct { float *ch[4]; int n; } scene_t;

static void scene_new(scene_t *s, int seconds) {
    s->n = seconds * RATE;
    for (int c = 0; c < 4; c++) {
        s->ch[c] = calloc(s->n, sizeof(float));
        for (int i = 0; i < s->n; i++) s->ch[c][i] = (float)(gauss() * 4e-4); /* ~ -68 dBFS floor */
    }
}

/* Adds src (len samples) from azimuth az (deg) starting at t0, fractional delay by linear interp. */
static void place(scene_t *s, const float *src, int len, double az, int t0, double gain) {
    for (int c = 0; c < 4; c++) {
        double d = -MIC_X[c] * sin(az * M_PI / 180) / C_SOUND * RATE; /* samples, relative */
        for (int i = 0; i < len + 4; i++) {
            double x = i - d - 2;
            int i0 = (int)floor(x);
            double f = x - i0;
            double a = (i0 >= 0 && i0 < len) ? src[i0] : 0, b = (i0 + 1 >= 0 && i0 + 1 < len) ? src[i0 + 1] : 0;
            int p = t0 + i;
            if (p >= 0 && p < s->n) s->ch[c][p] += (float)(gain * (a + (b - a) * f));
        }
    }
}

/* Diffuse tail: uncorrelated decaying noise on every mic. */
static void tail(scene_t *s, int t0, int len, double amp, double tau_ms) {
    for (int c = 0; c < 4; c++)
        for (int i = 0; i < len && t0 + i < s->n; i++)
            s->ch[c][t0 + i] += (float)(amp * gauss() * exp(-i / (tau_ms * RATE / 1000)));
}

static float *clap_src(int *len) {
    *len = RATE / 10;
    float *b = calloc(*len, sizeof(float));
    double lp = 0;
    for (int i = 0; i < *len; i++) {
        double env = i < 32 ? i / 32.0 : exp(-(i - 32) / (0.008 * RATE));
        double w = gauss();
        lp = 0.6 * lp + 0.4 * w;                 /* slight tilt, still broadband */
        b[i] = (float)(env * (w - 0.5 * lp) * 0.5);
    }
    return b;
}

static float *thud_src(int *len) {
    *len = RATE / 3;
    float *b = calloc(*len, sizeof(float));
    for (int i = 0; i < *len; i++) {
        double env = i < 160 ? i / 160.0 : exp(-(i - 160) / (0.09 * RATE));
        b[i] = (float)(env * 0.4 * sin(2 * M_PI * 70 * i / RATE) * (1 + 0.1 * gauss()));
    }
    return b;
}

static float *voice_src(int *len, double secs) {
    *len = (int)(secs * RATE);
    float *b = calloc(*len, sizeof(float));
    double ph = 0;
    for (int i = 0; i < *len; i++) {
        double t = (double)i / RATE;
        double f0 = 140 + 25 * sin(2 * M_PI * 0.7 * t);
        ph += 2 * M_PI * f0 / RATE;
        double syl = 0.5 + 0.5 * sin(2 * M_PI * 4.0 * t);  /* 4 syllables/s */
        syl = syl * syl;
        double v = 0;
        for (int h = 1; h <= 20; h++) {
            double fh = f0 * h;
            if (fh > 3800) break;
            double form = exp(-pow((fh - 700) / 400, 2)) + 0.6 * exp(-pow((fh - 1200) / 500, 2)) + 0.15;
            v += form * sin(h * ph) / h;
        }
        b[i] = (float)(0.08 * syl * v);
    }
    return b;
}

static float *music_src(int *len, double secs) {
    *len = (int)(secs * RATE);
    float *b = calloc(*len, sizeof(float));
    for (int i = 0; i < *len; i++) {
        double t = (double)i / RATE;
        b[i] = (float)(0.03 * (sin(2 * M_PI * 220 * t) + 0.7 * sin(2 * M_PI * 277.2 * t) + 0.5 * sin(2 * M_PI * 329.6 * t)));
    }
    return b;
}

typedef struct { int clap, onset, vstart, vend, voice; float az[64]; int naz; float vaz[64]; int nvaz; ka_event last; } tally_t;

/* Streams the scene in 256-sample blocks like the Kinect callback; onsets from truth or aubio. */
static void run(scene_t *s, const int *truth, int ntruth, tally_t *t, int use_afx) {
    ka_t *k = ka_new(RATE, MIC_X);
    memset(t, 0, sizeof *t);
#ifdef WITH_AFX
    afx_t *a = use_afx ? afx_new(RATE, 256, 1024, AFX_ONSET, NULL, 0, -70) : NULL;
#else
    (void)use_afx;
#endif
    int ti = 0;
    for (int off = 0; off < s->n; off += 256) {
        int n = s->n - off < 256 ? s->n - off : 256;
        const float *m[4] = { s->ch[0] + off, s->ch[1] + off, s->ch[2] + off, s->ch[3] + off };
        ka_push_f(k, m, n);
#ifdef WITH_AFX
        if (a) {
            float mono[4096];
            int64_t st;
            int got;
            while ((got = ka_pull_mono(k, mono, 4096, &st)) > 0) {
                afx_event ev[16];
                int ne = afx_process(a, mono, got, ev, 16);
                for (int i = 0; i < ne; i++) if (ev[i].kind == AFX_EV_ONSET) ka_onset(k, ev[i].pos, ev[i].a);
            }
        } else
#endif
        {
            while (ti < ntruth && truth[ti] + 80 <= off + n) { ka_onset(k, truth[ti] + 80, 1); ti++; } /* +5 ms jitter */
        }
        ka_event ev[16];
        int ne;
        while ((ne = ka_events(k, ev, 16)) > 0) {
            for (int i = 0; i < ne; i++) {
                switch (ev[i].kind) {
                case KA_EV_ONSET: t->onset++; break;
                case KA_EV_CLAP:
                    t->clap++;
                    if (t->naz < 64) t->az[t->naz++] = ev[i].az_deg;
                    t->last = ev[i];
                    break;
                case KA_EV_VOICE_START: t->vstart++; break;
                case KA_EV_VOICE:
                    t->voice++;
                    if (!(ev[i].flags & KA_F_NO_DIR) && t->nvaz < 64) t->vaz[t->nvaz++] = ev[i].az_deg;
                    break;
                case KA_EV_VOICE_END: t->vend++; break;
                }
            }
        }
    }
    ka_state st;
    ka_get_state(k, &st);
    printf("      [floor %.1f dBFS, onsets in %u rejected %u, busy %.1f ms for %.1f s]\n",
           st.floor_db, st.onsets_in, st.onsets_rejected, st.busy_ms, s->n / (double)RATE);
#ifdef WITH_AFX
    if (a) afx_free(a);
#endif
    ka_free(k);
}

static float median(float *v, int n) {
    if (n == 0) return NAN;
    for (int i = 1; i < n; i++) for (int j = i; j > 0 && v[j] < v[j - 1]; j--) { float x = v[j]; v[j] = v[j - 1]; v[j - 1] = x; }
    return v[n / 2];
}

static void free_scene(scene_t *s) { for (int c = 0; c < 4; c++) free(s->ch[c]); }

static void test_claps(int use_afx) {
    static const double AZ[] = { -60, -45, -20, 0, 25, 45, 70 };
    for (unsigned a = 0; a < sizeof AZ / sizeof AZ[0]; a++) {
        scene_t s;
        scene_new(&s, 6);
        int len;
        float *c = clap_src(&len);
        int truth[8], nt = 0;
        for (int i = 0; i < 6; i++) {
            int t0 = RATE * 3 / 4 + i * RATE * 4 / 5;
            place(&s, c, len, AZ[a], t0, 1.0);
            tail(&s, t0 + 200, RATE / 4, 0.01, 60);
            truth[nt++] = t0;
        }
        free(c);
        tally_t t;
        run(&s, truth, nt, &t, use_afx);
        float med = median(t.az, t.naz);
        CHECK(t.clap >= 5 && t.clap <= 6, "%s claps at %+.0f deg: %d/6 CLAP", use_afx ? "aubio" : "truth", AZ[a], t.clap);
        CHECK(fabsf(med - (float)AZ[a]) <= (fabs(AZ[a]) > 60 ? 10 : 5), "  direction median %+.1f (want %+.0f)", med, AZ[a]);
        free_scene(&s);
    }
}

static void test_clipped(void) {
    scene_t s;
    scene_new(&s, 3);
    int len;
    float *c = clap_src(&len);
    int truth[2] = { RATE, 2 * RATE };
    place(&s, c, len, -30, truth[0], 6.0);
    place(&s, c, len, -30, truth[1], 6.0);
    for (int ch = 0; ch < 4; ch++) for (int i = 0; i < s.n; i++) {
        if (s.ch[ch][i] > 0.999f) s.ch[ch][i] = 0.999f;
        if (s.ch[ch][i] < -0.999f) s.ch[ch][i] = -0.999f;
    }
    free(c);
    tally_t t;
    run(&s, truth, 2, &t, 0);
    CHECK(t.clap == 2 && (t.last.flags & KA_F_CLIPPED), "clipped claps: %d CLAP, clipped flag %d", t.clap, !!(t.last.flags & KA_F_CLIPPED));
    float med = median(t.az, t.naz);
    CHECK(fabsf(med + 30) <= 8, "  clipped direction %+.1f (want -30, 8 deg)", med);
    free_scene(&s);
}

static void test_not_claps(int use_afx) {
    scene_t s;
    scene_new(&s, 6);
    int len;
    float *th = thud_src(&len);
    int truth[8], nt = 0;
    for (int i = 0; i < 4; i++) {
        int t0 = RATE + i * RATE * 6 / 5;
        place(&s, th, len, 10, t0, 1.0);
        tail(&s, t0 + 300, RATE / 2, 0.02, 200);
        truth[nt++] = t0;
    }
    free(th);
    tally_t t;
    run(&s, truth, nt, &t, use_afx);
    CHECK(t.clap == 0, "%s thuds (low, 90 ms decay): %d CLAP (want 0), %d ONSET", use_afx ? "aubio" : "truth", t.clap, t.onset);
    free_scene(&s);
}

static void test_voice(void) {
    scene_t s;
    scene_new(&s, 8);
    int len;
    float *v = voice_src(&len, 3.5);
    place(&s, v, len, 20, RATE * 2, 1.0);
    for (int i = 0; i < len; i += 1600) tail(&s, RATE * 2 + i, 1600, 0.002, 40);
    free(v);
    tally_t t;
    run(&s, NULL, 0, &t, 0);
    float med = median(t.vaz, t.nvaz);
    CHECK(t.vstart == 1 && t.vend == 1, "voice 3.5 s from +20: START %d END %d, VOICE %d", t.vstart, t.vend, t.voice);
    CHECK(t.nvaz >= 8 && fabsf(med - 20) <= 6, "  voice direction median %+.1f over %d (want +20)", med, t.nvaz);
    CHECK(t.clap == 0, "  no CLAP during voice (%d)", t.clap);
    free_scene(&s);
}

static void test_music(void) {
    scene_t s;
    scene_new(&s, 6);
    int len;
    float *m = music_src(&len, 4.5);
    place(&s, m, len, -10, RATE, 1.0);
    free(m);
    tally_t t;
    run(&s, NULL, 0, &t, 0);
    CHECK(t.vstart == 0, "steady chord 4.5 s: VOICE_START %d (want 0)", t.vstart);
    free_scene(&s);
}

static void test_quiet(int use_afx) {
    scene_t s;
    scene_new(&s, 10);
    tally_t t;
    run(&s, NULL, 0, &t, use_afx);
    CHECK(t.clap == 0 && t.vstart == 0, "%s quiet room 10 s: %d CLAP, %d VOICE_START", use_afx ? "aubio" : "truth", t.clap, t.vstart);
    free_scene(&s);
}

int main(int argc, char **argv) {
    (void)argc; (void)argv;
    srand(7);
    test_claps(0);
    test_clipped();
    test_not_claps(0);
    test_voice();
    test_music();
    test_quiet(0);
#ifdef WITH_AFX
    test_claps(1);
    test_not_claps(1);
    test_quiet(1);
#endif
    printf(fails ? "\n%d FAILED\n" : "\nall kaudio tests passed\n", fails);
    return fails != 0;
}
