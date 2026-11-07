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
#define CXg (KB_W / 2.0f - 0.5f) /* cell u is sampled at pixel 4u+2: centre = pixel 320, as KinectCam */
#define CYg (KB_H / 2.0f - 0.5f)
#define FG_MM 120               /* foreground: this much in front of the background */
#define JOIN_MM 200             /* neighbours closer than this in depth join a blob */
#define MIN_AREA 0.06f          /* m^2: a person seen from any side */
#define MIN_CELLS 12
#define TRACK_M 0.7f            /* match radius frame to frame */
#define LOST_M 0.7f             /* match radius for a lost track, plus LOST_GROW per second lost */
#define LOST_GROW 1.0f          /* m/s: how far a hidden person may have walked */
#define LOST_CAP 2.5f
#define LOST_MS 10000           /* a person who vanishes is remembered this long (same id back) */
#define FLICKER_MS 500          /* a track that lived less than this is junk: forgotten after 1 s */
#define FRAG_M 0.6f             /* a small blob this close to a bigger one is a part of it... */
#define FRAG_AREA 0.25f         /* ...if smaller than this share of it... */
#define FRAG_FLOOR 0.35f        /* ...and not reaching this close to the floor (a toddler does) */
#define SIG_TOL 0.12f           /* standing height difference tolerated when re-identifying, m */
#define CHILD_H 1.40f
#define FLOOR_MAX_DP 3.0f       /* floor plane: pitch correction kept up to this (deg)... */
#define FLOOR_MAX_DH 0.30f      /* ...and a height this close to the measured mount (m) */
#define FLOOR_REFIT_MS 5000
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

/* Each cell: the lower median of the 2x2 pixels at its centre (pixels 4u+1..4u+2), not one pixel
 * (plan kinect-tracking-v3 T2.1). Less depth-step noise, and at an edge the near side wins (two near +
 * two far gives the near value): never an average across the edge, which is a "flying" point between a
 * person and the wall. */
