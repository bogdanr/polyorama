/* See kball.h. Works on the raw 11-bit values (they grow with distance) and turns only the foreground into mm. */
#include "kball.h"
#include "kbody.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

#define W KB_DEPTH_W
#define H KB_DEPTH_H
#define NONE 2047
#define F_PX 580.0f          /* focal length, pixels */
#define NEAR_MM 450
#define FAR_MM 6000
#define JOIN_MM 100          /* neighbours closer than this in depth are one thing */
#define INIT_FRAMES 16       /* every pixel is learned on each of these ... */
#define STRIPE 8             /* ... then on one frame in this many */
#define FARTHER_N 3          /* checks in a row that see past the background before it moves back (something left) */
#define NEARER_N 90          /* checks in a row in front of it before that is the room too (~24 s: a chair put down) */
#define MAX_RUNS 24000

static uint16_t *bg;         /* raw background, 0 = nothing known */
static uint16_t *thr;        /* raw values below this are in front of it, 0 = never */
static uint8_t *cnt;         /* bit 7: farther (else nearer), 0..6 checks in a row */
static uint32_t frame_n;
static uint16_t thr_of[2048];/* background raw -> threshold raw */
static uint16_t raw_near, raw_far;
static int tables;
static float ball_m = KBALL_TENNIS;

typedef struct { uint16_t row, u0, u1; int parent; } run_t;
typedef struct { int n, su, sv, u0, u1, v0, v1; double sd; } blob_t;
static run_t *runs;
static blob_t *blobs;

void kball_size(float m) { if (m > 0.03f && m < 0.5f) ball_m = m; }

void kball_reset(void) {
    frame_n = 0;
    tables = 0;
    if (bg) { memset(bg, 0, W * H * 2); memset(thr, 0, W * H * 2); memset(cnt, 0, W * H); }
}

static void build_tables(const uint16_t *lut) {
    raw_near = 0;
    raw_far = 0;
    for (int r = 0; r < NONE; r++) {
        thr_of[r] = 0;
        if (!lut[r]) continue;
        if (!raw_near && lut[r] >= NEAR_MM) raw_near = (uint16_t)r;
        if (lut[r] < FAR_MM) raw_far = (uint16_t)r;
        /* the noise of structured light grows with distance squared */
        float m = lut[r] / 1000.0f;
        int want = lut[r] - 40 - (int)(7 * m * m), t = r;
        while (t > 0 && lut[t] >= want) t--;
        thr_of[r] = (uint16_t)(t + 1);
    }
    tables = 1;
}

static inline void unpack8(const uint8_t *p, uint16_t *o) {
    uint32_t a = (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3];
    uint32_t b = (uint32_t)p[4] << 24 | (uint32_t)p[5] << 16 | (uint32_t)p[6] << 8 | p[7];
    uint32_t c = (uint32_t)p[7] << 24 | (uint32_t)p[8] << 16 | (uint32_t)p[9] << 8 | p[10];
    o[0] = a >> 21;
    o[1] = (a >> 10) & 0x7ff;
    o[2] = ((a << 1) | (b >> 31)) & 0x7ff;
    o[3] = (b >> 20) & 0x7ff;
    o[4] = (b >> 9) & 0x7ff;
    o[5] = ((b << 2) | ((c >> 22) & 3)) & 0x7ff;
    o[6] = (c >> 11) & 0x7ff;
    o[7] = c & 0x7ff;
}

static void learn_row(int v, const uint16_t *raw) {
    uint16_t *b = bg + v * W, *t = thr + v * W;
    uint8_t *c = cnt + v * W;
    for (int u = 0; u < W; u++) {
        int r = raw[u];
        if (r >= NONE) continue;                       /* no reading says nothing about the room */
        if (!b[u]) { b[u] = (uint16_t)r; t[u] = thr_of[r]; c[u] = 0; continue; }
        if (r < t[u]) {                                /* in front of it */
            if (c[u] & 0x80) c[u] = 0;
            if (++c[u] < NEARER_N) continue;
            b[u] = (uint16_t)r;
        } else if (r > b[u] + 3) {                     /* behind it */
            if (!(c[u] & 0x80)) c[u] = 0x80;
            if ((++c[u] & 0x7f) < FARTHER_N) continue;
            b[u] = (uint16_t)r;
        } else if (r > b[u]) b[u]++;                   /* the noise around it: a running median */
        else if (r < b[u]) b[u]--;
        c[u] = 0;
        t[u] = thr_of[b[u]];
    }
}

static int root(int i) {
    while (runs[i].parent != i) { runs[i].parent = runs[runs[i].parent].parent; i = runs[i].parent; }
    return i;
}

