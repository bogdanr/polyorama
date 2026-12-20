package io.github.bogdanr.polyorama.core.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Films and every other app through the room's speakers (room sound v2, RS5).
 *
 * A projector that drives the speakers through a USB card mixes all its apps into the card's channels, in
 * Android's order: front left, front right, centre, LFE, surround left and right (and 7.1's two more). An
 * effect inside Android's mixer (`synth/src/main/cpp/roomfx`, loaded by the audio service on a rooted wall)
 * does there what [RoomMix] does to our own sounds: the right outputs, missing speakers folded into their
 * neighbours, the crossover to the subwoofer, its cuts, levels, distances, a limiter. It adds no buffer.
 *
 * The effect designs nothing: this works every number out from the [SoundSetup] and hands them over as
 * bytes ([of]). [RoomMix] stays the reference for how the room sounds.
 */
object ReceiverPlan {
    /** `ROOMFX_VERSION` of the library these bytes are for. */
    const val LIB_VERSION = 4
    const val MAGIC = 0x31585250
    const val PARAM_VERSION = 1
    const val PARAM_STATS = 2
    const val PARAM_PLAN = 16
    const val PARAM_BYPASS = 17
    const val STATS_SIZE = 128
    const val TYPE_UUID = "b49e9161-3f27-48f4-acc5-542a2a97eaba"
    const val IMPL_UUID = "652d4d2f-c23c-43de-a584-dc79db9d2e7b"
    /** The effect's name in `audio_effects.xml` and its library file. */
    const val NAME = "polyroomfx"
    const val LIB_FILE = "libpolyroomfx.so"

    /** Channels of a session as Android mixes them into a card with eight outputs. */
    const val INPUTS = 8
    /** 7.1's side pair shares the rear speakers with the back pair. */
    private const val SHARE = 0.7071
    private const val HEAD = 480
    private const val MAX_DELAY = 3800

    /** [setup] with only the speakers [unit] drives through its USB card; null when it drives none that plays a voice. */
    fun local(setup: SoundSetup, unit: String): SoundSetup? {
        val mine = setup.speakers.map { s -> if (s.on && s.feed?.unit == unit && s.feed.out == Out.USB) s else s.copy(on = false) }
        if (mine.none { it.on && !it.ch.isLfe }) return null
        return setup.copy(speakers = mine)
    }

    /** Outputs of the card the plan needs (the highest one it writes, plus one). */
    fun channels(setup: SoundSetup, unit: String): Int = local(setup, unit)?.speakers?.filter { it.on }?.maxOf { it.feed!!.index + 1 } ?: 0

