package io.github.bogdanr.polyorama.core.vms

import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

/**
 * The VMS-1 bass (plan VMS-1 v1, section 2): a saw, a square and a sub one octave below, an envelope,
 * a resonant filter that the envelope opens, a drive. Mono.
 *
 * The wire strings are the ones `synth/src/test/native/vms_recipe_test.c` verifies on rendered
 * audio (`vms_recipes.h`); `BassVoiceTest` checks that this file and that header agree. AMY's parser
 * silently cuts a number with an exponent, so every number is written in plain decimals.
 */
object BassVoice {
    const val SYNTH = 48
    const val BUS = 5

    /** Once per bus while silent: the old instrument used this bus too, so nothing is assumed about it. */
    const val FX_INIT = "y5V1x0,0,0k0GC0GF0GH0h0Zy5M0.3,250,1300,0.4,0.3Zy5M0Z"

    const val INIT = "i48iv1y5if8u" +
        "v1w4a1,,0,0f5,0Z" +
        "v0w20c2L1G4a0.8,,1,1,0A2,1,180,0.6,90,0B2,1,220,0,90,0F150,0,2,0,4,0R2.5Z" +
        "v2w3c3L1a0.7,,0,0f440,1Z" +
        "v3w1c4L1a0.5,,0,0f441.5,1d0.5Z" +
        "v4w1L1a0.6,,0,0f220,1Z"

    const val VELOCITY = 0.6
    const val ACCENT = 1.0
    /** The highest the filter's cutoff is ever put by a pressed note, in Hz: well under half the engine's rate, where its filter stops being one. */
    const val CUTOFF_TOP = 16000.0

    /** A struck note. Glide is switched off first: AMY's glide memory is not initialised. */
    fun noteOn(note: Int, accent: Boolean = false) = "i48m0Zi48n${note}l${num(if (accent) ACCENT else VELOCITY, 2)}Z"
    /** The same at [level] (the engine's velocity: [VELOCITY] plain to [ACCENT]; it opens the filter too). */
    fun noteOn(note: Int, level: Double) = "i48m0Zi48n${note}l${num(level.coerceIn(0.01, 1.0), 2)}Z"
    /**
     * The level of a note struck with MIDI [velocity] (1..127): between a plain note ([VELOCITY], up to 64) and an
     * accent ([ACCENT], from [VmsInstrument.ACCENT_VELOCITY] on). 0 (no velocity known) is a plain note.
     */
    fun levelOf(velocity: Int): Double =
        if (velocity <= 0) VELOCITY else VELOCITY + (ACCENT - VELOCITY) * ((velocity - 64) / (VmsInstrument.ACCENT_VELOCITY - 64.0)).coerceIn(0.0, 1.0)
    /** The sounding note moves to [note] over about [glideMs]; the envelopes keep running. */
    fun slide(note: Int, glideMs: Int) = "i48m${glideMs}Zi48n${note}Z"
    const val NOTE_OFF = "i48l0Z"

    fun wave(saw: Double, square: Double) = "i48v2a${num(saw, 3)}Zi48v3a${num(square, 3)}Z"
    fun sub(level: Double) = "i48v4a${num(level, 3)}Z"
    fun octave(o: Int): String { val k = 2.0.pow(o); return "i48v2f${num(440 * k, 2)},1Zi48v3f${num(441.5 * k, 2)},1Zi48v4f${num(220 * k, 2)},1Z" }
    fun attack(ms: Int) = "i48v0A${ms}Z"
    fun decay(ms: Int) = "i48v0A,,${ms}Z"
    fun sustain(level: Double) = "i48v0A,,,${num(level, 3)}Z"
    fun release(ms: Int) = "i48v0A,,,,${ms}Z"
    fun cutoff(hz: Double) = "i48v0F${num(hz, 1)}Z"
    fun resonance(q: Double) = "i48v0R${num(q, 2)}Z"
    fun envAmount(octaves: Double) = "i48v0F,,,,${num(octaves, 2)}Z"
    fun drive(amount: Double) = if (amount < 0.02) "y5GC0Z" else "y5GC1GD${num(1 + 11 * amount, 2)}GM${num(0.3 + 0.6 * amount, 2)}Z"

    /** Hz of a MIDI note. */
    fun hz(note: Int) = 440.0 * 2.0.pow((note - 69) / 12.0)

    private fun num(v: Double, digits: Int) = String.format(Locale.ROOT, "%.${digits}f", v)
}

/**
 * What a handle changes. A value lives in real units between [min] and [max]; a handle moves it
 * through [norm] (0..1), on a logarithmic scale for times and frequencies.
 */
enum class BassParam(val min: Double, val max: Double, val default: Double, val log: Boolean = false, val unit: String = "") {
    WAVE(0.0, 1.0, 0.6, unit = "%"),
    SUB(0.0, 1.0, 0.6, unit = "%"),
    OCTAVE(-1.0, 1.0, 0.0),
    GLIDE(0.0, 400.0, 60.0, unit = "ms"),
    ATTACK(2.0, 1000.0, 2.0, log = true, unit = "ms"),
    DECAY(20.0, 2000.0, 180.0, log = true, unit = "ms"),
    SUSTAIN(0.0, 1.0, 0.6, unit = "%"),
    RELEASE(20.0, 3000.0, 90.0, log = true, unit = "ms"),
    /** The default leaves the held note's harmonics up to about 1 kHz: a phone's speaker plays nothing of a bass below 300 Hz. */
    CUTOFF(60.0, 6000.0, 420.0, log = true, unit = "Hz"),
    RESONANCE(0.5, 8.0, 1.8, log = true),
    ENV_AMOUNT(0.0, 6.0, 2.5, unit = "oct"),
    DRIVE(0.0, 1.0, 0.0, unit = "%");