int kball_step(const uint8_t *packed, kb_ball *out) {
    const uint16_t *lut = kb_lut();
    if (!packed || !kb_has_lut()) return 0;
    if (!bg) {
        bg = calloc(W * H, 2); thr = calloc(W * H, 2); cnt = calloc(W * H, 1);
        runs = malloc(MAX_RUNS * sizeof *runs); blobs = malloc(MAX_RUNS * sizeof *blobs);
        if (!bg || !thr || !cnt || !runs || !blobs) return 0;
    }
    if (!tables) build_tables(lut);
    static uint16_t line[2][W];                        /* raw */
    static uint16_t mm[2][W];                          /* mm of the foreground, 0 = background */
    int nr = 0, prev0 = 0, prev1 = 0;                  /* runs of the row above: [prev0, prev1) */
    int warm = frame_n < INIT_FRAMES;
    memset(mm, 0, sizeof mm);
    for (int v = 0; v < H; v++) {
        uint16_t *raw = line[v & 1], *cur = mm[v & 1], *up = mm[!(v & 1)];
        const uint8_t *p = packed + v * (W * 11 / 8);
        const uint16_t *t = thr + v * W;
        for (int u = 0; u < W; u += 8, p += 11) unpack8(p, raw + u);
        int first = nr;
        if (!warm) {
            memset(cur, 0, sizeof mm[0]);
            for (int u = 0; u < W; u += 8) {
                int any = 0;
                for (int k = 0; k < 8; k++) any |= raw[u + k] < t[u + k];
                if (!any) continue;
                for (int k = u; k < u + 8; k++) if (raw[k] < t[k] && raw[k] >= raw_near && raw[k] <= raw_far) cur[k] = lut[raw[k]];
            }
            int pr = prev0;
            for (int u = 0; u < W; u++) {
                if (!cur[u]) { if (!(u & 7)) { uint64_t q; memcpy(&q, cur + u, 8); if (!q) u += 3; } continue; }
                int u0 = u; double sd = cur[u];
                while (u + 1 < W && cur[u + 1] && abs(cur[u + 1] - cur[u]) < JOIN_MM) sd += cur[++u];
                if (nr >= MAX_RUNS) return 0;          /* the view is full of noise (a hand on the lens) */
                runs[nr] = (run_t){ (uint16_t)v, (uint16_t)u0, (uint16_t)u, nr };
                int n = u - u0 + 1;
                blobs[nr] = (blob_t){ n, (u0 + u) * n / 2, v * n, u0, u, v, v, sd };
                while (pr < prev1 && runs[pr].u1 + 1 < u0) pr++;
                for (int q = pr; q < prev1 && runs[q].u0 <= u + 1; q++) {
                    int a = root(q), b = root(nr), hit = 0;
                    if (a == b) continue;
                    int lo = runs[q].u0 > u0 ? runs[q].u0 : u0, hi = runs[q].u1 < u ? runs[q].u1 : u;
                    if (lo > hi) hit = lo == u0 ? abs(up[hi] - cur[lo]) < JOIN_MM : abs(up[lo] - cur[hi]) < JOIN_MM;
                    for (int k = lo; k <= hi && !hit; k++) hit = abs(up[k] - cur[k]) < JOIN_MM;
                    if (!hit) continue;
                    blob_t *A = &blobs[a], *B = &blobs[b];
                    A->n += B->n; A->su += B->su; A->sv += B->sv; A->sd += B->sd;
                    if (B->u0 < A->u0) A->u0 = B->u0;
                    if (B->u1 > A->u1) A->u1 = B->u1;
                    if (B->v0 < A->v0) A->v0 = B->v0;
                    if (B->v1 > A->v1) A->v1 = B->v1;
                    runs[b].parent = a;
                }
                nr++;
            }
        }
        prev0 = first;
        prev1 = nr;
        if (warm || (uint32_t)v % STRIPE == frame_n % STRIPE) learn_row(v, raw);
    }
    frame_n++;
    int no = 0;
    /* a tennis ball nearer than ~0.9 m is a hand; the cap grows with the ball */
    const int most = (int)(1500 * (ball_m / KBALL_TENNIS) * (ball_m / KBALL_TENNIS));
    for (int i = 0; i < nr && no < KBALL_MAX; i++) {
        if (runs[i].parent != i) continue;
        const blob_t *b = &blobs[i];
        if (b->n < 8 || b->n > most) continue;
        float d = (float)(b->sd / b->n / 1000), e = F_PX * ball_m / d, area = e * e * 0.785f;
        if (b->n < 0.2f * area || b->n > 2.6f * area || b->u1 - b->u0 + 1 > 3 * e || b->v1 - b->v0 + 1 > 3 * e) continue;
        out[no++] = (kb_ball){ (float)b->su / b->n, (float)b->sv / b->n, d, (uint16_t)b->n };
    }
    return no;
}

int kball_record(const kb_ball *b, int n, uint8_t *out, int cap) {
    if (n < 0) n = 0;
    if (n > KBALL_MAX) n = KBALL_MAX;
    int len = 8 + n * 8;
    if (cap < len) return 0;
    uint32_t m = KBALL_MAGIC;
    uint16_t h[2] = { (uint16_t)n, 0 };
    memcpy(out, &m, 4);
    memcpy(out + 4, h, 4);
    for (int i = 0; i < n; i++) {
        uint16_t r[4] = { (uint16_t)(b[i].u * 16 + 0.5f), (uint16_t)(b[i].v * 16 + 0.5f), (uint16_t)(b[i].d * 1000 + 0.5f), b[i].n };
        memcpy(out + 8 + i * 8, r, 8);
    }
    return len;
}
