package io.github.bogdanr.polyorama.core.audio

import io.github.bogdanr.polyorama.core.mood.MiniJson
import kotlin.math.log10
import kotlin.math.pow

/**
 * The room's speakers (room sound plan, phase 1): a 5.1 system (Logitech Z506-class, six analog
 * inputs) fed by the projectors, either all six channels from one USB card or pairs from the
 * units' jacks. Kept in the cluster document as `sound.<room>` (JSON, last writer wins), so every
 * unit that feeds a speaker renders the same mix and plays only its own channels.
 *
 * Angles are seen from the listening spot: 0° = the front wall's centre, positive = to the right,
 * ±180° = behind. Distances in metres, from the listening spot.
 */

/** The six channels of the room bus, in the 5.1 order of WAVE, Android and USB cards. */
enum class Ch(val defaultAz: Double, val defaultFeed: Int) {
    FL(-30.0, 0), FR(30.0, 1), C(0.0, 2), LFE(0.0, 3), RL(-110.0, 4), RR(110.0, 5);

    val isLfe get() = this == LFE
    val id get() = name

    companion object {
        fun of(s: String?): Ch? = entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
        /** The five full-range channels, front to back. */
        val MAINS = listOf(FL, FR, C, RL, RR)
    }
}

/** A unit output that feeds the amplifier: a USB sound card or the unit's own jack (stereo). */
enum class Out(val maxChannels: Int) {
    USB(8), JACK(2);

    val id get() = name.lowercase()

    companion object {
        fun of(s: String?): Out? = entries.firstOrNull { it.id == s?.lowercase() }
    }
}

/** Which channel [index] of which [out] of which [unit] drives a speaker. */
data class Feed(val unit: String, val out: Out, val index: Int)

data class Speaker(
    val ch: Ch,
    /** False: there is no such speaker (or it is unplugged); its share folds into its neighbours. */
    val on: Boolean = true,
    val az: Double = ch.defaultAz,
    val distM: Double = 2.5,
    val trimDb: Double = 0.0,
    val invert: Boolean = false,
    val feed: Feed? = null,
)

/** A note the sub plays softer: [db] (negative) at [hz], [q] = hz / width. */
data class Cut(val hz: Double, val db: Double = -6.0, val q: Double = 5.0)

/** How stereo music spreads over the room. */
enum class MusicMode {
    /** Front pair only (plus the sub). */
    STEREO,
    /** Front and rear both play left/right; the rears a little later and softer, so the image stays in front. */
    WIDE,
    /** Passive matrix: centre from L+R, the rears from L−R (ambience). */
    MATRIX;

    val id get() = name.lowercase()

    companion object {
        fun of(s: String?): MusicMode? = entries.firstOrNull { it.id == s?.lowercase() }
    }
}

