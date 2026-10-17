/* Kinect microphone front end, see kaudio.h (plan kinect-sound v1, D1). */
#include "kaudio.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define MASK (KA_RING - 1)
#define C_SOUND 343.0
#define NPAIR 6
#define GRID 181                /* -90..+90 deg, 1 deg */
#define MAXPEND 16
/* Voice detector (tuned on the p1 2026-10-16/17 recordings, plan kinect-sound 0.4: speech at 1.5 m
 * is only 5-10 dB over the floor; 9/8 dB/400 ms caught 0.6 of ~8 s) */
#ifndef VAD_OVER
#define VAD_OVER 6.0f           /* voiced hop: speech band this far over its floor ... */
#endif
#ifndef VAD_FLAT
#define VAD_FLAT 0.3f           /* ... and spectral flatness below this */
#endif
#ifndef VAD_DIP
#define VAD_DIP 6.0f            /* syllable dip: fall and rise of this many dB */
#endif
#ifndef VAD_HANG
#define VAD_HANG 600            /* ms without a voiced hop that end the voice */
#endif
#define NSRC 64                 /* recent onsets kept for the loudspeaker memory */
#define SRC_S 15                /* ... over the last 15 s */
#define SRC_DEG 4.0f            /* same direction: within +-4 deg */
#define SRC_N 6                 /* a direction with >= 6 of them is a busy source (loudspeaker) */
#ifndef VSRC_DEG
#define VSRC_DEG 6.0f           /* VOICE from a busy source: within +-6 deg (voice directions spread more) */
#endif
#ifndef VSRC_N
#define VSRC_N 8                /* ... with >= 8 onsets there in the last SRC_S seconds */
#endif

/* Clap window: the direct sound, 2 ms before to 22 ms after the aligned attack. */
#define CW_PRE 32
#define CW_LEN 384
#define CW_FFT 512
#define CB 257                  /* bins of a 512-point FFT */

typedef struct {
    int64_t pos;                /* aubio's estimate */
    float strength;
    int stage;                  /* 0 waiting for the window, 1 waiting for the decay */
    ka_event ev;
    int pk;                     /* stream position of the envelope peak */
} pend_t;

struct ka {
    int rate;
    double mic_x[KA_CH];
    int pi[NPAIR], pj[NPAIR];
    float ring[KA_CH][KA_RING];
    float mono[KA_RING];
    int64_t pos, mono_read;
    /* per hop */
    float level_db, band_db, flat, floor_db, floor_band_db;
    int have_floor;
    float band_hist[32];
    float level_hist[32];       /* full-band level, same hops */
    int hist_n;
    uint32_t voiced_bits;       /* last 32 hops, bit 0 = newest */
    int voice;
    int64_t voice_last, voice_emit;
    /* last hop's VAD inputs (ka_state, for tuning) */
    float d_sd;
    int d_voiced, d_recent, d_dips, d_ldips;
    double vacc_re[NPAIR][CB], vacc_im[NPAIR][CB]; /* bins of a 256-point FFT used */
    int vacc_n, vacc_hops;
    /* onsets */
    pend_t pend[MAXPEND];
    int npend;
    int64_t last_onset;
    struct { int64_t pos; float az; } src[NSRC];
    int src_n, src_head;
    /* events */
    ka_event ev[KA_MAXEV];
    int ev_head, ev_n;
    uint32_t onsets_in, onsets_rejected, dropped;
    double busy_ms;
};

static double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

static float db10(double p) { return p > 1e-14 ? (float)(10 * log10(p)) : -140.f; }