void kb_sample_depth(const uint8_t *packed, int step, uint16_t *out) {
    int ow = KB_DEPTH_W / step, oh = KB_DEPTH_H / step, c = step / 2;
    for (int v = 0; v < oh; v++) {
        uint32_t r1 = (uint32_t)(v * step + c) * KB_DEPTH_W + c, r0 = r1 - (c ? KB_DEPTH_W : 0);
        for (int u = 0; u < ow; u++) {
            uint32_t o = (uint32_t)(u * step), b = c ? 1 : 0;
            uint16_t s[4] = { lut[packed_at(packed, r0 + o - b, 11)], lut[packed_at(packed, r0 + o, 11)],
                              lut[packed_at(packed, r1 + o - b, 11)], lut[packed_at(packed, r1 + o, 11)] };
            int n = 0;
            uint16_t q[4];
            for (int k = 0; k < 4; k++) {
                uint16_t d = s[k];
                if (!d || d >= 10000) continue;
                int j = n++;
                while (j > 0 && q[j - 1] > d) { q[j] = q[j - 1]; j--; }
                q[j] = d;
            }
            *out++ = n ? q[(n - 1) / 2] : s[3];
        }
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

/* ---- NV12 for the hardware H.264 encoder (plan kinect-nvr-camera v4 2.1) ----
 *
 * One output pixel per 2x2 Bayer block (step is always even), so the colour pixel and the chroma
 * sample are the same data: no extra loss, and no ARGB round trip. NV12 = Y plane (ow*oh) then
 * interleaved U,V (ow*oh/2). BT.601 limited range, the default MediaCodec colour space.
 */
static inline void nv12_yuv(uint32_t r, uint32_t g, uint32_t b, uint8_t *y, uint8_t *u, uint8_t *v) {
    int yy = (77 * (int)r + 150 * (int)g + 29 * (int)b) >> 8;
    int uu = ((-43 * (int)r - 84 * (int)g + 128 * (int)b) >> 8) + 128;
    int vv = ((128 * (int)r - 107 * (int)g - 21 * (int)b) >> 8) + 128;
    *y = (uint8_t)(yy < 16 ? 16 : yy > 235 ? 235 : yy);
    *u = (uint8_t)(uu < 16 ? 16 : uu > 240 ? 240 : uu);
    *v = (uint8_t)(vv < 16 ? 16 : vv > 240 ? 240 : vv);
}

int kb_bayer_nv12(const uint8_t *b, int step, uint8_t *out) {
    if (step < 2) step = 2;
    int ow = KB_DEPTH_W / step, oh = KB_DEPTH_H / step;
    uint8_t *yp = out, *uvp = out + ow * oh;
    for (int v = 0; v < oh; v++) {
        int by = (v * step) & ~1;
        const uint8_t *r0 = b + by * KB_DEPTH_W, *r1 = r0 + KB_DEPTH_W;
        for (int u = 0; u < ow; u++) {
            int bx = (u * step) & ~1;
            uint32_t g = ((uint32_t)r0[bx] + r1[bx + 1]) >> 1, r = r0[bx + 1], bl = r1[bx];
            uint8_t yy, uu, vv;
            nv12_yuv(r, g, bl, &yy, &uu, &vv);
            yp[v * ow + u] = yy;
            /* one chroma sample per 2x2 output block, taken from its top-left pixel */
            if ((v & 1) == 0 && (u & 1) == 0) {
                int i = (v / 2) * ow + (u & ~1);
                uvp[i] = uu; uvp[i + 1] = vv;
            }
        }
    }
    return ow * oh;
}

int kb_ir_nv12(const uint8_t *packed10, int step, uint8_t *out) {
    int ow = KB_IR_W / step, oh = KB_IR_H / step;
    uint8_t *yp = out, *uvp = out + ow * oh;
    for (int v = 0; v < oh; v++) {
        uint32_t row = (uint32_t)(v * step) * KB_IR_W;
        for (int u = 0; u < ow; u++) {
            unsigned x = packed_at(packed10, row + (uint32_t)(u * step), 10) >> 1;
            if (x > 235) x = 235;
            if (x < 16) x = 16;
            yp[v * ow + u] = (uint8_t)x;
            if ((v & 1) == 0 && (u & 1) == 0) {
                int i = (v / 2) * ow + (u & ~1);
                uvp[i] = 128; uvp[i + 1] = 128;
            }
        }
    }
    return ow * oh;
}

int kb_depth_nv12(const uint8_t *packed, int step, uint8_t *out) {
    int ow = KB_DEPTH_W / step, oh = KB_DEPTH_H / step, c = step / 2;
    uint8_t *yp = out, *uvp = out + ow * oh;
    for (int v = 0; v < oh; v++) {
        uint32_t row = (uint32_t)(v * step + c) * KB_DEPTH_W + c;
        for (int u = 0; u < ow; u++) {
            uint32_t argb = argb_lut[packed_at(packed, row + (uint32_t)(u * step), 11)];
            uint32_t r = (argb >> 16) & 0xff, g = (argb >> 8) & 0xff, b = argb & 0xff;
            uint8_t yy, uu, vv;
            nv12_yuv(r, g, b, &yy, &uu, &vv);
            yp[v * ow + u] = yy;
            if ((v & 1) == 0 && (u & 1) == 0) {
                int i = (v / 2) * ow + (u & ~1);
                uvp[i] = uu; uvp[i + 1] = vv;
            }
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
static volatile int cfg_geo;    /* geodesic ends: off on the unit until they are used (CPU, owner 2026-11-04) */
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
    int64_t born;
    float vx, vz;            /* floor velocity, m/s (prediction while hidden) */
    float stature;           /* standing head height, m (0 = unknown): re-identification */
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

void kb_set_geo(int on) { cfg_geo = on; }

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

/* The empty room's floor plane, fitted once per background (T2.2): 0 = not yet, 1 = applied, -1 = none */
static int floor_state;
static float floor_dp, floor_h, floor_fit[4];
static int64_t floor_at_ms;
static int floor_cells;

void kb_set_background(const uint16_t *b) {
    if (b) { memcpy(bg, b, sizeof bg); has_bg = 1; } else has_bg = 0;
    floor_state = 0;
}

int kb_floor_state(float out[6]) {
    out[0] = floor_fit[0]; out[1] = floor_fit[1]; out[2] = floor_fit[2]; out[3] = floor_fit[3];
    out[4] = floor_dp; out[5] = (float)floor_cells;
    return floor_state;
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
    floor_state = 0;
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
#define HEAD_OFF_M 0.50f        /* a leaning head: this far off the torso axis at most... */
#define HEAD_ABOVE_M 0.08f      /* ...this much higher than the top near the axis... */
#define HEAD_CAP_M 0.12f        /* ...with a cap this deep... */
#define HEAD_CAP_AREA 0.014f    /* ...covering this much (m^2: a head ~0.15 x 0.12, an arm ~0.09 x 0.12)... */
#define HEAD_CAP_W 0.12f        /* ...and this wide across the picture (a head ~0.15, a raised forearm ~0.09) */
#define LEAN_AWAY_M 0.20f       /* bent over: the far cap is this far from the top near the axis, */
#define LEAN_CAP_W 0.12f        /* and this wide on its narrow axis in the picture (session 3: bent heads 0.13-0.14, limb ends ~0.08) */
#define HEAD_EXCL_M 0.20f       /* no hand within this of the head's centre (3D) */
#define HAND_SEP_M 0.25f        /* the second hand: this far from the first */
#define ARM_LINE_M 0.15f        /* ...and this far from the line shoulders -> first hand (its own arm) */
#define ARM_NEAR_M 0.45f        /* a candidate this close to the first hand... */
#define ARM_INWARD_M 0.12f      /* ...and this much nearer the shoulders is its elbow/forearm */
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

/* Share of the cells on the straight grid line (u0,v0) -> (u1,v1) (cell units) that belong to blob
 * [lab] or touch it (one cell of slack: the line grazes a limb's edge). */
static float line_fill(int lab, float u0, float v0, float u1, float v1) {
    float du = u1 - u0, dv = v1 - v0;
    int n = (int)(fmaxf(fabsf(du), fabsf(dv)) + 1);
    if (n < 2) return 0;
    int in = 0;
    for (int k = 0; k <= n; k++) {
        int u = (int)(u0 + du * k / n), v = (int)(v0 + dv * k / n), hit = 0;
        for (int a = -1; a <= 1 && !hit; a++) for (int c = -1; c <= 1 && !hit; c++) {
            int uu = u + a, vv = v + c;
            if (uu >= 0 && uu < KB_W && vv >= 0 && vv < KB_H && label[vv * KB_W + uu] == lab) hit = 1;
        }
        in += hit;
    }
    return (float)in / (n + 1);
}

/* Orders two points so that [0] is the "negative" one along the line between them (x first, z when
 * they are mostly one behind the other): stable for the common poses; the core re-associates by
 * continuity anyway. */
static void order_pair(kb_xpoint *a, kb_xpoint *b) {
    float dx = b->x - a->x, dz = b->z - a->z;
    int swap = fabsf(dx) >= fabsf(dz) ? dx < 0 : dz < 0;
    if (swap) { kb_xpoint t = *a; *a = *b; *b = t; }
}

/* Squared distance from (x,y,z) to the segment a -> b. */
static float seg_d2(float x, float y, float z, const kb_xpoint *a, const kb_xpoint *b) {
    float ax = b->x - a->x, ay = b->y - a->y, az = b->z - a->z;
    float px = x - a->x, py = y - a->y, pz = z - a->z;
    float aa = ax * ax + ay * ay + az * az;
    float t = aa > 1e-6f ? (px * ax + py * ay + pz * az) / aa : 0;
    if (t < 0) t = 0; else if (t > 1) t = 1;
    float qx = px - t * ax, qy = py - t * ay, qz = pz - t * az;
    return qx * qx + qy * qy + qz * qz;
}

/* The hidden one of a pair, mirrored horizontally through (cx, cz) (u through [cu]). */
static void mirror_point(const kb_xpoint *seen, double cx, double cz, double cu, kb_xpoint *o) {
    o->x = (float)(2 * cx - seen->x); o->y = seen->y; o->z = (float)(2 * cz - seen->z);
    o->u = (float)(2 * cu - seen->u); o->v = seen->v;
    o->conf = KB_CONF_MIRRORED;
}

#define SH_BAND_LO 0.08f        /* shoulder joints: this far below the shoulder line... */
#define SH_BAND_HI 0.10f        /* ...to this far above it */
#define SH_IN_M 0.08f           /* a shoulder: band cells this far out along the shoulder axis */
#define SH_OUT_M 0.24f          /* ...and no farther (arms held out sideways stay out of it) */
#define LEG_FOOT_UP_M 0.20f     /* lifted leg: its foot at least this far above the floor... */
#define LEG_LOW_CELLS 4         /* ...and fewer off-line cells than this under the knee band */
#define KICK_OUT_M 0.45f        /* high kick: the foot this far out from the body's axis (horizontal)... */
#define KICK_FILL 0.85f         /* ...the hips -> foot line this much on the body... */
#define KICK_FILL_GAP 0.15f     /* ...and that much more than the shoulders -> foot line */
#define LEG_OUT_M 0.25f         /* lifted leg: lower-body cells this far in front of/behind the body */
#define LEG_MIN_CELLS 10
#define LEG_R_M 0.18f           /* lifted leg capsule radius (a thigh is ~15 cm wide) */

/* The head's top, checked by the shape under it (plan kinect-tracking-v3 T1). From the blob's top down in
 * 3 cm slices of height, each slice's widest run of cells across the picture: a head is a head-wide run with
 * a shoulder-wide run 18-36 cm below its top; a raised hand or arm is narrower and its shoulder is 60 cm or
 * more under it (p4 2026-11-04: a raised hand read as the head, the owner's 1.74 m as 2.2 m). The first
 * slice from the top that passes is the crown. Returns 1 with the crown's height and the head's u range. */
#define HS_SLICE 0.03f
#define HS_N 40                 /* 1.2 m under the blob's top */
#define HS_R 0.45f              /* cells this near the torso axis (horizontal): head, shoulders, raised arms */
#define HEAD_MIN_W 0.13f        /* a head ~0.15-0.20 wide (seen from above, front to back); a raised forearm ~0.08, a fist ~0.10 */
#define SHOULDER_MIN_W 0.22f    /* shoulders ~0.40 facing, ~0.25 sideways */
static int head_check(const blob_t *b, float cx, float cz, float *top_y, int *ru0, int *ru1) {
    static uint8_t occ[HS_N][KB_W];
    float dsum[HS_N] = { 0 };
    int dn[HS_N] = { 0 };
    memset(occ, 0, sizeof occ);
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        float dx = wx[i] - cx, dz = wz[i] - cz;
        if (dx * dx + dz * dz > HS_R * HS_R) continue;
        int s = (int)((b->top - wy[i]) / HS_SLICE);
        if (s < 0 || s >= HS_N) continue;
        occ[s][i % KB_W] = 1;
        dsum[s] += wd[i]; dn[s]++;
    }
    float w[HS_N];
    int r0[HS_N], r1[HS_N];
    for (int s = 0; s < HS_N; s++) {
        w[s] = 0; r0[s] = r1[s] = -1;
        if (!dn[s]) continue;
        int best = 0, run = 0;
        for (int u = b->u0; u <= b->u1 + 1; u++) {
            if (u <= b->u1 && occ[s][u]) { run++; continue; }
            if (run > best) { best = run; r0[s] = u - run; r1[s] = u - 1; }
            run = 0;
        }
        w[s] = best * 4.0f * (dsum[s] / dn[s]) / 580.0f;
    }
    for (int s = 0; s + 12 < HS_N; s++) {
        if (!dn[s]) continue;
        int hs = -1;
        for (int q = s + 1; q <= s + 3; q++) if (w[q] >= HEAD_MIN_W && (hs < 0 || w[q] > w[hs])) hs = q;
        if (hs < 0) continue;
        int sh = -1;
        for (int q = s + 6; q <= s + 12; q++) if (w[q] >= SHOULDER_MIN_W && (sh < 0 || w[q] > w[sh])) sh = q;
        if (sh < 0) continue;
        /* the head sits over the middle of its shoulders (a raised arm over one end of them) */
        int mid = (r0[hs] + r1[hs]) / 2, smid = (r0[sh] + r1[sh]) / 2;
        if (abs(mid - smid) * 4 > r1[sh] - r0[sh] + 1) continue;
        int u0 = r0[hs], u1 = r1[hs];
        float top = -1e9f;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k], u = i % KB_W;
            if (u < u0 - 1 || u > u1 + 1) continue;
            int si = (int)((b->top - wy[i]) / HS_SLICE);
            if (si >= s && si <= hs && wy[i] > top) top = wy[i];
        }
        if (top < -1e8f) continue;
        *top_y = top; *ru0 = u0; *ru1 = u1;
        return 1;
    }
    return 0;
}

/* Head, shoulders, both hands (found as two separate extremities, whatever the person's facing),
 * pelvis, knees, feet and the shoulder-line yaw, all from this frame's cells only (never smoothed).
 * [mount] > 0.5: the floor is known (bands by height above it, so cut-off feet don't move the pelvis).
 * Cost: a few passes over the blob's cells (~2000 per person), well under 0.1 ms. */
static float geo_to(const blob_t *b, float sx, float sy, float sz, float tx, float ty, float tz);
#define LEG_GEO_M 0.95f         /* a lifted foot is this far from the chest along the body (a hanging or held-out hand ~0.75-0.85) */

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

    /* head: highest cells near the torso axis (horizontal distance, any facing). Leaning, ducking or
     * crouched, the torso band's centre is not under the head, which then lies off that axis (p1
     * 2026-10-29: crouched, the shoulders were the "head" and the head a raised "hand"): a higher cap
     * off the axis that is head-wide (a raised arm is narrower) is the head. */
    float htop = -1e9f;
    int hi_cell = -1;
    float hcx = (float)cx, hcz = (float)cz;   /* the head search's centre */
    float atop = -1e9f;
    int alt = -1;
    for (int k = b->qs; k < b->qe; k++) {
        int i = queue[k];
        float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz, d2 = dx * dx + dz * dz;
        if (d2 < 0.20f * 0.20f && wy[i] > htop) { htop = wy[i]; hi_cell = i; }
        if (d2 < HEAD_OFF_M * HEAD_OFF_M && wy[i] > atop) { atop = wy[i]; alt = i; }
    }
    if (alt >= 0 && (hi_cell < 0 || atop > htop + HEAD_ABOVE_M)) {
        /* the cap: cells within a head's reach of the top cell and under HEAD_CAP_M of it */
        double sx = 0, sz = 0;
        float cell = 4.0f * wd[alt] / 580.0f;
        int c = 0, u0 = KB_W, u1 = -1;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            float dx = wx[i] - wx[alt], dz = wz[i] - wz[alt];
            if (wy[i] > atop - HEAD_CAP_M && dx * dx + dz * dz < 0.15f * 0.15f) {
                sx += wx[i]; sz += wz[i]; c++;
                int u = i % KB_W;
                if (u < u0) u0 = u;
                if (u > u1) u1 = u;
            }
        }
        if (c * cell * cell >= HEAD_CAP_AREA && (u1 - u0 + 1) * cell >= HEAD_CAP_W) {
            htop = atop; hi_cell = alt; hcx = (float)(sx / c); hcz = (float)(sz / c);
        }
    }
    /* the top found above may be a raised hand: the head is the crown with shoulders under it */
    int head_u0 = 0, head_u1 = KB_W - 1;
    {
        float sure_top;
        int u0, u1;
        if (!(p->xflags & KB_X_CUT_TOP) && head_check(b, (float)cx, (float)cz, &sure_top, &u0, &u1)) {
            p->xflags |= KB_X_HEAD_SURE;
            if (hi_cell < 0 || htop > sure_top + 0.06f) {
                double sx = 0, sz = 0;
                int c = 0;
                for (int k = b->qs; k < b->qe; k++) {
                    int i = queue[k], u = i % KB_W;
                    if (u < u0 - 1 || u > u1 + 1 || wy[i] < sure_top - HEAD_CAP_M || wy[i] > sure_top) continue;
                    sx += wx[i]; sz += wz[i]; c++;
                    if (wy[i] >= sure_top) hi_cell = i;
                }
                if (c) { htop = sure_top; hcx = (float)(sx / c); hcz = (float)(sz / c); head_u0 = u0 - 1; head_u1 = u1 + 1; }
            }
        }
    }
    /* bent forward (a duck, a crouch seen from behind): the head is lower than the back, at the far end
     * of the upper body from the hips (session 3: the back was the "head", the head a "hand"). The cells
     * farthest from the hips' band centre, if they form a head-wide cap (a raised or punching forearm is
     * narrower) away from the top found above, are the head. */
    int lean_head = 0;
    double lh[5] = { 0 };
    {
        float plo = floor_y + 0.38f * h, phi = floor_y + 0.56f * h;
        double px = 0, py = 0, pz = 0;
        int pn = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < plo || wy[i] > phi) continue;
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
            if (dx * dx + dz * dz > 0.35f * 0.35f) continue;
            px += wx[i]; py += wy[i]; pz += wz[i]; pn++;
        }
        if (pn >= 6) {
            px /= pn; py /= pn; pz /= pn;
            float dmax = 0;
            int e = -1;
            for (int k = b->qs; k < b->qe; k++) {
                int i = queue[k];
                if (wy[i] < py + 0.15) continue;
                float dx = (float)(wx[i] - px), dy = (float)(wy[i] - py), dz = (float)(wz[i] - pz), d2 = dx * dx + dy * dy + dz * dz;
                if (d2 > dmax) { dmax = d2; e = i; }
            }
            dmax = sqrtf(dmax);
            int away = e >= 0 && (hi_cell < 0 || (wx[e] - wx[hi_cell]) * (wx[e] - wx[hi_cell]) + (wy[e] - wy[hi_cell]) * (wy[e] - wy[hi_cell]) +
                                  (wz[e] - wz[hi_cell]) * (wz[e] - wz[hi_cell]) > LEAN_AWAY_M * LEAN_AWAY_M);
            if (away) {
                float cell = 4.0f * wd[e] / 580.0f;
                /* shape in the picture: a limb's end is long and thin, a head round. Narrow-axis width of
                 * the cap's cells (uniform spread: width = sqrt(12 * smallest variance)) */
                double su = 0, sv = 0, suu = 0, svv = 0, suv = 0;
                int c = 0;
                for (int k = b->qs; k < b->qe; k++) {
                    int i = queue[k];
                    float dx = (float)(wx[i] - px), dy = (float)(wy[i] - py), dz = (float)(wz[i] - pz);
                    float ex = wx[i] - wx[e], ey = wy[i] - wy[e], ez = wz[i] - wz[e];
                    if (sqrtf(dx * dx + dy * dy + dz * dz) < dmax - HEAD_CAP_M || ex * ex + ey * ey + ez * ez > 0.18f * 0.18f) continue;
                    lh[0] += wx[i]; lh[1] += wy[i]; lh[2] += wz[i]; lh[3] += i % KB_W; lh[4] += i / KB_W; c++;
                    double u = (i % KB_W) * cell, v = (i / KB_W) * cell;
                    su += u; sv += v; suu += u * u; svv += v * v; suv += u * v;
                }
                int wide = 0;
                if (c >= 3) {
                    double mu = su / c, mv = sv / c, vuu = suu / c - mu * mu, vvv = svv / c - mv * mv, vuv = suv / c - mu * mv;
                    double tr = vuu + vvv, det = vuu * vvv - vuv * vuv;
                    double lmin = tr / 2 - sqrt(fmax(0, tr * tr / 4 - det));
                    wide = sqrt(12 * fmax(0, lmin)) + cell >= LEAN_CAP_W;
                }
                if (c >= 3 && c * cell * cell >= HEAD_CAP_AREA && wide) {
                    for (int q = 0; q < 5; q++) lh[q] /= c;
                    lean_head = 1;
                }
            }
        }
    }
    float shoulder_y = b->top - 0.30f;
    if (lean_head && !(p->xflags & KB_X_HEAD_SURE)) {
        xpoint_set(&p->pt[KB_PT_HEAD], lh[0], lh[1], lh[2], lh[3], lh[4], 1);
        p->xflags |= KB_X_HEAD;
        shoulder_y = (float)lh[1] - 0.25f;
    } else if (hi_cell >= 0) {
        double sx = 0, sy = 0, sz = 0, su = 0, sv = 0;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            float dx = wx[i] - hcx, dz = wz[i] - hcz;
            int u = i % KB_W;
            if (u >= head_u0 && u <= head_u1 && dx * dx + dz * dz < 0.20f * 0.20f && wy[i] > htop - 0.15f && wy[i] <= htop) {
                sx += wx[i]; sy += wy[i]; sz += wz[i]; su += i % KB_W; sv += i / KB_W; n++;
            }
        }
        if (n >= 3 && !((p->xflags & KB_X_CUT_TOP) && n < 6)) {
            xpoint_set(&p->pt[KB_PT_HEAD], sx / n, sy / n, sz / n, su / n, sv / n, 1);
            p->xflags |= KB_X_HEAD;
        }
        shoulder_y = htop - 0.30f;
    }

    /* the shoulders' centre is under the head: the torso centroid shifts towards an arm held out */
    float scx = (float)cx, scz = (float)cz;
    if (p->xflags & KB_X_HEAD) { scx = p->pt[KB_PT_HEAD].x; scz = p->pt[KB_PT_HEAD].z; }

    /* shoulder line: principal axis of the shoulder band seen from above (the ceiling view shows the
     * shoulder tops); q says how clear it is */
    float ax_x = 1, ax_z = 0;    /* unit vector along the shoulder line (horizontal) */
    {
        double sx = 0, sz = 0, sxx = 0, szz = 0, sxz = 0;
        n = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < shoulder_y - 0.15f || wy[i] > shoulder_y + 0.10f) continue;
            float dx = wx[i] - scx, dz = wz[i] - scz;
            if (dx * dx + dz * dz > 0.30f * 0.30f) continue;
            sx += dx; sz += dz; sxx += dx * dx; szz += dz * dz; sxz += dx * dz; n++;
        }
        if (n >= 8) {
            double mx = sx / n, mz = sz / n;
            double vxx = sxx / n - mx * mx, vzz = szz / n - mz * mz, vxz = sxz / n - mx * mz;
            double tr = vxx + vzz, det = vxx * vzz - vxz * vxz;
            double disc = sqrt(fmax(0, tr * tr / 4 - det));
            double l1 = tr / 2 + disc, l2 = tr / 2 - disc;
            double th = 0.5 * atan2(2 * vxz, vxx - vzz);
            p->axis_deg = (float)(th * 180 / M_PI);
            p->axis_q = l1 > 1e-9 ? (float)((l1 - l2) / (l1 + l2)) : 0;
            ax_x = (float)cos(th); ax_z = (float)sin(th);
        }
    }

    /* shoulders: the shoulder-band cells on each side of the torso along the shoulder line, between
     * SH_IN_M and SH_OUT_M out (the joint, not the neck and not an arm held out). One side hidden
     * (seen from the side): mirrored from the other through the band's centre, at KB_CONF_MIRRORED. */
    {
        double s[2][5] = { { 0 } }, c5[5] = { 0 };
        int c[2] = { 0, 0 }, call = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < shoulder_y - SH_BAND_LO || wy[i] > shoulder_y + SH_BAND_HI) continue;
            float dx = wx[i] - scx, dz = wz[i] - scz;
            float t = dx * ax_x + dz * ax_z, perp = -dx * ax_z + dz * ax_x;
            if (fabsf(perp) > 0.25f || fabsf(t) > SH_OUT_M) continue;
            c5[0] += wx[i]; c5[1] += wz[i]; c5[2] += i % KB_W; c5[3] += i / KB_W; call++;
            if (fabsf(t) < SH_IN_M) continue;
            int q = t >= 0;
            s[q][0] += wx[i]; s[q][1] += wy[i]; s[q][2] += wz[i]; s[q][3] += i % KB_W; s[q][4] += i / KB_W; c[q]++;
        }
        float qf = p->axis_q >= 0.2f ? 1.0f : 0.5f;   /* no clear shoulder line: the split is weaker */
        kb_xpoint sh[2];
        memset(sh, 0, sizeof sh);
        for (int q = 0; q < 2; q++)
            if (c[q] >= 4) {
                float cf = c[q] >= 10 ? 1.0f : c[q] / 10.0f;
                xpoint_set(&sh[q], s[q][0] / c[q], s[q][1] / c[q], s[q][2] / c[q], s[q][3] / c[q], s[q][4] / c[q], cf * qf);
            }
        if (call >= 8 && (sh[0].conf > 0) != (sh[1].conf > 0)) {
            int seen = sh[0].conf > 0 ? 0 : 1;
            mirror_point(&sh[seen], c5[0] / call, c5[1] / call, (c5[2] / call + 0.5) / KB_W, &sh[1 - seen]);
        }
        if (sh[0].conf > 0 || sh[1].conf > 0) {
            order_pair(&sh[0], &sh[1]);
            p->pt[KB_PT_SHOULDER0] = sh[0]; p->pt[KB_PT_SHOULDER1] = sh[1];
        }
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
    kb_xpoint f[2];
    memset(f, 0, sizeof f);
    int feet = 0;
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
            for (int q = 0; q < 2; q++)
                if (c[q]) xpoint_set(&f[q], s[q][0] / c[q], s[q][1] / c[q], s[q][2] / c[q], s[q][3] / c[q], s[q][4] / c[q], 1);
            if (c[1] == 0) { f[1] = f[0]; f[0].conf = f[1].conf = 0.5f; p->xflags |= KB_X_ONE_FOOT; }
            else order_pair(&f[0], &f[1]);
            feet = 1;
        }
    }

    /* a lifted leg: lower-body cells (knee height to just under the hips) clearly in front of or
     * behind the body, i.e. off the shoulder line (sideways is where the arms hang). Only when
     * standing (sitting has both thighs forward). Its knee is the highest of those cells, its foot
     * the one farthest from the knee. */
    kb_xpoint up_knee, up_foot;
    memset(&up_knee, 0, sizeof up_knee);
    memset(&up_foot, 0, sizeof up_foot);
    int leg_up = 0;
    int has_axis = p->axis_q >= 0.25f;
    float llo = floor_y + 0.18f * h, lhi = floor_y + 0.56f * h;
    if ((p->posture == KB_POSTURE_STANDING || p->posture == KB_POSTURE_UNKNOWN) && h > 0.8f) {
        int top_i = -1, cnt = 0;
        float top_y = -1e9f;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < llo || wy[i] > lhi) continue;
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
            float out = has_axis ? fabsf(-dx * ax_z + dz * ax_x) : sqrtf(dx * dx + dz * dz) - 0.05f;
            if (out < LEG_OUT_M) continue;
            cnt++;
            if (wy[i] > top_y) { top_y = wy[i]; top_i = i; }
        }
        if (cnt >= LEG_MIN_CELLS && top_i >= 0 && xpoint_around(b, top_i, 0.10f, 0.8f, &up_knee)) {
            leg_up = 1;
            p->xflags |= KB_X_LEG_UP;
            float far = 0;
            int far_i = -1;
            for (int k = b->qs; k < b->qe; k++) {
                int i = queue[k];
                if (wy[i] < llo - 0.10f || wy[i] > lhi) continue;
                float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
                float out = has_axis ? fabsf(-dx * ax_z + dz * ax_x) : sqrtf(dx * dx + dz * dz) - 0.05f;
                if (out < LEG_OUT_M - 0.05f) continue;
                float ex = wx[i] - up_knee.x, ey = wy[i] - up_knee.y, ez = wz[i] - up_knee.z;
                float d = ex * ex + ey * ey + ez * ez;
                if (d > far) { far = d; far_i = i; }
            }
            if (far_i >= 0 && far > 0.25f * 0.25f) xpoint_around(b, far_i, 0.08f, 0.7f, &up_foot);
            /* a step is not a kick: the leg's far end must be clearly off the floor and the leg must not
             * go on down to the floor or the picture's edge (p1 2026-10-29 session 3: every stride
             * towards or away from the wall was a "lifted leg") */
            int low = 0;   /* the same off-line leg below the knee band: it still reaches the floor */
            for (int k = b->qs; k < b->qe; k++) {
                int i = queue[k];
                if (wy[i] >= llo) continue;
                float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
                float out = has_axis ? fabsf(-dx * ax_z + dz * ax_x) : sqrtf(dx * dx + dz * dz) - 0.05f;
                if (out >= LEG_OUT_M - 0.05f) low++;
            }
            if (up_foot.conf <= 0 || up_foot.y < floor_y + LEG_FOOT_UP_M || low >= LEG_LOW_CELLS) {
                leg_up = 0;
                p->xflags &= ~KB_X_LEG_UP;
                memset(&up_knee, 0, sizeof up_knee);
                memset(&up_foot, 0, sizeof up_foot);
            }
        }
    }

    /* a high kick (side kick, roundhouse: the foot at hip height or above, out of the band above): the
     * farthest low cell out from the body is a foot when a straight line from the hips to it runs along
     * the body (a leg) while one from the shoulders crosses empty space; for a punch it is the other way
     * round (session 3: side kicks were "hands"). Lines are walked on the cell grid. */
    if (!leg_up && (p->xflags & KB_X_PELVIS) && h > 0.8f &&
        (p->pt[KB_PT_SHOULDER0].conf > 0 || p->pt[KB_PT_SHOULDER1].conf > 0)) {
        float best = KICK_OUT_M;
        int e = -1;
        for (int k = b->qs; k < b->qe; k++) {
            int i = queue[k];
            if (wy[i] < floor_y + 0.25f * h || wy[i] > shoulder_y - 0.10f) continue;
            float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz, hd = sqrtf(dx * dx + dz * dz);
            if (hd > best) { best = hd; e = i; }
        }
        if (e >= 0) {
            int lab = label[queue[b->qs]];
            const kb_xpoint *s0 = &p->pt[KB_PT_SHOULDER0], *s1 = &p->pt[KB_PT_SHOULDER1], *pv = &p->pt[KB_PT_PELVIS];
            float su = s0->conf > 0 && s1->conf > 0 ? (s0->u + s1->u) / 2 : s0->conf > 0 ? s0->u : s1->u;
            float sv = s0->conf > 0 && s1->conf > 0 ? (s0->v + s1->v) / 2 : s0->conf > 0 ? s0->v : s1->v;
            float eu = e % KB_W + 0.5f, ev = e / KB_W + 0.5f;
            float hip_fill = line_fill(lab, pv->u * KB_W, pv->v * KB_H, eu, ev);
            float sh_fill = line_fill(lab, su * KB_W, sv * KB_H, eu, ev);
            if (hip_fill >= KICK_FILL && hip_fill > sh_fill + KICK_FILL_GAP &&
                xpoint_around(b, e, 0.08f, 0.7f, &up_foot)) {
                /* the knee: halfway along the leg */
                int mu = (int)((pv->u * KB_W + eu) / 2), mv = (int)((pv->v * KB_H + ev) / 2);
                int mi = mv * KB_W + mu;
                if (mu >= 0 && mu < KB_W && mv >= 0 && mv < KB_H && label[mi] == lab) xpoint_around(b, mi, 0.10f, 0.7f, &up_knee);
                else { up_knee = up_foot; up_knee.x = (pv->x + up_foot.x) / 2; up_knee.y = (pv->y + up_foot.y) / 2;
                       up_knee.z = (pv->z + up_foot.z) / 2; up_knee.u = (pv->u + up_foot.u) / 2; up_knee.v = (pv->v + up_foot.v) / 2; }
                leg_up = 1;
                p->xflags |= KB_X_LEG_UP;
            }
        }
    }

    /* a lifted leg is far from the chest along the body; a hand hanging beside the hips or held out while
     * squatting is not (p4 2026-11-04: the "lifted foot" was a hand 0.8 m up in half the squat frames) */
    if (leg_up && up_foot.conf > 0 && (p->xflags & KB_X_PELVIS)) {
        const kb_xpoint *pv = &p->pt[KB_PT_PELVIS], *hd = &p->pt[KB_PT_HEAD];
        float sy = hd->conf > 0 ? pv->y + 0.6f * (hd->y - pv->y) : pv->y + 0.35f;
        float g = geo_to(b, pv->x, sy, pv->z, up_foot.x, up_foot.y, up_foot.z);
        if (g < LEG_GEO_M) {
            leg_up = 0;
            p->xflags &= ~KB_X_LEG_UP;
            memset(&up_knee, 0, sizeof up_knee);
            memset(&up_foot, 0, sizeof up_foot);
        }
    }

    /* knees: the knee band of each leg (the feet's split), from cells only. Lifted leg: its knee is
     * the one found above, and the band only holds the standing leg. */
    {
        float klo = floor_y + 0.22f * h, khi = floor_y + 0.32f * h;
        int band_ok = !(p->xflags & KB_X_CUT_BOTTOM) || klo > b->bottom + 0.03f;
        kb_xpoint kn[2];
        memset(kn, 0, sizeof kn);
        if (band_ok && h > 0.8f) {
            double s[2][5] = { { 0 } };
            int c[2] = { 0, 0 };
            int two = feet && !(p->xflags & KB_X_ONE_FOOT) && !leg_up;
            for (int k = b->qs; k < b->qe; k++) {
                int i = queue[k];
                if (wy[i] < klo || wy[i] > khi) continue;
                float dx = wx[i] - (float)cx, dz = wz[i] - (float)cz;
                if (dx * dx + dz * dz > 0.35f * 0.35f) continue;
                if (leg_up) {
                    float out = has_axis ? fabsf(-dx * ax_z + dz * ax_x) : sqrtf(dx * dx + dz * dz) - 0.05f;
                    if (out >= LEG_OUT_M - 0.05f) continue;
                }
                int q = 0;
                if (two) {   /* nearer foot, horizontally */
                    float a0 = (wx[i] - f[0].x) * (wx[i] - f[0].x) + (wz[i] - f[0].z) * (wz[i] - f[0].z);
                    float a1 = (wx[i] - f[1].x) * (wx[i] - f[1].x) + (wz[i] - f[1].z) * (wz[i] - f[1].z);
                    q = a1 < a0;
                }
                s[q][0] += wx[i]; s[q][1] += wy[i]; s[q][2] += wz[i]; s[q][3] += i % KB_W; s[q][4] += i / KB_W; c[q]++;
            }
            for (int q = 0; q < 2; q++)
                if (c[q] >= 4) {
                    float cf = c[q] >= 10 ? 1.0f : c[q] / 10.0f;
                    xpoint_set(&kn[q], s[q][0] / c[q], s[q][1] / c[q], s[q][2] / c[q], s[q][3] / c[q], s[q][4] / c[q], cf);
                }
            if (!two && kn[0].conf > 0) {   /* legs together (or one standing leg): one cluster */
                kn[1] = kn[0];
                if (!leg_up) kn[0].conf = kn[1].conf = 0.5f * kn[0].conf;
            }
            if (two && (kn[0].conf > 0) != (kn[1].conf > 0)) {   /* one knee hidden behind the other */
                int seen = kn[0].conf > 0 ? 0 : 1;
                kn[1 - seen] = kn[seen];
                kn[1 - seen].x += f[1 - seen].x - f[seen].x;
                kn[1 - seen].z += f[1 - seen].z - f[seen].z;
                kn[1 - seen].u += f[1 - seen].u - f[seen].u;
                kn[1 - seen].conf = KB_CONF_MIRRORED;
            }
        }
        if (leg_up) {
            /* slot 0 = standing leg, slot 1 = lifted, then ordered as a pair (knee and foot together) */
            kb_xpoint sf = feet ? f[0] : (kb_xpoint){ 0 };
            if (feet) sf.conf = 1;
            kn[1] = up_knee;
            f[0] = sf; f[1] = up_foot;
            feet = feet || up_foot.conf > 0;
            float dx = kn[1].x - kn[0].x, dz = kn[1].z - kn[0].z;
            int swap = kn[0].conf > 0 && (fabsf(dx) >= fabsf(dz) ? dx < 0 : dz < 0);
            if (swap) { kb_xpoint t = kn[0]; kn[0] = kn[1]; kn[1] = t; t = f[0]; f[0] = f[1]; f[1] = t; }
            p->xflags &= ~KB_X_ONE_FOOT;
        }
        p->pt[KB_PT_KNEE0] = kn[0]; p->pt[KB_PT_KNEE1] = kn[1];
    }
    if (feet) {
        p->pt[KB_PT_FOOT0] = f[0]; p->pt[KB_PT_FOOT1] = f[1];
        if (f[0].conf > 0) p->xflags |= KB_X_FOOT0;
        if (f[1].conf > 0) p->xflags |= KB_X_FOOT1;
    }

    /* hands: the cell "out" from the body farthest from the shoulder centre, then the farthest one at
     * least HAND_SEP_M away from it. Out = raised above the shoulders, beyond the torso sideways in any
     * horizontal direction, or pushed (horizontally away from the torso axis by > 0.30 m). A lifted
     * leg's cells (hip -> knee -> foot) are never a hand (p1 2026-10-19: a lifted leg said "hand fast"). */
    const kb_xpoint *hip = &p->pt[KB_PT_PELVIS];
    kb_xpoint hip_up = *hip;
    if (leg_up && hip->conf <= 0) { hip_up = up_knee; hip_up.y = floor_y + 0.52f * h; hip_up.x = (float)cx; hip_up.z = (float)cz; }
    if (leg_up) {   /* the leg's own hip joint: the pelvis moved sideways (along the shoulder line) under the knee */
        float tk = (up_knee.x - hip_up.x) * ax_x + (up_knee.z - hip_up.z) * ax_z;
        if (tk > 0.15f) tk = 0.15f; else if (tk < -0.15f) tk = -0.15f;
        hip_up.x += tk * ax_x; hip_up.z += tk * ax_z;
    }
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
            /* head and neck; a hand raised over the crown is a hand (shoulder_y = crown - 0.30) */
            if (hd < 0.18f && wy[i] > shoulder_y && wy[i] < shoulder_y + 0.36f) continue;
            if (p->xflags & KB_X_HEAD) {   /* the head, wherever it is (leaning, ducking) */
                const kb_xpoint *hp = &p->pt[KB_PT_HEAD];
                float gx = wx[i] - hp->x, gy = wy[i] - hp->y, gz = wz[i] - hp->z;
                if (gx * gx + gy * gy + gz * gz < HEAD_EXCL_M * HEAD_EXCL_M) continue;
            }
            if (!side && wy[i] <= shoulder_y + 0.15f) continue; /* torso, arms hanging down */
            if (leg_up) {
                /* the lifted leg's own cells (as found above), then a thigh-wide capsule hip -> knee -> foot */
                if (wy[i] <= lhi && (has_axis ? fabsf(-dx * ax_z + dz * ax_x) : hd - 0.05f) >= LEG_OUT_M - 0.05f) continue;
                if (seg_d2(wx[i], wy[i], wz[i], &hip_up, &up_knee) < LEG_R_M * LEG_R_M) continue;
                if (up_foot.conf > 0 && seg_d2(wx[i], wy[i], wz[i], &up_knee, &up_foot) < LEG_R_M * LEG_R_M) continue;
            }
            float ey = wy[i] - shoulder_y;
            float dist = sqrtf(hd * hd + ey * ey);
            if (pass == 0) { if (dist > best) { best = dist; e1 = i; } }
            else {
                float fx = wx[i] - wx[e1], fy = wy[i] - wy[e1], fz = wz[i] - wz[e1];
                if (fx * fx + fy * fy + fz * fz < HAND_SEP_M * HAND_SEP_M) continue;
                /* not on the first hand's own arm: the forearm/elbow lies close to the line from the
                 * shoulders to that fist (p1 2026-10-19: one punch gave two "hands" 25 cm apart) */
                float ax = wx[e1] - (float)cx, ay = wy[e1] - shoulder_y, az = wz[e1] - (float)cz;
                float px = wx[i] - (float)cx, py = wy[i] - shoulder_y, pz = wz[i] - (float)cz;
                float aa = ax * ax + ay * ay + az * az, tt = aa > 1e-6f ? (px * ax + py * ay + pz * az) / aa : 0;
                if (tt > 0 && tt < 1) {
                    float qx = px - tt * ax, qy = py - tt * ay, qz = pz - tt * az;
                    if (qx * qx + qy * qy + qz * qz < ARM_LINE_M * ARM_LINE_M) continue;
                }
                /* a bent arm's elbow is off that line: near the fist but clearly less far out. Works
                 * whichever way the player faces (wall, Kinect, or the other player); a second fist
                 * thrown beside the first reaches about as far and is kept. */
                if (fx * fx + fy * fy + fz * fz < ARM_NEAR_M * ARM_NEAR_M && dist < best - ARM_INWARD_M) continue;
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
}

