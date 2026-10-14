/*
 * Kinect body pipeline, see kbody.h. Ported from the probe's KinectPeople.kt (lab E1/E3) and
 * extended with head, hands, motion energy and a child flag (plan kinect-interactive 1.2/1.3).
 *
 * Frames: camera X right, Y up, Z forward; rotated by the accelerometer pitch into a
 * gravity-aligned frame (y up, z forward on the floor, 0 = camera).
 */
#include "kbody.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define FOC (580.0f / KB_STEP)  /* depth focal length in px at 160x120 */
#define CXg (KB_W / 2.0f)
#define CYg (KB_H / 2.0f)
#define FG_MM 120               /* foreground: this much in front of the background */
#define JOIN_MM 200             /* neighbours closer than this in depth join a blob */
#define MIN_AREA 0.06f          /* m^2: a person seen from any side */
#define MIN_CELLS 12
#define TRACK_M 0.7f            /* match radius frame to frame */
#define LOST_M 1.0f             /* match radius for a track lost <= LOST_MS ago */
#define LOST_MS 1000
#define CHILD_H 1.40f
#define MAX_BLOBS 64
#define MAX_TRACKS 16

/* ------------------------------------------------------------------ conversion */

static uint16_t lut[2048];
static uint32_t argb_lut[2048];
static int has_lut;

static uint32_t hsv(float h, float s, float v) {
    float c = v * s, hp = h / 60.0f, x = c * (1 - fabsf(fmodf(hp, 2.0f) - 1)), m = v - c;
    float r = 0, g = 0, b = 0;
    if (hp < 1) { r = c; g = x; } else if (hp < 2) { r = x; g = c; } else if (hp < 3) { g = c; b = x; }
    else if (hp < 4) { g = x; b = c; } else if (hp < 5) { r = x; b = c; } else { r = c; b = x; }
    return 0xff000000u | ((uint32_t)((r + m) * 255) << 16) | ((uint32_t)((g + m) * 255) << 8) | (uint32_t)((b + m) * 255);
}

void kb_set_lut(const uint16_t *t, int n) {
    for (int i = 0; i < 2048; i++) {
        uint16_t mm = (i < n && i != 2047) ? t[i] : 0;
        lut[i] = mm > 10000 ? 0 : mm;
        /* Same palette as the lab viewer: near = warm, far = cool, 0.4..4.6 m; no data near black. */
        if (lut[i] == 0) argb_lut[i] = 0xff101018u;
        else {
            int k = (lut[i] - 400) / 8;
            if (k < 0) k = 0;
            if (k > 524) k = 524;
            float tt = k / 524.0f;
            argb_lut[i] = hsv(tt * 250.0f, 0.85f, 1.0f - tt * 0.45f);
        }
    }
    has_lut = 1;
}

int kb_has_lut(void) { return has_lut; }

/* MSB-first packed samples, as the Kinect sends them (libfreenect convert_packed_*). */
static inline unsigned packed_at(const uint8_t *b, uint32_t p, int bits) {
    uint32_t off = p * (uint32_t)bits;
    const uint8_t *q = b + (off >> 3);
    uint32_t w = ((uint32_t)q[0] << 16) | ((uint32_t)q[1] << 8) | q[2];
    return (w >> (24 - bits - (off & 7))) & ((1u << bits) - 1);
}

void kb_sample_depth(const uint8_t *packed, int step, uint16_t *out) {
    int ow = KB_DEPTH_W / step, oh = KB_DEPTH_H / step, c = step / 2;
    for (int v = 0; v < oh; v++) {
        uint32_t row = (uint32_t)(v * step + c) * KB_DEPTH_W + c;
        for (int u = 0; u < ow; u++) *out++ = lut[packed_at(packed, row + (uint32_t)(u * step), 11)];
    }
}

