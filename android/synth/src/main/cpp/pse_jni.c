/* JNI for io.github.bogdanr.polyorama.synth.SynthNative: a thin mirror of pse.h. */
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "pse.h"
#include "pse_room.h"

#define FN(name) Java_io_github_bogdanr_polyorama_synth_SynthNative_##name

/* cfg: output, maxOscs, maxVoices, reverb, chorus, echo, defaultSynths, tapFrames, lowLatency,
 * bufferBursts (SynthNative.CFG_*). */
JNIEXPORT jint JNICALL FN(start)(JNIEnv *env, jclass cls, jintArray cfg) {
    (void)cls;
    pse_config c = pse_default_config();
    jint v[10];
    if ((*env)->GetArrayLength(env, cfg) < 10) return -100;
    (*env)->GetIntArrayRegion(env, cfg, 0, 10, v);
    c.output = v[0];
    c.max_oscs = v[1];
    c.max_voices = v[2];
    c.reverb = v[3];
    c.chorus = v[4];
    c.echo = v[5];
    c.default_synths = v[6];
    c.tap_frames = v[7];
    c.low_latency = v[8];
    c.buffer_bursts = v[9];
    return pse_start(&c);
}

JNIEXPORT void JNICALL FN(stop)(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    pse_stop();
}

JNIEXPORT jstring JNICALL FN(lastError)(JNIEnv *env, jclass cls) {
    (void)cls;
    return (*env)->NewStringUTF(env, pse_last_error());
}

JNIEXPORT jint JNICALL FN(send)(JNIEnv *env, jclass cls, jstring wire) {
    (void)cls;
    const char *s = (*env)->GetStringUTFChars(env, wire, NULL);
    if (!s) return -1;
    int r = pse_send(s);
    (*env)->ReleaseStringUTFChars(env, wire, s);
    return r;
}

JNIEXPORT jint JNICALL FN(sendAt)(JNIEnv *env, jclass cls, jlong atMs, jstring wire) {
    (void)cls;
    const char *s = (*env)->GetStringUTFChars(env, wire, NULL);
    if (!s) return -1;
    int r = pse_send_at((uint64_t)atMs, s);
    (*env)->ReleaseStringUTFChars(env, wire, s);
    return r;
}

JNIEXPORT jint JNICALL FN(midiIn)(JNIEnv *env, jclass cls, jbyteArray b, jint off, jint len) {
    (void)cls;
    if (len <= 0 || len > 4096) return -1;
    uint8_t tmp[4096];
    (*env)->GetByteArrayRegion(env, b, off, len, (jbyte *)tmp);
    if ((*env)->ExceptionCheck(env)) return -1;
    return pse_midi_in(tmp, len);
}

JNIEXPORT jint JNICALL FN(render)(JNIEnv *env, jclass cls, jshortArray out, jint frames) {
    (void)cls;
    if (frames <= 0 || (*env)->GetArrayLength(env, out) < frames * 2) return -1;
    jshort *p = (*env)->GetShortArrayElements(env, out, NULL);
    int r = pse_render((int16_t *)p, frames);
    (*env)->ReleaseShortArrayElements(env, out, p, 0);
    return r;
}

JNIEXPORT jlong JNICALL FN(clockMs)(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return (jlong)pse_clock_ms();
}

JNIEXPORT jlong JNICALL FN(msForMonotonicNs)(JNIEnv *env, jclass cls, jlong ns) {
    (void)env;
    (void)cls;
    return (jlong)pse_ms_for_monotonic_ns((int64_t)ns);
}

/* Returns frames copied; endFrame[0] = output frame just after the last sample. */
JNIEXPORT jint JNICALL FN(tapRead)(JNIEnv *env, jclass cls, jfloatArray dst, jint frames,
                                   jlongArray endFrame) {
    (void)cls;
    int cap = (*env)->GetArrayLength(env, dst);
    if (frames > cap) frames = cap;
    if (frames <= 0) return 0;
    jfloat *p = (*env)->GetPrimitiveArrayCritical(env, dst, NULL);
    int64_t end = 0;
    int n = pse_tap_read(p, frames, &end);
    (*env)->ReleasePrimitiveArrayCritical(env, dst, p, 0);
    if (endFrame && (*env)->GetArrayLength(env, endFrame) > 0) {
        jlong e = end;
        (*env)->SetLongArrayRegion(env, endFrame, 0, 1, &e);
    }
    return n;
}