/* ---- geodesic extremes (plan kinect-tracking-v3 T2.3) ---------------------------------------
 * Distances along the body's surface from the chest: Dijkstra over the blob's cells, 8 neighbours,
 * edge = 3-D distance, no edge across a depth step (an arm held in front of the body only joins it
 * at the shoulder). The farthest cell is an end (a hand, the head, a foot); it then becomes a source
 * too and the next farthest is the next end. Independent of the viewpoint: a raised hand is far from
 * the chest along the arm, the head is close (Plagemann 2010, Baak 2011). Cost ~0.3 ms per person. */
#define GEO_STEP_M 0.10f        /* neighbours further apart in depth are not connected */
#define GEO_MIN_M 0.25f         /* an end is at least this far from the chest and the ends found */
static float gdist[KB_N];
static int32_t gheap[KB_N], gpos[KB_N];
static int gheap_n;

static void gheap_up(int k) {
    int32_t i = gheap[k];
    while (k > 0) {
        int p = (k - 1) / 2;
        if (gdist[gheap[p]] <= gdist[i]) break;
        gheap[k] = gheap[p]; gpos[gheap[k]] = k; k = p;
    }
    gheap[k] = i; gpos[i] = k;
}

static void gheap_down(int k) {
    int32_t i = gheap[k];
    for (;;) {
        int c = 2 * k + 1;
        if (c >= gheap_n) break;
        if (c + 1 < gheap_n && gdist[gheap[c + 1]] < gdist[gheap[c]]) c++;
        if (gdist[gheap[c]] >= gdist[i]) break;
        gheap[k] = gheap[c]; gpos[gheap[k]] = k; k = c;
    }
    gheap[k] = i; gpos[i] = k;
}