int kb_depth_argb(const uint8_t *packed, int step, uint32_t *out) {
    int ow = KB_DEPTH_W / step, oh = KB_DEPTH_H / step, c = step / 2;
    for (int v = 0; v < oh; v++) {
        uint32_t row = (uint32_t)(v * step + c) * KB_DEPTH_W + c;
        for (int u = 0; u < ow; u++) *out++ = argb_lut[packed_at(packed, row + (uint32_t)(u * step), 11)];
    }
    return ow * oh;
}

int kb_ir_argb(const uint8_t *packed10, int step, uint32_t *out) {
    int ow = KB_IR_W / step, oh = KB_IR_H / step;
    for (int v = 0; v < oh; v++) {
        uint32_t row = (uint32_t)(v * step) * KB_IR_W;
        for (int u = 0; u < ow; u++) {
            /* IR is dark: 10 bit >> 1 (= the old 8 bit x2 gain) shows people without blowing out the dots. */
            unsigned x = packed_at(packed10, row + (uint32_t)(u * step), 10) >> 1;
            if (x > 255) x = 255;
            *out++ = 0xff000000u | (x << 16) | (x << 8) | x;
        }
    }
    return ow * oh;
}

int kb_bayer_argb(const uint8_t *b, int step, uint32_t *out) {
    if (step < 2) step = 2;
    int ow = KB_DEPTH_W / step, oh = KB_DEPTH_H / step;
    for (int v = 0; v < oh; v++) {
        int by = (v * step) & ~1;
        const uint8_t *r0 = b + by * KB_DEPTH_W, *r1 = r0 + KB_DEPTH_W;
        for (int u = 0; u < ow; u++) {
            int bx = (u * step) & ~1;
            /* G R / B G: one colour pixel per 2x2 block, no interpolation. */
            uint32_t g = ((uint32_t)r0[bx] + r1[bx + 1]) >> 1, r = r0[bx + 1], bl = r1[bx];
            *out++ = 0xff000000u | (r << 16) | (g << 8) | bl;
        }
    }
    return ow * oh;
}

/* ------------------------------------------------------------------ state */

static uint16_t bg[KB_N];
static int has_bg;
static uint16_t *learn_buf;
static int learn_n;
static volatile int learning;
static volatile float cfg_pitch, cfg_mount;

static uint8_t fg[KB_N], prev_fg[KB_N], keep[KB_N];
static int32_t label[KB_N], queue[KB_N];
static float wx[KB_N], wy[KB_N], wz[KB_N], wd[KB_N];

typedef struct {
    int qs, qe;
    float sx, sz, sd, top, bottom, minx, maxx, area;
    int u0, v0, u1, v1;
} blob_t;

typedef struct {
    int used;
    int64_t seen;
    kb_person p;
} track_t;

static track_t tracks[MAX_TRACKS];
static uint16_t next_id = 1;
static uint32_t seq;

void kb_reset(void) {
    memset(tracks, 0, sizeof tracks);
    memset(prev_fg, 0, sizeof prev_fg);
}

void kb_set_mount(float pitch_deg, float mount_h) {
    cfg_pitch = pitch_deg;
    cfg_mount = mount_h;
}

void kb_learn_start(void) {
    learn_n = 0;
    learning = 1;
}

int kb_learning(void) { return learning; }

void kb_forget(void) {
    has_bg = 0;
    kb_reset();
}

int kb_get_background(uint16_t *out) {
    if (!has_bg) return 0;
    memcpy(out, bg, sizeof bg);
    return 1;
}

void kb_set_background(const uint16_t *b) {
    if (b) { memcpy(bg, b, sizeof bg); has_bg = 1; } else has_bg = 0;
}

static int cmp_u16(const void *a, const void *b) {
    return (int)*(const uint16_t *)a - (int)*(const uint16_t *)b;
}

