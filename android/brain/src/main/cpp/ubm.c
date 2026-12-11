/* Universal Brain Model EEG encoder in C (see ubm.h). Mirrors neuraltrain 0.5.0's PretrainedModule
 * path for one EEG window: ConvStackPatchCnn per 0.5 s patch, ChannelPosition + TimeInSeconds +
 * modality embeddings, 4 registers appended, TorchTitan Llama blocks (RMSNorm pre-norm, bidirectional
 * attention without RoPE, SwiGLU), final RMSNorm.
 *
 * Two code paths with the same results to within float rounding: plain C (the host, and any build
 * without NEON), and ARM NEON (armeabi-v7a built with -mfpu=neon-vfpv4): 4-row panels of the weights
 * against 2 tokens at a time; int8 weights widened to float in registers, the per-row scale applied to
 * the finished dot product; exp / erf as vector polynomials (softmax, SiLU, GELU). Matmul rows, the
 * queries of the attention, the patch CNN's im2col and GroupNorm are split over a persistent thread
 * pool (ubm_set_threads). Checked against the PyTorch model by src/test/native/run.sh (host) and
 * src/test/native/arm.sh (a wall). */
#define _GNU_SOURCE
#include "ubm.h"

#include <fcntl.h>
#include <float.h>
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#if (defined(__ARM_NEON) || defined(__ARM_NEON__)) && !defined(UBM_NO_NEON)
#include <arm_neon.h>
#define UBM_NEON 1
#if defined(__ARM_FEATURE_FMA)
#define VFMA(a, b, c) vfmaq_f32(a, b, c) /* a + b * c, fused */
#else
#define VFMA(a, b, c) vmlaq_f32(a, b, c)
#endif
#if defined(__arm__) && defined(__linux__)
#include <sys/auxv.h>
#define UBM_HWCAP_NEON (1 << 12)
#define UBM_HWCAP_VFPV4 (1 << 16)
#endif
#else
#define UBM_NEON 0
#endif

#define MAX_CONV 6
#define MAX_CH 1024
#define UBM_MAX_THREADS 8
/* After a job a worker spins this long for the next one before it sleeps (the regions of one encode
 * follow each other within microseconds); the caller spins as long for the workers to finish. */
#define SPIN_NS 50000

#if defined(__arm__) || defined(__aarch64__)
#define CPU_RELAX() __asm__ __volatile__("yield" ::: "memory")
#elif defined(__x86_64__) || defined(__i386__)
#define CPU_RELAX() __builtin_ia32_pause()
#else
#define CPU_RELAX() ((void)0)
#endif

static int64_t now_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}

static int64_t clock_ns(clockid_t c) {
    struct timespec t;
    if (clock_gettime(c, &t)) return 0;
    return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}

/* ---- a minimal JSON reader (the header is written by convert.py) ------------------------------- */

/* Tokens in document order; a container's subtree is every following token that starts before its
 * end. Object members are key, value, key, value... */
enum { J_OBJ, J_ARR, J_STR, J_PRIM };
typedef struct {
    int type, start, end;
} jtok;

typedef struct {
    const char *s;
    jtok *t;
    int n;
} json;

static int json_parse(json *j, const char *s, int len, jtok *toks, int max) {
    int stack[64], depth = 0, n = 0;
    j->s = s;
    j->t = toks;
    for (int i = 0; i < len; i++) {
        char c = s[i];
        if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == ',' || c == ':') continue;
        if (c == '}' || c == ']') {
            if (!depth) return -1;
            toks[stack[--depth]].end = i + 1;
            continue;
        }
        if (n >= max) return -1;
        jtok *t = &toks[n];
        t->end = len + 1; /* containers: set at their closing bracket */
        if (c == '{' || c == '[') {
            t->type = c == '{' ? J_OBJ : J_ARR;
            t->start = i;
            if (depth >= 64) return -1;
            stack[depth++] = n;
        } else if (c == '"') {
            t->type = J_STR;
            t->start = i + 1;
            i++;
            while (i < len && s[i] != '"') i += s[i] == '\\' ? 2 : 1;
            if (i >= len) return -1;
            t->end = i;
        } else {
            t->type = J_PRIM;
            t->start = i;
            while (i < len && !strchr(" \t\r\n,:]}", s[i])) i++;
            t->end = i;
            i--;
        }
        n++;
    }
    if (depth) return -1;
    j->n = n;
    return n;
}

/* Index just past the subtree of token i. */
static int jskip(const json *j, int i) {
    const jtok *t = j->t;
    if (t[i].type == J_STR || t[i].type == J_PRIM) return i + 1;
    int end = t[i].end, k = i + 1;
    while (k < j->n && t[k].start < end) k++;
    return k;
}

/* Value token of key in object o, or -1. */
static int jget(const json *j, int o, const char *key) {
    if (o < 0 || j->t[o].type != J_OBJ) return -1;
    size_t kl = strlen(key);
    int end = j->t[o].end;
    for (int k = o + 1; k < j->n && j->t[k].start < end;) {
        int v = k + 1;
        if (j->t[k].type == J_STR && (size_t)(j->t[k].end - j->t[k].start) == kl && !memcmp(j->s + j->t[k].start, key, kl))
            return v;
        k = jskip(j, v);
    }
    return -1;
}

/* Element e of array a, or -1. */
static int jat(const json *j, int a, int e) {
    if (a < 0 || j->t[a].type != J_ARR) return -1;
    int end = j->t[a].end, k = a + 1;
    for (int i = 0; k < j->n && j->t[k].start < end; i++) {
        if (i == e) return k;
        k = jskip(j, k);
    }
    return -1;
}

static int jlen(const json *j, int a) {
    int n = 0;
    while (jat(j, a, n) >= 0) n++;
    return n;
}

static double jnum(const json *j, int i, double dflt) {
    if (i < 0 || j->t[i].type != J_PRIM) return dflt;
    return strtod(j->s + j->t[i].start, NULL);
}

static int jstreq(const json *j, int i, const char *v) {
    return i >= 0 && j->t[i].type == J_STR && (size_t)(j->t[i].end - j->t[i].start) == strlen(v) &&
           !memcmp(j->s + j->t[i].start, v, strlen(v));
}


/* ---- the model ----------------------------------------------------------------------------------- */

typedef struct {
    const float *w;     /* f32 [rows][cols], or NULL */
    const int8_t *q;    /* int8 [rows][cols], or NULL */
    const float *scale; /* [rows] with q */
    int rows, cols;
} mat;

typedef struct {
    mat wq, wk, wv, wo, w1, w2, w3;
    const float *attn_norm, *ffn_norm;
} layer;

typedef void (*job_fn)(ubm *m, int tid, int nt, void *arg);

typedef struct pool pool;
typedef struct {
    pool *p;
    int tid;
} wctx;

struct pool {
    ubm *m;
    int n; /* threads, the caller included */
    pthread_t th[UBM_MAX_THREADS];
    clockid_t clk[UBM_MAX_THREADS];
    int has_clk[UBM_MAX_THREADS];
    wctx ctx[UBM_MAX_THREADS];
    pthread_mutex_t mu;
    pthread_cond_t go, done;
    unsigned gen; /* atomic: one more per job */
    int pending;  /* atomic: workers still on the job */
    int quit;     /* atomic */
    job_fn fn;
    void *arg;
};

struct ubm {
    uint8_t *buf;
    size_t size;
    int mapped; /* buf is an mmap of the file (else malloc'd) */
    char *header;
    int dim, depth, heads, ffn, nreg, patch, max_patches, int8;
    float norm_eps, gn_eps;
    /* patch CNN */
    int nconv, cin[MAX_CONV], cout[MAX_CONV], ker[MAX_CONV], stride[MAX_CONV], pad[MAX_CONV], groups[MAX_CONV];
    int len[MAX_CONV + 1];
    mat conv[MAX_CONV];
    const float *conv_b[MAX_CONV], *gn_w[MAX_CONV], *gn_b[MAX_CONV];
    mat proj;
    const float *proj_b;
    /* embeddings */
    const float *freqs, *unknown, *omega, *modality, *registers;
    int nfreq, nomega;
    float coord_scale, invalid, t_freq, t_start, t_offset;
    layer *layers;
    const float *final_norm;
    float muse_pos[UBM_CHANNELS * 3];
    int has_muse_pos;
    /* workspace */
    int nmax;
    float *act[2], *col, *x, *xn, *q, *k, *v, *vt, *att, *ao, *h1, *h3, *emb;
    float *scratch; /* per thread: 4 rows of the widest weight (int8 widened, or one scalar row) */
    size_t scratch_floats;
    /* threads and the last encode's figures */
    pool *pool;
    double last_ms, last_cpu_ms, stage_ms[UBM_STAGES];
};

