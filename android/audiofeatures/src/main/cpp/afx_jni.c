/* JNI for io.github.bogdanr.polyorama.audiofeatures.AudioFeaturesNative (afx.h). */
#include <jni.h>
#include <stdlib.h>

#include "afx.h"

#define FN(name) Java_io_github_bogdanr_polyorama_audiofeatures_AudioFeaturesNative_##name
#define MAX_EV 256

typedef struct {
    afx_t *a;
    afx_event ev[MAX_EV];
} H;

JNIEXPORT jlong JNICALL FN(create)(JNIEnv *env, jclass c, jint rate, jint hop, jint win,
                                   jint features, jstring method, jfloat thr, jfloat silenceDb) {
    (void)c;
    const char *m = method ? (*env)->GetStringUTFChars(env, method, NULL) : NULL;
    H *h = calloc(1, sizeof *h);
    if (h) h->a = afx_new(rate, hop, win, (unsigned)features, m, thr, silenceDb);
    if (m) (*env)->ReleaseStringUTFChars(env, method, m);
    if (h && !h->a) {
        free(h);
        h = NULL;
    }
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL FN(destroy)(JNIEnv *env, jclass c, jlong p) {
    (void)env;
    (void)c;
    H *h = (H *)(intptr_t)p;
    if (!h) return;
    afx_free(h->a);
    free(h);
}

JNIEXPORT void JNICALL FN(reset)(JNIEnv *env, jclass c, jlong p) {
    (void)env;
    (void)c;
    afx_reset(((H *)(intptr_t)p)->a);
}

/* Processes samples[off, off+n). Events go to kinds[i], pos[i], va[i], vb[i] (arrays of at least
 * MAX_EV = 256). Returns the event count. */
JNIEXPORT jint JNICALL FN(process)(JNIEnv *env, jclass c, jlong p, jfloatArray samples, jint off,
                                   jint n, jintArray kinds, jlongArray pos, jfloatArray va,
                                   jfloatArray vb) {
    (void)c;
    H *h = (H *)(intptr_t)p;
    if (n <= 0) return 0;
    jfloat *s = (*env)->GetPrimitiveArrayCritical(env, samples, NULL);
    int m = afx_process(h->a, s + off, n, h->ev, MAX_EV);
    (*env)->ReleasePrimitiveArrayCritical(env, samples, s, JNI_ABORT);
    for (int i = 0; i < m; i++) {
        jint k = h->ev[i].kind;
        jlong q = h->ev[i].pos;
        jfloat x = h->ev[i].a, y = h->ev[i].b;
        (*env)->SetIntArrayRegion(env, kinds, i, 1, &k);
        (*env)->SetLongArrayRegion(env, pos, i, 1, &q);
        (*env)->SetFloatArrayRegion(env, va, i, 1, &x);
        (*env)->SetFloatArrayRegion(env, vb, i, 1, &y);
    }
    return m;
}

/* [bpm, bpmConfidence, pitchHz, pitchConfidence, levelDb, pos, dropped] */
JNIEXPORT void JNICALL FN(state)(JNIEnv *env, jclass c, jlong p, jdoubleArray out) {
    (void)c;
    H *h = (H *)(intptr_t)p;
    afx_state s;
    afx_get_state(h->a, &s);
    jdouble v[7] = {s.bpm, s.bpm_confidence, s.pitch_hz, s.pitch_confidence, s.level_db,
                    (jdouble)s.pos, afx_dropped(h->a)};
    (*env)->SetDoubleArrayRegion(env, out, 0, 7, v);
}