static void finish_learning(void) {
    uint16_t col[KB_LEARN_FRAMES];
    for (int i = 0; i < KB_N; i++) {
        int n = 0;
        for (int f = 0; f < KB_LEARN_FRAMES; f++) {
            uint16_t d = learn_buf[f * KB_N + i];
            if (d) col[n++] = d;
        }
        /* A cell needs data in most frames to count as background; else "no data" (0). */
        if (n < KB_LEARN_FRAMES / 2) bg[i] = 0;
        else { qsort(col, n, sizeof col[0], cmp_u16); bg[i] = col[n / 2]; }
    }
    free(learn_buf);
    learn_buf = NULL;
    has_bg = 1;
    learning = 0;
    kb_reset();
}

/* ------------------------------------------------------------------ detection */

static int posture_of(const blob_t *b, float head_y, int head_ok, float mount, uint8_t *flags) {
    float top = head_ok ? head_y : b->top;
    float vert = b->top - b->bottom, width = b->maxx - b->minx;
    float ratio = width > 0.05f ? vert / width : 0;
    int cut_bottom = b->v1 >= KB_H - 2, cut_top = b->v0 <= 1;
    if (mount > 0.5f) {
        *flags |= KB_P_POSTURE_BY_HEIGHT;
        float head = mount + top;
        /* Cut at the frame edge, the real bottom is even lower: the test still holds. */
        int feet_on_floor = mount + b->bottom < 0.30f;
        /* A child standing has its head where an adult sits: the shape and the feet decide. */
        if (head > 1.35f || (ratio > 1.8f && feet_on_floor)) return KB_POSTURE_STANDING;
        if (head > 0.75f) return KB_POSTURE_SITTING;
        if (head > 0.0f && !cut_bottom) return KB_POSTURE_LYING;
        return KB_POSTURE_UNKNOWN;
    }
    if (width <= 0.05f) return KB_POSTURE_UNKNOWN;
    int cut = cut_top || cut_bottom;
    if (ratio > 1.6f) return KB_POSTURE_STANDING;
    if (ratio > 0.8f) return cut ? KB_POSTURE_UNKNOWN : KB_POSTURE_SITTING;
    return cut ? KB_POSTURE_UNKNOWN : KB_POSTURE_LYING;
}

static kb_point point_of(int u, int v, float d, float y, float conf) {
    kb_point p = { (u + 0.5f) / KB_W, (v + 0.5f) / KB_H, d, y, conf };
    return p;
}

