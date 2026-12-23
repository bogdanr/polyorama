package io.github.bogdanr.polyorama.agent.vms

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Process
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.vms.BassPicture
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPicture
import io.github.bogdanr.polyorama.agent.scene.vms.VmsFeed
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.DrumVoice
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsLink
import io.github.bogdanr.polyorama.core.vms.VmsSocket
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import io.github.bogdanr.polyorama.core.vms.VmsAutosave
import io.github.bogdanr.polyorama.core.vms.VmsSession
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.synth.Synth
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress

/**
 * VMS-1 on this wall (plan VMS-1 v1): the instrument ([VmsInstrument]: drums, bass, their beat and the cursor)
 * over this wall's sound engine. The picture asks for a frame; that keeps the engine awake, and it is let go a few
 * seconds after the last frame, so leaving the scene needs no goodbye.
 *
 * The walls of a room are one instrument ([VmsLink], UDP [VmsLink.PORT]): each runs it, one is heard (the one with
 * the best sound output: a USB sound card, then a Bluetooth speaker, then its own loudspeaker), the others keep their
 * engines silent and show their own pictures of it. A phone joins the same way, as a control surface ([join]).
 *
 * The remote's arrows and OK and a MIDI keyboard's notes go to the instrument while it is up, on whichever wall
 * they arrive: the link takes them to the wall that is heard and to all the others.
 *
 * What is made is kept as songs (pad layout plan VP3, [VmsSongsHost]: `files/vms/songs/`): the song that played last
 * is read when the instrument first starts, and the wall that is heard writes the one that plays a couple of seconds
 * after it last changed ([VmsAutosave]) and when it stops. Every wall has every song (they are copied between the
 * walls), so whichever wall is heard next time starts from it. A wall whose songs cannot be opened keeps the one
 * session file there was before (`files/vms/session.json`, SMC-PAD plan PD3).
 *
 * In a room with speakers (the 5.1 card, [io.github.bogdanr.polyorama.agent.audio.RoomAudio]) each machine sounds
 * where its Where and How wide say ([placeSound]): the wall that is heard takes the machines' sounds apart and hands each
 * to the room's mix.
 */
object VmsHost : VmsFeed {
    /** The engine is let go this long after the last frame was asked for. */
    private const val IDLE_MS = 3000L
    /** How often the pattern's next steps are sent to the engine. */
    private const val PUMP_MS = 15L
    /** How often the other walls' addresses are looked up. */
    private const val PEERS_MS = 2000L
    /** How long another wall has to say whether it runs the instrument ([elsewhere]). */
    private const val ELSEWHERE_MS = 1200