/* Layout: SynthNative.ST_* (doubles; counters fit exactly below 2^53). */
/* Samples: see pse.h. The array is copied into the engine's own memory. */
JNIEXPORT jint JNICALL FN(sampleLoad)(JNIEnv *env, jclass cls, jint preset, jshortArray pcm, jint frames,
                                      jint channels, jint rate, jfloat midinote, jint loopStart, jint loopEnd) {
    (void)cls;
    if (!pcm || frames < 1 || channels < 1 || (*env)->GetArrayLength(env, pcm) < frames * channels) return -1;
    jshort *p = (*env)->GetPrimitiveArrayCritical(env, pcm, NULL);
    if (!p) return -1;
    int r = pse_sample_load(preset, p, frames, channels, rate, midinote, loopStart, loopEnd);
    (*env)->ReleasePrimitiveArrayCritical(env, pcm, p, JNI_ABORT);
    return r;
}

JNIEXPORT jint JNICALL FN(sampleUnload)(JNIEnv *env, jclass cls, jint preset) {
    (void)env; (void)cls;
    return pse_sample_unload(preset);
}

JNIEXPORT jint JNICALL FN(sampleBytes)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return pse_sample_bytes();
}

JNIEXPORT void JNICALL FN(stats)(JNIEnv *env, jclass cls, jdoubleArray out, jboolean reset) {
    (void)cls;
    pse_stats_t s;
    pse_stats(&s);
    if (reset) pse_stats_reset();
    jdouble v[19] = {s.running, s.output, s.sample_rate, s.block_frames, s.channels,
                     s.render_load_avg, s.render_load_max, (double)s.blocks, (double)s.frames_out,
                     s.queue_drops, s.queue_deferred, s.xruns, s.burst_frames, s.buffer_frames,
                     s.buffer_capacity, s.perf_mode, s.sharing_mode, s.latency_ms, s.amy_oom};
    int n = (*env)->GetArrayLength(env, out);
    (*env)->SetDoubleArrayRegion(env, out, 0, n < 19 ? n : 19, v);
}

JNIEXPORT void JNICALL FN(busCapture)(JNIEnv *env, jclass cls, jboolean enabled) {
    (void)env; (void)cls; pse_bus_capture(enabled);
}
JNIEXPORT void JNICALL FN(tapsSelect)(JNIEnv *env, jclass cls, jint bus) {
    (void)env; (void)cls;
    pse_taps_select(bus);
}

JNIEXPORT jint JNICALL FN(tapsRead)(JNIEnv *env, jclass cls, jint stage, jfloatArray dst, jint frames, jlongArray endFrame) {
    (void)cls;
    int cap = (*env)->GetArrayLength(env, dst); if (frames > cap) frames = cap;
    if (frames < 1) return 0;
    int64_t end = 0;
    jfloat *p = (*env)->GetFloatArrayElements(env, dst, NULL);
    int n = pse_taps_read(stage, p, frames, &end);
    (*env)->ReleaseFloatArrayElements(env, dst, p, 0);
    if (endFrame && (*env)->GetArrayLength(env, endFrame) > 0) { jlong e = end; (*env)->SetLongArrayRegion(env, endFrame, 0, 1, &e); }
    return n;
}

