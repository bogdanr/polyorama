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

/* ---------------------------------------------------------------- v2 (body tracking plan) */

static const kb_xpoint *xpt(const kb_person *p, int k) { return &p->pt[k]; }

/* Full-resolution scene: raw = mm / 3 (the test LUT is raw * 3), same projection as the grid
 * (cell u = pixel 4u + 2). */
static uint16_t fullmm[KB_DEPTH_W * KB_DEPTH_H];
static uint8_t fpacked[KB_DEPTH_PACKED_BYTES + KB_PAD];

static void fwall(int mm) { for (int i = 0; i < KB_DEPTH_W * KB_DEPTH_H; i++) fullmm[i] = mm; }

static void fbox(float x0, float x1, float y0, float y1, float d) {
    for (int py = 0; py < KB_DEPTH_H; py++) for (int px = 0; px < KB_DEPTH_W; px++) {
        float x = (px - 322) * d / 580.0f, y = -(py - 242) * d / 580.0f;
        if (x >= x0 && x <= x1 && y >= y0 && y <= y1) fullmm[py * KB_DEPTH_W + px] = (uint16_t)(d * 1000);
    }
}

static unsigned rnd_state = 12345;
static int rnd(int n) { rnd_state = rnd_state * 1103515245u + 12345u; return (int)((rnd_state >> 16) % (unsigned)n); }

/* Packs fullmm (with +-[noise] mm of uniform noise in 3 mm steps, like the sensor's steps) and samples the grid. */
static void fpack(int noise) {
    memset(fpacked, 0, sizeof fpacked);
    for (uint32_t p = 0; p < KB_DEPTH_W * KB_DEPTH_H; p++) {
        int mm = fullmm[p];
        if (noise) mm += (rnd(2 * noise / 3 + 1) - noise / 3) * 3;
        unsigned raw = mm <= 0 ? 2047 : (unsigned)(mm / 3);
        if (raw > 2046) raw = 2047;
        uint32_t off = p * 11;
        for (int b = 0; b < 11; b++) if (raw & (1u << (10 - b))) fpacked[(off + b) >> 3] |= 0x80 >> ((off + b) & 7);
    }
    kb_sample_depth(fpacked, 4, grid);
}

static void fperson(float x, float d) {
    fbox(x - 0.10f, x + 0.10f, 0.45f, 0.70f, d);
    fbox(x - 0.20f, x + 0.20f, -0.20f, 0.45f, d);
    fbox(x - 0.30f, x - 0.08f, -1.00f, -0.20f, d);   /* legs apart */
    fbox(x + 0.08f, x + 0.30f, -1.00f, -0.20f, d);
}