/* In-place iterative radix-2 FFT, n a power of two. */
static void fft(float *re, float *im, int n) {
    for (int i = 1, j = 0; i < n; i++) {
        int bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) {
            float t = re[i]; re[i] = re[j]; re[j] = t;
            t = im[i]; im[i] = im[j]; im[j] = t;
        }
    }
    for (int len = 2; len <= n; len <<= 1) {
        double a = -2 * M_PI / len;
        double wr = cos(a), wi = sin(a);
        for (int i = 0; i < n; i += len) {
            double cr = 1, ci = 0;
            for (int k = 0; k < len / 2; k++) {
                int u = i + k, v = i + k + len / 2;
                float xr = (float)(re[v] * cr - im[v] * ci), xi = (float)(re[v] * ci + im[v] * cr);
                re[v] = re[u] - xr; im[v] = im[u] - xi;
                re[u] += xr; im[u] += xi;
                double t = cr * wr - ci * wi;
                ci = cr * wi + ci * wr;
                cr = t;
            }
        }
    }
}

static void emit(ka_t *k, const ka_event *e) {
    if (k->ev_n == KA_MAXEV) { k->ev_head = (k->ev_head + 1) % KA_MAXEV; k->ev_n--; k->dropped++; }
    k->ev[(k->ev_head + k->ev_n) % KA_MAXEV] = *e;
    k->ev_n++;
}

/* Steered response power over the azimuth grid from accumulated PHAT cross spectra
 * R_ij(b) = conj(X_i) X_j / |.|, bins [b0, b1) of an n-point FFT; frames = number of spectra summed. */
static int srp(const ka_t *k, double re[][CB], double im[][CB], int b0, int b1, int n, int frames,
               float *az, float *coh) {
    if (frames <= 0 || b1 <= b0) return 0;
    double best = -1e300, sc[GRID];
    int bi = 0;
    for (int g = 0; g < GRID; g++) {
        double s = sin((g - 90) * M_PI / 180), tot = 0;
        for (int p = 0; p < NPAIR; p++) {
            /* tau (samples) = t_j - t_i, t_c = -x_c sin(theta) / c */
            double tau = (k->mic_x[k->pi[p]] - k->mic_x[k->pj[p]]) * s / C_SOUND * k->rate;
            double ph = 2 * M_PI * tau / n;
            double cr = cos(ph * b0), ci = sin(ph * b0), dr = cos(ph), di = sin(ph);
            const double *r = re[p], *q = im[p];
            for (int b = b0; b < b1; b++) {
                tot += r[b] * cr - q[b] * ci;  /* Re(R e^{j b ph}) */
                double t = cr * dr - ci * di;
                ci = cr * di + ci * dr;
                cr = t;
            }
        }
        sc[g] = tot;
        if (tot > best) { best = tot; bi = g; }
    }
    double a = bi - 90;
    if (bi > 0 && bi < GRID - 1) {
        double y0 = sc[bi - 1], y1 = sc[bi], y2 = sc[bi + 1], den = y0 - 2 * y1 + y2;
        if (den < 0) a += 0.5 * (y0 - y2) / den;
    }
    *az = (float)a;
    *coh = (float)(best / ((double)NPAIR * (b1 - b0) * frames));
    return 1;
}

/* Adds the PHAT cross spectra of 4 channel spectra into acc (bins [b0, b1)). */
static void add_phat(const ka_t *k, float xr[][CW_FFT], float xi[][CW_FFT], int b0, int b1,
                     double ar[][CB], double ai[][CB]) {
    for (int p = 0; p < NPAIR; p++) {
        const float *ir = xr[k->pi[p]], *ii = xi[k->pi[p]], *jr = xr[k->pj[p]], *ji = xi[k->pj[p]];
        for (int b = b0; b < b1; b++) {
            double r = ir[b] * jr[b] + ii[b] * ji[b];  /* conj(Xi) Xj */
            double q = ir[b] * ji[b] - ii[b] * jr[b];
            double m = sqrt(r * r + q * q);
            if (m > 1e-20) { ar[p][b] += r / m; ai[p][b] += q / m; }
        }
    }
}

static float smp(const ka_t *k, int c, int64_t p) { return k->ring[c][p & MASK]; }
static float mono_at(const ka_t *k, int64_t p) { return k->mono[p & MASK]; }
static int in_ring(const ka_t *k, int64_t p) { return p >= 0 && p < k->pos && p > k->pos - KA_RING; }

