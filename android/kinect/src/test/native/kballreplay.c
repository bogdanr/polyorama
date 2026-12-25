/*
 * A raw depth recording (KDR1, POST /api/kinect/depth-record) through the ball finder, frame by frame as on the wall:
 *   run.sh ball <file.kdr>   "t_ms;u,v,mm,pixels;..." per frame on stdout (u, v in 640x480 pixels), pitch on stderr
 * core/src/test/resources/kinect/ball-*.txt were made with it.
 */
#include "../../main/cpp/kball.h"
#include "../../main/cpp/kbody.h"
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <zlib.h>

typedef struct { uint32_t seq, zl; int64_t t; long off; } fidx;
static int cmp(const void *a, const void *b) {
    uint32_t x = ((const fidx *)a)->seq, y = ((const fidx *)b)->seq;
    return x < y ? -1 : x > y;
}

int main(int argc, char **argv) {
    FILE *f = argc > 1 ? fopen(argv[1], "rb") : NULL;
    uint32_t m = 0, ver, has_bg;
    float pf[3];
    static uint16_t lut[2048], grid[KB_N];
    static uint8_t packed[KB_DEPTH_PACKED_BYTES + KB_PAD];
    if (!f || fread(&m, 4, 1, f) != 1 || m != 0x3152444bu || fread(&ver, 4, 1, f) != 1 || fread(pf, 4, 3, f) != 3 ||
        fread(lut, 2, 2048, f) != 2048 || fread(&has_bg, 4, 1, f) != 1 || fread(grid, 2, KB_N, f) != KB_N) {
        fprintf(stderr, "not a KDR1 file\n");
        return 1;
    }
    kb_set_lut(lut, 2048);
    uLongf cap = compressBound(KB_DEPTH_PACKED_BYTES);
    uint8_t *z = malloc(cap);
    fidx *ix = NULL;
    int n = 0, c = 0;
    for (;;) {
        fidx e;
        if (fread(&m, 4, 1, f) != 1 || m != 0x3146444bu || fread(&e.seq, 4, 1, f) != 1 || fread(&e.t, 8, 1, f) != 1 ||
            fread(&e.zl, 4, 1, f) != 1 || e.zl > cap) break;
        e.off = ftell(f);
        if (fseek(f, e.zl, SEEK_CUR)) break;
        if (n == c) { c = c ? c * 2 : 1024; ix = realloc(ix, c * sizeof *ix); }
        ix[n++] = e;
    }
    qsort(ix, n, sizeof *ix, cmp);
    double ms = 0;
    int found = 0;
    for (int k = 0; k < n; k++) {
        fseek(f, ix[k].off, SEEK_SET);
        uLongf len = KB_DEPTH_PACKED_BYTES;
        if (fread(z, 1, ix[k].zl, f) != ix[k].zl || uncompress(packed, &len, z, ix[k].zl) != Z_OK) continue;
        kb_ball b[KBALL_MAX];
        struct timespec a, e;
        clock_gettime(CLOCK_MONOTONIC, &a);
        int nb = kball_step(packed, b);
        clock_gettime(CLOCK_MONOTONIC, &e);
        ms += (e.tv_sec - a.tv_sec) * 1e3 + (e.tv_nsec - a.tv_nsec) / 1e6;
        printf("%lld", (long long)(ix[k].t - ix[0].t));
        for (int i = 0; i < nb; i++) printf(";%.1f,%.1f,%.0f,%d", b[i].u, b[i].v, b[i].d * 1000, b[i].n);
        printf("\n");
        found += nb;
    }
    fprintf(stderr, "pitch %.2f roll %.2f mount %.3f, %d frames, %.2f candidates a frame, %.2f ms a frame here\n",
            pf[0], pf[2], pf[1], n, n ? (double)found / n : 0, n ? ms / n : 0);
    return 0;
}
