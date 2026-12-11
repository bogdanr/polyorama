/* JNI for io.github.bogdanr.polyorama.brain.BrainNative (ubm.h). Inputs and outputs are copied
 * through buffers allocated at load, so an encode call allocates nothing and holds no JVM array
 * pinned while it runs. */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "ubm.h"

#define FN(name) Java_io_github_bogdanr_polyorama_brain_BrainNative_##name
#define EXPORT __attribute__((visibility("default"))) JNIEXPORT

typedef struct {
    ubm *m;
    float *x, *pos, *tokens, *registers;
} H;

static void throw_io(JNIEnv *env, const char *msg) {
    jclass c = (*env)->FindClass(env, "java/io/IOException");
    if (c) (*env)->ThrowNew(env, c, msg);
}

static void h_free(H *h) {
    if (!h) return;
    ubm_free(h->m);
    free(h->x);
    free(h->pos);
    free(h->tokens);
    free(h->registers);
    free(h);
}

EXPORT jlong JNICALL FN(load)(JNIEnv *env, jclass c, jstring path) {
    (void)c;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (!p) return 0;
    char err[256] = {0};
    ubm *m = ubm_load_file(p, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (!m) {
        throw_io(env, err[0] ? err : "cannot load model");
        return 0;
    }
    H *h = calloc(1, sizeof *h);
    size_t ns = (size_t)ubm_max_samples(m), D = (size_t)ubm_dim(m);
    size_t nt = (size_t)UBM_CHANNELS * ns / (size_t)ubm_patch(m);
    if (h) {
        h->m = m;
        h->x = malloc(UBM_CHANNELS * ns * 4);
        h->pos = malloc(UBM_CHANNELS * 3 * 4);
        h->tokens = malloc(nt * D * 4);
        h->registers = malloc((size_t)(ubm_registers(m) ? ubm_registers(m) : 1) * D * 4);
    }
    if (!h || !h->x || !h->pos || !h->tokens || !h->registers) {
        if (h) h_free(h);
        else ubm_free(m);
        throw_io(env, "out of memory");
        return 0;
    }
    return (jlong)(intptr_t)h;
}

EXPORT void JNICALL FN(free)(JNIEnv *env, jclass c, jlong p) {
    (void)env;
    (void)c;
    h_free((H *)(intptr_t)p);
}

/* [dim, depth, heads, registers, patch, maxSamples, int8] */
EXPORT void JNICALL FN(info)(JNIEnv *env, jclass c, jlong p, jintArray out) {
    (void)c;
    ubm *m = ((H *)(intptr_t)p)->m;
    jint v[7] = {ubm_dim(m), ubm_depth(m), ubm_heads(m), ubm_registers(m), ubm_patch(m), ubm_max_samples(m), ubm_int8(m)};
    (*env)->SetIntArrayRegion(env, out, 0, 7, v);
}

EXPORT jstring JNICALL FN(header)(JNIEnv *env, jclass c, jlong p) {
    (void)c;
    return (*env)->NewStringUTF(env, ubm_header(((H *)(intptr_t)p)->m));
}

EXPORT jboolean JNICALL FN(musePositions)(JNIEnv *env, jclass c, jlong p, jfloatArray out) {
    (void)c;
    float pos[UBM_CHANNELS * 3];
    if (!ubm_muse_positions(((H *)(intptr_t)p)->m, pos)) return JNI_FALSE;
    (*env)->SetFloatArrayRegion(env, out, 0, UBM_CHANNELS * 3, pos);
    return JNI_TRUE;
}

EXPORT jint JNICALL FN(setThreads)(JNIEnv *env, jclass c, jlong p, jint n) {
    (void)env;
    (void)c;
    return ubm_set_threads(((H *)(intptr_t)p)->m, n);
}

EXPORT jboolean JNICALL FN(neon)(JNIEnv *env, jclass c) {
    (void)env;
    (void)c;
    return ubm_neon() ? JNI_TRUE : JNI_FALSE;
}

/* Of the last encode: [elapsed ms, CPU ms of all its threads, stage ms x UBM_STAGES]. */
EXPORT void JNICALL FN(stats)(JNIEnv *env, jclass c, jlong p, jdoubleArray out) {
    (void)c;
    double v[2 + UBM_STAGES];
    ubm_last_stats(((H *)(intptr_t)p)->m, &v[0], &v[1], v + 2);
    (*env)->SetDoubleArrayRegion(env, out, 0, 2 + UBM_STAGES, v);
}

EXPORT jstring JNICALL FN(stageName)(JNIEnv *env, jclass c, jint i) {
    (void)c;
    return (*env)->NewStringUTF(env, ubm_stage_name(i));
}

/* x: 4 * nsamples floats (channel rows), pos: 12, tokens: 4 * nsamples / patch * dim (or null),
 * registers: registers * dim (or null). Returns 0, or -1 for a bad nsamples. */
EXPORT jint JNICALL FN(encode)(JNIEnv *env, jclass c, jlong p, jfloatArray x, jint nsamples, jfloatArray pos,
                               jfloatArray tokens, jfloatArray registers) {
    (void)c;
    H *h = (H *)(intptr_t)p;
    ubm *m = h->m;
    if (nsamples <= 0 || nsamples > ubm_max_samples(m) || nsamples % ubm_patch(m)) return -1;
    (*env)->GetFloatArrayRegion(env, x, 0, UBM_CHANNELS * nsamples, h->x);
    (*env)->GetFloatArrayRegion(env, pos, 0, UBM_CHANNELS * 3, h->pos);
    if ((*env)->ExceptionCheck(env)) return -1;
    int rc = ubm_encode(m, h->x, nsamples, h->pos, h->tokens, h->registers);
    if (rc) return rc;
    jsize D = ubm_dim(m), nt = UBM_CHANNELS * nsamples / ubm_patch(m);
    if (tokens) (*env)->SetFloatArrayRegion(env, tokens, 0, nt * D, h->tokens);
    if (registers) (*env)->SetFloatArrayRegion(env, registers, 0, ubm_registers(m) * D, h->registers);
    return (*env)->ExceptionCheck(env) ? -1 : 0;
}
