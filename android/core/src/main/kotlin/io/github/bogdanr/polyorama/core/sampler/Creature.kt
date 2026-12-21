package io.github.bogdanr.polyorama.core.sampler

import io.github.bogdanr.polyorama.core.paint.Palette
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The sampler's creatures (plan sampler v1, SA1). A sound is a creature, and the creature's body is the sound's own
 * waveform: one line bent into a ring, the beginning of the sound at the top of the head, its end under the chin, the
 * same on the left and on the right (the two halves of a waveform as an editor draws it, above and below its axis).
 * So a kick is a drop with a pointed head, a snare wears a rough crown, a voice has lumps where its syllables are, a
 * long soft tone is round and fat, and the same sound is always the same creature.
 *
 * [SoundShape] is what is measured of a sound, once; [Creature.draw] turns it and a [CreaturePose] (asleep, singing,
 * being born) into lines for whoever draws: a wall's line batch, a phone's canvas, a test's image.
 */

/** The six families of sounds; each has one of the six accents (`Design.accent`, mirrored by [Palette.COLORS]). */
enum class Family(val accent: Int) {
    /** Low and struck: kicks, toms, knocks. */
    BOOM(1),
    /** Struck, neither low nor thin: snares, claps. */
    SNAP(2),
    /** Thin and struck: hats, ticks, shakers. */
    TICK(0),
    /** Held, in the middle: voices, most of what a room says. */
    VOICE(3),
    /** Held and low: basses, drones. */
    HUM(4),
    /** Held and high: whistles, bells. */
    SHINE(5);

    /** 0xRRGGBB. */
    val colour: Int get() = Palette.COLORS[accent] and 0xFFFFFF
}

