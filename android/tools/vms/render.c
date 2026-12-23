/* Plays what SongRender.kt wrote down through the walls' own sound engine, faster than it sounds (tools/vms/songs.py).
 *   render <events.tsv> <out.s16> [bus to hear alone: 4 drums, 5 bass, 6 sampler] */
#include "pse.h"
#include "amy.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(int argc, char **argv) {
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE;
    if (pse_start(&c)) { fprintf(stderr, "%s\n", pse_last_error()); return 2; }
    FILE *in = fopen(argv[1], "r"), *out = fopen(argv[2], "wb");
    int solo = argc > 3 ? atoi(argv[3]) : 0;
    static char line[1 << 16];
    static int16_t buf[128 * 2];
    double loudest = 0, sum = 0; long blocks = 0;
    int more = fgets(line, sizeof line, in) != NULL;
    long tail = -1;
    while (more || tail > 0) {
        uint64_t now = pse_clock_ms();
        while (more) {
            char *w = strchr(line, '\t');
            uint64_t at = strtoull(line, NULL, 10);
            if (at > now + 20) break;
            *w++ = 0; w[strcspn(w, "\n")] = 0;
            if (!strncmp(w, "LOAD ", 5)) {
                int preset, frames, ch, rate, loop, n = 0;
                sscanf(w, "LOAD %d %d %d %d %d %n", &preset, &frames, &ch, &rate, &loop, &n);
                int16_t *pcm = malloc((size_t)frames * ch * 2);
                FILE *f = fopen(w + n, "rb"); if (!f || fread(pcm, 2, (size_t)frames * ch, f) != (size_t)frames * ch) { fprintf(stderr, "no %s\n", w + n); return 2; }
                fclose(f);
                if (pse_sample_load(preset, pcm, frames, ch, rate, 60, 0, loop)) { fprintf(stderr, "sample %d refused\n", preset); return 2; }
                free(pcm);
            } else if (!strcmp(w, "#end")) { tail = 48000 * 2 / 128; }
            else {
                /* (as the app does: a long message in pieces is the caller's business; AMY takes them whole) */
                if (pse_send_at(at, w)) { fprintf(stderr, "queue full: %s\n", w); return 2; }
                if (solo && strchr(w, 'V') && w[0] == 'y') for (int b = 4; b < 8; b++) if (b != solo && !(solo == 4 && b == 7)) { char z[16]; snprintf(z, sizeof z, "y%dV0Z", b); pse_send_at(at, z); }
            }
            more = fgets(line, sizeof line, in) != NULL;
        }
        pse_render(buf, 128); fwrite(buf, 4, 128, out); blocks++;
        if (!more) tail--;
    }
    pse_stats_t s; pse_stats(&s);
    printf("%.1f s, load %.1f %% of a core here, worst block %.0f %%, drops %u\n", blocks * 128 / 48000.0, s.render_load_avg * 100, s.render_load_max * 100, s.queue_drops);
    (void)loudest; (void)sum;
    return 0;
}
