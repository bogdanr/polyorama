/* Replays a kaudrec.sh recording (KAR1, 4 mics int16) through kaudio + aubio onsets, exactly as on
 * the unit (plan kinect-sound 0.4/1.3), and prints the events.
 *   run.sh audio-replay <file.kar> [--quiet|--trace]   (--quiet: only the summary; --trace: also the
 *   voice detector inputs every 64 ms; KA_MIC_X=x0,x1,x2,x3 overrides the mic geometry) */
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "afx.h"
#include "kaudio.h"

static const double MIC_X[4] = { -0.113, 0.036, 0.076, 0.113 };
static const char *KIND[] = { "?", "onset", "clap", "voice_start", "voice", "voice_end" };

int main(int argc, char **argv) {
    if (argc < 2) { fprintf(stderr, "usage: %s <file.kar> [--quiet]\n", argv[0]); return 2; }
    int quiet = argc > 2 && !strcmp(argv[2], "--quiet");
    int trace = argc > 2 && !strcmp(argv[2], "--trace"); /* VAD inputs every 4 hops (64 ms) */
    FILE *f = fopen(argv[1], "rb");
    if (!f) { perror(argv[1]); return 1; }
    uint8_t h[16];
    if (fread(h, 1, 16, f) != 16 || memcmp(h, "KAR1", 4)) { fprintf(stderr, "not a KAR1 file\n"); return 1; }
    uint32_t rate, ch, n;
    memcpy(&rate, h + 4, 4); memcpy(&ch, h + 8, 4); memcpy(&n, h + 12, 4);
    if (ch != 4) { fprintf(stderr, "expected 4 channels, got %u\n", ch); return 1; }
    int16_t *raw = malloc((size_t)n * 4 * sizeof(int16_t));
    if (!raw || fread(raw, sizeof(int16_t) * 4, n, f) != n) { fprintf(stderr, "short file\n"); return 1; }
    fclose(f);
    printf("%s: %u Hz, %u samples (%.1f s)\n", argv[1], rate, n, n / (double)rate);

    double mx[4];
    memcpy(mx, MIC_X, sizeof mx);
    const char *ov = getenv("KA_MIC_X");  /* geometry experiments: "x0,x1,x2,x3" in metres */
    if (ov && sscanf(ov, "%lf,%lf,%lf,%lf", &mx[0], &mx[1], &mx[2], &mx[3]) != 4) { fprintf(stderr, "bad KA_MIC_X\n"); return 2; }
    ka_t *k = ka_new((int)rate, mx);
    afx_t *a = afx_new((int)rate, 256, 1024, AFX_ONSET, NULL, 0, -70);
    enum { BLK = 256 };
    float b[4][BLK], mono[4096];
    const float *m[4] = { b[0], b[1], b[2], b[3] };
    int cnt[6] = { 0 };
    int64_t vstart = -1, vtotal = 0;
    int vsrc = 0;
    for (uint32_t off = 0; off < n; off += BLK) {
        int len = n - off < BLK ? (int)(n - off) : BLK;
        for (int i = 0; i < len; i++)
            for (int c = 0; c < 4; c++) b[c][i] = raw[(off + i) * 4 + c] / 32768.0f;
        ka_push_f(k, m, len);
        if (trace && (off / BLK) % 4 == 3) {
            ka_state s;
            ka_get_state(k, &s);
            printf("%7.3f s  band %6.1f over %5.1f  flat %.2f  voiced %d recent %d sd %4.1f dips %d/%d%s\n",
                   s.pos / (double)rate, s.band_db, s.band_db - s.floor_band_db, s.flatness, s.vad_voiced,
                   s.vad_recent, s.vad_sd, s.vad_dips, s.vad_ldips, s.voice ? "  VOICE" : "");
        }
        int64_t st;
        int got;
        while ((got = ka_pull_mono(k, mono, 4096, &st)) > 0) {
            afx_event ev[16];
            int ne = afx_process(a, mono, got, ev, 16);
            for (int i = 0; i < ne; i++) if (ev[i].kind == AFX_EV_ONSET) ka_onset(k, ev[i].pos, ev[i].a);
        }
        ka_event ev[16];
        int ne;
        while ((ne = ka_events(k, ev, 16)) > 0) {
            for (int i = 0; i < ne; i++) {
                int kd = ev[i].kind >= 1 && ev[i].kind <= 5 ? ev[i].kind : 0;
                cnt[kd]++;
                if (kd == 3) vstart = ev[i].pos;
                if (kd == 5 && vstart >= 0) { vtotal += ev[i].pos - vstart; vstart = -1; }
                if (kd == 4 && (ev[i].flags & 4)) vsrc++;
                if (trace && kd == 4)
                    printf("%7.3f s voice       az %6.1f coh %.2f score %.2f%s%s\n", ev[i].pos / (double)rate, ev[i].az_deg,
                           ev[i].coherence, ev[i].score, ev[i].flags & 2 ? " no_dir" : "", ev[i].flags & 4 ? " source" : "");
                if (quiet || kd == 4) continue; /* periodic voice updates only in the summary */
                printf("%7.3f s %-11s level %6.1f peak %6.1f +%5.1f rise %5.1f dB  az %6.1f coh %.2f score %.2f  att %.1f dec %.1f ms flat %.2f%s%s\n",
                       ev[i].pos / (double)rate, KIND[kd], ev[i].level_db, ev[i].peak_dbfs, ev[i].above_floor_db, ev[i].rise_db,
                       ev[i].az_deg, ev[i].coherence, ev[i].score, ev[i].attack_ms, ev[i].decay_ms, ev[i].flatness,
                       ev[i].flags & 1 ? " clipped" : "", ev[i].flags & 2 ? " no_dir" : "");
            }
        }
    }
    ka_state s;
    ka_get_state(k, &s);
    if (vstart >= 0) vtotal += s.pos - vstart;
    printf("summary: clap %d onset %d voice_start %d voice %d voice_end %d voice_s %.1f voice_src %d | floor %.1f dB, onsets in %d rejected %d\n",
           cnt[2], cnt[1], cnt[3], cnt[4], cnt[5], vtotal / (double)rate, vsrc, s.floor_db, (int)s.onsets_in, (int)s.onsets_rejected);
    afx_free(a);
    ka_free(k);
    free(raw);
    return 0;
}