static void v2_tests(int64_t *tp) {
    int64_t t = *tp;
    kb_result r;
    uint16_t lut3[2048];
    for (int i = 0; i < 2048; i++) lut3[i] = (uint16_t)(i * 3);
    kb_set_lut(lut3, 2048);
    kb_set_mount(0, 1.0f);
    kb_set_roll(0);
    kb_forget();
    fwall(3600);
    fpack(0);
    for (int k = 0; k <= KB_LEARN_FRAMES; k++) kb_step(grid, t += 33, &r);
    CHECK(!kb_learning(), "v2: learned");

    /* 1. staples on a standing person, both arms reaching the same way (boxing in profile) */
    fwall(3600);
    fperson(0, 3.0f);
    fbox(0.20f, 0.85f, 0.33f, 0.43f, 2.95f);   /* high punch */
    fbox(0.20f, 0.80f, 0.02f, 0.12f, 2.95f);   /* low punch, same side */
    fpack(0);
    CHECK(kb_step_full(grid, fpacked, t += 33, &r) == 1 && r.count == 1, "v2: one person (%d)", r.count);
    kb_person p = r.p[0];
    printf("v2 xflags=%x axis=%.0f q=%.2f head y=%.2f pelvis y=%.2f feet %.2f/%.2f hands %.2f,%.2f / %.2f,%.2f ol=%d fine=%.2f ms\n",
           p.xflags, p.axis_deg, p.axis_q, xpt(&p, KB_PT_HEAD)->y, xpt(&p, KB_PT_PELVIS)->y, xpt(&p, KB_PT_FOOT0)->x,
           xpt(&p, KB_PT_FOOT1)->x, xpt(&p, KB_PT_HAND0)->x, xpt(&p, KB_PT_HAND0)->y, xpt(&p, KB_PT_HAND1)->x,
           xpt(&p, KB_PT_HAND1)->y, p.ol_n, r.fine_ms);
    CHECK(!((p.flags & KB_P_HAND_L) && (p.flags & KB_P_HAND_R)), "KBF1 keeps its one-hand-per-side rule");
    CHECK((p.xflags & (KB_X_HAND0 | KB_X_HAND1)) == (KB_X_HAND0 | KB_X_HAND1), "v2: both fists on one side found (%x)", p.xflags);
    float hy0 = xpt(&p, KB_PT_HAND0)->y, hy1 = xpt(&p, KB_PT_HAND1)->y;
    float hi = hy0 > hy1 ? hy0 : hy1, lo = hy0 > hy1 ? hy1 : hy0;
    CHECK(fabsf(hi - 0.38f) < 0.06f && fabsf(lo - 0.07f) < 0.06f, "v2: fist heights %.2f %.2f", hi, lo);
    CHECK(xpt(&p, KB_PT_HAND0)->x > 0.6f && xpt(&p, KB_PT_HAND1)->x > 0.6f, "v2: fists out at +x");
    CHECK(p.xflags & KB_X_FINE_HANDS, "v2: hands refined at full resolution");
    /* the refined fist is the fist, not fist + forearm (p1: marker below the hand). High fist ends at 0.85 */
    {
        float fx = hy0 > hy1 ? xpt(&p, KB_PT_HAND0)->x : xpt(&p, KB_PT_HAND1)->x;
        CHECK(fx > 0.79f, "v2: fist point on the fist (x %.2f, tip 0.85)", fx);
        CHECK(xpt(&p, KB_PT_HEAD)->y > 0.615f, "v2: head point not pulled to the neck (%.2f)", xpt(&p, KB_PT_HEAD)->y);
    }
    CHECK((p.xflags & KB_X_HEAD) && fabsf(xpt(&p, KB_PT_HEAD)->y - 0.62f) < 0.06f, "v2: head y %.2f", xpt(&p, KB_PT_HEAD)->y);
    CHECK((p.xflags & KB_X_PELVIS) && fabsf(xpt(&p, KB_PT_PELVIS)->y + 0.12f) < 0.08f, "v2: pelvis y %.2f",
          xpt(&p, KB_PT_PELVIS)->y);
    CHECK((p.xflags & (KB_X_FOOT0 | KB_X_FOOT1)) == (KB_X_FOOT0 | KB_X_FOOT1) && !(p.xflags & KB_X_ONE_FOOT), "v2: two feet");
    CHECK(xpt(&p, KB_PT_FOOT0)->x < -0.1f && xpt(&p, KB_PT_FOOT1)->x > 0.1f, "v2: feet apart %.2f %.2f",
          xpt(&p, KB_PT_FOOT0)->x, xpt(&p, KB_PT_FOOT1)->x);
    CHECK(fabsf(xpt(&p, KB_PT_FOOT0)->y + 0.95f) < 0.06f, "v2: foot y %.2f", xpt(&p, KB_PT_FOOT0)->y);
    CHECK(p.ol_n >= 40, "v2: outline %d points", p.ol_n);
    int ol_bad = 0;
    /* the contour is decided per pixel and may sit up to one cell outside the blob's box (the box is
     * built from the 4x4 cells' sample pixels), so allow KB_STEP of margin */
    for (int k = 0; k < p.ol_n; k++)
        if (p.ol_u[k] / KB_STEP + 1 < p.u0 || p.ol_u[k] / KB_STEP > p.u1 + 1 || p.ol_v[k] / KB_STEP + 1 < p.v0 ||
            p.ol_v[k] / KB_STEP > p.v1 + 1 || !p.ol_d[k]) ol_bad++;
    CHECK(ol_bad == 0, "v2: outline inside the box: %d bad", ol_bad);
    /* the trace must go AROUND the body, not down its middle (p1 2026-10-19: a wrong backtrack made
     * the outline a thin scribble that jumped up and down one column) */
    int ou0 = 9999, ou1 = -1, ov0 = 9999, ov1 = -1, jump = 0;
    for (int k = 0; k < p.ol_n; k++) {
        if (p.ol_u[k] < ou0) ou0 = p.ol_u[k];
        if (p.ol_u[k] > ou1) ou1 = p.ol_u[k];
        if (p.ol_v[k] < ov0) ov0 = p.ol_v[k];
        if (p.ol_v[k] > ov1) ov1 = p.ol_v[k];
        if (k) {
            int du = abs((int)p.ol_u[k] - (int)p.ol_u[k - 1]), dv = abs((int)p.ol_v[k] - (int)p.ol_v[k - 1]);
            if (du + dv > jump) jump = du + dv;
        }
    }
    CHECK(ou1 - ou0 > 60, "v2: outline spans the body, not one column (%d px wide)", ou1 - ou0);
    CHECK(ov1 - ov0 > 250, "v2: outline spans the body height (%d px tall)", ov1 - ov0);
    CHECK(jump < 40, "v2: outline is a contour walk, no jumps (%d px between points)", jump);
    CHECK(!(p.xflags & (KB_X_CUT_TOP | KB_X_CUT_BOTTOM)), "v2: whole person in view (%x)", p.xflags);

    /* shoulders and knees (owner 2026-10-28: only reliable points). Torso -0.20..0.20, head top 0.70
     * -> shoulder line 0.40; legs apart at +-0.19 */
    {
        const kb_xpoint *s0 = xpt(&p, KB_PT_SHOULDER0), *s1 = xpt(&p, KB_PT_SHOULDER1);
        const kb_xpoint *k0 = xpt(&p, KB_PT_KNEE0), *k1 = xpt(&p, KB_PT_KNEE1);
        printf("v2 shoulders %.2f,%.2f c%.2f / %.2f,%.2f c%.2f knees %.2f,%.2f c%.2f / %.2f,%.2f c%.2f\n",
               s0->x, s0->y, s0->conf, s1->x, s1->y, s1->conf, k0->x, k0->y, k0->conf, k1->x, k1->y, k1->conf);
        CHECK(s0->conf >= 0.9f && s1->conf >= 0.9f, "v2: both shoulders seen (%.2f %.2f)", s0->conf, s1->conf);
        CHECK(s0->x < -0.08f && s0->x > -0.24f && s1->x > 0.08f && s1->x < 0.26f, "v2: shoulders at the torso's sides (%.2f %.2f)",
              s0->x, s1->x);
        CHECK(fabsf(s0->y - 0.41f) < 0.06f && fabsf(s1->y - 0.41f) < 0.06f, "v2: shoulder height %.2f %.2f", s0->y, s1->y);
        CHECK(k0->conf >= 0.9f && k1->conf >= 0.9f, "v2: both knees seen (%.2f %.2f)", k0->conf, k1->conf);
        CHECK(k0->x < -0.1f && k1->x > 0.1f, "v2: knees on their legs (%.2f %.2f)", k0->x, k1->x);
        CHECK(fabsf(k0->y + 0.54f) < 0.06f && fabsf(k1->y + 0.54f) < 0.06f, "v2: knee height %.2f %.2f", k0->y, k1->y);
        CHECK(!(p.xflags & KB_X_LEG_UP), "v2: standing person has no lifted leg");
    }

    /* 2. record: KBF1 unchanged, KBX2 after it */
    static uint8_t rec[KB_REC2_MAX];
    int n1 = kb_record(&r, 1, rec, sizeof rec);
    int n2 = kb_record2(&r, 1, rec, sizeof rec);
    CHECK(n2 == n1 + KB_EXT_HEAD + r.count * KB_EXT_PERSON + p.ol_n * 6, "v2: record sizes %d %d", n1, n2);
    CHECK(rec[n1] == 'K' && rec[n1 + 1] == 'B' && rec[n1 + 2] == 'X' && rec[n1 + 3] == '2', "v2: ext magic");

    /* 3. jitter of a still hand with depth noise: full resolution beats the grid */
    float sum[2] = { 0, 0 }, sq[2] = { 0, 0 };
    int got[2] = { 0, 0 };
    for (int mode = 0; mode < 2; mode++) {
        kb_set_fine_budget(mode ? 2.0f : 0);
        for (int f = 0; f < 40; f++) {
            fwall(3600);
            fperson(0, 3.0f);
            fbox(0.20f, 0.85f, 0.33f, 0.43f, 2.95f);
            fpack(30);
            kb_step_full(grid, fpacked, t += 33, &r);
            if (r.count < 1) continue;
            const kb_person *q = &r.p[0];
            int s = (q->xflags & KB_X_HAND1) ? KB_PT_HAND1 : KB_PT_HAND0;
            if (!(q->xflags & (KB_X_HAND0 | KB_X_HAND1))) continue;
            float x = q->pt[s].x;
            sum[mode] += x; sq[mode] += x * x; got[mode]++;
        }
    }
    kb_set_fine_budget(2.0f);
    float sd[2];
    for (int m = 0; m < 2; m++) sd[m] = got[m] > 1 ? sqrtf(fmaxf(0, sq[m] / got[m] - (sum[m] / got[m]) * (sum[m] / got[m]))) : 1;
    printf("v2 still-hand jitter (x sd): grid %.1f mm, full res %.1f mm (%d/%d frames)\n", sd[0] * 1000, sd[1] * 1000, got[0], got[1]);
    CHECK(got[0] >= 35 && got[1] >= 35, "v2: hand seen in the noise (%d %d)", got[0], got[1]);
    CHECK(sd[1] < sd[0] && sd[1] < 0.005f, "v2: full-res jitter %.1f mm < grid %.1f mm and <= 5 mm", sd[1] * 1000, sd[0] * 1000);

    /* 4. roll: the same scene upside down with roll 180 gives the same heights */
    fwall(3600);
    fperson(0, 3.0f);
    fpack(0);
    kb_step_full(grid, fpacked, t += 33, &r);
    float head_level = r.count ? r.p[0].pt[KB_PT_HEAD].y : -9;
    static uint16_t flip[KB_N];
    for (int i = 0; i < KB_N; i++) flip[KB_N - 1 - i] = grid[i];
    kb_set_roll(180);
    kb_reset();
    kb_step_full(flip, NULL, t += 33, &r);
    kb_set_roll(0);
    CHECK(r.count == 1 && fabsf(r.p[0].pt[KB_PT_HEAD].y - head_level) < 0.05f, "v2: roll 180 head y %.2f vs %.2f",
          r.count ? r.p[0].pt[KB_PT_HEAD].y : -9, head_level);
    float fl0 = kb_measure_floor2(grid, 0, 0), fl1 = kb_measure_floor2(flip, 0, 180);
    CHECK(fabsf(fl0 - fl1) < 0.03f || (fl0 < 0 && fl1 < 0), "v2: floor with roll %.2f vs %.2f", fl1, fl0);

    /* 4b. a lifted leg is a leg, not a hand (p1 2026-10-19: "hand fast" when lifting a leg). Right
     * thigh slopes forward from the hip to a knee 0.4 m in front, shin hangs from it, foot off the floor */
    kb_reset();
    for (int f = 0; f < 3; f++) {
        fwall(3600);
        fbox(-0.10f, 0.10f, 0.45f, 0.70f, 3.0f);
        fbox(-0.20f, 0.20f, -0.20f, 0.45f, 3.0f);
        fbox(-0.30f, -0.08f, -1.00f, -0.20f, 3.0f);                 /* standing leg */
        for (int k = 0; k <= 16; k++)                                /* thigh, far to near */
            fbox(0.08f, 0.30f, -0.30f, -0.10f - 0.004f * k, 2.98f - 0.025f * k);
        fbox(0.08f, 0.30f, -0.62f, -0.18f, 2.58f);                   /* shin */
        fpack(0);
        kb_step_full(grid, fpacked, t += 33, &r);
    }
    CHECK(r.count == 1, "v2 leg: one person (%d)", r.count);
    if (r.count == 1) {
        const kb_person *q = &r.p[0];
        const kb_xpoint *k0 = xpt(q, KB_PT_KNEE0), *k1 = xpt(q, KB_PT_KNEE1), *pe = xpt(q, KB_PT_PELVIS);
        const kb_xpoint *lk = fabsf(k0->z - pe->z) > fabsf(k1->z - pe->z) ? k0 : k1;
        printf("v2 leg xflags=%x knees %.2f,%.2f,%.2f / %.2f,%.2f,%.2f pelvis z %.2f feet y %.2f %.2f\n", q->xflags,
               k0->x, k0->y, k0->z, k1->x, k1->y, k1->z, pe->z, xpt(q, KB_PT_FOOT0)->y, xpt(q, KB_PT_FOOT1)->y);
        CHECK(q->xflags & KB_X_LEG_UP, "v2 leg: lifted leg found (%x)", q->xflags);
        CHECK(!(q->xflags & (KB_X_HAND0 | KB_X_HAND1)), "v2 leg: no hand on the lifted leg (%x)", q->xflags);
        CHECK(fabsf(lk->z - pe->z) > 0.25f && lk->x > 0.05f && lk->y > -0.40f, "v2 leg: lifted knee forward and up (%.2f,%.2f,%.2f)",
              lk->x, lk->y, lk->z);
    }

    /* 4b. head out to the side of the torso (leaning, ducking, crouched: the torso band's centre is not
     * under the head), hands down: the head is never a raised hand (p1 2026-10-29: half the "hands" seen
     * while crouching were the head) */
    for (int dir = -1; dir <= 1; dir += 2) {
        fwall(3600);
        fbox(-0.20f, 0.20f, -0.20f, 0.35f, 3.0f);                  /* torso */
        fbox(dir > 0 ? 0.10f : -0.40f, dir > 0 ? 0.40f : -0.10f, 0.25f, 0.40f, 3.0f); /* shoulders, leaning */
        fbox(dir > 0 ? 0.30f : -0.52f, dir > 0 ? 0.52f : -0.30f, 0.30f, 0.55f, 3.0f); /* head, 0.41 m out */
        fbox(-0.30f, -0.08f, -1.00f, -0.20f, 3.0f);
        fbox(0.08f, 0.30f, -1.00f, -0.20f, 3.0f);
        fpack(0);
        kb_step_full(grid, fpacked, t += 33, &r);
        CHECK(r.count == 1, "v2 lean: one person (%d)", r.count);
        const kb_person *q = &r.p[0];
        printf("v2 lean %d: xflags=%x head %.2f,%.2f hands %.2f,%.2f / %.2f,%.2f\n", dir, q->xflags, xpt(q, KB_PT_HEAD)->x,
               xpt(q, KB_PT_HEAD)->y, xpt(q, KB_PT_HAND0)->x, xpt(q, KB_PT_HAND0)->y, xpt(q, KB_PT_HAND1)->x, xpt(q, KB_PT_HAND1)->y);
        CHECK(q->xflags & KB_X_HEAD, "v2 lean: head found (%x)", q->xflags);
        CHECK(!(q->xflags & (KB_X_HAND0 | KB_X_HAND1)), "v2 lean %d: the head is not a hand (%x)", dir, q->xflags);
    }
    /* ...while a fist raised beside that head is still a hand */
    fwall(3600);
    fbox(-0.20f, 0.20f, -0.20f, 0.35f, 3.0f);
    fbox(0.10f, 0.40f, 0.25f, 0.40f, 3.0f);
    fbox(0.30f, 0.52f, 0.30f, 0.55f, 3.0f);
    fbox(-0.28f, -0.18f, 0.20f, 0.95f, 2.95f);                     /* left forearm up, 10 cm */
    fbox(-0.30f, -0.08f, -1.00f, -0.20f, 3.0f);
    fbox(0.08f, 0.30f, -1.00f, -0.20f, 3.0f);
    fpack(0);
    kb_step_full(grid, fpacked, t += 33, &r);
    CHECK(r.count == 1 && (r.p[0].xflags & (KB_X_HAND0 | KB_X_HAND1)) && xpt(&r.p[0], KB_PT_HAND0)->y > 0.7f,
          "v2 lean: a raised fist is still a hand (%x, y %.2f)", r.p[0].xflags, xpt(&r.p[0], KB_PT_HAND0)->y);

    /* 4c. height from the head, never a raised hand (plan kinect-tracking-v3 T1; p4 2026-11-04: the owner's
     * 1.74 m read up to 2.2 m with a hand up). Camera 1.0 m up: crown 1.70 m, head point ~1.63 m. */
    for (int pose = 0; pose < 4; pose++) {
        static const char *name[] = { "arms down", "one hand up", "both hands up", "hands clasped over the head" };
        fwall(3600);
        fperson(0, 3.0f);
        /* arms grow out of the shoulders (overlapping the torso's edge), hands ~2.15 m up */
        if (pose == 1) fbox(-0.28f, -0.18f, 0.30f, 1.15f, 2.95f);
        if (pose == 2) { fbox(-0.28f, -0.18f, 0.30f, 1.15f, 2.95f); fbox(0.18f, 0.28f, 0.30f, 1.15f, 2.95f); }
        if (pose == 3) {
            fbox(-0.30f, -0.20f, 0.40f, 0.90f, 2.95f); fbox(0.20f, 0.30f, 0.40f, 0.90f, 2.95f);  /* upper arms */
            fbox(-0.25f, 0.25f, 0.90f, 1.05f, 2.95f);                                           /* forearms, hands */
        }
        fpack(0);
        kb_step_full(grid, fpacked, t += 33, &r);
        CHECK(r.count == 1, "v2 height %s: one person (%d)", name[pose], r.count);
        const kb_person *q = &r.p[0];
        printf("v2 height %s: xflags=%x height %.2f head y %.2f\n", name[pose], q->xflags, q->height, xpt(q, KB_PT_HEAD)->y);
        CHECK(q->xflags & KB_X_HEAD_SURE, "v2 height %s: head checked (%x)", name[pose], q->xflags);
        CHECK(q->height > 1.56f && q->height < 1.70f, "v2 height %s: %.2f (want ~1.63)", name[pose], q->height);
        if (pose == 1 || pose == 2)
            CHECK((q->xflags & (KB_X_HAND0 | KB_X_HAND1)) && fmaxf(xpt(q, KB_PT_HAND0)->y, xpt(q, KB_PT_HAND1)->y) > 0.9f,
                  "v2 height %s: the raised hand is a hand (%x)", name[pose], q->xflags);
    }

    /* 5. depth-dependent threshold: a hand 8 cm in front of a near wall is only seen in mode 1 */
    fwall(1500);
    fpack(0);
    kb_forget();
    for (int k = 0; k <= KB_LEARN_FRAMES; k++) kb_step(grid, t += 33, &r);
    fwall(1500);
    fbox(-0.3f, 0.3f, -0.3f, 0.3f, 1.42f);
    fpack(0);
    kb_set_fg_mode(0);
    kb_step(grid, t += 33, &r);
    int seen0 = r.count;
    kb_set_fg_mode(1);
    kb_step(grid, t += 33, &r);
    int seen1 = r.count;
    kb_set_fg_mode(0);
    CHECK(seen0 == 0 && seen1 == 1, "v2: 8 cm in front of a 1.5 m wall: fixed %d, depth-dependent %d", seen0, seen1);
    *tp = t;
}