/* Head and hands from the blob's cells (queue[qs..qe)). */
static void parts_of(const blob_t *b, kb_person *p) {
    float h = b->top - b->bottom;
    /* torso: the middle band of the body */
    float lo = b->bottom + 0.35f * h, hi = b->bottom + 0.75f * h;
    float cx = 0, cz = 0;
    int n = 0;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        if (wy[i] >= lo && wy[i] <= hi) { cx += wx[i]; cz += wz[i]; n++; }
    }
    if (n) { cx /= n; cz /= n; } else { int c = b->qe - b->qs; cx = b->sx / c; cz = b->sz / c; }
    /* torso half width: hands must leave it sideways, rise above the shoulders or reach forward */
    float tw = 0.15f;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        if (wy[i] >= lo && wy[i] <= hi && fabsf(wx[i] - cx) > tw) tw = fabsf(wx[i] - cx);
    }
    if (tw > 0.35f) tw = 0.35f;

    /* head: the highest cells near the torso axis (a raised hand is usually off-axis) */
    float htop = -1e9f;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        if (fabsf(wx[i] - cx) < 0.15f && wy[i] > htop) htop = wy[i];
    }
    float su = 0, sv = 0, sd = 0, sy = 0;
    n = 0;
    if (htop > -1e8f) {
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (fabsf(wx[i] - cx) < 0.15f && wy[i] > htop - 0.15f) {
                su += i % KB_W; sv += i / KB_W; sd += wd[i]; sy += wy[i]; n++;
            }
        }
    }
    float shoulder_y;
    if (n) {
        p->head = point_of(0, 0, sd / n, sy / n, 1);
        p->head.u = (su / n + 0.5f) / KB_W;
        p->head.v = (sv / n + 0.5f) / KB_H;
        p->flags |= KB_P_HEAD;
        shoulder_y = htop - 0.30f;
    } else {
        shoulder_y = b->top - 0.30f;
    }

    /* hands: per side, the upper-body cell farthest from the shoulder (raised, sideways or pushed) */
    float hip_y = b->bottom + 0.5f * h;
    float best[2] = { 0, 0 };
    int bi[2] = { -1, -1 };
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        if (wy[i] <= hip_y) continue;
        float dx = wx[i] - cx;
        if (fabsf(dx) < 0.15f && wy[i] > shoulder_y) continue; /* head and neck */
        int out = fabsf(dx) > tw + 0.10f || wy[i] > shoulder_y + 0.15f || cz - wz[i] > 0.25f;
        if (!out) continue; /* torso and arms hanging down */
        int s = dx < 0 ? 0 : 1;
        float ex = wx[i] - (cx + (s ? 0.18f : -0.18f)), ey = wy[i] - shoulder_y, ez = wz[i] - cz;
        float dist = sqrtf(ex * ex + ey * ey + ez * ez);
        if (dist > best[s]) { best[s] = dist; bi[s] = i; }
    }
    for (int s = 0; s < 2; s++) {
        if (bi[s] < 0 || best[s] <= 0.45f) continue;
        int e = bi[s];
        su = sv = sd = sy = 0;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            float ex = wx[i] - wx[e], ey = wy[i] - wy[e], ez = wz[i] - wz[e];
            if (ex * ex + ey * ey + ez * ez < 0.01f) { su += i % KB_W; sv += i / KB_W; sd += wd[i]; sy += wy[i]; n++; }
        }
        float conf = (best[s] - 0.40f) / 0.25f;
        if (conf > 1) conf = 1;
        p->hand[s].u = (su / n + 0.5f) / KB_W;
        p->hand[s].v = (sv / n + 0.5f) / KB_H;
        p->hand[s].d = sd / n;
        p->hand[s].y = sy / n;
        p->hand[s].conf = conf;
        p->flags |= s ? KB_P_HAND_R : KB_P_HAND_L;
    }
}

static int cmp_area(const void *a, const void *b) {
    float x = ((const blob_t *)a)->area, y = ((const blob_t *)b)->area;
    return x < y ? 1 : x > y ? -1 : 0;
}

static float lerp(float a, float b, float t) { return a + (b - a) * t; }

static void smooth_point(kb_point *o, const kb_point *n, float t) {
    o->u = lerp(o->u, n->u, t); o->v = lerp(o->v, n->v, t);
    o->d = lerp(o->d, n->d, t); o->y = lerp(o->y, n->y, t);
    o->conf = n->conf;
}

