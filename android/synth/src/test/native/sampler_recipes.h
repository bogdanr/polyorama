/* The sampler's voice recipes: the AMY wire strings the sampler sends, locked by sampler_test.c
 * (`run.sh sampler`). Every string here is executed by that test; change one only together with it, and with
 * core/sampler/SamplerVoice.kt, which holds the same strings for the app. The wire rules are in vms_recipes.h.
 *
 * A pad is a synth of one voice and one oscillator: PCM (wave 7) on a sample loaded with pse_sample_load, in
 * AMY's loop-for-ever mode (ww4), the one PCM mode in which the oscillator's own envelope has a release and the
 * oscillator ends by itself once it is silent. Whether the sound really goes round is the loaded sample's
 * business (pse_sample_load's loop_end: -1 never). So:
 *  - a hit plays the sample from its first frame; one that does not go round ends at its last frame by itself;
 *  - a note-off (SMP_PAD_OFF) starts the 15 ms release, and the oscillator stops when that has faded: no click.
 *    A sound that is to play to its end is simply sent no note-off.
 *  - a pad struck while it sounds starts over; the engine fades the old sound out under the new (64 frames).
 * What a pad plays is already cut: the trim, the reverse, the fades and whether it goes round are made when the
 * sample is loaded, so the engine always plays a whole preset from its first frame.
 *  - Pitch: the frequency constant; SMP_HZ(0) is the recording as it was made, at any file rate.
 *  - Velocity is linear: a hit at 0.5 has half the peak.
 * (Not a SILENT root with the PCM chained under it, as VMS-1's sampled drums are: AMY hands a chained PCM
 * oscillator every note-on and note-off twice, and its second note-off is a hard cut.)
 */
#ifndef SAMPLER_RECIPES_H
#define SAMPLER_RECIPES_H

#define SMP_BUS 6                   /* one of 4..7, the buses the room places: 4 drums, 5 bass, 7 the looked-at drum voice; 6 was kept for a lead */
#define SMP_PAD0 80                 /* synths 80..95: the sixteen pads (pse_start allows 112 synths) */
#define SMP_KIT 16                  /* synths 96..111: the same pads of the other kit, which is made ready while this one plays */

/* synth, bus, preset */
#define SMP_PAD_INIT   "i%div1y%dif8uv0w7p%dww4a1,,1,1A0,1,0,1,15,0f440,0Z"
#define SMP_PAD_SAMPLE "i%dv0p%dZ"          /* synth, preset: another recording on the pad */
#define SMP_PAD_HIT    "i%dl%.2fZ"          /* synth, velocity */
#define SMP_PAD_OFF    "i%dl0Z"
#define SMP_PAD_LEVEL  "i%diV%.3fZ"
#define SMP_PAD_TUNE   "i%dv0f%.2f,0Z"      /* Hz: SMP_HZ(semitones) */
#define SMP_PAD_PAN    "i%dv0Q%.2fZ"
#define SMP_HZ(st) (440.0 * pow(2.0, (st) / 12.0))   /* AMY plays a PCM preset as recorded at 440 */
#define SMP_BUS_LEVEL  "y%dV%.3fZ"

#endif