static void gheap_set(int32_t i, float d) {
    if (gpos[i] < 0) { gdist[i] = d; gheap[gheap_n] = i; gpos[i] = gheap_n; gheap_up(gheap_n++); }
    else if (d < gdist[i]) { gdist[i] = d; gheap_up(gpos[i]); }
}

static void geo_relax(int32_t lab) {
    static const int du[8] = { -1, 1, 0, 0, -1, 1, -1, 1 }, dv[8] = { 0, 0, -1, 1, -1, -1, 1, 1 };
    while (gheap_n > 0) {
        int32_t i = gheap[0];
        gpos[i] = -2;   /* settled */
        gheap[0] = gheap[--gheap_n];
        if (gheap_n > 0) { gpos[gheap[0]] = 0; gheap_down(0); }
        int u = i % KB_W, v = i / KB_W;
        for (int k = 0; k < 8; k++) {
            int uu = u + du[k], vv = v + dv[k];
            if (uu < 0 || uu >= KB_W || vv < 0 || vv >= KB_H) continue;
            int32_t j = vv * KB_W + uu;
            if (label[j] != lab || (gpos[j] == -2 && gdist[j] <= gdist[i])) continue;
            if (fabsf(wd[j] - wd[i]) > GEO_STEP_M) continue;
            float dx = wx[j] - wx[i], dy = wy[j] - wy[i], dz = wz[j] - wz[i];
            float nd = gdist[i] + sqrtf(dx * dx + dy * dy + dz * dz);
            if (nd >= gdist[j]) continue;
            if (gpos[j] == -2) gpos[j] = -1;   /* reopened by a new source */
            gheap_set(j, nd);
        }
    }
}

