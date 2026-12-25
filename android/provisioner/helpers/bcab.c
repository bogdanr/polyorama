/*
 * bcab - read/patch the Allwinner A/B slot metadata block (BCAB) inside a
 * misc partition image.
 *
 * Layout, verified against a live dump on HY300 (sun50iw12p1) and HY450
 * (sun50iw15p1):
 *
 *   off  size  field
 *   0    4     unknown prefix (0x62 0x00 0x00 0x00 on both units; preserved)
 *   4    4     magic "BCAB"
 *   8    1     version (1)
 *   9    1     nb_slot (2)
 *   10   2     reserved
 *   12   2*nb  slot_info[]: byte0 = priority:4 | tries:3 | successful:1
 *                           byte1 = verity_corrupted:1
 *   ..   8     reserved
 *   28   4     crc32 (LE32, zlib/IEEE over bytes 0..27)
 *
 * The 28-byte body (prefix included) is what the CRC covers, so the struct
 * base is 4 bytes *before* the magic.  In a full misc image the block sits at
 * 0x800 (prefix) / 0x804 (magic); in a single-sector dump it is at 0 / 4.
 *
 * usage:
 *   bcab <misc.img> show
 *   bcab <misc.img> set-active <a|b>
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

#define BCAB_BODY 28u

static uint32_t crc_table[256];
static int crc_ready;

static void crc_init(void) {
    for (uint32_t i = 0; i < 256; i++) {
        uint32_t c = i;
        for (int k = 0; k < 8; k++)
            c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
        crc_table[i] = c;
    }
    crc_ready = 1;
}

static uint32_t crc32_buf(const uint8_t *p, size_t n) {
    if (!crc_ready) crc_init();
    uint32_t c = 0xFFFFFFFFu;
    for (size_t i = 0; i < n; i++)
        c = crc_table[(c ^ p[i]) & 0xFF] ^ (c >> 8);
    return c ^ 0xFFFFFFFFu;
}

/* Return the offset of the "BCAB" magic, or -1. */
static long find_magic(const uint8_t *d, size_t n) {
    for (size_t i = 4; i + 4 <= n; i++)
        if (d[i] == 'B' && d[i+1] == 'C' && d[i+2] == 'A' && d[i+3] == 'B')
            return (long)i;
    return -1;
}

static unsigned nb_slots(const uint8_t *d, size_t base) {
    unsigned nb = d[base + 9];
    return (nb == 0 || nb > 4) ? 2u : nb;
}

static void dump_slots(const uint8_t *d, size_t base) {
    unsigned nb = nb_slots(d, base);
    printf("version=%u nb_slot=%u\n", d[base + 8], nb);
    for (unsigned s = 0; s < nb; s++) {
        uint8_t b0 = d[base + 12 + s * 2];
        uint8_t b1 = d[base + 13 + s * 2];
        printf("slot%u priority=%u tries=%u successful=%u verity=%u\n",
               s, b0 & 0xF, (b0 >> 4) & 0x7, (b0 >> 7) & 1, b1 & 1);
    }
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <misc.img> show|set-active <a|b>\n", argv[0]);
        return 2;
    }
    const char *path = argv[1];
    const char *cmd = argv[2];

    FILE *f = fopen(path, "r+b");
    if (!f) { perror(path); return 1; }
    if (fseek(f, 0, SEEK_END) != 0) { perror("seek"); fclose(f); return 1; }
    long sz = ftell(f);
    if (sz <= 0) { fprintf(stderr, "empty file\n"); fclose(f); return 1; }
    rewind(f);

    uint8_t *d = malloc((size_t)sz);
    if (!d) { fprintf(stderr, "oom\n"); fclose(f); return 1; }
    if (fread(d, 1, (size_t)sz, f) != (size_t)sz) {
        fprintf(stderr, "short read\n"); free(d); fclose(f); return 1;
    }

    long magic = find_magic(d, (size_t)sz);
    if (magic < 0) { fprintf(stderr, "no BCAB magic in %s\n", path); free(d); fclose(f); return 1; }
    size_t base = (size_t)magic - 4;          /* start of the CRC-covered body */
    if (base + BCAB_BODY + 4 > (size_t)sz) {
        fprintf(stderr, "truncated BCAB\n"); free(d); fclose(f); return 1;
    }

    if (strcmp(cmd, "show") == 0) {
        printf("BCAB magic at 0x%lx, struct at 0x%zx\n", magic, base);
        dump_slots(d, base);
        uint32_t stored = (uint32_t)d[base+28] | ((uint32_t)d[base+29] << 8) |
                          ((uint32_t)d[base+30] << 16) | ((uint32_t)d[base+31] << 24);
        uint32_t calc = crc32_buf(d + base, BCAB_BODY);
        printf("crc stored=0x%08x calc=0x%08x %s\n", stored, calc,
               stored == calc ? "OK" : "BAD");
        free(d); fclose(f);
        return stored == calc ? 0 : 3;
    }

    if (strcmp(cmd, "set-active") == 0) {
        if (argc < 4) { fprintf(stderr, "set-active needs a|b\n"); free(d); fclose(f); return 2; }
        int target = (argv[3][0] == 'a' || argv[3][0] == 'A') ? 0 :
                     (argv[3][0] == 'b' || argv[3][0] == 'B') ? 1 : -1;
        if (target < 0) { fprintf(stderr, "slot must be a or b\n"); free(d); fclose(f); return 2; }
        unsigned nb = nb_slots(d, base);
        if ((unsigned)target >= nb) { fprintf(stderr, "slot %d beyond nb_slot %u\n", target, nb); free(d); fclose(f); return 2; }

        for (unsigned s = 0; s < nb; s++) {
            uint8_t b0 = ((int)s == target)
                ? (uint8_t)(15 | (7 << 4) | (0 << 7))   /* pri 15, 7 tries, not yet successful */
                : (uint8_t)(14 | (0 << 4) | (1 << 7));  /* pri 14, no tries, successful */
            d[base + 12 + s * 2] = b0;
            d[base + 13 + s * 2] = 0;
        }
        uint32_t crc = crc32_buf(d + base, BCAB_BODY);
        d[base+28] = (uint8_t)(crc & 0xFF);
        d[base+29] = (uint8_t)((crc >> 8) & 0xFF);
        d[base+30] = (uint8_t)((crc >> 16) & 0xFF);
        d[base+31] = (uint8_t)((crc >> 24) & 0xFF);

        if (fseek(f, 0, SEEK_SET) != 0 || fwrite(d, 1, (size_t)sz, f) != (size_t)sz) {
            perror("write"); free(d); fclose(f); return 1;
        }
        fflush(f);
        fclose(f);
        printf("BCAB struct at 0x%zx, active slot %c, crc 0x%08x\n", base, argv[3][0], crc);
        dump_slots(d, base);
        free(d);
        return 0;
    }

    fprintf(stderr, "unknown command %s\n", cmd);
    free(d); fclose(f);
    return 2;
}
