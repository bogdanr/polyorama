package io.github.bogdanr.polyorama.core.scene

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * The Fantome's sound (plan ghosts-sound v3, owner 2026-10-13: "only the big ghost, cute or
 * scary"): the pass ghost's voice ([GhostSynth]) on the wall it is over, hopping to the next
 * wall with it (one sound, one speaker, [CemeterySound.HOP_S] crossfade at the seam), loudness
 * following its fade in/out. Nothing else: silence between passes (the fans are noise enough).
 * A pure function of (seed, time) like the picture, so every wall agrees with no message.
 */
object GhostSound {
    /** The pass voice heard on one wall at one instant: [gain] 0..1 = share on the wall x fade. */
    data class Voice(val startS: Double, val variant: Int, val gain: Double)

    /** World px/s of the pass ghost in a room of [walls] (see [Ghosts.pass]). */
    fun passSpeed(walls: Int) = (walls * Ghosts.WALL_W + 3 * Ghosts.MARGIN) / Ghosts.PASS_S

    fun voice(seed: Long, passes: Int, t: Double, wall: Int, walls: Int): Voice? {
        val e = Ghosts.passEvent(seed, passes, t) ?: return null
        val p = Ghosts.pass(seed, passes, t, walls * Ghosts.WALL_W) ?: return null
        val band = passSpeed(walls) * CemeterySound.HOP_S
        val g = (p.alpha / 0.92).coerceIn(0.0, 1.0) * CemeterySound.wallShare(p.x, wall, walls, band)
        return Voice(e.startS, Ghosts.passVariant(seed, e), g)
    }
}

/**
 * Renders one wall's mono stream for the Fantome. The voices are built by [build] (slow: call it
 * off the audio thread) and handed over with [install]; a pass whose voice is not built yet stays
 * silent. With [render]'s `playing` false the stream fades out ([silent]).
 */
class GhostAudio(val rate: Int = GhostSynth.RATE) {
    companion object {
        /** Peak of a voice at `sound=loud`, before the soft limiter. */
        const val MASTER = 0.55

        /** The [GhostSynth.VARIANTS] voices of [style] as 16-bit (half the memory of floats). */
        fun build(style: Int, rate: Int = GhostSynth.RATE): Array<ShortArray> {
            val s = GhostSynth(rate)
            return Array(GhostSynth.VARIANTS) { v ->
                val f = s.voice(style, v)
                ShortArray(f.size) { (f[it] * 32767f).toInt().coerceIn(-32767, 32767).toShort() }
            }
        }
    }

    @Volatile private var bank: Array<ShortArray>? = null
    @Volatile var bankStyle = -1; private set

    fun install(style: Int, voices: Array<ShortArray>) { bank = voices; bankStyle = style }

    private var gain = 0.0
    private var level = 0.0
    private var fade = 0.0
    private val fadeK = 1 - exp(-1.0 / (0.06 * rate))
    private val acc = DoubleArray(4096)

    val silent get() = fade < 1e-3
    /** 1 while a pass voice sounds on this wall. */
    var voices = 0; private set

    /**
     * [n] samples from show sample [pos] (sample 0 = the scene's t0). [style] 0/1, [sound] the
     * `sound` option index, [passes] the `passes` option index.
     */
    fun render(out: FloatArray, n: Int, pos: Long, seed: Long, style: Int, sound: Int, passes: Int,
               wall: Int, walls: Int, playing: Boolean) {
        for (i in 0 until n) acc[i] = 0.0
        val t0 = pos.toDouble() / rate
        val v = GhostSound.voice(seed, passes, t0, wall, walls)
        val vEnd = GhostSound.voice(seed, passes, t0 + n.toDouble() / rate, wall, walls)
        val g0 = gain
        val g1 = if (v == null) 0.0 else (vEnd?.gain ?: 0.0)
        gain = g1
        val b = bank
        voices = 0
        if (v != null && b != null && bankStyle == style && (g0 > 0 || g1 > 0)) {
            val s = b[v.variant]
            val start = Math.round(v.startS * rate)
            val off = pos - start
            val from = maxOf(0L, -off).toInt()
            val to = minOf(n.toLong(), s.size - off).toInt()
            val k = 1.0 / 32767.0
            for (i in from until to) acc[i] = s[(off + i).toInt()] * k * (g0 + (g1 - g0) * i / n)
            if (to > from) voices = 1
        }
        val v0 = level
        val v1 = CemeterySound.LEVEL.getOrElse(sound) { 0.0 }
        level = v1
        val target = if (playing) 1.0 else 0.0
        for (i in 0 until n) {
            fade += (target - fade) * fadeK
            val y = acc[i] * MASTER * (v0 + (v1 - v0) * i / n) * fade
            out[i] = (if (abs(y) <= 0.6) y else (if (y > 0) 1 else -1) * (0.6 + 0.4 * tanh((abs(y) - 0.6) / 0.4))).toFloat()
        }
    }

    fun rms(a: FloatArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += a[i].toDouble() * a[i]
        return sqrt(s / maxOf(n, 1))
    }
}