/* Geodesic distance from the cell nearest (sx,sy,sz) to the cell nearest (tx,ty,tz), m; 1e9 when not
 * connected. One Dijkstra (~1/6 of geo_of), run only when a lifted leg is suspected. */
static float geo_to(const blob_t *b, float sx, float sy, float sz, float tx, float ty, float tz) {
    int32_t lab = label[queue[b->qs]], src = -1, dst = -1;
    float bs = 1e9f, bt = 1e9f;
    for (int k = b->qs; k < b->qe; k++) {
        int32_t i = queue[k];
        gdist[i] = 1e9f; gpos[i] = -1;
        if (label[i] != lab) continue;
        float dx = wx[i] - sx, dy = wy[i] - sy, dz = wz[i] - sz, d2 = dx * dx + dy * dy + dz * dz;
        if (d2 < bs) { bs = d2; src = i; }
        dx = wx[i] - tx; dy = wy[i] - ty; dz = wz[i] - tz; d2 = dx * dx + dy * dy + dz * dz;
        if (d2 < bt) { bt = d2; dst = i; }
    }
    if (src < 0 || dst < 0) return 1e9f;
    gheap_n = 0;
    gheap_set(src, 0);
    geo_relax(lab);
    return gdist[dst];
}

static void geo_of(const blob_t *b, kb_person *p) {
    p->geo_n = 0;
    int32_t lab = label[queue[b->qs]];
    /* the chest: between the pelvis and the head when both are seen, else the blob's middle */
    float sx, sy, sz;
    const kb_xpoint *pe = &p->pt[KB_PT_PELVIS], *hd = &p->pt[KB_PT_HEAD];
    if (pe->conf > 0 && hd->conf > 0) { sx = (pe->x + hd->x) / 2; sy = pe->y + 0.6f * (hd->y - pe->y); sz = (pe->z + hd->z) / 2; }
    else { int c = b->qe - b->qs; sx = b->sx / c; sy = (b->top + b->bottom) / 2; sz = b->sz / c; }
    int32_t src = -1;
    float best = 1e9f;
    for (int k = b->qs; k < b->qe; k++) {
        int32_t i = queue[k];
        gdist[i] = 1e9f; gpos[i] = -1;
        if (label[i] != lab) continue;
        float dx = wx[i] - sx, dy = wy[i] - sy, dz = wz[i] - sz, d2 = dx * dx + dy * dy + dz * dz;
        if (d2 < best) { best = d2; src = i; }
    }
    if (src < 0) return;
    gheap_n = 0;
    gheap_set(src, 0);
    geo_relax(lab);
    while (p->geo_n < KB_GEO_MAX) {
        int32_t e = -1;
        float far = GEO_MIN_M;
        for (int k = b->qs; k < b->qe; k++) {
            int32_t i = queue[k];
            if (gdist[i] < 1e8f && gdist[i] > far) { far = gdist[i]; e = i; }
        }
        if (e < 0) break;
        /* the end: the mean of the cells within 6 cm of it along the surface... approximated in 3-D */
        double ax = 0, ay = 0, az = 0;
        int c = 0;
        for (int k = b->qs; k < b->qe; k++) {
            int32_t i = queue[k];
            float dx = wx[i] - wx[e], dy = wy[i] - wy[e], dz = wz[i] - wz[e];
            if (gdist[i] < 1e8f && gdist[i] > far - 0.08f && dx * dx + dy * dy + dz * dz < 0.08f * 0.08f) {
                ax += wx[i]; ay += wy[i]; az += wz[i]; c++;
            }
        }
        float *g = p->geo[p->geo_n++];
        g[0] = (float)(ax / c); g[1] = (float)(ay / c); g[2] = (float)(az / c); g[3] = far;
        gheap_n = 0;
        gheap_set(e, 0);
        geo_relax(lab);
    }
}

