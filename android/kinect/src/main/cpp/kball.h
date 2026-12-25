/*
 * Thrown balls in the Kinect's depth (plan 2026-12-24-polyorama-ball-games-v1): every frame, the small things in front
 * of the room that have the ball's size at their distance. The body pipeline (kbody.c) works on a 160x120 grid and
 * drops anything under 0.06 m2; a ball 3.5 m away is ~9 x 9 pixels of the 640x480 frame, so this reads the whole frame.
 *
 * It only says "something ball-sized is here"; what flies like a ball is decided in core/kinect/BallTracker.kt.
 * Single instance, one worker thread. Pure C, builds on the host (src/test/native/kballreplay.c).
 */
#ifndef KBALL_H
#define KBALL_H

#include <stdint.h>

#define KBALL_MAX 32

typedef struct {
    float u, v;     /* centre, pixels of the 640x480 frame */
    float d;        /* mean distance along the optical axis, m */
    uint16_t n;     /* pixels */
} kb_ball;

/* The ball looked for, its diameter in m (a tennis ball until told otherwise). */
#define KBALL_TENNIS 0.067f
void kball_size(float m);
/* Forgets the room (it is learned again within a second). */
void kball_reset(void);
/* One packed 11-bit frame (with KB_PAD bytes after it); needs kb_set_lut(). Returns how many [out] holds (<= KBALL_MAX). */
int kball_step(const uint8_t *packed, kb_ball *out);

/* "KBL1" after the KBF1 + KBX2 record: magic, count u16, 2 B pad, count x (u16 u*16, u16 v*16, u16 mm, u16 pixels). */
#define KBALL_MAGIC 0x314c424bu
#define KBALL_REC_MAX (8 + KBALL_MAX * 8)
int kball_record(const kb_ball *b, int n, uint8_t *out, int cap);

#endif
