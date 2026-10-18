/* Host test of kcal.c: a synthetic room (wall + a person-sized box in front of it) lit by a projector
 * beside the Kinect showing Gray-code stripes; the decoded cells must land where the projector put them. */
#include "../../main/cpp/kcal.h"
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int fails;
#define CHECK(c, msg) do { if (c) printf("ok   %s\n", msg); else { printf("FAIL %s\n", msg); fails++; } } while (0)

#define F 580.0
/* projector: lens at (LX, LY, 0) in depth-camera metres (x right, y down, z forward), picture centre
 * on its axis plus a vertical offset, focal FP (picture widths per unit tan) */
#define LX 0.12
#define LY 0.05
#define FPX 1.45
#define FPY 2.58
#define CY0 0.70

static uint16_t lut[2048];
static uint16_t depth_mm[KC_DW * KC_DH];
static uint8_t packed[KC_DW * KC_DH * 11 / 8 + 4];
static uint8_t bayer[KC_DW * KC_DH];
static int32_t table[KC_DW * KC_DH][2];
static int32_t shift[10000];

static double scene_z(int x, int y) {
    /* person box 0.5 m wide, 1.6 m tall at 2.4 m, the wall at 3.4 m */
    double X = (x - 320) * 2.4 / F, Y = (y - 240) * 2.4 / F;
    if (X > -0.25 && X < 0.25 && Y > -0.6 && Y < 1.0) return 2.4;
    return 3.4;
}

static int picture(double X, double Y, double Z, double *px, double *py) {
    if (Z < 0.3) return 0;
    *px = 0.5 + FPX * (X - LX) / Z;
    *py = CY0 + FPY * (Y - LY) / Z;
    return *px >= 0 && *px < 1 && *py >= 0 && *py < 1;
}

static void pack(void) {
    memset(packed, 0, sizeof packed);
    for (uint32_t i = 0; i < KC_DW * KC_DH; i++) {
        unsigned raw = depth_mm[i] / 2;
        uint32_t off = i * 11;
        for (int b = 0; b < 11; b++) if (raw & (1u << (10 - b))) packed[(off + b) >> 3] |= (uint8_t)(0x80 >> ((off + b) & 7));
    }
}

static unsigned rnd_state = 12345;
static int noise(int a) { rnd_state = rnd_state * 1103515245u + 12345u; return (int)((rnd_state >> 16) % (2 * a + 1)) - a; }

/* the colour frame for stripe pattern (axis, bit, inverse) of an nx x ny grid; amb = room light, gain = projector */
static void frame(int axis, int bit, int inv, int nx, int ny, int amb, int gain) {
    for (int y = 0; y < KC_DH; y++) for (int x = 0; x < KC_DW; x++) {
        double Z = depth_mm[y * KC_DW + x] / 1000.0, X = (x - 320) * Z / F, Y = (y - 240) * Z / F, px, py;
        int lit = 0;
        if (picture(X, Y, Z, &px, &py)) {
            unsigned idx = axis == 0 ? (unsigned)(px * nx) : (unsigned)(py * ny);
            lit = (kc_gray(idx) >> bit) & 1;
            if (inv) lit = !lit;
        }
        int v = amb + lit * gain + noise(4);
        bayer[y * KC_DW + x] = (uint8_t)(v < 0 ? 0 : v > 255 ? 255 : v);
    }
}

static int run(int amb, int gain, int frames, float min_con, float *out, int *nout, float *p90) {
    kc_reset();
    kc_depth_on(1);
    for (int k = 0; k < 4; k++) kc_depth(packed, lut);
    int nx = 64, ny = 32, bits[2] = { 6, 5 };
    float worst = 1e9f;
    for (int axis = 0; axis < 2; axis++) for (int b = bits[axis] - 1; b >= 0; b--) {
        for (int inv = 0; inv < 2; inv++) {
            kc_arm(inv, frames, 1);
            frame(axis, b, inv, nx, ny, amb, gain);
            for (int k = 0; k < frames + 1; k++) kc_video(bayer);
        }
        float c = kc_bit(axis, b);
        if (c < worst) worst = c;
    }
    *p90 = worst;
    kc_reg reg = { (const int32_t (*)[2])table, shift, 10000, 0 };
    int st[4];
    *nout = kc_cells(&reg, nx, ny, min_con, 3, 60, 80, out, nx * ny, st);
    printf("     amb %d gain %d: p90 contrast %.0f, depth valid %d mapped %d contrast %d decoded %d -> %d cells\n",
           amb, gain, *p90, st[0], st[1], st[2], st[3], *nout);
    return *nout;
}