/* ---- outline (silhouette on the wall) ----------------------------------------------------
 * Traced on the FULL-RESOLUTION 640x480 mask (cell label == [lab] and in front of the room), not on
 * the 160x120 grid: on the grid every contour point sat on a 2 cm cell centre and jumped cell to
 * cell as the person moved, which made the drawn outline vibrate (owner 2026-10-19). At full
 * resolution the same points sit on a 5 mm edge, so the outline is 4x steadier with no added delay.
 * Cost: ~8 mask tests per boundary pixel, ~0.3 ms per person. */

/* Is pixel (px,py) part of blob [lab]? Same foreground rule as refine_dir.
 * The cell label is decided from ONE sample pixel per 4x4 block, so testing the label of the pixel's
 * own cell made the contour follow block edges: flat runs and 4-pixel stair-steps (owner 2026-10-19:
 * "sharp lines"). A pixel is accepted when its own depth passes the foreground rule and any of the
 * 3x3 cells around it belongs to the blob, so the depth edge itself decides the contour. */
/* The person's depth span, set by outline_of from the blob's own cells. A pixel is on the person if
 * its depth lies in it: the chest sits deeper than the arms when they are held forward, so a tight
 * per-cell test punched a hole in the chest and the contour ran across it (p1 2026-10-19). */
static int ol_dmin, ol_dmax;

static int ol_fg(const uint8_t *packed, const int32_t *label, int lab, int px, int py) {
    if (px < 0 || py < 0 || px >= KB_DEPTH_W || py >= KB_DEPTH_H) return 0;
    int cu = px / KB_STEP, cv = py / KB_STEP;
    int mine = 0;
    for (int dv = -1; dv <= 1 && !mine; dv++) {
        int v = cv + dv;
        if (v < 0 || v >= KB_H) continue;
        for (int du = -1; du <= 1; du++) {
            int u = cu + du;
            if (u < 0 || u >= KB_W) continue;
            if (label[v * KB_W + u] == lab) { mine = 1; break; }
        }
    }
    if (!mine) return 0;
    int mm = lut[packed_at(packed, (uint32_t)py * KB_DEPTH_W + (uint32_t)px, 11)];
    if (mm < 400) return 0;
    /* Per-pixel edge. The cell label alone is a 4x4-pixel staircase: when one cell flips in or out
     * the edge jumps a whole cell and the outline vibrates (owner 2026-10-19). */
    if (mm < ol_dmin || mm > ol_dmax) return 0;
    int bgv = bg[cv * KB_W + cu];
    if (bgv && mm >= bgv - fg_margin(mm, cfg_fg_mode)) return 0;
    return 1;
}

/* Depth of a contour pixel: median of the 3x3 around it, keeping only samples within 0.3 m of the
 * centre (the far side of the silhouette edge is the wall behind). */
static uint16_t pixel_depth(const uint8_t *packed, int px, int py) {
    int c = lut[packed_at(packed, (uint32_t)py * KB_DEPTH_W + (uint32_t)px, 11)];
    if (c < 400) return (uint16_t)c;
    uint16_t s[9];
    int n = 0;
    for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
        int x = px + dx, y = py + dy;
        if (x < 0 || y < 0 || x >= KB_DEPTH_W || y >= KB_DEPTH_H) continue;
        int mm = lut[packed_at(packed, (uint32_t)y * KB_DEPTH_W + (uint32_t)x, 11)];
        if (mm < 400 || abs(mm - c) > 300) continue;
        s[n++] = (uint16_t)mm;
    }
    if (n < 3) return (uint16_t)c;
    for (int i = 1; i < n; i++) { uint16_t t = s[i]; int j = i - 1; while (j >= 0 && s[j] > t) { s[j + 1] = s[j]; j--; } s[j + 1] = t; }
    return s[n / 2];
}

#define OL_TRIES 24            /* outline starts tried (stray pixels skipped)... */
#define OL_MIN_PATH 64          /* ...until a trace this long (a person's contour is ~1000+ pixels) */
static int ol_trace_from(const uint8_t *packed, const int32_t *label, int lab, int *path, int max, int sx, int sy);

/* Moore-neighbour tracing (Gonzalez & Woods) on the full-resolution mask, starting at the topmost
 * leftmost pixel of the blob. Returns the number of boundary pixels in [path] (pixel indices). */
static int ol_trace(const uint8_t *packed, const int32_t *label, int lab, int *path, int max,
                    int u0, int v0, int u1, int v1) {
    /* Scan only the blob's own box (a cell each way): scanning all 640x480 pixels made the step
     * 12.6 ms instead of 1.6 (p1 2026-10-19). */
    int px0 = (u0 - 1) * KB_STEP, py0 = (v0 - 1) * KB_STEP;
    int px1 = (u1 + 2) * KB_STEP, py1 = (v1 + 2) * KB_STEP;
    if (px0 < 0) px0 = 0;
    if (py0 < 0) py0 = 0;
    if (px1 > KB_DEPTH_W) px1 = KB_DEPTH_W;
    if (py1 > KB_DEPTH_H) py1 = KB_DEPTH_H;
    /* A stray pixel (or a tiny speck) above the head was the start in ~1 frame in 20: the trace closed
     * at once and the whole outline blinked out (owner 2026-11-04). Such a start is skipped and the scan
     * goes on to the next one. */
    int best_n = 0;
    for (int py = py0, tries = 0; py < py1 && tries < OL_TRIES; py++)
        for (int px = px0; px < px1 && tries < OL_TRIES; px++) {
            if (!ol_fg(packed, label, lab, px, py)) continue;
            tries++;
            int n = ol_trace_from(packed, label, lab, path, max, px, py);
            if (n >= OL_MIN_PATH) return n;
            if (n > best_n) best_n = n;
            /* step past this speck's row segment */
            while (px + 1 < px1 && ol_fg(packed, label, lab, px + 1, py)) px++;
        }
    return best_n >= OL_MIN_PATH ? best_n : 0;
}

