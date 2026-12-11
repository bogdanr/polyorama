/* Test of ubm.c against the PyTorch references (android/tools/brain/reference.py), on the host
 * (run.sh, plain C) or on a wall (arm.sh, NEON).
 *
 *   ubm_test <ref dir> <packs dir> [runs] [threads, e.g. 1,2,4] [pack filter, e.g. tiny]
 *
 * For each pack (ubm-<size>-<prec>/model.ubm) and each reference case of that size, with 1 thread:
 * max abs error and the worst / mean cosine over the data tokens and the registers. f32 must reach
 * max abs < 1e-3 and cosine > 0.99999; int8 (the pack's own rounding, ~the same on every build) a
 * worst cosine > 0.996 and a mean token cosine > 0.9997 on the real windows (owner, nm000287); exit 1
 * otherwise. Every other thread count must give bit-identical outputs. Then per
 * thread count the time of one 8 s window: mean, p95, CPU time / elapsed, and the stages.
 * Lines starting "TIME" are for scripts. */
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "ubm.h"

static float *readf(const char *dir, const char *name, size_t n) {
    char p[1024];
    snprintf(p, sizeof p, "%s/%s", dir, name);
    FILE *f = fopen(p, "rb");
    if (!f) {
        fprintf(stderr, "cannot open %s\n", p);
        exit(2);
    }
    float *a = malloc(n * 4);
    if (fread(a, 4, n, f) != n) {
        fprintf(stderr, "short %s\n", p);
        exit(2);
    }
    fclose(f);
    return a;
}

typedef struct {
    double max_abs, cos_min, cos_mean;
} cmp;

static cmp compare(const float *a, const float *b, int rows, int d) {
    cmp c = {0, 1, 0};
    for (int r = 0; r < rows; r++) {
        double ab = 0, aa = 0, bb = 0;
        for (int i = 0; i < d; i++) {
            double x = a[r * d + i], y = b[r * d + i];
            ab += x * y;
            aa += x * x;
            bb += y * y;
            if (fabs(x - y) > c.max_abs) c.max_abs = fabs(x - y);
        }
        double cs = ab / (sqrt(aa * bb) + 1e-30);
        if (cs < c.cos_min) c.cos_min = cs;
        c.cos_mean += cs / rows;
    }
    return c;
}

static int cmpd(const void *a, const void *b) {
    double x = *(const double *)a, y = *(const double *)b;
    return x < y ? -1 : x > y;
}

typedef struct {
    char name[128], xf[256], pf[256], size[32], tf[256], rf[256];
    int ns, dim;
} refcase;

