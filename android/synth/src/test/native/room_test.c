/* Host test of the live output of the room (pse_room.c) without a card. argv[1]: the plan core's ReceiverPlanTest holds
 * (wired centre 0, right 1, left 2, sub 3, rear left 6, rear right 7; crossover 100 Hz; wide; rear left 1 m nearer, 2 dB down). */
#include "pse.h"
#include "pse_room.h"
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL %d: ", __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)
enum { CH = 8, N = 128 };
static uint8_t plan[2048];
static int plan_n;

static int hex(const char *path)
{
    FILE *f = fopen(path, "r");
    int a, b, hi = -1;
    if (!f) return -1;
    while ((a = fgetc(f)) != EOF) {
        b = a >= '0' && a <= '9' ? a - '0' : a >= 'a' && a <= 'f' ? a - 'a' + 10 : -1;
        if (b < 0) continue;
        if (hi < 0) hi = b; else { plan[plan_n++] = (uint8_t)(hi << 4 | b); hi = -1; }
    }
    fclose(f);
    return plan_n;
}

static void synth(void)
{
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE; c.default_synths = 0;
    pse_external(1);
    CHECK(pse_start(&c) == 0, "start");
    pse_bus_capture(1);
}

static double e[CH];
static float peak, jump;
static void play(int blocks)
{
    static float o[N * CH]; static float was[CH];
    memset(e, 0, sizeof e); peak = jump = 0;
    for (int b = 0; b < blocks; b++) {
        pse_room_test_block(o, N);
        for (int i = 0; i < N; i++) for (int c = 0; c < CH; c++) {
            const float v = o[i * CH + c];
            e[c] += v * v; if (fabsf(v) > peak) peak = fabsf(v);
            if (fabsf(v - was[c]) > jump) jump = fabsf(v - was[c]);
            was[c] = v;
        }
    }
}

int main(int argc, char **argv)
{
    static const float front[6] = {0, 0, 1, 0, 0, 0}, rear[6] = {0, 0, 0, 0, 1, 0}, loud[6] = {1, 1, 1, 0, 1, 1};
    if (argc < 2 || hex(argv[1]) < 480) { printf("no plan\n"); return 2; }

    synth();
    pse_room_test_begin(CH, plan, plan_n);
    play(100); CHECK(peak == 0, "sound from nothing (%g)", peak);
    /* a high note on bus 4, placed at the centre: the centre's output, and nothing on the others */
    pse_send("v10w0f1000y4l0.5Z");
    play(50); CHECK(peak == 0, "a stem nobody placed is heard (%g)", peak);
    pse_room_place(4, front); play(40); play(200);
    CHECK(e[0] > 0.01 && e[1] < e[0] * 1e-6 && e[2] < e[0] * 1e-6 && e[6] < e[0] * 1e-6, "not the centre's alone: %g %g %g sub %g", e[0], e[1], e[2], e[3]);
    { const float steady = jump; pse_room_place(4, rear); play(60); CHECK(jump < steady * 1.6f, "a click on the move (%g after %g)", jump, steady); }
    play(200); CHECK(e[6] > 0.005 && e[0] < e[6] * 1e-6, "not the rear left's: %g %g", e[6], e[0]);
    /* the volume glides too */
    { const double was = e[6]; const float steady = jump; pse_room_volume(0.5f); play(60); CHECK(jump <= steady * 1.05f, "a click of the volume"); play(200);
      CHECK(fabs(e[6] / was - 0.25) < 0.01, "half the volume is %g of the power", e[6] / was); pse_room_volume(1.f); play(60); }
    /* the synth's own mix (a bus not captured) goes to the front pair and, late, the rears */
    pse_send("v10l0Zv11w0f1000y1l0.5Z"); play(400); play(200);
    CHECK(e[1] > 0.001 && fabs(e[1] / e[2] - 1) < 0.05 && e[6] > e[1] * 0.02 && e[0] < e[1] * 1e-6, "stereo's spread: %g %g rear %g centre %g", e[1], e[2], e[6], e[0]);
    pse_send("v11l0Z"); play(600);
    /* the feed: nothing until its cushion is there, then every frame once, in order */
    { static float f[960 * CH]; float o[N * CH]; int64_t at = 0, heard = 0; int waited = 0;
      pse_room_feed_on(1);
      for (int b = 0; b < 3000; b++) {
          pse_room_stats_t s; pse_room_stats(&s, 0);
          if (s.feed_waiting < 1920) { for (int i = 0; i < 960; i++) for (int c = 0; c < CH; c++) f[i * CH + c] = (float)((at + i) % 1000 + 1) / 4000.f; at += 960; CHECK(pse_room_feed(f, 960) == 960, "the feed is full"); }
          pse_room_test_block(o, N);
          for (int i = 0; i < N; i++) if (o[i * CH + 5] == 0 && !heard) waited++; else { CHECK(fabsf(o[i * CH + 5] - (float)(heard % 1000 + 1) / 4000.f) < 1e-5, "frame %lld", (long long)heard); heard++; if (fails > 5) return 1; }
      }
      pse_room_stats_t s; pse_room_stats(&s, 0); CHECK(s.feed_short == 0 && heard > 300000, "short %d, heard %lld", s.feed_short, (long long)heard);
      pse_room_feed_on(0); play(100); pse_room_stats(&s, 0); CHECK(s.feed_waiting == 0 && s.feed_short == 0, "the end of the feed: waiting %d short %d", s.feed_waiting, s.feed_short); }
    /* too much of everything stays under the ceiling */
    pse_room_place(4, loud); pse_room_place(5, loud);
    pse_send("v10w1f300y4l1V20Zv12w1f301y5l1V20Zy4V80Zy5V80Z"); play(800);
    CHECK(peak <= 0.9701f && peak > 0.5f, "peak %g", peak);
    pse_stop();
    play(400);
    if (argc > 2) {
        struct timespec a, b; synth(); pse_room_test_begin(CH, plan, plan_n);
        pse_room_place(4, loud); pse_send("v10w1f300y4l0.3Zv11w1f200y1l0.3Z");
        clock_gettime(CLOCK_MONOTONIC, &a); play(37500); clock_gettime(CLOCK_MONOTONIC, &b);
        printf("100 s of sound in %.2f s\n", (b.tv_sec - a.tv_sec) + (b.tv_nsec - a.tv_nsec) * 1e-9); pse_stop();
    }
    printf("live output: %s\n", fails ? "FAILED" : "ok");
    return fails ? 1 : 0;
}
