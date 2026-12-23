/* VMS-1 voice recipes: the AMY wire strings the instrument sends, locked by vms_recipe_test.c
 * (`run.sh vms`). Every string here is executed by that test; change one only together with it.
 *
 * Wire rules the test established (AMY as vendored in third_party/amy):
 *  - Numbers must be plain decimals. A number with an exponent is cut at the 'e' without any
 *    complaint ("R1e1" sets 1, "1e-05" reads as 1): never format with %g or a bare Float.toString().
 *  - Coefficient lists are const,note,vel,eg0,eg1,mod0,bend,ext0,ext1,mod1. An empty entry
 *    leaves that coefficient alone, so "F,,,,3" changes only the eg1 amount.
 *  - Envelopes are time,value pairs; the last pair is the release. "A,,250" changes only the
 *    second time. A one-shot (drum) is attack, decay to 0, release: it ends without a note-off.
 *  - Voice definition is one message "i<id>iv<voices>y<bus>if8u<patch>": 'u' takes the rest of
 *    the message as the patch, so nothing may follow it. Bus effects go in separate "y<bus>…Z".
 *  - A chain is rendered from its tail up: an oscillator's filter covers itself and everything
 *    chained below it, so a filtered noise goes LAST in the chain and the SILENT root's filter and
 *    envelope cover the whole voice.
 *  - Glide ("m<ms>") is a one-pole smoother with time constant ms (63 % of the way after ms,
 *    95 % after 3 x ms), not a ramp of that length. Its memory (msynth.last_logfreq) is never
 *    initialised by AMY: a note that starts with glide already on, on an oscillator that has not
 *    rendered yet, glides in from whatever was in that memory. So glide is only ever switched on
 *    for a slide (the voice is sounding) and off again with every struck note.
 *  - A drum voice keeps rendering (status AUDIBLE) after its envelope has ended until it gets a
 *    note-off: send VMS_DRUM_CHOKE once the voice has rung out (later than hit + decay).
 */
#ifndef VMS_RECIPES_H
#define VMS_RECIPES_H

#define VMS_BUS_DRUMS 4
#define VMS_BUS_BASS 5
#define VMS_BUS_LEAD 6

#define VMS_KICK 40
#define VMS_SNARE 41
#define VMS_CHH 42
#define VMS_OHH 43
#define VMS_LTOM 44
#define VMS_HTOM 45
#define VMS_CLAP 46
#define VMS_PERC 47
#define VMS_BASS 48
#define VMS_LEAD 49

/* ---- BASS: synth 48, bus 5, 1 voice, 5 oscillators --------------------------------------
 * v0 SILENT root: amp envelope EG0, LPF24, filter envelope EG1 (amount = F eg1 coef, octaves),
 *    velocity -> level (amp vel coef 1) and -> brightness (F vel coef, 2 octaves): the accent.
 *    No key tracking (F note coef 0), so the cutoff at rest is F const * 2^(2 * velocity) Hz.
 *    (With a note coef k the cutoff would be const * 2^(k * (note - 69) / 12): the reference is A4.)
 * v1 LFO (triangle), mod source of v0, v2, v3, v4.   v2 saw   v3 pulse   v4 sub pulse (-1 oct). */
#define VMS_BASS_INIT \
    "i48iv1y5if8u" \
    "v1w4a1,,0,0f5,0Z" \
    "v0w20c2L1G4a0.8,,1,1,0A2,1,180,0.6,90,0B2,1,220,0,90,0F150,0,2,0,4,0R2.5Z" \
    "v2w3c3L1a0.7,,0,0f440,1Z" \
    "v3w1c4L1a0.5,,0,0f441.5,1d0.5Z" \
    "v4w1L1a0.6,,0,0f220,1Z"

/* Notes. A slide/tie is a note with no velocity: it retunes, the envelopes keep running.
 * A struck note switches glide off, a slide switches it on (see the glide rule above). */
