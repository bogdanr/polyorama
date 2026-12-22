/* The live output of the room: see pse_room.h. */
#define ROOMFX_CORE
#include "roomfx/roomfx.c"

#include "pse.h"
#include "pse_room.h"

#include <fcntl.h>
#include <poll.h>
#include <sound/asound.h>
#include <stdio.h>
#include <sys/ioctl.h>
#include <sys/syscall.h>
#include <unistd.h>

#define RATE_HZ 48000
#define FEED_RING 8192             /* frames, a power of two */
#define FEED_CUSHION 1440          /* 30 ms: what the feed fills before it is heard */
#define CEIL 0.97f

/* ---- state ------------------------------------------------------------------------------------------------ */

static pthread_mutex_t ctl = PTHREAD_MUTEX_INITIALIZER;
static pthread_t thread;
static int opened;
static _Atomic int run_on, tid, st_state, st_error, st_xruns, st_short;
static int card = -1, ch_n, period_n, periods_n;

/* The thread's own. */
static inst_t mix_fx, stem_fx;     /* the synth's stereo (spread as the room's music is); its placed buses */
static float left[CHUNK], right[CHUNK], stem_buf[PSE_ROOM_BUSES][CHUNK];
static float in8[CHUNK * MAX_CH], out8[CHUNK * MAX_CH], outn[CHUNK * MAX_CH];
static int16_t pcm16[CHUNK * MAX_CH];
static float now_gain[PSE_ROOM_BUSES][PSE_ROOM_SPEAKERS], now_volume;
static double sum_env;
static int feed_primed;

/* Set by others, read by the thread: each value on its own (they glide, so a torn set is a step of the glide). */
static _Atomic uint32_t want_gain[PSE_ROOM_BUSES][PSE_ROOM_SPEAKERS], want_volume = 0x3f800000u;
static plan_t next_plan;
static pthread_mutex_t plan_mu = PTHREAD_MUTEX_INITIALIZER;
static _Atomic int plan_new;

static float feed_ring[FEED_RING * MAX_CH];
static _Atomic int64_t feed_w, feed_r;
static _Atomic int feed_on;
static _Atomic int64_t feed_zero;  /* when frame 0 of the feed was (would have been) heard, ns; 0 = not known yet */

static _Atomic int silent;
static float *tee_buf;
static int64_t tee_frames, tee_at;
static _Atomic int tee_state;
static _Atomic int64_t tee_ns;

static _Atomic int64_t st_frames;
static _Atomic uint32_t st_delay_us, st_block_us, st_late_us, st_lim = 0x3f800000u;
static _Atomic uint64_t st_busy_ns;
static int64_t stats_at;

static uint32_t f2u(float f) { uint32_t u; memcpy(&u, &f, 4); return u; }
static float loadf(_Atomic uint32_t *a) { uint32_t u = atomic_load_explicit(a, memory_order_relaxed); return bits_float(u); }
static void maxu(_Atomic uint32_t *a, uint32_t v) { if (v > atomic_load_explicit(a, memory_order_relaxed)) atomic_store_explicit(a, v, memory_order_relaxed); }

static int64_t mono(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
}

/* ---- the sound -------------------------------------------------------------------------------------------- */

static void take_plan(void)
{
    if (!atomic_load_explicit(&plan_new, memory_order_acquire) || pthread_mutex_trylock(&plan_mu) != 0) return;
    mix_fx.plan = next_plan;
    stem_fx.plan = next_plan;
    stem_fx.plan.flags &= ~PLAN_UPMIX;
    atomic_store(&plan_new, 0);
    pthread_mutex_unlock(&plan_mu);
}

static void sound_reset(void)
{
    int b, k;
    memset(&mix_fx, 0, sizeof mix_fx);
    memset(&stem_fx, 0, sizeof stem_fx);
    mix_fx.ch = stem_fx.ch = MAX_CH;
    mix_fx.lim = stem_fx.lim = 1.f;
    state_reset(&mix_fx);
    state_reset(&stem_fx);
    sum_env = 1.0;
    feed_primed = 0;
    now_volume = loadf(&want_volume);
    for (b = 0; b < PSE_ROOM_BUSES; b++) for (k = 0; k < PSE_ROOM_SPEAKERS; k++) now_gain[b][k] = loadf(&want_gain[b][k]);
}