/* Direction of [start, start+len) by 256-sample Hann frames whose level is over the floor. */
static int doa_range(ka_t *k, int64_t start, int len, float *az, float *coh) {
    static float xr[KA_CH][CW_FFT], xi[KA_CH][CW_FFT];
    static double ar[NPAIR][CB], ai[NPAIR][CB];
    memset(ar, 0, sizeof ar); memset(ai, 0, sizeof ai);
    int frames = 0, b0 = 5, b1 = 97; /* 300..6000 Hz at 16 kHz */
    for (int64_t f = start; f + KA_HOP <= start + len; f += KA_HOP / 2) {
        if (!in_ring(k, f) || !in_ring(k, f + KA_HOP - 1)) continue;
        double e = 0;
        for (int i = 0; i < KA_HOP; i++) { float v = mono_at(k, f + i); e += v * v; }
        if (db10(e / KA_HOP) < k->floor_db + 6) continue;
        for (int c = 0; c < KA_CH; c++) {
            for (int i = 0; i < KA_HOP; i++) {
                float w = 0.5f - 0.5f * cosf(2 * (float)M_PI * i / KA_HOP);
                xr[c][i] = smp(k, c, f + i) * w; xi[c][i] = 0;
            }
            fft(xr[c], xi[c], KA_HOP);
        }
        add_phat(k, xr, xi, b0, b1, ar, ai);
        frames++;
    }
    return srp(k, ar, ai, b0, b1, KA_HOP, frames, az, coh);
}

/* ---- per hop: level, floor, flatness, voice ------------------------------------------------ */

static void voice_frame_dir(ka_t *k, int64_t f) {
    static float xr[KA_CH][CW_FFT], xi[KA_CH][CW_FFT];
    for (int c = 0; c < KA_CH; c++) {
        for (int i = 0; i < KA_HOP; i++) {
            float w = 0.5f - 0.5f * cosf(2 * (float)M_PI * i / KA_HOP);
            xr[c][i] = smp(k, c, f + i) * w; xi[c][i] = 0;
        }
        fft(xr[c], xi[c], KA_HOP);
    }
    add_phat(k, xr, xi, 5, 55, k->vacc_re, k->vacc_im);
    k->vacc_n++;
}

/* Syllable dips on a 48 ms smoothed, floor-clamped envelope: a fall of >= 8 dB followed by a rise
 * of >= 8 dB. Speech has one every 120-330 ms in both the speech band and the full-band level; a
 * tone's attack is only a rise, and a chord's beating (aliased by 16 ms frames) moves the speech
 * band but hardly the full-band level. */
static int count_dips(const float *h, int n, float fl) {
    int dips = 0, falling = 0;
    float hi = -1e9f, lo = 1e9f;
    for (int i = 2; i < n; i++) {
        float a = h[i - 2] > fl ? h[i - 2] : fl, b = h[i - 1] > fl ? h[i - 1] : fl, c = h[i] > fl ? h[i] : fl;
        float m = (a + b + c) / 3;
        if (!falling) {
            if (m > hi) hi = m;
            if (hi - m >= VAD_DIP) { falling = 1; lo = m; }
        } else {
            if (m < lo) lo = m;
            if (m - lo >= VAD_DIP) { dips++; falling = 0; hi = m; }
        }
    }
    return dips;
}

static int src_count(const ka_t *k, const ka_event *e, float deg);

