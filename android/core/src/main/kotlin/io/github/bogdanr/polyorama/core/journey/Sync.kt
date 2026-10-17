package io.github.bogdanr.polyorama.core.journey

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What the hero unit tells the other walls about a running "Constelația" (life journey plan v4,
 * S4/2.1), about once a second and on every change: where the song is (show time of song
 * position 0), whether it is paused, its length, and the live timeline (the [LiveJourney]'s slots,
 * cues included). A wall that hears nothing runs the fixed plan from the story alone.
 *
 * [problem] stops the story before it starts half-working (2.3): the walls show what to do.
 */
data class JourneySync(
    /** The scene run (its `t0`): a message for an older run is ignored. */
    val runT0: Long,
    val story: String,
    /** Song length (0 = not known yet). */
    val songMs: Long = 0,
    /** Show time (ms) at song position 0; null until the song plays. */
    val songT0: Long? = null,
    val paused: Boolean = false,
    /** Song position while [paused]. */
    val pausedAtMs: Long = 0,
    val ended: Boolean = false,
    val problem: String? = null,
    /** The live timeline; null = the base plan. */
    val slots: List<Slot>? = null,
    val title: String? = null,
) {
    /** Song position (ms) at show time [showMs]; null before the song starts. */
    fun songPos(showMs: Long): Long? = when {
        paused -> pausedAtMs
        songT0 == null -> null
        else -> showMs - songT0
    }

    fun encode(): String {
        val f = linkedMapOf("run" to runT0.toString(), "story" to story)
        if (songMs > 0) f["len"] = songMs.toString()
        songT0?.let { f["t0"] = it.toString() }
        if (paused) { f["paused"] = "1"; f["at"] = pausedAtMs.toString() }
        if (ended) f["ended"] = "1"
        problem?.let { f["problem"] = it }
        title?.let { f["title"] = it.take(StoryBook.TITLE_MAX) }
        slots?.let { l -> f["slots"] = l.joinToString(",") { "${it.moment}.${it.kind.ordinal}.${it.flightMs}.${it.openMs}.${it.holdMs}" } }
        return f.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
    }

    companion object {
        /** A wall keeps the last message this long, then falls back to its own clock guess. */
        const val STALE_MS = 15_000L
        /** Problems the walls can explain (2.3). */
        const val NO_LISTENER = "listener"
        const val NO_APP = "app"
        const val NO_IMMICH = "immich"
        const val NO_PHOTOS = "photos"
        const val NO_STORY = "story"
        const val NO_SONG = "song"

        fun decode(text: String?): JourneySync? {
            if (text.isNullOrBlank() || text.length > 64_000) return null
            return try {
                val f = text.trim().split('&').filter { it.isNotEmpty() }.associate {
                    dec(it.substringBefore('=')) to dec(it.substringAfter('=', ""))
                }
                val kinds = Kind.values()
                JourneySync(
                    runT0 = f["run"]?.toLongOrNull() ?: return null,
                    story = f["story"] ?: return null,
                    songMs = f["len"]?.toLongOrNull() ?: 0,
                    songT0 = f["t0"]?.toLongOrNull(),
                    paused = f["paused"] == "1",
                    pausedAtMs = f["at"]?.toLongOrNull() ?: 0,
                    ended = f["ended"] == "1",
                    problem = f["problem"]?.ifEmpty { null },
                    title = f["title"]?.ifEmpty { null },
                    slots = f["slots"]?.let { s ->
                        if (s.isEmpty()) emptyList() else s.split(',').map { e ->
                            val p = e.split('.')
                            if (p.size != 5) return null
                            Slot(p[0].toInt(), kinds.getOrNull(p[1].toInt()) ?: return null, p[2].toLong(), p[3].toLong(), p[4].toLong())
                        }
                    },
                )
            } catch (e: RuntimeException) {
                null
            }
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
    }
}

/**
 * The camera's flight through the stars (S3/S7), the same on every wall: a pure function of the
 * timeline and the song position. Each flight covers a distance proportional to its length with a
 * smooth start and stop (no sudden speed changes); during holds the camera nearly stops (a slow
 * drift), and after the last photo it pulls back very slowly (S6).
 */
object FlightPath {
    /**
     * A flight of T seconds covers [ACCEL]·T² (one star-field depth is [DEPTH]): the same gentle
     * acceleration for every flight, so the 0.6 s hops of a burst barely move and the years-long
     * gaps sweep through the stars, never a jerk.
     */
    const val ACCEL = 0.08
    const val DEPTH = 6.0
    /** The slow drift under everything (holds nearly stop), units per second. */
    const val DRIFT = 0.04

    /** Camera distance at song position [ms] for [slots] (time-ordered); 0 before the song. */
    fun z(slots: List<Slot>, ms: Long): Double {
        if (ms <= 0) return 0.0
        var z = DRIFT * ms / 1000.0
        for (s in slots) {
            val fStart = s.openMs - s.flightMs
            if (ms <= fStart) break
            val d = distance(s)
            if (ms < s.openMs) return z + d * ease((ms - fStart).toDouble() / s.flightMs.coerceAtLeast(1))
            z += d
        }
        return z
    }

    /** How far a flight goes: long gaps in time are long flights. */
    fun distance(s: Slot): Double { val t = s.flightMs / 1000.0; return ACCEL * t * t }

    /** Smooth start and stop (velocity 0 at both ends). */
    fun ease(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * t * (t * (t * 6 - 15) + 10) }

    /** Camera distance where slot [i] opens (its star sits a little further on). */
    fun zAtOpen(slots: List<Slot>, i: Int): Double = z(slots, slots[i].openMs)
}
