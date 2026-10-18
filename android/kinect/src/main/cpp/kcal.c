/* Automatic projector calibration capture, see kcal.h. */
#include "kcal.h"
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define NC (KC_W * KC_H)
#define ND (KC_DW * KC_DH)

static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
static uint32_t *slot[2];
static int need[2], got[2], skip_[2];
static uint16_t *code[2];
static uint8_t *con;               /* per colour cell: lowest pair contrast so far (levels) */
static uint32_t *dsum;
static uint16_t *dn, *dmin, *dmax;
static int depth_on, depth_frames;

void kc_free(void) {
    pthread_mutex_lock(&mu);
    for (int i = 0; i < 2; i++) { free(slot[i]); slot[i] = NULL; free(code[i]); code[i] = NULL; need[i] = 0; }
    free(con); con = NULL;
    free(dsum); dsum = NULL; free(dn); dn = NULL; free(dmin); dmin = NULL; free(dmax); dmax = NULL;
    depth_on = 0; depth_frames = 0;
    pthread_mutex_unlock(&mu);
}

int kc_reset(void) {
    pthread_mutex_lock(&mu);
    int ok = 1;
    for (int i = 0; i < 2; i++) {
        if (!slot[i]) slot[i] = malloc(NC * sizeof(uint32_t));
        if (!code[i]) code[i] = malloc(NC * sizeof(uint16_t));
        ok = ok && slot[i] && code[i];
    }
    if (!con) con = malloc(NC);
    if (!dsum) dsum = malloc(ND * sizeof(uint32_t));
    if (!dn) dn = malloc(ND * sizeof(uint16_t));
    if (!dmin) dmin = malloc(ND * sizeof(uint16_t));
    if (!dmax) dmax = malloc(ND * sizeof(uint16_t));
    ok = ok && con && dsum && dn && dmin && dmax;
    if (ok) {
        for (int i = 0; i < 2; i++) {
            memset(slot[i], 0, NC * sizeof(uint32_t));
            memset(code[i], 0, NC * sizeof(uint16_t));
            need[i] = got[i] = skip_[i] = 0;
        }
        memset(con, 255, NC);
        memset(dsum, 0, ND * sizeof(uint32_t));
        memset(dn, 0, ND * sizeof(uint16_t));
        memset(dmin, 0xff, ND * sizeof(uint16_t));
        memset(dmax, 0, ND * sizeof(uint16_t));
    }
    depth_on = 0; depth_frames = 0;
    pthread_mutex_unlock(&mu);
    if (!ok) { kc_free(); return -1; }
    return 0;
}

void kc_depth_on(int on) {
    pthread_mutex_lock(&mu);
    depth_on = on && dsum != NULL;
    pthread_mutex_unlock(&mu);
}

int kc_depth_frames(void) {
    pthread_mutex_lock(&mu);
    int n = depth_frames;
    pthread_mutex_unlock(&mu);
    return n;
}

/* MSB-first packed 11-bit samples (as kbody.c). */
static inline unsigned packed11(const uint8_t *b, uint32_t p) {
    uint32_t off = p * 11u;
    const uint8_t *q = b + (off >> 3);
    uint32_t w = ((uint32_t)q[0] << 16) | ((uint32_t)q[1] << 8) | q[2];
    return (w >> (13 - (off & 7))) & 0x7ff;
}

void kc_depth(const uint8_t *packed, const uint16_t *lut) {
    pthread_mutex_lock(&mu);
    if (depth_on && dsum) {
        for (uint32_t i = 0; i < ND; i++) {
            uint16_t mm = lut[packed11(packed, i)];
            if (mm == 0 || dn[i] == 0xffff) continue;
            dsum[i] += mm;
            dn[i]++;
            if (mm < dmin[i]) dmin[i] = mm;
            if (mm > dmax[i]) dmax[i] = mm;
        }
        depth_frames++;
    }
    pthread_mutex_unlock(&mu);
}

void kc_arm(int s, int frames, int skip) {
    if (s < 0 || s > 1) return;
    pthread_mutex_lock(&mu);
    if (slot[s]) {
        memset(slot[s], 0, NC * sizeof(uint32_t));
        need[s] = frames < 1 ? 1 : frames;
        got[s] = 0;
        skip_[s] = skip < 0 ? 0 : skip;
    }
    pthread_mutex_unlock(&mu);
}

int kc_got(int s) {
    if (s < 0 || s > 1) return 0;
    pthread_mutex_lock(&mu);
    int n = got[s];
    pthread_mutex_unlock(&mu);
    return n;
}

void kc_video(const uint8_t *b) {
    pthread_mutex_lock(&mu);
    for (int s = 0; s < 2; s++) {
        if (!slot[s] || got[s] >= need[s]) continue;
        if (skip_[s] > 0) { skip_[s]--; continue; }
        uint32_t *o = slot[s];
        for (int y = 0; y < KC_H; y++) {
            const uint8_t *r0 = b + (2 * y) * KC_DW, *r1 = r0 + KC_DW;
            for (int x = 0; x < KC_W; x++, o++)
                *o += (uint32_t)r0[2 * x] + r0[2 * x + 1] + r1[2 * x] + r1[2 * x + 1];
        }
        got[s]++;
    }
    pthread_mutex_unlock(&mu);
}

