/*
 * The live output of the room (VMS-1 latency, 2026-12-22): one real-time thread that renders the synth, places its
 * instruments between the room's speakers and writes the USB card itself, past Android's mixer.
 *
 * Why: through Android a hit was heard 117 ms after the pad (measured on p3): the synth's own silent stream, a ring,
 * an 80 ms track, a 20-40 ms mixer and the USB HAL. Here a block is 128 frames and the card holds two or three of
 * them; there is one clock, the card's, and no ring between the synth and it.
 *
 * What a room does to sound (crossover, sub, levels, distances, stereo's spread, limiter) is roomfx's arithmetic
 * with the plan of core/audio/ReceiverPlan.kt, the one films get. Everything that is not live (effects, voices, a
 * scene's sound) is mixed by the agent as before and arrives finished, in the card's channels, through a ring
 * (pse_room_feed) with a cushion of its own.
 *
 * The device node must be open to the app (the agent asks root) and the thread's priority is raised by the agent
 * too (pse_room_tid). One output per process.
 */
#ifndef PSE_ROOM_H
#define PSE_ROOM_H
#include <stdint.h>

#define PSE_ROOM_BUSES 4   /* the synth's captured buses 4..7 */
#define PSE_ROOM_SPEAKERS 6 /* FL FR C LFE RL RR */
#define PSE_ROOM_MAX_CH 8

typedef struct {
    int state;               /* 0 closed, 1 playing, 2 the card is gone or failed (close it) */
    int error;               /* errno of state 2 */
    int period, periods, channels;
    int xruns;               /* times the card ran dry */
    int feed_short;          /* times the feed ran dry while it was on */
    int feed_waiting;        /* frames in the feed's ring */
    double delay_ms;         /* a frame written now is heard after this (smoothed) */
    double block_max_us;     /* the slowest block since the last stats call: from the card's room to written */
    double late_max_us;      /* the longest the thread was away beyond a period since the last stats call */
    double cpu_pct;          /* time spent making sound since the last stats call */
    float limiter;           /* deepest limiting since the last stats call, 1 = none */
    int64_t frames;          /* frames written since it opened */
} pse_room_stats_t;

/* Opens the card's node and starts the thread; the synth's own output gives way (pse_external must be on already).
 * plan: ReceiverPlan's bytes for this unit. 0, or -errno (-EBUSY: Android has the card, -EACCES: not allowed). */
int pse_room_open(const char *node, int channels, int period, int periods, const uint8_t *plan, int plan_len);
void pse_room_close(void);
int pse_room_tid(void);
/* A changed setup (a level, a distance, the crossover); the thread takes it at its next block. */
int pse_room_plan(const uint8_t *plan, int plan_len);
/* Where a captured bus is heard: a gain per speaker, or NULL = nowhere (somebody else plays it). Glides. */
void pse_room_place(int bus, const float *gains);
/* The volume of the whole output, 0..1. Glides. */
void pse_room_volume(float v);
/* Finished sound, interleaved in the card's channels. Takes what fits, returns how many frames. on: the feeder goes on
 * feeding (the ring fills to a cushion before it is heard, and a gap is counted); 0: play out what is there. */
int pse_room_feed(const float *pcm, int frames);
void pse_room_feed_on(int on);
/* When the next frame fed will be heard (CLOCK_MONOTONIC ns); 0 while the cushion fills: feed silence until it is known. */
int64_t pse_room_feed_heard(void);
void pse_room_stats(pse_room_stats_t *s, int reset);

/* For checking: the card gets silence while everything else goes on; and what it would have got is kept. */
void pse_room_silent(int on);
int pse_room_tee_start(int seconds);
/* 0 not asked for, 1 running, 2 done: heard_ns = when its first frame was heard (CLOCK_MONOTONIC). */
int pse_room_tee_state(int64_t *heard_ns);
/* Appends the recording (32-bit floats) to an open file and forgets it. Frames, or -1. */
int pse_room_tee_take(int fd);

/* One block without a card, for the host test: `out` gets n frames of `channels`. */
void pse_room_test_begin(int channels, const uint8_t *plan, int plan_len);
void pse_room_test_block(float *out, int n);
#endif