/* The next n (at most CHUNK) frames of the room in the card's channels. */
static void block(float *restrict out, int n)
{
    float *sp[PSE_ROOM_BUSES] = {stem_buf[0], stem_buf[1], stem_buf[2], stem_buf[3]};
    int i, b, k, c, got;
    const int ch = ch_n;

    take_plan();
    got = pse_pull(left, right, sp, n);

    memset(in8, 0, (size_t)n * MAX_CH * sizeof(float));
    for (i = 0; i < n; i++) { in8[i * MAX_CH] = left[i]; in8[i * MAX_CH + 1] = right[i]; }
    run(&mix_fx, in8, out8, n, 0);

    memset(in8, 0, (size_t)n * MAX_CH * sizeof(float));
    for (b = 0; b < PSE_ROOM_BUSES; b++) for (k = 0; k < PSE_ROOM_SPEAKERS; k++) {
        const float g0 = now_gain[b][k], w = loadf(&want_gain[b][k]);
        float g1 = g0 + (w - g0) * 0.3f;             /* about 10 ms to go there */
        if (fabsf(w - g1) < 1e-4f) g1 = w;
        now_gain[b][k] = g1;
        if (got <= 0 || !(got & (1 << b)) || (g0 == 0.f && g1 == 0.f)) continue;
        {
            const float *restrict s = stem_buf[b];
            float *restrict d = in8 + k;
            const float step = (g1 - g0) / (float)n;
            float g = g0;
            for (i = 0; i < n; i++) { g += step; d[i * MAX_CH] += s[i] * g; }
        }
    }
    run(&stem_fx, in8, out8, n, 1);

    for (i = 0; i < n; i++) for (c = 0; c < ch; c++) out[i * ch + c] = out8[i * MAX_CH + c];

    /* What the agent mixed. */
    {
        const int64_t w = atomic_load_explicit(&feed_w, memory_order_acquire);
        int64_t r = atomic_load_explicit(&feed_r, memory_order_relaxed);
        const int on = atomic_load_explicit(&feed_on, memory_order_relaxed);
        int m = (int)(w - r < n ? w - r : n);
        if (!feed_primed && on && w - r < FEED_CUSHION) m = 0;
        else if (m > 0) feed_primed = 1;
        for (i = 0; i < m; i++, r++) {
            const float *s = feed_ring + (r & (FEED_RING - 1)) * ch;
            for (c = 0; c < ch; c++) out[i * ch + c] += s[c];
        }
        atomic_store_explicit(&feed_r, r, memory_order_release);
        if (feed_primed && m < n) { feed_primed = 0; if (on) atomic_fetch_add(&st_short, 1); }
    }

    /* One limiter for the sum, as RoomMix's, and the volume. */
    {
        const double release = mix_fx.plan.release;
        const float want = loadf(&want_volume), v0 = now_volume;
        float v1 = v0 + (want - v0) * 0.3f, top = 0, lowest = 1.f;
        double env = sum_env;
        if (fabsf(want - v1) < 1e-4f) v1 = want;
        now_volume = v1;
        for (i = 0; i < n * ch; i++) { const float a = fabsf(out[i]); if (a > top) top = a; }
        if (env < 1.0 || top > CEIL) {
            for (i = 0; i < n; i++) {
                float peak = 0;
                for (c = 0; c < ch; c++) { const float a = fabsf(out[i * ch + c]); if (a > peak) peak = a; }
                {
                    const double to = peak * env > CEIL ? CEIL / (double)peak : 1.0;
                    env = to < env ? to : env + (1.0 - env) * release;
                }
                for (c = 0; c < ch; c++) out[i * ch + c] *= (float)env;
                if ((float)env < lowest) lowest = (float)env;
            }
            if (env > 0.99999) env = 1.0;
            sum_env = env;
        }
        if (mix_fx.lim < lowest) lowest = mix_fx.lim;
        if (stem_fx.lim < lowest) lowest = stem_fx.lim;
        mix_fx.lim = stem_fx.lim = 1.f;
        if (lowest < loadf(&st_lim)) atomic_store_explicit(&st_lim, f2u(lowest), memory_order_relaxed);
        if (v0 != 1.f || v1 != 1.f) for (i = 0; i < n; i++) {
            const float g = v0 + (v1 - v0) * (float)(i + 1) / (float)n;
            for (c = 0; c < ch; c++) out[i * ch + c] *= g;
        }
    }
}

/* ---- the card --------------------------------------------------------------------------------------------- */

static struct snd_interval *iv(struct snd_pcm_hw_params *p, int n) { return &p->intervals[n - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL]; }

