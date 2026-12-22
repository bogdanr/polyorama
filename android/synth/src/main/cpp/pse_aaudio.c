/* AAudio output for the synth engine (pse.h): low-latency stream whose data callback renders
 * AMY directly, plus a monitor thread that publishes presentation timestamps and stream stats.
 *
 * Callback rules: no locks that a producer can hold for long, no allocation, no logging.
 * pse_render() only try-locks the input queue, so the callback never waits on a sender.
 * A disconnect (e.g. audio route change) is handled by reopening the stream from the monitor
 * thread; AAudio forbids doing it in the error callback itself.
 */
#include "pse.h"

#include <aaudio/AAudio.h>
#include <android/log.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define TAG "polyorama-synth"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

void pse_set_error(const char *msg); /* pse.c */

static AAudioStream *stream;
static pse_config ocfg;
static int orate;
static pthread_t mon;
static atomic_int mon_run, reopen;
static _Atomic int64_t frames_rendered;
/* buffer_bursts 0 = auto: start at one burst and add one per underrun (Oboe's latency tuner). The
 * HY300 mixes every 20 ms, the HY450 every 40 ms: a fixed size is either too big on one or crackles
 * on the other. The learned size survives a reopen. */
static int32_t learned_frames, seen_xruns;
/* Starting always underruns (the HY450's mixer takes 40 ms at once: p4 went 960 -> 2880 in 0.1 s),
 * and one CPU spike is not a reason to add latency for good: ignore the first second (and the one
 * after each grow), then grow only when underruns come back within 30 s (a crackle every 10 s ruins music). */
static int64_t opened_ns, last_xrun_ns;

static int64_t mono_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
}

static aaudio_data_callback_result_t on_data(AAudioStream *s, void *user, void *audio, int32_t n) {
    (void)s;
    (void)user;
    pse_render((int16_t *)audio, n);
    atomic_fetch_add_explicit(&frames_rendered, n, memory_order_relaxed);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void on_error(AAudioStream *s, void *user, aaudio_result_t err) {
    (void)s;
    (void)user;
    if (err == AAUDIO_ERROR_DISCONNECTED) atomic_store(&reopen, 1);
}

static int open_stream_with_capacity(int retry_capacity) {
    AAudioStreamBuilder *b;
    aaudio_result_t r = AAudio_createStreamBuilder(&b);
    if (r != AAUDIO_OK) return r;
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(b, 2);
    AAudioStreamBuilder_setSampleRate(b, orate); /* AMY's rate; AAudio resamples if it must */
    AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setContentType(b, AAUDIO_CONTENT_TYPE_MUSIC);
    if (ocfg.low_latency) {
        AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
        AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_EXCLUSIVE); /* falls back to shared */
    }
    /* Room for the auto buffer to grow: Android's legacy path otherwise caps it at two bursts (964
     * frames on a 10 ms mixer, p4 2026-11-02: crackled at the cap). 40 ms; 100 ms made it pick
     * 960-frame bursts instead of 482. */
    if (ocfg.buffer_bursts <= 0) AAudioStreamBuilder_setBufferCapacityInFrames(b, retry_capacity > 0 ? retry_capacity : orate / 25);
    AAudioStreamBuilder_setDataCallback(b, on_data, NULL);
    AAudioStreamBuilder_setErrorCallback(b, on_error, NULL);
    r = AAudioStreamBuilder_openStream(b, &stream);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) {
        stream = NULL;
        return r;
    }
    int32_t burst = AAudioStream_getFramesPerBurst(stream);
    /* A coarse legacy callback can consume the entire two-burst capacity during one
     * scheduling stall. Allow 60 ms on this fallback only; do not enlarge fast/MMAP
     * streams or the 10 ms mixer path. This happens before starting playback. */
    if (retry_capacity == 0 && ocfg.buffer_bursts <= 0 &&
        AAudioStream_getPerformanceMode(stream) != AAUDIO_PERFORMANCE_MODE_LOW_LATENCY &&
        burst >= orate / 50 && AAudioStream_getBufferCapacityInFrames(stream) <= burst * 2) {
        AAudioStream_close(stream);stream=NULL;
        aaudio_result_t retry=open_stream_with_capacity(orate * 3 / 50);
        return retry == AAUDIO_OK ? retry : open_stream_with_capacity(-1);
    }
    int bursts = ocfg.buffer_bursts > 0 ? ocfg.buffer_bursts : 1;
    int32_t want = burst * bursts;
    if (ocfg.buffer_bursts <= 0 && learned_frames > want) want = learned_frames;
    AAudioStream_setBufferSizeInFrames(stream, want);
    seen_xruns = AAudioStream_getXRunCount(stream);
    opened_ns = mono_ns();
    last_xrun_ns = 0;
    r = AAudioStream_requestStart(stream);
    if (r != AAUDIO_OK) {
        AAudioStream_close(stream);
        stream = NULL;
        return r;
    }
    LOGI("aaudio open: rate %d burst %d buffer %d cap %d perf %d share %d",
         AAudioStream_getSampleRate(stream), burst, AAudioStream_getBufferSizeInFrames(stream),
         AAudioStream_getBufferCapacityInFrames(stream), AAudioStream_getPerformanceMode(stream),
         AAudioStream_getSharingMode(stream));
    return 0;
}

