package io.github.bogdanr.polyorama.agent.vms

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.sampler.Cut
import io.github.bogdanr.polyorama.core.sampler.PadMode
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine
import io.github.bogdanr.polyorama.core.sampler.SamplerStore
import io.github.bogdanr.polyorama.core.sampler.Slice
import io.github.bogdanr.polyorama.core.sampler.Wav
import java.io.File

/**
 * The sampler on a wall (plan sampler v1, SA2): where its takes and its kit are kept (`files/sampler/`), and what the
 * web UI and the phone do to it over HTTP.
 *
 *   GET  /api/sampler                 the sixteen pads: take, name, cut, level, tune, length, family, outline
 *   GET  /api/sampler/take?id=        a take as it was recorded (WAV), for an editor's waveform
 *   POST /api/sampler?do=put&pad=     body: a WAV (or take=<id>, a take the wall has) goes on the pad [name=]
 *   POST /api/sampler?do=set&pad=     start= end= (0..1 of the take) reverse=0|1 mode=once|held|loop normalise=0|1 level= tune= name=
 *   POST /api/sampler?do=chop&pad=    the pad's take, cut where its sounds begin, over the pads from this one on
 *   POST /api/sampler?do=clear|hit|off&pad=   [velocity=1..127]      do=swap&pad=&to=
 *   POST /api/sampler?do=kit&name=            that kit on the pads (a new name: an empty kit); do=dropkit&name= forgets one
 *   POST /api/sampler?do=lock&name=&on=1|0    that kit stays as it is: what is changed on its pads goes into a copy of it
 *   POST /api/sampler?do=rec&pad=&on=1|0      a hold on the pad begins / ends: the room's sound in between is its take
 *
 * While VMS-1 runs in the room, the wall that is heard does it (a call made elsewhere is passed on to it): its kit is
 * the one that sounds. Sound recorded in a home stays on its walls.
 */
object SamplerHost {
    private const val ASK_MS = 8000
    /** A take brought over HTTP: at most this long, and this many bytes. */
    private const val MOST_S = 60
    private const val MOST_BYTES = io.github.bogdanr.polyorama.agent.Request.MAX_SAMPLE_BODY
    private val ARGS = listOf("do", "pad", "to", "take", "name", "start", "end", "reverse", "mode", "normalise", "level", "tune", "velocity", "on", "name", "what", "by")
    @Volatile private var store: SamplerStore? = null

    /** The wall's store, given to the instrument's sampler the first time. */
    fun open(c: Context): SamplerStore {
        store?.let { return it }
        return synchronized(this) {
            store ?: SamplerStore(File(c.filesDir, "sampler")).also { s ->
                store = s
                val e = VmsHost.vms.sampler
                e.onError = { pad, what -> AgentLog.add("sampler: pad ${pad + 1}: $what") }
                if (e.store == null) e.open(s)
            }
        }
    }

    private fun bad(code: Int, msg: String) = VmsSongsHost.Out(code, "error" to msg)

