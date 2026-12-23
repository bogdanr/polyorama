package io.github.bogdanr.polyorama.core.vms

import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

/** What a drum voice's handle changes. Every voice has the same four. */
enum class DrumParam { TUNE, DECAY, TONE, LEVEL }

/**
 * The eight voices of the VMS-1 drum machine (plan VMS-1 v1, section 2): kick, snare, toms and hats are
 * built from oscillators and noise, clap and perc are the engine's 808 samples. Each voice is its own
 * one-voice synth, so its handles are plain messages to that synth.
 *
 * The kick has a beater (a few milliseconds of noise) before its falling tone, the snare two tones of its skin under the
 * rattle, and the hats two clashing squares of metal in their noise.
 *
 * The wire strings are the ones `synth/src/test/native/vms_recipe_test.c` verifies on rendered audio
 * (`vms_recipes.h`); `VmsDrumTest` checks that this file and that header agree.
 *
 * Tone is each voice's character: how far the pitch drops (kick, toms), how much noise (snare), how
 * bright (hats), which sample (clap, perc). Tune is its pitch; hats have none, so theirs is the ring
 * at the edge of their brightness.
 */
enum class DrumVoice(
    val synth: Int, val label: String, private val recipe: String, val decayMs: Double,
    private val tune: Double, private val tuneLo: Double, private val tuneHi: Double,
    private val tone: Double, private val toneLo: Double, private val toneHi: Double,
    /** The voice's highest sample when struck at full velocity and level 1, as `run.sh taps` measures it: the picture's scale. */
    val peak: Double,
) {
    KICK(40, "Kick", "i40iv1y4if8uv0w20c1a1,,1,1A0,1,300,0,15,0Zv1w0c2a1,,0,0f50,0,0,0,2.5B0,1,34,0,0,0Zv2w5a0.4,,0,1G1F4000,0R0.7A0,1,8,0,0,0Z", 300.0, 50.0, 30.0, 110.0, 2.5, 0.0, 4.0, 0.770),
    SNARE(41, "Snare", "i41iv1y4if8uv0w20c1a1,,1,1A0,1,180,0,15,0Zv1w0c3a0.85,,0,1f185,0,0,0,0.6B0,1,25,0,0,0A0,1,150,0,0,0Zv3w0c2a0.45,,0,1f331,0,0,0,0.4B0,1,20,0,0,0A0,1,80,0,0,0Zv2w5a0.5,,0,0G3F1400,0R1Z", 180.0, 185.0, 110.0, 330.0, 0.5, 0.0, 1.0, 1.389),
    HAT(42, "Hat", "i42iv1y4if8uv0w20c1a1,,1,1G3F7000,0R1.2A0,1,45,0,15,0Zv1w5c2a0.55,,0,0Zv2w1c3a0.4,,0,0f3170,0Zv3w1a0.4,,0,0f4483,0Z", 45.0, 1.2, 0.7, 4.0, 7000.0, 3000.0, 12000.0, 0.788),
    OPEN_HAT(43, "Open hat", "i43iv1y4if8uv0w20c1a1,,1,1G3F7000,0R1.2A0,1,350,0,15,0Zv1w5c2a0.55,,0,0Zv2w1c3a0.4,,0,0f3170,0Zv3w1a0.4,,0,0f4483,0Z", 350.0, 1.2, 0.7, 4.0, 7000.0, 3000.0, 12000.0, 0.973),
    LOW_TOM(44, "Low tom", "i44iv1y4if8uv0w20c1a1,,1,1A0,1,280,0,15,0Zv1w0a1,,0,0f90,0,0,0,0.8B0,1,40,0,0,0Z", 280.0, 90.0, 55.0, 160.0, 0.8, 0.0, 3.0, 0.718),
    HIGH_TOM(45, "High tom", "i45iv1y4if8uv0w20c1a1,,1,1A0,1,220,0,15,0Zv1w0a1,,0,0f150,0,0,0,0.8B0,1,40,0,0,0Z", 220.0, 150.0, 90.0, 260.0, 0.8, 0.0, 3.0, 0.721),
    CLAP(46, "Clap", "i46iv1y4if8uv0w20c1a1,,1,1A0,1,400,0,15,0Zv1w7p9a1,,0,0f440,0Z", 400.0, 0.0, -12.0, 12.0, 0.0, 0.0, 2.0, 0.552),
    PERC(47, "Perc", "i47iv1y4if8uv0w20c1a1,,1,1A0,1,400,0,15,0Zv1w7p10a1,,0,0f440,0Z", 400.0, 0.0, -12.0, 12.0, 0.0, 0.0, 2.0, 0.709);

    /** The kind of sound, which decides what Tune and Tone are. */
    val pitched: Boolean get() = this == KICK || this == LOW_TOM || this == HIGH_TOM
    val noise: Boolean get() = this == HAT || this == OPEN_HAT
    val sample: Boolean get() = this == CLAP || this == PERC

    /** Sets the voice up on [bus]. */
    fun init(bus: Int): String = recipe.replaceFirst("y4", "y$bus")

    fun default(p: DrumParam): Double = when (p) { DrumParam.TUNE -> tune; DrumParam.DECAY -> decayMs; DrumParam.TONE -> tone; DrumParam.LEVEL -> 0.8 }
    fun lo(p: DrumParam): Double = when (p) { DrumParam.TUNE -> tuneLo; DrumParam.DECAY -> 20.0; DrumParam.TONE -> toneLo; DrumParam.LEVEL -> 0.0 }
    fun hi(p: DrumParam): Double = when (p) { DrumParam.TUNE -> tuneHi; DrumParam.DECAY -> 1000.0; DrumParam.TONE -> toneHi; DrumParam.LEVEL -> LEVEL_MAX }
    /** Times and frequencies move on a logarithmic scale. */
    fun log(p: DrumParam): Boolean = p == DrumParam.DECAY || (p == DrumParam.TUNE && !sample) || (p == DrumParam.TONE && noise)

    fun norm(p: DrumParam, value: Double): Double =
        (if (log(p)) ln(value / lo(p)) / ln(hi(p) / lo(p)) else (value - lo(p)) / (hi(p) - lo(p))).coerceIn(0.0, 1.0)
    fun value(p: DrumParam, norm: Double): Double {
        val n = norm.coerceIn(0.0, 1.0)
        val v = if (log(p)) lo(p) * (hi(p) / lo(p)).pow(n) else lo(p) + (hi(p) - lo(p)) * n
        return if (sample && (p == DrumParam.TONE || p == DrumParam.TUNE)) Math.rint(v) else v   // whole samples, whole semitones
    }

    /** The message that carries [value] of [p] to the engine. */
    fun wire(p: DrumParam, value: Double): String = when (p) {
        DrumParam.LEVEL -> "i${synth}iV${num(value, 3)}Z"
        DrumParam.DECAY -> "i${synth}v0A,,${value.toInt()}Z"
        DrumParam.TUNE -> when {
            noise -> "i${synth}v0R${num(value, 2)}Z"
            sample -> "i${synth}v1f${num(440 * 2.0.pow(value / 12), 2)}Z"
            this == SNARE -> "i41v1f${num(value, 2)}Zi41v3f${num(value * SNARE_SECOND, 2)}Z"        // (the skin's second tone goes along)
            else -> "i${synth}v1f${num(value, 2)}Z"
        }
        DrumParam.TONE -> when {
            this == SNARE -> "i41v2a${num(value, 3)}Z"
            noise -> "i${synth}v0F${num(value, 1)}Z"
            sample -> "i${synth}v1p${SAMPLES[if (this == CLAP) 0 else 1][value.toInt().coerceIn(0, 2)]}Z"
            else -> "i${synth}v1f,,,,${num(value, 2)}Z"
        }
    }

    /** The value as a person reads it. */
    fun text(p: DrumParam, value: Double): String = when (p) {
        DrumParam.LEVEL -> "${Math.round(value / LEVEL_MAX * 100)} %"
        DrumParam.DECAY -> if (value >= 1000) String.format(Locale.ROOT, "%.1f s", value / 1000) else "${Math.round(value)} ms"
        DrumParam.TUNE -> when { noise -> String.format(Locale.ROOT, "%.1f", value); sample -> (if (value > 0) "+" else "") + value.toInt(); else -> "${Math.round(value)} Hz" }
        DrumParam.TONE -> when {
            this == SNARE -> "${Math.round(value * 100)} %"
            noise -> String.format(Locale.ROOT, "%.1f kHz", value / 1000)
            sample -> "${value.toInt() + 1}"
            else -> String.format(Locale.ROOT, "%.1f", value)
        }
    }

    fun hit(accent: Boolean): String = "i${synth}l${if (accent) "1.00" else "0.60"}Z"
    /** A hit at [level] (the engine's velocity, 0..1): [levelOf] a MIDI velocity. */
    fun hit(level: Double): String = "i${synth}l${num(level.coerceIn(0.01, 1.0), 2)}Z"
    /** Moves the voice to [bus] while it runs. */
    fun toBus(bus: Int): String = "i${synth}y${bus}Z"
    /** Stops the voice (a closed hat chokes the open one; a voice that has rung out is told so, or it keeps costing CPU). */
    val off: String get() = "i${synth}l0Z"

    companion object {
        const val VELOCITY = 0.6
        /** A struck skin's second tone stands this far above its first. */
        private const val SNARE_SECOND = 1.79
        const val LEVEL_MAX = 1.2
        /**
         * The level of a hit struck with MIDI [velocity] (1..127): a plain hit (0.6) at 100, softer below it down to
         * ghost notes, rising to an accent (1.0) at [VmsInstrument.ACCENT_VELOCITY] (110) and above, as before.
         * 0 (no velocity known) is a plain hit.
         */
        fun levelOf(velocity: Int): Double = when {
            velocity <= 0 -> VELOCITY
            velocity >= VmsInstrument.ACCENT_VELOCITY -> 1.0
            velocity >= 100 -> VELOCITY + (1.0 - VELOCITY) * (velocity - 100) / (VmsInstrument.ACCENT_VELOCITY - 100.0)
            else -> maxOf(0.05, VELOCITY * velocity / 100.0)
        }
        const val BUS = 4
        /** The voice being looked at plays on a bus of its own, so its picture shows that voice and nothing else. */
        const val FOCUS_BUS = 7
        /** Clap's and perc's samples (the engine's 808 set): clap, two snares; cowbell, maraca, closed hat. */
        private val SAMPLES = arrayOf(intArrayOf(9, 3, 5), intArrayOf(10, 0, 6))
        fun fxInit(bus: Int) = "y${bus}V1x0,0,0k0GC0GF0GH0h0Zy${bus}M0.3,250,1300,0.4,0.3Zy${bus}M0Z"
        private fun num(v: Double, digits: Int) = String.format(Locale.ROOT, "%.${digits}f", v)
    }
}

