package io.github.bogdanr.polyorama.core.entity

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * When a spoken request starts and ends (plan entity-v1, E2), from 16-bit PCM blocks of any size:
 * an adaptive noise floor (slow up, fast down) and a threshold [OVER_DB] above it. Speech starts
 * after [START_MS] of voice within the last [START_WINDOW_MS]; it ends after [END_MS] of quiet, or
 * at [MAX_MS]. Nobody speaks within [noSpeechMs]: [Event.NOTHING]. Pure; the caller keeps the PCM.
 */
class Endpointer(private val rate: Int = 16_000, private val noSpeechMs: Int = 7_000) {
    enum class Event { NONE, STARTED, ENDED, NOTHING }

    /** 0..1 loudness of the last block, for the avatar. */
    var level = 0.0; private set
    var started = false; private set
    private var floorDb = -60.0
    private var seededFloor = false
    private var elapsedMs = 0.0
    private var voicedRecentMs = 0.0
    private var quietMs = 0.0
    private var speechMs = 0.0
    private var done = false

    /** One block of [n] samples; returns what happened at its end. */
    fun feed(pcm: ShortArray, n: Int): Event {
        if (done || n <= 0) return Event.NONE
        var sum = 0.0
        for (i in 0 until n) { val v = pcm[i] / 32768.0; sum += v * v }
        val db = 20 * log10(max(sqrt(sum / n), 1e-5))
        val ms = n * 1000.0 / rate
        elapsedMs += ms
        if (!seededFloor) { floorDb = db; seededFloor = true }
        val voiced = db > floorDb + OVER_DB && db > MIN_DB
        // the floor follows the room: down at once, up slowly (and not while someone talks)
        floorDb = if (db < floorDb) db else if (!voiced) floorDb + (db - floorDb) * min(1.0, ms / FLOOR_UP_MS) else floorDb
        level = ((db - max(floorDb, MIN_DB)) / 35.0).coerceIn(0.0, 1.0)
        if (!started) {
            voicedRecentMs = if (voiced) voicedRecentMs + ms else max(0.0, voicedRecentMs - ms * START_MS / START_WINDOW_MS)
            if (voicedRecentMs >= START_MS) { started = true; speechMs = voicedRecentMs; quietMs = 0.0; return Event.STARTED }
            if (elapsedMs >= noSpeechMs) { done = true; return Event.NOTHING }
            return Event.NONE
        }
        speechMs += ms
        quietMs = if (voiced) 0.0 else quietMs + ms
        if (quietMs >= END_MS || speechMs >= MAX_MS) { done = true; return Event.ENDED }
        return Event.NONE
    }

    companion object {
        const val OVER_DB = 10.0
        const val MIN_DB = -55.0
        const val FLOOR_UP_MS = 3000.0
        const val START_MS = 220.0
        const val START_WINDOW_MS = 400.0
        const val END_MS = 850.0
        const val MAX_MS = 20_000.0
    }
}

/**
 * Cuts a reply streamed in pieces into sentences to speak one by one (the first one plays while the
 * rest is still coming). A sentence ends at . ! ? … or a line break followed by a space or the end;
 * short fragments (< [MIN_CHARS], e.g. "Dr.") wait for more. The very first piece may also end at a
 * comma, colon or semicolon once it has [FIRST_COMMA_CHARS]: speech synthesis takes time in
 * proportion to the text, so a short first piece is heard sooner (3.2 s for a 6 s sentence, p1).
 */
class SentenceSplit {
    private val buf = StringBuilder()
    private var first = true

    /** Adds [piece]; returns the sentences it completed. */
    fun add(piece: String): List<String> {
        buf.append(piece)
        val out = ArrayList<String>()
        var from = 0
        var i = 0
        while (i < buf.length) {
            val c = buf[i]
            val next = i + 1 < buf.length && buf[i + 1].isWhitespace()
            val end = c == '\n' || ((c == '.' || c == '!' || c == '?' || c == '…') && next)
            val pause = first && (c == ',' || c == ';' || c == ':') && next && i + 1 - from >= FIRST_COMMA_CHARS
            if ((end && i + 1 - from >= MIN_CHARS) || pause) {
                buf.substring(from, i + 1).trim().takeIf { it.isNotEmpty() }?.let { out += it; first = false }
                from = i + 1
            }
            i++
        }
        buf.delete(0, from)
        return out
    }

    /** What is left at the end of the reply. */
    fun flush(): String? = buf.toString().trim().takeIf { it.isNotEmpty() }.also { buf.setLength(0) }

    companion object { const val MIN_CHARS = 12; const val FIRST_COMMA_CHARS = 24 }
}
