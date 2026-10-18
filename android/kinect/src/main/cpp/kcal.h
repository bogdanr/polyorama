/*
 * Automatic Kinect -> projector calibration capture (structured light, plan kinect-interactive "projector
 * calibration with projected patterns"). Pure C, no JNI, host-tested (src/test/native/kcal_test.c).
 *
 * The projector shows Gray-code stripes and their inverses; the colour camera sees them. For every
 * pattern pair a colour cell (2x2 Bayer block, 320x240) gets one code bit (pattern brighter than its
 * inverse) and a contrast (|difference|, so room light cancels out). Depth is averaged over the whole
 * capture. kc_cells() maps every depth pixel through the factory depth->colour registration to its
 * colour cell, decodes the projector cell it saw and averages, per projector cell, the depth pixels
 * that saw it: one (projector cell centre <-> depth image point + depth) correspondence per cell.
 */
#ifndef KCAL_H
#define KCAL_H
#include <stdint.h>

#define KC_W 320          /* colour cells (2x2 Bayer blocks) */
#define KC_H 240
#define KC_DW 640         /* depth / Bayer frame */
#define KC_DH 480
#define KC_MAXBITS 8
/** Floats per kc_cells() record: px, py (picture 0..1), u, v (depth image 0..1), d (m), n (pixels). */
#define KC_CELL_FIELDS 6

/** Allocates (once) and clears everything; capture off. Returns 0, -1 without memory. */
int kc_reset(void);
/** Frees the buffers. */
void kc_free(void);

/** Starts accumulating depth frames (until kc_reset / kc_free). */
void kc_depth_on(int on);
/** Depth frame (11-bit packed, 640x480) with the raw->mm table [lut] (2048). */
void kc_depth(const uint8_t *packed, const uint16_t *lut);
/** Number of depth frames accumulated. */
int kc_depth_frames(void);

/** Clears pattern slot [slot] (0 = pattern, 1 = inverse) and adds the next [frames] colour frames to
 *  it after skipping [skip] (exposure that may have started before the pattern was on the wall). */
void kc_arm(int slot, int frames, int skip);
/** Colour frames added to [slot] so far. */
int kc_got(int slot);
/** Colour frame (Bayer GRBG, 640x480). */
void kc_video(const uint8_t *bayer);

/**
 * Turns the two slots into bit [bit] (0 = least significant) of [axis] (0 = x, 1 = y) and lowers each
 * cell's contrast to this pair's. [axis] -1: contrast only (a white / black reference pair). Returns the 90th percentile of this pair's contrast (luminance
 * levels 0..255 per frame): how clearly the camera sees the picture where it is brightest.
 */
float kc_bit(int axis, int bit);

/** Factory depth->colour registration (libfreenect freenect_registration fields). */
typedef struct {
    const int32_t (*table)[2];   /* 640*480: x * 256, y */
    const int32_t *shift;        /* by depth mm: x shift * 256 */
    int shift_n;                 /* entries in shift */
    int start_lines;             /* reg_pad_info.start_lines */
} kc_reg;

/**
 * Correspondences, one per projector cell of an [nx] x [ny] Gray-code grid seen by at least [min_px]
 * depth pixels whose colour cell had contrast >= [min_con] in every pair, whose depth stayed within
 * [max_move_mm] over the capture and spans at most [max_span_mm] inside the cell (no depth edge).
 * Writes KC_CELL_FIELDS floats per cell into [out] (room for [max] cells); returns the count.
 * [stats] (may be NULL) gets: depth pixels valid, mapped to colour, with contrast, decoded.
 */
int kc_cells(const kc_reg *reg, int nx, int ny, float min_con, int min_px, int max_move_mm, int max_span_mm,
             float *out, int max, int stats[4]);

/** Gray code helpers (also used by the pattern drawing, mirrored in Kotlin). */
/**
 * Bright spots of slot 0 minus slot 1 (the quick check's dots): connected colour cells above half the
 * 99.9th percentile of the difference (at least [min_con] levels), [min_px]..[max_px] cells each.
 * KC_SPOT_FIELDS floats per spot into [out]: x, y (colour cells, centre = +0.5), peak (levels), area.
 * Returns the number of spots (at most [max]).
 */
#define KC_SPOT_FIELDS 4
int kc_spots(float min_con, int min_px, int max_px, float *out, int max);

/**
 * Depth of each of [n] spots (kc_spots records): the averaged depth pixels whose registered colour
 * position lies within [radius] colour cells of the spot, depth steady within [max_move_mm].
 * 4 floats per spot into [out]: u, v (depth image 0..1, as kc_cells), d (m), pixels; all 0 = no depth.
 * Returns how many spots got a depth.
 */
int kc_spot_depth(const kc_reg *reg, const float *spots, int n, float radius, int max_move_mm, float *out);

static inline unsigned kc_gray(unsigned i) { return i ^ (i >> 1); }
static inline unsigned kc_ungray(unsigned g) {
    for (unsigned s = 1; s < 16; s <<= 1) g ^= g >> s;
    return g;
}
#endif
