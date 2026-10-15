/*
 * Polyorama audio features (afx): aubio onset, beat/tempo, pitch and note tracking on any mono
 * stream (synth tap, Kinect microphones, a room microphone, a media player's output). Portable
 * C; the JNI is afx_jni.c and the host test is src/test/native/run.sh.
 *
 * Feed any number of samples; afx cuts them into hops and reports discrete events (onsets,
 * beats, note on/off) with their stream position in samples, plus continuous state
 * (tempo, pitch, level) readable at any time. One instance per stream, one thread at a time.
 */
#ifndef AFX_H
#define AFX_H
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define AFX_ONSET 1u   /* percussive/attack detection (method "specflux" by default) */
#define AFX_TEMPO 2u   /* beat tracking + BPM */
#define AFX_PITCH 4u   /* continuous f0 ("yinfast") */
#define AFX_NOTES 8u   /* monophonic note on/off (aubio_notes) */
#define AFX_LEVEL 16u  /* RMS level in dB SPL */

#define AFX_EV_ONSET 1
#define AFX_EV_BEAT 2
#define AFX_EV_NOTE_ON 3
#define AFX_EV_NOTE_OFF 4

typedef struct {
    int32_t kind;      /* AFX_EV_* */
    int64_t pos;       /* stream position (samples since afx_new / afx_reset) */
    float a, b;        /* BEAT: bpm, confidence; NOTE_ON: midi note, velocity 0..127;
                          NOTE_OFF: midi note; ONSET: onset strength (descriptor value) */
} afx_event;

typedef struct {
    float bpm, bpm_confidence;
    float pitch_hz, pitch_confidence;
    float level_db;    /* dB SPL of the last hop, -inf..0 */
    int64_t pos;       /* samples consumed */
} afx_state;

typedef struct afx afx_t;

/* hop: analysis step (e.g. 256 at 48 kHz = 5.3 ms); win: window (e.g. 1024). onset_method
 * may be NULL ("specflux"). onset_threshold <= 0 keeps aubio's default. Returns NULL on error. */
afx_t *afx_new(int sample_rate, int hop, int win, unsigned features, const char *onset_method,
               float onset_threshold, float silence_db);
void afx_free(afx_t *a);
void afx_reset(afx_t *a);

/* Consumes n samples; writes up to max events; returns the number written. Events beyond max
 * are dropped (counted in afx_dropped). */
int afx_process(afx_t *a, const float *mono, int n, afx_event *out, int max);
void afx_get_state(const afx_t *a, afx_state *s);
uint32_t afx_dropped(const afx_t *a);

#ifdef __cplusplus
}
#endif
#endif