    /** The plan for the effect on [unit], or null when its apps' sound is not the room's business. */
    fun of(setup: SoundSetup, unit: String, rate: Int = 48_000): ByteArray? {
        val s = local(setup, unit) ?: return null
        val n = Ch.entries.size
        fun on(c: Ch) = s.on(c)
        val fl = Ch.FL.ordinal; val fr = Ch.FR.ordinal; val c = Ch.C.ordinal; val lfe = Ch.LFE.ordinal
        val rl = Ch.RL.ordinal; val rr = Ch.RR.ordinal

        // A session's channels onto the bus.
        val m = Array(n) { DoubleArray(INPUTS) }
        m[fl][0] = 1.0; m[fr][1] = 1.0; m[c][2] = 1.0; m[lfe][3] = 1.0
        m[rl][4] = 1.0; m[rr][5] = 1.0; m[rl][6] = SHARE; m[rr][7] = SHARE

        // Stereo spread over the room as [SoundSetup.music] says (RoomMix.addStereo), only onto speakers that
        // exist: a share for a missing rear would fold into the front, late (a comb).
        val now = Array(n) { DoubleArray(2) }
        val late = Array(n) { DoubleArray(2) }
        val rg = RoomMix.REAR_GAIN.toDouble()
        when (s.music) {
            MusicMode.STEREO -> {}
            MusicMode.WIDE -> {
                if (on(Ch.RL)) late[rl][0] = rg
                if (on(Ch.RR)) late[rr][1] = rg
            }
            MusicMode.MATRIX -> {
                if (on(Ch.C)) {
                    for (k in 0..1) { now[fl][k] = -0.15; now[fr][k] = -0.15; now[c][k] = 0.7071 / 2 }
                }
                if (on(Ch.RL)) { late[rl][0] = rg / 2; late[rl][1] = -rg / 2 }
                if (on(Ch.RR)) { late[rr][0] = -rg / 2; late[rr][1] = rg / 2 }
            }
        }

        // Missing speakers into their neighbours (RoomMix.finish).
        val f = Array(n) { r -> DoubleArray(n) { if (it == r && on(Ch.entries[r])) 1.0 else 0.0 } }
        fun fold(from: Ch, vararg to: Ch) {
            if (on(from)) return
            val targets = to.filter { on(it) }
            val g = if (targets.size == 1) 1.0 else 0.7071
            for (t in targets) f[t.ordinal][from.ordinal] = g
        }
        fold(Ch.C, Ch.FL, Ch.FR)
        fold(Ch.RL, Ch.FL)
        fold(Ch.RR, Ch.FR)
        if (!on(Ch.LFE)) { if (on(Ch.FL)) f[fl][lfe] = 0.7071; if (on(Ch.FR)) f[fr][lfe] = 0.7071 }
        fun times(x: Array<DoubleArray>): Array<DoubleArray> =
            Array(n) { r -> DoubleArray(x[0].size) { k -> (0 until n).sumOf { f[r][it] * x[it][k] } } }
        val a = times(m); val un = times(now); val ul = times(late)

        val sub = on(Ch.LFE)
        val spread = (un + ul).any { row -> row.any { it != 0.0 } }
        val eq = if (!sub) emptyList() else s.subCuts.map { Biquad.peaking(it.hz, rate, it.db, it.q) } +
            if (s.subLowHz > 0) List(2) { Biquad.highpass(s.subLowHz, rate) } else emptyList()
        val gains = s.gains()
        val delays = s.delaysMs()

        val b = ByteBuffer.allocate(HEAD + 40 * eq.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(MAGIC).putInt(b.capacity()).putInt(rate)
        b.putInt((if (sub) 1 else 0) or (if (spread) 2 else 0))
        b.putInt(Ch.MAINS.filter { on(it) }.fold(0) { acc, ch -> acc or (1 shl ch.ordinal) })
        b.putInt(eq.size)
        b.putInt(RoomMix.REAR_DELAY_MS * rate / 1000)
        for (ch in Ch.entries) b.putInt(s.speaker(ch).takeIf { it.on }?.feed?.index ?: -1)
        for (ch in Ch.entries) b.putInt((delays[ch.ordinal] * rate / 1000).roundToInt().coerceIn(0, MAX_DELAY))
        for (ch in Ch.entries) b.putFloat(gains[ch.ordinal].toFloat())
        b.putFloat(RoomMix.CEILING.toFloat())
        b.putFloat((1 - exp(-1.0 / (0.2 * rate))).toFloat())
        for (row in a) for (v in row) b.putFloat(v.toFloat())
        for (row in un) for (v in row) b.putFloat(v.toFloat())
        for (row in ul) for (v in row) b.putFloat(v.toFloat())
        b.putInt(0)
        for (v in Biquad.highpass(s.crossoverHz, rate).coef()) b.putDouble(v)
        for (v in Biquad.lowpass(s.crossoverHz, rate).coef()) b.putDouble(v)
        for (e in eq) for (v in e.coef()) b.putDouble(v)
        check(b.position() == b.capacity())
        return b.array()
    }

    /** What the effect says about itself (`PARAM_STATS`): what came in, what went out, what it cost. */
    class Stats(bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = b.getInt(0)
        /** 0: the effect holds no plan (sound passes untouched). */
        val plan = b.getInt(4)
        /** Sessions that have the effect now. */
        val sessions = b.getInt(8)
        /** Mixer cycles handled since the library was loaded: with the plan, and passed untouched. */
        val blocks = b.getInt(12).toLong() and 0xffffffffL
        val passed = b.getInt(16).toLong() and 0xffffffffL
        /** The slowest cycle of the last two seconds (microseconds). */
        val maxUs = b.getInt(20)
        /** The last whole second: mixer cycles handled, and the time they took (microseconds). Zero in silence. */
        val cycles = b.getInt(28)
        val busyUs = b.getInt(24).toLong() and 0xffffffffL
        val meanUs = if (cycles > 0) busyUs.toDouble() / cycles else 0.0
        val channels = b.getInt(32)
        val rate = b.getInt(36)
        val device = b.getInt(40)
        /** The last session had sound past its first two channels: surround, played as it is. */
        val surround = b.getInt(44) and 1 != 0
        val frames = b.getInt(120)
        /** Times Android named the output device to a session's effect. */
        val deviceCmds = b.getInt(124)
        /** Deepest limiting of the last two seconds (dB, 0 = none). */
        val limiterDb = b.getFloat(52).toDouble().let { if (it in 1e-6..1.0) 20 * log10(it) else 0.0 }
        /** Peaks of the last two seconds: per channel of the sessions, and per output of the card. */
        val inPeak = DoubleArray(INPUTS) { b.getFloat(56 + 4 * it).toDouble() }
        val outPeak = DoubleArray(INPUTS) { b.getFloat(88 + 4 * it).toDouble() }
        /** What the effect's arithmetic took in the last whole second, in percent of one core. */
        val cpuPct = busyUs / 1e4
    }

    // ---- The projector's own audio_effects.xml, with the effect in it -----------------------------------

    private const val MARK = "polyroomfx"

    /** [xml] without what [patch] added. */
    fun strip(xml: String): String = xml.split('\n').filter { MARK !in it }.joinToString("\n")

    /** True when [xml] is exactly what [patch] makes of its own original. */
    fun patched(xml: String): Boolean = patch(strip(xml)) == xml

    /**
     * The vendor's effects list with our library, our effect, and the effect on every music session
     * (`<postprocess>`); null when the file is not one this can be added to (no lists, or post-processing of
     * its own). Each line added holds [MARK], so [strip] gives the original back.
     */
    fun patch(orig: String): String? {
        if (MARK in orig) return null
        val body = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(orig, "")
        if ("<postprocess" in body || "</libraries>" !in body || "</effects>" !in body || "</audio_effects_conf>" !in body) return null
        val out = ArrayList<String>()
        var comment = false
        var libs = false; var fx = false; var post = false
        for (line in orig.split('\n')) {
            // Only tags outside comments count (the vendor's file explains itself with examples).
            var live = line
            if (comment) { val e = live.indexOf("-->"); if (e < 0) { out += line; continue }; live = live.substring(e + 3); comment = false }
            live = Regex("<!--.*?-->").replace(live, "")
            val open = live.indexOf("<!--")
            if (open >= 0) { live = live.substring(0, open); comment = true }
            val pad = line.takeWhile { it == ' ' || it == '\t' }
            if (!libs && "</libraries>" in live) { out += "$pad    <library name=\"$NAME\" path=\"$LIB_FILE\"/>"; libs = true }
            if (!fx && "</effects>" in live) { out += "$pad    <effect name=\"$NAME\" library=\"$NAME\" uuid=\"$IMPL_UUID\"/>"; fx = true }
            if (!post && "</audio_effects_conf>" in live) {
                out += "$pad    <postprocess><stream type=\"music\"><apply effect=\"$NAME\"/></stream></postprocess>"; post = true
            }
            out += line
        }
        return if (libs && fx && post) out.joinToString("\n") else null
    }
}
