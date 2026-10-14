/*
 * Replays a Kinect depth recording through the body pipeline on the host (plan kinect-interactive 1.5).
 *
 * A recording is a sequence of "KGR1" records as served by GET /api/kinect/grid:
 *   u32 magic 'KGR1', u32 seq, i64 t_ms, f32 pitch_deg, f32 mount_h, 19200 x u16 mm (160x120)
 * Record with krec.sh; recordings stay on the DATA partition and are never committed.
 *
 *   kreplay <file> [--quiet]   one line per frame (people, posture, head, hands, energy) + a summary
 */
#include "../../main/cpp/kbody.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}

#define MAGIC 0x3152474bu

static const char *posture(int p) {
    static const char *n[] = { "?", "standing", "sitting", "lying" };
    return p >= 0 && p <= 3 ? n[p] : "?";
}

int main(int argc, char **argv) {
    if (argc < 2) { fprintf(stderr, "usage: %s <recording> [--quiet]\n", argv[0]); return 2; }
    int quiet = argc > 2 && !strcmp(argv[2], "--quiet");
    FILE *f = fopen(argv[1], "rb");
    if (!f) { perror(argv[1]); return 1; }
    static uint16_t grid[KB_N];
    kb_result r;
    int frames = 0, learned_at = -1, with_people = 0, max_people = 0, heads = 0, hands = 0;
    uint32_t seq0 = 0, seq_prev = 0, dup = 0;
    double step_sum = 0;
    for (;;) {
        uint32_t magic, seq; int64_t t; float pitch, mount;
        if (fread(&magic, 4, 1, f) != 1) break;
        if (magic != MAGIC) { fprintf(stderr, "bad magic at frame %d\n", frames); return 1; }
        if (fread(&seq, 4, 1, f) != 1 || fread(&t, 8, 1, f) != 1 || fread(&pitch, 4, 1, f) != 1 ||
            fread(&mount, 4, 1, f) != 1 || fread(grid, 2, KB_N, f) != KB_N) {
            fprintf(stderr, "truncated record %d\n", frames); return 1;
        }
        if (frames == 0) { seq0 = seq; kb_set_mount(pitch, mount); }
        else if (seq == seq_prev) { dup++; continue; }
        seq_prev = seq;
        double t0 = now_ms();
        int ok = kb_step(grid, t, &r);
        step_sum += now_ms() - t0;
        frames++;
        if (!ok) continue;
        if (learned_at < 0) learned_at = frames;
        if (r.count) with_people++;
        if (r.count > max_people) max_people = r.count;
        for (int i = 0; i < r.count; i++) {
            kb_person *p = &r.p[i];
            if (p->flags & KB_P_HEAD) heads++;
            hands += !!(p->flags & KB_P_HAND_L) + !!(p->flags & KB_P_HAND_R);
        }
        if (quiet) continue;
        printf("%4d seq %u  %d people", frames, seq - seq0, r.count);
        for (int i = 0; i < r.count; i++) {
            kb_person *p = &r.p[i];
            printf("  [#%u %s%s d=%.2f x=%.2f h=%.2f e=%.2f head=%s hands=%c%c]", p->id, posture(p->posture),
                   (p->flags & KB_P_CHILD_KNOWN) ? ((p->flags & KB_P_CHILD) ? " child" : " adult") : "",
                   p->dist, p->x, p->height, p->energy, (p->flags & KB_P_HEAD) ? "y" : "n",
                   (p->flags & KB_P_HAND_L) ? 'L' : '-', (p->flags & KB_P_HAND_R) ? 'R' : '-');
        }
        printf("\n");
    }
    fclose(f);
    printf("frames %d (dup %u), background learned at %d, frames with people %d, max people %d, "
           "head detections %d, hand detections %d, mean step %.2f ms (host)\n",
           frames, dup, learned_at, with_people, max_people, heads, hands, frames ? step_sum / frames : 0);
    return 0;
}
