/* The sampler's engine (plan 2026-12-20 sampler v1, S0): locks the recipes of sampler_recipes.h and the
 * sample store of pse.h (pse_sample_load / pse_sample_unload). Offline, through pse.c + the vendored AMY
 * exactly as the app drives them. Every claim printed here is measured on the rendered audio.
 *   run.sh sampler          all checks
 *   run.sh sampler cost     only the cost run (16 pads at once; on a wall: bench.sh)
 */
#include "pse.h"
#include "amy.h"
#include "sampler_recipes.h"
#include <math.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define SR AMY_SAMPLE_RATE
#define MS(ms) ((int)((double)(ms) * SR / 1000.0))

static int fails, checks;
#define CHECK(c, ...) do { checks++; if (!(c)) { fails++; printf("  FAIL: " __VA_ARGS__); printf("\n"); } } while (0)

static void start(void) {
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE;
    if (pse_start(&c) != 0) { printf("start failed: %s\n", pse_last_error()); exit(2); }
}

static void sendf(const char *fmt, ...) {
    char b[512];
    va_list ap; va_start(ap, fmt); vsnprintf(b, sizeof b, fmt, ap); va_end(ap);
    if (pse_send(b) != 0) { printf("send refused: %s\n", b); exit(2); }
}

/* Renders `frames` and returns the left channel as floats. */
static float *render(int frames) {
    int16_t *raw = malloc(sizeof(int16_t) * 2 * (size_t)frames);
    float *out = malloc(sizeof(float) * (size_t)frames);
    pse_render(raw, frames);
    for (int i = 0; i < frames; i++) out[i] = raw[i * 2] / 32768.0f;
    free(raw);
    return out;
}

static float peak(const float *x, int a, int b) { float p = 0; for (int i = a; i < b; i++) if (fabsf(x[i]) > p) p = fabsf(x[i]); return p; }
static float step(const float *x, int a, int b) { float p = 0; for (int i = a + 1; i < b; i++) if (fabsf(x[i] - x[i - 1]) > p) p = fabsf(x[i] - x[i - 1]); return p; }
/* Frequency by rising zero crossings between a and b. */
static double freq(const float *x, int a, int b) {
    int n = 0, first = -1, last = -1;
    for (int i = a + 1; i < b; i++) if (x[i - 1] < 0 && x[i] >= 0) { if (first < 0) first = i; last = i; n++; }
    return n > 1 ? (double)(n - 1) * SR / (last - first) : 0;
}
/* The last frame louder than `floor`, -1 = none. */
static int last_sound(const float *x, int n, float floor) { for (int i = n - 1; i >= 0; i--) if (fabsf(x[i]) > floor) return i; return -1; }
static int first_sound(const float *x, int n, float floor) { for (int i = 0; i < n; i++) if (fabsf(x[i]) > floor) return i; return -1; }

static int16_t *sine(int frames, int rate, double hz, double amp) {
    int16_t *s = malloc(sizeof(int16_t) * (size_t)frames);
    for (int i = 0; i < frames; i++) s[i] = (int16_t)lrint(32767 * amp * sin(2 * M_PI * hz * i / rate));
    return s;
}

static int next_preset = PSE_SAMPLE_FIRST;
static int load_sine_loop(int frames, int rate, double hz, int loop_end) {
    int16_t *s = sine(frames, rate, hz, 0.8);
    int p = next_preset++;
    int r = pse_sample_load(p, s, frames, 1, rate, 60, 0, loop_end);
    free(s);
    CHECK(r == 0, "load of preset %d refused", p);
    return p;
}

static int load_sine(int frames, int rate, double hz) { return load_sine_loop(frames, rate, hz, -1); }

static void pad_init(int pad, int preset) {
    sendf(SMP_PAD_INIT, SMP_PAD0 + pad, SMP_BUS, preset);
}

static void settle(void) { free(render(MS(50))); }

/* No oscillator is rendering preset p any more. */
static int pad_is_off(int p) {
    for (int i = 0; i < AMY_OSCS; i++) if (synth[i] && synth[i]->wave == PCM && synth[i]->preset == p && synth[i]->status == SYNTH_AUDIBLE) return 0;
    return 1;
}

/* ---- checks -------------------------------------------------------------------------------- */