static void set_err(char *err, int errlen, const char *fmt, const char *a) {
    if (err && errlen > 0) snprintf(err, (size_t)errlen, fmt, a ? a : "");
}

typedef struct {
    ubm *m;
    json j;
    int table;
    char *err;
    int errlen;
    int bad;
} loader;

/* The tensor named name: its data, dtype and shape checked against shape[0..ndim) (-1 = any). */
static const void *tensor(loader *L, const char *name, int want_i8, int ndim, const int *shape, int *got_shape) {
    if (L->bad) return NULL;
    json *j = &L->j;
    for (int e = 0;; e++) {
        int t = jat(j, L->table, e);
        if (t < 0) break;
        if (!jstreq(j, jget(j, t, "name"), name)) continue;
        int is_i8 = jstreq(j, jget(j, t, "dtype"), "i8");
        if (is_i8 != want_i8 || (!is_i8 && !jstreq(j, jget(j, t, "dtype"), "f32"))) {
            set_err(L->err, L->errlen, "tensor %s: unexpected dtype", name);
            L->bad = 1;
            return NULL;
        }
        int sh = jget(j, t, "shape");
        if (jlen(j, sh) != ndim) {
            set_err(L->err, L->errlen, "tensor %s: unexpected rank", name);
            L->bad = 1;
            return NULL;
        }
        size_t count = 1;
        for (int d = 0; d < ndim; d++) {
            int v = (int)jnum(j, jat(j, sh, d), -1);
            if (shape && shape[d] >= 0 && v != shape[d]) {
                set_err(L->err, L->errlen, "tensor %s: unexpected shape", name);
                L->bad = 1;
                return NULL;
            }
            if (got_shape) got_shape[d] = v;
            count *= (size_t)v;
        }
        double off = jnum(j, jget(j, t, "offset"), -1), nb = jnum(j, jget(j, t, "nbytes"), -1);
        size_t esz = is_i8 ? 1 : 4;
        if (off < 0 || nb != (double)(count * esz) || (size_t)off + (size_t)nb > L->m->size || ((size_t)off & 3)) {
            set_err(L->err, L->errlen, "tensor %s: bad offset or size", name);
            L->bad = 1;
            return NULL;
        }
        return L->m->buf + (size_t)off;
    }
    set_err(L->err, L->errlen, "missing tensor %s", name);
    L->bad = 1;
    return NULL;
}

static const float *f32(loader *L, const char *name, int ndim, const int *shape) {
    return (const float *)tensor(L, name, 0, ndim, shape, NULL);
}

/* A Linear/Conv weight [rows][cols...] in the model's precision. */
static mat weight(loader *L, const char *name, int rows, int cols, int ndim, const int *shape) {
    mat w = {0};
    w.rows = rows;
    w.cols = cols;
    if (L->m->int8) {
        char sname[160];
        snprintf(sname, sizeof sname, "%s.scale", name);
        w.q = (const int8_t *)tensor(L, name, 1, ndim, shape, NULL);
        int s1[1] = {rows};
        w.scale = f32(L, sname, 1, s1);
    } else {
        w.w = f32(L, name, ndim, shape);
    }
    return w;
}

static void *alloc64(size_t bytes) {
    void *p = NULL;
    return posix_memalign(&p, 64, bytes ? bytes : 64) ? NULL : p;
}