#define VMS_BASS_NOTE_ON  "i48m0Zi48n%dl%.2fZ" /* note, velocity (accent = 1.0, plain = 0.6) */
#define VMS_BASS_SLIDE    "i48m%dZi48n%dZ"    /* glide ms (0 = jump), note: retunes the sounding note */
#define VMS_BASS_NOTE_OFF "i48l0Z"
/* SOURCE */
#define VMS_BASS_WAVE     "i48v2a%.3fZi48v3a%.3fZ"   /* saw level, pulse level (crossfade; 0 = off) */
#define VMS_BASS_SUB      "i48v4a%.3fZ"
#define VMS_BASS_OCTAVE   "i48v2f%.2f,1Zi48v3f%.2f,1Zi48v4f%.2f,1Z" /* 440*2^oct, 441.5*2^oct, 220*2^oct */
/* ENVELOPE (EG0 on the root) */
#define VMS_BASS_ATTACK   "i48v0A%dZ"
#define VMS_BASS_DECAY    "i48v0A,,%dZ"
#define VMS_BASS_SUSTAIN  "i48v0A,,,%.3fZ"
#define VMS_BASS_RELEASE  "i48v0A,,,,%dZ"
/* FILTER */
#define VMS_BASS_CUTOFF   "i48v0F%.1fZ"       /* Hz, the const term */
#define VMS_BASS_RESO     "i48v0R%.2fZ"       /* 0.5 .. 8 */
#define VMS_BASS_ENV_AMT  "i48v0F,,,,%.2fZ"   /* octaves of EG1 */
#define VMS_BASS_ENV_DECAY "i48v0B,,%dZ"
/* MOTION: rate, then depth to one target (send 0 to the other two) */
#define VMS_BASS_LFO_RATE   "i48v1f%.2f,0Z"
#define VMS_BASS_LFO_SHAPE  "i48v1w%dZ"       /* 4 triangle, 0 sine, 1 square, 3 saw up */
#define VMS_BASS_LFO_FILTER "i48v0F,,,,,%.3fZ"                      /* octaves */
#define VMS_BASS_LFO_PITCH  "i48v2f,,,,,%.4fZi48v3f,,,,,%.4fZi48v4f,,,,,%.4fZ" /* octaves */
#define VMS_BASS_LFO_LEVEL  "i48v0a,,,,,%.3fZ"
/* OUT */
#define VMS_BASS_PAN      "i48v0Q%.2fZ"       /* 0 left .. 1 right; the root's pan pans the voice */

/* ---- LEAD: synth 49, bus 6, 4 voices, 4 oscillators per voice ---------------------------
 * v0 SILENT root (ADSR EG0, LPF24)   v1 LFO   v2 saw   v3 saw, detuned. */
#define VMS_LEAD_INIT \
    "i49iv4y6if8u" \
    "v1w4a1,,0,0f5,0Z" \
    "v0w20c2L1G4a0.6,,0.5,1,0A20,1,250,0.7,300,0B5,1,300,0,300,0F1500,0.5,1,0,1,0R1.5Z" \
    "v2w3c3L1a0.5,,0,0f440,1Z" \
    "v3w3L1a0.5,,0,0f442.5,1Z"

#define VMS_LEAD_NOTE_ON  "i49n%dl%.2fZ"
#define VMS_LEAD_NOTE_OFF "i49n%dl0Z"
#define VMS_LEAD_ALL_OFF  "i49l0Z"
#define VMS_LEAD_WAVE     "i49v2w%dZi49v3w%dZ"       /* 3 saw, 1 pulse */
#define VMS_LEAD_DETUNE   "i49v3f%.2f,1Z"            /* 440*2^(cents/1200)*2^oct */
#define VMS_LEAD_OCTAVE   "i49v2f%.2f,1Zi49v3f%.2f,1Z"
#define VMS_LEAD_ATTACK   "i49v0A%dZ"
#define VMS_LEAD_DECAY    "i49v0A,,%dZ"
#define VMS_LEAD_SUSTAIN  "i49v0A,,,%.3fZ"
#define VMS_LEAD_RELEASE  "i49v0A,,,,%dZ"
#define VMS_LEAD_CUTOFF   "i49v0F%.1fZ"
#define VMS_LEAD_RESO     "i49v0R%.2fZ"
#define VMS_LEAD_ENV_AMT  "i49v0F,,,,%.2fZ"
#define VMS_LEAD_LFO_RATE   "i49v1f%.2f,0Z"
#define VMS_LEAD_LFO_SHAPE  "i49v1w%dZ"
#define VMS_LEAD_LFO_FILTER "i49v0F,,,,,%.3fZ"
#define VMS_LEAD_LFO_PITCH  "i49v2f,,,,,%.4fZi49v3f,,,,,%.4fZ"
#define VMS_LEAD_LFO_LEVEL  "i49v0a,,,,,%.3fZ"
#define VMS_LEAD_PAN      "i49v0Q%.2fZ"

/* ---- DRUMS: eight 1-voice synths on bus 4 -----------------------------------------------
 * All: v0 SILENT root with the amp envelope "A0,1,<decay>,0,15,0" (one-shot; a note-off chokes
 * in 15 ms). Hit = "i<id>l<vel>Z" (no note needed on a 1-voice synth). Level = "i<id>iV<x>Z". */