static void test_one_shot(void) {
    printf("one shot: a 1 s recording plays once, at its pitch, whatever its rate\n");
    int rates[] = { 48000, 44100, 16000 };
    for (int r = 0; r < 3; r++) {
        int p = load_sine(rates[r], rates[r], 440);
        pad_init(0, p);
        sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(0));
        settle();
        sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
        float *x = render(MS(1500));
        double f = freq(x, MS(100), MS(900));
        int end = last_sound(x, MS(1500), 0.01f);
        printf("  %5d Hz file: %.1f Hz, peak %.2f, ends at %.0f ms, begins at %.1f ms\n", rates[r], f, peak(x, 0, MS(1500)),
               end * 1000.0 / SR, first_sound(x, MS(1500), 0.01f) * 1000.0 / SR);
        CHECK(fabs(f - 440) < 1.0, "pitch %.1f", f);
        CHECK(abs(end - MS(1000)) < MS(8), "length %d frames", end);
        CHECK(peak(x, 0, MS(1500)) > 0.05f, "silent");
        CHECK(pad_is_off(p), "the oscillator runs on after the end");
        free(x);
        pse_sample_unload(p);
    }
}

static void test_tune(void) {
    printf("tune: +12 semitones is twice the pitch and half the time; -12 the other way\n");
    int p = load_sine(SR, SR, 440);
    pad_init(0, p);
    settle();
    double st[] = { 12, -12, 7 };
    for (int i = 0; i < 3; i++) {
        sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(st[i]));
        sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
        float *x = render(MS(2500));
        double want = 440 * pow(2, st[i] / 12), f = freq(x, MS(50), MS(400));
        int end = last_sound(x, MS(2500), 0.01f);
        printf("  %+3.0f st: %.1f Hz (want %.1f), ends at %.0f ms\n", st[i], f, want, end * 1000.0 / SR);
        CHECK(fabs(f - want) < want * 0.004, "pitch %.1f for %.1f", f, want);
        CHECK(fabs(end * 1000.0 / SR - 1000 / pow(2, st[i] / 12)) < 10, "length");
        free(x);
    }
    pse_sample_unload(p);
}

static void test_velocity(void) {
    printf("velocity: a softer hit is quieter\n");
    int p = load_sine(SR / 4, SR, 440);
    pad_init(0, p);
    sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(0));
    settle();
    float got[2]; double v[] = { 1.0, 0.5 };
    for (int i = 0; i < 2; i++) {
        sendf(SMP_PAD_HIT, SMP_PAD0, v[i]);
        float *x = render(MS(400));
        got[i] = peak(x, MS(10), MS(400));
        free(x);
    }
    printf("  peak %.3f at 1.0, %.3f at 0.5\n", got[0], got[1]);
    printf("  velocity -> peak / peak at 1:");
    for (int v = 1; v <= 10; v++) { sendf(SMP_PAD_HIT, SMP_PAD0, v / 10.0); float *t = render(MS(400)); printf(" %.2f", peak(t, MS(10), MS(400)) / got[0]); free(t); }
    printf("\n");
    CHECK(got[1] < got[0] * 0.75f && got[1] > got[0] * 0.2f, "velocity does not scale");
    sendf(SMP_PAD_LEVEL, SMP_PAD0, 0.5);
    sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
    float *x = render(MS(400));
    printf("  peak %.3f at level 0.5\n", peak(x, 0, MS(400)));
    CHECK(fabsf(peak(x, 0, MS(400)) - got[0] * 0.5f) < got[0] * 0.08f, "level");
    free(x);
    sendf(SMP_PAD_LEVEL, SMP_PAD0, 1.0);
    pse_sample_unload(p);
}