JNIEXPORT jint JNICALL FN(busRead)(JNIEnv *env, jclass cls, jint bus, jfloatArray dst, jint frames, jlongArray cursor) {
    (void)cls;
    if (!cursor || (*env)->GetArrayLength(env,cursor)<1 || frames<1) return 0;
    int cap=(*env)->GetArrayLength(env,dst); if(frames>cap)frames=cap;
    jlong pos; (*env)->GetLongArrayRegion(env,cursor,0,1,&pos);
    int64_t at=pos;
    jfloat *p=(*env)->GetFloatArrayElements(env,dst,NULL);
    int n=pse_bus_read(bus,p,frames,&at);
    (*env)->ReleaseFloatArrayElements(env,dst,p,0);
    pos=at; (*env)->SetLongArrayRegion(env,cursor,0,1,&pos);
    return n;
}

JNIEXPORT void JNICALL FN(lightEnable)(JNIEnv *env, jclass cls, jboolean enabled) {
    (void)env; (void)cls; pse_light_enable(enabled);
}
JNIEXPORT jint JNICALL FN(lightRead)(JNIEnv *env, jclass cls, jfloatArray dst) {
    (void)cls;
    int n=(*env)->GetArrayLength(env,dst);
    jfloat *p=(*env)->GetFloatArrayElements(env,dst,NULL);
    int read=pse_light_read(p,n);
    (*env)->ReleaseFloatArrayElements(env,dst,p,0);
    return read;
}

/* The room's output renders the synth: pse.h (external, pull) and pse_room.h (the live output on the card itself). */
JNIEXPORT jint JNICALL FN(external)(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls; return pse_external(on);
}
JNIEXPORT jboolean JNICALL FN(externalOn)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls; return pse_external_on() ? JNI_TRUE : JNI_FALSE;
}
/* stems: four buses one after the other, `frames` each. One thread calls this (static buffers: the engine renders for
 * milliseconds, no array may be held that long). */
#define PULL_MAX 1920
JNIEXPORT jint JNICALL FN(pull)(JNIEnv *env, jclass cls, jfloatArray left, jfloatArray right, jfloatArray stems, jint frames) {
    (void)cls;
    static float l[PULL_MAX], r[PULL_MAX], s[4][PULL_MAX];
    float *sp[4] = {s[0], s[1], s[2], s[3]};
    if (frames < 1 || frames > PULL_MAX || (*env)->GetArrayLength(env, left) < frames || (*env)->GetArrayLength(env, right) < frames
        || (*env)->GetArrayLength(env, stems) < 4 * frames) return -1;
    int got = pse_pull(l, r, sp, frames);
    if (got < 0) return got;
    (*env)->SetFloatArrayRegion(env, left, 0, frames, l);
    (*env)->SetFloatArrayRegion(env, right, 0, frames, r);
    for (int b = 0; b < 4; b++) if (got & (1 << b)) (*env)->SetFloatArrayRegion(env, stems, b * frames, frames, s[b]);
    return got;
}
/* What has been pulled so far is heard in full at CLOCK_MONOTONIC ns. */
JNIEXPORT void JNICALL FN(pulledHeardAt)(JNIEnv *env, jclass cls, jlong ns) {
    (void)env; (void)cls; pse_note_presentation(pse_rendered_frames(), ns);
}