#define VMS_KICK_INIT  "i40iv1y4if8uv0w20c1a1,,1,1A0,1,300,0,15,0Zv1w0c2a1,,0,0f50,0,0,0,2.5B0,1,34,0,0,0Zv2w5a0.4,,0,1G1F4000,0R0.7A0,1,8,0,0,0Z"
#define VMS_SNARE_INIT "i41iv1y4if8uv0w20c1a1,,1,1A0,1,180,0,15,0Zv1w0c3a0.85,,0,1f185,0,0,0,0.6B0,1,25,0,0,0A0,1,150,0,0,0Zv3w0c2a0.45,,0,1f331,0,0,0,0.4B0,1,20,0,0,0A0,1,80,0,0,0Zv2w5a0.5,,0,0G3F1400,0R1Z"
#define VMS_CHH_INIT   "i42iv1y4if8uv0w20c1a1,,1,1G3F7000,0R1.2A0,1,45,0,15,0Zv1w5c2a0.55,,0,0Zv2w1c3a0.4,,0,0f3170,0Zv3w1a0.4,,0,0f4483,0Z"
#define VMS_OHH_INIT   "i43iv1y4if8uv0w20c1a1,,1,1G3F7000,0R1.2A0,1,350,0,15,0Zv1w5c2a0.55,,0,0Zv2w1c3a0.4,,0,0f3170,0Zv3w1a0.4,,0,0f4483,0Z"
#define VMS_LTOM_INIT  "i44iv1y4if8uv0w20c1a1,,1,1A0,1,280,0,15,0Zv1w0a1,,0,0f90,0,0,0,0.8B0,1,40,0,0,0Z"
#define VMS_HTOM_INIT  "i45iv1y4if8uv0w20c1a1,,1,1A0,1,220,0,15,0Zv1w0a1,,0,0f150,0,0,0,0.8B0,1,40,0,0,0Z"
/* PCM presets of pcm_tiny.h: 0 maraca, 1 kick, 2-5 snares, 6 closed hat, 7 open hat, 8 low tom,
 * 9 dry clap, 10 cowbell. f440,0 = recorded pitch. */
#define VMS_CLAP_INIT  "i46iv1y4if8uv0w20c1a1,,1,1A0,1,400,0,15,0Zv1w7p9a1,,0,0f440,0Z"
#define VMS_PERC_INIT  "i47iv1y4if8uv0w20c1a1,,1,1A0,1,400,0,15,0Zv1w7p10a1,,0,0f440,0Z"

#define VMS_DRUM_HIT    "i%dl%.2fZ"          /* synth id, velocity (accent = 1.0, plain = 0.6) */
#define VMS_DRUM_CHOKE  "i%dl0Z"             /* e.g. closed hat chokes the open hat */
#define VMS_DRUM_LEVEL  "i%diV%.3fZ"
#define VMS_DRUM_DECAY  "i%dv0A,,%dZ"        /* ms */
#define VMS_DRUM_TUNE   "i%dv1f%.2fZ"        /* Hz for the sine voices; 440*2^(st/12) for clap/perc */
#define VMS_KICK_TONE   "i40v1f,,,,%.2fZ"    /* pitch-drop depth, octaves (also toms: i44, i45) */
#define VMS_TOM_TONE    "i%dv1f,,,,%.2fZ"
#define VMS_SNARE_TONE  "i41v2a%.3fZ"        /* noise amount */
#define VMS_HAT_TONE    "i%dv0F%.1fZ"        /* high-pass corner, Hz */
#define VMS_HAT_TUNE    "i%dv0R%.2fZ"        /* hats have no pitch: Tune = resonance at the corner */
#define VMS_PCM_TONE    "i%dv1p%dZ"          /* which sample */

/* ---- Bus effects (bus 4, 5 or 6) ---------------------------------------------------------
 * Order in the engine: bus sum -> drive -> (eq, chorus) -> echo -> reverb -> bus volume. */
/* Once per bus while it is silent (bus three times). First message: neutral bus (the old
 * instrument's parts use buses 4..11 and leave level, EQ, chorus, drive and reverb behind).
 * Then the echo: asks for a 1300 ms line (AMY rounds up to 65536 samples = 1365 ms), allocates
 * it now (a level > 0 does that) and switches the echo off again. AMY never grows a line that
 * exists: if something allocated a shorter one on this bus before, long times wrap silently. */
#define VMS_FX_INIT     "y%dV1x0,0,0k0GC0GF0GH0h0Zy%dM0.3,250,1300,0.4,0.3Zy%dM0Z"
#define VMS_DRIVE       "y%dGC1GD%.2fGM%.2fZ" /* drive 1..16, wet mix 0..1 */
#define VMS_DRIVE_OFF   "y%dGC0Z"
#define VMS_ECHO_LEVEL  "y%dM%.3fZ"           /* 0 stops the echo AND freezes its line: old sound returns when it is raised again */
#define VMS_ECHO_TIME   "y%dM,%dZ"            /* ms, <= 1300 */
#define VMS_ECHO_FEEDBACK "y%dM,,,%.3fZ"
#define VMS_ECHO_LEVEL_FB "y%dM%.3f,,,%.3fZ"  /* level and feedback in one step: the ramp around a time change */
#define VMS_REVERB      "y%dh%.3f,%.3fZ"      /* level (mix), liveness (size) 0..1 */
#define VMS_BUS_LEVEL   "y%dV%.3fZ"           /* 1 = unity */
/* The bus volume the app plays at (BassVoice.MIX, in FX_INIT): AMY's own 1 leaves a tenth of full scale. */
#define VMS_MIX         4.0

#endif