static int load(ubm *m, char *err, int errlen) {
    if (m->size < 8 || memcmp(m->buf, "UBM1", 4)) {
        set_err(err, errlen, "not a .ubm file%s", NULL);
        return -1;
    }
#if UBM_NEON && defined(UBM_HWCAP_NEON)
    unsigned long hw = getauxval(AT_HWCAP);
    if (!(hw & UBM_HWCAP_NEON) || !(hw & UBM_HWCAP_VFPV4)) {
        set_err(err, errlen, "this CPU lacks NEON + VFPv4 (built for Cortex-A53/A55 class)%s", NULL);
        return -1;
    }
#endif
    uint32_t hl;
    memcpy(&hl, m->buf + 4, 4);
    if ((size_t)hl + 8 > m->size) {
        set_err(err, errlen, "truncated header%s", NULL);
        return -1;
    }
    m->header = malloc((size_t)hl + 1);
    if (!m->header) return -1;
    memcpy(m->header, m->buf + 8, hl);
    m->header[hl] = 0;
    int max = (int)hl / 2 + 16;
    jtok *toks = malloc(sizeof(jtok) * (size_t)max);
    if (!toks) return -1;
    loader L = {.m = m, .err = err, .errlen = errlen};
    json *j = &L.j;
    int rc = -1;
    if (json_parse(j, m->header, (int)hl, toks, max) < 0 || toks[0].type != J_OBJ) {
        set_err(err, errlen, "bad header JSON%s", NULL);
        goto out;
    }
    if (!jstreq(j, jget(j, 0, "format"), "polyorama.ubm")) {
        set_err(err, errlen, "not a polyorama.ubm header%s", NULL);
        goto out;
    }
    m->int8 = jstreq(j, jget(j, 0, "precision"), "int8");
    m->dim = (int)jnum(j, jget(j, 0, "dim"), 0);
    m->depth = (int)jnum(j, jget(j, 0, "depth"), 0);
    m->heads = (int)jnum(j, jget(j, 0, "heads"), 0);
    m->ffn = (int)jnum(j, jget(j, 0, "ffn"), 0);
    m->nreg = (int)jnum(j, jget(j, 0, "registers"), 0);
    m->patch = (int)jnum(j, jget(j, 0, "patch"), 0);
    m->max_patches = (int)jnum(j, jget(j, 0, "max_patches"), 16);
    m->norm_eps = (float)jnum(j, jget(j, 0, "norm_eps"), 1e-5);
    if (m->dim <= 0 || m->depth <= 0 || m->heads <= 0 || m->dim % m->heads || m->ffn <= 0 || m->nreg < 0 ||
        m->patch <= 0 || m->max_patches <= 0) {
        set_err(err, errlen, "bad dimensions in header%s", NULL);
        goto out;
    }
    int conv = jget(j, 0, "conv");
    int ch = jget(j, conv, "channels"), ke = jget(j, conv, "kernels"), st = jget(j, conv, "strides"),
        pa = jget(j, conv, "paddings"), gr = jget(j, conv, "groups");
    m->nconv = jlen(j, ch);
    m->gn_eps = (float)jnum(j, jget(j, conv, "gn_eps"), 1e-5);
    if (m->nconv < 1 || m->nconv > MAX_CONV || !jstreq(j, jget(j, conv, "activation"), "gelu-erf")) {
        set_err(err, errlen, "unsupported patch CNN%s", NULL);
        goto out;
    }
    m->len[0] = m->patch;
    for (int i = 0; i < m->nconv; i++) {
        m->cin[i] = i ? m->cout[i - 1] : 1;
        m->cout[i] = (int)jnum(j, jat(j, ch, i), 0);
        m->ker[i] = (int)jnum(j, jat(j, ke, i), 0);
        m->stride[i] = (int)jnum(j, jat(j, st, i), 0);
        m->pad[i] = (int)jnum(j, jat(j, pa, i), 0);
        m->groups[i] = (int)jnum(j, jat(j, gr, i), 0);
        m->len[i + 1] = (m->len[i] + 2 * m->pad[i] - m->ker[i]) / m->stride[i] + 1;
        if (m->cout[i] <= 0 || m->cout[i] > MAX_CH || m->ker[i] <= 0 || m->stride[i] <= 0 || m->groups[i] <= 0 ||
            m->cout[i] % m->groups[i] || m->len[i + 1] <= 0) {
            set_err(err, errlen, "bad patch CNN layer%s", NULL);
            goto out;
        }
    }
    int space = jget(j, 0, "space"), time = jget(j, 0, "time");
    m->coord_scale = (float)jnum(j, jget(j, space, "coordinate_scale"), 5.0);
    m->invalid = (float)jnum(j, jget(j, space, "invalid_value"), -0.1);
    m->t_freq = (float)jnum(j, jget(j, time, "token_frequency"), 2.0);
    m->t_start = (float)jnum(j, jget(j, time, "start_seconds"), 0.0);
    m->t_offset = (float)jnum(j, jget(j, time, "token_offset"), 0.0);
    int muse = jget(j, jget(j, 0, "positions"), "muse_nm000287");
    if (muse >= 0) {
        static const char *names[UBM_CHANNELS] = {"TP9", "AF7", "AF8", "TP10"};
        m->has_muse_pos = 1;
        for (int c = 0; c < UBM_CHANNELS; c++) {
            int p = jget(j, muse, names[c]);
            if (jlen(j, p) != 3) m->has_muse_pos = 0;
            for (int d = 0; d < 3; d++) m->muse_pos[c * 3 + d] = (float)jnum(j, jat(j, p, d), 0);
        }
    }
    L.table = jget(j, 0, "tensors");
    if (L.table < 0) {
        set_err(err, errlen, "no tensor table%s", NULL);
        goto out;
    }

    const int D = m->dim, F = m->ffn;
    char name[160];
    static const int conv_index[MAX_CONV] = {0, 3, 6, 9, 12, 15}; /* nn.Sequential: conv, norm, gelu */
    for (int i = 0; i < m->nconv; i++) {
        int s3[3] = {m->cout[i], m->cin[i], m->ker[i]}, s1[1] = {m->cout[i]};
        snprintf(name, sizeof name, "tokenizers.eeg.input_proj.module.layers.%d.weight", conv_index[i]);
        m->conv[i] = weight(&L, name, m->cout[i], m->cin[i] * m->ker[i], 3, s3);
        snprintf(name, sizeof name, "tokenizers.eeg.input_proj.module.layers.%d.bias", conv_index[i]);
        m->conv_b[i] = f32(&L, name, 1, s1);
        snprintf(name, sizeof name, "tokenizers.eeg.input_proj.module.layers.%d.weight", conv_index[i] + 1);
        m->gn_w[i] = f32(&L, name, 1, s1);
        snprintf(name, sizeof name, "tokenizers.eeg.input_proj.module.layers.%d.bias", conv_index[i] + 1);
        m->gn_b[i] = f32(&L, name, 1, s1);
    }
    int flat = m->cout[m->nconv - 1] * m->len[m->nconv];
    {
        int s2[2] = {D, flat}, s1[1] = {D};
        m->proj = weight(&L, "tokenizers.eeg.input_proj.module.proj.weight", D, flat, 2, s2);
        m->proj_b = f32(&L, "tokenizers.eeg.input_proj.module.proj.bias", 1, s1);
    }
    int shp[2];
    m->freqs = (const float *)tensor(&L, "tokenizers.eeg.encoder_pos_embeds.space.frequencies", 0, 1, NULL, shp);
    m->nfreq = shp[0];
    m->omega = (const float *)tensor(&L, "tokenizers.eeg.encoder_pos_embeds.time.omega", 0, 1, NULL, shp);
    m->nomega = shp[0];
    {
        int s1[1] = {D}, s2[2] = {m->nreg, D};
        int u = jget(j, space, "unknown_position");
        m->unknown = u >= 0 && toks[u].type == J_PRIM && !strncmp(m->header + toks[u].start, "true", 4)
                         ? f32(&L, "tokenizers.eeg.encoder_pos_embeds.space.unknown", 1, s1)
                         : NULL;
        m->modality = f32(&L, "tokenizers.eeg.encoder_modality_embed", 1, s1);
        m->registers = m->nreg ? f32(&L, "register_tokens", 2, s2) : NULL;
        m->final_norm = f32(&L, "encoder.norm.weight", 1, s1);
    }
    if (!L.bad && (m->nomega * 2 != D || m->nfreq <= 0)) {
        set_err(err, errlen, "bad embedding buffers%s", NULL);
        goto out;
    }
    m->layers = calloc((size_t)m->depth, sizeof(layer));
    if (!m->layers) goto out;
    for (int l = 0; l < m->depth && !L.bad; l++) {
        layer *y = &m->layers[l];
        int dd[2] = {D, D}, fd[2] = {F, D}, df[2] = {D, F}, s1[1] = {D};
#define W(field, nm, r, c, s)                                                       \
    snprintf(name, sizeof name, "encoder.layers.%d.%s.weight", l, nm);              \
    y->field = weight(&L, name, r, c, 2, s);
        W(wq, "attention.wq", D, D, dd)
        W(wk, "attention.wk", D, D, dd)
        W(wv, "attention.wv", D, D, dd)
        W(wo, "attention.wo", D, D, dd)
        W(w1, "feed_forward.w1", F, D, fd)
        W(w2, "feed_forward.w2", D, F, df)
        W(w3, "feed_forward.w3", F, D, fd)
#undef W
        snprintf(name, sizeof name, "encoder.layers.%d.attention_norm.weight", l);
        y->attn_norm = f32(&L, name, 1, s1);
        snprintf(name, sizeof name, "encoder.layers.%d.ffn_norm.weight", l);
        y->ffn_norm = f32(&L, name, 1, s1);
    }
    if (L.bad) goto out;

    /* workspace, sized for the longest window */
    int np = UBM_CHANNELS * m->max_patches;
    m->nmax = np + m->nreg;
    size_t act = 0, col = 0, widest = (size_t)(D > F ? D : F);
    for (int i = 0; i < m->nconv; i++) {
        size_t a = (size_t)np * m->len[i + 1] * m->cout[i];
        size_t c = (size_t)np * m->len[i + 1] * m->cin[i] * m->ker[i];
        if (a > act) act = a;
        if (c > col) col = c;
        if ((size_t)(m->cin[i] * m->ker[i]) > widest) widest = (size_t)(m->cin[i] * m->ker[i]);
    }
    if ((size_t)np * flat > col) col = (size_t)np * flat;
    if ((size_t)flat > widest) widest = (size_t)flat;
    m->scratch_floats = (4 * widest + 15) & ~(size_t)15;
    size_t N = (size_t)m->nmax;
    m->act[0] = alloc64(act * 4);
    m->act[1] = alloc64(act * 4);
    m->col = alloc64(col * 4);
    m->scratch = alloc64(m->scratch_floats * UBM_MAX_THREADS * 4);
    m->x = alloc64(N * D * 4);
    m->xn = alloc64(N * D * 4);
    m->q = alloc64(N * D * 4);
    m->k = alloc64(N * D * 4);
    m->v = alloc64(N * D * 4);
    m->vt = alloc64(N * D * 4);
    m->ao = alloc64(N * D * 4);
    m->att = alloc64(N * N * 4);
    m->h1 = alloc64(N * F * 4);
    m->h3 = alloc64(N * F * 4);
    m->emb = alloc64((size_t)(UBM_CHANNELS + m->max_patches) * D * 4);
    if (!m->act[0] || !m->act[1] || !m->col || !m->scratch || !m->x || !m->xn || !m->q || !m->k || !m->v || !m->vt || !m->ao ||
        !m->att || !m->h1 || !m->h3 || !m->emb)
        goto out;
    rc = 0;
out:
    free(toks);
    return rc;
}

static ubm *finish(ubm *m, char *err, int errlen) {
    if (load(m, err, errlen)) {
        if (err && errlen > 0 && !err[0]) snprintf(err, (size_t)errlen, "out of memory");
        ubm_free(m);
        return NULL;
    }
    return m;
}

ubm *ubm_load_buffer(const void *data, size_t size, char *err, int errlen) {
    if (err && errlen > 0) err[0] = 0;
    ubm *m = calloc(1, sizeof *m);
    if (!m) return NULL;
    m->buf = alloc64(size);
    if (!m->buf) {
        free(m);
        return NULL;
    }
    memcpy(m->buf, data, size);
    m->size = size;
    return finish(m, err, errlen);
}

/* The file is mapped read-only, not copied: its pages are clean page cache the system can drop and
 * read again, not the agent's heap. */
