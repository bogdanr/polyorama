package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.audio.VoiceFile
import io.github.bogdanr.polyorama.core.timemachine.Prowl
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import io.github.bogdanr.polyorama.core.timemachine.Told
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineFacts
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineScript
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineSynth
import io.github.bogdanr.polyorama.core.timemachine.film.Mystery
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The time machine's narrator (plan time-machine v1; owner 2026-11-27: narrated, in fono's voice).
 * Each line of [TimeMachineScript] is spoken once by fono (the way the entity reaches it: its HTTP
 * API or Wyoming on the LAN), kept as a file, and from then on played from the wall itself: at its
 * moment of the trip, mixed into the scene's sound by [TimeMachineSynth.say].
 *
 * One wall speaks, the one the machine flies towards (a voice from every wall at once would be a
 * crowd). Without fono the ride is simply not narrated.
 */
object TimeMachineVoice {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tm-voice").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    /** Text -> its recording at half the output rate, peak 0.5; an empty array = fono could not say it (asked again later). */
    private val clips = ConcurrentHashMap<String, FloatArray>()
    private val asked = ConcurrentHashMap<String, Long>()
    /** Lines already handed to the synth or given up on: "trip start / line number". */
    private val done = ConcurrentHashMap<String, Boolean>()
    @Volatile private var warmed = ""
    /** The trip the narration windows ([TimeMachineSynth.talk]) and [script] were made for. */
    @Volatile private var talkKey = ""
    @Volatile private var script: List<TimeMachineScript.Line> = emptyList()
    @Volatile private var scriptKey = ""
    @Volatile private var talkUntil = 0.0

    private fun file(svc: AgentService, lang: String, text: String): File {
        val h = java.security.MessageDigest.getInstance("SHA-256").digest("$lang|$text".toByteArray()).take(10).joinToString("") { "%02x".format(it) }
        return File(File(svc.filesDir, "timemachine-voice"), h)
    }

    /** [pcm] at [rate] as floats at [to] Hz, its peak at 0.5 (unless its [level] was already set: the whispers would come out shouted), with a few ms of fade at both ends. */
    private fun prepare(pcm: ShortArray, rate: Int, to: Int, level: Boolean = true): FloatArray {
        if (pcm.isEmpty() || rate <= 0) return FloatArray(0)
        val n = (pcm.size.toLong() * to / rate).toInt()
        var peak = 1
        for (s in pcm) peak = maxOf(peak, kotlin.math.abs(s.toInt()))
        val g = if (level) 0.5f / peak else 1f / 32768
        val out = FloatArray(n)
        for (i in 0 until n) {
            val p = i.toDouble() * rate / to
            val k = p.toInt().coerceAtMost(pcm.size - 2).coerceAtLeast(0)
            val f = (p - k).toFloat()
            out[i] = (pcm[k] + (pcm[minOf(k + 1, pcm.size - 1)] - pcm[k]) * f) * g
        }
        val fade = minOf(n / 2, to / 100)
        for (i in 0 until fade) { val a = i.toFloat() / fade; out[i] *= a; out[n - 1 - i] *= a }
        return out
    }

