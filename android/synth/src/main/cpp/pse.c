/* Polyorama synth engine: queue, render, clock and analysis tap around AMY. See pse.h. */
#include "pse.h"
#include "amy.h"
#include "amy_midi.h"

#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <math.h>

#define QBYTES (64 * 1024)          /* pending wire/MIDI bytes */
#define Q_WIRE 0
#define Q_MIDI 1
#define Q_WIRE_AT 2                 /* [u64 LE ms][wire NUL] */
#define Q_UNLOAD 3                  /* [u16 LE preset] */

static pthread_mutex_t qmu = PTHREAD_MUTEX_INITIALIZER;
static uint8_t qbuf[QBYTES];        /* entries: [kind u8][len u16 LE][bytes] */
static int qlen;
static uint8_t qscratch[QBYTES];    /* render-thread copy, so the lock is held for one memcpy */

static pthread_mutex_t ctlmu = PTHREAD_MUTEX_INITIALIZER; /* start/stop */
static int running, out_kind;
static pse_config ocfg;                /* what the engine was started with */
static char last_error[160];

/* Render state: render thread only. */
static int16_t left_block[AMY_BLOCK_SIZE * AMY_NCHANS];
static int left_pos = AMY_BLOCK_SIZE;  /* frames of left_block already consumed */

/* Tap: mono mix, written by the render thread, read by anyone. Static, so a reader racing
 * pse_stop() never touches freed memory. */
#define TAP_MAX (1 << 16)
static float tap_buf[TAP_MAX];
#define BUS_RING 8192
static _Atomic uint32_t bus_ring[4][BUS_RING];
static _Atomic int64_t bus_written[4];
static _Atomic int bus_capture;
/* The captured buses of the block in left_block, for pse_pull (render thread only); a bit per bus that has one. */
static float stem_block[4][AMY_BLOCK_SIZE];
static int stem_live;

/* Light analysis is passive. Separate storage and enable flag from room redirect/capture.
 * One render core on Android/host AMY; no allocation, JNI, locks or network on this path.
 * Source tap is AFTER native envelopes, BEFORE the root filter/drive. */
#define LIGHT_RING 1024
#define LIGHT_POINTS 64
static _Atomic int light_enabled;
static float light_scratch[4][3][AMY_BLOCK_SIZE];
/* Keep only display points; accumulate RMS uniformly per audio block instead of
 * rescanning twelve 1024-sample windows in one callback. No reader handshake. */
static float light_history[4][3][LIGHT_POINTS];
static double light_energy[4][3];
static unsigned light_cursor;
static _Atomic uint32_t light_values[4 * 3 * (LIGHT_POINTS + 1)];
static _Atomic unsigned light_sequence;
static _Atomic uint64_t light_last_sound_ms;
extern void (*amy_light_observer)(uint16_t, uint8_t, const SAMPLE*, uint16_t);
/* VMS-1 taps (below): the watched bus, and this block's sound after the envelope and before the filter. */
static _Atomic int taps_bus = -1;
static float taps_env[AMY_BLOCK_SIZE];

void pse_light_enable(int enabled) {
    if(enabled)atomic_store(&light_last_sound_ms,pse_clock_ms());
    atomic_store(&light_enabled, enabled != 0);
}
uint64_t pse_light_silence_ms(void) {
    uint64_t now=pse_clock_ms(),last=atomic_load(&light_last_sound_ms);
    return now>=last?now-last:0;
}
static void observe_light(uint16_t bus, uint8_t stage, const SAMPLE *buf, uint16_t len) {
    if (stage == 0 && len <= AMY_BLOCK_SIZE && (int)bus == atomic_load_explicit(&taps_bus, memory_order_relaxed))
        for (int i = 0; i < len; ++i) taps_env[i] += S2F(buf[i]);
    if (bus < 4 || bus > 11 || stage > 1 || !atomic_load_explicit(&light_enabled,memory_order_relaxed)) return;
    float *dst=light_scratch[(bus-4)%4][stage];
    for(int i=0;i<len;++i) dst[i]+=S2F(buf[i]);
}
static void light_publish(void) {
    if(!atomic_load_explicit(&light_enabled,memory_order_relaxed))return;
    for(int p=0;p<4;++p)for(int st=0;st<3;++st) {
        const float *samples=light_scratch[p][st];double sum=0;
        for(int i=0;i<AMY_BLOCK_SIZE;++i)sum+=(double)samples[i]*samples[i];
        light_energy[p][st]+=sum;
        for(int i=0;i<AMY_BLOCK_SIZE;i+=LIGHT_RING/LIGHT_POINTS)
            light_history[p][st][((light_cursor+i)/(LIGHT_RING/LIGHT_POINTS))&(LIGHT_POINTS-1)]=samples[i];
    }
    light_cursor+=AMY_BLOCK_SIZE;
    /* Publish every 8 blocks (~21 ms). Readers get independent, bounded snapshots. */
    if(light_cursor % LIGHT_RING)return;
    atomic_fetch_add_explicit(&light_sequence,1,memory_order_acq_rel);
    for(int p=0;p<4;++p)for(int st=0;st<3;++st) {
        float values[LIGHT_POINTS+1];
        values[0]=(float)sqrt(light_energy[p][st]/LIGHT_RING);
        light_energy[p][st]=0;
        if(st==2 && values[0]>.00001f)atomic_store_explicit(&light_last_sound_ms,pse_clock_ms(),memory_order_relaxed);
        for(int i=0;i<LIGHT_POINTS;++i)values[i+1]=light_history[p][st][i];
        for(int i=0;i<=LIGHT_POINTS;++i) { uint32_t bits;memcpy(&bits,&values[i],sizeof bits);atomic_store_explicit(&light_values[(p*3+st)*(LIGHT_POINTS+1)+i],bits,memory_order_relaxed); }
    }
    atomic_fetch_add_explicit(&light_sequence,1,memory_order_release);
}
int pse_light_read(float *dst,int count) {
    const int n=4*3*(LIGHT_POINTS+1);
    if(count<n || !dst || !atomic_load(&light_enabled))return 0;
    for(int tries=0;tries<3;++tries) {
        unsigned before=atomic_load_explicit(&light_sequence,memory_order_acquire);if(before&1)continue;
        for(int i=0;i<n;++i) { uint32_t bits=atomic_load_explicit(&light_values[i],memory_order_relaxed);memcpy(&dst[i],&bits,sizeof bits); }
        if(before==atomic_load_explicit(&light_sequence,memory_order_acquire))return n;
    }
    return 0;
}


