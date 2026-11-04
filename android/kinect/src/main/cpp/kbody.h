/*
 * Kinect body pipeline (plan 2026-10-14-polyorama-kinect-interactive-v1, D2/D3).
 *
 * Pure C, no JNI and no libfreenect: it reads the raw 11-bit packed depth frame the Kinect sends,
 * converts only the 160x120 cells it needs to millimetres (libfreenect's raw->mm table), and runs
 * background subtraction, connected components, tracking, head/hands, motion energy, posture and
 * a child flag on that grid. Builds on the host too (src/test/native) for repeatable tests.
 *
 * Single instance (one Kinect per unit). kb_step() runs on one worker thread; the setters are
 * plain stores read at the start of the next step.
 */
#ifndef KBODY_H
#define KBODY_H

#include <stdint.h>

#define KB_W 160
#define KB_H 120
#define KB_N (KB_W * KB_H)
#define KB_STEP 4            /* 640x480 -> 160x120 */
#define KB_MAX 8             /* people per frame */
#define KB_MASK_W 80
#define KB_MASK_H 60
#define KB_MASK_BYTES (KB_MASK_W * KB_MASK_H / 8)
#define KB_LEARN_FRAMES 25

#define KB_DEPTH_W 640
#define KB_DEPTH_H 480
#define KB_DEPTH_PACKED_BYTES (KB_DEPTH_W * KB_DEPTH_H * 11 / 8)
#define KB_IR_W 640
#define KB_IR_H 488
#define KB_IR_PACKED_BYTES (KB_IR_W * KB_IR_H * 10 / 8)
#define KB_PAD 4             /* bytes after packed buffers so 3-byte reads never run off the end */

enum { KB_POSTURE_UNKNOWN = 0, KB_POSTURE_STANDING = 1, KB_POSTURE_SITTING = 2, KB_POSTURE_LYING = 3 };
enum { KB_BY_SHAPE = 0, KB_BY_HEIGHT = 1 };

/* Person flags */
#define KB_P_HEAD 1
#define KB_P_HAND_L 2        /* hand on the image-left side of the torso */
#define KB_P_HAND_R 4
#define KB_P_CHILD_KNOWN 8   /* mount height known: the child flag means something */
#define KB_P_CHILD 16        /* head below 1.40 m above the floor */
#define KB_P_POSTURE_BY_HEIGHT 32

typedef struct {
    float u, v;              /* image position, 0..1, as the Kinect sends it (already a mirror image) */
    float d;                 /* distance from the camera, m */
    float y;                 /* height relative to the camera, gravity-aligned, m (up = +) */
    float conf;              /* hands: 0..1; head: 1 */
} kb_point;

/* ---- body tracking v2 (plan 2026-10-18-polyorama-kinect-body-tracking-v2): the staples ----
 * Raw (never smoothed) points in the gravity-aligned camera frame (pitch + roll), hands split in the
 * person's own frame (shoulder axis), pelvis, feet, a shoulder-axis yaw and an outline. Sent in the
 * "KBX2" extension after the KBF1 record (old readers ignore it). */
#define KB_X_HEAD 0x0001
#define KB_X_HAND0 0x0002       /* hand on the -axis side (image-left when facing the camera) */
#define KB_X_HAND1 0x0004
#define KB_X_PELVIS 0x0008
#define KB_X_FOOT0 0x0010
#define KB_X_FOOT1 0x0020
#define KB_X_CUT_TOP 0x0040     /* blob touches the top edge: the head may be out of view */
#define KB_X_CUT_BOTTOM 0x0080  /* touches the bottom edge: the feet are out of view */
#define KB_X_CUT_SIDE 0x0100
#define KB_X_FINE_HANDS 0x0200  /* refined in the full-resolution windows */
#define KB_X_FINE_HEAD 0x0400
#define KB_X_FINE_FEET 0x0800
#define KB_X_ONE_FOOT 0x1000    /* legs together: both feet are the same cluster */
#define KB_X_LEG_UP 0x2000      /* one leg lifted (knee forward/back of the body); its cells are never a hand */
#define KB_X_HEAD_SURE 0x4000   /* the head's top has a shoulder line under it (a raised hand never has): the
                                 * person's height is a stature sample (plan kinect-tracking-v3 T1) */

/* Points. Shoulders and knees (2026-10-28) are appended so older readers, which read the first 6
 * and skip to the record's per-person size, keep working. A point is seen when conf > 0. Shoulders
 * and knees are measured from cells only; a hidden one is mirrored from the other side at conf
 * KB_CONF_MIRRORED ("inferred"), never guessed from nothing. No elbows yet (owner: only reliable
 * points; an elbow merges with the torso unless the arm is bent out). */
