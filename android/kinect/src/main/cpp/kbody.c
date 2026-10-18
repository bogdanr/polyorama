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
#include <time.h>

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

const uint16_t *kb_lut(void) { return lut; }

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
static volatile float cfg_pitch, cfg_mount, cfg_roll;
static volatile float cfg_fine_ms = 2.0f;
static volatile int cfg_fg_mode;
/* rotation of the current step: roll (about the optical axis), then pitch */
static float rot_cr = 1, rot_sr = 0, rot_cp = 1, rot_sp = 0;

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

void kb_set_roll(float roll_deg) { cfg_roll = roll_deg; }

void kb_set_fine_budget(float ms) { cfg_fine_ms = ms; }

void kb_set_fg_mode(int mode) { cfg_fg_mode = mode; }

static void set_rotation(float pitch_deg, float roll_deg) {
    float p = pitch_deg * (float)M_PI / 180.0f;
    rot_cp = cosf(p); rot_sp = sinf(p);
    if (roll_deg == 0) { rot_cr = 1; rot_sr = 0; }
    else { float r = roll_deg * (float)M_PI / 180.0f; rot_cr = cosf(r); rot_sr = sinf(r); }
}

/* Grid cell (u, v) (fractional allowed) at depth d (m) -> gravity-aligned metres. With roll 0 this is
 * exactly the KBF1 maths (x = xc, y = yc cp + d sp, z = -yc sp + d cp). */
static inline void cell_to_world(float u, float v, float d, float *x, float *y, float *z) {
    float xc = (u - CXg) * d / FOC, yc = -(v - CYg) * d / FOC;
    if (rot_sr != 0) { float xr = xc * rot_cr - yc * rot_sr; yc = xc * rot_sr + yc * rot_cr; xc = xr; }
    *x = xc;
    *y = yc * rot_cp + d * rot_sp;
    *z = -yc * rot_sp + d * rot_cp;
}

void kb_cell_metres(float u, float v, float d, float *x, float *y, float *z) {
    set_rotation(cfg_pitch, cfg_roll);
    cell_to_world(u, v, d, x, y, z);
}

/* Foreground margin in front of the background, mm. Mode 1 follows the sensor's depth steps (about
 * 9 mm x d^2): finer near the camera, never coarser than the fixed 120 mm. */
static inline int fg_margin(int d_mm, int mode) {
    if (mode != 1) return FG_MM;
    float dm = d_mm / 1000.0f;
    int t = 40 + (int)(9.0f * dm * dm + 0.5f);
    return t < 60 ? 60 : t > FG_MM ? FG_MM : t;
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

    /* hands: per side, the upper-body cell farthest from the shoulder (raised, sideways or pushed).
     * Below the hips only when clearly out sideways (a hand held out low, e.g. the projector
     * calibration's bottom dots, ~0.9 m up); "pushed" is either way along z: towards the Kinect, or
     * towards the wall when the Kinect is behind the person. */
    float hip_y = b->bottom + 0.5f * h, low_y = b->bottom + 0.35f * h;
    float best[2] = { 0, 0 };
    int bi[2] = { -1, -1 };
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        if (wy[i] <= low_y) continue;
        float dx = wx[i] - cx;
        int side = fabsf(dx) > tw + 0.10f;
        if (wy[i] <= hip_y && !side) continue;
        if (fabsf(dx) < 0.15f && wy[i] > shoulder_y) continue; /* head and neck */
        int out = side || wy[i] > shoulder_y + 0.15f || fabsf(cz - wz[i]) > 0.25f;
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

/* ------------------------------------------------------------------ v2 staples (raw) */

#define HAND_MIN_M 0.50f        /* hand: this far from the shoulder centre */
#define HAND_SEP_M 0.25f        /* the second hand: this far from the first */
#define FOOT_BAND_M 0.12f       /* feet: the lowest cells, this high */
#define FOOT_SPLIT_M 0.15f      /* foot cells spread wider than this: two feet */

static void xpoint_set(kb_xpoint *o, double x, double y, double z, double u, double v, float conf) {
    o->x = (float)x; o->y = (float)y; o->z = (float)z;
    o->u = (float)((u + 0.5) / KB_W); o->v = (float)((v + 0.5) / KB_H);
    o->conf = conf;
}

/* Centroid of the blob's cells within [r] m of cell [e] -> [o]. */
static int xpoint_around(const blob_t *b, int e, float r, float conf, kb_xpoint *o) {
    double sx = 0, sy = 0, sz = 0, su = 0, sv = 0;
    int n = 0;
    float r2 = r * r;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        float ex = wx[i] - wx[e], ey = wy[i] - wy[e], ez = wz[i] - wz[e];
        if (ex * ex + ey * ey + ez * ez < r2) { sx += wx[i]; sy += wy[i]; sz += wz[i]; su += i % KB_W; sv += i / KB_W; n++; }
    }
    if (!n) return 0;
    xpoint_set(o, sx / n, sy / n, sz / n, su / n, sv / n, conf);
    return 1;
}

