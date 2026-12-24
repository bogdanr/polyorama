package io.github.bogdanr.polyorama.agent.scene

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.CemeterySound
import io.github.bogdanr.polyorama.core.scene.CemeterySynth
import io.github.bogdanr.polyorama.core.scene.GhostAudio
import io.github.bogdanr.polyorama.core.scene.GhostSound
import io.github.bogdanr.polyorama.core.scene.GhostSynth
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The scene's sound (plan cimitir-trees-sound v2, S1.3-S1.7): one mono [AudioTrack] per unit,
 * mixed in Kotlin on its own thread, placed on the shared show clock. It follows [SceneView]:
 * [play] with a Cimitir snapshot starts it, anything else (another scene, the lamp, the menu,
 * an app, standby: all of them stop the scene) fades it out and releases the track.
 *
 * Timing: the stream keeps its own sample position on the show timeline and only nudges it
 * (one sample per block) towards "show time now + what is still queued", so one-shots never
 * click; it jumps only when it is off by more than [RESYNC_S] (start, new seed, clock step).
 *
 * The output's standby (3 s of silence, S0.1) never triggers while the scene plays: the stream
 * is always fed (the Cimitir's wind bed, or digital silence between the Fantome's passes).
 *
 * Fantome (plan ghosts-sound v3): only the big pass ghost sings; its voices are synthesised once
 * per style on a background thread ([GhostAudio.build], a few seconds) and a pass that comes
 * before they are ready stays silent.
 */
object SceneAudio {
    private const val RATE = CemeterySynth.RATE
    /** 20 ms: the HAL burst on this device (S0.1). */
    private const val BLOCK = 960
    private const val RESYNC_S = 0.15

    @Volatile private var snap: SceneSnap? = null
    private val lock = Object()
    private var thread: Thread? = null

    // Stats for GET /api/scene.
    @Volatile var state = "off"; private set
    @Volatile private var cpuPct = 0.0
    @Volatile private var latencyMs = 0.0
    @Volatile private var errMs = 0.0
    @Volatile private var underruns = 0
    @Volatile private var resyncs = 0
    @Volatile private var voices = 0
    @Volatile private var rms = 0.0
    @Volatile private var error = ""

    private fun wanted(s: SceneSnap): Boolean {
        val def = s.def ?: return false
        if (s.light != null) return false
        // Only scenes with a "sound" setting make sound. The Sun and the Moon have none: asking
        // them threw, and crashed every unit once the menu could start them as scenes.
        // The time machine has none either, and always sounds: the room's volume says how loud (2026-12-19).
        if (def.id == "timemachine") return true
        if (def.index("sound") < 0 || def.option(s.params, "sound") == "off") return false
        return when (def.id) {
            "cemetery" -> true
            "ghosts" -> def.option(s.params, "passes") != "never"
            "timemachine" -> true
            "snowglobe" -> true
            "varmints" -> true
            else -> false
        }
    }

    @Volatile private var building = -1
    /** Kept across scene starts: the voices take seconds to build (~3.5 MB for one style). */
    private val ghostAudio by lazy { GhostAudio(RATE) }

