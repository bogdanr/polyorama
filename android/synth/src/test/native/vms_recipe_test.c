/* VMS-1 engine spike (plan 2026-11-11 vms-1 v1, M0): locks the voice recipes of vms_recipes.h.
 * Offline, through pse.c + the vendored AMY exactly as the app drives them (pse_send/pse_send_at,
 * pse_render). Every claim printed here is measured on the rendered audio.
 *   run.sh vms          all checks
 *   run.sh vms cost     only the 30 s cost run
 */
#include "pse.h"
#include "amy.h"
#include "vms_recipes.h"
#include <fcntl.h>
#include <math.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define SR AMY_SAMPLE_RATE
#define MS(ms) ((int)((double)(ms) * SR / 1000.0))

extern void (*amy_journey_observer)(uint16_t, uint8_t, const SAMPLE *, uint16_t);
extern uint16_t *voice_to_base_osc;

static int fails, checks;
#define CHECK(c, ...) do { checks++; if (!(c)) { fails++; printf("  FAIL: " __VA_ARGS__); printf("\n"); } } while (0)

/* ---- engine ------------------------------------------------------------------------------ */

static char err_path[600];
static int err_saved = -1;
static void err_begin(void) {
    fflush(stderr);
    err_saved = dup(2);
    int fd = open(err_path, O_CREAT | O_TRUNC | O_WRONLY, 0600);
    dup2(fd, 2);
    close(fd);
}
/* Returns what AMY wrote to stderr since err_begin (parse errors, ignored commands, warnings). */
static const char *err_end(void) {
    static char text[4096];
    fflush(stderr);
    dup2(err_saved, 2);
    close(err_saved);
    FILE *f = fopen(err_path, "r");
    size_t n = f ? fread(text, 1, sizeof text - 1, f) : 0;
    if (f) fclose(f);
    text[n] = 0;
    return text;
}

static void start(void) { /* the app's defaults (Synth.Config), offline output */
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE;
    /* For sanitizer runs: AMY's default drum-kit patch reads one byte past its string (parse.c,
     * midi_mapping_from_message), which stops AddressSanitizer before the VMS code is reached. */
    if (getenv("VMS_NO_DEFAULT_SYNTHS")) c.default_synths = 0;
    if (pse_start(&c) != 0) { printf("start failed: %s\n", pse_last_error()); exit(2); }
}