float kc_bit(int axis, int bit) {
    if (axis < -1 || axis > 1 || bit < 0 || bit >= 16) return 0;
    pthread_mutex_lock(&mu);
    if (!slot[0] || got[0] == 0 || got[1] == 0) { pthread_mutex_unlock(&mu); return 0; }
    /* luminance levels per frame: sum of 4 Bayer pixels / 4 / frames */
    float k0 = 1.0f / (4.0f * got[0]), k1 = 1.0f / (4.0f * got[1]);
    static uint32_t hist[256];
    memset(hist, 0, sizeof hist);
    uint16_t *c = axis >= 0 ? code[axis] : NULL;
    for (int i = 0; i < NC; i++) {
        float d = slot[0][i] * k0 - slot[1][i] * k1;
        if (c && d > 0) c[i] |= (uint16_t)(1u << bit);
        float a = d < 0 ? -d : d;
        int ai = a > 254.0f ? 254 : (int)(a + 0.5f);
        hist[ai]++;
        if (ai < con[i]) con[i] = (uint8_t)ai;
    }
    pthread_mutex_unlock(&mu);
    uint32_t want = NC / 10, acc = 0;
    for (int v = 255; v >= 0; v--) { acc += hist[v]; if (acc >= want) return (float)v; }
    return 0;
}

int kc_spots(float min_con, int min_px, int max_px, float *out, int max) {
    int n = 0;
    float *d = malloc(NC * sizeof(float));
    int *stack = malloc(NC * sizeof(int));
    uint8_t *seen = calloc(NC, 1);
    if (!d || !stack || !seen) goto done;
    pthread_mutex_lock(&mu);
    if (!slot[0] || got[0] == 0 || got[1] == 0) { pthread_mutex_unlock(&mu); goto done; }
    float k0 = 1.0f / (4.0f * got[0]), k1 = 1.0f / (4.0f * got[1]);
    static uint32_t hist[256];
    memset(hist, 0, sizeof hist);
    for (int i = 0; i < NC; i++) {
        d[i] = slot[0][i] * k0 - slot[1][i] * k1;
        int ai = d[i] <= 0 ? 0 : d[i] > 254.0f ? 254 : (int)(d[i] + 0.5f);
        hist[ai]++;
    }
    pthread_mutex_unlock(&mu);
    /* half the 99.9th percentile (inside the dots: they cover ~0.3 % of the view), at least min_con */
    uint32_t want = NC / 1000, acc = 0;
    float p999 = 0;
    for (int v = 255; v >= 0; v--) { acc += hist[v]; if (acc >= want) { p999 = (float)v; break; } }
    float thr = p999 * 0.5f > min_con ? p999 * 0.5f : min_con;
    for (int i0 = 0; i0 < NC && n < max; i0++) {
        if (seen[i0] || d[i0] < thr) continue;
        int sp = 0, area = 0;
        double sw = 0, sx = 0, sy = 0;
        float peak = 0;
        stack[sp++] = i0; seen[i0] = 1;
        while (sp) {
            int i = stack[--sp], x = i % KC_W, y = i / KC_W;
            double w = d[i] - thr + 1;
            sw += w; sx += w * x; sy += w * y; area++;
            if (d[i] > peak) peak = d[i];
            const int nb[4] = { x > 0 ? i - 1 : -1, x < KC_W - 1 ? i + 1 : -1, y > 0 ? i - KC_W : -1, y < KC_H - 1 ? i + KC_W : -1 };
            for (int k = 0; k < 4; k++) {
                int j = nb[k];
                if (j >= 0 && !seen[j] && d[j] >= thr) { seen[j] = 1; stack[sp++] = j; }
            }
        }
        if (area < min_px || area > max_px) continue;
        float *o = out + n * KC_SPOT_FIELDS;
        o[0] = (float)(sx / sw + 0.5); o[1] = (float)(sy / sw + 0.5); o[2] = peak; o[3] = (float)area;
        n++;
    }
done:
    free(d); free(stack); free(seen);
    return n;
}