static void hop(ka_t *k) {
    static float re[KA_HOP], im[KA_HOP];
    int64_t f = k->pos - KA_HOP;
    double e = 0;
    for (int i = 0; i < KA_HOP; i++) {
        float v = mono_at(k, f + i);
        e += (double)v * v;
        re[i] = v * (0.5f - 0.5f * cosf(2 * (float)M_PI * i / KA_HOP));
        im[i] = 0;
    }
    fft(re, im, KA_HOP);
    double band = 0, lsum = 0;
    int nb = 0;
    for (int b = 5; b < 55; b++) { /* 312..3437 Hz */
        double p = (double)re[b] * re[b] + (double)im[b] * im[b] + 1e-20;
        band += p; lsum += log(p); nb++;
    }
    k->level_db = db10(e / KA_HOP);
    k->band_db = db10(band / (KA_HOP * 0.375 * KA_HOP));
    k->flat = (float)(exp(lsum / nb) / (band / nb));
    /* Digital silence (zero-filled hops at stream start or after a dropped packet, < -110 dB) says
     * nothing about the room: it would pull the floor 50 dB down for a minute (seen on p1). */
    int real = k->level_db > -110;
    if (real && !k->have_floor) { k->floor_db = k->level_db; k->floor_band_db = k->band_db; k->have_floor = 1; }
    /* minimum statistics: fall fast, rise ~1.2 dB/s (~6 dB/s while > 20 dB above, to recover) */
    if (real && k->have_floor) {
        float up = k->level_db > k->floor_db + 20 ? 0.1f : 0.02f;
        if (k->level_db < k->floor_db) k->floor_db += 0.3f * (k->level_db - k->floor_db); else k->floor_db += up;
        up = k->band_db > k->floor_band_db + 20 ? 0.1f : 0.02f;
        if (k->band_db < k->floor_band_db) k->floor_band_db += 0.3f * (k->band_db - k->floor_band_db); else k->floor_band_db += up;
    }
    if (k->floor_db < -130) k->floor_db = -130;
    if (k->floor_band_db < -130) k->floor_band_db = -130;

    int voiced = k->band_db > k->floor_band_db + VAD_OVER && k->flat < VAD_FLAT;
    k->voiced_bits = (k->voiced_bits << 1) | (uint32_t)voiced;
    if (k->hist_n < 32) { k->level_hist[k->hist_n] = k->level_db; k->band_hist[k->hist_n++] = k->band_db; }
    else {
        memmove(k->band_hist, k->band_hist + 1, 31 * sizeof(float)); k->band_hist[31] = k->band_db;
        memmove(k->level_hist, k->level_hist + 1, 31 * sizeof(float)); k->level_hist[31] = k->level_db;
    }
    /* syllable modulation: median hop-to-hop change of the speech band level between voiced hops
     * over the last 0.5 s. Steady tones stay near 0 dB even right after they start (one or two big
     * steps), speech moves several dB per 16 ms hop. */
    float dif[32];
    int npair = 0;
    for (int i = 1; i < k->hist_n; i++) {
        int age = k->hist_n - 1 - i;
        if (!((k->voiced_bits >> age) & 1) || !((k->voiced_bits >> (age + 1)) & 1)) continue;
        float d = fabsf(k->band_hist[i] - k->band_hist[i - 1]);
        int j = npair++;
        for (; j > 0 && dif[j - 1] > d; j--) dif[j] = dif[j - 1];
        dif[j] = d;
    }
    double sd = npair >= 6 ? dif[npair / 2] : 0;
    /* syllable dips: on a 48 ms smoothed envelope (floor-clamped), a fall of >= 8 dB followed by a
     * rise of >= 8 dB. Speech has one every 120-330 ms; a tone's attack is only a rise and the
     * frame-rate jitter of a chord (beating aliased by 16 ms frames) stays below 8 dB once smoothed. */
    int dips = count_dips(k->band_hist, k->hist_n, k->floor_band_db);
    int ldips = count_dips(k->level_hist, k->hist_n, k->floor_db);

    int recent = __builtin_popcount(k->voiced_bits & 0xff);
    k->d_sd = (float)sd; k->d_voiced = voiced; k->d_recent = recent; k->d_dips = dips; k->d_ldips = ldips;
    ka_event ev;
    memset(&ev, 0, sizeof ev);
    ev.pos = k->pos;
    ev.level_db = k->band_db;
    ev.above_floor_db = k->band_db - k->floor_band_db;
    ev.az_deg = NAN;
    ev.flatness = k->flat;
    if (!k->voice) {
        if (recent >= 5 && sd >= 1.0 && dips >= 1 && ldips >= 1) {
            k->voice = 1;
            k->voice_last = k->voice_emit = k->pos;
            memset(k->vacc_re, 0, sizeof k->vacc_re); memset(k->vacc_im, 0, sizeof k->vacc_im);
            k->vacc_n = 0; k->vacc_hops = 0;
            ev.kind = KA_EV_VOICE_START;
            emit(k, &ev);
        }
    }
    if (k->voice) {
        k->vacc_hops++;
        if (voiced) { k->voice_last = k->pos; voice_frame_dir(k, f); }
        if (k->pos - k->voice_last > (int64_t)k->rate * VAD_HANG / 1000) {
            k->voice = 0;
            ev.kind = KA_EV_VOICE_END;
            emit(k, &ev);
        } else if (k->pos - k->voice_emit >= k->rate / 5 && k->vacc_n >= 4) {
            ev.kind = KA_EV_VOICE;
            ev.score = (float)k->vacc_n / (k->vacc_hops > 0 ? k->vacc_hops : 1);
            if (!srp(k, k->vacc_re, k->vacc_im, 5, 55, KA_HOP, k->vacc_n,
                     &ev.az_deg, &ev.coherence) || ev.coherence < 0.15f) {
                ev.flags |= KA_F_NO_DIR;
            }
            /* Instrumental music and TV speech pass the VAD (p1 2026-10-17: 10-16 s of "voice" in 25 s)
             * but come from a direction that also fires many onsets. Still a VOICE (a person can talk
             * next to the TV), flagged so consumers can ignore it. */
            if (src_count(k, &ev, VSRC_DEG) >= VSRC_N) ev.flags |= KA_F_SOURCE;
            emit(k, &ev);
            k->voice_emit = k->pos;
            memset(k->vacc_re, 0, sizeof k->vacc_re); memset(k->vacc_im, 0, sizeof k->vacc_im);
            k->vacc_n = 0; k->vacc_hops = 0;
        }
    }
}