int kb_step(const uint16_t *grid, int64_t t_ms, kb_result *res) {
    if (learning) {
        if (!learn_buf) learn_buf = malloc(sizeof(uint16_t) * KB_N * KB_LEARN_FRAMES);
        if (!learn_buf) { learning = 0; return 0; }
        memcpy(learn_buf + learn_n * KB_N, grid, sizeof(uint16_t) * KB_N);
        if (++learn_n >= KB_LEARN_FRAMES) finish_learning();
        return 0;
    }
    if (!has_bg) { /* no model yet: learn one now (the room is assumed empty when switched on) */
        kb_learn_start();
        return 0;
    }
    float pitch = cfg_pitch * (float)M_PI / 180.0f, mount = cfg_mount;
    float cp = cosf(pitch), sp = sinf(pitch);

    for (int i = 0; i < KB_N; i++) {
        int d = grid[i], b = bg[i];
        fg[i] = d >= 400 && d <= 6000 && (b == 0 || d < b - FG_MM);
        label[i] = 0;
        keep[i] = 0;
    }
    /* drop isolated cells (fewer than 2 foreground 4-neighbours): depth speckle at edges */
    for (int v = 1; v < KB_H - 1; v++) for (int u = 1; u < KB_W - 1; u++) {
        int i = v * KB_W + u;
        if (fg[i] && fg[i - 1] + fg[i + 1] + fg[i - KB_W] + fg[i + KB_W] < 2) label[i] = -1;
    }
    for (int i = 0; i < KB_N; i++) if (label[i] == -1) { fg[i] = 0; label[i] = 0; }

    blob_t blobs[MAX_BLOBS];
    int nb = 0, tail = 0, next = 1;
    for (int start = 0; start < KB_N; start++) {
        if (!fg[start] || label[start]) continue;
        blob_t b = { tail, tail, 0, 0, 0, -1e9f, 1e9f, 1e9f, -1e9f, 0, KB_W, KB_H, 0, 0 };
        int head = tail;
        queue[tail++] = start;
        label[start] = next;
        while (head < tail) {
            int i = queue[head++];
            int u = i % KB_W, v = i / KB_W;
            float d = grid[i] / 1000.0f;
            float xc = (u - CXg) * d / FOC, yc = -(v - CYg) * d / FOC;
            float y = yc * cp + d * sp, z = -yc * sp + d * cp;
            wx[i] = xc; wy[i] = y; wz[i] = z; wd[i] = d;
            b.sx += xc; b.sz += z; b.sd += d;
            if (y > b.top) b.top = y;
            if (y < b.bottom) b.bottom = y;
            if (xc < b.minx) b.minx = xc;
            if (xc > b.maxx) b.maxx = xc;
            if (u < b.u0) b.u0 = u;
            if (u > b.u1) b.u1 = u;
            if (v < b.v0) b.v0 = v;
            if (v > b.v1) b.v1 = v;
            b.area += (d / FOC) * (d / FOC);
            int nbr[4] = { u > 0 ? i - 1 : -1, u < KB_W - 1 ? i + 1 : -1, v > 0 ? i - KB_W : -1, v < KB_H - 1 ? i + KB_W : -1 };
            for (int k = 0; k < 4; k++) {
                int j = nbr[k];
                if (j >= 0 && fg[j] && !label[j] && abs((int)grid[j] - (int)grid[i]) < JOIN_MM) {
                    label[j] = next;
                    queue[tail++] = j;
                }
            }
        }
        next++;
        b.qe = tail;
        if (b.area >= MIN_AREA && b.qe - b.qs >= MIN_CELLS && nb < MAX_BLOBS) blobs[nb++] = b;
    }
    qsort(blobs, nb, sizeof blobs[0], cmp_area);
    if (nb > KB_MAX) nb = KB_MAX;

    /* measure each kept blob */
    kb_person found[KB_MAX];
    for (int k = 0; k < nb; k++) {
        blob_t *b = &blobs[k];
        int n = b->qe - b->qs, changed = 0;
        kb_person *p = &found[k];
        memset(p, 0, sizeof *p);
        for (int q = b->qs; q < b->qe; q++) keep[queue[q]] = 1;
        for (int v = b->v0; v <= b->v1; v++) for (int u = b->u0; u <= b->u1; u++) {
            int i = v * KB_W + u;
            if (fg[i] != prev_fg[i]) changed++;
        }
        p->x = b->sx / n; p->z = b->sz / n; p->dist = b->sd / n;
        p->top = b->top; p->bottom = b->bottom;
        p->width = b->maxx - b->minx; p->area = b->area;
        p->energy = changed / (float)n > 1 ? 1 : changed / (float)n;
        p->u0 = b->u0; p->v0 = b->v0; p->u1 = b->u1; p->v1 = b->v1;
        parts_of(b, p);
        p->posture = posture_of(b, p->head.y, p->flags & KB_P_HEAD, mount, &p->flags);
        p->height = -1;
        if (mount > 0.5f) {
            p->height = mount + ((p->flags & KB_P_HEAD) ? p->head.y : p->top);
            p->flags |= KB_P_CHILD_KNOWN;
            if (p->posture == KB_POSTURE_STANDING && p->height < CHILD_H) p->flags |= KB_P_CHILD;
        }
    }
    memcpy(prev_fg, fg, sizeof fg);

    /* tracking: greedy nearest pairs; a track lost for <= 1 s can be picked up again */
    int match[KB_MAX];
    int taken[MAX_TRACKS] = { 0 };
    for (int k = 0; k < nb; k++) match[k] = -1;
    for (;;) {
        float bd = 1e9f;
        int bk = -1, bt = -1;
        for (int k = 0; k < nb; k++) {
            if (match[k] >= 0) continue;
            for (int t = 0; t < MAX_TRACKS; t++) {
                if (!tracks[t].used || taken[t]) continue;
                int64_t age = t_ms - tracks[t].seen;
                float lim = age <= 250 ? TRACK_M : age <= LOST_MS ? LOST_M : -1;
                float dx = tracks[t].p.x - found[k].x, dz = tracks[t].p.z - found[k].z;
                float dd = sqrtf(dx * dx + dz * dz);
                if (dd <= lim && dd < bd) { bd = dd; bk = k; bt = t; }
            }
        }
        if (bk < 0) break;
        match[bk] = bt;
        taken[bt] = 1;
    }
    for (int t = 0; t < MAX_TRACKS; t++)
        if (tracks[t].used && t_ms - tracks[t].seen > LOST_MS) tracks[t].used = 0;

    res->count = 0;
    for (int k = 0; k < nb; k++) {
        kb_person *n = &found[k];
        int t = match[k];
        if (t < 0) {
            for (t = 0; t < MAX_TRACKS && tracks[t].used; t++) {}
            if (t == MAX_TRACKS) continue;
            tracks[t].used = 1;
            tracks[t].p = *n;
            tracks[t].p.id = next_id++;
            if (next_id == 0) next_id = 1;
        } else {
            kb_person *o = &tracks[t].p;
            uint16_t id = o->id;
            kb_person old = *o;
            *o = *n;
            o->id = id;
            /* light smoothing: position, head and hands follow over ~3 frames */
            o->x = lerp(old.x, n->x, 0.6f);
            o->z = lerp(old.z, n->z, 0.6f);
            o->energy = lerp(old.energy, n->energy, 0.3f);
            if ((n->flags & KB_P_HEAD) && (old.flags & KB_P_HEAD)) { o->head = old.head; smooth_point(&o->head, &n->head, 0.5f); }
            for (int s = 0; s < 2; s++) {
                int bit = s ? KB_P_HAND_R : KB_P_HAND_L;
                if ((n->flags & bit) && (old.flags & bit)) { o->hand[s] = old.hand[s]; smooth_point(&o->hand[s], &n->hand[s], 0.5f); }
            }
        }
        tracks[t].seen = t_ms;
        res->p[res->count++] = tracks[t].p;
    }

    /* 80x60 mask of the people kept */
    memset(res->mask, 0, sizeof res->mask);
    for (int v = 0; v < KB_MASK_H; v++) for (int u = 0; u < KB_MASK_W; u++) {
        int i = (v * 2) * KB_W + u * 2;
        if (keep[i] | keep[i + 1] | keep[i + KB_W] | keep[i + KB_W + 1]) {
            int bit = v * KB_MASK_W + u;
            res->mask[bit >> 3] |= (uint8_t)(0x80 >> (bit & 7));
        }
    }
    res->seq = ++seq;
    res->t_ms = t_ms;
    res->pitch_deg = cfg_pitch;
    res->mount_h = mount;
    res->learning = learning;
    res->has_bg = has_bg;
    return 1;
}

