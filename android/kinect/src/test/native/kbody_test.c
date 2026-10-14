/*
 * Host test for kbody.c (plan kinect-interactive 1.2/1.3): synthetic scenes with known geometry.
 * Run: android/kinect/src/test/native/run.sh
 */
#include "../../main/cpp/kbody.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define FOC (580.0f / KB_STEP)
static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL %s:%d: ", __FILE__, __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)

static uint16_t grid[KB_N];

static void wall(int mm) { for (int i = 0; i < KB_N; i++) grid[i] = mm; }

/* Fills an axis-aligned world box (x0..x1, y0..y1 relative to a level camera) at depth d. */
static void box(float x0, float x1, float y0, float y1, float d) {
    for (int v = 0; v < KB_H; v++) for (int u = 0; u < KB_W; u++) {
        float x = (u - KB_W / 2.0f) * d / FOC, y = -(v - KB_H / 2.0f) * d / FOC;
        if (x >= x0 && x <= x1 && y >= y0 && y <= y1) grid[v * KB_W + u] = (uint16_t)(d * 1000);
    }
}

/* Standing person at lateral [x], depth [d], camera 1.0 m above the floor, 1.70 m tall. */
static void person(float x, float d, int arm_right_out, int arm_left_up) {
    box(x - 0.10f, x + 0.10f, 0.45f, 0.70f, d);          /* head */
    box(x - 0.20f, x + 0.20f, -0.20f, 0.45f, d);         /* torso */
    box(x - 0.18f, x + 0.18f, -1.00f, -0.20f, d);        /* legs */
    if (arm_right_out) box(x + 0.20f, x + 0.85f, 0.33f, 0.43f, d - 0.05f);
    if (arm_left_up) box(x - 0.32f, x - 0.22f, 0.40f, 1.05f, d - 0.05f);
}

static float u_of(float x, float d) { return (x * FOC / d + KB_W / 2.0f) / KB_W; }
static float v_of(float y, float d) { return (-y * FOC / d + KB_H / 2.0f) / KB_H; }