void pse_bus_capture(int enabled) { atomic_store(&bus_capture, enabled != 0); }

/* The desk of the instrument buses 4..7 (drums, bass, sampler, the drum being looked at), told by a message of our own:
 *     "#desk <pump 0..1> <ms> <glue 0..1>"
 * Glue: each bus is brought up and its peaks are rounded off (a drum's more than the others'), so that a mix is as loud
 * as records are and still never clips hard. Pump: every strike of the kick ("i40l<level>" on its way to AMY, so to the
 * very block) turns bass and sampler down, and they come back over <ms>: what makes a four-to-the-floor breathe.
 * In the block it is heard in: no latency. Render thread only; both at 0 leave the sound bit for bit as it was. */
#define DUCKS 8
static float desk_pump, desk_glue, desk_ms = 300.f;
static uint64_t duck_at[DUCKS];         /* strikes on their way, AMY ms; 0 = free */
static float duck_t = 1.f, duck_from = 1.f, duck_now = 1.f, duck_gain[AMY_BLOCK_SIZE];

static void desk_reset(void) { desk_pump = desk_glue = 0.f; desk_ms = 300.f; duck_t = duck_from = duck_now = 1.f; memset(duck_at, 0, sizeof duck_at); }

/* A message that is ours (true: AMY never sees it), or a strike of the kick to remember. */
static int desk_hears(const char *w, uint64_t at) {
    if (!strncmp(w, "#desk ", 6)) {
        float p = 0.f, ms = 300.f, g = 0.f;
        if (sscanf(w + 6, "%f %f %f", &p, &ms, &g) == 3) {
            desk_pump = p < 0.f ? 0.f : p > 1.f ? 1.f : p; desk_ms = ms < 60.f ? 60.f : ms > 1000.f ? 1000.f : ms; desk_glue = g < 0.f ? 0.f : g > 1.f ? 1.f : g;
        }
        return 1;
    }
    if (desk_pump > 0.f && !strncmp(w, "i40l", 4) && strtof(w + 4, NULL) > 0.2f)
        for (int i = 0; i < DUCKS; i++) if (!duck_at[i]) { duck_at[i] = at ? at : 1; break; }
    return 0;
}

/* Once a block, before the buses: how far the others are down, sample by sample. */
static void desk_block(void) {
    uint64_t now = amy_sysclock64(); int struck = 0;
    for (int i = 0; i < DUCKS; i++) if (duck_at[i] && duck_at[i] <= now) { duck_at[i] = 0; struck = 1; }
    if (struck) { duck_t = 0.f; duck_from = duck_now; }
    float step = 1000.f / (desk_ms * AMY_SAMPLE_RATE), low = 1.f - 0.9f * desk_pump, in = 0.004f * 1000.f / desk_ms;
    for (int i = 0; i < AMY_BLOCK_SIZE; i++) {
        if (duck_t >= 1.f) duck_now = 1.f;
        else {
            float t = duck_t;
            if (t < in) duck_now = duck_from + (low - duck_from) * (t / in);           /* 4 ms down: no click */
            else { float u = (t - in) / (1.f - in); u = u * u * (3.f - 2.f * u); duck_now = low + (1.f - low) * u; }
            duck_t += step;
        }
        duck_gain[i] = duck_now;
    }
}