/* ------------------------------------------------------------------ grid helpers */

void kb_coverage(const uint16_t *grid, int *valid_pct, int bins_pct[5]) {
    int bins[5] = { 0 }, valid = 0;
    for (int i = 0; i < KB_N; i++) {
        int mm = grid[i];
        if (!mm) continue;
        valid++;
        bins[mm / 1000 > 4 ? 4 : mm / 1000]++;
    }
    *valid_pct = (valid * 100 + KB_N / 2) / KB_N;
    for (int k = 0; k < 5; k++) bins_pct[k] = (bins[k] * 100 + KB_N / 2) / KB_N;
}

float kb_measure_floor(const uint16_t *grid, float pitch_deg) {
    float p = pitch_deg * (float)M_PI / 180.0f, cp = cosf(p), sp = sinf(p);
    int hist[200] = { 0 }; /* 2 cm bins from 0.3 to 4.3 m below the camera */
    for (int v = 0; v < KB_H; v++) for (int u = 0; u < KB_W; u++) {
        float d = grid[v * KB_W + u] / 1000.0f;
        if (d == 0) continue;
        float yc = -(v - CYg) * d / FOC;
        float below = -(yc * cp + d * sp);
        if (below < 0.3f || below >= 4.3f) continue;
        hist[(int)((below - 0.3f) / 0.02f)]++;
    }
    int best = -1, bn = 0;
    for (int i = 1; i < 199; i++) {
        int s = hist[i - 1] + hist[i] + hist[i + 1];
        if (s > bn) { bn = s; best = i; }
    }
    if (best < 0 || bn < KB_N * 0.03f) return -1;
    return 0.3f + best * 0.02f + 0.01f;
}