/**
 * A pattern: eight voices by sixteen steps, each step of a voice silent or struck, and one more row for the whole
 * kit: the accents. A struck step keeps how hard ([level]: a MIDI velocity, 1-127), so what Record keeps sounds as it
 * was played; as a kind ([get]) it is a hit, or from [VmsInstrument.ACCENT_VELOCITY] on an accented hit. On a step
 * that has an accent every voice that plays is struck harder (as on a TR-808); a voice's own accent (a pad struck hard
 * while recording, or a step written hard) is struck harder alone.
 */
class DrumPattern {
    private val cells = ByteArray(DrumVoice.values().size * STEPS)
    private val accents = BooleanArray(STEPS)

    /** What kind of step [step] of [v] is: [OFF], [HIT], or [ACCENT] when it is struck at least [VmsInstrument.ACCENT_VELOCITY] hard. */
    operator fun get(v: DrumVoice, step: Int): Int = cells[v.ordinal * STEPS + step].toInt().let { if (it == 0) OFF else if (it < VmsInstrument.ACCENT_VELOCITY) HIT else ACCENT }
    /** Makes the step silent ([OFF]), a plain hit ([HIT]: [HIT_LEVEL]) or an accented one ([ACCENT]: [ACCENT_LEVEL]). */
    operator fun set(v: DrumVoice, step: Int, value: Int) { cells[v.ordinal * STEPS + step] = (when (value.coerceIn(OFF, ACCENT)) { HIT -> HIT_LEVEL; ACCENT -> ACCENT_LEVEL; else -> 0 }).toByte() }
    /** How hard [step] of [v] is struck: 0 = silent, else a MIDI velocity (1-127). */
    fun level(v: DrumVoice, step: Int): Int = cells[v.ordinal * STEPS + step].toInt()
    fun setLevel(v: DrumVoice, step: Int, velocity: Int) { cells[v.ordinal * STEPS + step] = velocity.coerceIn(0, 127).toByte() }
    /** One press on a step: a hit, or silent again. */
    fun toggle(v: DrumVoice, step: Int): Int { val n = if (this[v, step] == OFF) HIT else OFF; this[v, step] = n; return n }