/* Straight up to [knee], then rounded towards [top]. */
static inline float desk_round(float x, float knee, float top) {
    float a = fabsf(x); if (a <= knee) return x;
    float r = top - knee, u = (a - knee) / r; a = knee + r * (u / (1.f + u));
    return x < 0.f ? -a : a;
}

static void desk_bus(uint16_t bus, SAMPLE *buf, int len) {
    int drums = bus == 4 || bus == 7; float vol = 0.1f * amy_global.volume[bus];
    if (bus == 4) desk_block();
    if (vol <= 0.f || (desk_glue <= 0.f && (drums || desk_pump <= 0.f))) return;
    float up = 1.f + desk_glue * (drums ? 1.3f : bus == 5 ? 0.9f : 1.0f), knee = drums ? 0.45f : 0.30f, top = drums ? 0.92f : 0.62f;
    /* (the rounding is of what will be heard: the bus after its volume; turned down it is only quieter) */
    float loud = vol > 0.1f ? vol : 0.1f, back = 1.f / loud;
    for (int c = 0; c < AMY_NCHANS; ++c) for (int i = 0; i < len; ++i) {
        float v = S2F(buf[i + c * len]) * loud;
        if (desk_glue > 0.f) v = desk_round(v * up, knee, top);
        if (!drums && i < AMY_BLOCK_SIZE) v *= duck_gain[i];
        buf[i + c * len] = F2S(v * back);
    }
}

static void capture_bus(uint16_t bus, SAMPLE *buf, uint16_t len) {
    if (bus >= 4 && bus <= 7) desk_bus(bus, buf, len);
    if(bus>=4 && bus<=11 && atomic_load_explicit(&light_enabled,memory_order_relaxed)) {
        float *dst=light_scratch[(bus-4)%4][2];
        float scale=0.1f*amy_global.volume[bus]/AMY_NCHANS;
        for(int i=0;i<len;++i)for(int c=0;c<AMY_NCHANS;++c)dst[i]+=scale*S2F(buf[i+c*len]);
    }
    if (bus < 4 || bus > 7 || !atomic_load_explicit(&bus_capture, memory_order_relaxed)) return;
    int b = bus - 4;
    int64_t w = atomic_load_explicit(&bus_written[b], memory_order_relaxed);
    float gain = 0.1f * amy_global.volume[bus];
    stem_live |= 1 << b;
    for (int i = 0; i < len; ++i) {
        float v = 0.f;
        for (int c = 0; c < AMY_NCHANS; ++c) v += S2F(buf[i + c * len]);
        v *= gain / AMY_NCHANS;
        if (i < AMY_BLOCK_SIZE) stem_block[b][i] = v;
        uint32_t bits; memcpy(&bits, &v, sizeof bits);
        atomic_store_explicit(&bus_ring[b][(w+i) & (BUS_RING-1)], bits, memory_order_relaxed);
    }
    atomic_store_explicit(&bus_written[b], w+len, memory_order_release);
    memset(buf, 0, sizeof(SAMPLE) * len * AMY_NCHANS);
}

/* Diagnostic output gate: synthesis, clocks and analysis stay live. */
static _Atomic int output_muted;
void pse_output_mute(int enabled) { atomic_store(&output_muted, enabled != 0); }
int pse_output_muted(void) { return atomic_load(&output_muted); }

/* The room's output renders the synth itself (pse_pull): see pse.h. rendermu keeps a pull and a start or stop of the
 * engine apart; the puller only try-locks it, so it never waits. */
static pthread_mutex_t rendermu = PTHREAD_MUTEX_INITIALIZER;
static _Atomic int external;
int pse_external_on(void) { return atomic_load(&external); }

int pse_bus_read(int bus, float *dst, int frames, int64_t *cursor) {
    if (bus < 4 || bus > 7 || frames <= 0 || !cursor || !dst) return 0;
    int b = bus - 4;
    int64_t end = atomic_load_explicit(&bus_written[b], memory_order_acquire);
    int64_t at = *cursor;
    if (at < 0 || at > end || at < end-BUS_RING) at = end > frames ? end-frames : 0;
    int n = (int)(end-at); if (n > frames) n = frames;
    for (int i=0; i<n; ++i) {
        uint32_t bits = atomic_load_explicit(&bus_ring[b][(at+i) & (BUS_RING-1)], memory_order_relaxed);
        memcpy(&dst[i], &bits, sizeof bits);
    }
    *cursor = at+n;
    if (pse_output_muted()) memset(dst, 0, (size_t)n * sizeof(float));
    return n;
}

/* VMS-1 taps (plan VMS-1 v1, 6.4): the sound of one bus at five points of its way, as mono PCM.
 * 0 the oscillators before the envelope (the chain sum of every SILENT root on the bus),
 * 1 after envelope and filter (the bus before its effects), 2 after drive, 3 after echo, 4 after reverb,
 * 5 after the envelope and before the filter (every voice on the bus).
 * One writer (the render thread), any reader. The stages of a block are written first and the
 * frame counter is published last, so a reader that sees the counter sees whole blocks. Passive:
 * nothing here changes the audio (vms_tap_test.c). */