static void close_stream(void) {
    if (!stream) return;
    AAudioStream_requestStop(stream);
    AAudioStream_close(stream);
    stream = NULL;
}

/* Rendered frame n is written as stream frame n; after a reopen the stream restarts at 0, so
 * keep the offset. Underruns make the device play silence that no rendered frame matches:
 * AAudio counts those in framesRead, so the mapping self-corrects at the next timestamp. */
static int64_t frame_base;

static aaudio_result_t open_stream(void) { return open_stream_with_capacity(0); }

static void *monitor(void *arg) {
    (void)arg;
    while (atomic_load(&mon_run)) {
        if (atomic_exchange(&reopen, 0)) {
            LOGW("aaudio disconnected, reopening");
            int64_t done = atomic_load(&frames_rendered);
            close_stream();
            frame_base = done;
            if (open_stream() != 0) {
                pse_set_error("aaudio reopen failed");
                usleep(500 * 1000);
                atomic_store(&reopen, 1);
                continue;
            }
        }
        if (stream && ocfg.buffer_bursts <= 0) {
            int32_t x = AAudioStream_getXRunCount(stream);
            int64_t t = mono_ns();
            int again = 0;
            if (x > seen_xruns && t - opened_ns > 1000000000LL) {
                again = 1; /* Learn from the first post-settle underrun, not a second audible gap. */
                last_xrun_ns = t;
            }
            if (again) {
                int32_t size = AAudioStream_getBufferSizeInFrames(stream);
                int32_t cap = AAudioStream_getBufferCapacityInFrames(stream);
                if (size < cap) {
                    int32_t next = size + AAudioStream_getFramesPerBurst(stream);
                    int32_t got = AAudioStream_setBufferSizeInFrames(stream, next > cap ? cap : next);
                    if (got > 0) learned_frames = got;
                    LOGI("aaudio underrun: buffer %d -> %d frames", size, got);
                    /* The bigger buffer fills first (it underran again within 0.1 s on p4): settle again. */
                    opened_ns = t;
                    last_xrun_ns = 0;
                }
            }
            seen_xruns = x;
        }
        if (stream) {
            int64_t pos, ns;
            if (AAudioStream_getTimestamp(stream, CLOCK_MONOTONIC, &pos, &ns) == AAUDIO_OK) {
                pse_note_presentation(frame_base + pos, ns);
                int64_t written = AAudioStream_getFramesWritten(stream);
                struct timespec t;
                clock_gettime(CLOCK_MONOTONIC, &t);
                int64_t now = (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
                /* Next frame written is heard at ns + (written - pos)/rate; now is "written". */
                double lat = (double)(written - pos) * 1000.0 / orate - (double)(now - ns) / 1e6;
                pse_note_output(AAudioStream_getFramesPerBurst(stream),
                                AAudioStream_getBufferSizeInFrames(stream),
                                AAudioStream_getBufferCapacityInFrames(stream),
                                AAudioStream_getXRunCount(stream),
                                AAudioStream_getPerformanceMode(stream),
                                AAudioStream_getSharingMode(stream), lat);
            }
        }
        usleep(100 * 1000);
    }
    return NULL;
}

int pse_output_open(const pse_config *cfg, int sample_rate, int64_t first_frame) {
    ocfg = *cfg;
    orate = sample_rate;
    frame_base = first_frame;
    atomic_store(&frames_rendered, first_frame);
    atomic_store(&reopen, 0);
    int r = open_stream();
    if (r != 0) {
        char m[96];
        snprintf(m, sizeof m, "aaudio open: %s", AAudio_convertResultToText(r));
        pse_set_error(m);
        return r < 0 ? r : -1;
    }
    atomic_store(&mon_run, 1);
    pthread_create(&mon, NULL, monitor, NULL);
    return 0;
}

void pse_output_close(void) {
    if (atomic_exchange(&mon_run, 0)) pthread_join(mon, NULL);
    close_stream();
}
