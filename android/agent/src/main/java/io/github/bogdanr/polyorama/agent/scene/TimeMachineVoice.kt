package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineFacts
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineScript
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineSynth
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
        return File(File(svc.filesDir, "timemachine-voice").apply { mkdirs() }, "$h.pcm")
    }

    /** [pcm] at [rate] as floats at [to] Hz, its peak at 0.5, with a few ms of fade at both ends. */
    private fun prepare(pcm: ShortArray, rate: Int, to: Int): FloatArray {
        if (pcm.isEmpty() || rate <= 0) return FloatArray(0)
        val n = (pcm.size.toLong() * to / rate).toInt()
        var peak = 1
        for (s in pcm) peak = maxOf(peak, kotlin.math.abs(s.toInt()))
        val g = 0.5f / peak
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
        if (!keep && file(svc, lang, text).length() > 8) return null
        val now = System.currentTimeMillis()
        val last = asked[text]
        if (last != null && now - last < 60_000) return null
        asked[text] = now
        worker.execute {
            try {
                val f = file(svc, lang, text)
                var pcm: ShortArray? = null
                var srcRate = 0
                if (f.length() > 8) {
                    val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                    srcRate = b.int
                    pcm = ShortArray((b.remaining()) / 2) { b.short }
                } else {
                    val link = svc.entity.link() ?: run { clips[text] = FloatArray(0); return@execute }
                    val t0 = System.nanoTime()
                    val r = link.speak(text)
                    pcm = r.samples; srcRate = r.rate
                    val out = ByteBuffer.allocate(4 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).putInt(srcRate)
                    for (s in pcm) out.putShort(s)
                    val tmp = File(f.path + ".tmp"); tmp.writeBytes(out.array()); tmp.renameTo(f)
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
        // the laboratory's tour: all the mechanisms in turn, or the one the scene is set to
        val mechanism = s.def?.takeIf { it.index(io.github.bogdanr.polyorama.core.timemachine.LabTour.MECHANISM) >= 0 }
            ?.let { it.normalize(s.params)[it.index(io.github.bogdanr.polyorama.core.timemachine.LabTour.MECHANISM)] } ?: 0
        // The trip's lines, and the facts of its world around now (they go on for as long as the world is up).
        val tripKey = "${trip.startMs}/${trip.from}/${trip.to}/${trip.long}/$lang"
        if (tripKey != scriptKey) { scriptKey = tripKey; script = TimeMachineScript.lines(trip, lang) }
        if (tripKey + System.identityHashCode(synth) != talkKey || sec > talkUntil - 20) {
            // Every wall knows when the narrator speaks (the script's timing) and steps back then.
            talkKey = tripKey + System.identityHashCode(synth)
            talkUntil = sec + 90
            val w = ArrayList<Double>()
            for (l in script) { w += off + l.atS; w += off + l.atS + TimeMachineScript.duration(l.text) }
            for (f in TimeMachineFacts.between(trip, s.seed, lang, sec - 30, talkUntil, mechanism)) {
                val t = f.fact.text(lang)
                w += off + f.atS + FACT_DELAY_S; w += off + f.atS + FACT_DELAY_S + TimeMachineScript.duration(t)
            }
            synth.talk = w.toDoubleArray()
        }
        // the narrator's wall: the one the machine flies towards (never the ceiling or the floor)
        if (s.surface != io.github.bogdanr.polyorama.core.room.Kind.WALL) return
        // (in the laboratory each bench's lesson is told from the wall the bench stands at)
        val ahead = ahead(s)
        val era = TimeMachine.ERAS[trip.to]
        fun mine(station: Int) = if (station < 0) ahead
            else TimeMachine.holds(s.x0, s.span, s.total, io.github.bogdanr.polyorama.core.timemachine.LabTour.place(station, s.total))
        if (!ahead && era != TimeMachine.Era.LAB) return
        if (!ahead) {
            // a wall of the laboratory that is not ahead: only the lessons of the benches it has
            for (f in TimeMachineFacts.between(trip, s.seed, lang, sec - 2, sec + 40, mechanism)) if (mine(f.station)) clip(svc, lang, f.fact.text(lang), rate)
        } else if (warmed != "$lang/$era") {
            // what is needed first, first: this trip's lines, then this world's facts, then the rest
            warmed = "$lang/$era"
            // only this world's recordings stay in memory
            val need = HashSet<String>()
            for (l in script) need += l.text
            for (f in TimeMachineFacts.BY_ERA.getValue(era)) need += f.text(lang)
            clips.keys.retainAll(need); asked.keys.retainAll(need)
            for (l in script) clip(svc, lang, l.text, rate)
            for (f in TimeMachineFacts.BY_ERA.getValue(era)) clip(svc, lang, f.text(lang), rate)
            for (t in TimeMachineScript.all(lang)) if (t !in need) clip(svc, lang, t, rate, keep = false)
        }
        val due = ArrayList<Pair<String, TimeMachineScript.Line>>()
        if (ahead) for ((i, line) in script.withIndex()) due += "${trip.startMs}/${trip.to}/$i" to line
        // a fact is said a moment after its card appears (the eyes go to it first)
        for (f in TimeMachineFacts.between(trip, s.seed, lang, sec - 2, sec + 2, mechanism)) if (mine(f.station))
            due += "${trip.startMs}/f/${f.round}/${f.index}" to TimeMachineScript.Line(f.atS + FACT_DELAY_S, f.fact.text(lang), 6.0)
        for ((key, line) in due) {
            if (done.containsKey(key) || sec < line.atS - 1.0) continue
            if (sec > line.atS + line.lateS) {
                done[key] = true
                AgentLog.add("time machine: narrator: \"${line.text.take(24)}…\" not ready in time, skipped")
                continue
            }
            val c = clip(svc, lang, line.text, rate) ?: continue
            // on time when it can be; else from now (a little ahead: the block being made is already on its way)
            val at = maxOf(line.atS, sec + 0.06)
            synth.say(key, c, Math.round((off + at) * rate))
            done[key] = true
            if (done.size > 400) done.clear()
        }
    }

    /** The narrator reads a fact this long after its card comes up. */
    const val FACT_DELAY_S = 1.2
}