ubm *ubm_load_file(const char *path, char *err, int errlen) {
    if (err && errlen > 0) err[0] = 0;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        set_err(err, errlen, "cannot open %s", path);
        return NULL;
    }
    struct stat st;
    if (fstat(fd, &st) || st.st_size < 8) {
        close(fd);
        set_err(err, errlen, "cannot read %s", path);
        return NULL;
    }
    void *p = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (p == MAP_FAILED) {
        set_err(err, errlen, "cannot map %s", path);
        return NULL;
    }
    ubm *m = calloc(1, sizeof *m);
    if (!m) {
        munmap(p, (size_t)st.st_size);
        return NULL;
    }
    m->buf = p;
    m->size = (size_t)st.st_size;
    m->mapped = 1;
    return finish(m, err, errlen);
}

/* ---- the thread pool ----------------------------------------------------------------------------- */

static void *worker(void *v) {
    wctx *c = v;
    pool *p = c->p;
    unsigned seen = 0;
    for (;;) {
        unsigned g;
        int64_t until = now_ns() + SPIN_NS;
        int k = 0;
        while ((g = __atomic_load_n(&p->gen, __ATOMIC_ACQUIRE)) == seen && !__atomic_load_n(&p->quit, __ATOMIC_ACQUIRE)) {
            if ((++k & 63) == 0 && now_ns() > until) break;
            CPU_RELAX();
        }
        if (g == seen) {
            pthread_mutex_lock(&p->mu);
            while ((g = __atomic_load_n(&p->gen, __ATOMIC_ACQUIRE)) == seen && !__atomic_load_n(&p->quit, __ATOMIC_ACQUIRE))
                pthread_cond_wait(&p->go, &p->mu);
            pthread_mutex_unlock(&p->mu);
        }
        if (__atomic_load_n(&p->quit, __ATOMIC_ACQUIRE)) return NULL;
        seen = g;
        p->fn(p->m, c->tid, p->n, p->arg);
        if (__atomic_sub_fetch(&p->pending, 1, __ATOMIC_ACQ_REL) == 0) {
            pthread_mutex_lock(&p->mu);
            pthread_cond_signal(&p->done);
            pthread_mutex_unlock(&p->mu);
        }
    }
}

static void pool_free(pool *p) {
    if (!p) return;
    pthread_mutex_lock(&p->mu);
    __atomic_store_n(&p->quit, 1, __ATOMIC_RELEASE);
    pthread_cond_broadcast(&p->go);
    pthread_mutex_unlock(&p->mu);
    for (int t = 1; t < p->n; t++) pthread_join(p->th[t], NULL);
    pthread_mutex_destroy(&p->mu);
    pthread_cond_destroy(&p->go);
    pthread_cond_destroy(&p->done);
    free(p);
}

/* fn(m, tid, nt, arg) on every thread of the pool (the caller is tid 0); returns when all are done. */
static void run(ubm *m, job_fn fn, void *arg) {
    pool *p = m->pool;
    if (!p || p->n <= 1) {
        fn(m, 0, 1, arg);
        return;
    }
    p->fn = fn;
    p->arg = arg;
    __atomic_store_n(&p->pending, p->n - 1, __ATOMIC_RELAXED);
    pthread_mutex_lock(&p->mu);
    __atomic_add_fetch(&p->gen, 1, __ATOMIC_RELEASE);
    pthread_cond_broadcast(&p->go);
    pthread_mutex_unlock(&p->mu);
    fn(m, 0, p->n, arg);
    int64_t until = now_ns() + SPIN_NS;
    int k = 0;
    while (__atomic_load_n(&p->pending, __ATOMIC_ACQUIRE) > 0) {
        if ((++k & 63) == 0 && now_ns() > until) break;
        CPU_RELAX();
    }
    if (__atomic_load_n(&p->pending, __ATOMIC_ACQUIRE) > 0) {
        pthread_mutex_lock(&p->mu);
        while (__atomic_load_n(&p->pending, __ATOMIC_ACQUIRE) > 0) pthread_cond_wait(&p->done, &p->mu);
        pthread_mutex_unlock(&p->mu);
    }
}

int ubm_set_threads(ubm *m, int n) {
    if (n < 1) n = 1;
    if (n > UBM_MAX_THREADS) n = UBM_MAX_THREADS;
    if (ubm_threads(m) == n) return n;
    pool_free(m->pool);
    m->pool = NULL;
    if (n == 1) return 1;
    pool *p = calloc(1, sizeof *p);
    if (!p) return 1;
    p->m = m;
    p->n = n;
    pthread_mutex_init(&p->mu, NULL);
    pthread_cond_init(&p->go, NULL);
    pthread_cond_init(&p->done, NULL);
    for (int t = 1; t < n; t++) {
        p->ctx[t].p = p;
        p->ctx[t].tid = t;
        if (pthread_create(&p->th[t], NULL, worker, &p->ctx[t])) {
            p->n = t; /* fewer workers: no job has run yet, so nobody read n */
            break;
        }
        p->has_clk[t] = !pthread_getcpuclockid(p->th[t], &p->clk[t]);
    }
    if (p->n == 1) {
        pool_free(p);
        return 1;
    }
    m->pool = p;
    return p->n;
}

int ubm_threads(const ubm *m) { return m->pool ? m->pool->n : 1; }

void ubm_free(ubm *m) {
    if (!m) return;
    pool_free(m->pool);
    if (m->mapped) munmap(m->buf, m->size);
    else free(m->buf);
    free(m->header);
    free(m->layers);
    free(m->act[0]);
    free(m->act[1]);
    free(m->col);
    free(m->scratch);
    free(m->x);
    free(m->xn);
    free(m->q);
    free(m->k);
    free(m->v);
    free(m->vt);
    free(m->ao);
    free(m->att);
    free(m->h1);
    free(m->h3);
    free(m->emb);
    free(m);
}

int ubm_dim(const ubm *m) { return m->dim; }
int ubm_depth(const ubm *m) { return m->depth; }
int ubm_heads(const ubm *m) { return m->heads; }
int ubm_registers(const ubm *m) { return m->nreg; }
int ubm_patch(const ubm *m) { return m->patch; }
int ubm_max_samples(const ubm *m) { return m->patch * m->max_patches; }
int ubm_int8(const ubm *m) { return m->int8; }
int ubm_neon(void) { return UBM_NEON; }
const char *ubm_header(const ubm *m) { return m->header; }

int ubm_muse_positions(const ubm *m, float pos[UBM_CHANNELS * 3]) {
    if (!m->has_muse_pos) return 0;
    memcpy(pos, m->muse_pos, sizeof m->muse_pos);
    return 1;
}

static const char *stage_names[UBM_STAGES] = {"cnn", "embed", "qkv", "attention", "wo", "ffn", "norm"};
const char *ubm_stage_name(int i) { return i >= 0 && i < UBM_STAGES ? stage_names[i] : ""; }

void ubm_last_stats(const ubm *m, double *elapsed_ms, double *cpu_ms, double stage_ms[UBM_STAGES]) {
    if (elapsed_ms) *elapsed_ms = m->last_ms;
    if (cpu_ms) *cpu_ms = m->last_cpu_ms;
    if (stage_ms) memcpy(stage_ms, m->stage_ms, sizeof m->stage_ms);
}

/* ---- kernels: plain C ------------------------------------------------------------------------------ */

/* Row r of w as floats (int8 rows expanded into buf). */
static const float *row(const mat *w, int r, float *buf) {
    if (w->w) return w->w + (size_t)r * w->cols;
    const int8_t *q = w->q + (size_t)r * w->cols;
    float s = w->scale[r];
    for (int c = 0; c < w->cols; c++) buf[c] = (float)q[c] * s;
    return buf;
}

static float dot(const float *a, const float *b, int n) {
    float acc[8] = {0, 0, 0, 0, 0, 0, 0, 0};
    int i = 0;
    for (; i + 8 <= n; i += 8)
        for (int k = 0; k < 8; k++) acc[k] += a[i + k] * b[i + k];
    float s = ((acc[0] + acc[4]) + (acc[1] + acc[5])) + ((acc[2] + acc[6]) + (acc[3] + acc[7]));
    for (; i < n; i++) s += a[i] * b[i];
    return s;
}

static void mm_row_scalar(const mat *w, const float *bias, const float *x, int n, int ldx, float *y, int ldy, int r,
                          float *buf) {
    const float *wr = row(w, r, buf);
    float b = bias ? bias[r] : 0.0f;
    for (int i = 0; i < n; i++) y[(size_t)i * ldy + r] = b + dot(x + (size_t)i * ldx, wr, w->cols);
}