static void hw_mask(struct snd_pcm_hw_params *p, int n, unsigned bit)
{
    struct snd_mask *m = &p->masks[n - SNDRV_PCM_HW_PARAM_FIRST_MASK];
    memset(m->bits, 0, sizeof m->bits);
    m->bits[bit >> 5] = 1u << (bit & 31);
}

static void hw_set(struct snd_pcm_hw_params *p, int n, unsigned v) { iv(p, n)->min = iv(p, n)->max = v; iv(p, n)->integer = 1; }

static int card_setup(int fd, int ch, int period, int periods)
{
    struct snd_pcm_hw_params h;
    struct snd_pcm_sw_params s;
    const unsigned size = (unsigned)(period * periods);
    int n;
    memset(&h, 0, sizeof h);
    for (n = SNDRV_PCM_HW_PARAM_FIRST_MASK; n <= SNDRV_PCM_HW_PARAM_LAST_MASK; n++)
        memset(h.masks[n - SNDRV_PCM_HW_PARAM_FIRST_MASK].bits, 0xff, sizeof h.masks[0].bits);
    for (n = SNDRV_PCM_HW_PARAM_FIRST_INTERVAL; n <= SNDRV_PCM_HW_PARAM_LAST_INTERVAL; n++) iv(&h, n)->max = ~0u;
    h.rmask = ~0u;
    h.info = ~0u;
    hw_mask(&h, SNDRV_PCM_HW_PARAM_ACCESS, SNDRV_PCM_ACCESS_RW_INTERLEAVED);
    hw_mask(&h, SNDRV_PCM_HW_PARAM_FORMAT, SNDRV_PCM_FORMAT_S16_LE);
    hw_mask(&h, SNDRV_PCM_HW_PARAM_SUBFORMAT, SNDRV_PCM_SUBFORMAT_STD);
    hw_set(&h, SNDRV_PCM_HW_PARAM_CHANNELS, (unsigned)ch);
    hw_set(&h, SNDRV_PCM_HW_PARAM_RATE, RATE_HZ);
    hw_set(&h, SNDRV_PCM_HW_PARAM_PERIOD_SIZE, (unsigned)period);
    hw_set(&h, SNDRV_PCM_HW_PARAM_PERIODS, (unsigned)periods);
    if (ioctl(fd, SNDRV_PCM_IOCTL_HW_PARAMS, &h) < 0) return -errno;
    memset(&s, 0, sizeof s);
    s.period_step = 1;
    s.avail_min = (unsigned)period;
    s.start_threshold = size;
    s.stop_threshold = size;
    s.boundary = size;
    while (s.boundary * 2 <= 0x3fffffffu - size) s.boundary *= 2;
    if (ioctl(fd, SNDRV_PCM_IOCTL_SW_PARAMS, &s) < 0) return -errno;
    if (ioctl(fd, SNDRV_PCM_IOCTL_PREPARE) < 0) return -errno;
    return 0;
}

static int card_write(const int16_t *p, int n)
{
    struct snd_xferi x = {.buf = (void *)p, .frames = (snd_pcm_uframes_t)n};
    return ioctl(card, SNDRV_PCM_IOCTL_WRITEI_FRAMES, &x) < 0 ? -errno : 0;
}

/* Filled with silence to the brim but one block, so the next write starts it. */
static int card_fill(void)
{
    static const int16_t none[CHUNK * MAX_CH];
    int k, r;
    if (ioctl(card, SNDRV_PCM_IOCTL_PREPARE) < 0) return -errno;
    for (k = 0; k < periods_n - 1; k++) if ((r = card_write(none, period_n)) != 0) return r;
    return 0;
}

/* It ran dry again within half a minute: one block more in hand from here on, up to six (16 ms). In the gap that is
 * there anyway, so it costs nothing more; the agent reads the number and starts with it the next time. */
static int deeper(int64_t *before)
{
    const int64_t t = mono();
    const int again = *before && t - *before < 30000000000LL;
    if (atomic_load(&st_frames) < 2 * RATE_HZ) return 0;   /* a scene is still opening: says nothing of the music */
    *before = t;
    if (!again || periods_n >= 6) return 0;
    ioctl(card, SNDRV_PCM_IOCTL_DROP);
    ioctl(card, SNDRV_PCM_IOCTL_HW_FREE);
    if (card_setup(card, ch_n, period_n, periods_n + 1) == 0) periods_n++;
    else card_setup(card, ch_n, period_n, periods_n);
    *before = 0;
    return 1;
}

