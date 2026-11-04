/*
 * Replays a Kinect depth recording through the body pipeline on the host (plan kinect-interactive 1.5).
 *
 * A recording is a sequence of "KGR1" records as served by GET /api/kinect/grid:
 *   u32 magic 'KGR1', u32 seq, i64 t_ms, f32 pitch_deg, f32 mount_h, 19200 x u16 mm (160x120)
 * Record with krec.sh; recordings stay on the DATA partition and are never committed.
 *
 *   kreplay <file> [--quiet]   one line per frame (people, posture, head, hands, energy) + a summary
 *
 * A "KDR1" file (raw depth recorder, POST /api/kinect/depth-record, plan stick-fight SF7) holds every
 * packed 640x480 frame, so the whole v2 pipeline runs (grid + full-resolution windows):
 *   kreplay <file.kdr> [--jsonl]   a summary, or one JSON line per frame with every staple point
 *   kreplay <file.kdr> --rec2 <out>  plus the unit's body records (u32 length + kb_record2), for FightReplayTool
 */
#include "../../main/cpp/kbody.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <zlib.h>

static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}

#define MAGIC 0x3152474bu
#define KDR_MAGIC 0x3152444bu
#define KDF_MAGIC 0x3146444bu

static const char *PT[KB_PTS] = { "head", "hand0", "hand1", "pelvis", "foot0", "foot1",
                                  "shoulder0", "shoulder1", "knee0", "knee1" };

typedef struct { uint32_t seq, zl; int64_t t; long off; } fidx;
static int cmp_fidx(const void *a, const void *b) {
    uint32_t x = ((const fidx *)a)->seq, y = ((const fidx *)b)->seq;
    return x < y ? -1 : x > y;
}