    fun norm(value: Double): Double = (if (log) ln(value / min) / ln(max / min) else (value - min) / (max - min)).coerceIn(0.0, 1.0)
    fun value(norm: Double): Double { val n = norm.coerceIn(0.0, 1.0); return if (log) min * (max / min).pow(n) else min + (max - min) * n }
}

/** The bass's settings and the wire messages that carry them to the engine. */
class BassSettings {
    private val v = DoubleArray(BassParam.values().size) { BassParam.values()[it].default }
    /**
     * How hard the held note is pressed, 0..1 (a pad's aftertouch, pad layout plan VP7; [BassEngine.pressure] sets it):
     * for as long, the filter stands up to [VmsInstrument.PRESSURE_OCTAVES] above [BassParam.CUTOFF] ([cutoffNow]).
     * It is no setting: Cutoff itself stays where it is.
     */
    @Volatile var pressure = 0.0
        internal set

    operator fun get(p: BassParam) = v[p.ordinal]
    fun norm(p: BassParam) = p.norm(v[p.ordinal])

    /** Sets [p] from a handle position; returns the wire message, or null when nothing changed. */
    fun setNorm(p: BassParam, norm: Double): String? {
        var x = p.value(norm)
        if (p == BassParam.OCTAVE) x = Math.rint(x)
        if (x == v[p.ordinal]) return null
        v[p.ordinal] = x
        return wire(p)
    }

    fun wire(p: BassParam): String = when (p) {
        BassParam.WAVE -> BassVoice.wave(sawLevel, squareLevel)
        BassParam.SUB -> BassVoice.sub(subLevel)
        BassParam.OCTAVE -> BassVoice.octave(this[p].toInt())
        BassParam.GLIDE -> ""                       // travels with each slide
        BassParam.ATTACK -> BassVoice.attack(this[p].toInt())
        BassParam.DECAY -> BassVoice.decay(this[p].toInt())
        BassParam.SUSTAIN -> BassVoice.sustain(this[p])
        BassParam.RELEASE -> BassVoice.release(this[p].toInt())
        BassParam.CUTOFF -> BassVoice.cutoff(cutoffNow())
        BassParam.RESONANCE -> BassVoice.resonance(this[p])
        BassParam.ENV_AMOUNT -> BassVoice.envAmount(this[p])
        BassParam.DRIVE -> BassVoice.drive(this[p])
    }

    /** Every setting, for a freshly started engine. */
    fun wireAll(): String = BassParam.values().joinToString("") { wire(it) }

    /**
     * Where the filter's cutoff stands right now, in Hz, as the engine is given it: the Cutoff setting, raised by the
     * [pressure] on a held note (at most to [BassVoice.CUTOFF_TOP]).
     */
    fun cutoffNow(): Double =
        if (pressure <= 0.0) this[BassParam.CUTOFF] else minOf(this[BassParam.CUTOFF] * 2.0.pow(VmsInstrument.PRESSURE_OCTAVES * pressure), BassVoice.CUTOFF_TOP)

    /**
     * Where the filter sits [sinceOnMs] after a note was struck, in Hz: from where the cutoff stands ([cutoffNow]: a
     * pressed note's is higher) the engine opens it two octaves per unit of velocity, and by [BassParam.ENV_AMOUNT]
     * octaves at the strike, falling back over 220 ms. A model of the engine's rule, used for the guide curve only.
     */
    fun cutoffAt(sinceOnMs: Double, velocity: Double = BassVoice.VELOCITY): Double {
        val eg = when { sinceOnMs < 0 -> 0.0; sinceOnMs < 2 -> sinceOnMs / 2; sinceOnMs < 222 -> 1 - (sinceOnMs - 2) / 220; else -> 0.0 }
        return cutoffNow() * 2.0.pow(2 * velocity + this[BassParam.ENV_AMOUNT] * eg)
    }

    /** The oscillator levels the engine is given: saw, square, sub. */
    val sawLevel get() = 1.1 * this[BassParam.WAVE]
    val squareLevel get() = 1.1 * (1 - this[BassParam.WAVE])
    val subLevel get() = this[BassParam.SUB]

    /**
     * How loud the sound is after the envelope while the envelope is fully open (RMS, in the taps' units): the three
     * oscillators add in power (a saw's is a third of its level squared), times the voice's own 0.8 and the velocity.
     * The envelope picture measures the note against this. The rule matches the engine: for its recipe's own levels
     * (0.7, 0.5, 0.6) the oscillators alone come to 0.879, and `run.sh taps` measures 0.886.
     */
    fun openLoudness(velocity: Double = BassVoice.VELOCITY): Double =
        0.8 * velocity * Math.sqrt(sawLevel * sawLevel / 3 + squareLevel * squareLevel + subLevel * subLevel)

    /** The value as a person reads it: "180 ms", "60 %", "1.2 kHz". */
    fun text(p: BassParam): String {
        val x = this[p]
        return when {
            p.unit == "%" -> "${Math.round(x * 100)} %"
            p.unit == "Hz" -> if (x >= 1000) String.format(Locale.ROOT, "%.1f kHz", x / 1000) else "${Math.round(x)} Hz"
            p.unit == "ms" -> if (x >= 1000) String.format(Locale.ROOT, "%.1f s", x / 1000) else "${Math.round(x)} ms"
            p.unit == "oct" -> String.format(Locale.ROOT, "+%.1f", x)
            p == BassParam.OCTAVE -> (if (x > 0) "+" else "") + x.toInt()
            else -> String.format(Locale.ROOT, "%.1f", x)
        }
    }
}