/* ------------------------------------------------------------------ record */

static uint8_t *put_u16(uint8_t *o, uint16_t v) { o[0] = v; o[1] = v >> 8; return o + 2; }
static uint8_t *put_u32(uint8_t *o, uint32_t v) { o[0] = v; o[1] = v >> 8; o[2] = v >> 16; o[3] = v >> 24; return o + 4; }
static uint8_t *put_f32(uint8_t *o, float f) { uint32_t v; memcpy(&v, &f, 4); return put_u32(o, v); }
static uint8_t *put_pt(uint8_t *o, const kb_point *p, int conf) {
    o = put_f32(o, p->u); o = put_f32(o, p->v); o = put_f32(o, p->d); o = put_f32(o, p->y);
    return conf ? put_f32(o, p->conf) : o;
}

int kb_record(const kb_result *r, int with_mask, uint8_t *out, int cap) {
    int need = KB_REC_HEAD + r->count * KB_REC_PERSON + (with_mask ? KB_MASK_BYTES : 0);
    if (cap < need) return -1;
    uint8_t *o = out;
    o = put_u32(o, KB_REC_MAGIC);
    o = put_u32(o, r->seq);
    o = put_u32(o, (uint32_t)(r->t_ms & 0xffffffffu));
    o = put_u32(o, (uint32_t)((uint64_t)r->t_ms >> 32));
    o = put_f32(o, r->pitch_deg);
    o = put_f32(o, r->mount_h);
    *o++ = (uint8_t)r->count;
    *o++ = (uint8_t)((with_mask ? 1 : 0) | (r->has_bg ? 2 : 0) | (r->learning ? 4 : 0));
    *o++ = KB_MASK_W;
    *o++ = KB_MASK_H;
    o = put_f32(o, r->step_ms);
    for (int k = 0; k < r->count; k++) {
        const kb_person *p = &r->p[k];
        o = put_u16(o, p->id);
        *o++ = p->posture;
        *o++ = p->flags;
        o = put_f32(o, p->x); o = put_f32(o, p->z); o = put_f32(o, p->dist);
        o = put_f32(o, p->top); o = put_f32(o, p->bottom);
        o = put_f32(o, p->width); o = put_f32(o, p->area);
        o = put_f32(o, p->height); o = put_f32(o, p->energy);
        o = put_pt(o, &p->head, 0);
        o = put_pt(o, &p->hand[0], 1);
        o = put_pt(o, &p->hand[1], 1);
        *o++ = p->u0; *o++ = p->v0; *o++ = p->u1; *o++ = p->v1;
    }
    if (with_mask) { memcpy(o, r->mask, KB_MASK_BYTES); o += KB_MASK_BYTES; }
    return (int)(o - out);
}