static void *room_thread(void *arg)
{
    const int n = period_n, ch = ch_n;
    double off = 0;                 /* heard ns = frame / rate + off, smoothed: the card counts in USB's milliseconds */
    int known = 0, r, i;
    int64_t last = 0, dry_at = 0;
    int64_t lasts_to = 0;           /* when the card has played all it was given */
    (void)arg;
    atomic_store(&tid, (int)syscall(SYS_gettid));
    r = card_fill();
    while (atomic_load_explicit(&run_on, memory_order_relaxed)) {
        struct pollfd pf = {.fd = card, .events = POLLOUT | POLLERR | POLLNVAL};
        int64_t t0, t1;
        snd_pcm_sframes_t delay = 0;
        if (r == -EPIPE || r == -ESTRPIPE) {
            atomic_fetch_add(&st_xruns, 1);
            known = 0;
            last = lasts_to = 0;
            deeper(&dry_at);
            r = card_fill();
        }
        if (r != 0) break;
        /* Wait for room first and make the block after, so what is played is as fresh as it can be. */
        if (poll(&pf, 1, 1000) <= 0) { r = -EIO; break; }
        if (pf.revents & (POLLERR | POLLNVAL | POLLHUP)) {
            struct snd_pcm_status s;
            memset(&s, 0, sizeof s);
            r = ioctl(card, SNDRV_PCM_IOCTL_STATUS, &s) < 0 ? -errno : s.state == SNDRV_PCM_STATE_XRUN ? -EPIPE : s.state == SNDRV_PCM_STATE_DISCONNECTED ? -ENODEV : -EIO;
            if (r != -EPIPE) break;
            continue;
        }
        t0 = mono();
        if (last) { const int64_t late = t0 - last - (int64_t)n * 1000000000LL / RATE_HZ; if (late > 0) maxu(&st_late_us, (uint32_t)(late / 1000)); }
        last = t0;
        block(outn, n);
        if (atomic_load_explicit(&tee_state, memory_order_acquire) == 1) {
            int64_t m = tee_frames - tee_at < n ? tee_frames - tee_at : n;
            memcpy(tee_buf + tee_at * ch, outn, (size_t)m * (size_t)ch * sizeof(float));
            tee_at += m;
        }
        if (atomic_load_explicit(&silent, memory_order_relaxed)) memset(pcm16, 0, (size_t)(n * ch) * 2);
        else for (i = 0; i < n * ch; i++) {
            const float v = outn[i] * 32767.f;
            pcm16[i] = (int16_t)(v >= 32767.f ? 32767 : v <= -32767.f ? -32767 : lrintf(v));
        }
        r = card_write(pcm16, n);
        t1 = mono();
        /* The USB driver fills a gap with silence and says nothing of it (p3: 97 ms away, no underrun reported), so
         * the clock tells: this block came after the last one had been played. */
        if (r == 0 && lasts_to && t1 > lasts_to) {
            atomic_fetch_add(&st_xruns, 1);
            known = 0;
            if (deeper(&dry_at)) { last = lasts_to = 0; r = card_fill(); continue; }
        }
        if (r == 0 && ioctl(card, SNDRV_PCM_IOCTL_DELAY, &delay) == 0 && delay >= 0) {
            const int64_t frame = pse_rendered_frames();
            lasts_to = t1 + (int64_t)delay * 1000000000LL / RATE_HZ;
            const double o = (double)(t1 + (int64_t)delay * 1000000000LL / RATE_HZ) - (double)frame * 1e9 / RATE_HZ;
            if (!known || fabs(o - off) > 8e6) { off = o; known = 1; } else off += (o - off) * 0.02;
            pse_note_presentation(frame, (int64_t)((double)frame * 1e9 / RATE_HZ + off));
            atomic_store_explicit(&feed_zero, !feed_primed ? 0 : (int64_t)((double)(frame - atomic_load(&feed_r)) * 1e9 / RATE_HZ + off), memory_order_release);
            {
                const double d = (double)frame * 1e9 / RATE_HZ + off - (double)t1;
                atomic_store_explicit(&st_delay_us, d > 0 ? (uint32_t)(d / 1e3) : 0, memory_order_relaxed);
                if (atomic_load_explicit(&tee_state, memory_order_relaxed) == 1) {
                    if (tee_at <= n) atomic_store(&tee_ns, t1 + (int64_t)d - (int64_t)n * 1000000000LL / RATE_HZ);
                    if (tee_at >= tee_frames) atomic_store_explicit(&tee_state, 2, memory_order_release);
                }
                pse_note_output(n, n * periods_n, n * periods_n, atomic_load(&st_xruns), 12, 0, d / 1e6);
            }
        }
        atomic_fetch_add_explicit(&st_frames, n, memory_order_relaxed);
        atomic_fetch_add_explicit(&st_busy_ns, (uint64_t)(t1 - t0), memory_order_relaxed);
        maxu(&st_block_us, (uint32_t)((t1 - t0) / 1000));
    }
    if (r != 0) { atomic_store(&st_error, -r); atomic_store(&st_state, 2); }
    return NULL;
}