data class SoundSetup(
    val speakers: List<Speaker> = Ch.entries.map { Speaker(it) },
    /** Below this every channel's sound goes to the subwoofer (bass management). */
    val crossoverHz: Double = 120.0,
    val lfeDb: Double = 0.0,
    val masterDb: Double = -6.0,
    val music: MusicMode = MusicMode.WIDE,
    /** Notes that boom in the room or rattle the cabinet (found by ear with a sweep). */
    val subCuts: List<Cut> = emptyList(),
    /** The sub's lowest note: nothing is sent to it below (0 = no limit). */
    val subLowHz: Double = 0.0,
    val by: String = "",
    val ms: Long = 0,
) {
    fun speaker(ch: Ch): Speaker = speakers.firstOrNull { it.ch == ch } ?: Speaker(ch, on = false)
    fun on(ch: Ch): Boolean = speaker(ch).on

    /** The speakers [unit] drives, with where. */
    fun feedsOf(unit: String): List<Pair<Ch, Feed>> =
        speakers.mapNotNull { s -> s.feed?.takeIf { s.on && it.unit == unit }?.let { s.ch to it } }

    /** Units that drive at least one speaker. */
    fun units(): Set<String> = speakers.mapNotNull { s -> s.feed?.takeIf { s.on }?.unit }.toSet()

    /** Delay per channel (ms) so that every speaker's sound reaches the listening spot together. */
    fun delaysMs(): DoubleArray {
        val far = speakers.filter { it.on }.maxOfOrNull { it.distM } ?: 0.0
        return DoubleArray(Ch.entries.size) { i -> speaker(Ch.entries[i]).let { if (it.on) (far - it.distM) / SPEED_M_S * 1000 else 0.0 } }
    }

    /** Linear gain per channel: trims, the nearer speakers softer (1/r), polarity, master. */
    fun gains(): DoubleArray {
        val far = speakers.filter { it.on && !it.ch.isLfe }.maxOfOrNull { it.distM } ?: 1.0
        return DoubleArray(Ch.entries.size) { i ->
            val s = speaker(Ch.entries[i])
            if (!s.on) 0.0 else {
                val dist = if (s.ch.isLfe) 0.0 else 20 * log10(s.distM / far)
                val db = masterDb + s.trimDb + dist + if (s.ch.isLfe) lfeDb else 0.0
                10.0.pow(db / 20) * if (s.invert) -1 else 1
            }
        }
    }

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "format" to FORMAT,
        "speakers" to speakers.map { s ->
            linkedMapOf<String, Any?>("ch" to s.ch.id, "on" to s.on, "az" to s.az, "dist" to s.distM, "trim" to s.trimDb,
                "invert" to s.invert,
                "feed" to s.feed?.let { linkedMapOf("unit" to it.unit, "out" to it.out.id, "index" to it.index) })
        },
        "crossover" to crossoverHz, "lfe" to lfeDb, "master" to masterDb, "music" to music.id,
        "sub_cuts" to subCuts.map { linkedMapOf<String, Any?>("hz" to it.hz, "db" to it.db, "q" to it.q) }, "sub_low" to subLowHz,
        "by" to by, "ms" to ms,
    )

    fun encode(): String = MiniJson.write(toJson())

    companion object {
        const val FORMAT = "polyorama.sound"
        const val SPEED_M_S = 343.0
        const val MAX_DELAY_MS = 50.0
        const val MAX_CUTS = 8
        private val UNIT = Regex("^[A-Za-z0-9_-]{1,64}$")

        /** The setup stored in the cluster document; absent or unreadable = none. */
        fun decode(v: String?): SoundSetup? = v?.let { runCatching { parse(it) }.getOrNull() }

        /**
         * A setup from its JSON (an API call or the stored value). Throws [IllegalArgumentException]
         * (or [MiniJson.Error]) with a message for people: what is wrong and what is allowed.
         */
        fun parse(text: String): SoundSetup {
            val o = MiniJson.obj(text)
            val raw = (o["speakers"] as? List<*>) ?: throw IllegalArgumentException("speakers: a list")
            val seen = HashSet<Ch>()
            val list = raw.map { x ->
                val s = x as? Map<*, *> ?: throw IllegalArgumentException("speakers: objects")
                val ch = Ch.of(s["ch"] as? String) ?: throw IllegalArgumentException("speaker ch: one of ${Ch.entries.joinToString()}")
                require(seen.add(ch)) { "speaker ${ch.id} is listed twice" }
                val feed = (s["feed"] as? Map<*, *>)?.let { f ->
                    val unit = (f["unit"] as? String)?.takeIf { UNIT.matches(it) } ?: throw IllegalArgumentException("${ch.id} feed: unit id")
                    val out = Out.of(f["out"] as? String) ?: throw IllegalArgumentException("${ch.id} feed out: usb or jack")
                    val idx = num(f["index"], -1.0).toInt()
                    require(idx in 0 until out.maxChannels) { "${ch.id} feed index: 0..${out.maxChannels - 1} for ${out.id}" }
                    Feed(unit, out, idx)
                }
                Speaker(ch, s["on"] != false,
                    range(s["az"], ch.defaultAz, -180.0, 180.0, "${ch.id} az"),
                    range(s["dist"], 2.5, 0.3, 15.0, "${ch.id} dist"),
                    range(s["trim"], 0.0, -20.0, 10.0, "${ch.id} trim"),
                    s["invert"] == true, feed)
            }
            val all = Ch.entries.map { c -> list.firstOrNull { it.ch == c } ?: Speaker(c, on = false) }
            // One wire per input: two speakers on the same output channel would play each other's sound.
            val wires = all.filter { it.on }.mapNotNull { s -> s.feed?.let { Triple(it.unit, it.out, it.index) to s.ch } }
            wires.groupBy { it.first }.values.firstOrNull { it.size > 1 }?.let { dup ->
                throw IllegalArgumentException("${dup.joinToString(" and ") { it.second.id }} use the same output channel")
            }
            // A unit plays through one output at a time.
            all.filter { it.on }.mapNotNull { it.feed }.groupBy { it.unit }.forEach { (u, fs) ->
                require(fs.map { it.out }.toSet().size == 1) { "unit $u: one output (usb or jack) for all its speakers" }
            }
            val music = (o["music"] as? String)?.let { MusicMode.of(it) ?: throw IllegalArgumentException("music: stereo, wide or matrix") } ?: MusicMode.WIDE
            val cuts = (o["sub_cuts"] as? List<*>).orEmpty().map { x ->
                val c = x as? Map<*, *> ?: throw IllegalArgumentException("sub_cuts: objects")
                Cut(range(c["hz"], 0.0, 15.0, 250.0, "sub cut hz"), range(c["db"], -6.0, -24.0, 0.0, "sub cut db"), range(c["q"], 5.0, 1.0, 12.0, "sub cut q"))
            }.sortedBy { it.hz }
            require(cuts.size <= MAX_CUTS) { "sub_cuts: at most $MAX_CUTS" }
            val low = num(o["sub_low"], 0.0)
            require(low == 0.0 || low in 15.0..80.0) { "sub_low: 0 (no limit) or 15..80" }
            return SoundSetup(all,
                range(o["crossover"], 120.0, 40.0, 250.0, "crossover"),
                range(o["lfe"], 0.0, -20.0, 10.0, "lfe"),
                range(o["master"], -6.0, -60.0, 0.0, "master"),
                music, cuts, low, (o["by"] as? String).orEmpty().take(60), num(o["ms"], 0.0).toLong())
        }

        private fun num(v: Any?, d: Double): Double = (v as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: d

        private fun range(v: Any?, d: Double, lo: Double, hi: Double, what: String): Double {
            val x = num(v, d)
            require(x in lo..hi) { "$what: $lo..$hi" }
            return x
        }

        /** Every speaker on one USB card on [unit], channel order FL FR C LFE RL RR (CM6206-style). */
        fun usbOn(unit: String, base: SoundSetup = SoundSetup()): SoundSetup =
            base.copy(speakers = base.speakers.map { it.copy(feed = Feed(unit, Out.USB, it.ch.defaultFeed)) })
    }
}