    fun handle(c: Context, m: String, p: String, q: Map<String, String>, body: ByteArray): VmsSongsHost.Out {
        val s = open(c)
        if (m == "GET" && p == "/api/sampler/take") {
            val f = q["id"]?.let { s.file(it) } ?: return bad(404, "no such take")
            return VmsSongsHost.Out(200, f.readBytes(), "audio/wav")
        }
        // a kit as its file has it, for a device that keeps kits of its own (a phone): what is on its pads, take by take
        if (m == "GET" && p == "/api/sampler/kit") {
            val name = q["name"]?.takeIf { it in s.kits() } ?: return bad(404, "no such kit")
            return VmsSongsHost.Out(200, "name" to name, "text" to s.kit(name).orEmpty(), "locked" to (name in s.locked()))
        }
        if (p != "/api/sampler") return bad(404, "not found")
        // (the wall that is heard has the kit that sounds)
        if (q["here"] != "1") {
            val at = VmsHost.heardAt()
            if (!at.isNullOrEmpty()) {
                val query = ARGS.mapNotNull { k -> q[k]?.let { "$k=" + java.net.URLEncoder.encode(it, "UTF-8") } }.joinToString("&")
                val res = Peers.request(at, m, "/api/sampler?$query${if (query.isEmpty()) "" else "&"}here=1", ASK_MS, if (m == "POST") body else null, "application/octet-stream")
                return if (res.code < 0) bad(502, "the wall that plays did not answer") else VmsSongsHost.Out(res.code, res.body, res.type.ifEmpty { "application/json" })
            }
        }
        val e = VmsHost.vms.sampler
        if (e.store == null) e.open(s)
        if (m == "GET") return VmsSongsHost.Out(200, (Json.write(listing(e)) + "\n").toByteArray())
        if (m != "POST") return bad(405, "GET or POST")
        val what = q["do"] ?: return bad(400, "do=put|set|chop|clear|swap|hit|off|kit|dropkit|lock")
        // kits: do=kit&name= puts that kit on the pads (a new name is an empty kit); do=dropkit&name= forgets one
        if (what == "kit" || what == "dropkit" || what == "lock") {
            val name = q["name"]?.takeIf { SamplerStore.NAME.matches(it) } ?: return bad(400, "name: small letters, digits, dashes")
            if (what == "lock") { if (name !in s.kits()) return bad(404, "no such kit"); e.lock(name, q["on"] != "0") }
            else if (what == "kit") e.openKit(name) else { if (name == e.kit) return bad(409, "that kit is on the pads"); s.dropKit(name); e.relist() }
            e.settle(6000)
            return VmsSongsHost.Out(200, (Json.write(listing(e)) + "\n").toByteArray())
        }
        val pad = q["pad"]?.toIntOrNull()?.takeIf { it in 0 until SamplerEngine.PADS } ?: return bad(400, "pad=0..15")
        val at = e.pads[pad]
        when (what) {
            "put" -> {
                val take = q["take"]?.takeIf { s.file(it) != null } ?: run {
                    if (body.isEmpty()) return bad(400, "a WAV in the body, or take=<id>")
                    if (body.size > MOST_BYTES) return bad(413, "too large")
                    val w = Wav.read(body) ?: return bad(415, "not a PCM WAV (16 or 24 bit, or 32 bit float)")
                    if (w.frames < Slice.minFrames(w.rate)) return bad(422, "too short")
                    val keep = minOf(w.frames, w.rate * MOST_S)
                    s.put(if (keep == w.frames) w.pcm else w.pcm.copyOf(keep * w.channels), w.channels, w.rate)
                }
                e.put(pad, take, q["name"] ?: "")
            }
            "set" -> {
                if (at.take == null) return bad(409, "the pad is empty")
                val c0 = at.cut
                val cut = Cut(q["start"]?.toFloatOrNull() ?: c0.start, q["end"]?.toFloatOrNull() ?: c0.end, q["reverse"]?.let { it == "1" } ?: c0.reverse,
                    q["mode"]?.let { w -> PadMode.values().firstOrNull { it.name.equals(w, true) } ?: return bad(400, "mode=once|held|loop") } ?: c0.mode,
                    q["normalise"]?.let { it != "0" } ?: c0.normalise)
                if (cut != c0) e.cut(pad, cut)
                q["level"]?.toFloatOrNull()?.let { e.level(pad, it) }
                q["tune"]?.toFloatOrNull()?.let { e.tune(pad, it) }
                q["name"]?.let { e.name(pad, it) }
            }
            "chop" -> {
                val take = at.take ?: return bad(409, "the pad is empty")
                val w = s.get(take) ?: return bad(404, "the take is missing")
                val cuts = Slice.chop(w.mono(), w.rate, most = SamplerEngine.PADS - pad)
                for ((i, cut) in cuts.withIndex()) e.put(pad + i, take, if (at.name.isEmpty()) "" else "${at.name} ${i + 1}", cut)
            }
            "clear" -> e.clear(pad)
            "swap" -> e.swap(pad, q["to"]?.toIntOrNull()?.takeIf { it in 0 until SamplerEngine.PADS } ?: return bad(400, "to=0..15"))
            "hit" -> { if (!VmsHost.active) return bad(409, "VMS-1 is not running"); VmsHost.vms.sampleHit(pad, q["velocity"]?.toIntOrNull() ?: 100) }
            "off" -> VmsHost.vms.sampleOff(pad)
            // a hold, as a pad makes it: on=1 begins, on=0 ends (the microphone is open while the pads are on show)
            // the tape machine: do=deck&on=1|0 opens it on the pad (as a pad controller's PAD BANK does); do=edit&what=start|end|
            // wind|tune|level&by=<how far: a part of the take, semitones for tune> or what=reverse|mode|whole|play|stop|start_here|end_here
            "deck" -> { if (!VmsHost.active) return bad(409, "VMS-1 is not running"); val v = VmsHost.vms
                v.set(io.github.bogdanr.polyorama.core.vms.VmsFocus.Pads, pad / (SamplerEngine.PADS - 1.0)); v.pad(io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.SAMPLER_MODE, v.padPage, if (q["on"] == "0") 0 else 1) }
            "edit" -> { if (!VmsHost.active) return bad(409, "VMS-1 is not running"); val v = VmsHost.vms
                val by = q["by"]?.toFloatOrNull() ?: 0f
                val E = SamplerEngine.Edit
                val (w, d) = when (q["what"]) {
                    "start" -> E.START to by * E.UNIT; "end" -> E.END to by * E.UNIT; "level" -> E.LEVEL to by * E.UNIT; "wind" -> E.WIND to by * E.UNIT; "start_fine" -> E.START_FINE to by * E.UNIT; "end_fine" -> E.END_FINE to by * E.UNIT
                    "play" -> E.PLAY to 100f; "stop" -> E.STOP to 0f; "start_here" -> E.START_HERE to 0f; "end_here" -> E.END_HERE to 0f
                    "tune" -> E.TUNE to by * 100f; "reverse" -> E.REVERSE to 0f; "mode" -> E.MODE to 0f; "whole" -> E.WHOLE to 0f
                    else -> return bad(400, "what=start|end|start_fine|end_fine|wind|tune|level|reverse|mode|whole|play|stop|start_here|end_here")
                }
                v.sampleEdit(w, Math.round(d), pad) }
            "rec" -> { if (!VmsHost.active) return bad(409, "VMS-1 is not running"); VmsHost.vms.sampleRec(pad, q["on"] == "1") }
            else -> return bad(400, "do=put|set|chop|clear|swap|hit|off")
        }
        // (the answer shows the pad as it is once loaded: its length, its family)
        e.settle(4000)
        return VmsSongsHost.Out(200, (Json.write(listing(e)) + "\n").toByteArray())
    }