#define TAPS_STAGES 6
#define TAPS_RING 16384
extern void (*amy_journey_observer)(uint16_t, uint8_t, const SAMPLE *, uint16_t);
static _Atomic int64_t taps_written;
static _Atomic uint32_t taps_ring[TAPS_STAGES][TAPS_RING];
static float taps_osc[AMY_BLOCK_SIZE];      /* render thread: this block's oscillator sum */

static void taps_put(int stage, int64_t w, const float *v, int len) {
    for (int i = 0; i < len; ++i) {
        uint32_t bits; memcpy(&bits, &v[i], sizeof bits);
        atomic_store_explicit(&taps_ring[stage][(w + i) & (TAPS_RING - 1)], bits, memory_order_relaxed);
    }
}

static void taps_observe(uint16_t bus, uint8_t stage, const SAMPLE *buf, uint16_t len) {
    if ((int)bus != atomic_load_explicit(&taps_bus, memory_order_relaxed) || len > AMY_BLOCK_SIZE) return;
    if (stage == 5) {                         /* one call per sounding voice, before the bus calls */
        for (int i = 0; i < len; ++i) taps_osc[i] += S2F(buf[i]);
        return;
    }
    if (stage == 2 || stage > 4) return;      /* after chorus: not shown */
    /* Frames are the engine's own count (the block being made starts at total_blocks * block size), so a reader can
     * place a note it sent for a known engine time, and the count stays true while no bus or another bus is watched.
     * What the ring holds from before the watched bus was chosen is stale: the reader knows when it chose. */
    static int64_t w;
    float v[AMY_BLOCK_SIZE];
    if (stage == 0) {
        w = (int64_t)amy_global.total_blocks * AMY_BLOCK_SIZE;
        taps_put(0, w, taps_osc, len); memset(taps_osc, 0, sizeof taps_osc);
        taps_put(5, w, taps_env, len); memset(taps_env, 0, sizeof taps_env);
    }
    for (int i = 0; i < len; ++i) {
        float x = 0.f;
        for (int c = 0; c < AMY_NCHANS; ++c) x += S2F(buf[i + c * len]);
        v[i] = x / AMY_NCHANS;
    }
    taps_put(stage == 0 ? 1 : stage == 1 ? 2 : stage, w, v, len);
    if (stage == 4) atomic_store_explicit(&taps_written, w + len, memory_order_release);
}

void pse_taps_select(int bus) {
    atomic_store(&taps_bus, bus >= 0 && bus < 12 ? bus : -1);
}

int pse_taps_read(int stage, float *dst, int frames, int64_t *end_frame) {
    if (stage < 0 || stage >= TAPS_STAGES || !dst || frames <= 0) return 0;
    if (frames > TAPS_RING / 2) frames = TAPS_RING / 2;
    for (int attempt = 0; attempt < 3; ++attempt) {
        int64_t end = atomic_load_explicit(&taps_written, memory_order_acquire);
        int n = end < frames ? (int)end : frames;
        for (int i = 0; i < n; ++i) {
            uint32_t bits = atomic_load_explicit(&taps_ring[stage][(end - n + i) & (TAPS_RING - 1)], memory_order_relaxed);
            memcpy(&dst[i], &bits, sizeof bits);
        }
        /* The writer may have lapped the oldest frames while we copied: then read again. */
        int64_t now = atomic_load_explicit(&taps_written, memory_order_acquire);
        if (now - (end - n) <= TAPS_RING - AMY_BLOCK_SIZE) { if (end_frame) *end_frame = end; return n; }
    }
    return 0;
}

static float *tap;
static int tap_mask;
static _Atomic int64_t tap_frames_written;

/* Stats. */
static _Atomic uint64_t st_blocks, st_frames;
static _Atomic uint32_t st_drops, st_deferred;
static double load_avg, load_max;      /* render thread writes, readers tolerate tearing */
static pthread_mutex_t outmu = PTHREAD_MUTEX_INITIALIZER;
static int32_t o_burst, o_buffer, o_capacity, o_xruns, o_perf, o_share;
static double o_latency_ms;

/* Presentation timestamp (seqlock). */
static _Atomic uint32_t ts_seq;
static int64_t ts_frame = -1, ts_ns;

static int64_t mono_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000LL + t.tv_nsec;
}

pse_config pse_default_config(void) {
    pse_config c;
    memset(&c, 0, sizeof c);
    c.output = PSE_OUT_AAUDIO;
    c.max_oscs = 512;
    c.max_voices = 96;
    c.reverb = 1;
    c.chorus = 1;
    c.echo = 1;
    c.default_synths = 1;
    c.tap_frames = 8192;
    c.low_latency = 1;
    c.buffer_bursts = 2;
    return c;
}

const char *pse_last_error(void) { return last_error; }

