package io.github.bogdanr.polyorama.core.sampler

import java.util.Locale
import kotlin.math.pow

/**
 * The sampler's pads as the engine hears them: the wire strings of `synth/src/test/native/sampler_recipes.h`, which
 * `run.sh sampler` executes and measures. Change a string there, with its test, and then here
 * ([SamplerVoiceTest] reads the header and compares). Why a pad is one PCM oscillator in loop-for-ever mode is told
 * there too.
 */
object SamplerVoice {
    /** One of the four whose stems the room's mixer takes (4-7), so the sampler has a place in the room: the one kept for a lead that is not there yet. */
    const val BUS = 6
    /**
     * The first pad's synth; pad p is synth [PAD0] + p. Everywhere here a pad may be [PADS] more than it is: the same pad
     * of the other kit, the one that is made ready while this one plays (synths 96-111).
     */
    const val PAD0 = 80
    const val PADS = 16
    /** A let-go sound has faded after this long. */
    const val RELEASE_MS = 15

    const val INIT = "i%div1y%dif8uv0w7p%dww4a1,,1,1A0,1,0,1,15,0f440,0Z"
    const val SAMPLE = "i%dv0p%dZ"
    const val HIT = "i%dl%.2fZ"
    const val OFF = "i%dl0Z"
    const val LEVEL = "i%diV%.3fZ"
    const val TUNE = "i%dv0f%.2f,0Z"
    const val PAN = "i%dv0Q%.2fZ"
    const val BUS_LEVEL = "y%dV%.3fZ"
    const val SPACE = "y%dM%.3f,%.1f,1000,%.2f,0.55Zy%dh%.3f,0.80,0.45,3000Z"

    // The engine's parser stops at an exponent and knows only a point: never the phone's own number format.
    private fun f(format: String, vararg a: Any) = String.format(Locale.ROOT, format, *a)

    /** The pad's voice, playing the loaded sample [preset] (`Synth.loadSample`). Once per engine start, before anything else of the pad. */
    fun init(pad: Int, preset: Int) = f(INIT, PAD0 + pad, BUS, preset)
    /** Another recording on the pad. Send it before the old one is unloaded. */
    fun sample(pad: Int, preset: Int) = f(SAMPLE, PAD0 + pad, preset)
    /** Struck, [velocity] 0..1 (half the velocity is half the peak). */
    fun hit(pad: Int, velocity: Float) = f(HIT, PAD0 + pad, velocity.coerceIn(0.01f, 1f))
    /** Let go: fades in [RELEASE_MS] and stops. Not sent to a sound that is to play to its end. */
    fun off(pad: Int) = f(OFF, PAD0 + pad)
    fun level(pad: Int, level: Float) = f(LEVEL, PAD0 + pad, level.coerceIn(0f, 4f))
    /** [semitones] above the recording's own pitch (and that much shorter). */
    fun tune(pad: Int, semitones: Float) = f(TUNE, PAD0 + pad, 440.0 * 2.0.pow(semitones.coerceIn(-36f, 36f) / 12.0))
    /** 0 left .. 1 right. */
    fun pan(pad: Int, pan: Float) = f(PAN, PAD0 + pad, pan.coerceIn(0f, 1f))
    /** The room and the echo behind the pads, [much] 0 (none) .. 1, heard from its first quarter on; the echo comes back after three of the beat's steps, [stepMs] each. */
    fun space(much: Float, stepMs: Double): String { val m = Math.pow(much.coerceIn(0f, 1f).toDouble(), 0.6).toFloat(); return f(SPACE, BUS, m * 0.55f, minOf(3 * stepMs, 990.0), 0.25f + 0.3f * m, BUS, m * 0.6f) }
    fun busLevel(level: Float) = f(BUS_LEVEL, BUS, level.coerceIn(0f, 16f))
}
