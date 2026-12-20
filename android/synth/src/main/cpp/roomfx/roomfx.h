/*
 * What the agent and roomfx.c agree on (room sound v2, RS5). The same numbers are in
 * core/audio/ReceiverPlan.kt; a core test reads this file and fails when they differ.
 */
#ifndef ROOMFX_H
#define ROOMFX_H

/* Goes up with every change of the sound or of the bytes below: the agent loads the library again when it differs. */
#define ROOMFX_VERSION 4

/* "PRX1", little-endian, at the start of a plan. */
#define ROOMFX_PLAN_MAGIC 0x31585250u

/* Parameters (a 32-bit id). Read: */
#define ROOMFX_PARAM_VERSION 1 /* u32 */
#define ROOMFX_PARAM_STATS 2   /* ROOMFX_STATS_SIZE bytes */
/* Written: */
#define ROOMFX_PARAM_PLAN 16   /* the plan for every session of this process; fewer than 8 bytes = none */
#define ROOMFX_PARAM_BYPASS 17 /* u32, this session only: 1 = its sound passes untouched */

#define ROOMFX_STATS_SIZE 128

#endif
