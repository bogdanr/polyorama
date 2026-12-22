/*
 * Polyorama synth engine (pse): AMY behind one render thread, for :synth.
 *
 * Reusable by anything that needs sound: Kinect instruments, the Synth Lab, ambient scenes, the
 * music player's accompaniment. Portable C (no Android), so the host test (src/test/native) runs
 * the same code; the Android output (AAudio) lives in pse_aaudio.c.
 *
 * Threading: any thread may call pse_send()/pse_midi_in(); they only append to a queue. The
 * render thread (AAudio callback, or the caller of pse_render() in offline mode) is the only
 * one that touches AMY, so AMY's own locks are never contended and the audio thread never
 * waits on a producer (it try-locks the queue and retries on the next block).
 *
 * Time: AMY's clock is its rendered sample count (ms = samples * 1000 / rate). Rendered frame n
 * is written as output frame n, so the output's presentation timestamps map any monotonic time
 * onto AMY time (pse_ms_for_monotonic_ns): schedule with pse_send_at() for block-exact playback.
 */
#ifndef PSE_H
#define PSE_H
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define PSE_OUT_NONE 0   /* offline/pull: caller renders (tests, silent twins, visual-only) */
#define PSE_OUT_AAUDIO 1 /* Android low-latency output */

typedef struct {
    int output;          /* PSE_OUT_* */
    int max_oscs;        /* AMY oscillators (piano: 25 per voice; default synths ~120) */
    int max_voices;
    int reverb, chorus, echo;
    int default_synths;  /* AMY's MIDI-ready synths: DX7 ch 2, Juno ch 1, drums ch 10, ... */
    int tap_frames;      /* analysis tap length (mono), power of two, e.g. 8192 */
    int low_latency;     /* AAudio performance mode LOW_LATENCY + exclusive if possible */
    int buffer_bursts;   /* AAudio buffer size in bursts (2 = double buffering, 0 = auto) */
} pse_config;

typedef struct {
    int running, output, sample_rate, block_frames, channels;
    double render_load_avg;   /* render time / block time, smoothed (1.0 = a full core) */
    double render_load_max;   /* worst block since the last pse_stats_reset() */
    uint64_t blocks, frames_out;
    uint32_t queue_drops;     /* messages refused because the queue was full */
    uint32_t queue_deferred;  /* blocks where the queue was busy and was drained later */
    int32_t xruns;            /* AAudio underruns */
    int32_t burst_frames, buffer_frames, buffer_capacity;
    int32_t perf_mode, sharing_mode; /* as AAudio reports them */
    double latency_ms;        /* estimated write-to-speaker latency */
    uint32_t amy_oom;
} pse_stats_t;

pse_config pse_default_config(void);
int pse_start(const pse_config *cfg);     /* 0 ok, <0 error (see pse_last_error) */
void pse_stop(void);
const char *pse_last_error(void);
/* Dedicated instrument buses 4..7: post-FX mono stems for the configured room mixer.
 * Capture suppresses that bus in the normal stereo sum; buses 0..3 and 8+ are untouched. */
void pse_bus_capture(int enabled);
int pse_bus_read(int bus, float *dst, int frames, int64_t *cursor);

/* VMS-1 taps: the last `frames` mono samples of one bus at a stage of its way (0 oscillators before
 * the envelope, 1 after envelope and filter, 2 after drive, 3 after echo, 4 after reverb, 5 after the
 * envelope and before the filter). All
 * stages of one read end at the same frame, returned in end_frame. bus -1 = off. Passive. */
void pse_taps_select(int bus);
int pse_taps_read(int stage, float *dst, int frames, int64_t *end_frame);


int pse_send(const char *wire);           /* AMY wire message(s), e.g. "i1n60l0.8Z"; 0 ok, -1 full */
/* Same, played at engine time at_ms (pse_clock_ms() domain; past times play at once).
 * Upstream AMY dropped the wire 't' (time) command, so this is the only way to schedule. */
