/* Host test of afx (aubio wrapper): clicks at 120 BPM must give onsets on the clicks and a
 * tempo near 120; a sine melody must give the right MIDI notes and a pitch near the note. */
#include "afx.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>

#define SR 48000
static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL: " __VA_ARGS__); printf("\n"); } } while (0)

static void feed(afx_t *a, const float *x, int n, int *onsets, int *beats, int *ons, int *notes,
                 int64_t *first_onset, int verbose) {
    afx_event ev[64];
    for (int i = 0; i < n; i += 480) { /* 10 ms chunks, like a capture callback */
        int k = n - i < 480 ? n - i : 480;
        int m = afx_process(a, x + i, k, ev, 64);
        for (int j = 0; j < m; j++) {
            if (ev[j].kind == AFX_EV_ONSET) {
                if (*onsets == 0 && first_onset) *first_onset = ev[j].pos;
                (*onsets)++;
            }
            if (ev[j].kind == AFX_EV_BEAT) (*beats)++;
            if (ev[j].kind == AFX_EV_NOTE_ON) {
                if (*ons < 8) notes[*ons] = (int)lrintf(ev[j].a);
                (*ons)++;
            }
            if (verbose) printf("  ev %d pos %lld a %.2f b %.2f\n", ev[j].kind, (long long)ev[j].pos, ev[j].a, ev[j].b);
        }
    }
}

int main(void) {
    /* 1) Clicks: 20 s at 120 BPM, first click at 0.25 s. */
    int n = SR * 20;
    float *x = calloc((size_t)n, sizeof(float));
    for (int b = 0; b < 40; b++) {
        int s0 = SR / 4 + b * SR / 2;
        for (int i = 0; i < 2400 && s0 + i < n; i++)
            x[s0 + i] = 0.8f * expf(-i / 300.f) * sinf(2 * M_PI * 80 * i / SR) + 0.2f * expf(-i / 60.f) * ((rand() / (float)RAND_MAX) * 2 - 1);
    }
    afx_t *a = afx_new(SR, 256, 1024, AFX_ONSET | AFX_TEMPO | AFX_LEVEL, NULL, 0, -70);
    CHECK(a != NULL, "afx_new");
    int onsets = 0, beats = 0, ons = 0, notes[8];
    int64_t first = -1;
    feed(a, x, n, &onsets, &beats, &ons, notes, &first, getenv("V") != NULL);
    afx_state s;
    afx_get_state(a, &s);
    double first_ms = first * 1000.0 / SR;
    printf("clicks: onsets %d (want 40) first at %.1f ms (want 250) beats %d bpm %.1f conf %.2f level %.1f dB\n",
           onsets, first_ms, beats, s.bpm, s.bpm_confidence, s.level_db);
    CHECK(onsets >= 38 && onsets <= 42, "onset count %d", onsets);
    CHECK(fabs(first_ms - 250) < 15, "first onset %.1f ms", first_ms);
    CHECK(fabs(s.bpm - 120) < 3, "bpm %.1f", s.bpm);
    CHECK(beats >= 25, "beats %d", beats);
    afx_free(a);

    /* 2) Melody: C4 E4 G4 C5, 400 ms each with 100 ms gaps. */
    int mel[4] = {60, 64, 67, 72};
    n = SR * 3;
    for (int i = 0; i < n; i++) x[i] = 0;
    for (int k = 0; k < 4; k++) {
        double f = 440.0 * pow(2, (mel[k] - 69) / 12.0);
        int s0 = SR / 10 + k * SR / 2;
        for (int i = 0; i < SR * 4 / 10; i++) {
            float env = fminf(1.f, i / 200.f) * fminf(1.f, (SR * 4 / 10 - i) / 400.f);
            x[s0 + i] = 0.5f * env * (float)(sin(2 * M_PI * f * i / SR) + 0.3 * sin(4 * M_PI * f * i / SR));
        }
    }
    a = afx_new(SR, 256, 2048, AFX_NOTES | AFX_PITCH, NULL, 0, -60);
    onsets = beats = ons = 0;
    feed(a, x, n, &onsets, &beats, &ons, notes, NULL, 0);
    printf("melody: notes %d:", ons);
    for (int i = 0; i < ons && i < 8; i++) printf(" %d", notes[i]);
    printf(" (want 60 64 67 72)\n");
    CHECK(ons == 4, "note count %d", ons);
    for (int i = 0; i < 4 && i < ons; i++) CHECK(notes[i] == mel[i], "note %d = %d", i, notes[i]);
    afx_free(a);

    /* 3) Pitch on a steady A4. */
    for (int i = 0; i < SR; i++) x[i] = 0.5f * sinf(2 * M_PI * 440 * i / (float)SR);
    a = afx_new(SR, 512, 2048, AFX_PITCH, NULL, 0, -60);
    afx_event ev[8];
    afx_process(a, x, SR, ev, 8);
    afx_get_state(a, &s);
    printf("pitch: %.1f Hz conf %.2f (want 440)\n", s.pitch_hz, s.pitch_confidence);
    CHECK(fabs(s.pitch_hz - 440) < 3, "pitch %.1f", s.pitch_hz);
    afx_free(a);

    free(x);
    printf(fails ? "%d FAILED\n" : "all ok\n", fails);
    return fails ? 1 : 0;
}