enum { KB_PT_HEAD = 0, KB_PT_HAND0, KB_PT_HAND1, KB_PT_PELVIS, KB_PT_FOOT0, KB_PT_FOOT1,
       KB_PT_SHOULDER0, KB_PT_SHOULDER1, KB_PT_KNEE0, KB_PT_KNEE1, KB_PTS };
#define KB_CONF_MIRRORED 0.25f
#define KB_OL_MAX 384           /* outline points per person (owner 2026-10-19: 96 made the head pointy
                                 * and the neck thick; 192 still drew the edge as straight segments,
                                 * because a body's contour is ~1500 px, so 192 was one point every 8 px) */

typedef struct {
    float x, y, z;           /* gravity-aligned camera frame, m (x along growing u, y up, z forward) */
    float u, v;              /* image 0..1 */
    float conf;              /* 0 = not seen */
} kb_xpoint;

#define KB_GEO_MAX 6

typedef struct {
    uint16_t id;
    uint8_t posture, flags;
    float x, z;              /* floor position, m (camera at 0,0; x right, z forward) */
    float dist;              /* mean distance, m */
    float top, bottom;       /* highest / lowest cell, m relative to the camera */
    float width, area;       /* m, m^2 */
    float height;            /* head above the floor, m; -1 without a mount height */
    float energy;            /* motion energy 0..1 (share of the silhouette that changed, smoothed) */
    kb_point head, hand[2];  /* hand[0] image-left, hand[1] image-right */
    uint8_t u0, v0, u1, v1;  /* bounding box on the 160x120 grid */
    /* v2 staples (raw) */
    uint16_t xflags;
    float axis_deg;          /* shoulder line yaw in the horizontal plane, deg from +x towards +z, -90..90 */
    float axis_q;            /* 0..1: how clearly the torso is elongated (0 = round, no axis) */
    kb_xpoint pt[KB_PTS];
    uint16_t ol_n;           /* outline: up to KB_OL_MAX boundary points of the 640x480 mask, in order */
    uint16_t ol_u[KB_OL_MAX], ol_v[KB_OL_MAX];   /* pixels (not cells: the contour is traced at full
                                                  * resolution, and cell indices made it vibrate) */
    uint16_t ol_d[KB_OL_MAX]; /* mm */
    /* geodesic extremes (plan kinect-tracking-v3 T2.3): the body's ends along its surface from the
     * chest, farthest first (x, y, z in the camera frame like pt[], g = geodesic distance, m) */
    uint8_t geo_n;
    float geo[KB_GEO_MAX][4];
} kb_person;

typedef struct {
    uint32_t seq;            /* processed frames */
    int64_t t_ms;            /* CLOCK_BOOTTIME ms when the depth frame arrived */
    float pitch_deg, mount_h, step_ms;
    float roll_deg;
    float wait_ms;           /* depth frame arrival -> step start */
    float this_step_ms;      /* this step, without the record */
    float fine_ms;           /* full-resolution windows in this step */
    uint8_t dropped;         /* budget: 1 = feet windows skipped, 2 = head window skipped too */
    int count;
    int learning, has_bg;
    kb_person p[KB_MAX];
    uint8_t mask[KB_MASK_BYTES]; /* 80x60, 1 bit per cell, row-major, MSB first: people only */
} kb_result;

/* ---- conversion ---- */
/* raw (0..2047) -> mm; 2047 and anything past the table = 0 (no data). */
void kb_set_lut(const uint16_t *raw_to_mm, int n);
int kb_has_lut(void);
/** The raw->mm table (2048 entries, 0 = no data). */
const uint16_t *kb_lut(void);
/* Samples the packed 11-bit frame at [step] (1, 2 or 4; centre of each block) into mm. */
void kb_sample_depth(const uint8_t *packed, int step, uint16_t *out_mm);
/* Colourized depth / IR / Bayer colour as ARGB for viewers. Returns pixels written. */
int kb_depth_argb(const uint8_t *packed, int step, uint32_t *out);
int kb_ir_argb(const uint8_t *packed10, int step, uint32_t *out);           /* 640x488 source */
int kb_bayer_argb(const uint8_t *bayer, int step, uint32_t *out);           /* step >= 2 */
/* Same frames as NV12 for the hardware H.264 encoder: Y plane then interleaved U,V.
 * Writes ow*oh*3/2 bytes; returns ow*oh (pixels), 0 = nothing. */