/* ---- onsets: clap shape + direction of the direct sound -------------------------------------- */

#define ENV_MS 16                    /* 1 ms envelope blocks at 16 kHz */

static double env_block(const ka_t *k, int64_t p) {
    double e = 0;
    for (int i = 0; i < ENV_MS; i++) { float v = mono_at(k, p + i); e += (double)v * v; }
    return e / ENV_MS;
}

/* 8 ms mean power starting at p: smooth enough that low tones (zero crossings) don't fake a decay. */
static double env8(const ka_t *k, int64_t p) {
    double e = 0;
    for (int i = 0; i < 8; i++) e += env_block(k, p + i * ENV_MS);
    return e / 8;
}

static float clampf(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }

/* Stage 0: needs pos+30 ms. Returns 0 to drop the onset. */
static int onset_stage0(ka_t *k, pend_t *o) {
    int ms = k->rate / 1000;
    int64_t s0 = o->pos - 80 * ms, s1 = o->pos + 30 * ms;
    if (!in_ring(k, s0)) return 0;
    double pre = 0;
    for (int64_t p = s0; p < s0 + 30 * ms; p += ENV_MS) pre += env_block(k, p);
    pre /= 30;
    double pk = 0;
    int64_t pkp = o->pos;
    for (int64_t p = o->pos - 30 * ms; p < s1; p += ENV_MS) {
        double e = env_block(k, p);
        if (e > pk) { pk = e; pkp = p; }
    }
    /* attack start: first block over pre + 6 dB walking back from the peak */
    int64_t a = pkp;
    double thr = (pre > 1e-14 ? pre : 1e-14) * 3.98;
    while (a - ENV_MS >= o->pos - 50 * ms && env_block(k, a - ENV_MS) > thr) a -= ENV_MS;
    ka_event *ev = &o->ev;
    memset(ev, 0, sizeof *ev);
    ev->kind = KA_EV_ONSET;
    ev->pos = a;
    ev->attack_ms = (float)(pkp - a) / ms + 1;
    ev->above_floor_db = db10(pk) - k->floor_db;
    o->pk = (int)(pkp - a);
    {
        double bg = 0;
        int nb = 0;
        for (int64_t p = a - 70 * ms; p < a - 10 * ms; p += ENV_MS) if (in_ring(k, p)) { bg += env_block(k, p); nb++; }
        bg = nb ? bg / nb : 0;
        ev->rise_db = db10(pk) - db10(bg > 1e-14 ? bg : 1e-14);
    }
    if (a - k->last_onset < 50 * ms) return 0;   /* the same sound twice */
    if (ev->above_floor_db < 12) return 0;

    /* direct-sound window */
    static float xr[KA_CH][CW_FFT], xi[KA_CH][CW_FFT];
    static double ar[NPAIR][CB], ai[NPAIR][CB];
    int64_t w0 = a - CW_PRE;
    float peak = 0;
    double me = 0;
    for (int c = 0; c < KA_CH; c++) {
        for (int i = 0; i < CW_FFT; i++) {
            float v = 0;
            if (i < CW_LEN) {
                v = smp(k, c, w0 + i);
                float av = fabsf(v);
                if (av > peak) peak = av;
                /* short raised-cosine edges (2 ms) */
                float w = 1;
                if (i < 32) w = 0.5f - 0.5f * cosf((float)M_PI * i / 32);
                else if (i >= CW_LEN - 32) w = 0.5f - 0.5f * cosf((float)M_PI * (CW_LEN - 1 - i) / 32);
                v *= w;
            }
            xr[c][i] = v; xi[c][i] = 0;
        }
        fft(xr[c], xi[c], CW_FFT);
    }
    for (int i = 0; i < CW_LEN; i++) { float v = mono_at(k, w0 + i); me += (double)v * v; }
    ev->level_db = db10(me / CW_LEN);
    ev->peak_dbfs = peak > 0 ? 20 * log10f(peak) : -140;
    if (peak >= 0.98f) ev->flags |= KA_F_CLIPPED;
    /* flatness 1..7 kHz of the summed power */
    int b0 = 32, b1 = 224;
    double ps = 0, ls = 0;
    for (int b = b0; b < b1; b++) {
        double p = 1e-20;
        for (int c = 0; c < KA_CH; c++) p += (double)xr[c][b] * xr[c][b] + (double)xi[c][b] * xi[c][b];
        ps += p; ls += log(p);
    }
    ev->flatness = (float)(exp(ls / (b1 - b0)) / (ps / (b1 - b0)));
    /* share of the power above 1 kHz: claps are bright, knocks and thuds are dull */
    double lo = 0;
    for (int b = 1; b < b0; b++)
        for (int c = 0; c < KA_CH; c++) lo += (double)xr[c][b] * xr[c][b] + (double)xi[c][b] * xi[c][b];
    float hf = (float)(ps / (ps + lo + 1e-20));
    memset(ar, 0, sizeof ar); memset(ai, 0, sizeof ai);
    add_phat(k, xr, xi, b0, b1, ar, ai);
    if (!srp(k, ar, ai, b0, b1, CW_FFT, 1, &ev->az_deg, &ev->coherence) || ev->coherence < 0.2f) {
        ev->flags |= KA_F_NO_DIR;
    }
    /* Level over the floor and rise over the 60 ms before the attack. Loudspeaker drum hits and
     * plosives (music, TV, 2026-10-17 p1 recordings) reach 12-21 dB over the floor but rise < 15 dB
     * out of their own sound; claps at 1.5 m: 21-46 dB over the floor, isolated ones rise 16-45. */
    float sa = clampf((15 - ev->attack_ms) / 10), sf = clampf((ev->flatness - 0.1f) / 0.3f),
          sj = clampf((ev->above_floor_db - 16) / 8), sh = clampf((hf - 0.3f) / 0.3f),
          sr = clampf((ev->rise_db - 8) / 10);
    ev->score = powf(sa * sf * sj * sh * sr, 0.2f);
    k->last_onset = a;
    emit(k, ev);
    return 1;
}