    /** True when nothing at all is in the pattern: no hit, no accent. An empty slot. */
    val empty: Boolean get() { for (c in cells) if (c.toInt() != 0) return false; for (a in accents) if (a) return false; return true }

    /** Everything taken out. */
    fun clear() { cells.fill(0); accents.fill(false) }

    /** True when [step] has an accent. */
    fun accent(step: Int): Boolean = accents[step]
    fun accent(step: Int, on: Boolean) { accents[step] = on }

    /** True when [v] plays nowhere in the pattern. */
    fun silent(v: DrumVoice): Boolean { for (s in 0 until STEPS) if (level(v, s) != 0) return false; return true }

    fun copyFrom(o: DrumPattern) { System.arraycopy(o.cells, 0, cells, 0, cells.size); System.arraycopy(o.accents, 0, accents, 0, STEPS) }

    /** Everything in one row of bytes (how hard each of the voices' steps is struck, then the accents), and back: for a copy sent to another device. */
    fun bytes(): ByteArray = ByteArray(cells.size + STEPS).also { System.arraycopy(cells, 0, it, 0, cells.size); for (s in 0 until STEPS) it[cells.size + s] = if (accents[s]) 1 else 0 }
    fun load(b: ByteArray, from: Int) { for (i in cells.indices) cells[i] = b[from + i].toInt().coerceIn(0, 127).toByte(); for (s in 0 until STEPS) accents[s] = b[from + cells.size + s].toInt() != 0 }

