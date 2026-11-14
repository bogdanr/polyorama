/* VMS-1 taps (pse_taps_select / pse_taps_read, plan VMS-1 v1, 6.4), offline through pse.c + AMY.
 * Checks: watching a bus leaves the audio bit-identical; every stage ends at the same whole block;
 * each stage holds the sound it should (oscillators only while a key is down, echo and reverb
 * still ringing after it); two reads overlap exactly. Prints each stage's peak for the display scale. */
#include "pse.h"
#include "amy.h"
#include "vms_recipes.h"
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SR 48000
#define N (SR * 2)
static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("  FAIL: " __VA_ARGS__); printf("\n"); } } while (0)

static void sendf(const char *fmt, int a, int b, int c) { char m[512]; snprintf(m, sizeof m, fmt, a, b, c); if (pse_send(m)) { fails++; puts("  FAIL: queue full"); } }
static void start(int watch) {
    pse_config c = pse_default_config(); c.output = PSE_OUT_NONE; c.default_synths = 0;
    if (pse_start(&c) != 0) { printf("start failed: %s\n", pse_last_error()); exit(2); }
    pse_taps_select(watch);
    sendf(VMS_FX_INIT, VMS_BUS_BASS, VMS_BUS_BASS, VMS_BUS_BASS);
    pse_send(VMS_BASS_INIT);
    pse_send("y5GC1GD4GM0.6Z");                 /* drive */
    pse_send("y5M0.35,250,1300,0.5,0.3Z");      /* echo, 250 ms */
    pse_send("y5h0.4,0.8Z");                    /* reverb */
}
static double rms(const float *v, int n) { double e = 0; for (int i = 0; i < n; ++i) e += (double)v[i] * v[i]; return sqrt(e / n); }
static double peak(const float *v, int n) { double p = 0; for (int i = 0; i < n; ++i) if (fabs(v[i]) > p) p = fabs(v[i]); return p; }

static int16_t a[N * 2], b[N * 2];
static void play(int16_t *out, float held[6][4096], float after[6][4096], int64_t ends[2][6]) {
    char m[64];
    snprintf(m, sizeof m, VMS_BASS_NOTE_ON, 33, 0.6); pse_send(m);
    for (int i = 0; i < N; i += 128) {
        if (i == 128 * 150) {                    /* 0.4 s: key still down */
            if (held) for (int s = 0; s < 6; ++s) pse_taps_read(s, held[s], 4096, &ends[0][s]);
            pse_send(VMS_BASS_NOTE_OFF);
        }
        if (i == 128 * 330 && after)             /* 0.88 s: key up for 0.48 s */
            for (int s = 0; s < 6; ++s) pse_taps_read(s, after[s], 4096, &ends[1][s]);
        pse_render(out + i * 2, 128);
    }
}

/* Drums: the voice being looked at is moved to a bus of its own ("i<id>y7"), so the taps hold that voice and nothing
 * else, while the rest of the kit plays on. Frames are the engine's own count, also across a stretch with no bus watched.
 * Prints each voice's peak before and after its envelope, for the display scale. */
static const char *const KIT[8] = {VMS_KICK_INIT, VMS_SNARE_INIT, VMS_CHH_INIT, VMS_OHH_INIT, VMS_LTOM_INIT, VMS_HTOM_INIT, VMS_CLAP_INIT, VMS_PERC_INIT};
static const char *const KIT_NAME[8] = {"kick", "snare", "closed hat", "open hat", "low tom", "high tom", "clap", "perc"};
static int64_t rendered;
static double out_rms;
static void run(int blocks, float *t0, float *t1, int keep) {     /* renders, keeping the first `keep` frames of taps 0 and 1 */
    int16_t blk[256]; int64_t e; int got = 0; double sum = 0;
    for (int i = 0; i < blocks; ++i) {
        pse_render(blk, 128); rendered += 128;
        for (int k = 0; k < 256; ++k) sum += (double)blk[k] * blk[k];
        if (t0 && got < keep) { pse_taps_read(0, t0 + got, 128, &e); pse_taps_read(1, t1 + got, 128, &e); got += 128; }
    }
    out_rms = sqrt(sum / (blocks * 256.0)) / 32768.0;
}
static void drums(void) {
    static float t0[16384], t1[16384];
    char m[64]; int64_t e;
    pse_config c = pse_default_config(); c.output = PSE_OUT_NONE; c.default_synths = 0;
    if (pse_start(&c) != 0) { printf("start failed: %s\n", pse_last_error()); exit(2); }
    rendered = 0;
    sendf(VMS_FX_INIT, 4, 4, 4); sendf(VMS_FX_INIT, 7, 7, 7);
    for (int i = 0; i < 8; ++i) pse_send(KIT[i]);
    run(40, NULL, NULL, 0);                                        /* nothing watched */
    pse_send("i40y7Z"); pse_taps_select(7);
    run(8, NULL, NULL, 0);
    pse_taps_read(1, t1, 128, &e);
    CHECK(e == rendered, "frames are not the engine's own: taps end at %lld, engine at %lld", (long long)e, (long long)rendered);
    /* kick (on its own bus) and snare (in the kit) together: the taps hold the kick alone */
    snprintf(m, sizeof m, VMS_DRUM_HIT, VMS_KICK, 1.0); pse_send(m);
    snprintf(m, sizeof m, VMS_DRUM_HIT, VMS_SNARE, 1.0); pse_send(m);
    run(64, t0, t1, 8192);
    int cross = 0; for (int i = 1; i < 8192; ++i) if ((t1[i - 1] < 0) != (t1[i] < 0)) cross++;
    CHECK(rms(t1, 8192) > 0.05, "the kick is not in the taps of its own bus (rms %.4f)", rms(t1, 8192));
    CHECK(cross < 80, "the taps hold more than the kick: %d zero crossings in 170 ms", cross);
    pse_send("i40l0Z"); pse_send("i41l0Z"); run(40, NULL, NULL, 0);
    /* the kick back in the kit, nothing on the watched bus: the taps are silent while the kick sounds */
    pse_send("i40y4Z"); run(4, NULL, NULL, 0);
    snprintf(m, sizeof m, VMS_DRUM_HIT, VMS_KICK, 1.0); pse_send(m);
    run(32, t0, t1, 4096);
    CHECK(rms(t1, 4096) < 1e-6 && out_rms > 0.005, "a voice moved back to the kit still shows (taps %.5f, output %.4f)", rms(t1, 4096), out_rms);
    pse_send("i40l0Z"); run(40, NULL, NULL, 0);
    for (int i = 0; i < 8; ++i) {
        snprintf(m, sizeof m, "i%dy7Z", VMS_KICK + i); pse_send(m); run(4, NULL, NULL, 0);
        snprintf(m, sizeof m, VMS_DRUM_HIT, VMS_KICK + i, 1.0); pse_send(m);
        run(128, t0, t1, 16384);
        printf("  %-10s on its own bus, velocity 1: oscillators peak %.3f, voice peak %.3f rms(first 43 ms) %.3f\n", KIT_NAME[i], peak(t0, 16384), peak(t1, 16384), rms(t1, 2048));
        CHECK(peak(t1, 16384) > 0.02, "%s does not reach the taps", KIT_NAME[i]);
        snprintf(m, sizeof m, VMS_DRUM_CHOKE, VMS_KICK + i); pse_send(m);
        snprintf(m, sizeof m, "i%dy4Z", VMS_KICK + i); pse_send(m); run(40, NULL, NULL, 0);
    }
    pse_stop();
}