static void rmsnorm(const float *x, const float *w, int n, int d, float eps, float *y) {
    for (int i = 0; i < n; i++) {
        const float *xi = x + (size_t)i * d;
        double ss = 0;
        for (int c = 0; c < d; c++) ss += (double)xi[c] * xi[c];
        float r = 1.0f / sqrtf((float)(ss / d) + eps);
        float *yi = y + (size_t)i * d;
        for (int c = 0; c < d; c++) yi[c] = (xi[c] * r) * w[c];
    }
}

static float gelu(float v) { return 0.5f * v * (1.0f + erff(v * 0.70710678118654752f)); }

/* ---- kernels: NEON --------------------------------------------------------------------------------- */
#if UBM_NEON

static inline float hsum(float32x4_t v) {
    float32x2_t s = vadd_f32(vget_low_f32(v), vget_high_f32(v));
    return vget_lane_f32(vpadd_f32(s, s), 0);
}

/* [sum a, sum b, sum c, sum d] */
static inline float32x4_t hsum4(float32x4_t a, float32x4_t b, float32x4_t c, float32x4_t d) {
    float32x2_t ab = vpadd_f32(vadd_f32(vget_low_f32(a), vget_high_f32(a)), vadd_f32(vget_low_f32(b), vget_high_f32(b)));
    float32x2_t cd = vpadd_f32(vadd_f32(vget_low_f32(c), vget_high_f32(c)), vadd_f32(vget_low_f32(d), vget_high_f32(d)));
    return vcombine_f32(ab, cd);
}

/* 1 / d: estimate + two Newton steps (NEON has no division). */
static inline float32x4_t v_recip(float32x4_t d) {
    float32x4_t r = vrecpeq_f32(d);
    r = vmulq_f32(vrecpsq_f32(d, r), r);
    return vmulq_f32(vrecpsq_f32(d, r), r);
}

/* e^x, Cephes' polynomial (relative error ~1e-7), x clamped to [-87.3, 88.3]. */
static inline float32x4_t v_exp(float32x4_t x) {
    x = vminq_f32(vmaxq_f32(x, vdupq_n_f32(-87.3f)), vdupq_n_f32(88.3f));
    float32x4_t fx = vmlaq_f32(vdupq_n_f32(0.5f), x, vdupq_n_f32(1.44269504088896341f));
    float32x4_t t = vcvtq_f32_s32(vcvtq_s32_f32(fx)); /* truncated */
    uint32x4_t gt = vcgtq_f32(t, fx);                 /* floor: one less where truncation went up */
    fx = vsubq_f32(t, vreinterpretq_f32_u32(vandq_u32(gt, vreinterpretq_u32_f32(vdupq_n_f32(1.0f)))));
    x = vmlsq_f32(x, fx, vdupq_n_f32(0.693359375f));
    x = vmlsq_f32(x, fx, vdupq_n_f32(-2.12194440e-4f));
    float32x4_t y = vdupq_n_f32(1.9875691500E-4f);
    y = vmlaq_f32(vdupq_n_f32(1.3981999507E-3f), y, x);
    y = vmlaq_f32(vdupq_n_f32(8.3334519073E-3f), y, x);
    y = vmlaq_f32(vdupq_n_f32(4.1665795894E-2f), y, x);
    y = vmlaq_f32(vdupq_n_f32(1.6666665459E-1f), y, x);
    y = vmlaq_f32(vdupq_n_f32(5.0000001201E-1f), y, x);
    y = vmlaq_f32(x, y, vmulq_f32(x, x));
    y = vaddq_f32(y, vdupq_n_f32(1.0f));
    int32x4_t e = vshlq_n_s32(vaddq_s32(vcvtq_s32_f32(fx), vdupq_n_s32(127)), 23);
    return vmulq_f32(y, vreinterpretq_f32_s32(e));
}

/* erf(x), Abramowitz & Stegun 7.1.26 (absolute error <= 1.5e-7). */
static inline float32x4_t v_erf(float32x4_t x) {
    float32x4_t ax = vabsq_f32(x);
    float32x4_t t = v_recip(vmlaq_f32(vdupq_n_f32(1.0f), ax, vdupq_n_f32(0.3275911f)));
    float32x4_t p = vdupq_n_f32(1.061405429f);
    p = vmlaq_f32(vdupq_n_f32(-1.453152027f), p, t);
    p = vmlaq_f32(vdupq_n_f32(1.421413741f), p, t);
    p = vmlaq_f32(vdupq_n_f32(-0.284496736f), p, t);
    p = vmlaq_f32(vdupq_n_f32(0.254829592f), p, t);
    p = vmulq_f32(p, t);
    float32x4_t r = vmlsq_f32(vdupq_n_f32(1.0f), p, v_exp(vnegq_f32(vmulq_f32(ax, ax))));
    uint32x4_t sign = vandq_u32(vreinterpretq_u32_f32(x), vdupq_n_u32(0x80000000u));
    return vreinterpretq_f32_u32(vorrq_u32(vreinterpretq_u32_f32(r), sign));
}

static inline float32x4_t v_gelu(float32x4_t v) {
    float32x4_t e = v_erf(vmulq_f32(v, vdupq_n_f32(0.70710678118654752f)));
    return vmulq_f32(vmulq_f32(vdupq_n_f32(0.5f), v), vaddq_f32(vdupq_n_f32(1.0f), e));
}

static inline float32x4_t v_silu(float32x4_t a) {
    return vmulq_f32(a, v_recip(vaddq_f32(vdupq_n_f32(1.0f), v_exp(vnegq_f32(a)))));
}

static float dotv(const float *a, const float *b, int n) {
    float32x4_t s0 = vdupq_n_f32(0), s1 = s0, s2 = s0, s3 = s0;
    int i = 0;
    for (; i + 16 <= n; i += 16) {
        s0 = VFMA(s0, vld1q_f32(a + i), vld1q_f32(b + i));
        s1 = VFMA(s1, vld1q_f32(a + i + 4), vld1q_f32(b + i + 4));
        s2 = VFMA(s2, vld1q_f32(a + i + 8), vld1q_f32(b + i + 8));
        s3 = VFMA(s3, vld1q_f32(a + i + 12), vld1q_f32(b + i + 12));
    }
    for (; i + 4 <= n; i += 4) s0 = VFMA(s0, vld1q_f32(a + i), vld1q_f32(b + i));
    float s = hsum(vaddq_f32(vaddq_f32(s0, s1), vaddq_f32(s2, s3)));
    for (; i < n; i++) s += a[i] * b[i];
    return s;
}