static int q_push(int kind, const void *data, int len) {
    if (len <= 0 || len > 0xffff) return -1;
    pthread_mutex_lock(&qmu);
    if (qlen + 3 + len > QBYTES) {
        pthread_mutex_unlock(&qmu);
        atomic_fetch_add(&st_drops, 1);
        return -1;
    }
    qbuf[qlen] = (uint8_t)kind;
    qbuf[qlen + 1] = (uint8_t)(len & 0xff);
    qbuf[qlen + 2] = (uint8_t)(len >> 8);
    memcpy(qbuf + qlen + 3, data, (size_t)len);
    qlen += 3 + len;
    pthread_mutex_unlock(&qmu);
    return 0;
}

int pse_send(const char *wire) {
    if (!wire) return -1;
    return q_push(Q_WIRE, wire, (int)strlen(wire) + 1); /* keep the NUL: AMY parses in place */
}

int pse_send_at(uint64_t at_ms, const char *wire) {
    if (!wire) return -1;
    size_t n = strlen(wire) + 1;
    if (n + 8 > 0xffff) return -1;
    uint8_t tmp[8 + 1024];
    uint8_t *b = n + 8 <= sizeof tmp ? tmp : malloc(n + 8);
    if (!b) return -1;
    for (int i = 0; i < 8; i++) b[i] = (uint8_t)(at_ms >> (8 * i));
    memcpy(b + 8, wire, n);
    int r = q_push(Q_WIRE_AT, b, (int)(n + 8));
    if (b != tmp) free(b);
    return r;
}

int pse_midi_in(const uint8_t *bytes, int len) { return q_push(Q_MIDI, bytes, len); }

/* AMY's wire format has no time command any more ('t' was dropped upstream): parse the
 * message ourselves and stamp each event, as amy_play_message() would without the stamp. */
static void play_wire_at(char *msg, uint64_t at_ms) {
    amy_event e;
    size_t pos = 0;
    do {
        amy_clear_event(&e);
        pos = yield_event_from_message(msg, &e, pos);
        if (pos > 0) {
            e.time = (uint32_t)at_ms;
            if (AMY_IS_UNSET(e.time)) e.time++;
            amy_add_event(&e);
        }
    } while (pos > 0);
}

/* ---- samples ---------------------------------------------------------------------------------
 * AMY keeps memory presets in a list. A load (any thread) adds a whole entry at its head (HY300 PATCH in
 * pcm_load); an unload is the renderer's, which is the only one that takes entries out. smu keeps a load's
 * walk of the list and an unload apart; the renderer only try-locks it and puts a busy unload off a block. */
static pthread_mutex_t smu = PTHREAD_MUTEX_INITIALIZER;
static _Atomic int sample_bytes;
#define UNLOAD_LATER 64
static uint16_t unload_later[UNLOAD_LATER];
static int unload_later_n;              /* render thread only */

int pse_sample_load(int preset, const int16_t *pcm, int frames, int channels, int sample_rate,
                    float midinote, int loop_start, int loop_end) {
    if (!pcm || preset < PSE_SAMPLE_FIRST || preset > 0xfffe || frames < 1 || frames > PSE_SAMPLE_MAX_FRAMES
        || channels < 1 || channels > 2 || sample_rate < 4000 || sample_rate > 192000
        || loop_start < 0 || loop_start >= frames || loop_end < -1 || loop_end >= frames) return -1;
    pthread_mutex_lock(&ctlmu);
    int r = -1;
    if (running) {
        pthread_mutex_lock(&smu);
        uint32_t have = 0;
        if (pcm_get_memory_preset((uint16_t)preset, &have, NULL, NULL, NULL) == NULL) { /* never over a live one */
            int16_t *ram = pcm_load((uint16_t)preset, (uint32_t)frames, (uint32_t)sample_rate, (uint8_t)channels,
                                    midinote, (uint32_t)loop_start, loop_end < 0 ? 0xffffffffu : (uint32_t)loop_end);
            if (ram) {
                memcpy(ram, pcm, (size_t)frames * channels * sizeof(int16_t));
                atomic_fetch_add(&sample_bytes, frames * channels * (int)sizeof(int16_t));
                r = 0;
            }
        }
        pthread_mutex_unlock(&smu);
    }
    pthread_mutex_unlock(&ctlmu);
    return r;
}

int pse_sample_unload(int preset) {
    if (preset < PSE_SAMPLE_FIRST || preset > 0xfffe) return -1;
    uint8_t b[2] = { (uint8_t)(preset & 0xff), (uint8_t)(preset >> 8) };
    return q_push(Q_UNLOAD, b, 2);
}

int pse_sample_bytes(void) { return atomic_load(&sample_bytes); }

