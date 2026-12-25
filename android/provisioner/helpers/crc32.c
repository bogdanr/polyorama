/* crc32 - CRC-32 (IEEE 802.3, reflected) helper for the Polyorama provisioner.
 *
 * Usage:
 *   crc32 <file>            print the 4 CRC bytes as little-endian hex (as stored)
 *   crc32 -n <hexstring>    same, over the bytes given as a hex string
 *
 * Output is the exact 8-hex-digit string that goes into the misc BCAB field,
 * i.e. the little-endian byte order of the 32-bit value.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

static uint32_t crc_table[256];

static void crc_init(void) {
    for (uint32_t i = 0; i < 256; i++) {
        uint32_t c = i;
        for (int k = 0; k < 8; k++)
            c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
        crc_table[i] = c;
    }
}

static uint32_t crc_update(uint32_t crc, const unsigned char *p, size_t n) {
    while (n--) crc = crc_table[(crc ^ *p++) & 0xFF] ^ (crc >> 8);
    return crc;
}

int main(int argc, char **argv) {
    crc_init();
    uint32_t crc = 0xFFFFFFFFu;

    if (argc == 3 && strcmp(argv[1], "-n") == 0) {
        const char *h = argv[2];
        size_t n = strlen(h);
        if (n % 2) { fprintf(stderr, "odd hex length\n"); return 2; }
        unsigned char buf[4096];
        if (n / 2 > sizeof(buf)) { fprintf(stderr, "too long\n"); return 2; }
        for (size_t i = 0; i < n; i += 2) {
            unsigned v;
            if (sscanf(h + i, "%2x", &v) != 1) { fprintf(stderr, "bad hex\n"); return 2; }
            buf[i / 2] = (unsigned char)v;
        }
        crc = crc_update(crc, buf, n / 2);
    } else if (argc == 2) {
        FILE *f = fopen(argv[1], "rb");
        if (!f) { perror(argv[1]); return 2; }
        unsigned char buf[65536];
        size_t r;
        while ((r = fread(buf, 1, sizeof(buf), f)) > 0)
            crc = crc_update(crc, buf, r);
        fclose(f);
    } else {
        fprintf(stderr, "usage: crc32 <file> | crc32 -n <hex>\n");
        return 2;
    }

    crc ^= 0xFFFFFFFFu;
    /* little-endian byte order, which is how the field is stored */
    printf("%02x%02x%02x%02x\n",
           crc & 0xFF, (crc >> 8) & 0xFF, (crc >> 16) & 0xFF, (crc >> 24) & 0xFF);
    return 0;
}