int main(void) {
    uint16_t lutt[2048];
    for (int i = 0; i < 2048; i++) lutt[i] = i; /* identity: not used by kb_step */
    kb_set_lut(lutt, 2048);
    kb_set_mount(0, 1.0f);
    kb_result r;
    int64_t t = 1000;

    /* 1. learning the empty room */
    wall(3500);
    CHECK(kb_step(grid, t, &r) == 0, "first step learns");
    CHECK(kb_learning(), "learning started");
    for (int k = 0; k < KB_LEARN_FRAMES; k++) kb_step(grid, t += 33, &r);
    CHECK(!kb_learning(), "learning done");
    CHECK(kb_step(grid, t += 33, &r) == 1 && r.count == 0, "empty room: %d people", r.count);

    /* 2. one person, right arm out sideways */
    wall(3500);
    person(0.0f, 3.0f, 1, 0);
    CHECK(kb_step(grid, t += 33, &r) == 1, "step");
    CHECK(r.count == 1, "one person, got %d", r.count);
    kb_person p = r.p[0];
    printf("person id=%d x=%.2f z=%.2f top=%.2f bottom=%.2f height=%.2f posture=%d flags=%x\n", p.id, p.x, p.z,
           p.top, p.bottom, p.height, p.posture, p.flags);
    printf("  head u=%.3f v=%.3f y=%.2f | handR u=%.3f v=%.3f y=%.2f conf=%.2f | handL flags=%d\n", p.head.u,
           p.head.v, p.head.y, p.hand[1].u, p.hand[1].v, p.hand[1].y, p.hand[1].conf, !!(p.flags & KB_P_HAND_L));
    CHECK(fabsf(p.z - 3.0f) < 0.1f, "z %.2f", p.z);
    CHECK(p.flags & KB_P_HEAD, "head found");
    CHECK(fabsf(p.head.u - u_of(0, 3)) < 0.03f, "head u %.3f vs %.3f", p.head.u, u_of(0, 3));
    CHECK(fabsf(p.head.y - 0.62f) < 0.1f, "head y %.2f", p.head.y);
    CHECK(fabsf(p.height - 1.62f) < 0.12f, "height %.2f", p.height);
    CHECK(p.posture == KB_POSTURE_STANDING, "standing, got %d", p.posture);
    CHECK(!(p.flags & KB_P_CHILD), "adult");
    CHECK(p.flags & KB_P_HAND_R, "right hand found");
    CHECK(fabsf(p.hand[1].u - u_of(0.80f, 2.95f)) < 0.04f, "hand u %.3f vs %.3f", p.hand[1].u, u_of(0.80f, 2.95f));
    CHECK(fabsf(p.hand[1].v - v_of(0.38f, 2.95f)) < 0.05f, "hand v %.3f vs %.3f", p.hand[1].v, v_of(0.38f, 2.95f));
    CHECK(!(p.flags & KB_P_HAND_L), "left arm down: no hand");
    int id = p.id;

    /* 3. same person moves 20 cm and raises the left hand: same id, energy > 0, left hand up */
    wall(3500);
    person(0.2f, 3.0f, 0, 1);
    kb_step(grid, t += 33, &r);
    CHECK(r.count == 1 && r.p[0].id == id, "same id after a move (%d vs %d)", r.count ? r.p[0].id : -1, id);
    CHECK(r.p[0].energy > 0.05f, "energy %.2f", r.p[0].energy);
    CHECK(r.p[0].flags & KB_P_HAND_L, "left hand up found");
    CHECK(r.p[0].hand[0].y > 0.8f, "left hand high: y %.2f", r.p[0].hand[0].y);
    CHECK(fabsf(r.p[0].head.u - u_of(0.2f, 3)) < 0.04f, "head stays on the head, u %.3f vs %.3f", r.p[0].head.u, u_of(0.2f, 3));

    /* 4. a child (1.10 m) next to them */
    wall(3500);
    person(-0.6f, 3.0f, 0, 0);
    box(0.6f - 0.08f, 0.6f + 0.08f, -0.05f, 0.10f, 2.5f);   /* head */
    box(0.6f - 0.15f, 0.6f + 0.15f, -0.55f, -0.05f, 2.5f);  /* body */
    box(0.6f - 0.12f, 0.6f + 0.12f, -1.0f, -0.55f, 2.5f);   /* legs */
    kb_step(grid, t += 33, &r);
    CHECK(r.count == 2, "two people, got %d", r.count);
    int kids = 0;
    for (int k = 0; k < r.count; k++) if (r.p[k].flags & KB_P_CHILD) { kids++; printf("child height %.2f\n", r.p[k].height); }
    CHECK(kids == 1, "one child, got %d", kids);

    /* 5. occlusion: the adult disappears for 0.5 s and comes back: same id */
    int adult = -1;
    for (int k = 0; k < r.count; k++) if (!(r.p[k].flags & KB_P_CHILD)) adult = r.p[k].id;
    for (int k = 0; k < 15; k++) {
        wall(3500);
        box(0.6f - 0.15f, 0.6f + 0.15f, -1.0f, 0.10f, 2.5f);
        kb_step(grid, t += 33, &r);
    }
    wall(3500);
    box(0.6f - 0.15f, 0.6f + 0.15f, -1.0f, 0.10f, 2.5f);
    person(-0.5f, 3.0f, 0, 0);
    kb_step(grid, t += 33, &r);
    int back = 0;
    for (int k = 0; k < r.count; k++) if (r.p[k].id == adult) back = 1;
    CHECK(back, "adult keeps id %d after 0.5 s occlusion", adult);

    /* 6. record and mask */
    uint8_t rec[KB_REC_MAX];
    int n = kb_record(&r, 1, rec, sizeof rec);
    CHECK(n == KB_REC_HEAD + r.count * KB_REC_PERSON + KB_MASK_BYTES, "record size %d", n);
    int bits = 0;
    for (int i = 0; i < KB_MASK_BYTES; i++) bits += __builtin_popcount(r.mask[i]);
    CHECK(bits > 100, "mask bits %d", bits);

    /* 7. sampling the packed format: build a packed frame with known raw values */
    static uint8_t packed[KB_DEPTH_PACKED_BYTES + KB_PAD];
    memset(packed, 0, sizeof packed);
    for (uint32_t p2 = 0; p2 < KB_DEPTH_W * KB_DEPTH_H; p2++) {
        unsigned raw = (p2 * 7) & 0x7ff;
        uint32_t off = p2 * 11;
        for (int b = 0; b < 11; b++) if (raw & (1u << (10 - b))) packed[(off + b) >> 3] |= 0x80 >> ((off + b) & 7);
    }
    static uint16_t mm[KB_N];
    kb_sample_depth(packed, 4, mm);
    int bad = 0;
    for (int v = 0; v < KB_H; v++) for (int u = 0; u < KB_W; u++) {
        uint32_t p2 = (v * 4 + 2) * 640 + u * 4 + 2;
        unsigned raw = (p2 * 7) & 0x7ff;
        if (mm[v * KB_W + u] != (raw == 2047 ? 0 : raw)) bad++;
    }
    CHECK(bad == 0, "packed sampling: %d wrong", bad);

    printf(fails ? "%d FAILED\n" : "all passed\n", fails);
    return fails != 0;
}