int kb_bayer_nv12(const uint8_t *bayer, int step, uint8_t *out);
int kb_ir_nv12(const uint8_t *packed10, int step, uint8_t *out);            /* 640x488 source */
int kb_depth_nv12(const uint8_t *packed, int step, uint8_t *out);

/* ---- pipeline ---- */
void kb_reset(void);                                  /* forget tracks (not the background) */
void kb_set_mount(float pitch_deg, float mount_h);
/* Camera roll from the accelerometer, deg (0 = level; 180 = upside down). 0 keeps the old maths bit-exact. */
void kb_set_roll(float roll_deg);
/* Time budget for the full-resolution windows per step, ms (<= 0: off). Default 2 ms. */
void kb_set_fine_budget(float ms);
/* Foreground threshold: 0 = fixed 120 mm (default), 1 = depth dependent (never above 120 mm). */
void kb_set_fg_mode(int mode);
/* Gravity-aligned metres of grid cell (u, v) at [d] m with the current pitch/roll. */
void kb_cell_metres(float u, float v, float d, float *x, float *y, float *z);
void kb_learn_start(void);
int kb_learning(void);
void kb_forget(void);
int kb_get_background(uint16_t *out);                 /* 1 if one is learned */
void kb_set_background(const uint16_t *bg);           /* NULL clears */
/* One step on a 160x120 mm grid. Returns 1 when [res] was filled (0 while learning). */
int kb_step(const uint16_t *grid, int64_t t_ms, kb_result *res);
/* The same, with the packed 640x480 frame of that grid for the full-resolution windows (NULL = none). */
int kb_step_full(const uint16_t *grid, const uint8_t *packed, int64_t t_ms, kb_result *res);

/* ---- helpers on the grid ---- */
/* Valid share and <1,1-2,2-3,3-4,>=4 m bins in percent. */
void kb_coverage(const uint16_t *grid, int *valid_pct, int bins_pct[5]);
/* Mount height above the floor from the dominant plane below the camera, m; < 0 if none. */
float kb_measure_floor(const uint16_t *grid, float pitch_deg);
float kb_measure_floor2(const uint16_t *grid, float pitch_deg, float roll_deg);
/* Floor plane fit: real pitch, roll (deg), height, rms -> out[4]; returns the cells used (0 = no floor). */
int kb_floor_plane(const uint16_t *grid, float pitch_deg, float roll_deg, float out[4]);
/* The background's floor fit as applied to the steps: out = pitch, roll, height, rms, pitch correction, cells;
 * returns 1 applied, -1 implausible (not applied), 0 not fitted yet. */
int kb_floor_state(float out[6]);
/* Geodesic ends per person (kb_person.geo): off by default (replay/diagnostics). */
void kb_set_geo(int on);

/* ---- body feed record (D3), little endian, see core/kinect/BodyFrame.kt ---- */
#define KB_REC_MAGIC 0x3146424bu /* "KBF1" */
#define KB_REC_HEAD 32
#define KB_REC_PERSON 100
#define KB_REC_MAX (KB_REC_HEAD + KB_MAX * KB_REC_PERSON + KB_MASK_BYTES)
int kb_record(const kb_result *r, int with_mask, uint8_t *out, int cap);

/* "KBX2" extension, written right after a kb_record() (see core/kinect/BodyFrame.kt):
 * header 28 B: magic, version u16, person fixed size u16, roll, wait ms, step ms, fine ms (f32),
 * count u8, dropped u8, 2 B pad; per person: id u16, xflags u16, axis deg, axis q (f32),
 * KB_PTS x (x, y, z, u, v, conf) f32, outline n u16, n x (u16 u, u16 v, u16 mm) pixels.
 * Readers take the point count from the person size ((size - 14) / 24), so points can be appended. */
#define KB_EXT_MAGIC 0x3258424bu /* "KBX2" */
#define KB_EXT_HEAD 28
#define KB_EXT_PERSON (2 + 2 + 8 + KB_PTS * 24 + 2)
#define KB_EXT_MAX (KB_EXT_HEAD + KB_MAX * (KB_EXT_PERSON + KB_OL_MAX * 6))
int kb_record_ext(const kb_result *r, uint8_t *out, int cap);
#define KB_REC2_MAX (KB_REC_MAX + KB_EXT_MAX)
/* kb_record() + kb_record_ext() in one buffer. */
int kb_record2(const kb_result *r, int with_mask, uint8_t *out, int cap);

#endif