JNIEXPORT jint JNICALL FN(liveOpen)(JNIEnv *env, jclass cls, jstring node, jint channels, jint period, jint periods, jbyteArray plan) {
    (void)cls;
    jbyte p[2048];
    int n = (*env)->GetArrayLength(env, plan);
    if (n > (int)sizeof p) return -22;
    (*env)->GetByteArrayRegion(env, plan, 0, n, p);
    const char *path = (*env)->GetStringUTFChars(env, node, NULL);
    if (!path) return -12;
    int r = pse_room_open(path, channels, period, periods, (const uint8_t *)p, n);
    (*env)->ReleaseStringUTFChars(env, node, path);
    return r;
}
JNIEXPORT void JNICALL FN(liveClose)(JNIEnv *env, jclass cls) { (void)env; (void)cls; pse_room_close(); }
JNIEXPORT jint JNICALL FN(liveTid)(JNIEnv *env, jclass cls) { (void)env; (void)cls; return pse_room_tid(); }
JNIEXPORT jint JNICALL FN(livePlan)(JNIEnv *env, jclass cls, jbyteArray plan) {
    (void)cls;
    jbyte p[2048];
    int n = (*env)->GetArrayLength(env, plan);
    if (n > (int)sizeof p) return -22;
    (*env)->GetByteArrayRegion(env, plan, 0, n, p);
    return pse_room_plan((const uint8_t *)p, n);
}
JNIEXPORT void JNICALL FN(livePlace)(JNIEnv *env, jclass cls, jint bus, jfloatArray gains) {
    (void)cls;
    jfloat g[PSE_ROOM_SPEAKERS];
    if (!gains || (*env)->GetArrayLength(env, gains) < PSE_ROOM_SPEAKERS) { pse_room_place(bus, NULL); return; }
    (*env)->GetFloatArrayRegion(env, gains, 0, PSE_ROOM_SPEAKERS, g);
    pse_room_place(bus, g);
}
JNIEXPORT void JNICALL FN(liveVolume)(JNIEnv *env, jclass cls, jfloat v) { (void)env; (void)cls; pse_room_volume(v); }
JNIEXPORT jint JNICALL FN(liveFeed)(JNIEnv *env, jclass cls, jfloatArray pcm, jint offFrames, jint frames, jint channels) {
    (void)cls;
    if (frames < 1 || (*env)->GetArrayLength(env, pcm) < (offFrames + frames) * channels) return -1;
    jfloat *p = (*env)->GetPrimitiveArrayCritical(env, pcm, NULL);
    if (!p) return -1;
    int r = pse_room_feed(p + offFrames * channels, frames);
    (*env)->ReleasePrimitiveArrayCritical(env, pcm, p, JNI_ABORT);
    return r;
}
JNIEXPORT jlong JNICALL FN(liveFeedHeard)(JNIEnv *env, jclass cls) { (void)env; (void)cls; return pse_room_feed_heard(); }
JNIEXPORT void JNICALL FN(liveFeedOn)(JNIEnv *env, jclass cls, jboolean on) { (void)env; (void)cls; pse_room_feed_on(on); }
/* Layout: Synth.LiveStats. */
JNIEXPORT void JNICALL FN(liveStats)(JNIEnv *env, jclass cls, jdoubleArray out, jboolean reset) {
    (void)cls;
    pse_room_stats_t s;
    pse_room_stats(&s, reset);
    jdouble v[13] = {s.state, s.error, s.period, s.periods, s.xruns, s.feed_short, s.feed_waiting, s.delay_ms,
                     s.block_max_us, s.late_max_us, s.cpu_pct, s.limiter, (double)s.frames};
    int n = (*env)->GetArrayLength(env, out);
    (*env)->SetDoubleArrayRegion(env, out, 0, n < 13 ? n : 13, v);
}
JNIEXPORT void JNICALL FN(liveSilent)(JNIEnv *env, jclass cls, jboolean on) { (void)env; (void)cls; pse_room_silent(on); }
JNIEXPORT jint JNICALL FN(liveTee)(JNIEnv *env, jclass cls, jint seconds) { (void)env; (void)cls; return pse_room_tee_start(seconds); }
/* 0 none, 1 running; done: when its first frame was heard (CLOCK_MONOTONIC ns). */
JNIEXPORT jlong JNICALL FN(liveTeeDone)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    int64_t ns = 0;
    int st = pse_room_tee_state(&ns);
    return st == 2 ? (jlong)ns : st;
}
JNIEXPORT jint JNICALL FN(liveTeeTake)(JNIEnv *env, jclass cls, jint fd) { (void)env; (void)cls; return pse_room_tee_take(fd); }

JNIEXPORT void JNICALL FN(outputMute)(JNIEnv *env, jclass cls, jboolean enabled) {
    (void)env; (void)cls; pse_output_mute(enabled);
}
JNIEXPORT jboolean JNICALL FN(outputMuted)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls; return pse_output_muted() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL FN(lightSilenceMs)(JNIEnv *env, jclass cls) {
    (void)env;(void)cls;return (jlong)pse_light_silence_ms();
}