    private val port = object : SynthPort {
        override fun send(wire: String) { AgentService.instance?.roomAudio?.teeEvent(); Synth.send(wire) }
        override fun sendAt(atMs: Long, wire: String) { Synth.sendAt(atMs, wire) }
        override fun nowMs() = Synth.nowMs()
        override fun heardMs() = Synth.msAtNanoTime(System.nanoTime()).takeIf { it >= 0 } ?: Synth.nowMs()
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray) = Synth.tapsRead(stage, dst, frames, end)
        override fun tapsSelect(bus: Int) { Synth.tapsSelect(bus) }
        override val sampleRate get() = Synth.stats().sampleRate
        override fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopEnd: Int) = Synth.loadSample(pcm, frames, channels, rate, 0, loopEnd)
        override fun unloadSample(preset: Int) { Synth.unloadSample(preset) }
    }
    @Volatile override var vms = VmsInstrument(port)
        private set

    private var ctx: Context? = null
    private val lock = Any()
    @Volatile private var running = false
    @Volatile private var lastFrame = 0L
    private var socket: VmsSocket? = null
    @Volatile private var link: VmsLink? = null
    @Volatile private var peers: List<SocketAddress> = emptyList()
    private var peersAt = 0L
    /** While a test frame is taken: the place its picture is drawn for, whatever the wall's own is. */
    @Volatile private var demoPlace: Pair<Int, Int>? = null
    @Volatile private var testing = false
    /**
     * Whether the room is in VMS-1, as this wall's launcher sees it ([live]); null = nobody has said. While it is,
     * the instrument goes on whatever covers its picture (the menu over it); when it is not, a picture of it (the
     * menu's preview on the other walls) is a still one and makes no sound.
     */
    @Volatile private var live: Boolean? = null
    /** The session file has been read into the instrument (once per run of the agent). */
    @Volatile private var loaded = false
    private val saver = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vms-save").apply { isDaemon = true } }
    private val autosave = VmsAutosave({ text -> val v = vms; saver.execute { if (v.songs != null) v.songWrite(text) else writeSession(text) } })
    /**
     * This wall is the one heard, or plays alone ([VmsInstrument.heard]): it reads and writes the songs. Kept as it was
     * when the instrument stops, so what is still to be written then is written by the wall that was heard only.
     */
    @Volatile private var heardHere = true
    /** The picture the instrument is opened as alone (the Sampler's pads), or null: all of VMS-1. */
    @Volatile private var door: VmsView? = null

    private fun sessionFile(): java.io.File? = ctx?.let { java.io.File(java.io.File(it.filesDir, "vms"), "session.json") }

    /**
     * At the instrument's first start: the song that played last becomes what [v] holds (on a freshly started engine:
     * what changed is sent to it, nothing is struck). With no songs on this wall, its one session file, as before.
     */
    private fun openSongs(v: VmsInstrument) {
        val s = ctx?.let { VmsSongsHost.open(it) }
        if (s == null) { loadSession(v); return }
        v.songs = s
        v.heard = { heardHere }
        if (v.songOpen()) AgentLog.add("vms: \"${v.songName(v.songPlace)}\" (place ${v.songPlace + 1}, ${v.clock.bpm.toInt()} bpm)")
        else AgentLog.add("vms: the song that played last cannot be read; nothing is written until a song is loaded")
        autosave.loaded(v)
    }

    /** Reads the saved session into [v]: what a wall with no songs does. */
    private fun loadSession(v: VmsInstrument) {
        val f = sessionFile() ?: return
        try {
            if (f.isFile && VmsSession.load(v, f.readText())) AgentLog.add("vms: session loaded (${f.length()} bytes)")
            else if (f.isFile) AgentLog.add("vms: ${f.name} could not be read; a new session")
        } catch (e: Exception) { AgentLog.add("vms: session not loaded: ${e.message}") }
        autosave.loaded(v)
    }

    private fun writeSession(text: String) {
        val f = sessionFile() ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) { android.util.Log.w("vms", "session not saved: ${e.message}") }
    }

    /** The launcher, on every change of what the room runs: [on] = VMS-1 is what runs. Leaving it stops the sound at once. */
    fun live(on: Boolean, sampler: Boolean = false) {
        val was = live
        live = on
        // (the Sampler is this instrument with its pads alone; VMS-1 is all of it)
        door = if (on && sampler) VmsView.PADS else null
        // (not under a test frame, which is of the whole instrument: [demoEnd] puts the door back)
        if (!testing && vms.only != door) vms.alone(door)
        if (!on && was != false) stop()
    }

    private val words = mapOf("Bass" to R.string.vms_bass, "Source" to R.string.vms_source, "Filter" to R.string.vms_filter,
        "Saw" to R.string.vms_saw, "Square" to R.string.vms_square, "Sub" to R.string.vms_sub, "Before" to R.string.vms_before,
        "After" to R.string.vms_after, "Key held" to R.string.vms_key_held, "Wave" to R.string.vms_wave, "Octave" to R.string.vms_octave,
        "Glide" to R.string.vms_glide, "Attack" to R.string.vms_attack, "Decay" to R.string.vms_decay, "Sustain" to R.string.vms_sustain,
        "Release" to R.string.vms_release, "Cutoff" to R.string.vms_cutoff, "Resonance" to R.string.vms_resonance,
        "Envelope" to R.string.vms_envelope, "Drive" to R.string.vms_drive, "Env amount" to R.string.vms_env_amount,
        "Drums" to R.string.vms_drums, "Voice" to R.string.vms_voice, "Pattern" to R.string.vms_pattern, "Tempo" to R.string.vms_tempo,
        "Tune" to R.string.vms_tune, "Tone" to R.string.vms_tone, "Level" to R.string.vms_level, "Kick" to R.string.vms_kick,
        "Snare" to R.string.vms_snare, "Hat" to R.string.vms_hat, "Open hat" to R.string.vms_open_hat, "Low tom" to R.string.vms_low_tom,
        "High tom" to R.string.vms_high_tom, "Clap" to R.string.vms_clap, "Perc" to R.string.vms_perc, "Accent" to R.string.vms_accent,
        BassPicture.HINT_PLAYING to R.string.vms_hint_record_playing, BassPicture.HINT_STOPPED to R.string.vms_hint_record_stopped,
            "Swing" to R.string.vms_swing, VmsPicture.HINT_SLOT_PLAYING to R.string.vms_hint_slot_playing,
            VmsPicture.HINT_SLOT_STOPPED to R.string.vms_hint_slot_stopped, VmsPicture.HINT_SLOT_EMPTY to R.string.vms_hint_slot_empty,
        "Sampler" to R.string.scene_sampler, "Pads" to R.string.vms_pads, "Tape" to R.string.vms_tape, "My sounds" to R.string.vms_my_sounds,
        // pad layout plan VP3 and VP6: the Mix and the Songs
        "Mute" to R.string.vms_mute, "Master" to R.string.vms_master, "Sine" to R.string.vms_sine, "Hiss" to R.string.vms_hiss, "Pitch falls" to R.string.vms_pitch_falls,
        "Only the top" to R.string.vms_only_top, "A recording" to R.string.vms_recording,
        "Mix" to R.string.vms_mix, "Songs" to R.string.pad_v_songs, "Song" to R.string.vms_song, "Volume" to R.string.pad_v_volume,
        "Where" to R.string.pad_v_where, "How wide" to R.string.pad_v_width, "full" to R.string.vms_mix_full, "solo" to R.string.vms_mix_solo,
        "front" to R.string.vms_mix_front, "behind" to R.string.vms_mix_behind, "left" to R.string.vms_mix_left, "right" to R.string.vms_mix_right, "front left" to R.string.vms_mix_front_left, "front right" to R.string.vms_mix_front_right, "behind left" to R.string.vms_mix_behind_left, "behind right" to R.string.vms_mix_behind_right, "middle" to R.string.vms_mix_middle, "one spot" to R.string.vms_mix_spot, "all around" to R.string.vms_mix_around)

    fun attach(c: Context) { ctx = c.applicationContext; VmsFeed.current = this; VmsSongsHost.warm(c.applicationContext) }

    /** (A value the engine words itself, "90° left" on the pad's strip, has its last word put into the wall's language.) */
    override fun word(english: String): String = words[english]?.let { id -> ctx?.getString(id) } ?: when {
        english.endsWith(" left") -> english.dropLast(4) + word("left")
        english.endsWith(" right") -> english.dropLast(5) + word("right")
        else -> english
    }

    // ---- what the pictures are told each frame (pad layout plan VP3, VP4, VP6) --------------------------

    private var hintsFor = -1
    private var hintsNow: io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHints? = null

    /**
     * The handles the knobs of the pad that plays the instrument turn, in both knob banks, for the numbered rings
     * beside them. From what the instrument says of the pad ([VmsInstrument.padMode]), so every wall shows them,
     * whichever wall the pad is on.
     */
    override fun hints(): io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHints? {
        val v = vms
        val mode = v.padMode
        if (!running || mode < 0) return null
        val key = mode * 8 + v.padPage
        if (key != hintsFor) {
            hintsFor = key
            hintsNow = io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHints(v.padPage,
                io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.handles(mode, 0), io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.handles(mode, 1))
        }
        return hintsNow
    }

    private var roomOf: List<Double>? = null
    private var roomNow: io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom? = null

    /** The speakers the instrument is heard through ([speakerAngles]), as the Mix draws the room; null with fewer than two. */
    override fun room(): io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom? {
        val a = speakerAngles
        if (a !== roomOf) { roomOf = a; roomNow = if (a.size >= 2) io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom(a.map { it.toFloat() }, subwoofer) else null }
        return roomNow
    }

    /**
     * The songs as the Songs picture asks for them: the page the pad's pads are on while the pad is in Songs (else the
     * page of the song that plays), and each place's song with what it is doing. A tile is made anew only when its
     * song or its state changed: this is asked sixteen times a frame.
     */
    private val tiles = object : io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTiles {
        private val songOf = arrayOfNulls<io.github.bogdanr.polyorama.core.vms.VmsSongs.Song>(io.github.bogdanr.polyorama.core.vms.VmsSongs.PLACES)
        private val stateOf = IntArray(io.github.bogdanr.polyorama.core.vms.VmsSongs.PLACES)
        private val tileOf = arrayOfNulls<io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile>(io.github.bogdanr.polyorama.core.vms.VmsSongs.PLACES)
        override val page: Int get() {
            val v = vms
            return if (v.padMode == io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.Mode.SONGS.ordinal) v.padBank.coerceIn(0, 1) else (v.songPlace / 16).coerceIn(0, 1)
        }
        override fun tile(place: Int): io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile? {
            if (place !in songOf.indices) return null
            val v = vms
            val s = v.songs?.at(place) ?: return null
            // (the engine's SONG_FULL, SONG_PLAYING and SONG_QUEUED are the tile's FULL, PLAYING and QUEUED)
            val state = v.songState(place)
            if (songOf[place] !== s || stateOf[place] != state) {
                songOf[place] = s; stateOf[place] = state
                tileOf[place] = io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile(s.name, s.colour, s.tempo, s.locked, state)
            }
            return tileOf[place]
        }
    }

    override fun songs(): io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTiles? = if (vms.songs != null) tiles else null

    private val strings = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** A surface's string key (`pad_v_drums`, `vms_cutoff`) in the wall's language; the key itself when there is none. */
    override fun string(key: String): String {
        if (key.isEmpty()) return ""
        val c = ctx ?: return key
        return strings.getOrPut(key) { c.resources.getIdentifier(key, "string", c.packageName).takeIf { it != 0 }?.let { c.getString(it) } ?: key }
    }

    /** A lesson, its offer or a tip, drawn in the picture's band (SMC-PAD plan PD8). */
    override fun lesson(): io.github.bogdanr.polyorama.core.tutorial.TutorialState.View? =
        try { AgentService.instance?.tutorialOrNull?.sceneView() } catch (e: Exception) { null }

    /**
     * The SMC-PAD (any pad with a surface) playing VMS-1 on this wall, for the picture's pad HUD (SMC-PAD plan PD4). The
     * hub keeps the views, built off the MIDI input's lock at most every 40 ms (sooner after a hit), so this is read
     * each frame and never holds the input up.
     */
    override fun pad(): io.github.bogdanr.polyorama.core.midi.SurfaceView? =
        try { AgentService.instance?.midi?.surfaceFor(io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.ID, hud = true) } catch (e: Exception) { null }

    /** True while the picture is up: the remote's arrows and a keyboard's notes belong to the instrument. */
    val active: Boolean get() = running
    /** True while this wall draws the instrument's picture (a frame in the last second and a half): its pad HUD is on show. */
    val drawing: Boolean get() = running && SystemClock.elapsedRealtime() - lastFrame < 1500

    private var tidied = false
    private fun start() = synchronized(lock) {
        if (running) return@synchronized
        Synth.acquire(Synth.Config(defaultSynths = false))
        // a new instrument for the started synth (its rate is known now), with everything made so far
        val old = vms
        vms = VmsInstrument(port).also { it.adopt(old); it.init(); if (!loaded) { loaded = true; openSongs(it) } }
        // (the sampler's kit: read once, then carried from instrument to instrument; a fresh engine gets its samples in init)
        ctx?.let { c -> try { val s = SamplerHost.open(c); if (vms.sampler.store == null) vms.sampler.open(s) } catch (t: Throwable) { android.util.Log.e("vms", "sampler", t) } }
        if (!tidied) { tidied = true; val v = vms; Thread({ try { val gone = v.tidy(); if (gone.isNotEmpty()) io.github.bogdanr.polyorama.agent.AgentLog.add("vms: kits no song plays went: ${gone.joinToString(", ")}") } catch (t: Throwable) { android.util.Log.e("vms", "tidy", t) } }, "vms-tidy").apply { isDaemon = true; start() } }
        connect()
        VmsSongsHost.started()
        running = true
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) } catch (e: Throwable) { /* then at the usual priority */ }
            while (running) {
                try { if (heardHere && speakerAngles.isNotEmpty() && placed != Synth.redirectedToRoom) placeSound(); placeStems() } catch (t: Throwable) { android.util.Log.e("vms", "place", t) }
                try { vms.pump() } catch (t: Throwable) { android.util.Log.e("vms", "pump", t) }
                // the sampler's microphone: open only while its pads or its tape machine are on show on the wall that is heard
                try { if (vms.sampler.mic == null) vms.sampler.mic = SamplerRec; SamplerRec.tick(heardHere && !testing && (vms.view == VmsView.PADS || vms.view == VmsView.TAPE)) } catch (t: Throwable) { android.util.Log.e("vms", "mic", t) }
                try { greet(); link?.tick() } catch (t: Throwable) { android.util.Log.e("vms", "link", t) }
                try { if (!testing) autosave.tick(vms) } catch (t: Throwable) { android.util.Log.e("vms", "save", t) }
                try { if (!testing) VmsSongsHost.tick(heardWall(), walls) } catch (t: Throwable) { android.util.Log.e("vms", "songs", t) }
                if (live != true && SystemClock.elapsedRealtime() - lastFrame > IDLE_MS) { stop(); break }
                try { Thread.sleep(PUMP_MS) } catch (e: InterruptedException) { break }
            }
        }, "vms-host").apply { isDaemon = true; start() }
    }

    private fun stop() = synchronized(lock) {
        if (!running) return@synchronized
        running = false
        try { if (!testing) autosave.tick(vms, force = true) } catch (t: Throwable) { android.util.Log.e("vms", "save", t) }
        try { VmsSongsHost.stopped(heardWall()) } catch (t: Throwable) { android.util.Log.e("vms", "songs", t) }
        unplaceSound()
        try { SamplerRec.tick(false) } catch (t: Throwable) { android.util.Log.e("vms", "mic", t) }
        vms.leave()
        link?.vms = null; link = null
        socket?.close(); socket = null
        Synth.muteOutputForDiagnostics(false)
        Synth.tapsSelect(-1)
        Synth.release()
    }

    // ---- the room's walls as one instrument ------------------------------------------------------

    /** Joins the room's link. Without it (no cluster yet, the port taken) this wall plays by itself, as before. */
    private fun connect() {
        val svc = AgentService.instance ?: return
        try {
            val sock = VmsSocket(VmsLink.PORT) { from, data, n -> link?.receive(from, data, n) }
            val unit = svc.store.unitId
            val l = VmsLink(unit.hashCode().let { if (it == 0) 1 else it }, VmsLink.key(svc.store.identity.secret.toByteArray()), { rank }, port, sock::send, { peers }, player = { player })
            l.onRole = { r ->
                // only the host is heard; a wall still looking for one keeps quiet too
                heardHere = r == VmsLink.Role.HOST
                Synth.muteOutputForDiagnostics(r != VmsLink.Role.HOST)
                AgentLog.add("vms: this wall is ${r.name.lowercase()} (host ${l.hostAddr ?: "here"}; own output ${OUTPUTS[rank.coerceIn(0, VmsLink.BEST)]}${if (player) ", played here" else ""})")
            }
            Synth.muteOutputForDiagnostics(true)
            heardHere = false
            rank = outputRank(); player = playedHere()
            l.vms = vms
            peersAt = 0
            socket = sock; link = l
        } catch (e: Exception) {
            AgentLog.add("vms: no link, this wall plays alone: ${e.message}")
            heardHere = true
            Synth.muteOutputForDiagnostics(false)
        }
    }

    /** Now and then: where the other walls of this room are. */
    private fun greet() {
        val t = SystemClock.elapsedRealtime()
        // (a wall that plays alone, with no link, still looks: the room's speakers and the songs are its own business)
        if (t - peersAt < PEERS_MS) return
        peersAt = t
        rank = outputRank()       // a card plugged in or a speaker switched on since: the link moves the sound there
        player = playedHere()     // a pad or a keyboard here: the sound comes here (VmsLink.claim)
        val svc = AgentService.instance ?: return
        val room = svc.room.myRoom()
        val others = svc.store.others().filter { it.room == room }
        peers = others.mapNotNull { m ->
            val host = svc.store.addrOf(m.unitId)?.substringBefore(':')?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            try { InetSocketAddress(InetAddress.getByName(host), VmsLink.PORT) } catch (e: Exception) { null }
        }
        walls = others.filter { svc.store.online(it.unitId) }.mapNotNull { svc.store.addrOf(it.unitId) }
        heardUnit = when (link?.role) {
            null, VmsLink.Role.HOST -> svc.store.unitId
            VmsLink.Role.MIRROR -> link?.hostId?.let { id -> others.firstOrNull { linkId(it.unitId) == id }?.unitId }
            VmsLink.Role.SEEKING -> null
        }
        val heard = heardUnit
        // (before the angles: whoever draws the room makes it anew when those are another list)
        subwoofer = heard != null && svc.roomAudio.setup(room)?.speakers?.any { it.on && it.ch.isLfe && it.feed?.unit == heard } == true
        speakerAngles = (if (heard == null) null else svc.roomAudio.setup(room)?.speakers?.filter { it.on && !it.ch.isLfe && it.feed?.unit == heard }?.map { it.az })
            ?.takeIf { it.size >= 2 } ?: emptyList()
        placeSound()
    }

    /** This wall's number in the link: what [VmsLink.hostId] is of the wall that is heard. */
    private fun linkId(unit: String) = unit.hashCode().let { if (it == 0) 1 else it }

    /** The room's other walls that answer, by their HTTP address. */
    @Volatile private var walls: List<String> = emptyList()
    /** The unit that is heard, as last looked up ([greet]); null while the walls have not settled it. */
    @Volatile private var heardUnit: String? = null

    /** The HTTP address of the wall that is heard, when it is another one; null when it is this wall, or not settled. */
    private fun heardWall(): String? {
        val svc = AgentService.instance ?: return null
        val unit = heardUnit?.takeIf { it != svc.store.unitId } ?: return null
        return svc.store.addrOf(unit)
    }

    /** The room's other walls that answer (HTTP addresses), whether or not VMS-1 runs: for the songs' copying. */
    fun walls(c: Context): List<String> {
        val svc = AgentService.instance ?: return emptyList()
        val room = svc.room.myRoom()
        return svc.store.others().filter { it.room == room && svc.store.online(it.unitId) }.mapNotNull { svc.store.addrOf(it.unitId) }
    }

    /**
     * Where VMS-1 is heard, for whoever wants something done to the song that plays: "" = on this wall (it is the one
     * heard, or plays alone), an HTTP address = on that wall, null = it runs nowhere in the room (or the walls have not
     * yet settled who is heard). A wall that does not run it asks the room's others ([elsewhere]), which may take a
     * second: not for a thread that draws.
     */
    fun heardAt(): String? {
        val svc = AgentService.instance ?: return null
        val j = join().toMap()
        if (j["running"] != true) return null
        val host = j["host"] as? String ?: return null
        if (host.isEmpty()) return ""
        return svc.store.others().mapNotNull { svc.store.addrOf(it.unitId) }.firstOrNull { it.substringBefore(':') == host } ?: "$host:${AgentService.PORT}"
    }

    // ---- the room's speakers (pad layout plan VP6) ---------------------------------------------------

    /**
     * The speakers the instrument is heard through, by angle (degrees: 0 = the front's centre, positive = to the
     * right): the full-range speakers of the room's setup that the wall that is heard feeds. Empty when it plays through
     * its own output, where there is nothing to place a sound between. Looked up every [PEERS_MS] ([greet]).
     */
    @Volatile var speakerAngles: List<Double> = emptyList()
        private set
    /** There is a subwoofer beside them. */
    @Volatile private var subwoofer = false

    /** How many speakers a machine's sound can be placed between: 1 = none to choose from ([VmsSurfaceTarget]'s knobs). */
    fun speakers(): Int = if (running) speakerAngles.size.coerceAtLeast(1) else 1

    /** A machine's sound as the synth makes it: its bus, after its effects and its volume. */
    private class Stem(val bus: Int, val machine: VmsMachine) { var where = -1.0; var width = -1.0 }
    private val stems = arrayOf(Stem(DrumVoice.BUS, VmsMachine.DRUMS), Stem(DrumVoice.FOCUS_BUS, VmsMachine.DRUMS),
        Stem(io.github.bogdanr.polyorama.core.vms.BassVoice.BUS, VmsMachine.BASS), Stem(io.github.bogdanr.polyorama.core.sampler.SamplerVoice.BUS, VmsMachine.SAMPLER))
    /** A placed machine is as loud as it was through the front pair, where the same sound came from two speakers. */
    private const val STEM_GAIN = 1.41
    @Volatile private var placing: io.github.bogdanr.polyorama.core.audio.Placing? = null

    /** Each machine's sound goes where its Where says, as wide as its How wide: told to the room's output when they change. */
    private fun placeStems() {
        val p = placing ?: return
        val room = AgentService.instance?.roomAudio ?: return
        val v = vms
        for (s in stems) {
            val where = v.where(s.machine); val width = v.width(s.machine)
            if (where == s.where && width == s.width) continue
            s.where = where; s.width = width
            room.placeStem(this, s.bus, p.gains(p.azOf(where), width, STEM_GAIN, FloatArray(6)))
        }
    }
    @Volatile private var placed = false

    /**
     * Now and then ([greet]): while this wall is the one heard and feeds the room's speakers, the machines' sounds are
     * taken out of the synth's own mix and placed in the room one by one ([placeStems]); when it is no longer, they go
     * back. Said again while it holds: the Experimental synth uses the same way out and closes it when it leaves.
     */
    private fun placeSound() {
        val svc = AgentService.instance ?: return
        // (only while the room's output runs and takes the synth's sound: with its card gone, the sound stays on the wall's own output)
        val want = running && heardHere && !testing && speakerAngles.isNotEmpty() && heardUnit == svc.store.unitId && Synth.redirectedToRoom
        if (!want) { unplaceSound(); return }
        val p = svc.roomAudio.placing()
        if (p.mains != placing?.mains) { for (s in stems) s.where = -1.0; placing = p }
        if (!placed) { for (s in stems) s.where = -1.0; AgentLog.add("vms: each machine has its place between ${speakerAngles.size} speakers") }
        placed = true
        svc.roomAudio.takeStems(this)
        placeStems()
    }

    private fun unplaceSound() {
        if (!placed) return
        placed = false
        placing = null
        AgentService.instance?.roomAudio?.leaveStems(this)
    }

    /**
     * How good this wall's sound output is, which decides the wall of the room that is heard: a USB sound card 3, a
     * Bluetooth speaker 2, then the wall's own loudspeaker: the HY450's 1 (the louder one, and tens of milliseconds
     * late where the HY300's is over half a second), the HY300's 0.
     */
    private fun outputRank(): Int = try {
        val outs = ctx?.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        when {
            outs.any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> 3
            outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } -> 2
            // the HY450's own (H726, RK3566); a HY300 Pro+ has the HY450's projector class on the H713, whose output is
            // the HY300's: half a second late (p9 was heard on 2026-12-04 while the HY450s kept quiet)
            io.github.bogdanr.polyorama.agent.Sys.HY450 && !io.github.bogdanr.polyorama.agent.Sys.H713 -> 1
            else -> 0
        }
    } catch (e: Exception) { 0 }
    @Volatile private var rank = 0
    @Volatile private var player = false

    /** A MIDI pad or keyboard is connected to this wall: whoever plays VMS-1 plays it here. */
    private fun playedHere(): Boolean = try {
        AgentService.instance?.midi?.devices()?.any { it.connected } == true
    } catch (e: Exception) { false }
    private val OUTPUTS = arrayOf("loudspeaker", "loudspeaker (HY450)", "bluetooth speaker", "sound card")

    /**
     * A phone asks to play the room's instrument (`POST /api/vms/join`, with its token). It is told whether VMS-1 is
     * up on this wall (`running`), where the wall that is heard is (`host`: its address, empty = this very wall; null
     * while the walls have not settled who it is: ask again), the link's port and its key. With those the phone
     * speaks to the host directly. `members` and `relayed` are for whoever looks into a link that misbehaves: how many
     * devices this wall, as host, sends to, and how many of their actions it has done.
     *
     * A wall that does not run it itself answers for the room ([elsewhere]), unless it is another wall that asks
     * ([ask] false: `here=1`), so the question goes one wall far and no further.
     */
    fun join(ask: Boolean = true): Array<Pair<String, Any?>> {
        val l = link
        if (!running || l == null) return (if (ask) elsewhere() else null) ?: arrayOf("running" to false)
        val host = when (l.role) {
            VmsLink.Role.HOST -> ""
            VmsLink.Role.MIRROR -> (l.hostAddr as? InetSocketAddress)?.address?.hostAddress
            VmsLink.Role.SEEKING -> null
        }
        val svc = AgentService.instance ?: return arrayOf("running" to false)
        return arrayOf("running" to true, "host" to host, "port" to VmsLink.PORT, "role" to l.role.name.lowercase(), "output" to OUTPUTS[rank.coerceIn(0, VmsLink.BEST)],
            "members" to l.members, "relayed" to l.relayed, "speakers" to speakerAngles, "sub" to subwoofer,
            "key" to VmsLink.key(svc.store.identity.secret.toByteArray()).joinToString("") { "%02x".format(it) })
    }

    /** The wall of this room that last said it runs VMS-1: the first to be asked. */
    @Volatile private var playsAt: String? = null

    /**
     * VMS-1 as the room's other walls run it, for a wall that does not: one whose lamp is off draws no picture, so
     * its engine and its link never start, and a phone paired with it was told `running: false` for as long as it
     * asked (it stayed silent and what was done on it reached no wall). The first wall that runs it answers; its
     * "this very wall" is that wall's address here. Null = none does.
     */
    private fun elsewhere(): Array<Pair<String, Any?>>? {
        val svc = AgentService.instance ?: return null
        val room = svc.room.myRoom()
        val walls = svc.store.others().filter { it.room == room && svc.store.online(it.unitId) }.mapNotNull { svc.store.addrOf(it.unitId) }
        for (addr in walls.sortedBy { it != playsAt }) {
            val res = Peers.request(addr, "POST", "/api/vms/join?here=1", ELSEWHERE_MS, ByteArray(0))
            if (!res.ok) continue
            val j = try { org.json.JSONObject(res.text) } catch (e: Exception) { continue }
            if (!j.optBoolean("running")) continue
            if (addr != playsAt) AgentLog.add("vms: not up on this wall; a phone is sent to the room's instrument at ${addr.substringBefore(':')}")
            playsAt = addr
            val host: String? = if (j.isNull("host")) null else j.optString("host").ifEmpty { addr.substringBefore(':') }
            return arrayOf("running" to true, "host" to host, "port" to j.optInt("port", VmsLink.PORT), "role" to "away", "output" to j.optString("output"),
                "members" to j.optInt("members"), "relayed" to j.optInt("relayed"), "speakers" to j.optJSONArray("speakers").let { a -> List(a?.length() ?: 0) { a!!.optDouble(it) } }, "sub" to j.optBoolean("sub"),
                "key" to VmsLink.key(svc.store.identity.secret.toByteArray()).joinToString("") { "%02x".format(it) })
        }
        playsAt = null
        return null
    }

    override fun place(role: io.github.bogdanr.polyorama.core.vms.VmsRole, born: Boolean) {
        val d = demoRole; val p = demoPlace
        if (d != null) vms.place(d, true) else if (p != null) vms.place(p.first, p.second) else {
            if (role != vms.role) AgentLog.add("vms: this wall is ${role.name.lowercase()} in the room")
            vms.place(role, born)
        }
    }

    override fun forcedRole(): io.github.bogdanr.polyorama.core.vms.VmsRole? = demoRole
    @Volatile private var demoRole: io.github.bogdanr.polyorama.core.vms.VmsRole? = null

    /** The room's walls by importance, unless the room says "row" (`vms_walls`, the way back to the reading order). Asked a few times a second at most. */
    override fun byRole(): Boolean {
        val t = SystemClock.elapsedRealtime()
        if (t - byRoleAt > 500) { byRoleAt = t; byRoleNow = try { AgentService.instance?.settings?.effective("vms_walls") != "row" } catch (e: Exception) { true } }
        return byRoleNow
    }
    @Volatile private var byRoleAt = 0L
    @Volatile private var byRoleNow = true

    override fun place(index: Int, count: Int) { val p = demoPlace; if (p != null) vms.place(p.first, p.second) else vms.place(index, count) }

    override fun frame(): VmsMoment {
        lastFrame = SystemClock.elapsedRealtime()
        if (!running && (live != false || testing)) start()
        return if (running) vms.step() else vms.let { VmsMoment(it.bass.moment(), it.drums.moment(), -1.0) }
    }

    /**
     * A gamepad's red circle while the sampler's pads are on show (plan sampler v1): held, it records onto the
     * cursor's pad if that is empty; let go, the take is the pad's sound. False = not the sampler's to take.
     */
    fun samplerCircle(down: Boolean, repeat: Int): Boolean {
        if (!running || vms.view != VmsView.PADS) return false
        val cell = vms.padCell
        // (a pad that holds a sound is struck; an empty one is recorded onto while the circle is held)
        if (down) { if (repeat == 0) { circlePad = cell; vms.samplePress(cell, 100, lagMs = GAMEPAD_LAG_MS) } }
        else if (circlePad >= 0) { vms.sampleOff(circlePad, GAMEPAD_LAG_MS); circlePad = -1 }
        return true
    }
    private const val GAMEPAD_LAG_MS = 15
    private var circlePad = -1

    /** A key of the remote while the instrument is up. */
    fun key(k: Key, repeat: Int) { if (running) vms.key(k, repeat) }

    /** A MIDI message from a keyboard; true = the instrument took it. */
    fun midi(status: Int, d1: Int, d2: Int, chromaticDrums: Boolean = false): Boolean = running && vms.midi(status, d1, d2, chromaticDrums)

    /**
     * For a test frame (`GET /api/scene/frame?id=vms&station=…`), silently: the engine's output is gated, synthesis
     * and taps stay live. `station` = voice | pattern | source | envelope | filter | line; `focus` = a handle's name,
     * or grid, line, lane, transport, record; `ms` = how long the sound has gone on when the frame is taken.
     * Bass: `note` held for `ms`, then released for `up`; with `play=1` its pattern plays for `ms` instead. On Line the
     * pattern plays (`play=0`: stopped); `rec=1` shows it with Record on, `motion=2` with two handles' movements (0-4).
     * Drums: `voice` (kick, snare, hat, open_hat, low_tom, high_tom, clap, perc) struck once (`accent=1`), or on
     * Pattern the beat played for `ms` (`play=0`: stopped). `swing` = a swing in percent (50-75); `slots=1` fills a few
     * slots of both machines and queues one, `focus=slot&cell=` puts the cursor on a slot cell (0-15). [demoEnd] puts
     * everything back as it was (sounds, patterns, slots, tempo and swing).
     */
    fun demo(q: Map<String, String>) {
        val ms = (q["ms"]?.toIntOrNull() ?: 400).coerceIn(20, 9000)
        testing = true
        // `role=front|shaped|born|mixer|heard|heard_drums|heard_bass`: the wall's part in a room dealt by importance (plan vms-room-layout v1)
        // (a wall last opened as the Sampler alone shows only its pads: a test frame is of the whole instrument)
        if (vms.only != null) vms.alone(null)
        demoRole = q["role"]?.let { r -> io.github.bogdanr.polyorama.core.vms.VmsRole.values().firstOrNull { it.name.equals(r, ignoreCase = true) } }
        if (q["station"] == null && q["note"] == null) {
            // only `walls` (and `wall`): the instrument as it is, as that wall of so many shows it
            val n = (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 8)
            demoPlace = (q["wall"]?.toIntOrNull() ?: 0).coerceIn(0, n - 1) to n
            wait(ms)
            return
        }
        val view = VmsView.values().firstOrNull { it.name.equals(q["station"], ignoreCase = true) } ?: vms.view
        frame()
        val v = vms
        // the asked-for picture, here only: the other walls are left alone while it is played about with
        link?.paused = true
        demoPlace = 0 to 1
        staged = true
        demoSnap = v.snapshot(); demoSlots = intArrayOf(v.drums.slot, v.bass.slot, v.beat.slot)
        v.show(view)
        q["swing"]?.toDoubleOrNull()?.let { v.swing(it / 100) }
        if (q["slots"] == "1") {
            v.pickSlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0)
            v.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 1); v.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 3)
            v.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.BASS, 0, 2)
        }
        Synth.muteOutputForDiagnostics(true)
        if (view == VmsView.LINE || (view.machine == VmsMachine.BASS && q["play"] == "1")) {
            v.record(q["rec"] == "1")
            val shapes = listOf<Pair<BassParam, (Double) -> Double>>(
                BassParam.CUTOFF to { u -> 0.25 + 0.6 * Math.pow(Math.sin(Math.PI * u), 2.0) },
                BassParam.RESONANCE to { u -> if (u % 0.25 < 0.125) 0.3 else 0.75 },
                BassParam.DECAY to { u -> 0.2 + 0.6 * u },
                BassParam.DRIVE to { u -> 0.5 + 0.4 * Math.sin(2 * Math.PI * u * 3) })
            for ((p, shape) in shapes.take((q["motion"]?.toIntOrNull() ?: 0).coerceIn(0, 4))) {
                demoMotions.add(p)
                v.bass.pattern.begin(p, 0.5)
                for (i in 0 until BassPattern.POINTS) v.bass.pattern.write(p, (i - 0.5) / BassPattern.PER_STEP, i.toDouble() / BassPattern.PER_STEP, shape(i.toDouble() / BassPattern.POINTS))
            }
            if (q["play"] != "0") v.play(true)
            wait(ms)
        } else if (view.own == null || view.own == VmsMachine.SAMPLER) {
            // the Mix, the Songs or the sampler's pictures: the instrument as it is (`play=1`: with the beat running)
            if (q["play"] == "1") v.play(true)
            wait(ms)
        } else if (view.machine == VmsMachine.BASS) {
            v.bass.noteOff(); Thread.sleep(60)
            v.bass.noteOn(q["note"]?.toIntOrNull()?.coerceIn(21, 72) ?: 33)
            wait(ms)
            val up = (q["up"]?.toIntOrNull() ?: 0).coerceIn(0, 4000)
            if (up > 0) { v.bass.noteOff(); wait(up) }
        } else {
            DrumVoice.values().firstOrNull { it.name.equals(q["voice"], ignoreCase = true) }?.let { v.voice(it) }
            if (view == VmsView.PATTERN) {
                if (q["play"] != "0") v.play(true)
                if (q["slots"] == "1") v.pickSlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 3)
                wait(ms)
            }
            else { wait(120); v.drums.hit(v.drums.voice, q["accent"] == "1"); wait(ms) }
            AgentLog.add("vms test frame: ${v.drums.describe()}")
        }
        when (val f = q["focus"]?.lowercase()) {
            null -> Unit
            "transport" -> v.focus(VmsFocus.Transport)
            "record" -> v.focus(VmsFocus.Record)
            "line" -> { v.focus(VmsFocus.Line); q["step"]?.toIntOrNull()?.let { s -> v.set(VmsFocus.Line, s / 15.0) } }
            "lane", "clear" -> v.focus(VmsFocus.Lane)
            "grid" -> { v.focus(VmsFocus.Grid); q["step"]?.toIntOrNull()?.let { s -> v.set(VmsFocus.Grid, s / 15.0) } }
            "voice" -> v.focus(VmsFocus.Voice)
            "slot" -> { v.focus(VmsFocus.Slot); q["cell"]?.toIntOrNull()?.let { c -> v.set(VmsFocus.Slot, c / 15.0) } }
            else -> VmsView.values().flatMap { it.handles }.firstOrNull { it.second.lowercase().replace(" ", "_") == f }?.let { v.focus(it.first) }
        }
    }

    private fun wait(ms: Int) {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) { frame(); Thread.sleep(20) }
    }

    private val demoMotions = ArrayList<BassParam>()
    private var demoSnap: ByteArray? = null
    private var demoSlots = IntArray(3)

    private var staged = false

    fun demoEnd() {
        demoPlace = null; demoRole = null
        if (vms.only != door) vms.alone(door)
        testing = false
        if (!staged) return
        staged = false
        vms.play(false)
        vms.record(false)
        demoMotions.clear()
        demoSnap?.let { vms.unsnapshot(it); vms.drums.putPick(demoSlots[0], -1); vms.bass.putPick(demoSlots[1], -1); vms.beat.putPick(demoSlots[2], -1) }
        demoSnap = null
        vms.bass.noteOff()
        Thread.sleep(80)
        val l = link
        Synth.muteOutputForDiagnostics(l != null && l.role != VmsLink.Role.HOST)
        l?.paused = false
    }
}