int main(void) {
    static float held[6][4096], after[6][4096];
    int64_t ends[2][6];
    const char *name[6] = {"oscillators", "filter", "drive", "echo", "reverb", "envelope"};
    start(-1); play(a, NULL, NULL, NULL); pse_stop();
    start(VMS_BUS_BASS); play(b, held, after, ends);
    long energy = 0; for (int i = 0; i < N * 2; ++i) energy += abs(a[i]);
    CHECK(energy > 0, "silent render");
    CHECK(memcmp(a, b, sizeof a) == 0, "watching the bus changed the audio");
    for (int s = 0; s < 6; ++s) {
        CHECK(ends[0][s] == ends[0][0] && ends[1][s] == ends[1][0], "stage %d ends at another frame", s);
        CHECK(ends[0][s] % 128 == 0 && ends[0][s] == 128 * 150, "stage %d end %lld, expected %d", s, (long long)ends[0][s], 128 * 150);
        printf("  %-11s key down: rms %.4f peak %.4f   key up 0.48 s: rms %.5f\n", name[s], rms(held[s], 4096), peak(held[s], 4096), rms(after[s], 4096));
        CHECK(rms(held[s], 4096) > 1e-4, "%s silent while the key is down", name[s]);
    }
    CHECK(rms(after[0], 4096) < 1e-6, "oscillators still sounding after key up");
    CHECK(rms(held[5], 4096) < rms(held[0], 4096) && rms(held[5], 4096) > rms(held[1], 4096), "envelope stage not between oscillators and filter");
    CHECK(rms(after[5], 4096) < 1e-6, "envelope stage still sounding after key up");
    CHECK(rms(after[1], 4096) < rms(held[1], 4096) * 0.02, "filter stage did not fall after key up");
    CHECK(rms(after[3], 4096) > rms(after[1], 4096) * 3 + 1e-5, "no echo after key up");
    CHECK(rms(after[4], 4096) > rms(after[3], 4096) * 0.5, "no reverb after key up");
    /* the oscillator sum is periodic at the note: A1 = 55 Hz = 872.7 samples */
    double best = 0; int lag = 0; for (int l = 700; l < 1000; ++l) { double c = 0; for (int i = 0; i + l < 4096; ++i) c += held[0][i] * held[0][i + l]; if (c > best) { best = c; lag = l; } }
    CHECK(lag >= 868 && lag <= 877, "oscillator period %d samples, expected 873", lag);
    /* a second read 128 frames later overlaps the first exactly */
    int16_t blk[256]; int64_t e1, e2; static float r1[2048], r2[2048];
    pse_taps_read(4, r1, 2048, &e1); pse_render(blk, 128); pse_taps_read(4, r2, 2048, &e2);
    CHECK(e2 == e1 + 128 && memcmp(r1 + 128, r2, sizeof(float) * (2048 - 128)) == 0, "reads do not overlap exactly");
    pse_stop();
    drums();
    if (fails) { printf("FAIL: %d\n", fails); return 1; }
    puts("PASS: taps passive, whole blocks, right sound at each stage; a drum voice on its own bus is seen alone.");
    return 0;
}