    private fun listing(e: SamplerEngine): Map<String, Any?> = linkedMapOf(
        "running" to VmsHost.active, "kit" to e.kit, "kits" to (e.store?.kits() ?: emptyList<String>()), "locked" to (e.store?.locked()?.sorted() ?: emptyList<String>()), "revision" to e.revision, "microphone" to SamplerRec.source, "recording" to e.recPad,
        // what the engine holds of them right now (nothing while it does not run)
        "loaded_bytes" to (if (io.github.bogdanr.polyorama.synth.Synth.running) io.github.bogdanr.polyorama.synth.Synth.sampleBytes else 0),
        "pads" to e.pads.map { p ->
            if (p.take == null) linkedMapOf<String, Any?>("pad" to p.index)
            else linkedMapOf("pad" to p.index, "take" to p.take, "name" to p.name, "start" to p.cut.start, "end" to p.cut.end, "reverse" to p.cut.reverse,
                "mode" to p.cut.mode.name.lowercase(), "normalise" to p.cut.normalise, "level" to p.level, "tune" to p.tune,
                "seconds" to p.shape.seconds, "family" to p.shape.family.name.lowercase(), "colour" to p.shape.family.accent,
                // the creature's outline, coarse: enough for a page to draw it
                "skin" to (0 until 64).map { Math.round(p.shape.skin[it * 2] * 100) / 100.0 })
        })
}