/* y[i][0..3] = bias4 + scale4 * (x[i] . w0..w3) for i < n: 4 weight rows against 2 tokens at a time. */
static void panel4(const float *w0, const float *w1, const float *w2, const float *w3, int cols, const float *x, int n,
                   int ldx, float *y, int ldy, float32x4_t bias4, float32x4_t scale4) {
    const int c4 = cols & ~3;
    int i = 0;
    for (; i + 2 <= n; i += 2) {
        const float *x0 = x + (size_t)i * ldx, *x1 = x0 + ldx;
        float32x4_t a00 = vdupq_n_f32(0), a10 = a00, a20 = a00, a30 = a00, a01 = a00, a11 = a00, a21 = a00, a31 = a00;
        for (int c = 0; c < c4; c += 4) {
            float32x4_t v0 = vld1q_f32(x0 + c), v1 = vld1q_f32(x1 + c), q;
            q = vld1q_f32(w0 + c);
            a00 = VFMA(a00, q, v0);
            a01 = VFMA(a01, q, v1);
            q = vld1q_f32(w1 + c);
            a10 = VFMA(a10, q, v0);
            a11 = VFMA(a11, q, v1);
            q = vld1q_f32(w2 + c);
            a20 = VFMA(a20, q, v0);
            a21 = VFMA(a21, q, v1);
            q = vld1q_f32(w3 + c);
            a30 = VFMA(a30, q, v0);
            a31 = VFMA(a31, q, v1);
        }
        float32x4_t s0 = hsum4(a00, a10, a20, a30), s1 = hsum4(a01, a11, a21, a31);
        if (c4 < cols) {
            float t0[4] = {0, 0, 0, 0}, t1[4] = {0, 0, 0, 0};
            for (int c = c4; c < cols; c++) {
                t0[0] += w0[c] * x0[c], t0[1] += w1[c] * x0[c], t0[2] += w2[c] * x0[c], t0[3] += w3[c] * x0[c];
                t1[0] += w0[c] * x1[c], t1[1] += w1[c] * x1[c], t1[2] += w2[c] * x1[c], t1[3] += w3[c] * x1[c];
            }
            s0 = vaddq_f32(s0, vld1q_f32(t0));
            s1 = vaddq_f32(s1, vld1q_f32(t1));
        }
        vst1q_f32(y + (size_t)i * ldy, vmlaq_f32(bias4, s0, scale4));
        vst1q_f32(y + (size_t)(i + 1) * ldy, vmlaq_f32(bias4, s1, scale4));
    }
    for (; i < n; i++) {
        const float *x0 = x + (size_t)i * ldx;
        float32x4_t a0 = vdupq_n_f32(0), a1 = a0, a2 = a0, a3 = a0;
        for (int c = 0; c < c4; c += 4) {
            float32x4_t v0 = vld1q_f32(x0 + c);
            a0 = VFMA(a0, vld1q_f32(w0 + c), v0);
            a1 = VFMA(a1, vld1q_f32(w1 + c), v0);
            a2 = VFMA(a2, vld1q_f32(w2 + c), v0);
            a3 = VFMA(a3, vld1q_f32(w3 + c), v0);
        }
        float32x4_t s0 = hsum4(a0, a1, a2, a3);
        if (c4 < cols) {
            float t0[4] = {0, 0, 0, 0};
            for (int c = c4; c < cols; c++)
                t0[0] += w0[c] * x0[c], t0[1] += w1[c] * x0[c], t0[2] += w2[c] * x0[c], t0[3] += w3[c] * x0[c];
            s0 = vaddq_f32(s0, vld1q_f32(t0));
        }
        vst1q_f32(y + (size_t)i * ldy, vmlaq_f32(bias4, s0, scale4));
    }
}

/* 4 int8 rows (row stride cols) widened to float in registers, stored as 4 consecutive float rows of
 * out (a few KB, stays in L1 while panel4 runs them against every token). */
static void widen4(const int8_t *q, int cols, float *out) {
    for (int r = 0; r < 4; r++) {
        const int8_t *qr = q + (size_t)r * cols;
        float *o = out + (size_t)r * cols;
        int c = 0;
        for (; c + 16 <= cols; c += 16) {
            int8x16_t b = vld1q_s8(qr + c);
            int16x8_t lo = vmovl_s8(vget_low_s8(b)), hi = vmovl_s8(vget_high_s8(b));
            vst1q_f32(o + c, vcvtq_f32_s32(vmovl_s16(vget_low_s16(lo))));
            vst1q_f32(o + c + 4, vcvtq_f32_s32(vmovl_s16(vget_high_s16(lo))));
            vst1q_f32(o + c + 8, vcvtq_f32_s32(vmovl_s16(vget_low_s16(hi))));
            vst1q_f32(o + c + 12, vcvtq_f32_s32(vmovl_s16(vget_high_s16(hi))));
        }
        for (; c < cols; c++) o[c] = (float)qr[c];
    }
}

#ifdef UBM_INT8_INREG
/* Measured alternative (arm.sh variant): 2 int8 rows widened in registers inside the dot product, 4
 * tokens at a time, the scale applied to the finished sums. */
static void panel2_i8(const int8_t *q0, const int8_t *q1, float s0, float s1, float b0, float b1, int cols,
                      const float *x, int n, int ldx, float *y, int ldy) {
    const int c8 = cols & ~7;
    int i = 0;
    for (; i < n; i += 4) {
        int nt = n - i < 4 ? n - i : 4;
        const float *xs[4];
        for (int t = 0; t < 4; t++) xs[t] = x + (size_t)(i + (t < nt ? t : 0)) * ldx;
        float32x4_t a0[4], a1[4];
        for (int t = 0; t < 4; t++) a0[t] = a1[t] = vdupq_n_f32(0);
        for (int c = 0; c < c8; c += 8) {
            int16x8_t h0 = vmovl_s8(vld1_s8(q0 + c)), h1 = vmovl_s8(vld1_s8(q1 + c));
            float32x4_t w0l = vcvtq_f32_s32(vmovl_s16(vget_low_s16(h0))), w0h = vcvtq_f32_s32(vmovl_s16(vget_high_s16(h0)));
            float32x4_t w1l = vcvtq_f32_s32(vmovl_s16(vget_low_s16(h1))), w1h = vcvtq_f32_s32(vmovl_s16(vget_high_s16(h1)));
            for (int t = 0; t < 4; t++) {
                float32x4_t v = vld1q_f32(xs[t] + c), u = vld1q_f32(xs[t] + c + 4);
                a0[t] = VFMA(VFMA(a0[t], w0l, v), w0h, u);
                a1[t] = VFMA(VFMA(a1[t], w1l, v), w1h, u);
            }
        }
        for (int t = 0; t < nt; t++) {
            float r0 = hsum(a0[t]), r1 = hsum(a1[t]);
            for (int c = c8; c < cols; c++) r0 += q0[c] * xs[t][c], r1 += q1[c] * xs[t][c];
            y[(size_t)(i + t) * ldy] = b0 + s0 * r0;
            y[(size_t)(i + t) * ldy + 1] = b1 + s1 * r1;
        }
    }
}
#endif

#endif /* UBM_NEON */

/* Rows [r0, r1) of y = x . w^T + bias for n tokens (rows of x every ldx floats, of y every ldy). */
static void mm_rows(const mat *w, const float *bias, const float *x, int n, int ldx, float *y, int ldy, int r0, int r1,
                    float *scratch) {
    int r = r0;
#if UBM_NEON
    const int cols = w->cols;
    for (; r + 4 <= r1; r += 4) {
        float32x4_t b4 = bias ? vld1q_f32(bias + r) : vdupq_n_f32(0);
        if (w->w) {
            const float *w0 = w->w + (size_t)r * cols;
            panel4(w0, w0 + cols, w0 + 2 * cols, w0 + 3 * cols, cols, x, n, ldx, y + r, ldy, b4, vdupq_n_f32(1.0f));
        } else {
#ifdef UBM_INT8_INREG
            for (int k = 0; k < 4; k += 2) {
                int rr = r + k;
                panel2_i8(w->q + (size_t)rr * cols, w->q + (size_t)(rr + 1) * cols, w->scale[rr], w->scale[rr + 1],
                          bias ? bias[rr] : 0.0f, bias ? bias[rr + 1] : 0.0f, cols, x, n, ldx, y + rr, ldy);
            }
#else
            widen4(w->q + (size_t)r * cols, cols, scratch);
            panel4(scratch, scratch + cols, scratch + 2 * cols, scratch + 3 * cols, cols, x, n, ldx, y + r, ldy, b4,
                   vld1q_f32(w->scale + r));
#endif
        }
    }
#endif
    for (; r < r1; r++) mm_row_scalar(w, bias, x, n, ldx, y, ldy, r, scratch);
}

/* The rows of a matrix of [rows] this thread computes: blocks of 16 (whole cache lines of y's rows),
 * else of 4, shared out evenly. */
static void split_rows(int rows, int tid, int nt, int *r0, int *r1) {
    int unit = rows % 16 == 0 && rows >= 16 * nt ? 16 : rows % 4 == 0 ? 4 : 1;
    int units = (rows + unit - 1) / unit, per = (units + nt - 1) / nt;
    int a = tid * per * unit, b = (tid + 1) * per * unit;
    *r0 = a < rows ? a : rows;
    *r1 = b < rows ? b : rows;
}

static void split_n(int n, int tid, int nt, int *i0, int *i1) {
    int per = (n + nt - 1) / nt, a = tid * per, b = a + per;
    *i0 = a < n ? a : n;
    *i1 = b < n ? b : n;
}

/* ---- jobs (one parallel region each) --------------------------------------------------------------- */

typedef struct {
    int count;
    const mat *w[3];
    const float *bias[3];
    float *y[3];
    const float *x;
    int n, ldx;
} mmjob;

static void job_mm(ubm *m, int tid, int nt, void *arg) {
    mmjob *j = arg;
    float *scratch = m->scratch + (size_t)tid * m->scratch_floats;
    for (int k = 0; k < j->count; k++) {
        int r0, r1;
        split_rows(j->w[k]->rows, tid, nt, &r0, &r1);
        if (r0 < r1) mm_rows(j->w[k], j->bias[k], j->x, j->n, j->ldx, j->y[k], j->w[k]->rows, r0, r1, scratch);
    }
}