/* ---- control ---------------------------------------------------------------------------------------------- */

int pse_room_plan(const uint8_t *plan, int plan_len)
{
    plan_t p;
    if (!plan || plan_parse(plan, (uint32_t)plan_len, &p) != 0) return -EINVAL;
    pthread_mutex_lock(&plan_mu);
    next_plan = p;
    atomic_store_explicit(&plan_new, 1, memory_order_release);
    pthread_mutex_unlock(&plan_mu);
    return 0;
}

static void begin(int channels)
{
    ch_n = channels;
    atomic_store(&feed_w, 0);
    atomic_store(&feed_r, 0);
    atomic_store(&feed_on, 0);
    atomic_store(&feed_zero, 0);
    atomic_store(&st_xruns, 0);
    atomic_store(&st_short, 0);
    atomic_store(&st_frames, 0);
    atomic_store(&st_error, 0);
    atomic_store(&st_delay_us, 0);
    sound_reset();
    take_plan();
}

int pse_room_open(const char *node, int channels, int period, int periods, const uint8_t *plan, int plan_len)
{
    int r;
    pthread_attr_t a;
    if (channels < 2 || channels > MAX_CH || period < 32 || period > CHUNK || periods < 2 || periods > 16) return -EINVAL;
    pthread_mutex_lock(&ctl);
    if (opened) { pthread_mutex_unlock(&ctl); return -EALREADY; }
    r = pse_room_plan(plan, plan_len);
    if (r == 0 && next_plan.need > channels) r = -EINVAL;
    if (r == 0) {
        card = open(node, O_RDWR | O_NONBLOCK | O_CLOEXEC);
        if (card < 0) r = -errno;
        else {
            fcntl(card, F_SETFL, fcntl(card, F_GETFL) & ~O_NONBLOCK);
            r = card_setup(card, channels, period, periods);
        }
    }
    if (r == 0) {
        period_n = period;
        periods_n = periods;
        begin(channels);
        atomic_store(&run_on, 1);
        atomic_store(&tid, 0);
        atomic_store(&st_state, 1);
        stats_at = mono();
        pthread_attr_init(&a);
        pthread_attr_setstacksize(&a, 512 * 1024);
        if (pthread_create(&thread, &a, room_thread, NULL) != 0) r = -EAGAIN;
        else {
            opened = 1;
#ifdef __ANDROID__
            pthread_setname_np(thread, "room-live");
#endif
        }
        pthread_attr_destroy(&a);
    }
    if (r != 0) { if (card >= 0) close(card); card = -1; atomic_store(&st_state, 0); }
    pthread_mutex_unlock(&ctl);
    return r;
}

void pse_room_close(void)
{
    pthread_mutex_lock(&ctl);
    if (opened) {
        atomic_store(&run_on, 0);
        pthread_join(thread, NULL);
        ioctl(card, SNDRV_PCM_IOCTL_DROP);
        close(card);
        card = -1;
        opened = 0;
        atomic_store(&tid, 0);
        atomic_store(&st_state, 0);
        if (atomic_load(&tee_state) == 1) { free(tee_buf); tee_buf = NULL; atomic_store(&tee_state, 0); }
    }
    pthread_mutex_unlock(&ctl);
}

int pse_room_tid(void) { return atomic_load(&tid); }

void pse_room_place(int bus, const float *gains)
{
    int k;
    if (bus < 4 || bus >= 4 + PSE_ROOM_BUSES) return;
    for (k = 0; k < PSE_ROOM_SPEAKERS; k++) {
        const float g = gains && isfinite(gains[k]) ? gains[k] : 0.f;
        atomic_store_explicit(&want_gain[bus - 4][k], f2u(g), memory_order_relaxed);
    }
}

void pse_room_volume(float v) { atomic_store(&want_volume, f2u(v >= 0.f && v <= 1.f ? v : v > 1.f ? 1.f : 0.f)); }