int kc_spot_depth(const kc_reg *reg, const float *spots, int n, float radius, int max_move_mm, float *out) {
    if (n <= 0) return 0;
    double *su = calloc(n, sizeof(double)), *sv = calloc(n, sizeof(double)), *sd = calloc(n, sizeof(double));
    int *cnt = calloc(n, sizeof(int));
    int found = 0;
    if (!su || !sv || !sd || !cnt) goto done;
    float r2 = radius * radius;
    pthread_mutex_lock(&mu);
    if (!dsum) { pthread_mutex_unlock(&mu); goto done; }
    int min_frames = depth_frames > 3 ? depth_frames / 3 : 1;
    for (int y = 0; y < KC_DH; y++) for (int x = 0; x < KC_DW; x++) {
        int i = y * KC_DW + x;
        if (dn[i] < min_frames || dmax[i] - dmin[i] > max_move_mm) continue;
        uint32_t mm = (dsum[i] + dn[i] / 2) / dn[i];
        if ((int)mm >= reg->shift_n) continue;
        int32_t rx = (reg->table[i][0] + reg->shift[mm]) / 256;
        int32_t ry = reg->table[i][1];
        if (rx < 0 || rx >= KC_DW) continue;
        int32_t t = ry * KC_DW + rx - reg->start_lines * KC_DH;
        if (t < 0 || t >= ND) continue;
        /* colour position in colour cells (2x2 Bayer pixels each), centre of the pixel */
        float cx = ((t % KC_DW) + 0.5f) / 2.0f, cy = ((t / KC_DW) + 0.5f) / 2.0f;
        for (int k = 0; k < n; k++) {
            float dx = cx - spots[k * KC_SPOT_FIELDS], dy = cy - spots[k * KC_SPOT_FIELDS + 1];
            if (dx * dx + dy * dy > r2) continue;
            su[k] += x; sv[k] += y; sd[k] += mm; cnt[k]++;
        }
    }
    pthread_mutex_unlock(&mu);
    for (int k = 0; k < n; k++) {
        float *o = out + k * 4;
        if (cnt[k] < 3) { o[0] = o[1] = o[2] = o[3] = 0; continue; }
        o[0] = (float)(su[k] / cnt[k] / KC_DW);
        o[1] = (float)(sv[k] / cnt[k] / KC_DH);
        o[2] = (float)(sd[k] / cnt[k] / 1000.0);
        o[3] = (float)cnt[k];
        found++;
    }
done:
    free(su); free(sv); free(sd); free(cnt);
    return found;
}

int kc_cells(const kc_reg *reg, int nx, int ny, float min_con, int min_px, int max_move_mm, int max_span_mm,
             float *out, int max, int stats[4]) {
    if (nx < 2 || ny < 2 || nx > (1 << KC_MAXBITS) || ny > (1 << KC_MAXBITS)) return 0;
    int np = nx * ny;
    double *su = calloc(np, sizeof(double)), *sv = calloc(np, sizeof(double)), *sd = calloc(np, sizeof(double));
    int *cnt = calloc(np, sizeof(int));
    uint16_t *lo = malloc(np * sizeof(uint16_t)), *hi = calloc(np, sizeof(uint16_t));
    int st[4] = { 0, 0, 0, 0 }, n = 0;
    if (!su || !sv || !sd || !cnt || !lo || !hi) goto done;
    for (int i = 0; i < np; i++) lo[i] = 0xffff;
    pthread_mutex_lock(&mu);
    if (!dsum) { pthread_mutex_unlock(&mu); goto done; }
    int min_frames = depth_frames > 3 ? depth_frames / 3 : 1;
    for (int y = 0; y < KC_DH; y++) for (int x = 0; x < KC_DW; x++) {
        int i = y * KC_DW + x;
        if (dn[i] < min_frames || dmax[i] - dmin[i] > max_move_mm) continue;
        uint32_t mm = (dsum[i] + dn[i] / 2) / dn[i];
        st[0]++;
        if ((int)mm >= reg->shift_n) continue;
        int32_t rx = (reg->table[i][0] + reg->shift[mm]) / 256;
        int32_t ry = reg->table[i][1];
        if (rx < 0 || rx >= KC_DW) continue;
        int32_t t = ry * KC_DW + rx - reg->start_lines * KC_DH; /* as libfreenect's apply_registration */
        if (t < 0 || t >= ND) continue;
        int cx = (t % KC_DW) / 2, cy = (t / KC_DW) / 2;
        int ci = cy * KC_W + cx;
        st[1]++;
        if (con[ci] < min_con) continue;
        st[2]++;
        unsigned bx = kc_ungray(code[0][ci]), by = kc_ungray(code[1][ci]);
        if ((int)bx >= nx || (int)by >= ny) continue;
        st[3]++;
        int p = by * nx + bx;
        su[p] += x; sv[p] += y; sd[p] += mm; cnt[p]++;
        if (mm < lo[p]) lo[p] = (uint16_t)mm;
        if (mm > hi[p]) hi[p] = (uint16_t)mm;
    }
    pthread_mutex_unlock(&mu);
    for (int p = 0; p < np && n < max; p++) {
        if (cnt[p] < min_px || hi[p] - lo[p] > max_span_mm) continue;
        float *o = out + n * KC_CELL_FIELDS;
        o[0] = ((p % nx) + 0.5f) / nx;
        o[1] = ((p / nx) + 0.5f) / ny;
        /* as the body grid: cell g samples pixel 4g+2 and has u = (g+0.5)/160 = pixel/640 */
        o[2] = (float)(su[p] / cnt[p] / KC_DW);
        o[3] = (float)(sv[p] / cnt[p] / KC_DH);
        o[4] = (float)(sd[p] / cnt[p] / 1000.0);
        o[5] = (float)cnt[p];
        n++;
    }
done:
    free(su); free(sv); free(sd); free(cnt); free(lo); free(hi);
    if (stats) memcpy(stats, st, sizeof st);
    return n;
}
