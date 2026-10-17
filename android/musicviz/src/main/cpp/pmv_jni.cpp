/*
 * JNI for io.github.bogdanr.polyorama.musicviz.ProjectMNative: one projectM instance + playlist
 * per handle. Every call except pushPcm() must run on the GL thread that owns the context
 * (projectM is not thread-safe). pushPcm() may be called from any thread: samples go into a
 * small locked ring that render() drains into projectM before drawing, so audio sources
 * (the synth tap, a media player, a microphone) never touch GL state.
 */
#include <jni.h>
#include <android/log.h>
#include <GLES3/gl3.h>

#include <projectM-4/projectM.h>
#include <projectM-4/playlist.h>

#include <algorithm>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define TAG "polyorama-viz"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define FN(name) Java_io_github_bogdanr_polyorama_musicviz_ProjectMNative_##name

namespace {

struct Viz {
    projectm_handle pm = nullptr;
    projectm_playlist_handle pl = nullptr;
    std::mutex mu;              // ring only
    std::vector<float> ring;    // interleaved stereo
    size_t head = 0, fill = 0;  // in frames
    std::vector<float> scratch;
    JavaVM *vm = nullptr;
    jobject listener = nullptr; // global ref, ProjectMNative.Listener
    jmethodID onSwitched = nullptr, onFailed = nullptr;
    std::string current;
};

Viz *V(jlong h) { return reinterpret_cast<Viz *>(h); }

JNIEnv *envFor(Viz *v) {
    JNIEnv *env = nullptr;
    if (v->vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return nullptr;
    return env;
}

void switched(bool hard, unsigned int index, void *user) {
    Viz *v = static_cast<Viz *>(user);
    char *item = projectm_playlist_item(v->pl, index);
    v->current = item ? item : "";
    if (item) projectm_playlist_free_string(item);
    JNIEnv *env = envFor(v);
    if (!env || !v->listener) return;
    jstring s = env->NewStringUTF(v->current.c_str());
    env->CallVoidMethod(v->listener, v->onSwitched, (jint)index, s, (jboolean)hard);
    env->DeleteLocalRef(s);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void failed(const char *file, const char *msg, void *user) {
    Viz *v = static_cast<Viz *>(user);
    LOGW("preset failed: %s: %s", file ? file : "?", msg ? msg : "?");
    JNIEnv *env = envFor(v);
    if (!env || !v->listener) return;
    jstring f = env->NewStringUTF(file ? file : "");
    jstring m = env->NewStringUTF(msg ? msg : "");
    env->CallVoidMethod(v->listener, v->onFailed, f, m);
    env->DeleteLocalRef(f);
    env->DeleteLocalRef(m);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void drain(Viz *v) {
    size_t n;
    {
        std::lock_guard<std::mutex> g(v->mu);
        n = v->fill;
        if (!n) return;
        size_t cap = v->ring.size() / 2;
        v->scratch.resize(n * 2);
        size_t start = (v->head + cap - n) % cap;
        for (size_t i = 0; i < n; i++) {
            size_t k = ((start + i) % cap) * 2;
            v->scratch[i * 2] = v->ring[k];
            v->scratch[i * 2 + 1] = v->ring[k + 1];
        }
        v->fill = 0;
    }
    size_t max = projectm_pcm_get_max_samples();
    const float *p = v->scratch.data();
    if (n > max) { p += (n - max) * 2; n = max; } // only the newest matter for this frame
    projectm_pcm_add_float(v->pm, p, (unsigned)n, PROJECTM_STEREO);
}

} // namespace

extern "C" {

/* Needs a current GLES 3 context. Returns 0 on failure. */
JNIEXPORT jlong JNICALL FN(create)(JNIEnv *env, jclass, jint w, jint h, jint meshX, jint meshY,
                                   jint fps, jobjectArray textureDirs, jobject listener) {
    auto *v = new Viz();
    v->pm = projectm_create();
    if (!v->pm) {
        LOGW("projectm_create failed (no GLES3 context?)");
        delete v;
        return 0;
    }
    env->GetJavaVM(&v->vm);
    projectm_set_window_size(v->pm, (size_t)w, (size_t)h);
    projectm_set_mesh_size(v->pm, (size_t)meshX, (size_t)meshY);
    projectm_set_fps(v->pm, fps);
    projectm_set_aspect_correction(v->pm, true);
    if (textureDirs) {
        jsize n = env->GetArrayLength(textureDirs);
        std::vector<std::string> keep;
        std::vector<const char *> dirs;
        for (jsize i = 0; i < n; i++) {
            auto s = (jstring)env->GetObjectArrayElement(textureDirs, i);
            const char *c = env->GetStringUTFChars(s, nullptr);
            keep.emplace_back(c);
            env->ReleaseStringUTFChars(s, c);
            env->DeleteLocalRef(s);
        }
        for (auto &k : keep) dirs.push_back(k.c_str());
        if (!dirs.empty()) projectm_set_texture_search_paths(v->pm, dirs.data(), dirs.size());
    }
    v->ring.assign(2 * 8192, 0.f);
    v->pl = projectm_playlist_create(v->pm);
    projectm_playlist_set_preset_switched_event_callback(v->pl, switched, v);
    projectm_playlist_set_preset_switch_failed_event_callback(v->pl, failed, v);
    projectm_playlist_set_retry_count(v->pl, 5);
    if (listener) {
        v->listener = env->NewGlobalRef(listener);
        jclass c = env->GetObjectClass(listener);
        v->onSwitched = env->GetMethodID(c, "onPresetSwitched", "(ILjava/lang/String;Z)V");
        v->onFailed = env->GetMethodID(c, "onPresetFailed", "(Ljava/lang/String;Ljava/lang/String;)V");
    }
    int a, b, c;
    projectm_get_version_components(&a, &b, &c);
    LOGI("projectM %d.%d.%d %dx%d mesh %dx%d fps %d", a, b, c, w, h, meshX, meshY, fps);
    return reinterpret_cast<jlong>(v);
}

JNIEXPORT void JNICALL FN(destroy)(JNIEnv *env, jclass, jlong h) {
    Viz *v = V(h);
    if (!v) return;
    if (v->pl) projectm_playlist_destroy(v->pl);
    if (v->pm) projectm_destroy(v->pm);
    if (v->listener) env->DeleteGlobalRef(v->listener);
    delete v;
}

JNIEXPORT void JNICALL FN(setSize)(JNIEnv *, jclass, jlong h, jint w, jint hh) {
    projectm_set_window_size(V(h)->pm, (size_t)w, (size_t)hh);
    projectm_hy300_set_output(V(h)->pm, 0, 0, 0);
}

/* Presets render at rw x rh; the final copy upscales into the bound surface's ow x oh
 * (HY300 PATCH 0002, bilinear, no extra pass). */
JNIEXPORT void JNICALL FN(setRenderSize)(JNIEnv *, jclass, jlong h, jint rw, jint rh, jint ow, jint oh) {
    projectm_set_window_size(V(h)->pm, (size_t)rw, (size_t)rh);
    projectm_hy300_set_output(V(h)->pm, 0, (size_t)ow, (size_t)oh);
}

JNIEXPORT void JNICALL FN(render)(JNIEnv *, jclass, jlong h) {
    Viz *v = V(h);
    drain(v);
    projectm_opengl_render_frame(v->pm);
}

/* Any thread. interleaved: frames*channels floats, channels 1 or 2. */
JNIEXPORT void JNICALL FN(pushPcm)(JNIEnv *env, jclass, jlong h, jfloatArray a, jint frames,
                                   jint channels) {
    Viz *v = V(h);
    if (!v || frames <= 0 || (channels != 1 && channels != 2)) return;
    if (env->GetArrayLength(a) < frames * channels) return;
    auto *p = static_cast<float *>(env->GetPrimitiveArrayCritical(a, nullptr));
    {
        std::lock_guard<std::mutex> g(v->mu);
        size_t cap = v->ring.size() / 2;
        for (jint i = 0; i < frames; i++) {
            float l = p[i * channels], r = channels == 2 ? p[i * 2 + 1] : l;
            v->ring[v->head * 2] = l;
            v->ring[v->head * 2 + 1] = r;
            v->head = (v->head + 1) % cap;
        }
        v->fill = std::min(cap, v->fill + (size_t)frames);
    }
    env->ReleasePrimitiveArrayCritical(a, p, JNI_ABORT);
}

JNIEXPORT void JNICALL FN(setParams)(JNIEnv *, jclass, jlong h, jfloat beatSensitivity,
                                     jdouble presetSeconds, jdouble softCutSeconds,
                                     jboolean hardCuts, jdouble hardCutSeconds,
                                     jfloat hardCutSensitivity, jint fps) {
    projectm_handle pm = V(h)->pm;
    projectm_set_beat_sensitivity(pm, beatSensitivity);
    projectm_set_preset_duration(pm, presetSeconds);
    projectm_set_soft_cut_duration(pm, softCutSeconds);
    projectm_set_hard_cut_enabled(pm, hardCuts);
    projectm_set_hard_cut_duration(pm, hardCutSeconds);
    projectm_set_hard_cut_sensitivity(pm, hardCutSensitivity);
    projectm_set_fps(pm, fps);
}

JNIEXPORT void JNICALL FN(setFps)(JNIEnv *, jclass, jlong h, jint fps) {
    projectm_set_fps(V(h)->pm, fps);
}

JNIEXPORT void JNICALL FN(setMesh)(JNIEnv *, jclass, jlong h, jint x, jint y) {
    projectm_set_mesh_size(V(h)->pm, (size_t)x, (size_t)y);
}

JNIEXPORT void JNICALL FN(setLocked)(JNIEnv *, jclass, jlong h, jboolean locked) {
    projectm_set_preset_locked(V(h)->pm, locked);
}

/* "idle://" is projectM's built-in preset; anything else is a .milk file path. */
JNIEXPORT void JNICALL FN(loadPresetFile)(JNIEnv *env, jclass, jlong h, jstring path, jboolean smooth) {
    const char *c = env->GetStringUTFChars(path, nullptr);
    V(h)->current = c;
    projectm_load_preset_file(V(h)->pm, c, smooth);
    env->ReleaseStringUTFChars(path, c);
}

JNIEXPORT void JNICALL FN(loadPresetData)(JNIEnv *env, jclass, jlong h, jstring data, jboolean smooth) {
    const char *c = env->GetStringUTFChars(data, nullptr);
    V(h)->current = "<data>";
    projectm_load_preset_data(V(h)->pm, c, smooth);
    env->ReleaseStringUTFChars(data, c);
}

JNIEXPORT jint JNICALL FN(playlistAddPath)(JNIEnv *env, jclass, jlong h, jstring path, jboolean recurse) {
    const char *c = env->GetStringUTFChars(path, nullptr);
    uint32_t n = projectm_playlist_add_path(V(h)->pl, c, recurse, false);
    env->ReleaseStringUTFChars(path, c);
    return (jint)n;
}

JNIEXPORT jboolean JNICALL FN(playlistAdd)(JNIEnv *env, jclass, jlong h, jstring path) {
    const char *c = env->GetStringUTFChars(path, nullptr);
    bool ok = projectm_playlist_add_preset(V(h)->pl, c, false);
    env->ReleaseStringUTFChars(path, c);
    return ok;
}

JNIEXPORT void JNICALL FN(playlistClear)(JNIEnv *, jclass, jlong h) { projectm_playlist_clear(V(h)->pl); }

JNIEXPORT jint JNICALL FN(playlistSize)(JNIEnv *, jclass, jlong h) {
    return (jint)projectm_playlist_size(V(h)->pl);
}

JNIEXPORT void JNICALL FN(playlistShuffle)(JNIEnv *, jclass, jlong h, jboolean on) {
    projectm_playlist_set_shuffle(V(h)->pl, on);
}

/* dir: 1 next, -1 previous, 0 = set position `pos`. Returns the new position. */
JNIEXPORT jint JNICALL FN(playlistGo)(JNIEnv *, jclass, jlong h, jint dir, jint pos, jboolean hard) {
    Viz *v = V(h);
    if (projectm_playlist_size(v->pl) == 0) return -1;
    if (dir > 0) return (jint)projectm_playlist_play_next(v->pl, hard);
    if (dir < 0) return (jint)projectm_playlist_play_previous(v->pl, hard);
    return (jint)projectm_playlist_set_position(v->pl, (uint32_t)pos, hard);
}

JNIEXPORT jstring JNICALL FN(current)(JNIEnv *env, jclass, jlong h) {
    return env->NewStringUTF(V(h)->current.c_str());
}

JNIEXPORT jstring JNICALL FN(version)(JNIEnv *env, jclass) {
    char *s = projectm_get_version_string();
    jstring r = env->NewStringUTF(s ? s : "?");
    if (s) projectm_free_string(s);
    return r;
}

} // extern "C"