class SoundShape private constructor(
    val seconds: Float,
    /** The loudest sample, 0..1 of full scale; 1 or more = the take clipped. */
    val peak: Float,
    /** The sound's outline: the loudest moment of each of [BINS] equal pieces, 0..1 of [peak]. */
    val env: FloatArray,
    /** The outline as the body wears it: smoother the more the sound is a tone, rough when it is noise. */
    val skin: FloatArray,
    /** 0 a rumble .. 1 a hiss. */
    val bright: Float,
    /** 0 noise .. 1 a steady tone. */
    val tonal: Float,
    /** How much of its time the sound is loud, 0..1 (the mean of [env]). */
    val body: Float,
    /** Where in the sound it first gets loud, 0..1. */
    val attack: Float,
    val family: Family,
) {
    /** How big the creature is, 0.62 (a tick of 0.1 s) .. 1 (ten seconds and more). */
    val size: Float get() = 0.62f + 0.38f * (log10(seconds.coerceAtLeast(0.1f) / 0.1f) / 2f).coerceIn(0f, 1f)

    /** The shape as another device needs it to draw the same creature: the skin and the family, [PACKED] bytes. */
    fun pack(): ByteArray = ByteArray(PACKED).also { b ->
        for (i in 0 until BINS) b[i] = Math.round(skin[i].coerceIn(0f, 1f) * 255).toByte()
        b[BINS] = Math.round(bright * 255).toByte(); b[BINS + 1] = Math.round(tonal * 255).toByte(); b[BINS + 2] = Math.round(body.coerceIn(0f, 1f) * 255).toByte(); b[BINS + 3] = family.ordinal.toByte()
    }

    /** [skin] at [t] 0..1 through the sound. */
    fun skinAt(t: Float): Float {
        val p = t.coerceIn(0f, 1f) * (BINS - 1)
        val i = p.toInt().coerceAtMost(BINS - 2)
        val f = p - i
        return skin[i] * (1 - f) + skin[i + 1] * f
    }

    companion object {
        const val BINS = 128
        /** The ends of [bright]: a sound as thin as a tone of [LOW_HZ] is 0, of [HIGH_HZ] 1. */
        private const val LOW_HZ = 120f
        private const val HIGH_HZ = 6000f

        /** [pack]'s length. */
        const val PACKED = BINS + 4

        /** What [pack] made, with the sound's length. */
        fun unpack(b: ByteArray, seconds: Float): SoundShape {
            val skin = FloatArray(BINS) { (b[it].toInt() and 0xFF) / 255f }
            // (the outline itself is not sent: the skin stands in for it, which is what is drawn)
            return SoundShape(seconds, 1f, skin.copyOf(), skin, (b[BINS].toInt() and 0xFF) / 255f, (b[BINS + 1].toInt() and 0xFF) / 255f,
                (b[BINS + 2].toInt() and 0xFF) / 255f, 0f, Family.values().getOrElse(b[BINS + 3].toInt()) { Family.VOICE })
        }

        /** Nothing: an empty pad's shape, a plain ring. */
        val EMPTY = SoundShape(0f, 0f, FloatArray(BINS), FloatArray(BINS), 0.5f, 1f, 0f, 0f, Family.VOICE)

        fun of(pcm: ShortArray, rate: Int, from: Int = 0, to: Int = pcm.size): SoundShape =
            of(rate, to - from) { pcm[from + it] / 32768f }

        fun of(pcm: FloatArray, rate: Int, from: Int = 0, to: Int = pcm.size): SoundShape =
            of(rate, to - from) { pcm[from + it] }

        private inline fun of(rate: Int, n: Int, at: (Int) -> Float): SoundShape {
            if (n <= 0 || rate <= 0) return EMPTY
            var peak = 0f
            for (i in 0 until n) { val v = abs(at(i)); if (v > peak) peak = v }
            if (peak < 1e-5f) return SoundShape(n / rate.toFloat(), 0f, FloatArray(BINS), FloatArray(BINS), 0.5f, 1f, 0f, 0f, Family.VOICE)
            val env = FloatArray(BINS)
            for (b in 0 until BINS) {
                val a = (b.toLong() * n / BINS).toInt()
                val e = maxOf(a + 1, ((b + 1).toLong() * n / BINS).toInt()).coerceAtMost(n)
                var m = 0f
                for (i in a.coerceAtMost(n - 1) until e) { val v = abs(at(i)); if (v > m) m = v }
                env[b] = m / peak
            }
            // How thin it sounds: the size of the steps from one sample to the next against the size of the samples
            // is, for a plain tone, a matter of its pitch alone; for anything else it is the pitch a tone of the same
            // edge would have, which rises with every hiss and click in it. (Counting swings would hear only the
            // loudest part: a snare's drum and not its wires.)
            var e = 0.0; var de = 0.0; var before = at(0)
            for (i in 1 until n) { val v = at(i); e += v.toDouble() * v; de += (v - before).toDouble() * (v - before); before = v }
            val hz = if (e <= 0.0) 0f else (rate / PI * asin(minOf(1.0, sqrt(de / e) / 2))).toFloat()
            val bright = ((ln(hz.coerceAtLeast(1f)) - ln(LOW_HZ)) / (ln(HIGH_HZ) - ln(LOW_HZ))).coerceIn(0f, 1f)
            // How even its swings are (those wide enough to be heard): a tone's are all as long as each other.
            val h = 0.05f * peak
            var up = false; var last = -1
            var sum = 0.0; var sum2 = 0.0; var periods = 0
            for (i in 0 until n) {
                val v = at(i)
                if (!up && v > h) {
                    up = true
                    if (last >= 0) { val d = (i - last).toDouble(); sum += d; sum2 += d * d; periods++ }
                    last = i
                } else if (up && v < -h) up = false
            }
            val tonal = if (periods < 4) 0.5f else {
                val mean = sum / periods
                val cv = sqrt((sum2 / periods - mean * mean).coerceAtLeast(0.0)) / mean
                (1.0 - cv / 0.7).coerceIn(0.0, 1.0).toFloat()
            }
            val body = env.average().toFloat()
            val attack = env.indexOfFirst { it >= 0.9f }.coerceAtLeast(0) / BINS.toFloat()
            // The skin: the outline, averaged over a few pieces (more for a tone), then lifted so quiet tails still show.
            val reach = 1 + Math.round(5 * tonal)
            val skin = FloatArray(BINS) { b ->
                var s = 0f; var w = 0f
                for (k in -reach..reach) { val j = b + k; if (j in 0 until BINS) { val g = (reach + 1 - abs(k)).toFloat(); s += env[j] * g; w += g } }
                (s / w).pow(0.7f)
            }
            // Struck: loud at once and quiet for most of its time. Then by how thin it sounds.
            val struck = body < 0.30f && attack < 0.25f
            val family = when {
                struck && bright < 0.34f -> Family.BOOM
                struck && bright < 0.74f -> Family.SNAP
                struck -> Family.TICK
                bright < 0.20f -> Family.HUM
                bright < 0.70f -> Family.VOICE
                else -> Family.SHINE
            }
            return SoundShape(n / rate.toFloat(), peak, env, skin, bright, tonal, body, attack, family)
        }
    }
}

/** How a creature holds itself right now. Whoever draws it eases these from frame to frame. */
class CreaturePose {
    /** 0 asleep .. 1 awake. */
    var awake = 0f
    /** How loud it sounds right now, 0..1. */
    var level = 0f
    /** Where the sound is, 0..1 through it; negative = it is not sounding. */
    var playhead = -1f
    /** Seconds, for the breath of one asleep. */
    var time = 0f
    /** 1 the moment it is struck, falling to 0 in a fifth of a second. */
    var pulse = 0f
    /** How much of its ring is there, 0..1: under 1 while it is being recorded. */
    var grown = 1f
    /** 0 eyes open .. 1 shut (a blink). */
    var blink = 0f
}

/** Where a creature's lines go. Coordinates and widths in the caller's pixels, colours 0xRRGGBB. */
interface CreatureInk {
    fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int)
    /** A filled disc. */
    fun dot(cx: Float, cy: Float, radius: Float, colour: Int)
}

object Creature {
    /** Points of each half of the ring. */
    const val POINTS = 97
    private const val CORE = 0.46f       // the ring with no sound on it, of the cell's radius
    private const val REACH = 0.36f      // how far the loudest moment stands out
    const val WHITE = 0xFFFFFF