    /** Builds [style]'s pass voices off the audio thread, then hands them to [audio]. */
    private fun buildVoices(audio: GhostAudio, style: Int) {
        if (building == style) return
        building = style
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val t0 = System.nanoTime()
            try {
                val v = GhostAudio.build(style)
                audio.install(style, v)
                AgentLog.add("scene: ghost voices ($style) built in ${(System.nanoTime() - t0) / 1_000_000} ms")
            } catch (t: Throwable) {
                error = "ghost voices: ${t.javaClass.simpleName}: ${t.message}"
                AgentLog.add("scene: $error")
            } finally {
                building = -1
            }
        }, "ghost-voices").start()
    }

    /** Called with every scene snapshot [SceneView] plays. */
    fun play(s: SceneSnap) {
        if (!wanted(s)) { stop(); return }
        snap = s
        synchronized(lock) {
            if (thread == null) thread = Thread(::run, "scene-audio").also { it.start() }
        }
    }

    fun stop() { snap = null }

    private fun r1(x: Double) = Math.round(x * 10) / 10.0

    /** The Snow Globe's mix for scene time [tS] on this wall. */
    private fun globeMix(s: SceneSnap, tS: Double): io.github.bogdanr.polyorama.core.snowglobe.SnowGlobeSynth.Mix {
        val g = io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe
        val def = s.def!!
        val tz = java.util.TimeZone.getDefault()
        val epochMs = s.t0Ms + (tS * 1000).toLong()
        val occ = g.occasion(def.option(s.params, "occasion"), epochMs, tz)
        val snow = idx(s, "snow").coerceIn(0, 1)
        val yaw = s.cabin?.takeIf { it.pitch == 0 }?.yaw ?: io.github.bogdanr.polyorama.core.snowglobe.GlobeLayout.yaw(
            io.github.bogdanr.polyorama.core.snowglobe.GlobeLayout.ringSide(s.strip))
        val since = g.sinceNewYearS(epochMs, tz).let { if (it > 60 * 86400.0) -g.toNewYearS(epochMs, tz) else it }
        // What someone asked for (the pad, the Kinect, SG8); a shaken globe whirls the wind up like a flurry.
        val cue = g.cued(s.pace, s.t0Ms, tS)
        var flurry = g.flurry(s.seed, snow, tS, s.x0 + s.span / 2, maxOf(s.total, 1.0))
        if (cue?.cue == io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.Cue.SHAKE) {
            val d = cue.p * cue.cue.durS
            flurry = maxOf(flurry, (cue.value / 1000.0).coerceIn(0.3, 1.0) * (1 - kotlin.math.exp(-d * 5.0)) * kotlin.math.exp(-d / 2.5))
        }
        return io.github.bogdanr.polyorama.core.snowglobe.SnowGlobeSynth.Mix(
            s.seed, occ, idx(s, "sound").coerceIn(0, 3), snow, yaw, flurry,
            epochMs, tz.getOffset(epochMs).toLong(), idx(s, "moments").coerceIn(0, 1), since, cue)
    }

    fun stats(): List<Pair<String, Any?>> = listOf(
        "state" to state,
        "cpu_pct" to r1(cpuPct),
        "latency_ms" to r1(latencyMs),
        "clock_err_ms" to r1(errMs),
        "underruns" to underruns,
        "resyncs" to resyncs,
        "voices" to voices,
        "rms_dbfs" to if (rms > 0) r1(20 * kotlin.math.log10(rms)) else null,
        "error" to error,
        "subwoofer" to subHas,
    )

    private fun showS(s: SceneSnap): Double {
        val ns = System.nanoTime()
        val show = AgentService.instance?.clock?.showNs(ns) ?: (System.currentTimeMillis() * 1_000_000L)
        return (show - s.t0Ms * 1_000_000L) / 1e9
    }

    private fun idx(s: SceneSnap, key: String): Int {
        val def = s.def!!
        return def.settings[def.index(key)].options.indexOf(def.option(s.params, key))
    }

    /**
     * The screen is on. In standby the scene may still be "running" (a scene started over the API
     * on a sleeping unit, or the lamp turned off under it), but nothing may sound: on 2026-10-13
     * p1 played the Fantome in standby, and with the output suspended the stream ran faster than
     * real time (hundreds of resyncs). The dark pause (lamp off, Android awake) parks it the same way.
     */
    private fun awake(): Boolean =
        (runCatching { AgentService.instance?.power?.interactive }.getOrNull() ?: true) && !io.github.bogdanr.polyorama.agent.Dark.on

    private var subAt = 0L
    private var subHas = false
    /** This projector is the one that drives the subwoofer. */
    private var subMine = false

    /** The room is turned up for a subwoofer: its speakers have one (looked at every 2 s; a 5.1 card brings it by itself). */
    private fun subwoofer(): Boolean {
        val now = System.nanoTime()
        if (subAt == 0L || now - subAt > 2_000_000_000L) {
            subAt = now
            val lfe = io.github.bogdanr.polyorama.core.audio.Ch.LFE
            val svc = AgentService.instance
            val room = runCatching { svc?.roomAudio?.setup() }.getOrNull()
            subHas = room?.on(lfe) == true
            subMine = subHas && svc != null && room!!.feedsOf(svc.store.unitId).any { it.first == lfe }
        }
        return subHas
    }

    /**
     * A scene with a track for the subwoofer renders both: the subwoofer is there. On the projector that drives it, only
     * while its room output runs ([lined]): with the card pulled out the bass must be in the projector's own speaker. The
     * others leave the bass to that one, which plays the same scene.
     */
    private fun twoTracks(lined: Boolean): Boolean = subwoofer() && (lined || !subMine)

    /** Where this wall is, seen from the listening spot (degrees, 0 = the front wall): its sound comes from there. */
    private fun lineAz(s: SceneSnap?): Double = s?.cabin?.takeIf { it.pitch == 0 }?.let { Math.toDegrees(it.yaw.toDouble()) } ?: 0.0

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var track: AudioTrack? = null
        // With room speakers driven by this projector the scene sounds through them (room sound v2, RS4), from this
        // wall's side; else, or when they go, through the projector's own output as before.
        var line: io.github.bogdanr.polyorama.agent.audio.RoomAudio.Line? = null
        // What walks round the time machine has a line of its own in the room's speakers: it moves.
        var beast: io.github.bogdanr.polyorama.agent.audio.RoomAudio.Line? = null
        fun beastOff() { beast?.close(); beast = null }
        try {
            line = runCatching { AgentService.instance?.roomAudio?.openLine(lineAz(snap)) }.getOrNull()
            val minBytes = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            fun openTrack() = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minBytes, BLOCK * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (line == null) track = openTrack()
            var lineParked = false
            val beastBuf = FloatArray(BLOCK)
            val subBuf = FloatArray(BLOCK)
            val buf = FloatArray(BLOCK)
            val pcm = ShortArray(BLOCK)
            var synth: CemeterySynth? = null
            var ghosts: GhostAudio? = null
            // The time machine (plan time-machine v1): its own synth, on the same clock and track.
            var machine: io.github.bogdanr.polyorama.core.timemachine.TimeMachineSynth? = null
            // The Snow Globe (plan snow-globe v1, SG6): its own synth, on the same clock and track.
            var globe: io.github.bogdanr.polyorama.core.snowglobe.SnowGlobeSynth? = null
            // The Varmints (plan varmints v3): follows the picture on this wall, not the clock.
            var critters: io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSynth? = null
            var key = ""
            var last: SceneSnap? = null
            var pos = 0L
            var written = 0L
            var err = 0.0
            var busyNs = 0L
            var spanStart = System.nanoTime()
            var awake = awake()
            var awakeAt = 0
            track?.play()
            state = "playing"
            AgentLog.add(if (line != null) "scene: sound on (through the room's speakers)" else "scene: sound on (${track?.bufferSizeInFrames} frames buffered)")
            while (true) {
                val s = snap
                if (++awakeAt >= 10) { awakeAt = 0; awake = awake() } // every ~200 ms
                val playing = s != null && awake
                if (s != null) last = s
                val cur = last ?: break
                if (s != null && !awake && (critters?.silent ?: globe?.silent ?: machine?.silent ?: ghosts?.silent ?: synth?.silent ?: true)) {
                    // Standby: faded out; park the track (no CPU, the output may sleep) until the
                    // screen comes back, then resync to the show clock.
                    if (state != "standby") {
                        // Parked, the room output may close too: the line is given back and asked for again.
                        beastOff()
                        line?.let { it.close(); line = null; lineParked = true }
                        track?.let { it.pause(); it.flush(); written = it.playbackHeadPosition.toLong() }
                        state = "standby"; voices = 0; rms = 0.0; cpuPct = 0.0
                        AgentLog.add("scene: sound parked (screen off)")
                    }
                    Thread.sleep(200)
                    awakeAt = 9 // parked: look again next round
                    continue
                }
                if (state == "standby") {
                    if (s == null) {
                        synchronized(lock) { if (snap == null) { thread = null; state = "off"; return } }
                        continue
                    }
                    if (lineParked) {
                        lineParked = false
                        line = runCatching { AgentService.instance?.roomAudio?.openLine(lineAz(s)) }.getOrNull()
                        if (line == null && track == null) { track = openTrack(); written = 0 }
                    }
                    track?.play(); state = "playing"; key = ""
                    AgentLog.add("scene: sound back (screen on)")
                }
                val k = "${cur.def?.id}/${cur.seed}/${cur.t0Ms}/${cur.wall}/${cur.walls}"
                val isGhosts = cur.def?.id == "ghosts"
                // Where the first sample of this block will be heard, on the show timeline.
                val queued = line?.queued() ?: (written.toInt() - track!!.playbackHeadPosition).coerceAtLeast(0)
                latencyMs = queued * 1000.0 / RATE
                val target = showS(cur) + queued.toDouble() / RATE
                val isMachine = cur.def?.id == "timemachine"
                val isGlobe = cur.def?.id == "snowglobe"
                val isCritters = cur.def?.id == "varmints"
                if (k != key || (if (isCritters) critters == null else if (isGlobe) globe == null else if (isMachine) machine == null else if (isGhosts) ghosts == null else synth == null)) {
                    if (!isCritters) critters = null
                    if (isCritters) { critters = critters ?: io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSynth(RATE); globe = null; machine = null; ghosts = null; synth = null }
                    else if (isGlobe) { globe = globe ?: io.github.bogdanr.polyorama.core.snowglobe.SnowGlobeSynth(RATE); machine = null; ghosts = null; synth = null }
                    else if (isMachine) { machine = machine ?: io.github.bogdanr.polyorama.core.timemachine.TimeMachineSynth(RATE); ghosts = null; synth = null; globe = null }
                    else if (isGhosts) { ghosts = ghostAudio; synth = null; machine = null; globe = null }
                    else { synth = CemeterySynth(Cemetery.layout(cur.seed), cur.wall); ghosts = null; machine = null; globe = null }
                    key = k
                    pos = (target * RATE).roundToLong(); err = 0.0; resyncs++
                } else {
                    val e = target - pos.toDouble() / RATE
                    if (abs(e) > RESYNC_S) { pos = (target * RATE).roundToLong(); err = 0.0; resyncs++ }
                    else {
                        // Nudge, never jump: up to 4 samples a block (0.4 %, inaudible) while
                        // far off (the output waking from standby lags ~40 ms), then 1.
                        err += (e - err) * 0.05
                        val step = if (abs(err) > 0.002) 4 else 1
                        if (err > 0.5 / RATE) pos += step else if (err < -0.5 / RATE) pos -= step
                    }
                    errMs = e * 1000
                }
                val t0 = System.nanoTime()
                if (machine == null) beastOff()
                val g = ghosts
                val c = synth
                val tm = machine
                val sg = globe
                val vs = critters
                val sub = if (sg != null && twoTracks(line != null)) subBuf else null
                if (vs != null) {
                    // A picture that no longer moves (the menu over it) is silent.
                    val here = if (System.nanoTime() - VarmintsIo.voicesAt < 400_000_000L) VarmintsIo.voices else emptyList()
                    vs.render(buf, BLOCK, here, idx(cur, "sound"), playing && cur.surface == io.github.bogdanr.polyorama.core.room.Kind.WALL)
                    voices = vs.voices
                    rms = vs.rms(buf, BLOCK)
                } else if (sg != null) {
                    val tS = pos.toDouble() / RATE
                    sg.render(buf, BLOCK, pos, globeMix(cur, tS), playing && cur.surface == io.github.bogdanr.polyorama.core.room.Kind.WALL, sub)
                    voices = sg.voices
                    rms = sg.rms(buf, BLOCK)
                } else if (tm != null) {
                    val def = cur.def!!
                    val trip = io.github.bogdanr.polyorama.core.timemachine.TimeMachine.trip(def, cur.params, cur.t0Ms, cur.pace)
                    if (playing) TimeMachineVoice.feed(tm, cur, trip, pos.toDouble() / RATE, RATE)
                    if (line == null) beastOff() else if (beast == null) beast = runCatching { AgentService.instance?.roomAudio?.openLine(0.0) }.getOrNull()
                    tm.render(buf, BLOCK, pos, trip, cur.t0Ms, java.util.Calendar.getInstance().get(java.util.Calendar.YEAR), cur.seed,
                        cur.x0 + cur.span / 2, cur.total,
                        // the walls carry the sound; a ceiling or a floor (its own world, not the walls' strip) would place it wrong
                        if (cur.surface == io.github.bogdanr.polyorama.core.room.Kind.WALL) io.github.bogdanr.polyorama.core.timemachine.TimeMachineSynth.LEVEL else 0.0, playing,
                        // how much this wall faces the way ahead: what flies through the room passes the front walls first
                        cur.cabin?.takeIf { it.pitch == 0 }?.let { kotlin.math.cos(it.yaw) } ?: 0.0,
                        lineAz(cur), if (beast != null) beastBuf else null,
                        io.github.bogdanr.polyorama.core.timemachine.TimeMachine.did(cur.pace), sub = subwoofer())
                    beast?.let { b -> b.az = tm.beastAz; if (!b.write(beastBuf, BLOCK)) beastOff() }
                    voices = tm.voiceCount
                    rms = tm.rms(buf, BLOCK)
                } else if (g != null) {
                    val style = idx(cur, "style")
                    if (g.bankStyle != style) buildVoices(g, style)
                    g.render(buf, BLOCK, pos, cur.seed, style, idx(cur, "sound"), idx(cur, "passes"),
                        cur.wall, cur.walls, playing)
                    voices = g.voices
                    rms = g.rms(buf, BLOCK)
                } else if (c != null) {
                    val tS = pos.toDouble() / RATE
                    val m = CemeterySound.mix(Cemetery.layout(cur.seed), idx(cur, "sound"), idx(cur, "haunting"), idx(cur, "wind"),
                        true, cur.wall, cur.walls, tS)
                    val lantern = cur.def!!.option(cur.params, "lantern") == "on"
                    c.render(buf, BLOCK, pos, m, lantern, playing)
                    // The crossing ghosts wail with Fantome's voices, in the style the seed carries.
                    val style = if (Cemetery.scary(cur.seed)) GhostSynth.SCARY else GhostSynth.CUTE
                    val haunt = idx(cur, "haunting")
                    var ghostVoices = 0
                    if (haunt > 0 && playing) {
                        if (ghostAudio.bankStyle != style) buildVoices(ghostAudio, style)
                        val v0 = GhostSound.cemeteryVoices(cur.seed, haunt, tS, cur.wall, cur.walls)
                        if (v0.isNotEmpty()) {
                            val v1 = GhostSound.cemeteryVoices(cur.seed, haunt, tS + BLOCK.toDouble() / RATE, cur.wall, cur.walls)
                            ghostVoices = ghostAudio.add(buf, BLOCK, pos, style, idx(cur, "sound"), v0, v1)
                        }
                    }
                    voices = c.voices + ghostVoices
                    rms = c.rms(buf, BLOCK)
                }
                busyNs += System.nanoTime() - t0
                line?.let { l ->
                    l.az = lineAz(cur)
                    if (!l.write(buf, BLOCK, sub)) {
                        // The room output went (the card, or the speakers' setup): our own from here on.
                        l.close(); line = null
                        track = openTrack().also { it.play() }; written = 0; key = ""
                        AgentLog.add("scene: sound back on the projector's own output")
                    }
                }
                val out = track
                if (line == null && out != null) {
                    for (i in 0 until BLOCK) pcm[i] = (buf[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    // Blocking write: paces this loop at the output's rate.
                    val n = out.write(pcm, 0, BLOCK)
                    if (n < 0) throw IllegalStateException("AudioTrack.write $n")
                    written += n
                }
                pos += BLOCK
                val now = System.nanoTime()
                if (now - spanStart >= 2_000_000_000L) {
                    cpuPct = busyNs * 100.0 / (now - spanStart)
                    underruns = track?.underrunCount ?: line?.late ?: 0
                    busyNs = 0; spanStart = now
                }
                if (!playing && (critters?.silent ?: globe?.silent ?: machine?.silent ?: ghosts?.silent ?: synth?.silent ?: true)) {
                    synchronized(lock) {
                        if (snap == null) { thread = null; state = "off"; return }
                    }
                }
            }
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
            AgentLog.add("scene: sound failed: $error")
            state = "error"
            synchronized(lock) { thread = null }
        } finally {
            beastOff()
            line?.close()
            track?.runCatching { pause(); flush(); release() }
            if (state != "error") AgentLog.add("scene: sound off")
        }
    }
}