static void src_add(ka_t *k, const ka_event *e) {
    if (e->flags & KA_F_NO_DIR || isnan(e->az_deg)) return;
    k->src[k->src_head].pos = e->pos;
    k->src[k->src_head].az = e->az_deg;
    k->src_head = (k->src_head + 1) % NSRC;
    if (k->src_n < NSRC) k->src_n++;
}

/* Onsets (claps included) from about the same direction in the last SRC_S seconds. */
static int src_count(const ka_t *k, const ka_event *e, float deg) {
    if (e->flags & KA_F_NO_DIR || isnan(e->az_deg)) return 0;
    int n = 0;
    for (int i = 0; i < k->src_n; i++)
        if (e->pos - k->src[i].pos < (int64_t)SRC_S * k->rate && fabsf(k->src[i].az - e->az_deg) <= deg) n++;
    return n;
}

/* Stage 1: needs attack + 160 ms. Decay = from the peak until the 8 ms envelope falls 6 dB. A clap's
 * direct sound collapses within ~60 ms, while the room's reverb tail takes ~200 ms more to fall 15 dB
 * (p1, 2026-10-16 recordings), so only the first 6 dB tell a clap from a sustained sound. */
static void onset_stage1(ka_t *k, pend_t *o) {
    int ms = k->rate / 1000;
    ka_event *ev = &o->ev;
    int64_t p0 = ev->pos + o->pk;
    double pk = 0;
    for (int64_t p = ev->pos; p <= p0; p += ENV_MS) { double e = env8(k, p); if (e > pk) pk = e; }
    float decay = 150;
    for (int64_t p = p0; p + 8 * ENV_MS <= ev->pos + 160 * ms; p += ENV_MS) {
        if (env8(k, p) < pk * 0.251) { decay = (float)(p - p0) / ms; break; }
    }
    ev->decay_ms = decay;
    float sd = clampf((150 - decay) / 75);
    float s = powf(ev->score, 5) * sd;
    ev->score = s > 0 ? powf(s, 1 / 6.f) : 0;
    /* Loudspeaker memory: drum hits and plosives from a TV or music speaker look like claps one by
     * one, but come with many other onsets from the same direction (p1 2026-10-17: 30-50 per 15 s
     * from +5 and +17 deg). There a clap must stand out clearly. A clap command is 1-3 claps; a
     * person clapping on and on from one spot is treated like a speaker too (bursts stay ONSETs). */
    if (ev->score >= 0.5f && src_count(k, ev, SRC_DEG) >= SRC_N && ev->above_floor_db < 28 && ev->rise_db < 25) {
        ev->flags |= KA_F_SOURCE;
        ev->score = 0.49f;
    }
    if (ev->score >= 0.5f) {
        ev->kind = KA_EV_CLAP;
        emit(k, ev);
    } else {
        k->onsets_rejected++;
    }
    src_add(k, ev);
}

