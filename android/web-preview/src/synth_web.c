/* Web entry points for :synth's engine (pse.c + AMY), called from the AudioWorklet
 * (web/synth-worklet.js). pse runs in offline/pull mode: the worklet's process() renders. */
#include "pse.h"
#include <emscripten/emscripten.h>
#include <emscripten/threading_primitives.h>
#include <string.h>

/* AMY's __EMSCRIPTEN__ path expects its own web build (wasm workers + amy_web.c). Here AMY runs
 * on the worklet thread only (pse: one render thread), so its locks never contend: plain flags
 * instead of wasm-worker atomics, which would need SharedArrayBuffer / cross-origin isolation. */
void emscripten_lock_init(emscripten_lock_t *l) { *l = 0; }
bool emscripten_lock_busyspin_wait_acquire(emscripten_lock_t *l, double ms) {
    (void)ms;
    *l = 1;
    return true;
}
void emscripten_lock_release(emscripten_lock_t *l) { *l = 0; }
float amy_web_cv_1, amy_web_cv_2; /* CV inputs (unused) */

#define MAXF 1024
static int16_t pcm[MAXF * 2];
static float planar[MAXF * 2]; /* L[0..n) then R[0..n) */

EMSCRIPTEN_KEEPALIVE int ps_start(int max_voices) {
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE;
    c.tap_frames = 0; /* the worklet posts the rendered PCM itself */
    if (max_voices > 0) c.max_voices = max_voices;
    return pse_start(&c);
}

EMSCRIPTEN_KEEPALIVE int ps_send(const char *wire) { return pse_send(wire); }

EMSCRIPTEN_KEEPALIVE int ps_midi(const uint8_t *bytes, int len) { return pse_midi_in(bytes, len); }

/* Renders n frames; returns a pointer to planar float L then R (n each). */
EMSCRIPTEN_KEEPALIVE float *ps_render(int n) {
    if (n > MAXF) n = MAXF;
    pse_render(pcm, n);
    for (int i = 0; i < n; i++) {
        planar[i] = pcm[i * 2] * (1.0f / 32768.0f);
        planar[n + i] = pcm[i * 2 + 1] * (1.0f / 32768.0f);
    }
    return planar;
}

EMSCRIPTEN_KEEPALIVE double ps_clock_ms(void) { return (double)pse_clock_ms(); }

/* [load_avg, load_max, queue_drops, amy_oom] */
EMSCRIPTEN_KEEPALIVE double *ps_stats(void) {
    static double out[4];
    pse_stats_t s;
    pse_stats(&s);
    out[0] = s.render_load_avg;
    out[1] = s.render_load_max;
    out[2] = s.queue_drops;
    out[3] = s.amy_oom;
    return out;
}

int main(void) { return 0; }