/* Orders two points so that [0] is the "negative" one along the line between them (x first, z when
 * they are mostly one behind the other): stable for the common poses; the core re-associates by
 * continuity anyway. */
static void order_pair(kb_xpoint *a, kb_xpoint *b) {
    float dx = b->x - a->x, dz = b->z - a->z;
    int swap = fabsf(dx) >= fabsf(dz) ? dx < 0 : dz < 0;
    if (swap) { kb_xpoint t = *a; *a = *b; *b = t; }
}

/* Head, both hands (found as two separate extremities, whatever the person's facing), pelvis, feet
 * and the shoulder-line yaw, all from this frame's cells only (never smoothed). [mount] > 0.5: the
 * floor is known (bands by height above it, so cut-off feet don't move the pelvis). */
static void parts2_of(const blob_t *b, kb_person *p, float mount) {
    p->xflags = 0;
    memset(p->pt, 0, sizeof p->pt);
    p->axis_deg = 0; p->axis_q = 0;
    if (b->v0 <= 1) p->xflags |= KB_X_CUT_TOP;
    if (b->v1 >= KB_H - 2) p->xflags |= KB_X_CUT_BOTTOM;
    if (b->u0 <= 1 || b->u1 >= KB_W - 2) p->xflags |= KB_X_CUT_SIDE;
    float floor_y = mount > 0.5f ? -mount : b->bottom;
    float h = b->top - floor_y;
    if (h < 0.2f) h = b->top - b->bottom;

    /* torso centre: the middle band */
    float lo = floor_y + 0.35f * h, hi = floor_y + 0.75f * h;
    double cx = 0, cz = 0;
    int n = 0;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        if (wy[i] >= lo && wy[i] <= hi) { cx += wx[i]; cz += wz[i]; n++; }
    }
    if (n) { cx /= n; cz /= n; } else { int c = b->qe - b->qs; cx = b->sx / c; cz = b->sz / c; }

    /* head: highest cells near the torso axis (horizontal distance, any facing) */
    float htop = -1e9f;
    int hi_cell = -1;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
        if (dx * dx + dz * dz < 0.20f * 0.20f && wy[i] > htop) { htop = wy[i]; hi_cell = i; }
    }
    float shoulder_y = b->top - 0.30f;
    if (hi_cell >= 0) {
        double sx = 0, sy = 0, sz = 0, su = 0, sv = 0;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
            if (dx * dx + dz * dz < 0.20f * 0.20f && wy[i] > htop - 0.15f) {
                sx += wx[i]; sy += wy[i]; sz += wz[i]; su += i % KB_W; sv += i / KB_W; n++;
            }
        }
        if (n >= 3 && !((p->xflags & KB_X_CUT_TOP) && n < 6)) {
            xpoint_set(&p->pt[KB_PT_HEAD], sx / n, sy / n, sz / n, su / n, sv / n, 1);
            p->xflags |= KB_X_HEAD;
        }
        shoulder_y = htop - 0.30f;
    }

    /* shoulder line: principal axis of the shoulder band seen from above (the ceiling view shows the
     * shoulder tops); q says how clear it is */
    {
        double sx = 0, sz = 0, sxx = 0, szz = 0, sxz = 0;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < shoulder_y - 0.15f || wy[i] > shoulder_y + 0.10f) continue;
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
            if (dx * dx + dz * dz > 0.35f * 0.35f) continue;
            sx += dx; sz += dz; sxx += dx * dx; szz += dz * dz; sxz += dx * dz; n++;
        }
        if (n >= 8) {
            double mx = sx / n, mz = sz / n;
            double vxx = sxx / n - mx * mx, vzz = szz / n - mz * mz, vxz = sxz / n - mx * mz;
            double tr = vxx + vzz, det = vxx * vzz - vxz * vxz;
            double disc = sqrt(fmax(0, tr * tr / 4 - det));
            double l1 = tr / 2 + disc, l2 = tr / 2 - disc;
            p->axis_deg = (float)(0.5 * atan2(2 * vxz, vxx - vzz) * 180 / M_PI);
            p->axis_q = l1 > 1e-9 ? (float)((l1 - l2) / (l1 + l2)) : 0;
        }
    }

    /* hands: the cell "out" from the body farthest from the shoulder centre, then the farthest one at
     * least HAND_SEP_M away from it. Out = raised above the shoulders, beyond the torso sideways in any
     * horizontal direction, or pushed (horizontally away from the torso axis by > 0.30 m). */
    float hip_y = floor_y + 0.5f * h, low_y = floor_y + 0.35f * h;
    float best = 0, best2 = 0;
    int e1 = -1, e2 = -1;
    for (int pass = 0; pass < 2; pass++) {
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] <= low_y) continue;
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
            float hd = sqrtf(dx * dx + dz * dz);
            int side = hd > 0.30f;
            if (wy[i] <= hip_y && hd < 0.45f) continue;
            if (hd < 0.18f && wy[i] > shoulder_y) continue; /* head and neck */
            if (!side && wy[i] <= shoulder_y + 0.15f) continue; /* torso, arms hanging down */
            float ey = wy[i] - shoulder_y;
            float dist = sqrtf(hd * hd + ey * ey);
            if (pass == 0) { if (dist > best) { best = dist; e1 = i; } }
            else {
                float fx = wx[i] - wx[e1], fy = wy[i] - wy[e1], fz = wz[i] - wz[e1];
                if (fx * fx + fy * fy + fz * fz < HAND_SEP_M * HAND_SEP_M) continue;
                if (dist > best2) { best2 = dist; e2 = i; }
            }
        }
        if (e1 < 0 || best <= HAND_MIN_M) { e1 = -1; break; }
    }
    int nh = 0;
    kb_xpoint hands[2];
    memset(hands, 0, sizeof hands);
    if (e1 >= 0) {
        float c = (best - 0.45f) / 0.25f;
        if (xpoint_around(b, e1, 0.10f, c > 1 ? 1 : c, &hands[nh])) nh++;
    }
    if (e2 >= 0 && best2 > HAND_MIN_M) {
        float c = (best2 - 0.45f) / 0.25f;
        if (xpoint_around(b, e2, 0.10f, c > 1 ? 1 : c, &hands[nh])) nh++;
    }
    if (nh == 2) {
        order_pair(&hands[0], &hands[1]);
        p->pt[KB_PT_HAND0] = hands[0]; p->pt[KB_PT_HAND1] = hands[1];
        p->xflags |= KB_X_HAND0 | KB_X_HAND1;
    } else if (nh == 1) {
        /* one hand: its side of the torso decides the slot (x, or z when in line with the torso) */
        float dx = hands[0].x - (float)cx, dz = hands[0].z - (float)cz;
        int s = fabsf(dx) >= fabsf(dz) ? dx >= 0 : dz >= 0;
        p->pt[s ? KB_PT_HAND1 : KB_PT_HAND0] = hands[0];
        p->xflags |= s ? KB_X_HAND1 : KB_X_HAND0;
    }

    /* pelvis: the hip band near the torso axis */
    {
        float plo = floor_y + 0.45f * h, phi = floor_y + 0.58f * h;
        double sx = 0, sy = 0, sz = 0, su = 0, sv = 0;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < plo || wy[i] > phi) continue;
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
            if (dx * dx + dz * dz > 0.25f * 0.25f) continue;
            sx += wx[i]; sy += wy[i]; sz += wz[i]; su += i % KB_W; sv += i / KB_W; n++;
        }
        if (n >= 4) {
            xpoint_set(&p->pt[KB_PT_PELVIS], sx / n, sy / n, sz / n, su / n, sv / n, n >= 12 ? 1 : n / 12.0f);
            p->xflags |= KB_X_PELVIS;
        }
    }

    /* feet: the lowest cells; two clusters along their widest horizontal spread */
    if (!(p->xflags & KB_X_CUT_BOTTOM)) {
        float fy = b->bottom + FOOT_BAND_M;
        float minx = 1e9f, maxx = -1e9f, minz = 1e9f, maxz = -1e9f;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] > fy) continue;
            if (wx[i] < minx) minx = wx[i];
            if (wx[i] > maxx) maxx = wx[i];
            if (wz[i] < minz) minz = wz[i];
            if (wz[i] > maxz) maxz = wz[i];
            n++;
        }
        if (n >= 3) {
            int alongx = maxx - minx >= maxz - minz;
            float spread = alongx ? maxx - minx : maxz - minz;
            float mid = alongx ? (minx + maxx) / 2 : (minz + maxz) / 2;
            double s[2][5] = { { 0 } };
            int c[2] = { 0, 0 };
            for (int k = b->qs; k < b->qe; k++) {
                int i = queue[k];
                if (wy[i] > fy) continue;
                int side = spread > FOOT_SPLIT_M ? ((alongx ? wx[i] : wz[i]) >= mid) : 0;
                s[side][0] += wx[i]; s[side][1] += wy[i]; s[side][2] += wz[i];
                s[side][3] += i % KB_W; s[side][4] += i / KB_W; c[side]++;
            }
            kb_xpoint f[2];
            memset(f, 0, sizeof f);
            for (int q = 0; q < 2; q++)
                if (c[q]) xpoint_set(&f[q], s[q][0] / c[q], s[q][1] / c[q], s[q][2] / c[q], s[q][3] / c[q], s[q][4] / c[q], 1);
            if (c[1] == 0) { f[1] = f[0]; f[0].conf = f[1].conf = 0.5f; p->xflags |= KB_X_ONE_FOOT; }
            else order_pair(&f[0], &f[1]);
            p->pt[KB_PT_FOOT0] = f[0]; p->pt[KB_PT_FOOT1] = f[1];
            p->xflags |= KB_X_FOOT0 | KB_X_FOOT1;
        }
    }
}