static void run_pending(ka_t *k) {
    int ms = k->rate / 1000;
    for (int i = 0; i < k->npend;) {
        pend_t *o = &k->pend[i];
        int drop = 0;
        if (o->stage == 0 && k->pos >= o->pos + 30 * ms + ENV_MS) {
            if (onset_stage0(k, o)) o->stage = 1; else { drop = 1; k->onsets_rejected++; }
        }
        if (!drop && o->stage == 1 && k->pos >= o->ev.pos + 160 * ms + 2 * ENV_MS) {
            onset_stage1(k, o);
            drop = 1;
        }
        if (!drop && o->pos < k->pos - KA_RING / 2) drop = 1;
        if (drop) { k->pend[i] = k->pend[--k->npend]; continue; }
        i++;
    }
}

/* ---- API ------------------------------------------------------------------------------------- */

ka_t *ka_new(int rate, const double mic_x[KA_CH]) {
    ka_t *k = calloc(1, sizeof *k);
    if (!k) return NULL;
    k->rate = rate;
    memcpy(k->mic_x, mic_x, sizeof k->mic_x);
    int p = 0;
    for (int i = 0; i < KA_CH; i++)
        for (int j = i + 1; j < KA_CH; j++) { k->pi[p] = i; k->pj[p] = j; p++; }
    ka_reset(k);
    return k;
}