static void test_gate(void) {
    printf("held: the sound ends when the pad is let go, without a click\n");
    int p = load_sine(SR * 2, SR, 220);
    pad_init(0, p);
    sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(0));
    settle();
    uint64_t t = pse_clock_ms();
    char b[64];
    snprintf(b, sizeof b, SMP_PAD_HIT, SMP_PAD0, 1.0); pse_send_at(t + 20, b);
    snprintf(b, sizeof b, SMP_PAD_OFF, SMP_PAD0); pse_send_at(t + 320, b);
    float *x = render(MS(1000));
    int end = last_sound(x, MS(1000), 0.005f);
    float biggest = step(x, MS(300), MS(400)), usual = step(x, MS(100), MS(300));
    printf("  ends %.1f ms after the release; largest step there %.4f (while it plays %.4f)\n", end * 1000.0 / SR - 320, biggest, usual);
    CHECK(end > MS(320) && end < MS(320 + 40), "release at %d", end);
    CHECK(biggest <= usual * 1.5f, "click on release");
    CHECK(pad_is_off(p), "the oscillator runs on after the release");
    /* and it is really off: the next hit starts from the beginning */
    sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
    float *y = render(MS(200));
    CHECK(peak(y, 0, MS(200)) > 0.05f, "no sound after a release");
    sendf(SMP_PAD_OFF, SMP_PAD0);
    free(x); free(y);
    settle();
    pse_sample_unload(p);
}

static void test_loop(void) {
    printf("loop: goes round until the pad is let go\n");
    int frames = MS(250);                       /* 110 whole periods of 440 Hz: the loop joins cleanly */
    int p = load_sine_loop(frames, SR, 440, 0);
    pad_init(0, p);
    sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(0));
    settle();
    sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
    float *x = render(MS(1200));
    printf("  after 1.1 s: peak %.2f, %.1f Hz, largest step %.4f\n", peak(x, MS(1000), MS(1200)), freq(x, MS(600), MS(1200)), step(x, MS(100), MS(1200)));
    CHECK(peak(x, MS(1000), MS(1200)) > 0.05f, "the loop stopped");
    CHECK(fabs(freq(x, MS(300), MS(1200)) - 440) < 1, "the loop does not join");
    free(x);
    sendf(SMP_PAD_OFF, SMP_PAD0);
    x = render(MS(300));
    CHECK(peak(x, MS(50), MS(300)) < 0.002f, "still sounding after the release");
    CHECK(step(x, 0, MS(50)) < 0.02f, "click on the release: %.4f", step(x, 0, MS(50)));
    CHECK(pad_is_off(p), "the oscillator runs on after the release");
    free(x);
    pse_sample_unload(p);
}

static void test_retrigger(void) {
    printf("again: a pad struck while it sounds starts over without a click\n");
    int p = load_sine(SR, SR, 220);
    pad_init(0, p);
    sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(0));
    settle();
    uint64_t t = pse_clock_ms();
    char b[64];
    snprintf(b, sizeof b, SMP_PAD_HIT, SMP_PAD0, 1.0);
    pse_send_at(t + 10, b); pse_send_at(t + 133, b); pse_send_at(t + 251, b);
    float *x = render(MS(600));
    float usual = step(x, MS(20), MS(120)), at = step(x, MS(120), MS(300));
    printf("  largest step around the restarts %.4f (while it plays %.4f)\n", at, usual);
    CHECK(at < usual * 3.0f, "click on a restart");
    int end = last_sound(x, MS(600), 0.01f);
    CHECK(end > MS(599), "restart did not start over");
    free(x);
    free(render(MS(1000)));
    pse_sample_unload(p);
}

static void test_swap(void) {
    printf("a new recording on a pad: the pad plays it, the old one is freed, also while it sounds\n");
    settle();
    int before = pse_sample_bytes();
    int a = load_sine(SR * 2, SR, 220), b = load_sine(SR / 2, SR, 880);
    CHECK(pse_sample_bytes() == before + (SR * 2 + SR / 2) * 2, "bytes %d", pse_sample_bytes());
    pad_init(0, a);
    sendf(SMP_PAD_TUNE, SMP_PAD0, SMP_HZ(0));
    settle();
    sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
    free(render(MS(100)));
    sendf(SMP_PAD_SAMPLE, SMP_PAD0, b);
    pse_sample_unload(a);                        /* while a is sounding */
    float *x = render(MS(100));
    printf("  after the old one went: peak %.4f\n", peak(x, MS(20), MS(100)));
    CHECK(peak(x, MS(20), MS(100)) < 0.002f, "the freed sample still sounds");
    free(x);
    sendf(SMP_PAD_HIT, SMP_PAD0, 1.0);
    x = render(MS(700));
    CHECK(fabs(freq(x, MS(50), MS(400)) - 880) < 2, "the pad does not play the new sample: %.1f Hz", freq(x, MS(50), MS(400)));
    free(x);
    pse_sample_unload(b);
    settle();
    CHECK(pse_sample_bytes() == before, "bytes left: %d", pse_sample_bytes() - before);
    int16_t one = 0;
    CHECK(pse_sample_load(PSE_SAMPLE_FIRST - 1, &one, 1, 1, SR, 60, 0, 0) != 0, "a built-in number was taken");
    CHECK(pse_sample_load(next_preset, &one, 0, 1, SR, 60, 0, 0) != 0, "an empty sample was taken");
}