static int ol_trace_from(const uint8_t *packed, const int32_t *label, int lab, int *path, int max, int sx, int sy) {
    static const int DX[8] = { 1, 1, 0, -1, -1, -1, 0, 1 };  /* E SE S SW W NW N NE (clockwise, y down) */
    static const int DY[8] = { 0, 1, 1, 1, 0, -1, -1, -1 };
    int n = 0, cx = sx, cy = sy, b = 4, firstDir = -1;   /* b = the neighbour we came from (west) */
    do {
        path[n++] = cy * KB_DEPTH_W + cx;
        if (n >= max) break;
        int found = -1;
        for (int k = 1; k <= 8; k++) {
            int d = (b + k) & 7;
            if (ol_fg(packed, label, lab, cx + DX[d], cy + DY[d])) { found = d; break; }
        }
        if (found < 0) break;                        /* isolated pixel */
        if (firstDir < 0) firstDir = found;
        else if (cx == sx && cy == sy && found == firstDir) break;   /* closed */
        b = (found + 4) & 7;                         /* the pixel we came from (backtrack) */
        cx += DX[found]; cy += DY[found];
    } while (n < max);
    return n;
}

/* Contour of blob [lab] as KB_OL_MAX points evenly spaced along its boundary, in pixels. */
static void outline_of(int lab, const uint8_t *packed, kb_person *p) {
    static int path[8192];
    int n = 0;
    if (packed) {
        /* The blob's own depth span, with room for a held-forward arm and the chest behind it. */
        int dmin = 1 << 30, dmax = 0;
        for (int v = p->v0; v <= p->v1 && v < KB_H; v++)
            for (int u = p->u0; u <= p->u1 && u < KB_W; u++) {
                if (label[v * KB_W + u] != lab) continue;
                int mm = lut[packed_at(packed, (uint32_t)(v * KB_STEP + 2) * KB_DEPTH_W +
                                       (uint32_t)(u * KB_STEP + 2), 11)];
                if (mm < 400) continue;
                if (mm < dmin) dmin = mm;
                if (mm > dmax) dmax = mm;
            }
        if (dmax > 0) { ol_dmin = dmin - 150; ol_dmax = dmax + 150; }
        else { ol_dmin = 0; ol_dmax = 1 << 30; }
        n = ol_trace(packed, label, lab, path, 8192, p->u0, p->v0, p->u1, p->v1);
    }
    if (n < 8) { p->ol_n = 0; return; }               /* no full-resolution frame (kb_step): no outline */
    int m = n > KB_OL_MAX ? KB_OL_MAX : n;
    for (int k = 0; k < m; k++) {
        int i = path[(int)((long)k * n / m)];
        int px = i % KB_DEPTH_W, py = i / KB_DEPTH_W;
        p->ol_u[k] = (uint16_t)px;
        p->ol_v[k] = (uint16_t)py;
        p->ol_d[k] = pixel_depth(packed, px, py);
    }
    p->ol_n = (uint16_t)m;
}

/* Full-resolution window: the point becomes the centroid of the 640x480 pixels of the person within
 * [r] m of it (up to 16x the cells of the grid, so much less jitter). 1 when refined. */
/* Full-resolution centroid of the cells within [r] of [pt]. With a direction (ux, uy, uz, unit, or 0),
 * cells more than [back] m behind the point along it are left out: a fist's window would otherwise
 * take in the forearm and a head's the neck, pulling the marker back / down (p1 2026-10-19: hand
 * marker a few cm below the hand, head marker on the neck). */
static int refine_dir(const uint8_t *packed, kb_xpoint *pt, float r, float ux, float uy, float uz, float back) {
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
            if (ex * ux + ey * uy + ez * uz < -back) continue;
            sx += x; sy += y; sz += z; su += uf; sv += vf; n++;
        }
    }
    if (n < 6) return 0;
    xpoint_set(pt, sx / n, sy / n, sz / n, su / n, sv / n, pt->conf);
    return 1;
}

static int refine_point(const uint8_t *packed, kb_xpoint *pt, float r) {
    return refine_dir(packed, pt, r, 0, 0, 0, 0);
}

