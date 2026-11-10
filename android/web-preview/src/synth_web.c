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

static int start_synth(int max_voices, int defaults) {
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE;
    c.default_synths = defaults;
    pse_light_enable(!defaults);
    c.tap_frames = 0; /* the worklet posts the rendered PCM itself */
    if (max_voices > 0) c.max_voices = max_voices;
    return pse_start(&c);
}

EMSCRIPTEN_KEEPALIVE int ps_start(int max_voices) { return start_synth(max_voices, 1); }
EMSCRIPTEN_KEEPALIVE int ps_start_raw(int max_voices) { return start_synth(max_voices, 0); }
/* Existing stem capture routes the four real post-FX buses into browser analysers. */
EMSCRIPTEN_KEEPALIVE int ps_start_stems(int max_voices) {
    int result = start_synth(max_voices, 0);
    if (!result) pse_bus_capture(1);
    return result;
}
EMSCRIPTEN_KEEPALIVE float *ps_stem(int bus, int frames) {
    static float values[4][MAXF];
    static int64_t cursors[4];
    if (bus < 0 || bus > 3 || frames < 1 || frames > MAXF) return 0;
    int n = pse_bus_read(4 + bus, values[bus], frames, &cursors[bus]);
    if (n < frames) memset(values[bus] + n, 0, (frames - n) * sizeof(float));
    return values[bus];
}
/* Read-only native observation: no analyser or second synthesizer in the browser. */
EMSCRIPTEN_KEEPALIVE float *ps_light(void) {
    static float values[4 * 3 * 65];
    return pse_light_read(values, 4 * 3 * 65) ? values : 0;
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
