/* AMY platform hooks for a host that drives rendering itself (as AMY's Godot binding does):
 * no I2S, no miniaudio. MIDI parsing (amy_midi.c) is linked; on __linux__ without AMY_ALSA it
 * has no device layer, so MIDI arrives through pse_midi_in() only. */
#include <stddef.h>
#include <stdint.h>

void amy_platform_init(void) {}
void amy_platform_deinit(void) {}
void amy_update_tasks(void) {}
int16_t *amy_render_audio(void) { return (int16_t *)0; }
size_t amy_i2s_write(const uint8_t *buffer, size_t nbytes) {
    (void)buffer;
    return nbytes;
}
/* Only AMY's examples.c (demo sequences we never run) sleeps. */
void delay_ms(uint32_t ms) { (void)ms; }

#ifndef __ANDROID__
/* Host builds (tests) have no audio output: offline mode only. */
#include "pse.h"
int pse_output_open(const pse_config *cfg, int sample_rate, int64_t first_frame) {
    (void)first_frame;
    (void)cfg;
    (void)sample_rate;
    return -1;
}
void pse_output_close(void) {}
#endif