/* 8-connected boundary of blob [lab] from its first raster cell [start] (Gonzalez & Woods boundary
 * following), decimated to KB_OL_MAX cells. */
static void outline_of(int lab, int start, const uint16_t *grid, kb_person *p) {
    static const int DU[8] = { 1, 1, 0, -1, -1, -1, 0, 1 };  /* E NE N NW W SW S SE (v down) */
    static const int DV[8] = { 0, -1, -1, -1, 0, 1, 1, 1 };
    static int path[4096];
    int n = 0, su = start % KB_W, sv = start / KB_W, cu = su, cv = sv, dir = 7;
    for (int steps = 0; steps < 4096; steps++) {
        path[n++] = cv * KB_W + cu;
        int found = 0;
        int d0 = (dir & 1) ? (dir + 6) & 7 : (dir + 7) & 7;
        for (int k = 0; k < 8; k++) {
            int d = (d0 + k) & 7, u = cu + DU[d], v = cv + DV[d];
            if (u < 0 || v < 0 || u >= KB_W || v >= KB_H || label[v * KB_W + u] != lab) continue;
            cu = u; cv = v; dir = d; found = 1;
            break;
        }
        if (!found || (cu == su && cv == sv)) break;
        if (n >= 4096) break;
    }
    int m = n > KB_OL_MAX ? KB_OL_MAX : n;
    for (int k = 0; k < m; k++) {
        int i = path[(int)((long)k * n / m)];
        p->ol_u[k] = (uint8_t)(i % KB_W);
        p->ol_v[k] = (uint8_t)(i / KB_W);
        p->ol_d[k] = grid[i];
    }
    p->ol_n = (uint8_t)m;
}