/* A hand: refined on the fist, the cells no more than 3 cm back along shoulder -> hand. */
static int refine_hand(const uint8_t *packed, kb_person *p, int k) {
    kb_xpoint *h = &p->pt[k], *pel = &p->pt[KB_PT_PELVIS], *hd = &p->pt[KB_PT_HEAD];
    if (h->conf <= 0) return 0;
    float ux = 0, uy = 0, uz = 0;
    if (pel->conf > 0) {
        float sy = hd->conf > 0 ? hd->y - 0.25f : pel->y + 0.45f; /* shoulder height */
        ux = h->x - pel->x; uy = h->y - sy; uz = h->z - pel->z;
        float n = sqrtf(ux * ux + uy * uy + uz * uz);
        if (n > 0.15f) { ux /= n; uy /= n; uz /= n; } else ux = uy = uz = 0;
    }
    return refine_dir(packed, h, 0.10f, ux, uy, uz, 0.03f);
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
        int a = refine_hand(packed, &found[k], KB_PT_HAND0);
        int b = refine_hand(packed, &found[k], KB_PT_HAND1);
        if (a || b) found[k].xflags |= KB_X_FINE_HANDS;
    }
    if (mono_ms() - t0 > budget * 0.5) res->dropped = 2;
    else for (int k = 0; k < nb; k++)
        if (refine_dir(packed, &found[k].pt[KB_PT_HEAD], 0.12f, 0, 1, 0, 0.05f)) found[k].xflags |= KB_X_FINE_HEAD;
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
    /* refitted every few seconds against the live accelerometer pitch: right after a start that pitch is
     * still settling, and a correction fixed then was off by 0.5 deg (p4 2026-11-04) */
    if (pitch_deg != 0 && (floor_state == 0 || t_ms - floor_at_ms > FLOOR_REFIT_MS || t_ms < floor_at_ms)) {
        floor_at_ms = t_ms;
        /* the empty room's floor corrects the accelerometer's pitch and the mount height: kept only when
         * it is plausible (a big table or a sofa can look like a floor) */
        floor_cells = kb_floor_plane(bg, pitch_deg, roll, floor_fit);
        floor_dp = floor_fit[0] - pitch_deg;
        floor_h = floor_fit[2];
        int ok = floor_cells > 0 && fabsf(floor_dp) <= FLOOR_MAX_DP && floor_h > 0.5f &&
                 (mount <= 0.5f || fabsf(floor_h - mount) <= FLOOR_MAX_DH);
        floor_state = ok ? 1 : -1;
    }
    if (floor_state == 1) { pitch_deg += floor_dp; mount = floor_h; }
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
    /* fragments: an arm or a hand split off by depth, next to a bigger blob, never a new person */
    {
        int out = 0;
        for (int k = 0; k < nb; k++) {
            blob_t *b = &blobs[k];
            int n = b->qe - b->qs, frag = 0;
            float bx = b->sx / n, bz = b->sz / n;
            int on_floor = mount > 0.5f && mount + b->bottom < FRAG_FLOOR;
            for (int j = 0; j < out && !frag && !on_floor; j++) {
                blob_t *a = &blobs[j];
                int na = a->qe - a->qs;
                float dx = a->sx / na - bx, dz = a->sz / na - bz;
                if (b->area < FRAG_AREA * a->area && dx * dx + dz * dz <= FRAG_M * FRAG_M) frag = 1;
            }
            if (frag) { for (int q = b->qs; q < b->qe; q++) keep[queue[q]] = 1; continue; }
            blobs[out++] = *b;
        }
        nb = out;
    }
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
        parts2_of(b, p, mount);
        if (p->xflags & KB_X_HEAD_SURE) {
            /* the old head search takes a raised hand over the head: the checked head wins */
            const kb_xpoint *hp = &p->pt[KB_PT_HEAD];
            p->head.u = hp->u; p->head.v = hp->v; p->head.y = hp->y;
            p->flags |= KB_P_HEAD;
        }
        p->posture = posture_of(b, p->head.y, p->flags & KB_P_HEAD, mount, &p->flags);
        p->height = -1;
        if (mount > 0.5f) {
            /* a height only from a checked head: never a raised hand, never the blob's top */
            if (p->xflags & KB_X_HEAD_SURE) p->height = mount + p->pt[KB_PT_HEAD].y;
            p->flags |= KB_P_CHILD_KNOWN;
            if (p->posture == KB_POSTURE_STANDING && p->height > 0 && p->height < CHILD_H) p->flags |= KB_P_CHILD;
        }
        if (cfg_geo) geo_of(b, p); else p->geo_n = 0;
        outline_of(label[queue[b->qs]], packed, p);
    }
    memcpy(prev_fg, fg, sizeof fg);
    refine_all(packed, found, nb, res);

    /* tracking: greedy cheapest pairs. Cost = distance to the predicted floor position + 0.15 m per
     * second hidden + a height mismatch penalty; a hidden person is remembered for LOST_MS with a
     * search radius growing LOST_GROW m/s (the same id comes back after a dropout or a walk out of view) */
    int match[KB_MAX];
    int taken[MAX_TRACKS] = { 0 };
    for (int k = 0; k < nb; k++) match[k] = -1;
    for (int t = 0; t < MAX_TRACKS; t++) {
        if (!tracks[t].used) continue;
        int64_t mem = tracks[t].seen - tracks[t].born < FLICKER_MS ? 1000 : LOST_MS;
        if (t_ms - tracks[t].seen > mem) tracks[t].used = 0;
    }
    for (;;) {
        float bd = 1e9f;
        int bk = -1, bt = -1;
        for (int k = 0; k < nb; k++) {
            if (match[k] >= 0) continue;
            for (int t = 0; t < MAX_TRACKS; t++) {
                if (!tracks[t].used || taken[t]) continue;
                float age = (float)(t_ms - tracks[t].seen) / 1000.0f;
                /* a hidden person comes back upright: a low "lying" blob (legs close to the Kinect,
                 * a bag, a pet) may continue a track but never revive one (p1 2026-10-19) */
                if (age > 0.25f && found[k].posture == KB_POSTURE_LYING) continue;
                float lead = age < 0.5f ? age : 0.5f;
                float lim = age <= 0.25f ? TRACK_M : LOST_M + LOST_GROW * age;
                if (lim > LOST_CAP) lim = LOST_CAP;
                float dx = tracks[t].p.x + tracks[t].vx * lead - found[k].x;
                float dz = tracks[t].p.z + tracks[t].vz * lead - found[k].z;
                float dd = sqrtf(dx * dx + dz * dz);
                if (dd > lim) continue;
                float cost = dd + 0.15f * age;
                if (tracks[t].stature > 0 && found[k].posture == KB_POSTURE_STANDING && found[k].height > 0) {
                    float dh = fabsf(found[k].height - tracks[t].stature);
                    if (dh > SIG_TOL) cost += (dh - SIG_TOL) * 4.0f;
                }
                if (cost < bd) { bd = cost; bk = k; bt = t; }
            }
        }
        if (bk < 0) break;
        match[bk] = bt;
        taken[bt] = 1;
    }
    /* one new blob and exactly one hidden person: it is them, wherever they came back */
    {
        int nk = -1, cnt_k = 0, nt = -1, cnt_t = 0;
        for (int k = 0; k < nb; k++) if (match[k] < 0 && found[k].posture != KB_POSTURE_LYING) { nk = k; cnt_k++; }
        for (int t = 0; t < MAX_TRACKS; t++)
            if (tracks[t].used && !taken[t] && t_ms - tracks[t].seen > 250 &&
                tracks[t].seen - tracks[t].born >= FLICKER_MS) { nt = t; cnt_t++; }
        if (cnt_k == 1 && cnt_t == 1) {
            int ok = 1;
            if (tracks[nt].stature > 0 && found[nk].posture == KB_POSTURE_STANDING && found[nk].height > 0 &&
                !(found[nk].xflags & KB_X_CUT_TOP))
                ok = fabsf(found[nk].height - tracks[nt].stature) <= 2 * SIG_TOL;
            if (ok) { match[nk] = nt; taken[nt] = 1; }
        }
    }

    res->count = 0;
    for (int k = 0; k < nb; k++) {
        kb_person *n = &found[k];
        int t = match[k];
        if (t < 0) {
            for (t = 0; t < MAX_TRACKS && tracks[t].used; t++) {}
            if (t == MAX_TRACKS) continue;
            tracks[t].used = 1;
            tracks[t].born = t_ms;
            tracks[t].p = *n;
            tracks[t].vx = tracks[t].vz = 0;
            tracks[t].stature = 0;
            tracks[t].p.id = next_id++;
            if (next_id == 0) next_id = 1;
        } else {
            kb_person *o = &tracks[t].p;
            uint16_t id = o->id;
            kb_person old = *o;
            float gap = (float)(t_ms - tracks[t].seen) / 1000.0f;
            *o = *n;
            o->id = id;
            if (gap > 0.25f) {
                /* back after a dropout: take the new position as is, forget the old speed */
                tracks[t].vx = tracks[t].vz = 0;
            } else {
                /* light smoothing: position, head and hands follow over ~3 frames */
                o->x = lerp(old.x, n->x, 0.6f);
                o->z = lerp(old.z, n->z, 0.6f);
                if (gap > 0.001f) {
                    float ivx = (o->x - old.x) / gap, ivz = (o->z - old.z) / gap;
                    tracks[t].vx = lerp(tracks[t].vx, ivx, 0.3f);
                    tracks[t].vz = lerp(tracks[t].vz, ivz, 0.3f);
                    float sp = sqrtf(tracks[t].vx * tracks[t].vx + tracks[t].vz * tracks[t].vz);
                    if (sp > 3.0f) { tracks[t].vx *= 3.0f / sp; tracks[t].vz *= 3.0f / sp; }
                }
            }
            o->energy = lerp(old.energy, n->energy, 0.3f);
            if (gap > 0.25f) old.flags = 0; /* nothing to smooth against after a dropout */
            if ((n->flags & KB_P_HEAD) && (old.flags & KB_P_HEAD)) { o->head = old.head; smooth_point(&o->head, &n->head, 0.5f); }
            for (int s = 0; s < 2; s++) {
                int bit = s ? KB_P_HAND_R : KB_P_HAND_L;
                if ((n->flags & bit) && (old.flags & bit)) { o->hand[s] = old.hand[s]; smooth_point(&o->hand[s], &n->hand[s], 0.5f); }
            }
        }
        if (n->posture == KB_POSTURE_STANDING && n->height > 0.5f) {
            /* symmetric and slow: one odd frame (a jump, a stretch) barely moves it */
            float s = tracks[t].stature;
            if (s <= 0) tracks[t].stature = n->height;
            else if (fabsf(n->height - s) < 0.25f) tracks[t].stature = lerp(s, n->height, 0.05f);
            else tracks[t].stature = lerp(s, n->height, 0.01f);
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

/* Floor plane (plan kinect-tracking-v3 T2.2): the floor's cells fitted as a plane give the camera's
 * real pitch and roll and its height, so the accelerometer's bias or a moved mount no longer tilts
 * every height (1 deg = 5 cm at 3 m). Starts from [pitch_deg]/[roll_deg] (the accelerometer), takes
 * the cells near the floor found by kb_measure_floor2, fits y = a x + b z + c, turns the camera by the
 * slopes and repeats with a tighter band. out: pitch, roll (deg), height (m), rms (m). Returns the
 * cells used, 0 when the floor isn't seen well enough. Use an empty-room grid (the background). */
int kb_floor_plane(const uint16_t *grid, float pitch_deg, float roll_deg, float out[4]) {
    float below = kb_measure_floor2(grid, pitch_deg, roll_deg);
    if (below <= 0) return 0;
    float p = pitch_deg, r = roll_deg, h = below, rms = 0;
    int used = 0;
    static const float tol[4] = { 0.15f, 0.08f, 0.05f, 0.04f };
    for (int it = 0; it < 4; it++) {
        float pr = p * (float)M_PI / 180.0f, rr = r * (float)M_PI / 180.0f;
        float cp = cosf(pr), sp = sinf(pr), cr = cosf(rr), sr = sinf(rr);
        double sxx = 0, sxz = 0, szz = 0, sx = 0, sz = 0, sxy = 0, szy = 0, sy = 0, syy = 0;
        int n = 0;
        for (int v = 0; v < KB_H; v++) for (int u = 0; u < KB_W; u++) {
            float d = grid[v * KB_W + u] / 1000.0f;
            if (d == 0) continue;
            float xc = (u - CXg) * d / FOC, yc = -(v - CYg) * d / FOC;
            float xr = xc * cr - yc * sr, yr = xc * sr + yc * cr;
            float x = xr, y = yr * cp + d * sp, z = -yr * sp + d * cp;
            if (fabsf(y + h) > tol[it]) continue;
            sxx += x * x; sxz += x * z; szz += z * z; sx += x; sz += z; sxy += x * y; szy += z * y; sy += y; syy += y * y; n++;
        }
        if (n < KB_N * 0.03f) return 0;
        /* normal equations for [a b c] */
        double A[3][4] = { { sxx, sxz, sx, sxy }, { sxz, szz, sz, szy }, { sx, sz, n, sy } };
        for (int c = 0; c < 3; c++) {
            int pv = c;
            for (int rr2 = c + 1; rr2 < 3; rr2++) if (fabs(A[rr2][c]) > fabs(A[pv][c])) pv = rr2;
            if (fabs(A[pv][c]) < 1e-9) return 0;
            if (pv != c) for (int k = 0; k < 4; k++) { double t = A[c][k]; A[c][k] = A[pv][k]; A[pv][k] = t; }
            for (int rr2 = 0; rr2 < 3; rr2++) {
                if (rr2 == c) continue;
                double f = A[rr2][c] / A[c][c];
                for (int k = c; k < 4; k++) A[rr2][k] -= f * A[c][k];
            }
        }
        double a = A[0][3] / A[0][0], b = A[1][3] / A[1][1], c0 = A[2][3] / A[2][2];
        /* the floor rising away from the camera (b > 0): it looks down more steeply than assumed */
        p -= (float)(atan(b) * 180.0 / M_PI);
        r -= (float)(atan(a) * 180.0 / M_PI);
        /* height at the camera's foot, along the plane's normal */
        h = (float)(-c0 / sqrt(1 + a * a + b * b));
        double m = sy / n;
        rms = (float)sqrt(fmax(0, syy / n - m * m - 0)); /* spread in y before the turn: an upper bound */
        used = n;
    }
    out[0] = p; out[1] = r; out[2] = h; out[3] = rms;
    return used;
}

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
    for (int k = 0; k < r->count; k++) need += KB_EXT_PERSON + r->p[k].ol_n * 6;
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
        for (int j = 0; j < p->ol_n; j++) { o = put_u16(o, p->ol_u[j]); o = put_u16(o, p->ol_v[j]); o = put_u16(o, p->ol_d[j]); }
    }
    return (int)(o - out);
}

int kb_record2(const kb_result *r, int with_mask, uint8_t *out, int cap) {
    int n = kb_record(r, with_mask, out, cap);
    if (n < 0) return n;
    int m = kb_record_ext(r, out + n, cap - n);
    return m < 0 ? n : n + m;
}