void ka_free(ka_t *k) { free(k); }

void ka_reset(ka_t *k) {
    memset(k->ring, 0, sizeof k->ring);
    memset(k->mono, 0, sizeof k->mono);
    k->pos = k->mono_read = 0;
    k->have_floor = 0;
    k->hist_n = 0;
    k->voiced_bits = 0;
    k->voice = 0;
    k->npend = 0;
    k->last_onset = -1000000;
    k->src_n = k->src_head = 0;
    k->ev_head = k->ev_n = 0;
    k->onsets_in = k->onsets_rejected = k->dropped = 0;
    k->busy_ms = 0;
    k->level_db = k->band_db = k->floor_db = k->floor_band_db = -140;
    k->flat = 1;
}

static void push_one(ka_t *k, const float v[KA_CH]) {
    int i = (int)(k->pos & MASK);
    float m = 0;
    for (int c = 0; c < KA_CH; c++) { k->ring[c][i] = v[c]; m += v[c]; }
    k->mono[i] = m * 0.25f;
    k->pos++;
    if ((k->pos % KA_HOP) == 0) hop(k);
}

void ka_push_i32(ka_t *k, const int32_t *const m[KA_CH], int n) {
    double t0 = now_ms();
    const float s = 1.0f / 2147483648.0f;
    for (int i = 0; i < n; i++) {
        float v[KA_CH];
        for (int c = 0; c < KA_CH; c++) v[c] = m[c][i] * s;
        push_one(k, v);
    }
    run_pending(k);
    k->busy_ms += now_ms() - t0;
}

void ka_push_f(ka_t *k, const float *const m[KA_CH], int n) {
    double t0 = now_ms();
    for (int i = 0; i < n; i++) {
        float v[KA_CH];
        for (int c = 0; c < KA_CH; c++) v[c] = m[c][i];
        push_one(k, v);
    }
    run_pending(k);
    k->busy_ms += now_ms() - t0;
}

int ka_pull_mono(ka_t *k, float *out, int max, int64_t *start) {
    if (k->pos - k->mono_read > KA_RING - KA_HOP) { k->mono_read = k->pos - (KA_RING - KA_HOP); k->dropped++; }
    *start = k->mono_read;
    int n = 0;
    while (n < max && k->mono_read < k->pos) out[n++] = mono_at(k, k->mono_read++);
    return n;
}

void ka_onset(ka_t *k, int64_t pos, float strength) {
    k->onsets_in++;
    if (k->npend == MAXPEND) { k->dropped++; return; }
    pend_t *o = &k->pend[k->npend++];
    memset(o, 0, sizeof *o);
    o->pos = pos;
    o->strength = strength;
    run_pending(k);
}

int ka_doa(ka_t *k, int64_t start, int len, float *az, float *coh) {
    double t0 = now_ms();
    int r = doa_range(k, start, len, az, coh);
    k->busy_ms += now_ms() - t0;
    return r;
}

int ka_events(ka_t *k, ka_event *out, int max) {
    int n = 0;
    while (n < max && k->ev_n > 0) {
        out[n++] = k->ev[k->ev_head];
        k->ev_head = (k->ev_head + 1) % KA_MAXEV;
        k->ev_n--;
    }
    return n;
}

void ka_get_state(const ka_t *k, ka_state *s) {
    s->level_db = k->level_db;
    s->floor_db = k->floor_db;
    s->band_db = k->band_db;
    s->flatness = k->flat;
    s->voice = k->voice;
    s->pos = k->pos;
    s->onsets_in = k->onsets_in;
    s->onsets_rejected = k->onsets_rejected;
    s->dropped = k->dropped;
    s->busy_ms = k->busy_ms;
    s->floor_band_db = k->floor_band_db;
    s->vad_sd = k->d_sd;
    s->vad_voiced = k->d_voiced; s->vad_recent = k->d_recent; s->vad_dips = k->d_dips; s->vad_ldips = k->d_ldips;
}