static void mm(ubm *m, const mat *w, const float *bias, const float *x, int n, int ldx, float *y) {
    mmjob j = {.count = 1, .w = {w}, .bias = {bias}, .y = {y}, .x = x, .n = n, .ldx = ldx};
    run(m, job_mm, &j);
}

typedef struct {
    const layer *l;
    int n;
} ffnjob;

/* w1 and w3 rows of this thread, then silu(h1) * h3 on those columns. */
static void job_ffn_up(ubm *m, int tid, int nt, void *arg) {
    ffnjob *j = arg;
    const int F = m->ffn, D = m->dim, n = j->n;
    float *scratch = m->scratch + (size_t)tid * m->scratch_floats;
    int r0, r1;
    split_rows(F, tid, nt, &r0, &r1);
    if (r0 >= r1) return;
    mm_rows(&j->l->w1, NULL, m->xn, n, D, m->h1, F, r0, r1, scratch);
    mm_rows(&j->l->w3, NULL, m->xn, n, D, m->h3, F, r0, r1, scratch);
    for (int i = 0; i < n; i++) {
        float *h1 = m->h1 + (size_t)i * F, *h3 = m->h3 + (size_t)i * F;
        int c = r0;
#if UBM_NEON
        for (; c + 4 <= r1; c += 4) vst1q_f32(h1 + c, vmulq_f32(v_silu(vld1q_f32(h1 + c)), vld1q_f32(h3 + c)));
#endif
        for (; c < r1; c++) {
            float a = h1[c];
            h1[c] = a / (1.0f + expf(-a)) * h3[c];
        }
    }
}

#if UBM_NEON
/* Head h for queries [i0, i1) as two panel matmuls: scores = scale * Q K^T (the keys are the "weights"),
 * softmax per row, then P V (V transposed in m->vt, [D][N]: its rows are the "weights"). */
static void attn_head_neon(ubm *m, int N, int h, int i0, int i1, float scale) {
    const int D = m->dim, hd = D / m->heads, nq = i1 - i0;
    const float *qh = m->q + (size_t)i0 * D + h * hd;
    float *att = m->att + (size_t)i0 * N;
    int j = 0;
    for (; j + 4 <= N; j += 4) {
        const float *k0 = m->k + (size_t)j * D + h * hd;
        panel4(k0, k0 + D, k0 + 2 * D, k0 + 3 * D, hd, qh, nq, D, att + j, N, vdupq_n_f32(0), vdupq_n_f32(scale));
    }
    for (; j < N; j++)
        for (int i = 0; i < nq; i++) att[(size_t)i * N + j] = dotv(qh + (size_t)i * D, m->k + (size_t)j * D + h * hd, hd) * scale;
    for (int i = 0; i < nq; i++) {
        float *ai = att + (size_t)i * N;
        float mx = -FLT_MAX;
        for (int k = 0; k < N; k++) mx = ai[k] > mx ? ai[k] : mx;
        float32x4_t sv = vdupq_n_f32(0), mv = vdupq_n_f32(mx);
        int k = 0;
        for (; k + 4 <= N; k += 4) {
            float32x4_t e = v_exp(vsubq_f32(vld1q_f32(ai + k), mv));
            vst1q_f32(ai + k, e);
            sv = vaddq_f32(sv, e);
        }
        float sum = hsum(sv);
        for (; k < N; k++) sum += ai[k] = expf(ai[k] - mx);
        float32x4_t inv = vdupq_n_f32(1.0f / sum);
        for (k = 0; k + 4 <= N; k += 4) vst1q_f32(ai + k, vmulq_f32(vld1q_f32(ai + k), inv));
        for (; k < N; k++) ai[k] *= 1.0f / sum;
    }
    const float *vt = m->vt + (size_t)h * hd * N;
    float *ao = m->ao + (size_t)i0 * D + h * hd;
    int c = 0;
    for (; c + 4 <= hd; c += 4) {
        const float *v0 = vt + (size_t)c * N;
        panel4(v0, v0 + N, v0 + 2 * N, v0 + 3 * N, N, att, nq, N, ao + c, D, vdupq_n_f32(0), vdupq_n_f32(1.0f));
    }
    for (; c < hd; c++)
        for (int i = 0; i < nq; i++) ao[(size_t)i * D + c] = dotv(att + (size_t)i * N, vt + (size_t)c * N, N);
}
#endif

/* Softmax attention of this thread's queries, every head. */
static void job_attn(ubm *m, int tid, int nt, void *arg) {
    const int N = *(const int *)arg, D = m->dim, H = m->heads, hd = D / H;
    const float scale = 1.0f / sqrtf((float)hd);
    int i0, i1;
    split_n(N, tid, nt, &i0, &i1);
    if (i0 >= i1) return;
#if UBM_NEON
    for (int h = 0; h < H; h++) attn_head_neon(m, N, h, i0, i1, scale);
#else
    for (int i = i0; i < i1; i++) {
        float *ai = m->att + (size_t)i * N;
        for (int h = 0; h < H; h++) {
            const float *qi = m->q + (size_t)i * D + h * hd;
            float *oi = m->ao + (size_t)i * D + h * hd;
            float mx = -INFINITY;
            for (int j = 0; j < N; j++) {
                float s = dot(qi, m->k + (size_t)j * D + h * hd, hd) * scale;
                ai[j] = s;
                if (s > mx) mx = s;
            }
            float sum = 0;
            for (int j = 0; j < N; j++) {
                ai[j] = expf(ai[j] - mx);
                sum += ai[j];
            }
            float inv = 1.0f / sum;
            for (int c = 0; c < hd; c++) oi[c] = 0;
            for (int j = 0; j < N; j++) {
                float p = ai[j] * inv;
                const float *vj = m->v + (size_t)j * D + h * hd;
                for (int c = 0; c < hd; c++) oi[c] += p * vj[c];
            }
        }
    }
#endif
}

typedef struct {
    const float *a;
    float *col;
    int np, li, lo, ci, K, S, pd;
} im2coljob;

/* column (cin * K + k) of output position l = input (l * S - pd + k, cin) */
static void job_im2col(ubm *m, int tid, int nt, void *arg) {
    (void)m;
    im2coljob *j = arg;
    const int cols = j->ci * j->K;
    int p0, p1;
    split_n(j->np, tid, nt, &p0, &p1);
    for (int p = p0; p < p1; p++)
        for (int l = 0; l < j->lo; l++) {
            float *cr = j->col + ((size_t)p * j->lo + l) * cols;
            for (int cc = 0; cc < j->ci; cc++)
                for (int k = 0; k < j->K; k++) {
                    int src = l * j->S - j->pd + k;
                    cr[cc * j->K + k] = src >= 0 && src < j->li ? j->a[((size_t)p * j->li + src) * j->ci + cc] : 0.0f;
                }
        }
}

typedef struct {
    float *a;
    int np, len, ch, groups;
    const float *w, *b;
    float eps;
} gnjob;

/* GroupNorm + GELU over activations laid out [patch][position][channel], in place. */
static void job_gn(ubm *m, int tid, int nt, void *arg) {
    (void)m;
    gnjob *j = arg;
    const int len = j->len, ch = j->ch, cg = ch / j->groups;
    int p0, p1;
    split_n(j->np, tid, nt, &p0, &p1);
    for (int p = p0; p < p1; p++) {
        float *ap = j->a + (size_t)p * len * ch;
#if UBM_NEON
        float mu[MAX_CH], inv[MAX_CH];
#endif
        for (int g = 0; g < j->groups; g++) {
            double s = 0, ss = 0;
            for (int l = 0; l < len; l++)
                for (int c = g * cg; c < (g + 1) * cg; c++) s += ap[l * ch + c];
            double mean = s / (len * cg);
            for (int l = 0; l < len; l++)
                for (int c = g * cg; c < (g + 1) * cg; c++) {
                    double d = ap[l * ch + c] - mean;
                    ss += d * d;
                }
            float iv = 1.0f / sqrtf((float)(ss / (len * cg)) + j->eps), mf = (float)mean;
#if UBM_NEON
            for (int c = g * cg; c < (g + 1) * cg; c++) mu[c] = mf, inv[c] = iv * j->w[c];
#else
            for (int l = 0; l < len; l++)
                for (int c = g * cg; c < (g + 1) * cg; c++) {
                    float v = (ap[l * ch + c] - mf) * iv * j->w[c] + j->b[c];
                    ap[l * ch + c] = gelu(v);
                }
#endif
        }
#if UBM_NEON
        for (int l = 0; l < len; l++) {
            float *r = ap + (size_t)l * ch;
            int c = 0;
            for (; c + 4 <= ch; c += 4) {
                float32x4_t v = vmlaq_f32(vld1q_f32(j->b + c), vsubq_f32(vld1q_f32(r + c), vld1q_f32(mu + c)), vld1q_f32(inv + c));
                vst1q_f32(r + c, v_gelu(v));
            }
            for (; c < ch; c++) r[c] = gelu((r[c] - mu[c]) * inv[c] + j->b[c]);
        }
#endif
    }
}