int pse_send_at(uint64_t at_ms, const char *wire);
int pse_midi_in(const uint8_t *bytes, int len); /* raw MIDI 1.0 bytes, parsed by AMY */

/* Samples (the sampler): mono or stereo int16 PCM kept in memory as AMY PCM preset `preset`, played by an
 * oscillator "w7p<preset>". Any thread but the renderer; the engine must run (a stop forgets every sample).
 *  - load: `preset` must be a number nothing plays (use a new number for every load, PSE_SAMPLE_FIRST up; the
 *    built-in drum samples are below it). The data is copied; the sample may be played once this returns 0.
 *    midinote = the pitch the recording is heard at as recorded. A sample goes round from loop_end back to
 *    loop_start for as long as its note is held: loop_end 0 = the whole sample, -1 = it never goes round.
 *  - unload: done by the renderer at its next block: oscillators still playing it are stopped, then it is
 *    freed. Point the oscillators at their new preset before this (the queue keeps the order).
 * -1 = not running, bad arguments or no memory. */
#define PSE_SAMPLE_FIRST 1000
#define PSE_SAMPLE_MAX_FRAMES (48000 * 60)
int pse_sample_load(int preset, const int16_t *pcm, int frames, int channels, int sample_rate,
                    float midinote, int loop_start, int loop_end);
int pse_sample_unload(int preset);
int pse_sample_bytes(void);               /* memory held by loaded samples */

/* Render frames of interleaved stereo int16 (offline mode, or by the output callback). */
int pse_render(int16_t *out, int frames);
/* The room's output renders the synth (one clock, 2026-12-22): while external is on, the synth has no output of its
 * own; whoever feeds the room's speakers calls pse_pull for each of its blocks, and the engine makes exactly what
 * that output plays. (It was a ring between two outputs on two clocks: the instrument's stems ran dry or were
 * dropped several times a second, heard as crackle.) Taking over closes the synth's own stream; giving back opens
 * it again where the clock stands. Blocks: not for a real-time thread. 0, or the error of the reopened output.
 * pse_pull: `frames` of the stereo mix and of the captured buses 4..7 (post effects, mono); any number of frames.
 * Never waits. Returns a bit per bus that was captured, or -1 (silence) when the engine is off or being started.
 * After each pull say when it will be heard: pse_note_presentation(pse_rendered_frames(), ns). One puller. */
int pse_external(int on);
int pse_external_on(void);
int pse_pull(float *left, float *right, float *const stems[4], int frames);
int64_t pse_rendered_frames(void);
/* Final PCM and routed stems only; taps and rendering are unchanged. */
void pse_output_mute(int enabled);
int pse_output_muted(void);

uint64_t pse_clock_ms(void);               /* AMY time of the next block to be rendered */
int64_t pse_ms_for_monotonic_ns(int64_t ns); /* AMY ms heard at CLOCK_MONOTONIC ns; -1 unknown */

/* Newest `frames` samples of the mono mix (float -1..1), oldest first. Returns frames copied;
 * *end_frame = output frame index just after the last sample (for timestamping). */
int pse_tap_read(float *dst, int frames, int64_t *end_frame);

/* Read-only light telemetry: 4 parts x 3 stages x (RMS + 64 waveform points).
 * Stage0 includes native envelopes before root filter, stage1 after filter, stage2 post-FX. */
void pse_light_enable(int enabled);
uint64_t pse_light_silence_ms(void);
int pse_light_read(float *dst, int count);
void pse_stats(pse_stats_t *s);
void pse_stats_reset(void);

/* Output-side hooks used by pse_aaudio.c. */
void pse_note_presentation(int64_t frame_pos, int64_t mono_ns); /* from AAudioStream_getTimestamp */
void pse_note_output(int32_t burst, int32_t buffer, int32_t capacity, int32_t xruns,
                     int32_t perf_mode, int32_t sharing_mode, double latency_ms);
int pse_output_open(const pse_config *cfg, int sample_rate, int64_t first_frame); /* pse_aaudio.c */
void pse_output_close(void);

#ifdef __cplusplus
}
#endif
#endif