static int kdr(FILE *f, int jsonl, FILE *rec) {
    uint32_t ver, has_bg; float pf[3];
    static uint16_t lut[2048], bgg[KB_N], grid[KB_N];
    static uint8_t packed[KB_DEPTH_PACKED_BYTES + KB_PAD];
    if (fread(&ver, 4, 1, f) != 1 || fread(pf, 4, 3, f) != 3 || fread(lut, 2, 2048, f) != 2048 ||
        fread(&has_bg, 4, 1, f) != 1 || fread(bgg, 2, KB_N, f) != KB_N) { fprintf(stderr, "bad header\n"); return 1; }
    kb_set_lut(lut, 2048);
    kb_set_mount(pf[0], pf[1]);
    kb_set_roll(pf[2]);
    kb_set_fine_budget(100);
    kb_set_geo(1);
    if (has_bg) kb_set_background(bgg); else kb_learn_start();
    if (has_bg) {
        float fp[4];
        int n = kb_floor_plane(bgg, pf[0], pf[2], fp);
        fprintf(stderr, "recorded pitch %.2f roll %.2f mount %.3f; floor plane (%d cells): pitch %.2f roll %.2f height %.3f\n",
                pf[0], pf[2], pf[1], n, fp[0], fp[1], fp[2]);
    }
    uLongf cap = compressBound(KB_DEPTH_PACKED_BYTES);
    uint8_t *z = malloc(cap);
    static kb_result r;
    int frames = 0, seen[KB_PTS] = { 0 }, persons = 0;
    double step_sum = 0;
    uint32_t last = 0, gaps = 0;
    /* index first: the unit's writer threads may store frames out of order */
    int nidx = 0, capidx = 0;
    fidx *idx = NULL;
    for (;;) {
        uint32_t m; fidx e;
        if (fread(&m, 4, 1, f) != 1) break;
        if (m != KDF_MAGIC || fread(&e.seq, 4, 1, f) != 1 || fread(&e.t, 8, 1, f) != 1 || fread(&e.zl, 4, 1, f) != 1 ||
            e.zl > cap) { fprintf(stderr, "truncated after %d frames\n", nidx); break; }
        e.off = ftell(f);
        if (fseek(f, e.zl, SEEK_CUR) != 0) break;
        if (nidx == capidx) { capidx = capidx ? capidx * 2 : 1024; idx = realloc(idx, capidx * sizeof *idx); }
        idx[nidx++] = e;
    }
    qsort(idx, nidx, sizeof *idx, cmp_fidx);
    for (int fi = 0; fi < nidx; fi++) {
        uint32_t seq = idx[fi].seq, zl = idx[fi].zl; int64_t t = idx[fi].t;
        fseek(f, idx[fi].off, SEEK_SET);
        if (fread(z, 1, zl, f) != zl) { fprintf(stderr, "short frame %u\n", seq); break; }
        uLongf n = KB_DEPTH_PACKED_BYTES;
        if (uncompress(packed, &n, z, zl) != Z_OK || n != KB_DEPTH_PACKED_BYTES) { fprintf(stderr, "bad frame %u\n", seq); continue; }
        if (last && seq != last + 1) gaps += seq - last - 1;
        last = seq;
        kb_sample_depth(packed, KB_STEP, grid);
        double t0 = now_ms();
        int ok = kb_step_full(grid, packed, t, &r);
        step_sum += now_ms() - t0;
        frames++;
        if (!ok) continue;
        if (rec) { /* the unit's own body records ("KBF" + "KBX2"), length-prefixed, for the Kotlin replay */
            static uint8_t rb[65536];
            uint32_t n2 = (uint32_t)kb_record2(&r, 0, rb, sizeof rb);
            fwrite(&n2, 4, 1, rec); fwrite(rb, 1, n2, rec);
        }
        for (int i = 0; i < r.count; i++) {
            persons++;
            for (int k = 0; k < KB_PTS; k++) if (r.p[i].pt[k].conf > 0) seen[k]++;
        }
        if (!jsonl) continue;
        printf("{\"seq\":%u,\"t_ms\":%lld,\"fine_ms\":%.2f,\"people\":[", seq, (long long)t, r.fine_ms);
        for (int i = 0; i < r.count; i++) {
            const kb_person *p = &r.p[i];
            printf("%s{\"id\":%u,\"x\":%.3f,\"z\":%.3f,\"xflags\":%u,\"axis_deg\":%.1f,\"axis_q\":%.2f,\"bbox\":[%u,%u,%u,%u]",
                   i ? "," : "", p->id, p->x, p->z, p->xflags, p->axis_deg, p->axis_q, p->u0, p->v0, p->u1, p->v1);
            for (int k = 0; k < KB_PTS; k++) {
                const kb_xpoint *q = &p->pt[k];
                if (q->conf > 0) printf(",\"%s\":[%.3f,%.3f,%.3f,%.4f,%.4f,%.2f]", PT[k], q->x, q->y, q->z, q->u, q->v, q->conf);
            }
            { double su = 0, sv = 0; for (int o = 0; o < p->ol_n; o++) { su += p->ol_u[o]; sv += p->ol_v[o]; }
              printf(",\"ol_u\":%.1f,\"ol_v\":%.1f", p->ol_n ? su / p->ol_n : 0, p->ol_n ? sv / p->ol_n : 0); }
            printf(",\"height\":%.3f,\"ol_n\":%u,\"top\":%.3f,\"bottom\":%.3f,\"geo\":[", p->height, p->ol_n, p->top, p->bottom);
            for (int g = 0; g < p->geo_n; g++)
                printf("%s[%.3f,%.3f,%.3f,%.3f]", g ? "," : "", p->geo[g][0], p->geo[g][1], p->geo[g][2], p->geo[g][3]);
            printf("]}");
        }
        printf("]}\n");
    }
    free(z); free(idx);
    if (!jsonl) {
        printf("frames %d (seq gaps %u), person-frames %d, mean step %.2f ms (host); seen %%:", frames, gaps, persons,
               frames ? step_sum / frames : 0);
        for (int k = 0; k < KB_PTS; k++) printf(" %s %d", PT[k], persons ? 100 * seen[k] / persons : 0);
        printf("\n");
    }
    return 0;
}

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
        if (frames == 0 && magic == KDR_MAGIC) {
            FILE *rec = argc > 3 && !strcmp(argv[2], "--rec2") ? fopen(argv[3], "wb") : NULL;
            int rc = kdr(f, argc > 2 && !strcmp(argv[2], "--jsonl"), rec);
            if (rec) fclose(rec);
            return rc;
        }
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