static volatile int loader_stop;
static void *loader(void *arg) {
    (void)arg;
    int n = 0;
    int16_t *s = sine(SR / 2, SR, 330, 0.5);
    while (!loader_stop) {
        int p = 20000 + (n % 20000);
        if (pse_sample_load(p, s, SR / 2, 1, SR, 60, 0, 0) == 0) {
            char b[64];
            snprintf(b, sizeof b, SMP_PAD_SAMPLE, SMP_PAD0 + 1, p); pse_send(b);
            snprintf(b, sizeof b, SMP_PAD_HIT, SMP_PAD0 + 1, 0.3); pse_send(b);
            if (n > 0) pse_sample_unload(20000 + ((n - 1) % 20000));
            n++;
        }
        struct timespec ts = { 0, 300000 };
        nanosleep(&ts, NULL);
    }
    free(s);
    return (void *)(intptr_t)n;
}

static void test_threads(void) {
    printf("loads from another thread while the engine renders\n");
    int before = pse_sample_bytes();
    int p = load_sine_loop(SR, SR, 440, 0);
    pad_init(0, p);
    pad_init(1, p);
    settle();
    sendf(SMP_PAD_HIT, SMP_PAD0, 0.5);
    pthread_t th;
    loader_stop = 0;
    pthread_create(&th, NULL, loader, NULL);
    int16_t raw[512];
    struct timespec t0, t1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    double worst = 0;
    for (int i = 0; i < 6000; i++) {             /* 32 s of sound */
        struct timespec a, b;
        clock_gettime(CLOCK_MONOTONIC, &a);
        pse_render(raw, 256);
        clock_gettime(CLOCK_MONOTONIC, &b);
        double ms = (b.tv_sec - a.tv_sec) * 1e3 + (b.tv_nsec - a.tv_nsec) / 1e6;
        if (ms > worst) worst = ms;
        if (i % 4 == 0) { struct timespec ts = { 0, 200000 }; nanosleep(&ts, NULL); }
    }
    clock_gettime(CLOCK_MONOTONIC, &t1);
    loader_stop = 1;
    void *n;
    pthread_join(th, &n);
    printf("  %d loads and unloads under 32 s of sound; worst 256-frame render %.2f ms (5.33 ms of sound)\n", (int)(intptr_t)n, worst);
    CHECK((intptr_t)n > 50, "few loads");
    sendf(SMP_PAD_OFF, SMP_PAD0);
    pse_sample_unload(p);
    for (int i = 0; i < 20; i++) pse_sample_unload(20000 + ((((intptr_t)n) - 1 + 20000 - i) % 20000));
    settle();
    CHECK(pse_sample_bytes() == before, "bytes left: %d", pse_sample_bytes() - before);
}

/* Another kit takes the pads: its sixteen voices are made ready in synths 96..111 while the first kit sounds, the
 * hits go there from the bar line on, and what still sounds of the first plays to its end. */
