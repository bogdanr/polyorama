/* Web entry points for :musicviz (projectM on a WebGL2 canvas, same render-size/upscale path as
 * the projector via HY300 PATCH 0002) and :audiofeatures (afx.c over aubio). Main thread only. */
#include <emscripten/emscripten.h>
#include <emscripten/html5.h>
#include <projectM-4/projectM.h>

#include <cstdio>
#include <cstring>
#include <string>

#include "afx.h"

namespace {
projectm_handle pm;
EMSCRIPTEN_WEBGL_CONTEXT_HANDLE ctx;
std::string lastError;
int failed;

void onFailed(const char *file, const char *msg, void *) {
    failed = 1;
    lastError = std::string(file ? file : "?") + ": " + (msg ? msg : "?");
}
} // namespace

extern "C" {

/* canvas: CSS selector ("#viz"). Presets render at rw x rh, the final copy upscales into the
 * canvas' ow x oh. keep: preserveDrawingBuffer (screenshots / readback, costs a copy).
 * Returns 0, or <0 if WebGL2 or projectM failed. */
EMSCRIPTEN_KEEPALIVE int viz_create(const char *canvas, int rw, int rh, int ow, int oh, int meshX,
                                    int meshY, int fps, int keep) {
    EmscriptenWebGLContextAttributes a;
    emscripten_webgl_init_context_attributes(&a);
    a.majorVersion = 2;
    a.minorVersion = 0;
    a.alpha = false;
    a.depth = false;
    a.stencil = false;
    a.antialias = false;
    a.preserveDrawingBuffer = keep != 0;
    ctx = emscripten_webgl_create_context(canvas, &a);
    if (ctx <= 0) return -1;
    emscripten_webgl_make_context_current(ctx);
    pm = projectm_create();
    if (!pm) return -2;
    projectm_set_window_size(pm, (size_t)rw, (size_t)rh);
    projectm_hy300_set_output(pm, 0, (size_t)ow, (size_t)oh);
    projectm_set_mesh_size(pm, (size_t)meshX, (size_t)meshY);
    projectm_set_fps(pm, fps);
    projectm_set_aspect_correction(pm, true);
    projectm_set_hard_cut_enabled(pm, false); /* same default as Visualizer: no full-screen flashes */
    projectm_set_preset_duration(pm, 1e9);    /* the page picks presets */
    projectm_set_soft_cut_duration(pm, 2.0);
    projectm_set_preset_switch_failed_event_callback(pm, onFailed, nullptr);
    return 0;
}

EMSCRIPTEN_KEEPALIVE void viz_set_size(int rw, int rh, int ow, int oh) {
    projectm_set_window_size(pm, (size_t)rw, (size_t)rh);
    projectm_hy300_set_output(pm, 0, (size_t)ow, (size_t)oh);
}

EMSCRIPTEN_KEEPALIVE void viz_set_mesh(int x, int y) { projectm_set_mesh_size(pm, (size_t)x, (size_t)y); }

/* .milk text. Returns 0 or -1 (viz_last_error() says why). */
EMSCRIPTEN_KEEPALIVE int viz_load_preset(const char *data, int smooth) {
    failed = 0;
    projectm_load_preset_data(pm, data, smooth != 0);
    return failed ? -1 : 0;
}

EMSCRIPTEN_KEEPALIVE const char *viz_last_error(void) { return lastError.c_str(); }

/* Interleaved stereo float. projectM keeps only the newest samples it needs. */
EMSCRIPTEN_KEEPALIVE void viz_pcm(const float *p, int frames) {
    unsigned max = projectm_pcm_get_max_samples();
    if ((unsigned)frames > max) {
        p += (frames - max) * 2;
        frames = (int)max;
    }
    projectm_pcm_add_float(pm, p, (unsigned)frames, PROJECTM_STEREO);
}

EMSCRIPTEN_KEEPALIVE void viz_render(void) { projectm_opengl_render_frame(pm); }

EMSCRIPTEN_KEEPALIVE void viz_set_beat_sensitivity(float s) { projectm_set_beat_sensitivity(pm, s); }

/* ---- audio features: one analyser per stream, same defaults as AudioFeatures.kt ---- */

EMSCRIPTEN_KEEPALIVE afx_t *afxw_new(int rate) {
    return afx_new(rate, 256, 1024, AFX_ONSET | AFX_TEMPO | AFX_PITCH | AFX_NOTES | AFX_LEVEL,
                   nullptr, 0.f, -70.f);
}

EMSCRIPTEN_KEEPALIVE void afxw_free(afx_t *a) { afx_free(a); }

/* Mono float in; events out as doubles [kind, pos, a, b] x count (afxw_events()). */
static double evOut[64 * 4];
EMSCRIPTEN_KEEPALIVE int afxw_process(afx_t *a, const float *mono, int n) {
    afx_event ev[64];
    int k = afx_process(a, mono, n, ev, 64);
    for (int i = 0; i < k; i++) {
        evOut[i * 4] = ev[i].kind;
        evOut[i * 4 + 1] = (double)ev[i].pos;
        evOut[i * 4 + 2] = ev[i].a;
        evOut[i * 4 + 3] = ev[i].b;
    }
    return k;
}
EMSCRIPTEN_KEEPALIVE double *afxw_events(void) { return evOut; }

/* [bpm, bpm_confidence, pitch_hz, pitch_confidence, level_db, pos] */
EMSCRIPTEN_KEEPALIVE double *afxw_state(afx_t *a) {
    static double s[6];
    afx_state st;
    afx_get_state(a, &st);
    s[0] = st.bpm;
    s[1] = st.bpm_confidence;
    s[2] = st.pitch_hz;
    s[3] = st.pitch_confidence;
    s[4] = st.level_db;
    s[5] = (double)st.pos;
    return s;
}
} // extern "C"

int main() { return 0; }
