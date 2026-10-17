/*
 * Kinect microphone front end (plan 2026-10-14-polyorama-kinect-sound-v1, D1). Portable C, no
 * libfreenect: fed with the 4 raw mics, host-tested in src/test/native (kaudio_test.c).
 *
 * - keeps the last ~1 s of the 4 mics and a mono mix in rings;
 * - per 256-sample hop (16 ms at 16 kHz): level, speech-band energy, noise floor, spectral
 *   flatness, voice activity (VOICE_START / VOICE / VOICE_END events with a direction);
 * - onsets come from outside (aubio via :audiofeatures, AGENTS.md "Media engines"), see
 *   ka_onset(): kaudio aligns the attack, measures the clap shape (attack, flatness, decay,
 *   clipping) and the direction of the first ~20 ms (direct sound), and emits ONSET (fast, for
 *   bursts) then CLAP (after the decay check, for commands);
 * - direction: SRP-PHAT over all 6 mic pairs on an azimuth grid (-90..+90 deg, 1 deg), coherence
 *   0..1. Sign: a sound nearer the first mic (smallest x) is negative; on p1 that is the left of
 *   a person facing the Kinect (MIC_X in kjni.c, clap test 2026-10-16).
 *
 * Only events and numbers leave this file. One instance per stream; not thread-safe (the caller
 * holds a lock).
 */
#ifndef KAUDIO_H
#define KAUDIO_H
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define KA_CH 4
#define KA_RING 16384          /* samples per channel kept (1.02 s at 16 kHz), power of two */
#define KA_HOP 256
#define KA_MAXEV 64

#define KA_EV_ONSET 1          /* fast: attack aligned + direction, before the decay check */
#define KA_EV_CLAP 2           /* the same onset after the decay check passed */
#define KA_EV_VOICE_START 3
#define KA_EV_VOICE 4          /* every ~200 ms while voice goes on, with a direction */
#define KA_EV_VOICE_END 5

#define KA_F_CLIPPED 1         /* a mic hit full scale in the event window */
#define KA_F_NO_DIR 2          /* direction not reliable (coherence too low) */
#define KA_F_SOURCE 4          /* from a busy direction (loudspeaker memory): a clap-like ONSET that is not a
                                * CLAP, or a VOICE that is probably the TV/music */

typedef struct {
    int32_t kind;
    int64_t pos;               /* stream position (samples since ka_init / ka_reset) */
    float level_db;            /* event level, dBFS (mono mix, RMS over the window) */
    float peak_dbfs;           /* sample peak over the 4 mics */
    float above_floor_db;      /* level over the noise floor */
    float az_deg;              /* NaN when unknown */
    float coherence;           /* SRP-PHAT peak, 0..1 */
    float score;               /* clap likeness 0..1 (ONSET/CLAP); voiced share (VOICE) */
    float attack_ms, decay_ms, flatness;
    int32_t flags;
    float rise_db;             /* ONSET/CLAP: 1 ms peak over the 60 ms just before the attack */
} ka_event;

typedef struct {
    float level_db, floor_db, band_db, flatness;
    int voice;                 /* 1 while VOICE_START..VOICE_END */
    int64_t pos;
    uint32_t onsets_in, onsets_rejected, dropped;
    double busy_ms;            /* time spent inside ka_push / analysis, cumulative */
    /* last hop's voice detector inputs (tuning): speech-band floor, median band step between
     * voiced hops, voiced flag, voiced hops of the last 8, syllable dips (speech band, full band) */
    float floor_band_db, vad_sd;
    int vad_voiced, vad_recent, vad_dips, vad_ldips;
} ka_state;

typedef struct ka ka_t;

/* mic_x: mic positions along the bar in metres (leftmost..rightmost). */
ka_t *ka_new(int rate, const double mic_x[KA_CH]);
void ka_free(ka_t *k);
void ka_reset(ka_t *k);

/* Interleaved-by-channel input: m[c][i], i < n. Scaled: int32 full scale = 1.0. */
void ka_push_i32(ka_t *k, const int32_t *const m[KA_CH], int n);
void ka_push_f(ka_t *k, const float *const m[KA_CH], int n);

/* Mono mix samples not yet pulled (oldest first, at most max). *start = stream position of out[0]
 * (jumps forward when the reader fell more than KA_RING behind). Returns the count. */
int ka_pull_mono(ka_t *k, float *out, int max, int64_t *start);

/* An onset detected by an external detector near stream position pos (aubio's estimate). It is
 * analysed as soon as enough samples have arrived; events then come out of ka_events(). */
void ka_onset(ka_t *k, int64_t pos, float strength);

/* Direction of whatever was heard in [start, start + len) (hops with energy over the floor).
 * Returns 1 and sets *az / *coh when there was something to locate. */
int ka_doa(ka_t *k, int64_t start, int len, float *az, float *coh);

/* Moves up to max pending events into out; returns the count. */
int ka_events(ka_t *k, ka_event *out, int max);
void ka_get_state(const ka_t *k, ka_state *s);

#ifdef __cplusplus
}
#endif
#endif