    /** Fills the pattern from one line per voice (`.` silent, `x` hit, `X` accented hit) and, after the voices, one for the accents. */
    fun load(vararg rows: String) {
        val voices = DrumVoice.values().size
        for ((r, row) in rows.withIndex()) for (s in 0 until minOf(STEPS, row.length))
            if (r < voices) cells[r * STEPS + s] = (when (row[s]) { 'x' -> HIT_LEVEL; 'X' -> ACCENT_LEVEL; else -> 0 }).toByte() else if (r == voices) accents[s] = row[s] == 'x'
    }

    companion object {
        const val STEPS = 16
        const val OFF = 0
        const val HIT = 1
        const val ACCENT = 2
        /** How hard a plain hit and an accented one are struck when nothing says more: what [set] writes. */
        const val HIT_LEVEL = 100
        const val ACCENT_LEVEL = 127
        /** How many bytes [bytes] gives. */
        val BYTES = DrumVoice.values().size * STEPS + STEPS
        /**
         * How hard a step is written for a pad struck with MIDI [velocity]: as hard as it was struck, but never softer
         * than [VmsInstrument.STEP_FLOOR] (a written step must be heard); 0 (no velocity known) is a plain hit.
         */
        fun written(velocity: Int): Int = if (velocity <= 0) HIT_LEVEL else levelOf(tier(velocity, pad = true))
        /** A soft step: half a plain hit. With [HIT_LEVEL] and [ACCENT_LEVEL], the three a pad writes (owner 2026-12-20: "3 loudness levels depending on how hard someone presses"). */
        const val SOFT_LEVEL = 50
        /**
         * A pad struck softer than this writes a soft step; from [PAD_HARD] on a hard one. The SMC-PAD's lightest touch
         * already says about 70 (owner 2026-12-20: "when I press as softly as I can it says at least 70"), and his
         * ordinary taps measured 71 to 102: the three share what is left above that.
         */
        const val PAD_SOFT = 84
        const val PAD_HARD = 106
        /**
         * Which of the three a velocity is: 0 = silent, 1 = soft, 2 = a plain hit, 3 = hard. [pad]: as a pad's strike is
         * judged when it writes a step; else as a step's stored level reads (anything from
         * [VmsInstrument.ACCENT_VELOCITY] is hard, as it sounds).
         */
        fun tier(velocity: Int, pad: Boolean = false): Int = when {
            velocity <= 0 -> 0
            velocity < (if (pad) PAD_SOFT else (SOFT_LEVEL + HIT_LEVEL) / 2) -> 1
            velocity < (if (pad) PAD_HARD else VmsInstrument.ACCENT_VELOCITY) -> 2
            else -> 3
        }
        /** What a step of [tier] (1-3) is stored as. */
        fun levelOf(tier: Int): Int = when (tier.coerceIn(0, 3)) { 0 -> 0; 1 -> SOFT_LEVEL; 2 -> HIT_LEVEL; else -> ACCENT_LEVEL }
        /** The groove a new session starts with, so Play does something at once. */
        fun house() = DrumPattern().apply {
            load("x...x...x...x..x", "....x.......x...", "..x...x...x...x.", "..............x.", "................", "................", "....x.......x...", "................",
                "x...x.......x...")
        }
    }
}