/* ---------------------------------------------------------------- stable ids (owner 2026-10-19) */

static void kid(float x, float d) {
    box(x - 0.08f, x + 0.08f, -0.05f, 0.10f, d);   /* head */
    box(x - 0.15f, x + 0.15f, -0.55f, -0.05f, d);  /* body */
    box(x - 0.12f, x + 0.12f, -1.0f, -0.55f, d);   /* legs */
}

static int id_at(const kb_result *r, float x) {
    for (int k = 0; k < r->count; k++) if (fabsf(r->p[k].x - x) < 0.3f) return r->p[k].id;
    return -1;
}

static void id_tests(int64_t *tp) {
    int64_t t = *tp;
    kb_result r;
    kb_set_mount(0, 1.0f);
    kb_set_fg_mode(0);
    kb_forget();
    kb_reset();
    wall(3500);
    for (int k = 0; k <= KB_LEARN_FRAMES; k++) kb_step(grid, t += 33, &r);

    /* a. an arm split off by depth (40 cm in front of the body) is not a second person */
    for (int k = 0; k < 20; k++) {
        wall(3500);
        person(0.0f, 3.0f, 0, 0);
        box(0.22f, 0.60f, 0.20f, 0.45f, 2.6f); /* forearm + hand, ~0.09 m^2 */
        kb_step(grid, t += 33, &r);
    }
    CHECK(r.count == 1, "ids: arm fragment is not a person (%d)", r.count);
    int id = r.count ? r.p[0].id : -1;
    int bits = 0;
    for (int i = 0; i < KB_MASK_BYTES; i++) bits += __builtin_popcount(r.mask[i]);

    /* b. a 2 s dropout, back 0.8 m further: same id */
    for (int k = 0; k < 60; k++) { wall(3500); kb_step(grid, t += 33, &r); }
    CHECK(r.count == 0, "ids: gone");
    wall(3500);
    person(0.8f, 3.0f, 0, 0);
    kb_step(grid, t += 33, &r);
    CHECK(r.count == 1 && r.p[0].id == id, "ids: same id after 2 s (%d vs %d)", r.count ? r.p[0].id : -1, id);

    /* c. walked out of view for 5 s ("count to three", p1 2026-10-19), back 1.8 m away (the only
     * hidden person): same id */
    for (int k = 0; k < 20; k++) { wall(3500); person(0.8f, 3.0f, 0, 0); kb_step(grid, t += 33, &r); }
    for (int k = 0; k < 150; k++) { wall(3500); kb_step(grid, t += 33, &r); }
    wall(3500);
    person(-1.0f, 3.0f, 0, 0);
    kb_step(grid, t += 33, &r);
    CHECK(r.count == 1 && r.p[0].id == id, "ids: same id after 5 s out of view (%d vs %d)", r.count ? r.p[0].id : -1, id);

    /* d. adult and child both hidden 1.5 s, back on swapped sides: heights keep the ids right */
    for (int k = 0; k < 20; k++) { wall(3500); person(-0.8f, 3.0f, 0, 0); kid(0.8f, 3.0f); kb_step(grid, t += 33, &r); }
    int ida = id_at(&r, -0.8f), idk = id_at(&r, 0.8f);
    CHECK(r.count == 2 && ida == id && idk > 0 && idk != ida, "ids: adult %d kid %d", ida, idk);
    for (int k = 0; k < 45; k++) { wall(3500); kb_step(grid, t += 33, &r); }
    wall(3500);
    person(0.6f, 3.0f, 0, 0);
    kid(-0.6f, 3.0f);
    kb_step(grid, t += 33, &r);
    CHECK(id_at(&r, 0.6f) == ida && id_at(&r, -0.6f) == idk, "ids: swapped sides adult %d (want %d) kid %d (want %d)",
          id_at(&r, 0.6f), ida, id_at(&r, -0.6f), idk);

    /* e. gone longer than the memory (10 s): a new id */
    for (int k = 0; k < 20; k++) { wall(3500); person(0.6f, 3.0f, 0, 0); kid(-0.6f, 3.0f); kb_step(grid, t += 33, &r); }
    for (int k = 0; k < 320; k++) { wall(3500); kb_step(grid, t += 33, &r); }
    wall(3500);
    person(0.0f, 3.0f, 0, 0);
    kb_step(grid, t += 33, &r);
    CHECK(r.count == 1 && r.p[0].id != ida && r.p[0].id != idk, "ids: new id after 10.6 s");
    CHECK(bits > 100, "ids: fragment cells stay in the mask (%d)", bits);
    for (int k = 0; k < 20; k++) { wall(3500); person(0.0f, 3.0f, 0, 0); kb_step(grid, t += 33, &r); }

    /* f. walking in close to the Kinect: a low lying blob shows up alone first, then the person.
     * The blob must not steal the hidden person's id (p1 2026-10-19). */
    int idp = r.p[0].id;
    for (int k = 0; k < 20; k++) { wall(3500); kb_step(grid, t += 33, &r); }
    for (int k = 0; k < 2; k++) { wall(3500); box(-0.4f, 0.4f, -1.0f, -0.7f, 3.3f); kb_step(grid, t += 33, &r); }
    CHECK(r.count == 1 && r.p[0].posture == KB_POSTURE_LYING && r.p[0].id != idp, "ids: low blob gets its own id");
    wall(3500);
    person(-0.3f, 2.4f, 0, 0);
    kb_step(grid, t += 33, &r);
    CHECK(id_at(&r, -0.3f) == idp, "ids: person back after the low blob keeps id %d (got %d)", idp, id_at(&r, -0.3f));

    *tp = t;
}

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

    /* 5b. projector calibration poses, Kinect behind the person (plan kinect calibration):
     * right arm held out low (hand ~0.7 m above the floor, below the hips) */
    wall(3500);
    person(0.0f, 2.5f, 0, 0);
    box(0.20f, 0.28f, -0.32f, 0.40f, 2.47f); /* upper arm down the side */
    box(0.20f, 0.85f, -0.32f, -0.22f, 2.45f); /* forearm out */
    kb_step(grid, t += 33, &r);
    CHECK(r.count >= 1 && (r.p[0].flags & KB_P_HAND_R), "low sideways hand found");
    if (r.count >= 1) CHECK(fabsf(r.p[0].hand[1].u - u_of(0.80f, 2.45f)) < 0.04f, "low hand u %.3f vs %.3f",
                            r.p[0].hand[1].u, u_of(0.80f, 2.45f));
    /* left arm reaching towards the wall, just beside the torso (depth rising step by step) */
    wall(3500);
    person(0.0f, 2.5f, 0, 0);
    for (int k = 0; k < 6; k++) box(-0.24f - 0.04f * k, -0.20f - 0.04f * k, 0.25f, 0.35f, 2.55f + 0.1f * k);
    kb_step(grid, t += 33, &r);
    CHECK(r.count >= 1 && (r.p[0].flags & KB_P_HAND_L), "hand reaching towards the wall found");
    if (r.count >= 1) CHECK(r.p[0].hand[0].d > 2.85f, "wall-reaching hand far: d %.2f", r.p[0].hand[0].d);
    /* arms down, legs apart: still no hands */
    wall(3500);
    box(-0.10f, 0.10f, 0.45f, 0.70f, 2.5f);
    box(-0.20f, 0.20f, -0.20f, 0.45f, 2.5f);
    box(-0.35f, -0.10f, -1.00f, -0.20f, 2.5f);
    box(0.10f, 0.35f, -1.00f, -0.20f, 2.5f);
    kb_step(grid, t += 33, &r);
    CHECK(r.count >= 1 && !(r.p[0].flags & (KB_P_HAND_L | KB_P_HAND_R)), "legs apart: no hands (flags %x)",
          r.count ? r.p[0].flags : 0);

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
        /* the lower median of the cell's 2x2 centre pixels (4v+1..4v+2, 4u+1..4u+2), no-data skipped */
        unsigned q[4];
        int n = 0;
        for (int dy = 1; dy <= 2; dy++) for (int dx = 1; dx <= 2; dx++) {
            unsigned raw = (((v * 4 + dy) * 640 + u * 4 + dx) * 7) & 0x7ff;
            if (raw == 2047 || raw == 0) continue;
            int j = n++;
            while (j > 0 && q[j - 1] > raw) { q[j] = q[j - 1]; j--; }
            q[j] = raw;
        }
        unsigned want = n ? q[(n - 1) / 2] : 0;
        if (mm[v * KB_W + u] != want) bad++;
    }
    CHECK(bad == 0, "packed sampling: %d wrong", bad);

    /* 8. floor plane (plan kinect-tracking-v3 T2.2): a floor seen at pitch -25, roll +3, 2.30 m down,
     * measured from the accelerometer's -22 / 0 */
    {
        float P = -25 * (float)M_PI / 180, R = 3 * (float)M_PI / 180, H = 2.30f;
        for (int v = 0; v < KB_H; v++) for (int u = 0; u < KB_W; u++) {
            float xc = (u - (KB_W / 2.0f - 0.5f)) / FOC, yc = -(v - (KB_H / 2.0f - 0.5f)) / FOC;
            float yr = xc * sinf(R) + yc * cosf(R), yu = yr * cosf(P) + sinf(P);
            float d = yu < -0.01f ? -H / yu : 0;
            grid[v * KB_W + u] = d > 0 && d < 8 ? (uint16_t)(d * 1000) : 0;
        }
        float fp[4];
        int n = kb_floor_plane(grid, -22, 0, fp);
        printf("floor plane: %d cells, pitch %.2f roll %.2f height %.3f\n", n, fp[0], fp[1], fp[2]);
        CHECK(n > 0 && fabsf(fp[0] + 25) < 0.3f && fabsf(fp[1] - 3) < 0.3f && fabsf(fp[2] - H) < 0.02f,
              "floor plane: pitch %.2f (want -25) roll %.2f (want 3) height %.3f (want 2.30)", fp[0], fp[1], fp[2]);
    }

    v2_tests(&t);
    id_tests(&t);

    printf(fails ? "%d FAILED\n" : "all passed\n", fails);
    return fails != 0;
}