static int sample_unload_try(uint16_t preset) {
    if (pthread_mutex_trylock(&smu) != 0) return 0;
    uint32_t frames = 0; uint8_t ch = 1;
    if (pcm_get_memory_preset(preset, &frames, &ch, NULL, NULL) != NULL) {
        for (int i = 0; i < AMY_OSCS; i++)
            if (synth[i] != NULL && synth[i]->wave == PCM && synth[i]->preset == preset) synth[i]->status = SYNTH_OFF;
        pcm_unload_preset(preset);
        atomic_fetch_sub(&sample_bytes, (int)(frames * ch * sizeof(int16_t)));
    }
    pthread_mutex_unlock(&smu);
    return 1;
}

static void sample_unload_now(uint16_t preset) {
    if (!sample_unload_try(preset) && unload_later_n < UNLOAD_LATER) unload_later[unload_later_n++] = preset;
}

static void sample_unload_pending(void) {
    int n = unload_later_n, kept = 0;
    for (int i = 0; i < n; i++) if (!sample_unload_try(unload_later[i])) unload_later[kept++] = unload_later[i];
    unload_later_n = kept;
}

/* Render thread: hand queued input to AMY. Never blocks on producers. */
static void q_drain(void) {
    if (unload_later_n) sample_unload_pending();
    if (pthread_mutex_trylock(&qmu) != 0) {
        atomic_fetch_add(&st_deferred, 1);
        return;
    }
    int n = qlen;
    if (n) memcpy(qscratch, qbuf, (size_t)n);
    qlen = 0;
    pthread_mutex_unlock(&qmu);
    for (int p = 0; p + 3 <= n;) {
        int kind = qscratch[p];
        int len = qscratch[p + 1] | (qscratch[p + 2] << 8);
        uint8_t *d = qscratch + p + 3;
        if (kind == Q_WIRE) {
            if (!desk_hears((char *)d, amy_sysclock64())) amy_add_message((char *)d);
        } else if (kind == Q_WIRE_AT && len > 8) {
            uint64_t at = 0;
            for (int i = 0; i < 8; i++) at |= (uint64_t)d[i] << (8 * i);
            if (!desk_hears((char *)d + 8, at)) play_wire_at((char *)d + 8, at);
        } else if (kind == Q_MIDI) {
            convert_midi_bytes_to_messages(d, (size_t)len, 0);
        } else if (kind == Q_UNLOAD && len == 2) {
            sample_unload_now((uint16_t)(d[0] | (d[1] << 8)));
        }
        p += 3 + len;
    }
}

static void render_block(void) {
    q_drain();
    int64_t t0 = mono_ns();
    if(atomic_load_explicit(&light_enabled,memory_order_relaxed))memset(light_scratch,0,sizeof light_scratch);
    stem_live = 0;
    int16_t *b = amy_simple_fill_buffer();
    light_publish();
    double dt = (double)(mono_ns() - t0);
    double block_ns = 1e9 * AMY_BLOCK_SIZE / AMY_SAMPLE_RATE;
    double load = dt / block_ns;
    load_avg = load_avg * 0.98 + load * 0.02;
    if (load > load_max) load_max = load;
    memcpy(left_block, b, sizeof left_block);
    left_pos = 0;
    atomic_fetch_add(&st_blocks, 1);
    if (tap) {
        int64_t w = atomic_load_explicit(&tap_frames_written, memory_order_relaxed);
        for (int i = 0; i < AMY_BLOCK_SIZE; i++) {
            float m = 0.f;
            for (int c = 0; c < AMY_NCHANS; c++) m += left_block[i * AMY_NCHANS + c];
            tap[(w + i) & tap_mask] = m * (1.0f / (32768.0f * AMY_NCHANS));
        }
        atomic_store_explicit(&tap_frames_written, w + AMY_BLOCK_SIZE, memory_order_release);
    }
}

int pse_render(int16_t *out, int frames) {
    if (!running) {
        memset(out, 0, sizeof(int16_t) * 2 * (size_t)frames);
        return frames;
    }
    int done = 0;
    while (done < frames) {
        if (left_pos >= AMY_BLOCK_SIZE) render_block();
        int n = AMY_BLOCK_SIZE - left_pos;
        if (n > frames - done) n = frames - done;
        for (int i = 0; i < n; i++) { /* AMY_NCHANS is 2: same layout as the output */
            out[(done + i) * 2] = left_block[(left_pos + i) * AMY_NCHANS];
            out[(done + i) * 2 + 1] = left_block[(left_pos + i) * AMY_NCHANS + 1];
        }
        left_pos += n;
        done += n;
    }
    if (pse_output_muted()) memset(out, 0, sizeof(int16_t) * 2 * (size_t)frames);
    atomic_fetch_add(&st_frames, (uint64_t)frames);
    return frames;
}

int64_t pse_rendered_frames(void) {
    return (int64_t)atomic_load(&st_blocks) * AMY_BLOCK_SIZE - (AMY_BLOCK_SIZE - left_pos);
}