int pse_room_feed(const float *pcm, int frames)
{
    const int64_t w = atomic_load_explicit(&feed_w, memory_order_relaxed), r = atomic_load_explicit(&feed_r, memory_order_acquire);
    const int ch = ch_n;
    int i, n = (int)(FEED_RING - (w - r));
    if (atomic_load(&st_state) != 1 || !pcm) return -1;
    if (n > frames) n = frames;
    for (i = 0; i < n; i++) memcpy(feed_ring + ((w + i) & (FEED_RING - 1)) * ch, pcm + i * ch, (size_t)ch * sizeof(float));
    atomic_store_explicit(&feed_w, w + n, memory_order_release);
    return n;
}

int64_t pse_room_feed_heard(void)
{
    const int64_t z = atomic_load_explicit(&feed_zero, memory_order_acquire);
    return z ? z + (int64_t)((double)atomic_load(&feed_w) * 1e9 / RATE_HZ) : 0;
}

void pse_room_feed_on(int on) { atomic_store(&feed_on, on != 0); }

void pse_room_stats(pse_room_stats_t *s, int reset)
{
    const int64_t t = mono();
    memset(s, 0, sizeof *s);
    pthread_mutex_lock(&ctl);
    s->state = atomic_load(&st_state);
    s->error = atomic_load(&st_error);
    s->period = period_n;
    s->periods = periods_n;
    s->channels = ch_n;
    s->xruns = atomic_load(&st_xruns);
    s->feed_short = atomic_load(&st_short);
    s->feed_waiting = (int)(atomic_load(&feed_w) - atomic_load(&feed_r));
    s->delay_ms = atomic_load(&st_delay_us) / 1e3;
    s->block_max_us = atomic_load(&st_block_us);
    s->late_max_us = atomic_load(&st_late_us);
    s->cpu_pct = t > stats_at ? (double)atomic_load(&st_busy_ns) * 100.0 / (double)(t - stats_at) : 0;
    s->limiter = loadf(&st_lim);
    s->frames = atomic_load(&st_frames);
    if (reset) {
        atomic_store(&st_block_us, 0);
        atomic_store(&st_late_us, 0);
        atomic_store(&st_busy_ns, 0);
        atomic_store(&st_lim, f2u(1.f));
        stats_at = t;
    }
    pthread_mutex_unlock(&ctl);
}

void pse_room_silent(int on) { atomic_store(&silent, on != 0); }

int pse_room_tee_start(int seconds)
{
    int r = -1;
    pthread_mutex_lock(&ctl);
    if (opened && atomic_load(&tee_state) != 1 && seconds > 0 && seconds <= 120) {
        free(tee_buf);
        tee_frames = (int64_t)seconds * RATE_HZ;
        tee_at = 0;
        tee_buf = calloc((size_t)tee_frames * (size_t)ch_n, sizeof(float));
        if (tee_buf) {
            /* (touched here, so the thread meets no page for the first time) */
            memset(tee_buf, 0, (size_t)tee_frames * (size_t)ch_n * sizeof(float));
            atomic_store_explicit(&tee_state, 1, memory_order_release);
            r = 0;
        } else atomic_store(&tee_state, 0);
    }
    pthread_mutex_unlock(&ctl);
    return r;
}

int pse_room_tee_state(int64_t *heard_ns)
{
    if (heard_ns) *heard_ns = atomic_load(&tee_ns);
    return atomic_load_explicit(&tee_state, memory_order_acquire);
}

int pse_room_tee_take(int fd)
{
    int r = -1;
    pthread_mutex_lock(&ctl);
    if (atomic_load(&tee_state) == 2 && tee_buf) {
        const char *p = (const char *)tee_buf;
        size_t left_b = (size_t)tee_frames * (size_t)ch_n * sizeof(float);
        while (left_b) { const ssize_t k = write(fd, p, left_b); if (k <= 0) break; p += k; left_b -= (size_t)k; }
        r = left_b ? -1 : (int)tee_frames;
        free(tee_buf);
        tee_buf = NULL;
        atomic_store(&tee_state, 0);
    }
    pthread_mutex_unlock(&ctl);
    return r;
}

void pse_room_test_begin(int channels, const uint8_t *plan, int plan_len)
{
    pse_room_plan(plan, plan_len);
    begin(channels);
    atomic_store(&st_state, 1);
}

void pse_room_test_block(float *out, int n) { block(out, n); }