/* Full-resolution window: the point becomes the centroid of the 640x480 pixels of the person within
 * [r] m of it (up to 16x the cells of the grid, so much less jitter). 1 when refined. */
static int refine_point(const uint8_t *packed, kb_xpoint *pt, float r) {
    if (pt->conf <= 0) return 0;
    float d = pt->y * rot_sp + pt->z * rot_cp; /* back to the camera's depth axis */
    if (d < 0.4f) return 0;
    /* pixel of the point: invert the grid mapping (cell centre = pixel 4u+2) */
    float uc = pt->u * KB_W - 0.5f, vc = pt->v * KB_H - 0.5f;
    int px0 = (int)(uc * KB_STEP + 2), py0 = (int)(vc * KB_STEP + 2);
    int R = (int)(r * 580.0f / d);
    if (R < 4) R = 4;
    if (R > 48) R = 48;
    double sx = 0, sy = 0, sz = 0, su = 0, sv = 0;
    int n = 0;
    float r2 = r * r;
    for (int py = py0 - R; py <= py0 + R; py++) {
        if (py < 0 || py >= KB_DEPTH_H) continue;
        for (int px = px0 - R; px <= px0 + R; px++) {
            if (px < 0 || px >= KB_DEPTH_W) continue;
            int mm = lut[packed_at(packed, (uint32_t)py * KB_DEPTH_W + (uint32_t)px, 11)];
            if (mm < 400) continue;
            int bgv = bg[(py / KB_STEP) * KB_W + px / KB_STEP];
            if (bgv && mm >= bgv - fg_margin(mm, cfg_fg_mode)) continue;
            float dm = mm / 1000.0f;
            if (fabsf(dm - d) > r) continue;
            float uf = (px - 2) / (float)KB_STEP, vf = (py - 2) / (float)KB_STEP, x, y, z;
            cell_to_world(uf, vf, dm, &x, &y, &z);
            float ex = x - pt->x, ey = y - pt->y, ez = z - pt->z;
            if (ex * ex + ey * ey + ez * ez >= r2) continue;
            sx += x; sy += y; sz += z; su += uf; sv += vf; n++;
        }
    }
    if (n < 6) return 0;
    xpoint_set(pt, sx / n, sy / n, sz / n, su / n, sv / n, pt->conf);
    return 1;
}

