package io.github.bogdanr.polyorama.agent.learn

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.audio.FixedVoice
import io.github.bogdanr.polyorama.agent.audio.VoiceFile
import io.github.bogdanr.polyorama.agent.entity.Fono
import io.github.bogdanr.polyorama.core.learn.Speech
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Învățăm's voice (plan learn-v2 LV; v1 §1.1 rule 2: operating it needs no reading). fono reads the wall's
 * Romanian lines, the way the entity and the time machine reach it ([AgentService.entity]: Wyoming with
 * `language: ro`, or fono's HTTP API). Each line is asked for once, kept as a file under
 * `files/learn/voice/` (at most [CAP_BYTES], the least recently used go first) and played from the wall
 * from then on.
 *
 * - [say] starts a line now (whatever was playing or waiting stops); [then] queues one after it.
 * - A line not ready within its wait is skipped, never played late over the next thing.
 * - [busyUntil]: when what is playing (or about to) ends, so a screen can wait for its sentence.
 * - Without fono the wall is simply silent; the text is on the wall anyway.
 * - [cast]: a voice of its own for an activity (owner 2026-12-28: the coach, sport), its lines recorded once for every
 *   home under `speech/<cast>/<language>/` ([FixedVoice]), in the wall's language; fono says only what is not there.
 *   [own] = false: the lessons' recordings, the same voice as fono's here, so a line a wall already keeps stays.
 *
 * What it reads goes through [Speech.ro]. Never a child's name: the voice is a cloud service.
 */
class LearnVoice(private val svc: AgentService, private val cast: String? = null, private val own: Boolean = cast != null, private val lang: () -> String = { "ro" }) {
    private class Clip(val pcm: ShortArray, val rate: Int) {
        val ms: Long get() = pcm.size * 1000L / rate
    }

    /** [keep] = false: a person's own words (Tastez's free writing): played once, never kept on the wall. */
    private class Line(val text: String, val waitMs: Long, val keep: Boolean = true)

    private val dir = File(svc.filesDir, "learn/voice")
    private val fetcher = Executors.newSingleThreadExecutor { r -> Thread(r, "learn-voice").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    /** Lines about to be said: never behind the ones recorded ahead. */
    private val urgent = Executors.newSingleThreadExecutor { r -> Thread(r, "learn-voice-now").apply { isDaemon = true } }
    private val keeper = Executors.newSingleThreadExecutor { r -> Thread(r, "learn-voice-keep").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val running: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val player = Executors.newSingleThreadExecutor { r -> Thread(r, "learn-say").apply { isDaemon = true } }
    /** Recent clips in memory (a problem's text is a few hundred KB): the last [MEM_CLIPS]. */
    private val mem = object : LinkedHashMap<String, Clip>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Clip>) = size > MEM_CLIPS
    }
    private val fetching = ConcurrentHashMap<String, Future<Clip?>>()
    /** When fono last failed a line: asked again after [RETRY_MS]. */
    private val failed = ConcurrentHashMap<String, Long>()
    private val ticket = AtomicLong()
    private val queue = ArrayDeque<Line>()
    @Volatile private var track: AudioTrack? = null
    @Volatile var lastError: String? = null
        private set
    @Volatile var spoken = 0
        private set
    /** The voice's level, 0..1 (Tastez puts it under its notes: [TypingView]); 1 elsewhere. */
    @Volatile var gain = 1f

    /** Elapsed-realtime ms when the line playing (or waited for) ends; 0 = quiet. */
    @Volatile var busyUntil = 0L
        private set

    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /**
     * [shown] read now: what was playing or queued stops. [keep] = false (a person's own words, Tastez's free
     * writing): fono is asked only now, and the recording is played once and never kept, on disk or in memory.
     */
    fun say(shown: String, waitMs: Long = WAIT_MS, keep: Boolean = true) {
        val text = spoken(shown)
        if (text.isEmpty()) return
        val my = ticket.incrementAndGet()
        synchronized(queue) { queue.clear(); queue.addLast(Line(text, waitMs, keep)) }
        stopTrack()
        busyUntil = SystemClock.elapsedRealtime() + Speech.estimateMs(text)
        fetch(text, now = true, keep = keep)
        player.execute { drain(my) }
    }

    /** [shown] read after what is playing or queued (or now, if nothing is). */
    fun then(shown: String, waitMs: Long = WAIT_MS) {
        val text = spoken(shown)
        if (text.isEmpty()) return
        val idle = synchronized(queue) { val was = queue.isEmpty() && track == null; queue.addLast(Line(text, waitMs)); was }
        fetch(text, now = true)
        busyUntil = maxOf(busyUntil, SystemClock.elapsedRealtime()) + Speech.estimateMs(text)
        if (idle) { val my = ticket.incrementAndGet(); player.execute { drain(my) } }
    }

    /** Quiet now: the line playing stops, the queue is dropped. */
    fun stop() {
        ticket.incrementAndGet()
        synchronized(queue) { queue.clear() }
        stopTrack()
        busyUntil = 0
    }

    /** Has these lines recorded ahead (a round's lines while it starts), so they are ready when asked. */
    fun prefetch(lines: Collection<String>) {
        for (l in lines) spoken(l).takeIf { it.isNotEmpty() }?.let(::fetch)
    }

    /** For `GET /api/learn`: what the voice has done and kept. */
    fun status(): Map<String, Any?> {
        val files = VoiceFile.all(dir)
        return linkedMapOf(
            "kept" to files.size, "kept_kb" to files.sumOf { it.length() } / 1024, "spoken" to spoken,
            "fono" to (svc.entity.link()?.where), "last_error" to lastError,
        )
    }

    // ---- playing ----------------------------------------------------------------------------------

    private fun drain(my: Long) {
        while (ticket.get() == my) {
            val line = synchronized(queue) { queue.firstOrNull() } ?: break
            val clip = await(line, my)
            if (ticket.get() != my) return
            if (clip != null) play(clip, my)
            synchronized(queue) { if (queue.firstOrNull() === line) queue.removeFirst() }
        }
        if (ticket.get() == my) busyUntil = 0
    }

    /** The line's clip, waiting for fono at most its wait (and giving up at once if another line took over). */
    private fun await(line: Line, my: Long): Clip? {
        if (line.keep) cached(line.text)?.let { return it }
        val f = fetch(line.text, now = true, keep = line.keep) ?: return null
        val until = SystemClock.elapsedRealtime() + line.waitMs
        while (ticket.get() == my) {
            try {
                return f.get(50, TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                if (SystemClock.elapsedRealtime() > until) {
                    AgentLog.add("learn voice: ${if (line.keep) "\"${line.text.take(28)}…\"" else "free text"} not ready in ${line.waitMs} ms, skipped")
                    return null
                }
            } catch (e: Exception) {
                return null
            }
        }
        return null
    }

    @Volatile private var said: io.github.bogdanr.polyorama.agent.audio.RoomAudio.Said? = null

    private fun play(c: Clip, my: Long) {
        // Through the room's speakers when this projector drives them (room sound v2, RS4): the voice from the centre.
        val room = runCatching { svc.roomAudio.say(c.pcm, c.rate, gain) }.getOrNull()
        if (room != null) {
            said = room
            busyUntil = SystemClock.elapsedRealtime() + (room.atMs - svc.showMs()).coerceAtLeast(0) + c.ms + TAIL_MS
            spoken++
            try {
                while (ticket.get() == my && svc.roomAudio.heardMs(room) < room.ms) Thread.sleep(25)
            } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
            if (ticket.get() != my) svc.roomAudio.hush(room)
            if (said === room) said = null
            return
        }
        val t = try {
            AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(c.rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(c.pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        } catch (e: Exception) {
            lastError = "player: ${e.javaClass.simpleName}: ${e.message}"
            return
        }
        try {
            t.write(c.pcm, 0, c.pcm.size)
            t.setVolume(gain.coerceIn(0f, 1f))
            if (ticket.get() != my) return
            track = t
            val start = SystemClock.elapsedRealtime()
            busyUntil = start + c.ms + TAIL_MS
            t.play()
            spoken++
            while (ticket.get() == my && t.playbackHeadPosition < c.pcm.size && SystemClock.elapsedRealtime() - start < c.ms + 1500) Thread.sleep(25)
        } catch (e: Exception) {
            lastError = "play: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            if (track === t) track = null
            runCatching { t.stop() }
            t.release()
        }
    }

    private fun stopTrack() {
        said?.let { runCatching { svc.roomAudio.hush(it) } }
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    // ---- recordings -------------------------------------------------------------------------------

    private fun spoken(shown: String) = if (lang() == "ro") Speech.ro(shown) else Speech.en(shown)

    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private fun file(text: String) = File(dir, hash((if (own) "$cast|" else "") + "${lang()}|$text"))

    private fun cached(text: String): Clip? {
        synchronized(mem) { mem[text] }?.let { return it }
        val f = file(text)
        return try {
            val v = VoiceFile.read(f) ?: return null
            VoiceFile.touch(f)
            Clip(v.pcm, v.rate).also { synchronized(mem) { mem[text] = it } }
        } catch (e: Exception) {
            AgentLog.add("learn voice: a kept line could not be read (${e.javaClass.simpleName}: ${e.message})"); null
        }
    }

    /** Lines somebody is waiting for now. */
    private val wanted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Starts recording [text] unless it is kept or on its way; null when fono failed it a moment ago. [now]:
     * a line about to be said goes ahead of the round's lines recorded ahead (a prefetch still waiting is
     * taken out of their queue).
     */
    private fun fetch(text: String, now: Boolean = false, keep: Boolean = true): Future<Clip?>? {
        fetching[text]?.let { f ->
            if (now && text in running) wanted += text
            if (!now || text in running || f.isDone) return f
            f.cancel(false)
            fetching.remove(text)
        }
        val pool = if (now) urgent else fetcher
        if (keep && VoiceFile.exists(file(text))) return pool.submit<Clip?> { cached(text) ?: record(text) }
        failed[text]?.let { if (System.currentTimeMillis() - it < RETRY_MS) return null }
        if (now) wanted += text
        val f = pool.submit<Clip?> {
            running += text
            try { record(text, keep) } finally { running -= text; fetching.remove(text); wanted -= text }
        }
        fetching[text] = f
        return f
    }

    private fun record(text: String, keep: Boolean = true): Clip? {
        val t0 = System.nanoTime()
        val said = lang()
        // A person's own words are never asked for there.
        val fixed = if (keep && cast != null) FixedVoice.fetch("speech/$cast/$said/${hash("$said|$text")}", svc.cacheDir) else null
        val link = if (fixed != null) null else svc.entity.link()?.teacher ?: run { lastError = "no fono found"; failed[text] = System.currentTimeMillis(); return null }
        // Nor sent to an account on the internet; and one with few requests a day records nothing ahead.
        if (link != null && link.cloud && !keep) { lastError = "free text is read by fono only"; return null }
        if (link != null && link.frugal && text !in wanted) return null
        return try {
            val r = fixed?.let { Fono.Pcm(it.first, it.second) } ?: link!!.speak(text, said)
            val pcm = trim(r.samples)
            if (pcm.isEmpty() || r.rate <= 0) throw IllegalStateException("no audio")
            // A person's own words: played once, never written (and never in the log line below).
            if (!keep) {
                AgentLog.add("learn voice: free text read (${text.length} chars, ${(System.nanoTime() - t0) / 1_000_000} ms)")
                return Clip(pcm, r.rate)
            }
            failed.remove(text)
            // kept after it is handed over: compressing takes a moment and somebody may be waiting for the line
            keeper.execute { try { VoiceFile.write(file(text), pcm, r.rate); trimDir() } catch (e: Exception) { AgentLog.add("learn voice: a line was not kept: ${e.message}") } }
            AgentLog.add("learn voice: recorded \"${text.take(28)}…\" in ${(System.nanoTime() - t0) / 1_000_000} ms (${pcm.size * 10L / r.rate / 10.0} s, ${link?.where ?: "the bucket"})")
            Clip(pcm, r.rate).also { synchronized(mem) { mem[text] = it } }
        } catch (e: Exception) {
            if (keep) failed[text] = System.currentTimeMillis()
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            AgentLog.add("learn voice: ${if (keep) "\"${text.take(28)}…\"" else "free text"} failed: $lastError")
            null
        }
    }

    /** Silence off both ends (a sentence starts when it is asked for), peak to [PEAK]. */
    private fun trim(s: ShortArray): ShortArray {
        var a = 0
        var b = s.size
        while (a < b && abs(s[a].toInt()) < QUIET) a++
        while (b > a && abs(s[b - 1].toInt()) < QUIET) b--
        if (a >= b) return ShortArray(0)
        a = maxOf(0, a - 960); b = minOf(s.size, b + 1920)
        var peak = 1
        for (i in a until b) peak = maxOf(peak, abs(s[i].toInt()))
        val g = PEAK.toDouble() / peak
        return ShortArray(b - a) { (s[a + it] * g).toInt().coerceIn(-32768, 32767).toShort() }
    }

    private fun trimDir() {
        val files = VoiceFile.all(dir)
        // (one still raw from an older build counts as what it is about to become)
        fun size(f: File) = if (f.extension == "pcm") f.length() / 8 else f.length()
        var total = files.sumOf(::size)
        if (total <= CAP_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= CAP_BYTES * 3 / 4) break
            total -= size(f)
            f.delete()
        }
    }

    companion object {
        /** A short line waits this long for fono before it is skipped. */
        const val WAIT_MS = 2500L
        /** A word problem's text (read while the child reads it too). */
        const val LONG_WAIT_MS = 8000L
        /** A little air after a line before the screen moves on. */
        const val TAIL_MS = 150L
        const val CAP_BYTES = 16L * 1024 * 1024
        private const val MEM_CLIPS = 24
        private const val RETRY_MS = 60_000L
        private const val QUIET = 300
        private const val PEAK = 26_000
    }
}