int pse_pull(float *left, float *right, float *const stems[4], int frames) {
    int live = -1;
    if (pthread_mutex_trylock(&rendermu) == 0) {
        if (running && atomic_load_explicit(&external, memory_order_relaxed)) {
            int done = 0;
            live = 0;
            while (done < frames) {
                if (left_pos >= AMY_BLOCK_SIZE) render_block();
                int n = AMY_BLOCK_SIZE - left_pos;
                if (n > frames - done) n = frames - done;
                for (int i = 0; i < n; i++) {
                    left[done + i] = left_block[(left_pos + i) * AMY_NCHANS] * (1.0f / 32768.0f);
                    right[done + i] = left_block[(left_pos + i) * AMY_NCHANS + 1] * (1.0f / 32768.0f);
                }
                for (int b = 0; b < 4; b++) {
                    if (stem_live & (1 << b)) memcpy(stems[b] + done, stem_block[b] + left_pos, (size_t)n * sizeof(float));
                    else memset(stems[b] + done, 0, (size_t)n * sizeof(float));
                }
                live |= stem_live;
                left_pos += n;
                done += n;
            }
            atomic_fetch_add(&st_frames, (uint64_t)frames);
        }
        pthread_mutex_unlock(&rendermu);
    }
    if (live < 0 || pse_output_muted()) {
        memset(left, 0, (size_t)frames * sizeof(float));
        memset(right, 0, (size_t)frames * sizeof(float));
        for (int b = 0; b < 4; b++) memset(stems[b], 0, (size_t)frames * sizeof(float));
        if (live > 0) live = 0;
    }
    return live;
}

/* With ctlmu held. */
static int output_open(void) { return pse_output_open(&ocfg, AMY_SAMPLE_RATE, pse_rendered_frames()); }

int pse_external(int on) {
    int r = 0;
    pthread_mutex_lock(&ctlmu);
    on = on != 0;
    if (atomic_load(&external) != on) {
        if (on) {
            if (running && out_kind == PSE_OUT_AAUDIO) pse_output_close(); /* its callback is over when this returns */
            atomic_store(&external, 1);
        } else {
            pthread_mutex_lock(&rendermu);
            atomic_store(&external, 0);
            pthread_mutex_unlock(&rendermu);
            if (running && out_kind == PSE_OUT_AAUDIO) r = output_open();
        }
    }
    pthread_mutex_unlock(&ctlmu);
    return r;
}

uint64_t pse_clock_ms(void) { return running ? amy_sysclock64() : 0; }

void pse_note_presentation(int64_t frame_pos, int64_t ns) {
    atomic_fetch_add_explicit(&ts_seq, 1, memory_order_acq_rel);
    ts_frame = frame_pos;
    ts_ns = ns;
    atomic_fetch_add_explicit(&ts_seq, 1, memory_order_acq_rel);
}

int64_t pse_ms_for_monotonic_ns(int64_t ns) {
    int64_t f, t;
    uint32_t s0, s1;
    do {
        s0 = atomic_load_explicit(&ts_seq, memory_order_acquire);
        f = ts_frame;
        t = ts_ns;
        s1 = atomic_load_explicit(&ts_seq, memory_order_acquire);
    } while (s0 != s1 || (s0 & 1));
    if (f < 0) {
        if (out_kind != PSE_OUT_NONE) return -1;
        /* Offline: AMY time runs with whatever the caller renders; "now" is the next block. */
        return (int64_t)pse_clock_ms();
    }
    double frame = (double)f + (double)(ns - t) * AMY_SAMPLE_RATE / 1e9;
    return (int64_t)(frame * 1000.0 / AMY_SAMPLE_RATE);
}

int pse_tap_read(float *dst, int frames, int64_t *end_frame) {
    if (!tap || frames <= 0) {
        if (end_frame) *end_frame = 0;
        return 0;
    }
    if (frames > tap_mask + 1) frames = tap_mask + 1;
    int64_t w = atomic_load_explicit(&tap_frames_written, memory_order_acquire);
    if (frames > w) frames = (int)w;
    int64_t start = w - frames;
    for (int i = 0; i < frames; i++) dst[i] = tap[(start + i) & tap_mask];
    if (end_frame) *end_frame = w;
    return frames;
}

void pse_note_output(int32_t burst, int32_t buffer, int32_t capacity, int32_t xruns,
                     int32_t perf_mode, int32_t sharing_mode, double latency_ms) {
    if (pthread_mutex_trylock(&outmu) != 0) return; /* a reader has it: the next one says it (a real-time thread calls this) */
    o_burst = burst;
    o_buffer = buffer;
    o_capacity = capacity;
    o_xruns = xruns;
    o_perf = perf_mode;
    o_share = sharing_mode;
    o_latency_ms = latency_ms;
    pthread_mutex_unlock(&outmu);
}

