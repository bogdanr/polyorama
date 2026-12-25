/*
 * rawio - 64-bit-offset raw block read/write helper for the Polyorama
 * Provisioner.
 *
 * busybox dd on these units overflows a 32-bit signed offset when the
 * target sector is past 2 GiB (misc lives at ~2.45 GiB), so it writes the
 * data but exits 1 with "Invalid argument". This tool uses off_t and
 * reports the real result.
 *
 * usage:
 *   rawio read   <dev> <sector> <count> <outfile>
 *   rawio write  <dev> <sector> <count> <infile>
 *   rawio crc32  <hexstring>
 *   rawio envset <dev> <sector> <key> <value>
 *   rawio lplist <dev> <sector> <count>
 *   rawio lpslot <dev> <sector> <count> <_a|_b>
 *
 * envset edits an Allwinner u-boot env partition: 4-byte LE CRC32 followed
 * by NUL-separated key=value entries, one 128 KiB copy per 256 KiB
 * partition (the second copy is updated too when it fits). On HY300 the
 * boot slot comes from this env (slot_suffix), not from misc.
 *
 * lplist prints the logical partition names of metadata slot 0 of an Android
 * `super` partition (LP metadata), one per line.
 *
 * lpslot exits 0 only if metadata slot N (N = 0 for _a, 1 for _b, which is
 * what fs_mgr does) holds a `system<suffix>` partition with at least one
 * extent. A slot with no system cannot boot: first-stage init has nothing to
 * mount. Note that this is a *necessary* condition, not a sufficient one.
 *
 * exit: 0 ok, 1 usage, 2 open/seek/read/write error, 3 short read,
 *       4 env too large, 5 no LP metadata, 6 slot has no bootable system
 */
/*
 * MUST be built with -D_FILE_OFFSET_BITS=64. On 32-bit ARM (armeabi-v7a) the
 * default off_t is 32-bit, so every lseek past 2 GiB fails with EINVAL and
 * `rawio read/write` on misc (~2.47 GiB) returns "seek failed". The flag makes
 * off_t 64-bit and redirects lseek -> lseek64. Build:
 *   "$CC" -O2 -static -D_FILE_OFFSET_BITS=64 -o rawio rawio.c
 */
#ifndef _FILE_OFFSET_BITS
#error "build rawio with -D_FILE_OFFSET_BITS=64 (32-bit off_t cannot seek past 2 GiB)"
#elif _FILE_OFFSET_BITS != 64
#error "build rawio with -D_FILE_OFFSET_BITS=64"
#endif

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/types.h>

#define SECTOR 512

static int parse_u64(const char *s, unsigned long long *out)
{
    char *end = NULL;
    unsigned long long v;
    if (!s || !*s) return -1;
    errno = 0;
    v = strtoull(s, &end, 10);
    if (errno || !end || *end) return -1;
    *out = v;
    return 0;
}