static double mono_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

/* Hands of everyone first, then heads, then feet, within the time budget. */
static void refine_all(const uint8_t *packed, kb_person *found, int nb, kb_result *res) {
    double t0 = mono_ms(), budget = cfg_fine_ms;
    res->dropped = 0;
    if (!packed || budget <= 0) { res->fine_ms = 0; return; }
    for (int k = 0; k < nb; k++) {
        int a = refine_point(packed, &found[k].pt[KB_PT_HAND0], 0.10f);
        int b = refine_point(packed, &found[k].pt[KB_PT_HAND1], 0.10f);
        if (a || b) found[k].xflags |= KB_X_FINE_HANDS;
    }
    if (mono_ms() - t0 > budget * 0.5) res->dropped = 2;
    else for (int k = 0; k < nb; k++)
        if (refine_point(packed, &found[k].pt[KB_PT_HEAD], 0.12f)) found[k].xflags |= KB_X_FINE_HEAD;
    if (res->dropped == 0 && mono_ms() - t0 > budget * 0.75) res->dropped = 1;
    else if (res->dropped == 0) for (int k = 0; k < nb; k++) {
        kb_person *p = &found[k];
        int a = refine_point(packed, &p->pt[KB_PT_FOOT0], 0.10f);
        int b = (p->xflags & KB_X_ONE_FOOT) ? 0 : refine_point(packed, &p->pt[KB_PT_FOOT1], 0.10f);
        if (p->xflags & KB_X_ONE_FOOT) { float c = p->pt[KB_PT_FOOT1].conf; p->pt[KB_PT_FOOT1] = p->pt[KB_PT_FOOT0]; p->pt[KB_PT_FOOT1].conf = c; }
        if (a || b) p->xflags |= KB_X_FINE_FEET;
    }
    res->fine_ms = (float)(mono_ms() - t0);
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

int kb_step(const uint16_t *grid, int64_t t_ms, kb_result *res) { return kb_step_full(grid, NULL, t_ms, res); }

int kb_step_full(const uint16_t *grid, const uint8_t *packed, int64_t t_ms, kb_result *res) {
    double t_start = mono_ms();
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
    float mount = cfg_mount, roll = cfg_roll, pitch_deg = cfg_pitch;
    int fg_mode = cfg_fg_mode;
    set_rotation(pitch_deg, roll);

    for (int i = 0; i < KB_N; i++) {
        int d = grid[i], b = bg[i];
        fg[i] = d >= 400 && d <= 6000 && (b == 0 || d < b - fg_margin(d, fg_mode));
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
            float d = grid[i] / 1000.0f, xc, y, z;
            cell_to_world((float)u, (float)v, d, &xc, &y, &z);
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
        parts2_of(b, p, mount);
        outline_of(label[queue[b->qs]], queue[b->qs], grid, p);
    }
    memcpy(prev_fg, fg, sizeof fg);
    refine_all(packed, found, nb, res);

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
    res->pitch_deg = pitch_deg;
    res->roll_deg = roll;
    res->mount_h = mount;
    res->learning = learning;
    res->has_bg = has_bg;
    res->this_step_ms = (float)(mono_ms() - t_start);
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

float kb_measure_floor(const uint16_t *grid, float pitch_deg) { return kb_measure_floor2(grid, pitch_deg, 0); }

float kb_measure_floor2(const uint16_t *grid, float pitch_deg, float roll_deg) {
    float p = pitch_deg * (float)M_PI / 180.0f, cp = cosf(p), sp = sinf(p);
    float r = roll_deg * (float)M_PI / 180.0f, cr = roll_deg == 0 ? 1 : cosf(r), sr = roll_deg == 0 ? 0 : sinf(r);
    int hist[200] = { 0 }; /* 2 cm bins from 0.3 to 4.3 m below the camera */
    for (int v = 0; v < KB_H; v++) for (int u = 0; u < KB_W; u++) {
        float d = grid[v * KB_W + u] / 1000.0f;
        if (d == 0) continue;
        float yc = -(v - CYg) * d / FOC;
        if (sr != 0) yc = (u - CXg) * d / FOC * sr + yc * cr;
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

int kb_record_ext(const kb_result *r, uint8_t *out, int cap) {
    int need = KB_EXT_HEAD;
    for (int k = 0; k < r->count; k++) need += KB_EXT_PERSON + r->p[k].ol_n * 4;
    if (cap < need) return -1;
    uint8_t *o = out;
    o = put_u32(o, KB_EXT_MAGIC);
    o = put_u16(o, 1);
    o = put_u16(o, KB_EXT_PERSON);
    o = put_f32(o, r->roll_deg);
    o = put_f32(o, r->wait_ms);
    o = put_f32(o, r->this_step_ms);
    o = put_f32(o, r->fine_ms);
    *o++ = (uint8_t)r->count;
    *o++ = r->dropped;
    *o++ = 0; *o++ = 0;
    for (int k = 0; k < r->count; k++) {
        const kb_person *p = &r->p[k];
        o = put_u16(o, p->id);
        o = put_u16(o, p->xflags);
        o = put_f32(o, p->axis_deg);
        o = put_f32(o, p->axis_q);
        for (int j = 0; j < KB_PTS; j++) {
            const kb_xpoint *q = &p->pt[j];
            o = put_f32(o, q->x); o = put_f32(o, q->y); o = put_f32(o, q->z);
            o = put_f32(o, q->u); o = put_f32(o, q->v); o = put_f32(o, q->conf);
        }
        o = put_u16(o, p->ol_n);
        for (int j = 0; j < p->ol_n; j++) { *o++ = p->ol_u[j]; *o++ = p->ol_v[j]; o = put_u16(o, p->ol_d[j]); }
    }
    return (int)(o - out);
}

int kb_record2(const kb_result *r, int with_mask, uint8_t *out, int cap) {
    int n = kb_record(r, with_mask, out, cap);
    if (n < 0) return n;
    int m = kb_record_ext(r, out + n, cap - n);
    return m < 0 ? n : n + m;
}
