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

static int open_stream(void) {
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
    AAudioStreamBuilder_setDataCallback(b, on_data, NULL);
    AAudioStreamBuilder_setErrorCallback(b, on_error, NULL);
    r = AAudioStreamBuilder_openStream(b, &stream);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) {
        stream = NULL;
        return r;
    }
    int32_t burst = AAudioStream_getFramesPerBurst(stream);
    int bursts = ocfg.buffer_bursts > 0 ? ocfg.buffer_bursts : 2;
    AAudioStream_setBufferSizeInFrames(stream, burst * bursts);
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

int pse_output_open(const pse_config *cfg, int sample_rate) {
    ocfg = *cfg;
    orate = sample_rate;
    frame_base = 0;
    atomic_store(&frames_rendered, 0);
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