static void send(const char *fmt, ...) {
    char m[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(m, sizeof m, fmt, ap);
    va_end(ap);
    if (pse_send_at(pse_clock_ms(), m) != 0) { fails++; printf("  FAIL: queue full for %s\n", m); }
}
static void send_in(int ms, const char *fmt, ...) {
    char m[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(m, sizeof m, fmt, ap);
    va_end(ap);
    if (pse_send_at(pse_clock_ms() + (uint64_t)ms, m) != 0) { fails++; printf("  FAIL: queue full for %s\n", m); }
}

#define MAXF (SR * 8)
static int16_t pcm16[1024 * 2];
static float A[MAXF], B[MAXF], C[MAXF];

/* Render frames of the master output as mono float (-1..1); dst may be NULL. */
static void render(float *dst, int frames) {
    for (int done = 0; done < frames;) {
        int n = frames - done > 1024 ? 1024 : frames - done;
        pse_render(pcm16, n);
        if (dst) for (int i = 0; i < n; i++) dst[done + i] = (pcm16[i * 2] + pcm16[i * 2 + 1]) / 65536.0f;
        done += n;
    }
}

static void fx_init(void) {
    for (int bus = VMS_BUS_DRUMS; bus <= VMS_BUS_LEAD; bus++) send(VMS_FX_INIT, bus, bus, bus);
}
static const char *const DRUM_INIT[8] = {VMS_KICK_INIT, VMS_SNARE_INIT, VMS_CHH_INIT, VMS_OHH_INIT,
                                         VMS_LTOM_INIT, VMS_HTOM_INIT, VMS_CLAP_INIT, VMS_PERC_INIT};
static const char *const DRUM_NAME[8] = {"kick", "snare", "closed hat", "open hat", "low tom", "high tom", "clap", "perc"};
static void machines_init(void) {
    fx_init();
    for (int i = 0; i < 8; i++) send("%s", DRUM_INIT[i]);
    send("%s", VMS_BASS_INIT);
    send("%s", VMS_LEAD_INIT);
    render(NULL, MS(50));
}

/* ---- measurements ------------------------------------------------------------------------ */

static double rms(const float *x, int n) {
    double s = 0;
    for (int i = 0; i < n; i++) s += (double)x[i] * x[i];
    return sqrt(s / (n > 0 ? n : 1));
}
static double peak(const float *x, int n) {
    double p = 0;
    for (int i = 0; i < n; i++) if (fabs(x[i]) > p) p = fabs(x[i]);
    return p;
}
static void fft(double *re, double *im, int n) {
    for (int i = 1, j = 0; i < n; i++) {
        int bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
    }
    for (int len = 2; len <= n; len <<= 1) {
        double ang = -2 * M_PI / len;
        for (int i = 0; i < n; i += len)
            for (int k = 0; k < len / 2; k++) {
                double wr = cos(ang * k), wi = sin(ang * k);
                double ur = re[i + k], ui = im[i + k];
                double vr = re[i + k + len / 2] * wr - im[i + k + len / 2] * wi;
                double vi = re[i + k + len / 2] * wi + im[i + k + len / 2] * wr;
                re[i + k] = ur + vr; im[i + k] = ui + vi;
                re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi;
            }
    }
}
/* RMS of the part of x between lo and hi Hz (Hann window over the largest power of two <= n). */
static double band(const float *x, int n, double lo, double hi) {
    static double re[65536], im[65536];
    int N = 1;
    while (N * 2 <= n && N < 65536) N *= 2;
    for (int i = 0; i < N; i++) { re[i] = x[i] * (0.5 - 0.5 * cos(2 * M_PI * i / N)); im[i] = 0; }
    fft(re, im, N);
    double s = 0;
    for (int k = (int)(lo * N / SR); k <= (int)(hi * N / SR) && k < N / 2; k++) s += re[k] * re[k] + im[k] * im[k];
    return sqrt(2 * s / (0.375 * (double)N * N));
}
/* Spectral centroid, Hz. */
static double centroid(const float *x, int n) {
    static double re[65536], im[65536];
    int N = 1;
    while (N * 2 <= n && N < 65536) N *= 2;
    for (int i = 0; i < N; i++) { re[i] = x[i] * (0.5 - 0.5 * cos(2 * M_PI * i / N)); im[i] = 0; }
    fft(re, im, N);
    double s = 0, w = 0;
    for (int k = 1; k < N / 2; k++) { double p = re[k] * re[k] + im[k] * im[k]; s += p; w += p * k * (double)SR / N; }
    return s > 0 ? w / s : 0;
}
/* Fundamental by normalised autocorrelation: the shortest lag within 10 % of the best match. */
static double pitch(const float *x, int n, double fmin, double fmax) {
    int lmin = (int)(SR / fmax), lmax = (int)(SR / fmin);
    if (lmax > n / 2) lmax = n / 2;
    static double r[4096];
    double best = -1;
    for (int l = lmin; l <= lmax && l < 4096; l++) {
        double a = 0, e0 = 0, e1 = 0;
        for (int i = 0; i + l < n; i++) { a += (double)x[i] * x[i + l]; e0 += (double)x[i] * x[i]; e1 += (double)x[i + l] * x[i + l]; }
        r[l] = a / (sqrt(e0 * e1) + 1e-12);
        if (r[l] > best) best = r[l];
    }
    for (int l = lmin + 1; l < lmax && l < 4095; l++)
        if (r[l] >= 0.9 * best && r[l] >= r[l - 1] && r[l] >= r[l + 1]) {
            double d = r[l - 1] - 2 * r[l] + r[l + 1];
            double off = fabs(d) > 1e-12 ? 0.5 * (r[l - 1] - r[l + 1]) / d : 0;
            return SR / (l + off);
        }
    return 0;
}
/* Rising zero crossings (sample positions, interpolated). */
static int crossings(const float *x, int n, double *t, int cap) {
    int c = 0;
    for (int i = 1; i < n && c < cap; i++)
        if (x[i - 1] < 0 && x[i] >= 0) t[c++] = i - 1 + (double)(-x[i - 1]) / (x[i] - x[i - 1] + 1e-20);
    return c;
}
/* Mean frequency from rising zero crossings inside [from, to) samples; 0 if fewer than two. */
static double zc_freq(const float *x, int from, int to) {
    double t[2048];
    int c = crossings(x + from, to - from, t, 2048);
    return c >= 2 ? (c - 1) * (double)SR / (t[c - 1] - t[0]) : 0;
}
/* 5 ms RMS envelope. */
#define HOP (SR / 200)
static int envelope(const float *x, int n, double *e, int cap) {
    int c = 0;
    for (int i = 0; i + HOP <= n && c < cap; i += HOP) e[c++] = rms(x + i, HOP);
    return c;
}
/* ms from the loudest 5 ms until the envelope stays db below it for good. */
static double decay_ms(const float *x, int n, double db) {
    static double e[4096];
    int c = envelope(x, n, e, 4096), pk = 0;
    for (int i = 0; i < c; i++) if (e[i] > e[pk]) pk = i;
    double thr = e[pk] * pow(10, -db / 20);
    int last = pk;
    for (int i = pk; i < c; i++) if (e[i] > thr) last = i;
    return (last - pk + 1) * 5.0;
}
/* Largest sample-to-sample step. */
static double max_step(const float *x, int n) {
    double m = 0;
    for (int i = 1; i < n; i++) if (fabs(x[i] - x[i - 1]) > m) m = fabs(x[i] - x[i - 1]);
    return m;
}

static uint16_t root_osc(int synth_id) {
    uint16_t v[MAX_VOICES_PER_INSTRUMENT];
    return instrument_get_num_voices(synth_id, v) > 0 ? voice_to_base_osc[v[0]] : 0;
}

/* ---- BASS -------------------------------------------------------------------------------- */

static void bass_test(void) {
    printf("BASS (synth 48, bus 5)\n");
    start();
    err_begin();
    fx_init();
    send("%s", VMS_BASS_INIT);
    render(NULL, MS(50));
    send(VMS_BASS_NOTE_ON, 36, 1.0);
    render(A, MS(500));
    send(VMS_BASS_NOTE_OFF);
    render(B, MS(500));
    const char *err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    uint16_t v[MAX_VOICES_PER_INSTRUMENT], root = root_osc(VMS_BASS);
    CHECK(instrument_get_num_voices(VMS_BASS, v) == 1, "voice count");
    CHECK(instrument_get_oscs_per_voice(VMS_BASS) == 5, "oscs per voice %d", instrument_get_oscs_per_voice(VMS_BASS));
    CHECK(instrument_get_bus(VMS_BASS) == VMS_BUS_BASS, "bus %d", instrument_get_bus(VMS_BASS));
    CHECK(synth[root]->wave == SILENT && synth[root]->filter_type == FILTER_LPF24 && synth[root]->bus == VMS_BUS_BASS,
          "root wave %d filter %d bus %d", synth[root]->wave, synth[root]->filter_type, synth[root]->bus);
    CHECK(synth[root + 2]->wave == SAW_UP && synth[root + 3]->wave == PULSE && synth[root + 4]->wave == PULSE, "chain waves");
    printf("  parse clean; note 36 rms %.4f peak %.3f, pitch %.1f Hz (want 65.4); release tail rms %.5f\n",
           rms(A, MS(500)), peak(A, MS(500)), pitch(A + MS(200), MS(200), 40, 200), rms(B + MS(300), MS(200)));
    CHECK(rms(A, MS(500)) > 0.02, "bass is silent (%.5f)", rms(A, MS(500)));
    CHECK(peak(A, MS(500)) < 0.95, "bass clips (%.3f)", peak(A, MS(500)));
    CHECK(fabs(pitch(A + MS(200), MS(200), 40, 200) - 65.41) < 1.0, "bass pitch");
    CHECK(rms(B + MS(300), MS(200)) < 0.001, "bass does not release");

    /* Cutoff and resonance, with the envelope, velocity and key tracking of the filter taken out. */
    double hf[2], pk[2];
    for (int i = 0; i < 2; i++) {
        send("i48v0F%d,0,0,0,0,0R0.7Z", i ? 2500 : 250);
        send(VMS_BASS_NOTE_ON, 36, 1.0);
        render(A, MS(600));
        hf[i] = band(A + MS(250), MS(340), 1500, 12000);
        send(VMS_BASS_NOTE_OFF);
        render(NULL, MS(300));
    }
    printf("  cutoff 250 Hz: energy above 1.5 kHz %.5f; cutoff 2500 Hz: %.5f (x%.1f)\n", hf[0], hf[1], hf[1] / (hf[0] + 1e-9));
    CHECK(hf[1] > 4 * hf[0], "cutoff does not darken the sound");
    double q[4] = {0.7, 2.5, 6, 16};
    double near[4];
    for (int i = 0; i < 4; i++) {
        send("i48v0F800,0,0,0,0,0Z");
        send(VMS_BASS_RESO, q[i]);
        send(VMS_BASS_NOTE_ON, 36, 1.0);
        render(A, MS(600));
        near[i] = band(A + MS(250), MS(340), 680, 920);
        pk[i & 1] = peak(A, MS(600));
        send(VMS_BASS_NOTE_OFF);
        render(NULL, MS(300));
    }
    printf("  resonance at 800 Hz cutoff: energy 680-920 Hz  R0.7 %.4f  R2.5 %.4f  R6 %.4f  R16 %.4f (peak %.3f)\n",
           near[0], near[1], near[2], near[3], pk[1]);
    CHECK(near[1] > 1.3 * near[0] && near[2] > 1.3 * near[1], "resonance does not raise the level near cutoff");

    /* Filter envelope amount: the first 60 ms are brighter than the sustain when EG1 opens the filter. */
    double early[2];
    for (int i = 0; i < 2; i++) {
        send("i48v0F300,0,0,0,0,0R2.5Z");
        send(VMS_BASS_ENV_AMT, i ? 4.0 : 0.0);
        send(VMS_BASS_NOTE_ON, 36, 1.0);
        render(A, MS(600));
        early[i] = band(A + MS(5), MS(60), 1000, 12000);
        send(VMS_BASS_NOTE_OFF);
        render(NULL, MS(300));
    }
    printf("  filter envelope: energy above 1 kHz in the first 60 ms, amount 0: %.5f, amount 4 oct: %.5f\n", early[0], early[1]);
    CHECK(early[1] > 3 * early[0], "filter envelope amount has no effect");

    /* Accent: velocity raises level and brightness. */
    send("i48v0F150,0,2,0,4,0R2.5Z");
    double lvl[2], brt[2];
    for (int i = 0; i < 2; i++) {
        send(VMS_BASS_NOTE_ON, 36, i ? 1.0 : 0.6);
        render(A, MS(600));
        lvl[i] = rms(A, MS(300));
        brt[i] = centroid(A + MS(350), MS(250)); /* the sustain, after the filter envelope */
        send(VMS_BASS_NOTE_OFF);
        render(NULL, MS(300));
    }
    printf("  accent: velocity 0.6 rms %.4f, sustain centroid %.0f Hz (cutoff %.0f Hz); velocity 1.0 rms %.4f, centroid %.0f Hz (cutoff %.0f Hz)\n",
           lvl[0], brt[0], 150 * pow(2, 1.2), lvl[1], brt[1], 150 * pow(2, 2.0));
    CHECK(lvl[1] > 1.3 * lvl[0] && brt[1] > 1.3 * brt[0], "accent is not louder and brighter");

    /* Source mix and octave. */
    send("i48v0F4000,0,0,0,0,0R0.7Z");
    send(VMS_BASS_WAVE, 0.7, 0.0);
    send(VMS_BASS_SUB, 0.0);
    send(VMS_BASS_NOTE_ON, 48, 1.0);
    render(A, MS(400));
    double saw_even = band(A + MS(150), MS(200), 250, 275), saw_f0 = band(A + MS(150), MS(200), 120, 142);
    send(VMS_BASS_WAVE, 0.0, 0.7);
    render(A, MS(400));
    double sq_even = band(A + MS(150), MS(200), 250, 275), sq_f0 = band(A + MS(150), MS(200), 120, 142);
    send(VMS_BASS_SUB, 0.6);
    render(A, MS(400));
    double sub = band(A + MS(150), MS(200), 60, 71);
    send(VMS_BASS_OCTAVE, 880.0, 883.0, 440.0);
    render(A, MS(400));
    double up = pitch(A + MS(150), MS(200), 60, 600);
    send(VMS_BASS_OCTAVE, 440.0, 441.5, 220.0);
    send(VMS_BASS_WAVE, 0.7, 0.5);
    send(VMS_BASS_NOTE_OFF);
    render(NULL, MS(300));
    printf("  wave: saw 2nd harmonic/fundamental %.2f, square %.3f; sub adds %.4f at 65 Hz; octave +1 -> %.1f Hz\n",
           saw_even / saw_f0, sq_even / sq_f0, sub, up);
    CHECK(saw_even / saw_f0 > 0.3 && sq_even / sq_f0 < 0.1, "saw/square crossfade");
    CHECK(sub > 0.01, "sub level");
    CHECK(fabs(up - 130.8) < 2.0, "octave shift (sub at %.1f Hz)", up);

    /* Envelope handles change one stage each. */
    send(VMS_BASS_RELEASE, 600);
    send(VMS_BASS_NOTE_ON, 36, 1.0);
    render(NULL, MS(300));
    send(VMS_BASS_NOTE_OFF);
    render(A, MS(1000));
    double rel_long = decay_ms(A, MS(1000), 30);
    send(VMS_BASS_RELEASE, 90);
    send(VMS_BASS_NOTE_ON, 36, 1.0);
    render(NULL, MS(300));
    send(VMS_BASS_NOTE_OFF);
    render(A, MS(1000));
    double rel_short = decay_ms(A, MS(1000), 30);
    printf("  release handle: 600 ms -> -30 dB after %.0f ms; 90 ms -> %.0f ms; attack/decay/sustain kept (A %d ms, D %d ms, S %.2f)\n",
           rel_long, rel_short, (int)(synth[root]->breakpoint_times[0][0] * 1000 / SR),
           (int)(synth[root]->breakpoint_times[0][1] * 1000 / SR), synth[root]->breakpoint_values[0][1]);
    CHECK(rel_long > 2.5 * rel_short, "release handle");
    CHECK(fabs(synth[root]->breakpoint_values[0][1] - 0.6f) < 1e-3 && synth[root]->breakpoint_times[0][1] == (uint32_t)MS(180),
          "a partial envelope update changed other stages");
    pse_stop();
}

/* How fast a measure of x moves, 40 ms windows every 5 ms between from and to (samples):
 * bright = level of the first difference (a cheap high-pass), else the level itself.
 * Returns the strongest rate below 23 Hz; *swing = largest / smallest value. */
static double mod_rate(const float *x, int from, int to, int bright, double *swing) {
    static double e[512], re[512], im[512];
    int n = 0;
    double mean = 0, lo = 1e9, hi = 0;
    for (int i = from; i + 8 * HOP <= to && n < 512; i += HOP) {
        double s = 0;
        for (int j = 1; j < 8 * HOP; j++) { double d = bright ? x[i + j] - x[i + j - 1] : x[i + j]; s += d * d; }
        e[n] = sqrt(s / (8 * HOP));
        mean += e[n];
        if (e[n] < lo) lo = e[n];
        if (e[n] > hi) hi = e[n];
        n++;
    }
    mean /= n;
    for (int i = 0; i < 512; i++) { re[i] = i < n ? (e[i] - mean) * (0.5 - 0.5 * cos(2 * M_PI * i / n)) : 0; im[i] = 0; }
    fft(re, im, 512);
    int best = 1;
    for (int i = 1; i < 60; i++) if (re[i] * re[i] + im[i] * im[i] > re[best] * re[best] + im[best] * im[best]) best = i;
    if (swing) *swing = hi / (lo + 1e-9);
    return best * 200.0 / 512;
}

static void track(const float *x, int count, double *f) { /* pitch every 20 ms, 40 ms windows */
    for (int i = 0; i < count; i++) f[i] = pitch(x + MS(20 * i), MS(40), 90, 400);
}

static void bass_bright_saw(void) { /* saw only, flat and bright: pitch and level are easy to read */
    for (int bus = VMS_BUS_DRUMS; bus <= VMS_BUS_LEAD; bus++) send(VMS_FX_INIT, bus, bus, bus);
    send("%s", VMS_BASS_INIT);
    send("i48v0F3000,0,0,0,0,0R0.7A2,1,180,1,90,0Z");
    send(VMS_BASS_WAVE, 0.7, 0.0);
    send(VMS_BASS_SUB, 0.0);
    render(NULL, MS(50));
}

static void glide_test(void) {
    printf("BASS glide and slide\n");
    double f[24];
    /* Raw AMY behaviour first: where must "m" be sent, and what does it do. */
    const char *forms[3] = {"no glide", "per oscillator (i48v2m150Z i48v3m150Z i48v4m150Z)", "synth level (i48m150Z)"};
    double mid[3], end[3], frac[3];
    for (int form = 0; form < 3; form++) {
        start();
        err_begin();
        bass_bright_saw();
        send("i48n48l1Z");
        render(A, MS(600));
        if (form == 1) send("i48v2m150Zi48v3m150Zi48v4m150Z");
        if (form == 2) send("i48m150Z");
        send("i48n60l1Z");
        render(A, MS(900));
        const char *err = err_end();
        CHECK(err[0] == 0, "AMY complained: %s", err);
        track(A, 24, f);
        mid[form] = f[2];
        end[form] = pitch(A + MS(800), MS(80), 90, 400);
        frac[form] = log2(pitch(A + MS(130), MS(40), 90, 400) / 130.81);
        printf("  %-52s every 20 ms: %.0f %.0f %.0f %.0f %.0f %.0f %.0f %.0f ... end %.1f Hz\n", forms[form],
               f[0], f[1], f[2], f[3], f[4], f[6], f[8], f[12], end[form]);
        pse_stop();
    }
    CHECK(fabs(mid[0] - 261.6) < 4, "without glide the second note is not at pitch after 40 ms (%.1f)", mid[0]);
    CHECK(mid[1] > 140 && mid[1] < 240, "per-oscillator glide shows no intermediate pitch (%.1f)", mid[1]);
    CHECK(mid[2] > 140 && mid[2] < 240, "synth-level glide shows no intermediate pitch (%.1f)", mid[2]);
    CHECK(fabs(mid[1] - mid[2]) < 1, "the per-oscillator and synth-level forms differ (%.1f vs %.1f)", mid[1], mid[2]);
    CHECK(fabs(end[1] - 261.6) < 4 && fabs(end[2] - 261.6) < 4, "glide does not arrive (%.1f, %.1f)", end[1], end[2]);
    printf("  glide 150 ms: %.0f %% of the octave covered 150 ms after the note (a one-pole smoother gives 63 %%, a ramp 100 %%)\n", 100 * frac[2]);
    CHECK(frac[2] > 0.5 && frac[2] < 0.76, "glide is not a one-pole with time constant = ms (%.2f)", frac[2]);

    /* Glide switched on before an oscillator has ever rendered: it starts from AMY's
     * uninitialised msynth.last_logfreq (amy.c hold_and_modify; reset_modosc never sets it). */
    start();
    bass_bright_saw();
    send("i48m150Z");
    send("i48n48l1Z");
    render(A, MS(600));
    track(A, 12, f);
    printf("  first note with glide already on: %.0f %.0f %.0f %.0f ... %.0f Hz (target 130.8): it glides in from memory AMY never set (here %s)\n",
           f[0], f[1], f[2], f[3], f[11], f[0] > 300 ? "0 = 440 Hz" : "something else");
    pse_stop();

    /* The recipe: slide/tie = glide on + note without velocity; struck note = glide off + note + velocity. */
    start();
    err_begin();
    bass_bright_saw();
    send("i48v0A2,1,180,0.6,90,0Z"); /* the recipe's envelope again: a new attack overshoots the sustain */
    uint16_t root = root_osc(VMS_BASS);
    static double e[400];
    double dip[2], bump[2], after[2];
    for (int retrig = 0; retrig < 2; retrig++) {
        send(VMS_BASS_NOTE_ON, 48, 1.0);
        render(A, MS(500));
        uint32_t gate0 = synth[root]->note_on_clock;
        double sustain = rms(A + MS(400), MS(100));
        if (retrig) send(VMS_BASS_NOTE_ON, 60, 1.0); else send(VMS_BASS_SLIDE, 0, 60);
        render(A, MS(500));
        uint32_t gate1 = synth[root]->note_on_clock;
        int c = envelope(A, MS(150), e, 400);
        dip[retrig] = 1e9; bump[retrig] = 0;
        for (int i = 0; i < c; i++) { if (e[i] < dip[retrig]) dip[retrig] = e[i]; if (e[i] > bump[retrig]) bump[retrig] = e[i]; }
        dip[retrig] /= sustain; bump[retrig] /= sustain;
        after[retrig] = pitch(A + MS(40), MS(40), 90, 400);
        if (!retrig) CHECK(gate1 == gate0, "slide restarted the envelope clock");
        else CHECK(gate1 > gate0, "a note with velocity did not restart the envelope");
        send(VMS_BASS_NOTE_OFF);
        render(B, MS(400));
        CHECK(rms(B + MS(250), MS(150)) < 0.001, "note-off after %s does not release", retrig ? "a struck note" : "a slide");
    }
    printf("  slide, glide 0 (note without velocity): %.1f Hz after 40 ms, level over the next 150 ms stays within %.2f..%.2f of the sustain, envelope clock untouched\n", after[0], dip[0], bump[0]);
    printf("  struck note (note + velocity):           %.1f Hz after 40 ms, level %.2f..%.2f of the sustain (envelope restarts from zero)\n", after[1], dip[1], bump[1]);
    CHECK(fabs(after[0] - 261.6) < 4 && fabs(after[1] - 261.6) < 4, "second note pitch");
    CHECK(dip[0] > 0.85 && bump[0] < 1.15, "slide shows an attack transient (%.2f..%.2f)", dip[0], bump[0]);
    CHECK(bump[1] > 1.3, "a struck note shows no new attack (%.2f..%.2f)", dip[1], bump[1]);
    /* 303 move: struck, slide up with glide, struck again (must jump, glide is off again). */
    send(VMS_BASS_NOTE_ON, 48, 1.0);
    render(NULL, MS(300));
    send(VMS_BASS_SLIDE, 60, 60);
    render(A, MS(500));
    track(A, 20, f);
    send(VMS_BASS_NOTE_ON, 48, 1.0);
    render(B, MS(300));
    send(VMS_BASS_NOTE_OFF);
    render(NULL, MS(300));
    const char *err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    printf("  slide with 60 ms glide, every 20 ms: %.0f %.0f %.0f %.0f %.0f %.0f ... %.0f Hz; next struck note is at %.1f Hz after 40 ms\n",
           f[0], f[1], f[2], f[3], f[4], f[6], f[19], pitch(B + MS(40), MS(40), 90, 400));
    CHECK(f[1] > 140 && f[1] < 250 && fabs(f[19] - 261.6) < 4, "slide does not glide to the note");
    CHECK(fabs(pitch(B + MS(40), MS(40), 90, 400) - 130.8) < 2, "a struck note after a slide still glides");

    /* MOTION: the LFO reaches filter, level and pitch; rate and shape follow. */
    err_begin();
    send("i48v0F400,0,0,0,0,0R2.5Z");
    double sw[4], rate[4];
    send(VMS_BASS_LFO_RATE, 4.0);
    send(VMS_BASS_LFO_FILTER, 1.5);
    send(VMS_BASS_NOTE_ON, 48, 1.0);
    render(A, MS(3000));
    rate[0] = mod_rate(A, MS(400), MS(2960), 1, &sw[0]);
    send(VMS_BASS_LFO_RATE, 6.0);
    send(VMS_BASS_LFO_SHAPE, 1);
    render(A, MS(3000));
    rate[1] = mod_rate(A, MS(400), MS(2960), 1, &sw[1]);
    send(VMS_BASS_LFO_SHAPE, 4);
    send(VMS_BASS_LFO_FILTER, 0.0);
    render(A, MS(3000));
    rate[2] = mod_rate(A, MS(400), MS(2960), 1, &sw[2]);
    send(VMS_BASS_LFO_LEVEL, 0.1);
    render(A, MS(3000));
    rate[3] = mod_rate(A, MS(400), MS(2960), 0, &sw[3]);
    send(VMS_BASS_LFO_LEVEL, 0.0);
    send(VMS_BASS_NOTE_OFF);
    render(NULL, MS(300));
    send("i48v0F3000,0,0,0,0,0R0.7Z");
    send(VMS_BASS_LFO_RATE, 5.0);
    send(VMS_BASS_LFO_PITCH, 0.05, 0.05, 0.05);
    send(VMS_BASS_NOTE_ON, 57, 1.0);
    render(A, MS(1400));
    send(VMS_BASS_NOTE_OFF);
    double pmin = 1e9, pmax = 0;
    for (int i = MS(400); i + MS(40) <= MS(1400); i += MS(10)) {
        double p = pitch(A + i, MS(40), 150, 320);
        if (p > 0 && p < pmin) pmin = p;
        if (p > pmax) pmax = p;
    }
    send(VMS_BASS_LFO_PITCH, 0.0, 0.0, 0.0);
    render(NULL, MS(300));
    err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    printf("  LFO -> filter: 4 Hz triangle moves brightness at %.2f Hz (x%.1f), 6 Hz square at %.2f Hz (x%.1f); depth 0: x%.2f\n",
           rate[0], sw[0], rate[1], sw[1], sw[2]);
    printf("  LFO -> level 0.1: level moves at %.2f Hz (x%.2f; the depth is in units of 60 dB, so 0.1 = +-6 dB = x4); LFO -> pitch 0.05 oct: 220 Hz swings %.1f..%.1f Hz\n", rate[3], sw[3], pmin, pmax);
    CHECK(fabs(rate[0] - 4) < 0.5 && sw[0] > 2 && fabs(rate[1] - 6) < 0.5 && sw[1] > 2, "bass LFO to filter");
    CHECK(sw[2] < 1.3, "bass brightness moves with LFO depth 0 (x%.2f)", sw[2]);
    CHECK(fabs(rate[3] - 6) < 0.5 && sw[3] > 2.5 && sw[3] < 5, "bass LFO to level (x%.2f)", sw[3]);
    CHECK(pmin < 215 && pmin > 205 && pmax > 225 && pmax < 235, "bass LFO to pitch");
    pse_stop();
}

/* ---- DRUMS ------------------------------------------------------------------------------- */

static void hit(int id, double vel, float *dst, int ms) {
    send(VMS_DRUM_HIT, id, vel);
    render(dst, MS(ms));
}

static void drums_test(void) {
    printf("DRUMS (synths 40-47, bus 4)\n");
    start();
    err_begin();
    fx_init();
    for (int i = 0; i < 8; i++) send("%s", DRUM_INIT[i]);
    render(NULL, MS(50));
    double len[8], level[8], cen[8];
    for (int i = 0; i < 8; i++) {
        hit(VMS_KICK + i, 1.0, A, 900);
        len[i] = decay_ms(A, MS(900), 30);
        level[i] = peak(A, MS(900));
        cen[i] = centroid(A, MS(100));
        uint16_t r = root_osc(VMS_KICK + i);
        CHECK(instrument_get_num_voices(VMS_KICK + i, NULL) == 1 && synth[r]->wave == SILENT && synth[r]->bus == VMS_BUS_DRUMS,
              "%s: voices %d root wave %d bus %d", DRUM_NAME[i], instrument_get_num_voices(VMS_KICK + i, NULL), synth[r]->wave, synth[r]->bus);
        printf("  %-10s peak %.3f  -30 dB after %3.0f ms  centroid %5.0f Hz\n", DRUM_NAME[i], level[i], len[i], cen[i]);
        CHECK(level[i] > 0.02, "%s is silent", DRUM_NAME[i]);
        CHECK(level[i] < 0.95, "%s clips", DRUM_NAME[i]);
        CHECK(rms(A + MS(800), MS(100)) < 0.0005, "%s does not end by itself", DRUM_NAME[i]);
    }
    const char *err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    CHECK(len[2] < 0.5 * len[3], "closed hat (%.0f ms) is not shorter than the open hat (%.0f ms)", len[2], len[3]);
    CHECK(len[2] < len[1] && len[1] < len[0], "decay order hat < snare < kick");
    CHECK(cen[2] > 5000 && cen[3] > 5000 && cen[0] < 400, "hats are not bright / kick is not low");

    /* Kick: the pitch falls. */
    hit(VMS_KICK, 1.0, A, 600);
    double t[64];
    int c = crossings(A, MS(200), t, 64);
    printf("  kick cycle by cycle:");
    double first = 0, at60 = 0;
    int falling = 1;
    double prev = 1e9;
    for (int i = 1; i < c; i++) {
        double fr = SR / (t[i] - t[i - 1]), at = t[i] * 1000.0 / SR;
        if (i <= 10) printf(" %.0f", fr);
        if (i == 1) first = fr;
        if (at <= 60) { if (fr > prev * 1.03) falling = 0; prev = fr; }
        if (at > 60 && at60 == 0) at60 = fr;
    }
    printf(" Hz; first cycle %.0f Hz, after 60 ms %.0f Hz\n", first, at60);
    CHECK(c > 6 && falling && first > 2.5 * at60, "kick pitch does not fall over the first 60 ms");
    CHECK(fabs(at60 - 50) < 6, "kick does not settle at 50 Hz (%.0f)", at60);
    /* Tune, Decay, Tone, Level. */
    send(VMS_DRUM_TUNE, VMS_KICK, 80.0);
    hit(VMS_KICK, 1.0, A, 600);
    double tuned = zc_freq(A, MS(80), MS(200));
    send(VMS_DRUM_TUNE, VMS_KICK, 50.0);
    send(VMS_DRUM_DECAY, VMS_KICK, 600);
    hit(VMS_KICK, 1.0, A, 900);
    double longer = decay_ms(A, MS(900), 30);
    send(VMS_DRUM_DECAY, VMS_KICK, 120);
    hit(VMS_KICK, 1.0, A, 900);
    double shorter = decay_ms(A, MS(900), 30);
    send(VMS_DRUM_DECAY, VMS_KICK, 300);
    send(VMS_KICK_TONE, 0.5);
    hit(VMS_KICK, 1.0, A, 600);
    c = crossings(A, MS(200), t, 64);
    double shallow = c > 1 ? SR / (t[1] - t[0]) : 0;
    send(VMS_KICK_TONE, 2.5);
    printf("  kick Tune 80 Hz -> %.1f Hz; Decay 600 ms -> %.0f ms, 120 ms -> %.0f ms; Tone 0.5 oct -> first cycle %.0f Hz (2.5 oct: %.0f)\n",
           tuned, longer, shorter, shallow, first);
    CHECK(fabs(tuned - 80) < 5, "kick Tune");
    CHECK(longer > 1.5 * len[0] && shorter < 0.6 * len[0], "kick Decay");
    CHECK(shallow > 55 && shallow < 0.6 * first, "kick Tone (pitch-drop depth)");
    hit(VMS_KICK, 1.0, A, 600);
    double full = rms(A, MS(300));
    send(VMS_DRUM_LEVEL, VMS_KICK, 0.5);
    hit(VMS_KICK, 1.0, A, 600);
    double half = rms(A, MS(300));
    send(VMS_DRUM_LEVEL, VMS_KICK, 1.0);
    hit(VMS_KICK, 0.6, A, 600);
    double soft = rms(A, MS(300));
    printf("  kick iV0.5 -> x%.3f of full level; velocity 0.6 -> x%.3f\n", half / full, soft / full);
    CHECK(fabs(half / full - 0.5) < 0.03, "iV level (x%.3f)", half / full);
    CHECK(soft / full > 0.3 && soft / full < 0.9, "drum accent (x%.3f)", soft / full);

    /* Snare: body + noise; Tone = noise amount. */
    hit(VMS_SNARE, 1.0, A, 500);
    double body = band(A, MS(170), 150, 320), noise = band(A, MS(170), 3000, 12000);
    send(VMS_SNARE_TONE, 0.0);
    hit(VMS_SNARE, 1.0, A, 500);
    double body0 = band(A, MS(170), 150, 320), noise0 = band(A, MS(170), 3000, 12000);
    send(VMS_SNARE_TONE, 0.9);
    hit(VMS_SNARE, 1.0, A, 500);
    double noise9 = band(A, MS(170), 3000, 12000);
    send(VMS_SNARE_TONE, 0.5);
    printf("  snare body 150-320 Hz %.4f, noise 3-12 kHz %.4f; Tone 0 -> noise %.5f (body %.4f); Tone 0.9 -> noise %.4f\n",
           body, noise, noise0, body0, noise9);
    CHECK(body > 0.01 && noise > 0.003, "snare lacks body or noise");
    CHECK(noise0 < 0.1 * noise && noise9 > 1.4 * noise && body0 > 0.7 * body, "snare Tone");

    /* Hats: Tone = brightness, choke. */
    send(VMS_HAT_TONE, VMS_CHH, 3000.0);
    hit(VMS_CHH, 1.0, A, 300);
    double dark = centroid(A, MS(60));
    send(VMS_HAT_TONE, VMS_CHH, 10000.0);
    hit(VMS_CHH, 1.0, A, 300);
    double bright = centroid(A, MS(60));
    send(VMS_HAT_TONE, VMS_CHH, 7000.0);
    send(VMS_DRUM_HIT, VMS_OHH, 1.0);
    render(A, MS(60));
    send(VMS_DRUM_CHOKE, VMS_OHH);
    render(A + MS(60), MS(540));
    double choked = decay_ms(A, MS(600), 30);
    hit(VMS_OHH, 1.0, A, 600);
    printf("  closed hat Tone 3 kHz -> centroid %.0f Hz, 10 kHz -> %.0f Hz; open hat choked at 60 ms ends after %.0f ms (free: %.0f ms), rings again after the choke: peak %.3f\n",
           dark, bright, choked, len[3], peak(A, MS(600)));
    CHECK(bright > 1.2 * dark, "hat Tone");
    CHECK(choked < 100 && choked < 0.5 * len[3], "open hat choke");
    CHECK(peak(A, MS(600)) > 0.8 * level[3], "open hat is quieter after a choke");

    /* Toms. */
    hit(VMS_LTOM, 1.0, A, 500);
    hit(VMS_HTOM, 1.0, B, 500);
    double lo = zc_freq(A, MS(80), MS(200)), hi = zc_freq(B, MS(80), MS(180));
    send(VMS_DRUM_TUNE, VMS_LTOM, 120.0);
    hit(VMS_LTOM, 1.0, A, 500);
    printf("  toms: low %.0f Hz, high %.0f Hz; low tom Tune 120 -> %.0f Hz\n", lo, hi, zc_freq(A, MS(80), MS(200)));
    CHECK(fabs(lo - 90) < 6 && fabs(hi - 150) < 8 && fabs(zc_freq(A, MS(80), MS(200)) - 120) < 7, "tom pitches");

    /* PCM clap and perc: recorded pitch, Tune, Tone (sample). */
    err_begin();
    hit(VMS_CLAP, 1.0, A, 600);
    double clap_len = decay_ms(A, MS(600), 40), clap_cen = centroid(A, MS(140));
    send(VMS_DRUM_TUNE, VMS_CLAP, 880.0);
    hit(VMS_CLAP, 1.0, A, 600);
    double clap_up = decay_ms(A, MS(600), 40), clap_up_cen = centroid(A, MS(70));
    send(VMS_DRUM_TUNE, VMS_CLAP, 440.0);
    hit(VMS_PERC, 1.0, A, 600);
    double bell = zc_freq(A, MS(10), MS(120));
    send(VMS_PCM_TONE, VMS_PERC, 0);
    hit(VMS_PERC, 1.0, B, 600);
    double maraca_len = decay_ms(B, MS(600), 40), maraca_cen = centroid(B, MS(40));
    send(VMS_PCM_TONE, VMS_PERC, 10);
    hit(VMS_PERC, 1.0, B, 600);
    err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    printf("  clap (PCM 9): %.0f ms long (sample is 137 ms), centroid %.0f Hz; Tune +12 -> %.0f ms, centroid %.0f Hz\n",
           clap_len, clap_cen, clap_up, clap_up_cen);
    printf("  perc (PCM 10 cowbell): %.0f Hz zero-crossing rate; Tone -> PCM 0 maraca: %.0f ms, centroid %.0f Hz; back to cowbell: %.0f Hz\n",
           bell, maraca_len, maraca_cen, zc_freq(B, MS(10), MS(120)));
    CHECK(clap_len > 80 && clap_len < 200, "clap length %.0f ms", clap_len);
    CHECK(clap_up < 0.7 * clap_len, "clap Tune");
    CHECK(maraca_len < 80 && maraca_cen > 2 * bell, "perc Tone (sample switch)");
    CHECK(fabs(zc_freq(B, MS(10), MS(120)) - bell) < 0.05 * bell, "perc sample switch back");
    pse_stop();
}

/* ---- MIX -------------------------------------------------------------------------------- */

/* The app's starting sounds (BassParam defaults, drum Level 0.8) at bus volume [vol]: the bass on A1 with a kick,
 * a snare and a hat struck on it, plain and accented. Returns the highest sample of the master output. */
static double mix_peak(double vol, int accent, double *loud) {
    start();
    machines_init();
    for (int bus = VMS_BUS_DRUMS; bus <= VMS_BUS_BASS; bus++) send(VMS_BUS_LEVEL, bus, vol);
    for (int i = 0; i < 8; i++) send(VMS_DRUM_LEVEL, VMS_KICK + i, 0.8);
    send(VMS_BASS_WAVE, 1.1 * 0.6, 1.1 * 0.4); send(VMS_BASS_SUB, 0.6);
    send(VMS_BASS_CUTOFF, 420.0); send(VMS_BASS_RESO, 1.8); send(VMS_BASS_ENV_AMT, 2.5);
    render(NULL, MS(50));
    double vel = accent ? 1.0 : 0.6, pk = 0, sum = 0; int n = 0;
    for (int beat = 0; beat < 4; beat++) {
        send(VMS_BASS_NOTE_ON, 33 + (beat & 1) * 12, vel);
        send(VMS_DRUM_HIT, VMS_KICK, vel);
        if (beat & 1) send(VMS_DRUM_HIT, VMS_SNARE, vel);
        send(VMS_DRUM_HIT, VMS_CHH, vel);
        render(A, MS(250));
        double p = peak(A, MS(250)); if (p > pk) pk = p;
        double r = rms(A, MS(250)); sum += r * r; n++;
        send(VMS_DRUM_HIT, VMS_CHH, 0.6);
        render(A, MS(250));
        p = peak(A, MS(250)); if (p > pk) pk = p;
        r = rms(A, MS(250)); sum += r * r; n++;
    }
    send("%s", VMS_BASS_NOTE_OFF);
    pse_stop();
    *loud = sqrt(sum / n);
    return pk;
}

static void mix_test(void) {
    printf("MIX (how loud the instrument leaves the engine; 1.0 = full scale)\n");
    static const double vols[] = {1, 3, 4, 5, 6, VMS_MIX};
    double pk = 0, loud = 0, apk = 0, aloud = 0;
    for (unsigned k = 0; k < sizeof vols / sizeof vols[0]; k++) {
        pk = mix_peak(vols[k], 0, &loud); apk = mix_peak(vols[k], 1, &aloud);
        printf("  bus volume %.1f: plain peak %.3f rms %.3f (%.1f dB); accented peak %.3f rms %.3f (%.1f dB)\n",
               vols[k], pk, loud, 20 * log10(loud), apk, aloud, 20 * log10(aloud));
    }
    /* (the last line is the app's own volume) */
    CHECK(pk > 0.35, "the instrument is quiet: plain peak %.3f of full scale", pk);
    CHECK(apk < 0.999, "accented hits reach the hard limit (%.3f)", apk);
}

/* ---- LEAD -------------------------------------------------------------------------------- */

static void lead_test(void) {
    printf("LEAD (synth 49, bus 6)\n");
    start();
    err_begin();
    fx_init();
    send("%s", VMS_LEAD_INIT);
    render(NULL, MS(50));
    uint16_t v[MAX_VOICES_PER_INSTRUMENT], root = root_osc(VMS_LEAD);
    CHECK(instrument_get_num_voices(VMS_LEAD, v) == 4, "voice count %d", instrument_get_num_voices(VMS_LEAD, v));
    CHECK(instrument_get_oscs_per_voice(VMS_LEAD) == 4 && synth[root]->wave == SILENT && synth[root]->bus == VMS_BUS_LEAD, "lead layout");
    int notes[4] = {57, 60, 64, 67};
    double f0[4] = {220.0, 261.63, 329.63, 392.0};
    send(VMS_LEAD_LFO_FILTER, 0.0);
    send(VMS_LEAD_NOTE_ON, notes[0], 0.8);
    render(A, MS(600));
    double one = rms(A + MS(300), MS(300));
    for (int i = 1; i < 4; i++) send(VMS_LEAD_NOTE_ON, notes[i], 0.8);
    render(A, MS(700));
    double four = rms(A + MS(300), MS(400)), absent = band(A + MS(300), MS(400), 285, 300);
    printf("  one note rms %.4f, four notes rms %.4f peak %.3f; fundamentals:", one, four, peak(A, MS(700)));
    for (int i = 0; i < 4; i++) {
        double p = band(A + MS(300), MS(400), f0[i] * 0.975, f0[i] * 1.025);
        printf(" %.0f Hz %.4f", f0[i], p);
        CHECK(p > 8 * absent, "note %d is not sounding (%.5f vs floor %.5f)", notes[i], p, absent);
    }
    printf(" (floor at 292 Hz %.5f)\n", absent);
    CHECK(four > 1.5 * one, "four notes are not louder than one");
    CHECK(peak(A, MS(700)) < 0.95, "lead chord clips");
    int sounding = 0;
    for (int i = 0; i < 4; i++) if (synth[voice_to_base_osc[v[i]]]->status == SYNTH_AUDIBLE) sounding++;
    CHECK(sounding == 4, "%d voices audible", sounding);
    /* Detune: two saws 2.5/440 apart beat. */
    send(VMS_LEAD_ALL_OFF);
    render(B, MS(900));
    CHECK(rms(B + MS(700), MS(200)) < 0.001, "lead all-notes-off leaves sound (%.5f)", rms(B + MS(700), MS(200)));
    /* A fifth note steals the oldest voice. */
    for (int i = 0; i < 4; i++) send(VMS_LEAD_NOTE_ON, notes[i], 0.8);
    render(NULL, MS(300));
    send(VMS_LEAD_NOTE_ON, 72, 0.8);
    render(A, MS(600));
    double stolen = band(A + MS(200), MS(400), 220 * 0.975, 220 * 1.025), fifth = band(A + MS(200), MS(400), 523.25 * 0.985, 523.25 * 1.015);
    printf("  fifth note: 523 Hz %.4f sounds, the oldest (220 Hz) drops to %.5f (voice stolen)\n", fifth, stolen);
    CHECK(fifth > 0.005 && stolen < 0.25 * fifth, "voice stealing");
    for (int i = 1; i < 4; i++) send(VMS_LEAD_NOTE_OFF, notes[i]);
    send(VMS_LEAD_NOTE_OFF, 72);
    render(B, MS(900));
    CHECK(rms(B + MS(700), MS(200)) < 0.001, "lead per-note note-off leaves sound (%.5f)", rms(B + MS(700), MS(200)));

    /* LFO -> filter: brightness moves at the LFO rate (one saw, so nothing else moves it). */
    double rates[2] = {4.0, 7.0}, found[2], depth[3];
    send("i49v3a0Z");
    for (int k = 0; k < 3; k++) {
        send("i49v0F900,0,0,0,0,0R1.5A20,1,250,1,300,0Z");
        send(VMS_LEAD_LFO_RATE, rates[k & 1]);
        send(VMS_LEAD_LFO_FILTER, k < 2 ? 1.5 : 0.0);
        send(VMS_LEAD_NOTE_ON, 45, 0.8);
        render(A, MS(3200));
        send(VMS_LEAD_NOTE_OFF, 45);
        render(NULL, MS(600));
        double r = mod_rate(A, MS(600), MS(3160), 1, &depth[k]);
        if (k < 2) {
            found[k] = r;
            CHECK(fabs(r - rates[k]) < 0.5, "LFO %.0f Hz -> brightness moves at %.2f Hz", rates[k], r);
            CHECK(depth[k] > 2, "LFO to filter depth (x%.2f)", depth[k]);
        }
    }
    send("i49v3a0.5Z");
    printf("  LFO -> filter: 4 Hz LFO moves brightness at %.2f Hz (x%.1f swing), 7 Hz at %.2f Hz (x%.1f); depth 0: x%.2f\n",
           found[0], depth[0], found[1], depth[1], depth[2]);
    CHECK(depth[2] < 1.3, "brightness moves without the LFO (x%.2f)", depth[2]);

    /* LFO -> pitch (one saw, so the zero-crossing rate is the pitch). */
    send("i49v0F900,0,0,0,0,0R0.7Z");
    send("i49v3a0Z");
    send(VMS_LEAD_LFO_RATE, 5.0);
    send(VMS_LEAD_LFO_PITCH, 0.08, 0.08);
    send(VMS_LEAD_NOTE_ON, 57, 0.8);
    render(A, MS(1400));
    send(VMS_LEAD_NOTE_OFF, 57);
    double pmin = 1e9, pmax = 0;
    for (int i = MS(400); i + MS(40) <= MS(1400); i += MS(10)) {
        double p = pitch(A + i, MS(40), 150, 320);
        if (p > 0 && p < pmin) pmin = p;
        if (p > pmax) pmax = p;
    }
    send(VMS_LEAD_LFO_PITCH, 0.0, 0.0);
    send("i49v3a0.5Z");
    render(NULL, MS(600));
    printf("  LFO -> pitch 0.08 oct: 220 Hz note swings %.1f..%.1f Hz (want about %.1f..%.1f)\n", pmin, pmax, 220 * pow(2, -0.08), 220 * pow(2, 0.08));
    CHECK(pmin < 213 && pmax > 227 && pmin > 200 && pmax < 240, "LFO to pitch");
    const char *err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    pse_stop();
}

/* ---- Remaining handles: every other string of vms_recipes.h lands where it should --------- */

static void handles_test(void) {
    printf("HANDLES\n");
    start();
    err_begin();
    machines_init();
    uint16_t v[MAX_VOICES_PER_INSTRUMENT], b = root_osc(VMS_BASS);
    instrument_get_num_voices(VMS_LEAD, v);
    send(VMS_BASS_ATTACK, 50);
    send(VMS_BASS_DECAY, 300);
    send(VMS_BASS_SUSTAIN, 0.4);
    send(VMS_BASS_ENV_DECAY, 400);
    send(VMS_BASS_CUTOFF, 500.0);
    send(VMS_LEAD_WAVE, 1, 1);
    send(VMS_LEAD_OCTAVE, 880.0, 885.0);
    send(VMS_LEAD_ENV_AMT, 2.0);
    send(VMS_LEAD_DECAY, 500);
    send(VMS_LEAD_RESO, 3.0);
    send(VMS_LEAD_CUTOFF, 2000.0);
    send(VMS_LEAD_LFO_LEVEL, 0.1);
    send(VMS_LEAD_LFO_SHAPE, 0);
    send(VMS_LEAD_PAN, 0.2);
    send(VMS_TOM_TONE, VMS_LTOM, 0.3);
    send(VMS_HAT_TUNE, VMS_CHH, 3.0);
    render(NULL, MS(20));
    CHECK(synth[b]->breakpoint_times[0][0] == (uint32_t)MS(50) && synth[b]->breakpoint_times[0][1] == (uint32_t)MS(300) &&
          fabs(synth[b]->breakpoint_values[0][1] - 0.4f) < 1e-3 && synth[b]->breakpoint_times[0][2] == (uint32_t)MS(90) &&
          fabs(synth[b]->breakpoint_values[0][0] - 1.0f) < 1e-3, "bass attack/decay/sustain handles");
    CHECK(synth[b]->breakpoint_times[1][1] == (uint32_t)MS(400) && synth[b]->breakpoint_times[1][0] == (uint32_t)MS(2), "bass filter envelope decay");
    CHECK(fabs(synth[b]->filter_logfreq_coefs[COEF_CONST] - log2f(500.0f / 440.0f)) < 1e-3 && synth[b]->filter_logfreq_coefs[COEF_VEL] == 2.0f &&
          synth[b]->filter_logfreq_coefs[COEF_EG1] == 4.0f && synth[b]->filter_logfreq_coefs[COEF_NOTE] == 0.0f, "bass cutoff handle changed more than the cutoff");
    int ok = 1;
    for (int i = 0; i < 4; i++) { /* a synth-level command reaches all four lead voices */
        uint16_t o = voice_to_base_osc[v[i]];
        ok &= synth[o + 2]->wave == PULSE && synth[o + 3]->wave == PULSE;
        ok &= fabs(synth[o + 2]->logfreq_coefs[COEF_CONST] - 1.0f) < 1e-3 && fabs(synth[o + 3]->logfreq_coefs[COEF_CONST] - log2f(885.0f / 440.0f)) < 1e-3;
        ok &= synth[o + 2]->logfreq_coefs[COEF_NOTE] == 1.0f;
        ok &= fabs(synth[o]->filter_logfreq_coefs[COEF_EG1] - 2.0f) < 1e-3 && fabs(synth[o]->filter_logfreq_coefs[COEF_CONST] - log2f(2000.0f / 440.0f)) < 1e-3;
        ok &= fabs(synth[o]->filter_logfreq_coefs[COEF_NOTE] - 0.5f) < 1e-3;
        ok &= synth[o]->breakpoint_times[0][1] == (uint32_t)MS(500) && fabs(synth[o]->resonance - 3.0f) < 1e-3;
        ok &= fabs(synth[o]->amp_coefs[COEF_MOD0] - 0.1f) < 1e-3 && synth[o + 1]->wave == SINE && fabs(synth[o]->pan_coefs[COEF_CONST] - 0.2f) < 1e-3;
    }
    CHECK(ok, "a lead handle did not reach all four voices");
    CHECK(fabs(synth[root_osc(VMS_LTOM) + 1]->logfreq_coefs[COEF_EG1] - 0.3f) < 1e-3, "tom Tone");
    CHECK(fabs(synth[root_osc(VMS_CHH)]->resonance - 3.0f) < 1e-3, "hat Tune");
    send("i48v0R1e1Z"); /* the trap: a number with an exponent is cut at the 'e', without a word */
    render(NULL, MS(20));
    CHECK(synth[b]->resonance == 1.0f, "AMY now reads exponents (R1e1 -> %.3f): the header's number rule is stale", synth[b]->resonance);
    const char *err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    printf("  bass A/D/S, cutoff and filter-envelope decay, lead wave/octave/envelope amount/decay/resonance/cutoff/LFO level/LFO shape/pan (all 4 voices), tom Tone, hat Tune: stored as sent\n");
    printf("  \"R1e1\" sets resonance 1, not 10, and AMY says nothing: never format a number with an exponent\n");
    pse_stop();

    /* Lead envelope and detune, by ear of the test. One saw, open filter. */
    start();
    err_begin();
    machines_init();
    send("i49v0F6000,0,0,0,0,0R0.7Z");
    send("i49v3a0Z");
    double rise[2], sus[2], rel[2];
    for (int i = 0; i < 2; i++) {
        send(VMS_LEAD_ATTACK, i ? 300 : 20);
        send(VMS_LEAD_SUSTAIN, i ? 0.3 : 0.7);
        send(VMS_LEAD_RELEASE, i ? 1000 : 300);
        send(VMS_LEAD_NOTE_ON, 69, 0.8);
        render(A, MS(1200));
        send(VMS_LEAD_NOTE_OFF, 69);
        render(B, MS(1800));
        rise[i] = rms(A, MS(60)) / peak(A, MS(1200));
        sus[i] = rms(A + MS(1000), MS(200));
        rel[i] = decay_ms(B, MS(1800), 30);
    }
    printf("  lead attack 20 ms -> first 60 ms at %.2f of the peak, 300 ms -> %.2f; sustain 0.7 -> %.4f, 0.3 -> %.4f (x%.2f); release 300 ms -> -30 dB after %.0f ms, 1000 ms -> %.0f ms\n",
           rise[0], rise[1], sus[0], sus[1], sus[1] / sus[0], rel[0], rel[1]);
    CHECK(rise[0] > 2 * rise[1], "lead attack");
    CHECK(sus[1] / sus[0] > 0.3 && sus[1] / sus[0] < 0.6, "lead sustain");
    CHECK(rel[1] > 2 * rel[0], "lead release");
    send(VMS_LEAD_ATTACK, 20);
    send(VMS_LEAD_SUSTAIN, 1.0);
    send(VMS_LEAD_RELEASE, 300);
    send("i49v3a0.5Z");
    double beat[2], sw[2];
    for (int i = 0; i < 2; i++) {
        send(VMS_LEAD_DETUNE, i ? 445.0 : 442.5);
        send(VMS_LEAD_NOTE_ON, 69, 0.8);
        render(A, MS(3400));
        send(VMS_LEAD_NOTE_OFF, 69);
        render(NULL, MS(600));
        beat[i] = mod_rate(A, MS(700), MS(3300), 0, &sw[i]);
    }
    err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);
    printf("  lead detune: A4 with the second saw at 442.5 -> level beats at %.2f Hz (x%.1f), at 445 -> %.2f Hz\n", beat[0], sw[0], beat[1]);
    CHECK(fabs(beat[0] - 2.5) < 0.5 && fabs(beat[1] - 5.0) < 0.5 && sw[0] > 1.3, "the two lead oscillators do not beat at the detune");
    pse_stop();
}

/* ---- Bus effects ------------------------------------------------------------------------- */

/* Times (ms) of envelope peaks that rise above `thr`, at least 60 ms apart. */
static int onsets(const float *x, int n, double thr, double *at, double *lvl, int cap) {
    static double e[4096];
    int c = envelope(x, n, e, 4096), k = 0;
    for (int i = 0; i < c && k < cap; i++) {
        if (e[i] < thr) continue;
        int local = 1;
        for (int j = i - 10; j <= i + 10; j++) if (j >= 0 && j < c && (e[j] > e[i] || (e[j] == e[i] && j < i))) local = 0;
        if (!local) continue;
        at[k] = i * 5.0; lvl[k] = e[i]; k++;
    }
    return k;
}

static void fx_test(void) {
    printf("BUS EFFECTS\n");
    start();
    err_begin();
    /* What the old instrument (InstrumentVoices, buses 4..11) can leave on a bus; VMS_FX_INIT clears it. */
    send("y5V2.5x6,-3,4k0.4,40,0.5,0.5GC1GF1GH8,4GD9GM1h0.4,0.75,0.5,3000M0.5,200,1000,0.6,0.5Z");
    render(NULL, MS(50));
    CHECK(amy_global.bus[VMS_BUS_BASS]->dist.stages == 7 && amy_global.volume[VMS_BUS_BASS] == 2.5f && amy_global.bus[VMS_BUS_BASS]->chorus.level != 0,
          "the dirty-bus setup did not take");
    machines_init();
    {
        bus_state_t *bb = amy_global.bus[VMS_BUS_BASS];
        CHECK(amy_global.volume[VMS_BUS_BASS] == 1.0f && bb->eq.eq[0] == F2S(1.0f) && bb->eq.eq[1] == F2S(1.0f) && bb->eq.eq[2] == F2S(1.0f) &&
              bb->chorus.level == 0 && bb->dist.stages == 0 && bb->reverb.level == 0 && bb->echo.level == 0 &&
              bb->echo.delay_samples == (uint32_t)MS(250), "VMS_FX_INIT leaves the bus dirty (volume %.2f chorus %.3f dist %d reverb %.3f echo %.3f)",
              amy_global.volume[VMS_BUS_BASS], S2F(bb->chorus.level), bb->dist.stages, S2F(bb->reverb.level), S2F(bb->echo.level));
        printf("  VMS_FX_INIT on a bus left with volume 2.5, EQ, chorus, clip+fold+crush, reverb and echo: all neutral again\n");
    }
    /* Drive, after the filter: a dull bass note gains harmonics. */
    send("i48v0F200,0,0,0,0,0R0.7Z");
    send(VMS_BASS_NOTE_ON, 36, 1.0);
    render(A, MS(600));
    send(VMS_BASS_NOTE_OFF);
    render(NULL, MS(300));
    double clean_hi = band(A + MS(250), MS(340), 600, 6000), clean_all = rms(A + MS(250), MS(340));
    double with[2], level[2];
    for (int i = 0; i < 2; i++) {
        send(VMS_DRIVE, VMS_BUS_BASS, i ? 12.0 : 4.0, 1.0);
        send(VMS_BASS_NOTE_ON, 36, 1.0);
        render(A, MS(600));
        send(VMS_BASS_NOTE_OFF);
        render(NULL, MS(300));
        with[i] = band(A + MS(250), MS(340), 600, 6000);
        level[i] = rms(A + MS(250), MS(340));
    }
    send(VMS_DRIVE_OFF, VMS_BUS_BASS);
    send(VMS_BASS_NOTE_ON, 36, 1.0);
    render(A, MS(600));
    send(VMS_BASS_NOTE_OFF);
    render(NULL, MS(300));
    printf("  drive on a 200 Hz-filtered bass: energy 0.6-6 kHz clean %.5f, drive 4 %.5f, drive 12 %.5f; level %.4f -> %.4f -> %.4f; off again %.5f\n",
           clean_hi, with[0], with[1], clean_all, level[0], level[1], band(A + MS(250), MS(340), 600, 6000));
    CHECK(with[0] > 3 * clean_hi && with[1] > 1.5 * with[0], "bus drive adds no harmonics");
    CHECK(fabs(band(A + MS(250), MS(340), 600, 6000) - clean_hi) < 0.2 * clean_hi, "drive off does not restore the clean sound");
    CHECK(amy_global.bus[VMS_BUS_DRUMS]->dist.stages == 0 && amy_global.bus[VMS_BUS_LEAD]->dist.stages == 0, "drive leaked to another bus");
    const char *err = err_end();
    CHECK(err[0] == 0, "AMY complained: %s", err);

    /* Echo: line allocated at init (1300 ms asked), repeats at the set time. */
    delay_line_t *line = amy_global.bus[VMS_BUS_DRUMS]->echo.echo_delay_lines[0];
    CHECK(line != NULL, "VMS_FX_INIT did not allocate the echo line");
    if (line == NULL) { pse_stop(); return; }
    printf("  echo line after VMS_FX_INIT: %d samples = %.0f ms per channel (asked for 1300 ms), level %.2f; a bus nobody configured (7) has a %u-sample default\n",
           line->len, line->len * 1000.0 / SR, S2F(amy_global.bus[VMS_BUS_DRUMS]->echo.level), (unsigned)amy_global.bus[7]->echo.max_delay_samples);
    CHECK(line->len >= MS(1300), "echo line is shorter than 1300 ms");
    CHECK(amy_global.bus[VMS_BUS_DRUMS]->echo.level == 0, "echo is not off after init");
    err_begin();
    send(VMS_ECHO_LEVEL, VMS_BUS_DRUMS, 0.6);
    send(VMS_ECHO_FEEDBACK, VMS_BUS_DRUMS, 0.6);
    int times[4] = {250, 375, 1000, 1300};
    for (int k = 0; k < 4; k++) {
        send(VMS_ECHO_TIME, VMS_BUS_DRUMS, times[k]);
        render(NULL, MS(4000)); /* let the old repeats die */
        hit(VMS_CHH, 1.0, A, 3 * times[k] + 200);
        double at[16], lv[16];
        int c = onsets(A, MS(3 * times[k] + 200), 0.0015, at, lv, 16);
        printf("  echo %4d ms: hits at", times[k]);
        for (int i = 0; i < c; i++) printf(" %.0f ms (%.4f)", at[i], lv[i]);
        printf("\n");
        CHECK(c >= 3, "echo %d ms: %d hits seen", times[k], c);
        if (c >= 3) {
            CHECK(fabs(at[1] - at[0] - times[k]) <= 6 && fabs(at[2] - at[1] - times[k]) <= 6, "echo %d ms spacing %.0f / %.0f", times[k], at[1] - at[0], at[2] - at[1]);
            CHECK(lv[1] < lv[0] && lv[2] < lv[1], "echo repeats do not get quieter");
        }
        CHECK(amy_global.bus[VMS_BUS_DRUMS]->echo.echo_delay_lines[0] == line, "echo line was reallocated on a time change");
    }
    /* Level 0 freezes the line: what was in it comes back when the level is raised again. */
    double ghost[2];
    for (int k = 0; k < 2; k++) {
        send(VMS_ECHO_TIME, VMS_BUS_DRUMS, 1000);
        send(VMS_ECHO_LEVEL, VMS_BUS_DRUMS, 0.6);
        render(NULL, MS(6000));
        hit(VMS_CHH, 1.0, NULL, 100);
        send(VMS_ECHO_LEVEL, VMS_BUS_DRUMS, k ? 0.001 : 0.0);
        render(NULL, MS(8000)); /* far longer than the echo would ring */
        send(VMS_ECHO_LEVEL, VMS_BUS_DRUMS, 0.6);
        render(A, MS(1400));
        ghost[k] = peak(A, MS(1400));
    }
    printf("  echo off for 8 s, then on: with level 0 the 8 s old hit comes back (peak %.4f); with level 0.001 instead nothing does (peak %.5f)\n", ghost[0], ghost[1]);
    CHECK(ghost[1] < 0.0005, "an echo kept at level 0.001 still returns old sound");
    send(VMS_ECHO_LEVEL, VMS_BUS_DRUMS, 0.001);
    const char *err2 = err_end();
    CHECK(err2[0] == 0, "AMY complained: %s", err2);

    /* Changing the echo time while a tone sounds. Smooth input (dull bass), so any step shows.
     * Measure: the largest sample-to-sample step in the 900 ms after the change / the steady one. */
    send("i48v0F220,0,0,0,0,0R0.7A2,1,180,1,90,0Z");
    send(VMS_BASS_WAVE, 0.7, 0.0); /* one oscillator: nothing beats, the steady state is steady */
    send(VMS_BASS_SUB, 0.0);
    send(VMS_ECHO_FEEDBACK, VMS_BUS_BASS, 0.5);
    send(VMS_ECHO_TIME, VMS_BUS_BASS, 250);
    send(VMS_ECHO_LEVEL, VMS_BUS_BASS, 0.6);
    send(VMS_BASS_NOTE_ON, 36, 1.0);
    const char *how[8] = {"raw time change", "level 0, 30 ms, change, 30 ms, level back", "12-step ramp to 0 (36 ms), change, 12-step ramp up",
                          "12-step ramp to 0.001, change, 12-step ramp up", "24-step ramp to 0.001 (72 ms), change, 24-step ramp up",
                          "(reference) 12-step ramp to 0.001 and back, no change", "(reference) nothing sent",
                          "12-step ramp of level to 0.001 AND feedback to 0, change, both back"};
    double steady = 0, pk = 0, worst[8], median[8];
    for (int k = 0; k < 8; k++) {
        double got[7];
        for (int r = 0; r < 7; r++) { /* seven phases of the note against the block and the echo */
            send(VMS_ECHO_TIME, VMS_BUS_BASS, 250);
            send(VMS_ECHO_LEVEL, VMS_BUS_BASS, 0.6);
            render(A, MS(3000 + 41 * r));
            steady = max_step(A + MS(2000), MS(1000));
            pk = peak(A + MS(2000), MS(1000));
            int steps = k == 4 ? 24 : 12;
            double floor = k == 2 ? 0.0 : 0.001;
            if (k == 0) send(VMS_ECHO_TIME, VMS_BUS_BASS, 375);
            if (k == 1) {
                send(VMS_ECHO_LEVEL, VMS_BUS_BASS, 0.0);
                send_in(30, VMS_ECHO_TIME, VMS_BUS_BASS, 375);
                send_in(60, VMS_ECHO_LEVEL, VMS_BUS_BASS, 0.6);
            }
            if (k >= 2 && k <= 5) {
                for (int i = 1; i <= steps; i++) send_in(3 * (i - 1), VMS_ECHO_LEVEL, VMS_BUS_BASS, i == steps ? floor : 0.6 * (steps - i) / steps);
                if (k != 5) send_in(3 * steps + 3, VMS_ECHO_TIME, VMS_BUS_BASS, 375);
                for (int i = 1; i <= steps; i++) send_in(3 * steps + 3 + 3 * i, VMS_ECHO_LEVEL, VMS_BUS_BASS, 0.6 * i / steps);
            }
            if (k == 7) {
                for (int i = 1; i <= 12; i++) send_in(3 * (i - 1), VMS_ECHO_LEVEL_FB, VMS_BUS_BASS, i == 12 ? 0.001 : 0.6 * (12 - i) / 12, 0.5 * (12 - i) / 12);
                send_in(39, VMS_ECHO_TIME, VMS_BUS_BASS, 375);
                for (int i = 1; i <= 12; i++) send_in(39 + 3 * i, VMS_ECHO_LEVEL_FB, VMS_BUS_BASS, 0.6 * i / 12, 0.5 * i / 12);
            }
            render(A, MS(900));
            got[r] = max_step(A, MS(900)) / steady;
        }
        for (int i = 0; i < 7; i++) for (int j = i + 1; j < 7; j++) if (got[j] < got[i]) { double t = got[i]; got[i] = got[j]; got[j] = t; }
        median[k] = got[3]; worst[k] = got[6];
        printf("  echo 250 -> 375 ms under a held dull note, %-52s largest step: median x%.1f, worst x%.1f of steady (worst is %.1f dB below the signal peak)\n",
               how[k], median[k], worst[k], -20 * log10(worst[k] * steady / pk));
    }
    printf("    (steady: largest step %.5f, signal peak %.3f = %.1f dB below it; 7 runs each)\n", steady, pk, -20 * log10(steady / pk));
    CHECK(worst[6] < 1.2, "the click measure moves with nothing sent (x%.2f)", worst[6]);
    CHECK(median[0] > 2, "a raw echo time change no longer steps (plan assumption changed)");
    CHECK(median[7] < median[0] && worst[7] < worst[0] && worst[7] < worst[1] && worst[7] < worst[2],
          "ramping echo level and feedback around a time change is not milder than the raw change");
    send(VMS_BASS_NOTE_OFF);
    send(VMS_ECHO_LEVEL, VMS_BUS_BASS, 0.0);
    render(NULL, MS(500));

    /* Reverb: a tail after the note has ended. */
    send("i48v0F1500,0,0,0,0,0R0.7A2,1,180,0.6,90,0Z");
    double tail[2];
    for (int i = 0; i < 2; i++) {
        send(VMS_REVERB, VMS_BUS_BASS, i ? 0.5 : 0.0, 0.85);
        send(VMS_BASS_NOTE_ON, 48, 1.0);
        render(NULL, MS(300));
        send(VMS_BASS_NOTE_OFF);
        render(A, MS(1500));
        tail[i] = rms(A + MS(300), MS(500));
    }
    send(VMS_REVERB, VMS_BUS_BASS, 0.5, 0.3);
    send(VMS_BASS_NOTE_ON, 48, 1.0);
    render(NULL, MS(300));
    send(VMS_BASS_NOTE_OFF);
    render(A, MS(1500));
    double small = rms(A + MS(300), MS(500));
    send(VMS_REVERB, VMS_BUS_BASS, 0.0, 0.85);
    printf("  reverb tail 300-800 ms after note-off: off %.6f, level 0.5 liveness 0.85 %.5f, liveness 0.3 %.5f\n", tail[0], tail[1], small);
    CHECK(tail[0] < 0.00005 && tail[1] > 0.0005, "no reverb tail");
    CHECK(small < 0.6 * tail[1], "liveness does not change the tail");

    /* Bus level and pan. */
    send("i48v0A2,1,180,1,90,0Z");
    send(VMS_BASS_WAVE, 0.7, 0.0);
    send(VMS_BASS_NOTE_ON, 48, 1.0);
    render(A, MS(1000));
    send(VMS_BUS_LEVEL, VMS_BUS_BASS, 0.5);
    render(B, MS(400));
    send(VMS_BUS_LEVEL, VMS_BUS_BASS, 1.0);
    send(VMS_BASS_PAN, 0.0);
    render(NULL, MS(100));
    double l = 0, r = 0;
    for (int i = 0; i < 20; i++) {
        pse_render(pcm16, 1024);
        for (int j = 0; j < 1024; j++) { l += (double)pcm16[j * 2] * pcm16[j * 2]; r += (double)pcm16[j * 2 + 1] * pcm16[j * 2 + 1]; }
    }
    send(VMS_BASS_PAN, 0.5);
    send(VMS_BASS_NOTE_OFF);
    render(NULL, MS(300));
    printf("  bus level 0.5 -> x%.3f; pan 0 -> right/left energy %.4f\n", rms(B + MS(200), MS(200)) / rms(A + MS(800), MS(200)), r / (l + 1e-9));
    CHECK(fabs(rms(B + MS(200), MS(200)) / rms(A + MS(800), MS(200)) - 0.5) < 0.05, "bus level");
    CHECK(r < 0.01 * l, "pan");
    pse_stop();
}

/* ---- Observer ---------------------------------------------------------------------------- */

static int visits[12][6];
static double energy[12][6];
static void observe(uint16_t bus, uint8_t stage, const SAMPLE *buf, uint16_t len) {
    if (bus >= 12 || stage > 5) return;
    visits[bus][stage]++;
    int n = stage == 5 ? len : len * AMY_NCHANS;
    for (int i = 0; i < n; i++) energy[bus][stage] += (double)S2F(buf[i]) * S2F(buf[i]);
}

/* One bar-and-a-half of all three machines; fx = drive, echo and reverb on every bus. */
static void song_step(int s) {
    static const int bassline[16] = {36, 36, 48, 36, 39, 36, 48, 51, 36, 36, 48, 36, 43, 41, 39, 48};
    static const int chords[4][4] = {{57, 60, 64, 67}, {55, 59, 62, 65}, {53, 57, 60, 64}, {55, 58, 62, 67}};
    if (s % 4 == 0) send(VMS_DRUM_HIT, VMS_KICK, 1.0);
    if (s % 8 == 4) { send(VMS_DRUM_HIT, VMS_SNARE, 1.0); send(VMS_DRUM_HIT, VMS_CLAP, 0.6); }
    if (s % 4 == 2) send(VMS_DRUM_HIT, VMS_OHH, 0.6);
    else { send(VMS_DRUM_CHOKE, VMS_OHH); send(VMS_DRUM_HIT, VMS_CHH, s % 2 ? 0.6 : 1.0); }
    if (s % 16 == 13) send(VMS_DRUM_HIT, VMS_LTOM, 1.0);
    if (s % 16 == 14) send(VMS_DRUM_HIT, VMS_HTOM, 1.0);
    if (s % 4 == 3) send(VMS_DRUM_HIT, VMS_PERC, 0.6);
    if (s % 4 == 1) send(VMS_BASS_SLIDE, 40, bassline[s % 16]);
    else send(VMS_BASS_NOTE_ON, bassline[s % 16], s % 4 == 0 ? 1.0 : 0.6);
    if (s % 8 == 0) for (int i = 0; i < 4; i++) send(VMS_LEAD_NOTE_ON, chords[(s / 8) % 4][i], 0.7);
    if (s % 8 == 6) send(VMS_LEAD_ALL_OFF);
}
static void song_fx(void) {
    const int bus[3] = {VMS_BUS_DRUMS, VMS_BUS_BASS, VMS_BUS_LEAD}, time[3] = {375, 250, 500};
    for (int i = 0; i < 3; i++) {
        send(VMS_DRIVE, bus[i], 3.0, 0.6);
        send(VMS_ECHO_TIME, bus[i], time[i]);
        send(VMS_ECHO_FEEDBACK, bus[i], 0.45);
        send(VMS_ECHO_LEVEL, bus[i], 0.35);
        send(VMS_REVERB, bus[i], 0.3, 0.8);
    }
    send(VMS_BASS_LFO_FILTER, 0.5);
    send(VMS_LEAD_LFO_FILTER, 1.0);
    send(VMS_LEAD_LFO_PITCH, 0.01, 0.01);
}

static int16_t take[3][SR * 4 * 2];
static void observer_test(void) {
    printf("OBSERVER\n");
    /* which = 0 drums, 1 bass, 2 lead, 3 all with effects; takes: observer off, on, off again. */
    const char *name[4] = {"drums", "bass", "lead", "all three + effects"};
    const char *stage[6] = {"pre-FX bus", "post-drive", "post-chorus", "post-echo", "post-reverb", "pre-envelope chain sum"};
    const int order[6] = {5, 0, 1, 2, 3, 4};
    static int seen[12][6];
    static double power[12][6];
    for (int which = 0; which < 4; which++) {
        for (int t = 0; t < 3; t++) {
            memset(visits, 0, sizeof visits);
            memset(energy, 0, sizeof energy);
            start();
            amy_journey_observer = t == 1 ? observe : NULL; /* after start: it installs the engine's taps */
            machines_init();
            if (which == 3) song_fx();
            for (int s = 0; s < 32; s++) { /* 32 steps of 125 ms = 4 s */
                if (which == 3) song_step(s);
                else if (which == 0) {
                    if (s < 8) send(VMS_DRUM_HIT, VMS_KICK + s, 1.0);
                } else if (which == 1) {
                    if (s % 8 == 0) send(VMS_BASS_NOTE_ON, 36 + s / 4, 1.0);
                    if (s % 8 == 3) send(VMS_BASS_SLIDE, 60, 48);
                    if (s % 8 == 6) send(VMS_BASS_NOTE_OFF);
                } else {
                    if (s % 8 == 0) for (int i = 0; i < 4; i++) send(VMS_LEAD_NOTE_ON, 57 + 4 * i, 0.7);
                    if (s % 8 == 5) send(VMS_LEAD_ALL_OFF);
                }
                pse_render(take[t] + s * 6000 * 2, 6000);
            }
            pse_stop();
            if (t == 1) { memcpy(seen, visits, sizeof seen); memcpy(power, energy, sizeof power); }
        }
        amy_journey_observer = NULL;
        long sum = 0;
        for (int i = 0; i < SR * 4 * 2; i++) sum += abs(take[0][i]);
        int repeatable = memcmp(take[0], take[2], sizeof take[0]) == 0, same = memcmp(take[0], take[1], sizeof take[0]) == 0;
        printf("  %-20s observer off vs on: %s; off vs off again: %s (mean |sample| %.1f)\n", name[which],
               same ? "bit-identical" : "DIFFERENT", repeatable ? "bit-identical" : "DIFFERENT", sum / (double)(SR * 4 * 2));
        CHECK(sum > 0, "%s rendered silence", name[which]);
        CHECK(repeatable, "%s: two renders without the observer differ (the engine is not repeatable)", name[which]);
        CHECK(same, "%s: the observer changed the audio", name[which]);
        for (int bus = VMS_BUS_DRUMS; bus <= VMS_BUS_LEAD; bus++) {
            if (which < 3 && bus != VMS_BUS_DRUMS + which) continue;
            printf("    bus %d:", bus);
            for (int k = 0; k < 6; k++) {
                int st = order[k];
                printf(" %s %d%s;", stage[st], seen[bus][st], power[bus][st] > 0 ? "" : " (silent)");
                CHECK(seen[bus][st] > 0 && power[bus][st] > 0, "bus %d stage %d (%s) saw no signal", bus, st, stage[st]);
            }
            printf("\n");
            if (which == 3) {
                CHECK(fabs(power[bus][1] - power[bus][0]) > 1e-6 * power[bus][0], "bus %d: drive stage equals pre-FX", bus);
                CHECK(fabs(power[bus][3] - power[bus][2]) > 1e-6 * power[bus][2], "bus %d: echo stage equals its input", bus);
                CHECK(fabs(power[bus][4] - power[bus][3]) > 1e-6 * power[bus][3], "bus %d: reverb stage equals its input", bus);
            } else {
                CHECK(power[bus][1] == power[bus][0] && power[bus][2] == power[bus][0] && power[bus][3] == power[bus][0] && power[bus][4] == power[bus][0],
                      "bus %d: stages differ with all effects off", bus);
            }
        }
    }
    printf("    (calls in 4 s = %d blocks; bus stages fire once per block for every bus up to the highest in use, sound or not;\n"
           "     the pre-envelope stage fires once per block per SILENT root that is rendering on that bus, with no oscillator id)\n", SR * 4 / AMY_BLOCK_SIZE);
}

/* ---- Cost -------------------------------------------------------------------------------- */

static double now_s(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec * 1e-9;
}
static int audible_oscs(void) {
    int n = 0;
    for (int o = 0; o < AMY_OSCS; o++) if (synth[o] != NULL && synth[o]->status == SYNTH_AUDIBLE) n++;
    return n;
}
/* Render seconds of audio in 1000-frame slices; returns ms of CPU per second of audio. */
static double timed(int seconds, int pattern, double *worst_ms, double *pk, int *audible_max) {
    double spent = 0;
    for (int s = 0; s < seconds * 8; s++) { /* steps of 125 ms: 16ths at 120 BPM */
        if (pattern) song_step(s);
        for (int b = 0; b < 6; b++) {
            double t0 = now_s();
            pse_render(pcm16, 1000);
            double dt = now_s() - t0;
            spent += dt;
            if (dt * 1000 > *worst_ms) *worst_ms = dt * 1000;
            for (int i = 0; i < 2000; i++) if (abs(pcm16[i]) > *pk) *pk = abs(pcm16[i]);
        }
        int a = audible_oscs();
        if (a > *audible_max) *audible_max = a;
    }
    return spent / seconds * 1000;
}

static void cost_test(void) {
    printf("COST (host CPU, single thread; a relative number)\n");
    const char *label[3] = {"machines loaded, never played:", "busy pattern, effects off:", "busy pattern, all effects:"};
    for (int mode = 0; mode < 3; mode++) {
        start();
        machines_init();
        if (mode == 2) song_fx();
        render(NULL, MS(200));
        pse_stats_reset();
        double worst = 0, pk = 0;
        int audible = 0;
        double ms = timed(30, mode > 0, &worst, &pk, &audible);
        pse_stats_t st;
        pse_stats(&st);
        printf("  %-32s %5.2f ms per second of audio (%.2f %% of real time), worst 1000-frame slice %.3f ms (%.1f %% of its 20.8 ms); "
               "pse load avg %.4f max %.4f; peak %.2f; at most %d oscillators audible; drops %u, amy_oom %u\n",
               label[mode], ms, ms / 10, worst, worst / 20.833 * 100, st.render_load_avg, st.render_load_max, pk / 32768.0, audible,
               st.queue_drops, st.amy_oom);
        CHECK(st.queue_drops == 0 && st.amy_oom == 0, "drops or out of memory");
        if (mode) CHECK(pk > 3000, "pattern is silent");
        if (mode) CHECK(pk < 32700, "pattern hits full scale");
        if (mode == 2) {
            /* Pattern stopped: bass and lead released, drums left as they are. */
            send(VMS_BASS_NOTE_OFF);
            send(VMS_LEAD_ALL_OFF);
            render(NULL, MS(4000));
            worst = 0; pk = 0; audible = 0;
            ms = timed(5, 0, &worst, &pk, &audible);
            printf("  %-32s %5.2f ms per second of audio; %d oscillators still audible (drum voices rendering silence), peak %.4f\n",
                   "stopped, drums not released:", ms, audible, pk / 32768.0);
            int before = audible;
            for (int i = 0; i < 8; i++) send(VMS_DRUM_CHOKE, VMS_KICK + i);
            render(NULL, MS(500));
            worst = 0; pk = 0; audible = 0;
            ms = timed(5, 0, &worst, &pk, &audible);
            printf("  %-32s %5.2f ms per second of audio; %d oscillators audible (effects still run)\n", "stopped, drums released:", ms, audible);
            CHECK(before > 0 && audible == 0, "drum release: %d audible before, %d after", before, audible);
            send(VMS_DRUM_HIT, VMS_KICK, 1.0);
            render(A, MS(300));
            CHECK(peak(A, MS(300)) > 0.02, "kick is silent after a release");
        }
        pse_stop();
    }
}

int main(int argc, char **argv) {
    const char *tmp = getenv("TMPDIR");
    snprintf(err_path, sizeof err_path, "%s/vms_recipe_test.stderr", tmp && tmp[0] ? tmp : "/tmp");
    if (argc > 1 && !strcmp(argv[1], "cost")) { cost_test(); return fails ? 1 : 0; }
    bass_test();
    glide_test();
    drums_test();
    mix_test();
    lead_test();
    handles_test();
    fx_test();
    observer_test();
    cost_test();
    unlink(err_path);
    printf("%s: %d checks, %d failed\n", fails ? "FAILED" : "PASS", checks, fails);
    return fails ? 1 : 0;
}
