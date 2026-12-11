/* Universal Brain Model, EEG encoder only (plan muse-lab-v1, UB3), plain C.
 *
 * Runs the encoder of Meta FAIR's Universal Brain Model (facebook/universal-brain-*, weights CC BY-NC
 * 4.0) on prepared EEG: 4 channels at 200 Hz, robust-scaled and clamped (core BrainInput makes them
 * from the Muse's 256 Hz samples). A window of nsamples (a multiple of 100, at most 1600 = 8 s) gives
 * 4 * nsamples / 100 data tokens, channel-major (row c * T + t, T = nsamples / 100), and 4 register
 * tokens, each of ubm_dim() floats.
 *
 * Weights: a .ubm file made by android/tools/brain/convert.py (f32, or int8 per output row, widened
 * to float as it is read). ubm_load_file maps the file (read-only page cache, not heap). Everything is
 * allocated by ubm_load_* and ubm_set_threads; ubm_encode allocates nothing. Calls on one model must
 * not overlap (encode uses the model's own worker threads).
 */
#ifndef UBM_H
#define UBM_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

#define UBM_CHANNELS 4

typedef struct ubm ubm;

/* NULL on failure, with a message in err (errlen bytes) when err is not NULL. */
ubm *ubm_load_file(const char *path, char *err, int errlen);
/* Copies the buffer. */
ubm *ubm_load_buffer(const void *data, size_t size, char *err, int errlen);
void ubm_free(ubm *m);

int ubm_dim(const ubm *m);
int ubm_depth(const ubm *m);
int ubm_heads(const ubm *m);
int ubm_registers(const ubm *m);
/* Samples per token (100) and the longest window (1600). */
int ubm_patch(const ubm *m);
int ubm_max_samples(const ubm *m);
/* 1 for int8 weights, 0 for f32. */
int ubm_int8(const ubm *m);
/* The file's JSON header (dimensions, provenance, licence, tensor table). */
const char *ubm_header(const ubm *m);
/* The positions (TP9, AF7, AF8, TP10; x y z in MNI metres) the model saw for the Muse in
 * pretraining; 0 when the file has none. */
int ubm_muse_positions(const ubm *m, float pos[UBM_CHANNELS * 3]);

/* x: UBM_CHANNELS rows of nsamples floats (row-major). pos: UBM_CHANNELS x 3 (all 0 = unknown
 * position). tokens_out: UBM_CHANNELS * nsamples / patch rows of dim floats (may be NULL);
 * registers_out: registers rows of dim floats (may be NULL). Returns 0, or -1 for a bad nsamples.
 * The results do not depend on the number of threads (each output is computed by one thread, in the
 * same order). */
int ubm_encode(ubm *m, const float *x, int nsamples, const float *pos, float *tokens_out, float *registers_out);

/* Threads that run ubm_encode, the calling thread included (1 = no workers; at most 8). Starts or
 * stops persistent workers (they inherit the caller's priority); returns the number in effect. */
int ubm_set_threads(ubm *m, int n);
int ubm_threads(const ubm *m);

/* 1 when built with the ARM NEON kernels. */
int ubm_neon(void);

/* Of the last ubm_encode: elapsed ms, CPU ms of all its threads (spinning workers included), and the
 * elapsed ms of each stage (names: ubm_stage_name). */
#define UBM_STAGES 7
void ubm_last_stats(const ubm *m, double *elapsed_ms, double *cpu_ms, double stage_ms[UBM_STAGES]);
const char *ubm_stage_name(int i);

#ifdef __cplusplus
}
#endif

#endif