/* ---- encode ---------------------------------------------------------------------------------------- */

enum { S_CNN, S_EMBED, S_QKV, S_ATTN, S_WO, S_FFN, S_NORM };

int ubm_encode(ubm *m, const float *x, int nsamples, const float *pos, float *tokens_out, float *registers_out) {
    const int P = m->patch, D = m->dim, F = m->ffn, R = m->nreg;
    if (nsamples <= 0 || nsamples % P || nsamples / P > m->max_patches) return -1;
    const int T = nsamples / P, np = UBM_CHANNELS * T, N = np + R;
    pool *pl = m->pool;
    int64_t cpu0[UBM_MAX_THREADS] = {0};
    cpu0[0] = clock_ns(CLOCK_THREAD_CPUTIME_ID);
    if (pl)
        for (int t = 1; t < pl->n; t++)
            if (pl->has_clk[t]) cpu0[t] = clock_ns(pl->clk[t]);
    int64_t t_start = now_ns(), t = t_start, t2;
    int64_t st[UBM_STAGES] = {0};
#define LAP(s) (t2 = now_ns(), st[s] += t2 - t, t = t2)

    /* 1. patch CNN, all patches at once; activations [patch][position][channel]. Patch i = c * T + t. */
    float *in = m->act[1];
    for (int c = 0; c < UBM_CHANNELS; c++)
        for (int k = 0; k < T; k++) memcpy(in + (size_t)(c * T + k) * P, x + (size_t)c * nsamples + (size_t)k * P, (size_t)P * 4);
    int cur = 1;
    for (int i = 0; i < m->nconv; i++) {
        const int co = m->cout[i], lo = m->len[i + 1], cols = m->cin[i] * m->ker[i];
        im2coljob ij = {m->act[cur], m->col, np, m->len[i], lo, m->cin[i], m->ker[i], m->stride[i], m->pad[i]};
        run(m, job_im2col, &ij);
        float *out = m->act[cur ^ 1];
        mm(m, &m->conv[i], m->conv_b[i], m->col, np * lo, cols, out);
        gnjob gj = {out, np, lo, co, m->groups[i], m->gn_w[i], m->gn_b[i], m->gn_eps};
        run(m, job_gn, &gj);
        cur ^= 1;
    }
    /* flatten each patch channel-major ([channel][position], as torch's flatten(1)), project to D */
    {
        const int co = m->cout[m->nconv - 1], lo = m->len[m->nconv], flat = co * lo;
        const float *a = m->act[cur];
        float *f = m->col;
        for (int p = 0; p < np; p++)
            for (int c = 0; c < co; c++)
                for (int l = 0; l < lo; l++) f[(size_t)p * flat + c * lo + l] = a[((size_t)p * lo + l) * co + c];
        mm(m, &m->proj, m->proj_b, f, np, flat, m->x);
    }
    LAP(S_CNN);

    /* 2. embeddings: channel position (Fourier of MNI xyz, or the learned unknown), time, modality */
    float *es = m->emb, *et = m->emb + (size_t)UBM_CHANNELS * D;
    const float s2pi = (float)(2.0 * M_PI * (double)m->coord_scale);
    for (int c = 0; c < UBM_CHANNELS; c++) {
        const float *pc = pos + c * 3;
        float *e = es + (size_t)c * D;
        memset(e, 0, (size_t)D * 4);
        int zero = pc[0] == 0.0f && pc[1] == 0.0f && pc[2] == 0.0f;
        int invalid = pc[0] == m->invalid && pc[1] == m->invalid && pc[2] == m->invalid;
        if (invalid) continue;
        if (zero && m->unknown) {
            memcpy(e, m->unknown, (size_t)D * 4);
            continue;
        }
        const int nf = m->nfreq;
        for (int d = 0; d < 3; d++) {
            float sc = s2pi * pc[d];
            for (int f = 0; f < nf; f++) {
                float ang = sc * m->freqs[f];
                int is = d * 2 * nf + f, ic = d * 2 * nf + nf + f;
                if (is < D) e[is] = sinf(ang);
                if (ic < D) e[ic] = cosf(ang);
            }
        }
    }
    for (int k = 0; k < T; k++) {
        float tt = (float)k / m->t_freq + m->t_start;
        tt = tt + m->t_offset;
        float *e = et + (size_t)k * D;
        for (int f = 0; f < m->nomega; f++) {
            float ang = tt * m->omega[f];
            e[f] = sinf(ang);
            e[m->nomega + f] = cosf(ang);
        }
    }
    for (int c = 0; c < UBM_CHANNELS; c++)
        for (int k = 0; k < T; k++) {
            float *xi = m->x + (size_t)(c * T + k) * D;
            const float *a = es + (size_t)c * D, *b = et + (size_t)k * D;
            for (int d = 0; d < D; d++) xi[d] = ((xi[d] + a[d]) + b[d]) + m->modality[d];
        }
    if (R) memcpy(m->x + (size_t)np * D, m->registers, (size_t)R * D * 4);
    LAP(S_EMBED);

    /* 3. transformer blocks */
    for (int l = 0; l < m->depth; l++) {
        const layer *y = &m->layers[l];
        rmsnorm(m->x, y->attn_norm, N, D, m->norm_eps, m->xn);
        LAP(S_NORM);
        mmjob qkv = {.count = 3, .w = {&y->wq, &y->wk, &y->wv}, .bias = {NULL, NULL, NULL}, .y = {m->q, m->k, m->v},
                     .x = m->xn, .n = N, .ldx = D};
        run(m, job_mm, &qkv);
#if UBM_NEON
        for (int i = 0; i < N; i++) /* V transposed for the attention's P V panels */
            for (int d = 0; d < D; d++) m->vt[(size_t)d * N + i] = m->v[(size_t)i * D + d];
#endif
        LAP(S_QKV);
        int n_att = N;
        run(m, job_attn, &n_att);
        LAP(S_ATTN);
        mm(m, &y->wo, NULL, m->ao, N, D, m->xn);
        LAP(S_WO);
        for (size_t i = 0; i < (size_t)N * D; i++) m->x[i] += m->xn[i];
        rmsnorm(m->x, y->ffn_norm, N, D, m->norm_eps, m->xn);
        LAP(S_NORM);
        ffnjob fj = {y, N};
        run(m, job_ffn_up, &fj);
        mm(m, &y->w2, NULL, m->h1, N, F, m->xn);
        LAP(S_FFN);
        for (size_t i = 0; i < (size_t)N * D; i++) m->x[i] += m->xn[i];
    }
    rmsnorm(m->x, m->final_norm, N, D, m->norm_eps, m->xn);
    LAP(S_NORM);
#undef LAP
    if (tokens_out) memcpy(tokens_out, m->xn, (size_t)np * D * 4);
    if (registers_out && R) memcpy(registers_out, m->xn + (size_t)np * D, (size_t)R * D * 4);

    m->last_ms = (now_ns() - t_start) / 1e6;
    int64_t cpu = clock_ns(CLOCK_THREAD_CPUTIME_ID) - cpu0[0];
    if (pl)
        for (int k = 1; k < pl->n; k++)
            if (pl->has_clk[k]) cpu += clock_ns(pl->clk[k]) - cpu0[k];
    m->last_cpu_ms = cpu / 1e6;
    for (int s = 0; s < UBM_STAGES; s++) m->stage_ms[s] = st[s] / 1e6;
    return 0;
}