    /** The ring's radius (of the cell's) at [t] 0..1 through the sound. */
    fun radius(shape: SoundShape, pose: CreaturePose, t: Float): Float {
        val breath = 1f + 0.025f * sin(2 * PI.toFloat() * pose.time / 3.2f) * (1f - pose.awake)
        var r = CORE * breath + REACH * (0.82f + 0.18f * pose.awake) * (1f + 0.3f * pose.level) * shape.skinAt(t)
        // where the sound is right now, the body swells
        if (pose.playhead >= 0f) { val d = (t - pose.playhead) / 0.05f; r += 0.05f * exp(-d * d) }
        return r * shape.size
    }

    /**
     * Draws the creature in the cell centred on ([cx], [cy]) with radius [cell]; lines are [stroke] wide (the design
     * system's stroke at the picture's scale: never under 3 px of a 720p wall). [colour] is its family's unless the
     * caller has a reason (a pad's own colour).
     */
    fun draw(shape: SoundShape, pose: CreaturePose, cx: Float, cy: Float, cell: Float, stroke: Float, ink: CreatureInk, colour: Int = shape.family.colour) {
        // struck: wider and shorter for a moment
        val sx = cell * (1f + 0.10f * pose.pulse)
        val sy = cell * (1f - 0.06f * pose.pulse)
        val last = ((POINTS - 1) * pose.grown.coerceIn(0f, 1f)).toInt()
        var px = 0f; var py = 0f
        for (i in 0..last) {
            val t = i / (POINTS - 1f)
            val a = PI.toFloat() * t
            val r = radius(shape, pose, t)
            val x = sin(a) * r * sx; val y = -cos(a) * r * sy
            if (i > 0) {
                // just behind the playhead the line is white: the sound runs down both cheeks
                val sung = pose.playhead >= 0f && t <= pose.playhead + 0.01f && t > pose.playhead - 0.12f
                val c = if (sung) WHITE else colour
                val w = if (sung) stroke * 1.35f else stroke
                ink.line(cx + px, cy + py, cx + x, cy + y, w, c)
                ink.line(cx - px, cy + py, cx - x, cy + y, w, c)
            }
            px = x; py = y
        }
        if (pose.grown < 1f) {                      // being born: the two ends of the line are lit
            ink.dot(cx + px, cy + py, stroke * 1.1f, WHITE); ink.dot(cx - px, cy + py, stroke * 1.1f, WHITE)
        }
        face(shape, pose, cx, cy, cell, stroke, ink)
    }

    private fun face(shape: SoundShape, pose: CreaturePose, cx: Float, cy: Float, cell: Float, stroke: Float, ink: CreatureInk) {
        val u = cell * shape.size
        val low = 1f - shape.bright
        val er = maxOf(u * (0.060f + 0.040f * low), stroke * 1.1f)
        // (on a small creature the eyes keep their distance: two shut eyes that touch read as a moustache)
        val ex = maxOf(u * (0.13f + 0.06f * low), er * 1.7f)
        val ey = cy - u * 0.07f
        val open = (pose.awake * (1f - pose.blink)).coerceIn(0f, 1f)
        val thin = maxOf(stroke * 0.75f, 2.2f)
        for (side in intArrayOf(-1, 1)) {
            val x = cx + side * ex
            if (open < 0.35f) {
                // asleep: a shut eye, the lower half of its ring
                arc(x, ey - er * 0.35f, er, er, 0.12f, 0.88f, thin, WHITE, ink)
            } else if (er < thin * 2.2f) {
                ink.dot(x, ey, er * 0.8f, WHITE)    // too small for a ring: a dot
            } else {
                arc(x, ey, er, er * (0.45f + 0.55f * open), 0f, 2f, thin, WHITE, ink)
                // the eyes follow the sound down the body
                val look = if (pose.playhead >= 0f) (pose.playhead * 2f - 1f) * er * 0.38f else 0f
                ink.dot(x, ey + look, maxOf(er * 0.36f, thin * 0.6f), WHITE)
            }
        }
        if (pose.awake > 0.35f) {
            val my = cy + u * 0.19f
            val wide = u * (0.065f + 0.035f * pose.level)
            if (pose.level > 0.04f) arc(cx, my, wide, u * (0.015f + 0.11f * pose.level), 0f, 2f, thin, WHITE, ink)   // singing
            else arc(cx, my - u * 0.03f, wide * 1.2f, u * 0.045f, 0.15f, 0.85f, thin, WHITE, ink)                     // a small smile
        }
    }

    /** An ellipse's arc from [from] to [to], in half turns clockwise from the right (0..1 is the lower half). */
    private fun arc(cx: Float, cy: Float, rx: Float, ry: Float, from: Float, to: Float, width: Float, colour: Int, ink: CreatureInk) {
        val n = maxOf(6, (14 * (to - from)).toInt())
        var px = 0f; var py = 0f
        for (i in 0..n) {
            val a = PI.toFloat() * (from + (to - from) * i / n)
            val x = cx + cos(a) * rx; val y = cy + sin(a) * ry
            if (i > 0) ink.line(px, py, x, y, width, colour)
            px = x; py = y
        }
    }
}