static int do_read(const char *dev, unsigned long long sector,
                   unsigned long long count, const char *out)
{
    int fd, ofd;
    unsigned long long left = count * SECTOR;
    char buf[65536];
    off_t off = (off_t)(sector * SECTOR);

    fd = open(dev, O_RDONLY);
    if (fd < 0) { fprintf(stderr, "rawio: open %s: %s\n", dev, strerror(errno)); return 2; }
    if (lseek(fd, off, SEEK_SET) != off) {
        fprintf(stderr, "rawio: seek %s to %lld: %s\n", dev, (long long)off, strerror(errno));
        close(fd); return 2;
    }
    ofd = open(out, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (ofd < 0) { fprintf(stderr, "rawio: open %s: %s\n", out, strerror(errno)); close(fd); return 2; }

    while (left > 0) {
        size_t want = left > sizeof(buf) ? sizeof(buf) : (size_t)left;
        ssize_t n = read(fd, buf, want);
        if (n < 0) {
            fprintf(stderr, "rawio: read %s: %s\n", dev, strerror(errno));
            close(fd); close(ofd); return 2;
        }
        if (n == 0) {
            fprintf(stderr, "rawio: short read on %s (%llu bytes left)\n", dev, left);
            close(fd); close(ofd); return 3;
        }
        if (write(ofd, buf, (size_t)n) != n) {
            fprintf(stderr, "rawio: write %s: %s\n", out, strerror(errno));
            close(fd); close(ofd); return 2;
        }
        left -= (unsigned long long)n;
    }
    close(fd);
    if (close(ofd) != 0) { fprintf(stderr, "rawio: close %s: %s\n", out, strerror(errno)); return 2; }
    return 0;
}

static int do_write(const char *dev, unsigned long long sector,
                    unsigned long long count, const char *in)
{
    int fd, ifd;
    unsigned long long left = count * SECTOR;
    char buf[65536];
    off_t off = (off_t)(sector * SECTOR);

    ifd = open(in, O_RDONLY);
    if (ifd < 0) { fprintf(stderr, "rawio: open %s: %s\n", in, strerror(errno)); return 2; }
    fd = open(dev, O_WRONLY);
    if (fd < 0) { fprintf(stderr, "rawio: open %s: %s\n", dev, strerror(errno)); close(ifd); return 2; }
    if (lseek(fd, off, SEEK_SET) != off) {
        fprintf(stderr, "rawio: seek %s to %lld: %s\n", dev, (long long)off, strerror(errno));
        close(fd); close(ifd); return 2;
    }

    while (left > 0) {
        size_t want = left > sizeof(buf) ? sizeof(buf) : (size_t)left;
        ssize_t n = read(ifd, buf, want);
        if (n < 0) {
            fprintf(stderr, "rawio: read %s: %s\n", in, strerror(errno));
            close(fd); close(ifd); return 2;
        }
        if (n == 0) {
            fprintf(stderr, "rawio: short input %s (%llu bytes left)\n", in, left);
            close(fd); close(ifd); return 3;
        }
        if (write(fd, buf, (size_t)n) != n) {
            fprintf(stderr, "rawio: write %s: %s\n", dev, strerror(errno));
            close(fd); close(ifd); return 2;
        }
        left -= (unsigned long long)n;
    }
    if (fsync(fd) != 0) {
        fprintf(stderr, "rawio: fsync %s: %s\n", dev, strerror(errno));
        close(fd); close(ifd); return 2;
    }
    close(fd);
    close(ifd);
    return 0;
}

/* CRC-32 (IEEE, reflected) over a hex string; prints 8 lowercase hex chars. */
static int do_crc32(const char *hex)
{
    static unsigned int tab[256];
    static int init = 0;
    unsigned int crc = 0xffffffffu;
    const char *p;

    if (!init) {
        for (unsigned int i = 0; i < 256; i++) {
            unsigned int c = i;
            for (int k = 0; k < 8; k++)
                c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
            tab[i] = c;
        }
        init = 1;
    }
    for (p = hex; p[0] && p[1]; p += 2) {
        int hi, lo;
        char a = p[0], b = p[1];
        hi = (a >= '0' && a <= '9') ? a - '0' : (a | 0x20) - 'a' + 10;
        lo = (b >= '0' && b <= '9') ? b - '0' : (b | 0x20) - 'a' + 10;
        if (hi < 0 || hi > 15 || lo < 0 || lo > 15) return 1;
        crc = tab[(crc ^ (unsigned int)((hi << 4) | lo)) & 0xff] ^ (crc >> 8);
    }
    crc ^= 0xffffffffu;
    printf("%08x\n", crc);
    return 0;
}

/* ---- Allwinner u-boot env ------------------------------------------- */

#define ENV_COPY   0x20000u   /* one copy: 128 KiB */
#define ENV_BODY   (ENV_COPY - 4u)
#define ENV_MAXENT 8192

static unsigned int crc_table[256];
static int crc_ready = 0;

static void crc_init(void)
{
    if (crc_ready) return;
    for (unsigned int i = 0; i < 256; i++) {
        unsigned int c = i;
        for (int k = 0; k < 8; k++)
            c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
        crc_table[i] = c;
    }
    crc_ready = 1;
}

static unsigned int crc32_buf(const unsigned char *p, size_t n)
{
    unsigned int crc = 0xffffffffu;
    crc_init();
    for (size_t i = 0; i < n; i++)
        crc = crc_table[(crc ^ p[i]) & 0xff] ^ (crc >> 8);
    return crc ^ 0xffffffffu;
}

/*
 * envset <dev> <sector> <key> <value>
 *
 * Reads one 128 KiB env copy at <sector>, replaces (or appends) key=value,
 * rewrites the 4-byte LE CRC32 and writes the copy back. The partition is
 * 256 KiB with the second half unused, so only the first copy is touched.
 */
static int do_envset(const char *dev, unsigned long long sector,
                     const char *key, const char *value)
{
    unsigned char *buf;
    size_t keylen = strlen(key);
    off_t off = (off_t)(sector * SECTOR);
    int fd;
    size_t used = 0, pos = 0;
    char *newent;
    size_t newlen;
    int replaced = 0;

    if (keylen == 0 || strchr(key, '=') || strchr(key, '\0') == key) {
        fprintf(stderr, "rawio: bad env key\n");
        return 1;
    }
    buf = calloc(1, ENV_COPY);
    if (!buf) { fprintf(stderr, "rawio: out of memory\n"); return 2; }

    fd = open(dev, O_RDWR);
    if (fd < 0) { fprintf(stderr, "rawio: open %s: %s\n", dev, strerror(errno)); free(buf); return 2; }
    if (lseek(fd, off, SEEK_SET) != off) {
        fprintf(stderr, "rawio: seek %s to %lld: %s\n", dev, (long long)off, strerror(errno));
        close(fd); free(buf); return 2;
    }
    {
        size_t got = 0;
        while (got < ENV_COPY) {
            ssize_t n = read(fd, buf + got, ENV_COPY - got);
            if (n < 0) { fprintf(stderr, "rawio: read %s: %s\n", dev, strerror(errno)); close(fd); free(buf); return 2; }
            if (n == 0) break;
            got += (size_t)n;
        }
        if (got != ENV_COPY) {
            fprintf(stderr, "rawio: short read on %s env (%zu of %u)\n", dev, got, ENV_COPY);
            close(fd); free(buf); return 3;
        }
    }

    /* body = buf[4 .. ENV_COPY); entries are NUL separated */
    newlen = keylen + 1 + strlen(value);
    newent = malloc(newlen + 1);
    if (!newent) { close(fd); free(buf); return 2; }
    memcpy(newent, key, keylen);
    newent[keylen] = '=';
    memcpy(newent + keylen + 1, value, strlen(value) + 1);
    newlen += 1;   /* trailing NUL */

    /* walk entries, copy into a scratch body */
    {
        unsigned char *out = calloc(1, ENV_COPY);
        if (!out) { close(fd); free(buf); free(newent); return 2; }
        /* the used region ends at the last non-zero byte; the body may start
           with empty entries (the stock Allwinner env does: byte 4 is NUL), so
           walk to that point and *keep* the empties: dropping one shifts the
           whole body and the layout stops matching what the vendor u-boot and
           envtool.py produce. */
        {
            size_t end = ENV_COPY;
            while (end > 4 && buf[end - 1] == 0) end--;
            pos = 4;
            while (pos < end) {
            size_t len = strnlen((const char *)buf + pos, end - pos);
            if (len == 0) { out[used++] = 0; pos++; continue; }    /* empty entry: keep it */
            if (len > ENV_MAXENT) break;
            if (!replaced && len > keylen && buf[pos + keylen] == '=' &&
                memcmp(buf + pos, key, keylen) == 0) {
                /* newent is NUL terminated and newlen includes that NUL */
                memcpy(out + used, newent, newlen);
                used += newlen;
                replaced = 1;
            } else {
                /* keep the entry's own NUL separator */
                memcpy(out + used, buf + pos, len + 1);
                used += len + 1;
            }
            pos += len + 1;
        }
        if (!replaced) {
            memcpy(out + used, newent, newlen);
            used += newlen;
        }
        if (used + 1 > ENV_BODY) {
            fprintf(stderr, "rawio: env too large (%zu bytes)\n", used);
            close(fd); free(buf); free(out); free(newent); return 4;
        }
        /* rebuild the copy: CRC then body, zero padded */
        memset(buf, 0, ENV_COPY);
        memcpy(buf + 4, out, used);
        {
            unsigned int crc = crc32_buf(buf + 4, ENV_BODY);
            buf[0] = (unsigned char)(crc & 0xff);
            buf[1] = (unsigned char)((crc >> 8) & 0xff);
            buf[2] = (unsigned char)((crc >> 16) & 0xff);
            buf[3] = (unsigned char)((crc >> 24) & 0xff);
        }
        free(out);
    }
    free(newent);
    }

    if (lseek(fd, off, SEEK_SET) != off) {
        fprintf(stderr, "rawio: seek %s to %lld: %s\n", dev, (long long)off, strerror(errno));
        close(fd); free(buf); return 2;
    }
    {
        size_t put = 0;
        while (put < ENV_COPY) {
            ssize_t n = write(fd, buf + put, ENV_COPY - put);
            if (n <= 0) { fprintf(stderr, "rawio: write %s: %s\n", dev, strerror(errno)); close(fd); free(buf); return 2; }
            put += (size_t)n;
        }
    }
    if (fsync(fd) != 0) {
        fprintf(stderr, "rawio: fsync %s: %s\n", dev, strerror(errno));
        close(fd); free(buf); return 2;
    }
    close(fd);
    free(buf);
    return 0;
}

/* ---- Android dynamic partitions (LP metadata) ------------------------ */

#define LP_GEOM_MAGIC 0x616c4467u
#define LP_HDR_MAGIC  0x414c5030u
#define LP_NAME_LEN   36
#define LP_HDR_FIXED  80       /* table descriptors start here, relative to the header */
#define LP_SCAN       65536u   /* geometry and metadata slot 0 live in the first 64 KiB */
#define LP_MAX_BYTES  (16u * 1024 * 1024)

static unsigned int rd32(const unsigned char *p)
{
    return (unsigned int)p[0] | ((unsigned int)p[1] << 8) |
           ((unsigned int)p[2] << 16) | ((unsigned int)p[3] << 24);
}

static unsigned long long rd64(const unsigned char *p)
{
    return (unsigned long long)rd32(p) | ((unsigned long long)rd32(p + 4) << 32);
}

/* Reads `count` sectors from `sector` into a fresh buffer. */
static unsigned char *read_region(const char *dev, unsigned long long sector,
                                  unsigned long long count, size_t *out_len)
{
    unsigned long long bytes = count * SECTOR;
    unsigned char *buf;
    off_t off = (off_t)(sector * SECTOR);
    int fd;

    if (bytes == 0 || bytes > LP_MAX_BYTES) {
        fprintf(stderr, "rawio: refusing to read %llu bytes\n", bytes);
        return NULL;
    }
    buf = malloc((size_t)bytes);
    if (!buf) { fprintf(stderr, "rawio: out of memory\n"); return NULL; }
    fd = open(dev, O_RDONLY);
    if (fd < 0) {
        fprintf(stderr, "rawio: open %s: %s\n", dev, strerror(errno));
        free(buf); return NULL;
    }
    if (lseek(fd, off, SEEK_SET) != off) {
        fprintf(stderr, "rawio: seek %s to %lld: %s\n", dev, (long long)off, strerror(errno));
        close(fd); free(buf); return NULL;
    }
    {
        size_t got = 0;
        while (got < (size_t)bytes) {
            ssize_t n = read(fd, buf + got, (size_t)bytes - got);
            if (n < 0) {
                fprintf(stderr, "rawio: read %s: %s\n", dev, strerror(errno));
                close(fd); free(buf); return NULL;
            }
            if (n == 0) {
                fprintf(stderr, "rawio: short read on %s (%zu of %llu bytes)\n", dev, got, bytes);
                close(fd); free(buf); return NULL;
            }
            got += (size_t)n;
        }
    }
    close(fd);
    *out_len = (size_t)bytes;
    return buf;
}

struct lp_info {
    size_t meta_off;        /* offset of metadata slot 0 inside the buffer */
    unsigned int max_size;  /* metadata_max_size */
    unsigned int slots;     /* metadata_slot_count */
};

/*
 * Finds the geometry and metadata slot 0.
 *
 * The number of geometry copies before the metadata differs between liblp
 * versions and OEMs: this firmware writes geometry at 4096 and 8192 and puts
 * metadata slot 0 at 12288, so computing `geom + 4096` (the liblp constant)
 * lands on the second geometry copy and finds nothing. Scan for the header
 * instead; it is unique and always follows the geometry.
 */
static int lp_locate(const unsigned char *buf, size_t len, struct lp_info *li)
{
    size_t i, geom_off = 0, scan = len < LP_SCAN ? len : LP_SCAN;

    for (i = 0; i + 4 <= scan; i += 4)
        if (rd32(buf + i) == LP_GEOM_MAGIC) { geom_off = i; break; }
    if (geom_off == 0) {
        fprintf(stderr, "rawio: no LP geometry magic in the first %zu bytes\n", scan);
        return 5;
    }
    if (geom_off + 52 > len) {
        fprintf(stderr, "rawio: LP geometry is truncated\n");
        return 5;
    }
    li->max_size = rd32(buf + geom_off + 40);
    li->slots    = rd32(buf + geom_off + 44);
    if (li->max_size < LP_HDR_FIXED + 24 || li->slots == 0 || li->slots > 8) {
        fprintf(stderr, "rawio: LP geometry looks wrong (metadata_max_size=%u slots=%u)\n",
                li->max_size, li->slots);
        return 5;
    }
    li->meta_off = 0;
    for (i = geom_off + 4; i + 4 <= scan; i += 4)
        if (rd32(buf + i) == LP_HDR_MAGIC) { li->meta_off = i; break; }
    if (li->meta_off == 0) {
        fprintf(stderr, "rawio: no LP metadata header in the first %zu bytes\n", scan);
        return 5;
    }
    return 0;
}

/* Table layout of one LP metadata slot. */
typedef struct {
    size_t base;                                  /* first byte of the tables */
    unsigned int ent_off, ent_num, ent_size;      /* partitions */
    unsigned int ext_off, ext_num, ext_size;      /* extents */
} lp_tables;

static int lp_tables_at(const unsigned char *buf, size_t len,
                        const struct lp_info *li, unsigned slot, lp_tables *t)
{
    size_t off = li->meta_off + (size_t)slot * li->max_size;
    unsigned int hsz;

    if (slot >= li->slots) {
        fprintf(stderr, "rawio: metadata slot %u out of range (%u slots)\n", slot, li->slots);
        return 5;
    }
    if (off + LP_HDR_FIXED + 24 > len) {
        fprintf(stderr, "rawio: metadata slot %u is outside the %zu-byte dump\n", slot, len);
        return 5;
    }
    if (rd32(buf + off) != LP_HDR_MAGIC) {
        fprintf(stderr, "rawio: metadata slot %u has no LP header\n", slot);
        return 5;
    }
    hsz = rd32(buf + off + 8);
    if (hsz < LP_HDR_FIXED || off + hsz > len) {
        fprintf(stderr, "rawio: metadata slot %u header size %u is bad\n", slot, hsz);
        return 5;
    }
    t->base     = off + hsz;
    t->ent_off  = rd32(buf + off + LP_HDR_FIXED);
    t->ent_num  = rd32(buf + off + LP_HDR_FIXED + 4);
    t->ent_size = rd32(buf + off + LP_HDR_FIXED + 8);
    t->ext_off  = rd32(buf + off + LP_HDR_FIXED + 12);
    t->ext_num  = rd32(buf + off + LP_HDR_FIXED + 16);
    t->ext_size = rd32(buf + off + LP_HDR_FIXED + 20);
    if (t->ent_size < 52 || t->ext_size < 24) {
        fprintf(stderr, "rawio: metadata slot %u has odd entry sizes (part %u, extent %u)\n",
                slot, t->ent_size, t->ext_size);
        return 5;
    }
    if (t->base + t->ent_off + (size_t)t->ent_num * t->ent_size > len ||
        t->base + t->ext_off + (size_t)t->ext_num * t->ext_size > len) {
        fprintf(stderr, "rawio: metadata slot %u tables do not fit in the dump\n", slot);
        return 5;
    }
    return 0;
}

/*
 * lplist <dev> <sector> <count>
 *
 * Prints the logical partition names of metadata slot 0, one per line.
 */
static int do_lplist(const char *dev, unsigned long long sector,
                     unsigned long long count)
{
    struct lp_info li;
    lp_tables t;
    unsigned char *buf;
    size_t len = 0, i;
    int rc;

    buf = read_region(dev, sector, count, &len);
    if (!buf) return 2;
    rc = lp_locate(buf, len, &li);
    if (rc == 0) rc = lp_tables_at(buf, len, &li, 0, &t);
    if (rc == 0) {
        for (i = 0; i < t.ent_num; i++)
            printf("%.36s\n", (const char *)(buf + t.base + t.ent_off + i * t.ent_size));
    }
    free(buf);
    return rc;
}

/* _a -> metadata slot 0, _b -> slot 1 (what fs_mgr's SlotNumberForSlotSuffix does). */
static int slot_number(const char *suffix)
{
    if (strcmp(suffix, "_a") == 0) return 0;
    if (strcmp(suffix, "_b") == 0) return 1;
    return -1;
}

/*
 * lpslot <dev> <sector> <count> <_a|_b>
 *
 * Exit 0 only if that slot's metadata holds a `system<suffix>` partition with
 * at least one extent. Necessary, not sufficient: a slot can have a system and
 * still fail to boot for other reasons.
 */
static int do_lpslot(const char *dev, unsigned long long sector,
                     unsigned long long count, const char *suffix)
{
    struct lp_info li;
    lp_tables t;
    unsigned char *buf;
    size_t len = 0, i;
    char want[LP_NAME_LEN + 1];
    int slot, rc, found = 0;

    slot = slot_number(suffix);
    if (slot < 0) {
        fprintf(stderr, "rawio: bad slot suffix '%s' (want _a or _b)\n", suffix);
        return 1;
    }
    snprintf(want, sizeof(want), "system%s", suffix);

    buf = read_region(dev, sector, count, &len);
    if (!buf) return 2;
    rc = lp_locate(buf, len, &li);
    if (rc == 0) rc = lp_tables_at(buf, len, &li, (unsigned)slot, &t);
    if (rc == 0) {
        for (i = 0; i < t.ent_num; i++) {
            const unsigned char *e = buf + t.base + t.ent_off + i * t.ent_size;
            unsigned int first, n, k;
            unsigned long long total = 0;

            if (strncmp((const char *)e, want, LP_NAME_LEN) != 0) continue;
            found = 1;
            first = rd32(e + 40);
            n     = rd32(e + 44);
            if (n == 0 || first + n > t.ext_num) {
                fprintf(stderr, "rawio: %s in metadata slot %d has no extents\n", want, slot);
                rc = 6;
                break;
            }
            for (k = 0; k < n; k++)
                total += rd64(buf + t.base + t.ext_off + (size_t)(first + k) * t.ext_size);
            if (total == 0) {
                fprintf(stderr, "rawio: %s in metadata slot %d is zero-length\n", want, slot);
                rc = 6;
                break;
            }
            printf("%s: metadata slot %d, %u extents, %llu sectors (%llu MiB)\n",
                   want, slot, n, total, total / 2048);
            break;
        }
        if (rc == 0 && !found) {
            fprintf(stderr, "rawio: no %s in metadata slot %d\n", want, slot);
            rc = 6;
        }
    }
    free(buf);
    return rc;
}

int main(int argc, char **argv)
{
    unsigned long long sector = 0, count = 0;

    if (argc < 3) {
        fprintf(stderr,
                "usage: rawio read   <dev> <sector> <count> <outfile>\n"
                "       rawio write  <dev> <sector> <count> <infile>\n"
                "       rawio crc32  <hexstring>\n"
                "       rawio envset <dev> <sector> <key> <value>\n"
                "       rawio lplist <dev> <sector> <count>\n"
                "       rawio lpslot <dev> <sector> <count> <_a|_b>\n");
        return 1;
    }
    if (strcmp(argv[1], "crc32") == 0)
        return do_crc32(argv[2]);

    if (strcmp(argv[1], "envset") == 0) {
        if (argc != 6) {
            fprintf(stderr, "rawio: envset needs <dev> <sector> <key> <value>\n");
            return 1;
        }
        if (parse_u64(argv[3], &sector)) {
            fprintf(stderr, "rawio: bad sector\n");
            return 1;
        }
        return do_envset(argv[2], sector, argv[4], argv[5]);
    }

    if (strcmp(argv[1], "lplist") == 0) {
        if (argc != 5) {
            fprintf(stderr, "rawio: lplist needs <dev> <sector> <count>\n");
            return 1;
        }
        if (parse_u64(argv[3], &sector) || parse_u64(argv[4], &count)) {
            fprintf(stderr, "rawio: bad sector/count\n");
            return 1;
        }
        return do_lplist(argv[2], sector, count);
    }

    if (strcmp(argv[1], "lpslot") == 0) {
        if (argc != 6) {
            fprintf(stderr, "rawio: lpslot needs <dev> <sector> <count> <_a|_b>\n");
            return 1;
        }
        if (parse_u64(argv[3], &sector) || parse_u64(argv[4], &count)) {
            fprintf(stderr, "rawio: bad sector/count\n");
            return 1;
        }
        return do_lpslot(argv[2], sector, count, argv[5]);
    }

    if (argc != 6) {
        fprintf(stderr, "rawio: %s needs <dev> <sector> <count> <file>\n", argv[1]);
        return 1;
    }
    if (parse_u64(argv[3], &sector) || parse_u64(argv[4], &count)) {
        fprintf(stderr, "rawio: bad sector/count\n");
        return 1;
    }
    if (strcmp(argv[1], "read") == 0)
        return do_read(argv[2], sector, count, argv[5]);
    if (strcmp(argv[1], "write") == 0)
        return do_write(argv[2], sector, count, argv[5]);

    fprintf(stderr, "rawio: unknown command %s\n", argv[1]);
    return 1;
}