int main(int argc, char **argv) {
    const char *ref = argc > 1 ? argv[1] : "/mnt/nvme0n1p6/hy300/brain/ref";
    const char *packs = argc > 2 ? argv[2] : "/mnt/nvme0n1p6/hy300/brain/packs";
    int runs = argc > 3 ? atoi(argv[3]) : 5;
    const char *tlist = argc > 4 ? argv[4] : "1";
    const char *filter = argc > 5 ? argv[5] : "";
    int threads[8], nth = 0;
    for (const char *s = tlist; *s && nth < 8;) {
        threads[nth++] = atoi(s);
        while (*s && *s != ',') s++;
        if (*s == ',') s++;
    }
    refcase cases[64];
    int ncase = 0;
    {
        char idx[1024];
        snprintf(idx, sizeof idx, "%s/index.txt", ref);
        FILE *f = fopen(idx, "r");
        if (!f) {
            fprintf(stderr, "no %s (run android/tools/brain/reference.py)\n", idx);
            return 2;
        }
        refcase c;
        while (ncase < 64 && fscanf(f, "%127s %d %255s %255s %31s %d %255s %255s", c.name, &c.ns, c.xf, c.pf, c.size, &c.dim, c.tf,
                                    c.rf) == 8)
            cases[ncase++] = c;
        fclose(f);
    }
    printf("ubm_test: %s kernels\n", ubm_neon() ? "NEON" : "plain C");
    static const char *sizes[] = {"tiny", "small"}, *precs[] = {"f32", "int8"};
    int fail = 0;
    for (int si = 0; si < 2; si++)
        for (int pi = 0; pi < 2; pi++) {
            char id[64], path[1024], err[256];
            snprintf(id, sizeof id, "ubm-%s-%s", sizes[si], precs[pi]);
            if (*filter && !strstr(id, filter)) continue;
            snprintf(path, sizeof path, "%s/%s/model.ubm", packs, id);
            struct timespec a, b;
            clock_gettime(CLOCK_MONOTONIC, &a);
            ubm *m = ubm_load_file(path, err, sizeof err);
            clock_gettime(CLOCK_MONOTONIC, &b);
            if (!m) {
                fprintf(stderr, "%s: %s\n", path, err);
                fail = 1;
                continue;
            }
            int D = ubm_dim(m), R = ubm_registers(m), f32 = !ubm_int8(m), P = ubm_patch(m);
            printf("== %s: dim %d depth %d heads %d, loaded in %.1f ms\n", id, D, ubm_depth(m), ubm_heads(m),
                   (b.tv_sec - a.tv_sec) * 1e3 + (b.tv_nsec - a.tv_nsec) / 1e6);
            double worst_cos = 1, worst_abs = 0, worst_real = 1;
            int bench = -1, same = 1;
            for (int ci = 0; ci < ncase; ci++) {
                refcase *c = &cases[ci];
                if (strcmp(c->size, sizes[si])) continue;
                if (c->dim != D) {
                    fprintf(stderr, "%s: dim %d != %d\n", c->name, c->dim, D);
                    fail = 1;
                    continue;
                }
                int nt = UBM_CHANNELS * c->ns / P;
                float *x = readf(ref, c->xf, (size_t)UBM_CHANNELS * c->ns), *pos = readf(ref, c->pf, 12);
                float *rt = readf(ref, c->tf, (size_t)nt * D), *rr = readf(ref, c->rf, (size_t)R * D);
                float *ot = malloc((size_t)nt * D * 4), *orr = malloc((size_t)R * D * 4);
                float *ot2 = malloc((size_t)nt * D * 4), *orr2 = malloc((size_t)R * D * 4);
                ubm_set_threads(m, 1);
                if (ubm_encode(m, x, c->ns, pos, ot, orr)) {
                    fprintf(stderr, "%s: encode failed\n", c->name);
                    fail = 1;
                    continue;
                }
                for (int k = 0; k < nth; k++) {
                    if (threads[k] <= 1) continue;
                    ubm_set_threads(m, threads[k]);
                    ubm_encode(m, x, c->ns, pos, ot2, orr2);
                    if (memcmp(ot, ot2, (size_t)nt * D * 4) || memcmp(orr, orr2, (size_t)R * D * 4)) {
                        printf("   %s: %d threads differ from 1 thread\n", c->name, threads[k]);
                        same = 0;
                        fail = 1;
                    }
                }
                cmp ct = compare(ot, rt, nt, D), cr = compare(orr, rr, R, D);
                printf("   %-14s T=%2d tokens max|d| %.2e cos min %.7f mean %.7f | registers max|d| %.2e cos min %.7f\n", c->name,
                       nt / UBM_CHANNELS, ct.max_abs, ct.cos_min, ct.cos_mean, cr.max_abs, cr.cos_min);
                double cmin = ct.cos_min < cr.cos_min ? ct.cos_min : cr.cos_min, amax = ct.max_abs > cr.max_abs ? ct.max_abs : cr.max_abs;
                if (cmin < worst_cos) worst_cos = cmin;
                if (amax > worst_abs) worst_abs = amax;
                if ((!strcmp(c->name, "owner") || !strcmp(c->name, "nm000287")) && ct.cos_mean < worst_real) worst_real = ct.cos_mean;
                if (c->ns == ubm_max_samples(m) && !strcmp(c->name, "noise")) bench = ci;
                free(x);
                free(pos);
                free(rt);
                free(rr);
                free(ot);
                free(orr);
                free(ot2);
                free(orr2);
            }
            int ok = f32 ? worst_abs < 1e-3 && worst_cos > 0.99999 : worst_cos > 0.996 && worst_real > 0.9997;
            if (!ok) fail = 1;
            printf("   worst: max|d| %.2e, cosine %.7f (real windows: mean token cosine %.7f)%s %s\n", worst_abs, worst_cos, worst_real,
                   same ? "" : " THREADS DIFFER",
                   ok ? "(ok)" : f32 ? "(FAIL: f32 needs max|d| < 1e-3, cosine > 0.99999)" : "(FAIL: int8 needs > 0.996, real-window mean > 0.9997)");
            printf("ACC %s worst_abs %.3e worst_cos %.7f real_mean %.7f threads_identical %d\n", id, worst_abs, worst_cos, worst_real,
                   same);
            if (bench >= 0 && runs > 0) {
                refcase *c = &cases[bench];
                float *x = readf(ref, c->xf, (size_t)UBM_CHANNELS * c->ns), *pos = readf(ref, c->pf, 12);
                float *ot = malloc((size_t)UBM_CHANNELS * 16 * D * 4), *orr = malloc((size_t)R * D * 4);
                double *ms = malloc(sizeof(double) * (size_t)runs);
                for (int k = 0; k < nth; k++) {
                    int n = ubm_set_threads(m, threads[k]);
                    ubm_encode(m, x, c->ns, pos, ot, orr); /* warm */
                    double sum = 0, cpu = 0, st[UBM_STAGES] = {0};
                    for (int r = 0; r < runs; r++) {
                        double e, cp, s[UBM_STAGES];
                        ubm_encode(m, x, c->ns, pos, ot, orr);
                        ubm_last_stats(m, &e, &cp, s);
                        ms[r] = e;
                        sum += e;
                        cpu += cp;
                        for (int q = 0; q < UBM_STAGES; q++) st[q] += s[q] / runs;
                    }
                    qsort(ms, (size_t)runs, sizeof(double), cmpd);
                    double mean = sum / runs, p95 = ms[(int)ceil(0.95 * runs) - 1];
                    printf("   %d thread%s: mean %.1f ms, p95 %.1f, min %.1f, max %.1f; CPU %.0f %% of elapsed |", n, n > 1 ? "s" : "",
                           mean, p95, ms[0], ms[runs - 1], 100 * cpu / sum);
                    for (int q = 0; q < UBM_STAGES; q++) printf(" %s %.1f", ubm_stage_name(q), st[q]);
                    printf("\nTIME %s threads %d runs %d mean %.2f p95 %.2f min %.2f max %.2f cpu_pct %.1f\n", id, n, runs, mean, p95, ms[0],
                           ms[runs - 1], 100 * cpu / sum);
                }
                free(ms);
                free(ot);
                free(orr);
                free(x);
                free(pos);
            }
            ubm_free(m);
        }
    printf(fail ? "FAIL\n" : "ok\n");
    return fail;
}