int main(void) {
    for (int i = 0; i < 2048; i++) lut[i] = (uint16_t)(i == 2047 ? 0 : i * 2);
    for (int y = 0; y < KC_DH; y++) for (int x = 0; x < KC_DW; x++) {
        depth_mm[y * KC_DW + x] = (uint16_t)(scene_z(x, y) * 1000 + 0.5);
        table[y * KC_DW + x][0] = x * 256;
        table[y * KC_DW + x][1] = y;
    }
    pack();
    static float out[64 * 32 * KC_CELL_FIELDS];
    int n; float p90;

    run(100, 60, 2, 8, out, &n, &p90);
    CHECK(n > 400, "dark-ish room: hundreds of cells decoded");
    double e = 0, emax = 0; int near = 0, far = 0;
    for (int k = 0; k < n; k++) {
        float *o = out + k * KC_CELL_FIELDS;
        double Z = o[4], X = (o[2] * KC_DW - 320) * Z / F, Y = (o[3] * KC_DH - 240) * Z / F, px = 0, py = 0;
        picture(X, Y, Z, &px, &py);
        double d = fmax(fabs(px - o[0]) * 64, fabs(py - o[1]) * 32); /* in cells */
        e += d; if (d > emax) emax = d;
        if (Z < 3.0) near++; else far++;
    }
    printf("     mean error %.3f cell, worst %.3f cell; %d on the person, %d on the wall\n", e / n, emax, near, far);
    CHECK(e / n < 0.12, "cell centres within an eighth of a cell on average (2x2 colour cells, cut edge cells)");
    CHECK(emax < 0.5, "no cell off by half a cell or more (no depth-edge cells)");
    CHECK(near > 30 && far > 200, "both the person and the wall give cells");
    CHECK(p90 > 50, "contrast reported");

    /* bright room: projector adds only 6 levels on 200 of daylight; 4 frames per pattern */
    run(200, 6, 4, 3, out, &n, &p90);
    CHECK(n > 300, "bright room (projector +6 levels on 200): still decodes with 4 frames");
    CHECK(p90 >= 4 && p90 <= 8, "bright room: contrast says how weak it is");

    /* white / black reference pair (axis -1): reports the contrast, writes no code bit */
    kc_reset();
    kc_arm(0, 2, 0); frame(0, 0, 0, 1, 1, 100, 60); for (int k = 0; k < 2; k++) kc_video(bayer); /* 1 cell: all lit */
    kc_arm(1, 2, 0); frame(0, 0, 1, 1, 1, 100, 60); for (int k = 0; k < 2; k++) kc_video(bayer);
    float ref = kc_bit(-1, 0);
    CHECK(ref > 50 && ref < 70, "reference pair: p90 contrast = projector gain");

    /* quick check: four small corner dots (radius 0.012 of the picture) over black, in a bright room */
    {
        const double dots[4][2] = { { 0.1, 0.12 }, { 0.9, 0.12 }, { 0.9, 0.88 }, { 0.1, 0.88 } };
        for (int pass = 0; pass < 2; pass++) {
            kc_reset();
            kc_depth_on(1);
            for (int k = 0; k < 3; k++) kc_depth(packed, lut);
            for (int s = 0; s < 2; s++) {
                kc_arm(s, 3, 0);
                for (int y = 0; y < KC_DH; y++) for (int x = 0; x < KC_DW; x++) {
                    double Z = depth_mm[y * KC_DW + x] / 1000.0, X = (x - 320) * Z / F, Y = (y - 240) * Z / F, px = 0, py = 0;
                    int lit = 0;
                    if (s == 0 && picture(X, Y, Z, &px, &py))
                        for (int k = 0; k < 4; k++) if (hypot((px - dots[k][0]) * 16 / 9, py - dots[k][1]) < 0.025) lit = 1;
                    int v = 190 + lit * (pass ? 10 : 40) + noise(4);
                    bayer[y * KC_DW + x] = (uint8_t)(v > 255 ? 255 : v);
                }
                for (int k = 0; k < 3; k++) kc_video(bayer);
            }
            float sp[16 * KC_SPOT_FIELDS];
            int ns = kc_spots(5, 4, 400, sp, 16);
            int hit = 0, deep = 0;
            float sd[16 * 4];
            kc_reg reg0 = { (const int32_t (*)[2])table, shift, 10000, 0 };
            int nd = kc_spot_depth(&reg0, sp, ns, 3.0f, 60, sd);
            for (int k = 0; k < 4; k++) {
                /* where dot k lands on the wall, in colour cells (pixel / 2) */
                double Z = 3.4, X = (dots[k][0] - 0.5) * Z / FPX + LX, Y = (dots[k][1] - CY0) * Z / FPY + LY;
                double cx = (X * F / Z + 320) / 2, cy = (Y * F / Z + 240) / 2;
                for (int j = 0; j < ns; j++) if (hypot(sp[j * KC_SPOT_FIELDS] - cx, sp[j * KC_SPOT_FIELDS + 1] - cy) < 1.0) {
                    hit++;
                    /* its depth point: the wall, at the same image place (u = pixel / 640) */
                    if (fabs(sd[j * 4 + 2] - 3.4) < 0.01 && fabs(sd[j * 4] * KC_DW - cx * 2) < 2.5 && fabs(sd[j * 4 + 1] * KC_DH - cy * 2) < 2.5) deep++;
                }
            }
            printf("     dots +%d levels on 190: %d spots, %d of 4 within a cell, %d with the right depth (%d)\n", pass ? 10 : 40, ns, hit, deep, nd);
            CHECK(ns == 4 && hit == 4, pass ? "quick check dots found in a bright room (+10 levels)" : "quick check dots found (+40 levels)");
            CHECK(nd == 4 && deep == 4, "quick check dots get their wall depth and image place");
        }
    }

    /* projector off: nothing decodes */
    run(150, 0, 2, 3, out, &n, &p90);
    CHECK(n < 5, "no picture: no cells");

    kc_free();
    printf(fails ? "%d FAILED\n" : "all kcal tests passed\n", fails);
    return fails ? 1 : 0;
}