static void test_two_kits(void) {
    printf("two kits: 32 voices; the old kit's sound plays on under the new one's hit\n");
    int a[16], b[16];
    for (int i = 0; i < 16; i++) { a[i] = load_sine(SR, SR, 440); pad_init(i, a[i]); }
    sendf(SMP_PAD_TUNE, SMP_PAD0 + 15, SMP_HZ(0));
    settle();
    sendf(SMP_PAD_HIT, SMP_PAD0 + 15, 1.0);
    float *x = render(MS(200));
    float before = peak(x, MS(50), MS(200)); free(x);
    for (int i = 0; i < 16; i++) { b[i] = load_sine(SR, SR, 1500); pad_init(SMP_KIT + i, b[i]); }
    x = render(MS(200));
    CHECK(fabsf(peak(x, 0, MS(200)) - before) < before * 0.05f, "making the other kit ready is heard: %.3f, was %.3f", peak(x, 0, MS(200)), before);
    CHECK(fabs(freq(x, MS(20), MS(180)) - 440) < 3, "the first kit's pitch");
    free(x);
    sendf(SMP_PAD_HIT, SMP_PAD0 + SMP_KIT + 15, 1.0);
    x = render(MS(200));
    printf("  one kit %.3f, both %.3f\n", before, peak(x, MS(50), MS(200)));
    CHECK(peak(x, MS(50), MS(200)) > before * 1.6f, "both are heard");
    free(x);
    x = render(MS(600));                    /* 1.2 s: the old one has ended, the new one sounds until 1.4 s */
    x = (free(x), render(MS(100)));
    CHECK(fabs(freq(x, MS(20), MS(90)) - 1500) < 20 && fabsf(peak(x, MS(20), MS(90)) - before) < before * 0.1f, "the new kit alone at the end: %.0f Hz", freq(x, MS(20), MS(90)));
    free(x);
    for (int i = 0; i < 16; i++) { pse_sample_unload(a[i]); pse_sample_unload(b[i]); }
    settle();
}

static void test_restart(void) {
    printf("an engine that stops forgets its samples\n");
    int p = load_sine(SR, SR, 440);
    (void)p;
    pse_stop();
    int16_t one = 0;
    CHECK(pse_sample_load(next_preset, &one, 1, 1, SR, 60, 0, 0) != 0, "load into a stopped engine");
    start();
    CHECK(pse_sample_bytes() == 0, "bytes after a restart: %d", pse_sample_bytes());
}

/* 16 pads, each a 2 s stereo-free recording, all struck together and again every 250 ms. */
static void cost(void) {
    printf("cost: 16 pads sounding at once\n");
    int p[16];
    for (int i = 0; i < 16; i++) {
        p[i] = load_sine(SR * 2, i % 2 ? 16000 : SR, 110 * (i + 1));
        pad_init(i, p[i]);
        sendf(SMP_PAD_TUNE, SMP_PAD0 + i, SMP_HZ(i - 8));
        sendf(SMP_PAD_LEVEL, SMP_PAD0 + i, 0.25);
    }
    sendf(SMP_BUS_LEVEL, SMP_BUS, 4.0);
    settle();
    int16_t raw[256 * 2];
    struct timespec a, b;
    double total = 0, worst = 0; float pk = 0;
    int blocks = 30 * SR / 256;
    for (int i = 0; i < blocks; i++) {
        if (i % (SR / 256 / 4) == 0) for (int k = 0; k < 16; k++) sendf(SMP_PAD_HIT, SMP_PAD0 + k, 1.0);
        clock_gettime(CLOCK_MONOTONIC, &a);
        pse_render(raw, 256);
        clock_gettime(CLOCK_MONOTONIC, &b);
        double ms = (b.tv_sec - a.tv_sec) * 1e3 + (b.tv_nsec - a.tv_nsec) / 1e6;
        total += ms; if (ms > worst) worst = ms;
        for (int k = 0; k < 512; k++) if (abs(raw[k]) > pk) pk = (float)abs(raw[k]);
    }
    double sound_ms = 256 * 1000.0 / SR;
    printf("  mean %.3f ms, worst %.3f ms per %.2f ms of sound = %.1f %% of one core (worst %.1f %%); peak %.2f; samples %d KB\n",
           total / blocks, worst, sound_ms, 100 * total / blocks / sound_ms, 100 * worst / sound_ms, pk / 32768, pse_sample_bytes() / 1024);
    CHECK(pk > 3000, "silent");
    for (int i = 0; i < 16; i++) pse_sample_unload(p[i]);
    settle();
}

int main(int argc, char **argv) {
    start();
    if (argc > 1 && !strcmp(argv[1], "cost")) { cost(); pse_stop(); return fails != 0; }
    test_one_shot();
    test_tune();
    test_velocity();
    test_gate();
    test_loop();
    test_retrigger();
    test_swap();
    test_threads();
    test_two_kits(); test_restart();
    cost();
    pse_stop();
    printf("%d checks, %d failed\n", checks, fails);
    return fails != 0;
}