    /**
     * The recording of [text]: from memory, else asked for (from its file, else from fono) and null
     * for now. [keep] false = only make sure its file exists (a line of another world: recorded
     * ahead, not held in memory; a world's lines and facts are tens of megabytes as samples).
     */
    private fun clip(svc: AgentService, lang: String, text: String, rate: Int, keep: Boolean = true): FloatArray? {
        clips[text]?.let { if (it.isNotEmpty()) return it }
        if (!keep && VoiceFile.exists(file(svc, lang, text))) return null
        val now = System.currentTimeMillis()
        val last = asked[text]
        if (last != null && now - last < 60_000) return null
        asked[text] = now
        worker.execute {
            try {
                val f = file(svc, lang, text)
                var pcm: ShortArray? = null
                var srcRate = 0
                val kept = VoiceFile.read(f)
                if (kept != null) {
                    srcRate = kept.rate
                    pcm = kept.pcm
                } else {
                    val link = svc.entity.link() ?: run { clips[text] = FloatArray(0); return@execute }
                    val t0 = System.nanoTime()
                    val r = link.speak(text)
                    pcm = r.samples; srcRate = r.rate
                    VoiceFile.write(f, pcm, srcRate)
                    AgentLog.add("time machine: narrator recorded \"${text.take(28)}…\" in ${(System.nanoTime() - t0) / 1_000_000} ms (${pcm.size * 10 / srcRate / 10.0} s)")
                }
                if (keep) clips[text] = prepare(pcm, srcRate, rate / 2)
            } catch (t: Throwable) {
                clips[text] = FloatArray(0)
                AgentLog.add("time machine: narrator: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        return null
    }

    // ---- the narrator's own recordings (plan time-machine v2) ----------------------------------------

    /** The narrator's voice (owner 2026-12-22, of four): a folder of the bucket's `timemachine/voice/`; a new recording is a new folder. */
    private const val VOICE = "batran3"

    /** Recorded line [id]: from memory, else on its way (kept on the wall as it came, some tens of KB) and null for now. */
    private fun recorded(svc: AgentService, lang: String, id: String, rate: Int): FloatArray? {
        val name = "$VOICE/$lang/$id"
        clips[name]?.let { if (it.isNotEmpty()) return it }
        val now = System.currentTimeMillis()
        if (now - (asked[name] ?: 0L) < 30_000) return null
        asked[name] = now
        worker.execute {
            try {
                val f = File(svc.filesDir, "timemachine-voice/$name.ogg")
                if (!f.isFile) {
                    f.parentFile?.mkdirs()
                    val c = java.net.URL("https://polyorama.vpn.cafe/timemachine/voice/$name.ogg").openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 15_000; c.setRequestProperty("User-Agent", "Polyorama")
                    try {
                        if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                        val b = c.inputStream.use { io.github.bogdanr.polyorama.agent.update.Updater.readUpTo(it, 1 shl 20) }
                        if (b.size < 4 || String(b, 0, 4, Charsets.ISO_8859_1) != "OggS") throw IllegalStateException("not an Ogg file")
                        val tmp = File(f.path + ".part"); tmp.writeBytes(b)
                        if (!tmp.renameTo(f)) throw IllegalStateException("could not keep it")
                    } finally { c.disconnect() }
                }
                f.setLastModified(now)
                val (pcm, srcRate) = decode(f)
                clips[name] = prepare(pcm, srcRate, rate / 2, level = false)
            } catch (t: Throwable) {
                AgentLog.add("time machine: line $name did not come (${t.javaClass.simpleName}: ${t.message})")
            }
        }
        return null
    }

    /** A small sound file as mono samples and their rate. */
    private fun decode(f: File): Pair<ShortArray, Int> {
        val ex = android.media.MediaExtractor()
        var codec: android.media.MediaCodec? = null
        try {
            ex.setDataSource(f.path)
            ex.selectTrack(0)
            val format = ex.getTrackFormat(0)
            val c = android.media.MediaCodec.createDecoderByType(format.getString(android.media.MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0); c.start()
            val out = java.io.ByteArrayOutputStream()
            val info = android.media.MediaCodec.BufferInfo()
            var ended = false
            val until = System.nanoTime() + 20_000_000_000L
            while (System.nanoTime() < until) {
                if (!ended) c.dequeueInputBuffer(5000).let { i ->
                    if (i >= 0) {
                        val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        ended = n < 0
                        c.queueInputBuffer(i, 0, maxOf(0, n), maxOf(0L, ex.sampleTime), if (ended) android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        ex.advance()
                    }
                }
                val o = c.dequeueOutputBuffer(info, 5000)
                if (o >= 0) {
                    val b = ByteArray(info.size); c.getOutputBuffer(o)!!.apply { position(info.offset); get(b) }
                    out.write(b); c.releaseOutputBuffer(o, false)
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            val got = c.outputFormat
            val ch = got.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
            val all = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return ShortArray(all.remaining() / ch) { all.get(it * ch) } to got.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
        } finally {
            codec?.release(); ex.release()
        }
    }

    fun ahead(s: SceneSnap): Boolean = TimeMachine.ahead(s.cabin, s.x0, s.span, s.total, s.hero)

    /**
     * Called by the scene's audio thread for every block: gives [synth] the lines of [trip] that
     * are due (a recording that comes late starts late, within what its line allows), and has
     * every other line recorded ahead while the scene runs.
     */
    fun feed(synth: TimeMachineSynth, s: SceneSnap, trip: TimeMachine.Trip, tS: Double, rate: Int) {
        val svc = AgentService.instance ?: return
        val lang = s.def?.takeIf { it.index("lang") >= 0 }?.option(s.params, "lang")?.takeIf { it != "auto" } ?: sceneLang(svc)
        val off = (trip.startMs - s.t0Ms) / 1000.0
        val sec = tS - off
        // The trip's lines, and the facts of its world around now (they go on for as long as the world is up).
        val tripKey = "${trip.startMs}/${trip.from}/${trip.to}/${trip.long}/$lang"
        if (tripKey != scriptKey) { scriptKey = tripKey; script = TimeMachineScript.lines(trip, lang) }
        if (tripKey + System.identityHashCode(synth) != talkKey || sec > talkUntil - 20) {
            // Every wall knows when the narrator speaks (the script's timing) and steps back then.
            talkKey = tripKey + System.identityHashCode(synth)
            talkUntil = sec + 90
            val w = ArrayList<Double>()
            for (l in script) { w += off + l.atS; w += off + l.atS + l.lenS }
            for (f in TimeMachineFacts.between(trip, s.seed, lang, sec - 30, talkUntil)) { w += off + f.atS + FACT_DELAY_S; w += off + f.atS + FACT_DELAY_S + f.saidS }
            Mystery.at(trip, TimeMachine.did(s.pace), sec + 5)?.let { (m, t, _) -> for (l in m.says) { w += off + sec + 5 - t + l.atS; w += off + sec + 5 - t + l.atS + 4.5 } }
            synth.talk = w.toDoubleArray()
        }
        val did = TimeMachine.did(s.pace)
        if (kotlin.math.abs(sec - toldAt) >= 1) { toldAt = sec; remember(svc, trip, s.seed, lang, did, sec) }
        // the narrator's wall: the one the machine flies towards (never the ceiling or the floor)
        if (s.surface != io.github.bogdanr.polyorama.core.room.Kind.WALL) return
        // (in the laboratory each bench's lesson is told from the wall the bench stands at)
        val ahead = ahead(s)
        val era = TimeMachine.ERAS[trip.to]
        fun mine(station: Int) = if (station < 0) ahead
            else TimeMachine.holds(s.x0, s.span, s.total, io.github.bogdanr.polyorama.core.timemachine.LabTour.place(station, s.total))
        if (!ahead && era != TimeMachine.Era.LAB) return
        if (ahead && warmed != "$lang/$era") {
            // what is needed first, first: this trip's lines, then the rest (only this trip's stay in memory)
            warmed = "$lang/$era"
            val need = script.filter { it.clip.isEmpty() }.map { it.text }.toHashSet()
            clips.keys.retainAll(need); asked.keys.retainAll(need)
            for (l in script) if (l.clip.isEmpty()) clip(svc, lang, l.text, rate)
            for (t in TimeMachineScript.all(lang)) if (t !in need) clip(svc, lang, t, rate, keep = false)
            worker.execute { tidy(svc) }
        }
        val due = ArrayList<Pair<String, TimeMachineScript.Line>>()
        if (ahead) for ((i, line) in script.withIndex()) due += "${trip.startMs}/${trip.to}/$i" to (if (line.clip.isEmpty()) line else TimeMachineScript.Line(line.atS, "", line.lateS, Told.variant("${trip.startMs}/away", line.clip)))
        // a fact is said a moment after its card appears (the eyes go to it first); the next one is fetched while this one is said
        for (f in TimeMachineFacts.between(trip, s.seed, lang, sec - 2, sec + 70)) if (mine(f.station)) {
            if (f.atS > sec + 2) recorded(svc, lang, f.id, rate)
            else due += "${trip.startMs}/f/${f.round}/${f.index}" to TimeMachineScript.Line(f.atS + FACT_DELAY_S, "", 6.0, f.id)
        }
        // what is said in the world's own mystery and by the dinosaurs' prowler, asked for well ahead (a phone line or a disk may be
        // slow), said when it is where the line needs it; and what will be said on leaving, whenever that is
        if (ahead) {
            Mystery.at(trip, did, sec + 30)?.let { (_, _, k) -> for (id in Mystery.LINES[era].orEmpty()) if (id != Mystery.truth(era)) recorded(svc, lang, Told.variant("${trip.startMs}/m/$k", id), rate) }
            Mystery.at(trip, did, sec)?.let { (m, t, k) ->
                for (l in m.says) if (l.atS > t - 2 && l.atS < t + 2) due += "${trip.startMs}/m/$k/${l.id}" to TimeMachineScript.Line(sec - t + l.atS, "", 2.5, Told.variant("${trip.startMs}/m/$k", l.id))
            }
            Prowl.at(trip, s.seed, did, sec + 35)?.let { (p, _) -> for (id in Prowl.LINES) if (id != "truth") recorded(svc, lang, Told.variant("${trip.startMs}/m/${p.round}", id), rate) }
            Prowl.at(trip, s.seed, did, sec)?.let { (p, t) ->
                for (l in p.says) if (l.atS > t - 2 && l.atS < t + 2) due += "${trip.startMs}/p/${p.round}/${l.id}" to TimeMachineScript.Line(sec - t + l.atS, "", 1.5, Told.variant("${trip.startMs}/m/${p.round}", l.id))
            }
            if (sec > trip.arriveS && era in TimeMachineScript.MYSTERIES) recorded(svc, lang, Told.variant(null, Mystery.truth(era)), rate)
        }
        for ((key, line) in due) {
            if (done.containsKey(key) || sec < line.atS - 1.0) continue
            if (sec > line.atS + line.lateS) {
                done[key] = true
                AgentLog.add("time machine: narrator: \"${line.clip.ifEmpty { line.text.take(24) }}…\" not ready in time, skipped")
                continue
            }
            val c = (if (line.clip.isEmpty()) clip(svc, lang, line.text, rate) else recorded(svc, lang, line.clip, rate)) ?: continue
            // on time when it can be; else from now (a little ahead: the block being made is already on its way)
            val at = maxOf(line.atS, sec + 0.06)
            synth.say(key, c, Math.round((off + at) * rate))
            done[key] = true
            if (line.clip.isNotEmpty()) clips.remove("$VOICE/$lang/${line.clip}")   // (the synth has it; it comes back from the disk)
            if (done.size > 400) done.clear()
        }
    }

    @Volatile private var toldAt = -1e9
    @Volatile private var savedMs = 0L
    @Volatile private var loaded = false

    /** Marks what is being said in the room now, on every wall ([Told]), and keeps it on the disk. */
    private fun remember(svc: AgentService, trip: TimeMachine.Trip, seed: Long, lang: String, did: TimeMachine.Did?, sec: Double) {
        val f = File(svc.filesDir, "timemachine-told.txt")
        if (!loaded) { loaded = true; runCatching { if (f.isFile) Told.load(f.readText()) } }
        val now = svc.showMs()
        for (x in TimeMachineFacts.between(trip, seed, lang, sec - 4, sec)) if (sec - x.atS in FACT_DELAY_S..5.0) Told.said(x.id, now)
        Mystery.at(trip, did, sec)?.let { (m, t, k) -> for (l in m.says) if (t - l.atS in 0.0..4.0) Told.said(Told.variant("${trip.startMs}/m/$k", l.id), now) }
        Prowl.at(trip, seed, did, sec)?.let { (p, t) -> for (l in p.says) if (t - l.atS in 0.0..4.0) Told.said(Told.variant("${trip.startMs}/m/${p.round}", l.id), now) }
        for (l in script) if (l.clip.isNotEmpty() && sec - l.atS in 0.0..4.0) Told.said(Told.variant("${trip.startMs}/away", l.clip), now)
        if (Told.fresh && now - savedMs > 20_000) {
            savedMs = now
            worker.execute { runCatching { val t = File(f.path + ".part"); t.writeText(Told.text()); t.renameTo(f) } }
        }
    }

    /** Recordings nothing asks for any more go: other voices' folders, and lines that are no longer in the script. */
    private fun tidy(svc: AgentService) {
        val d = File(svc.filesDir, "timemachine-voice")
        val keep = listOf("ro", "en").flatMap { l -> TimeMachineScript.all(l).map { file(svc, l, it).name } }.toHashSet() + VOICE
        for (f in d.listFiles().orEmpty()) if (f.name.substringBefore('.') !in keep) f.deleteRecursively()
        // the narrator's own: the ones not heard for longest make room
        val own = File(d, VOICE).walkTopDown().filter { it.isFile }.sortedByDescending { it.lastModified() }.toList()
        var sum = 0L
        for (f in own) { sum += f.length(); if (sum > KEEP_BYTES) f.delete() }
    }
    private const val KEEP_BYTES = 6_000_000L

    /** The narrator reads a fact this long after its card comes up. */
    const val FACT_DELAY_S = 1.2
}