void pse_stats(pse_stats_t *s) {
    memset(s, 0, sizeof *s);
    s->running = running;
    s->output = out_kind;
    s->sample_rate = AMY_SAMPLE_RATE;
    s->block_frames = AMY_BLOCK_SIZE;
    s->channels = 2;
    s->render_load_avg = load_avg;
    s->render_load_max = load_max;
    s->blocks = atomic_load(&st_blocks);
    s->frames_out = atomic_load(&st_frames);
    s->queue_drops = atomic_load(&st_drops);
    s->queue_deferred = atomic_load(&st_deferred);
    pthread_mutex_lock(&outmu);
    s->burst_frames = o_burst;
    s->buffer_frames = o_buffer;
    s->buffer_capacity = o_capacity;
    s->xruns = o_xruns;
    s->perf_mode = o_perf;
    s->sharing_mode = o_share;
    s->latency_ms = o_latency_ms;
    pthread_mutex_unlock(&outmu);
    s->amy_oom = running ? amy_get_oom_count() : 0;
}

void pse_stats_reset(void) { load_max = 0; }

int pse_start(const pse_config *cfg) {
    pthread_mutex_lock(&ctlmu);
    if (running) {
        pthread_mutex_unlock(&ctlmu);
        return 0;
    }
    last_error[0] = 0;
    int tf = 1;
    while (tf < cfg->tap_frames && tf < TAP_MAX) tf <<= 1;
    memset(tap_buf, 0, sizeof tap_buf);
    tap_mask = tf - 1;
    tap = cfg->tap_frames > 0 ? tap_buf : NULL;
    atomic_store(&tap_frames_written, 0);
    atomic_store(&st_blocks, 0);
    atomic_store(&st_frames, 0);
    atomic_store(&sample_bytes, 0);
    unload_later_n = 0;
    desk_reset();
    load_avg = load_max = 0;
    ts_frame = -1;
    left_pos = AMY_BLOCK_SIZE;
    pthread_mutex_lock(&qmu);
    qlen = 0;
    pthread_mutex_unlock(&qmu);

    amy_config_t c = amy_default_config();
    c.audio = AMY_AUDIO_IS_NONE;
    c.midi = AMY_MIDI_IS_NONE;
    c.features.reverb = cfg->reverb ? 1 : 0;
    c.features.chorus = cfg->chorus ? 1 : 0;
    c.features.echo = cfg->echo ? 1 : 0;
    c.features.default_synths = cfg->default_synths ? 1 : 0;
    c.features.startup_bleep = 0;
    memset(light_scratch,0,sizeof light_scratch);memset(light_history,0,sizeof light_history);memset(light_energy,0,sizeof light_energy);light_cursor=0;
    for(int i=0;i<4*3*(LIGHT_POINTS+1);++i)atomic_store(&light_values[i],0);
    atomic_store(&light_sequence,0);
    c.amy_external_bus_postprocess_hook = capture_bus;
    amy_light_observer = observe_light;
    amy_journey_observer = taps_observe;
    atomic_store(&taps_written, 0); memset(taps_osc, 0, sizeof taps_osc); memset(taps_env, 0, sizeof taps_env);
    for (int b=0; b<4; ++b) atomic_store(&bus_written[b], 0);
    /* Four instrument buses (4..7), isolated from existing apps on 0..3. */
    c.max_buses = 12;
    c.max_synths = 112;     /* AMY's own 64 are all spoken for; 80..111 are the sampler's pads, two kits of sixteen */
    c.platform.multicore = 0;
    c.platform.multithread = 0;
    if (cfg->max_oscs > 0) c.max_oscs = (uint16_t)cfg->max_oscs;
    if (cfg->max_voices > 0) c.max_voices = (uint32_t)cfg->max_voices;
    /* Never reset + bleep on overload: we report the load and the caller sheds voices. */
    c.overload_threshold = 0.f;
    out_kind = cfg->output;
    ocfg = *cfg;
    pthread_mutex_lock(&rendermu);
    amy_start(c);
    stem_live = 0;
    running = 1;
    pthread_mutex_unlock(&rendermu);

    if (cfg->output == PSE_OUT_AAUDIO && !atomic_load(&external)) {
        int r = output_open();
        if (r < 0) {
            running = 0;
            amy_stop();
            tap = NULL;
            if (!last_error[0]) snprintf(last_error, sizeof last_error, "output open failed (%d)", r);
            pthread_mutex_unlock(&ctlmu);
            return r;
        }
    }
    pthread_mutex_unlock(&ctlmu);
    return 0;
}

void pse_stop(void) {
    pthread_mutex_lock(&ctlmu);
    if (!running) {
        pthread_mutex_unlock(&ctlmu);
        return;
    }
    if (out_kind == PSE_OUT_AAUDIO && !atomic_load(&external)) pse_output_close();
    pthread_mutex_lock(&rendermu);
    running = 0;
    amy_stop();
    tap = NULL;
    pthread_mutex_unlock(&rendermu);
    pthread_mutex_unlock(&ctlmu);
}

/* For pse_aaudio.c error reporting. */
void pse_set_error(const char *msg) { snprintf(last_error, sizeof last_error, "%s", msg); }
