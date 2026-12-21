package io.github.bogdanr.polyorama.agent.vms

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.KinectLink
import io.github.bogdanr.polyorama.agent.kinect.RoomSound
import io.github.bogdanr.polyorama.core.sampler.HoldRecorder
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine
import io.github.bogdanr.polyorama.core.sampler.SoundShape

/**
 * The sampler's microphone on a wall (plan sampler v1, SA3): the room's sound ([RoomSound]: this wall's Kinect, the
 * nearest wall's, or the built-in microphone; 16 kHz, one channel) into a [HoldRecorder], and a take from each hold
 * onto its pad.
 *
 * The microphone is open only while the sampler's pads are on show on the wall that is heard ([tick]); what it hears
 * then stays in memory for a second and is thrown away, unless a pad is held: the hold is kept, as a take in this
 * wall's `files/sampler/`, and nowhere else.
 */
object SamplerRec : SamplerEngine.Mic {
    private const val RATE = 16000
    private val lock = Any()
    private val rec = HoldRecorder(RATE)
    private var feed: AutoCloseable? = null
    private var openedAt = 0L
    /** The wall's own microphone, taken when the room's Kinects give no sound ([OWN_AFTER_MS] after opening). */
    private val own = java.util.concurrent.atomic.AtomicBoolean(false)
    private const val OWN_AFTER_MS = 6000L
    @Volatile private var state = "closed"
    @Volatile private var pad = -1
    @Volatile private var shape: SoundShape? = null
    private var shapeAt = 0L

    /** Where the sound comes from and whether it comes, for `/api/sampler`. */
    val source: String get() = state
    override val live: Boolean get() = feed != null && state.endsWith("live")
    override val seconds: Float get() = synchronized(lock) { rec.seconds }
    val level: Float get() = rec.level

    /** Often, from the instrument's own thread: the microphone is open while [want], and a take that is full ends. */
    fun tick(want: Boolean) {
        if (want && feed == null) {
            val svc = AgentService.instance ?: return
            state = "opening"; openedAt = SystemClock.elapsedRealtime()
            feed = RoomSound.stream(svc, { pcm, n -> if (!own.get()) synchronized(lock) { rec.feed(pcm, n) } }) { st, from ->
                if (own.get()) return@stream
                val who = when (from) { is RoomSound.From.Own -> "kinect"; is RoomSound.From.Member -> "kinect of ${from.name}"; is RoomSound.From.Builtin -> "built-in"; else -> "none" }
                val now = "$who ${if (st == KinectLink.AudioState.LIVE) "live" else st.name.lowercase()}"
                if (now != state) { state = now; AgentLog.add("sampler: microphone $now") }
            }
        } else if (want && !own.get() && !state.endsWith("live") && SystemClock.elapsedRealtime() - openedAt > OWN_AFTER_MS) {
            // a Kinect that is there but sends no sound (no firmware for its microphones, a bad port): this wall's own microphone
            // ONLY the microphone built into the wall itself. Android's default input on a wall with a USB sound card
            // is the card's own input, and opening that takes the USB bandwidth the card's eight channels need: p3's
            // speakers went silent that way on 2026-12-21 ("not enough bandwidth" in its kernel log). No such
            // microphone, no fallback: the phone records.
            AgentService.instance?.let { svc ->
                val mic = builtInMic(svc)
                if (mic == null) { if (state != NO_MIC) { state = NO_MIC; AgentLog.add("sampler: microphone $state") } }
                else if (RoomSound.micAllowed(svc) && own.compareAndSet(false, true)) ownMic(mic)
            }
        } else if (!want && feed != null) {
            own.set(false)
            synchronized(lock) { rec.cancel() }
            pad = -1
            runCatching { feed?.close() }
            feed = null; state = "closed"
        }
        if (pad >= 0 && synchronized(lock) { rec.full }) VmsHost.vms.sampleRec(pad, false)
    }

    private const val NO_MIC = "none (no Kinect sound, and this wall has no microphone of its own: record with the phone)"

    /** The microphone built into this wall; null when it has none, or when any USB audio device is on it (its bus is the speakers'). */
    private fun builtInMic(svc: AgentService): android.media.AudioDeviceInfo? {
        val am = svc.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        if (RoomSound.usbAudio(svc)) return null
        return am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    private fun ownMic(mic: android.media.AudioDeviceInfo) {
        Thread({
            var r: android.media.AudioRecord? = null
            try {
                val min = android.media.AudioRecord.getMinBufferSize(RATE, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
                @Suppress("MissingPermission")
                r = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, RATE, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE / 2))
                // (that microphone and no other: if Android will not give it, nothing is opened)
                if (r.state == android.media.AudioRecord.STATE_INITIALIZED && !r.setPreferredDevice(mic)) { state = "none (the built-in microphone cannot be chosen)"; AgentLog.add("sampler: microphone $state"); return@Thread }
                if (r.state != android.media.AudioRecord.STATE_INITIALIZED) { state = "none (the built-in microphone does not open)"; AgentLog.add("sampler: microphone $state"); return@Thread }
                r.startRecording()
                val pcm = ShortArray(RATE / 50)
                var zeroSince = SystemClock.elapsedRealtime()
                var said = ""
                while (own.get()) {
                    val n = r.read(pcm, 0, pcm.size)
                    if (n < 0) break
                    // (Android moved the recording to another input, a USB one: let go of it at once)
                    if (r.routedDevice?.type.let { it != null && it != android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }) { state = "none (Android gave another input)"; AgentLog.add("sampler: microphone $state"); break }
                    var any = false
                    for (k in 0 until n) if (pcm[k].toInt() != 0) { any = true; break }
                    val now = SystemClock.elapsedRealtime()
                    if (any) zeroSince = now
                    val st = if (now - zeroSince > 3000) "built-in silent" else "built-in live"
                    if (st != said) { said = st; state = st; AgentLog.add("sampler: microphone $st (the Kinect's gave no sound)") }
                    if (n > 0) synchronized(lock) { rec.feed(pcm, n) }
                }
            } catch (t: Throwable) { state = "none ($t)"; AgentLog.add("sampler: microphone $state") }
            finally { runCatching { r?.stop() }; runCatching { r?.release() } }
        }, "sampler-mic").apply { isDaemon = true }.start()
    }

    override fun press(pad: Int, lagMs: Int) {
        if (feed == null) return
        synchronized(lock) { rec.press(lagMs) }
        this.pad = pad; shape = SoundShape.EMPTY
    }

    override fun release(lagMs: Int) {
        val p = pad
        pad = -1
        val take = synchronized(lock) { rec.release(lagMs) }
        if (p < 0) return
        if (take == null) { AgentLog.add("sampler: pad ${p + 1}: too short to be a sound"); return }
        val svc = AgentService.instance ?: return
        Thread({
            try {
                // a far microphone's take: the room's steady noise out of it (the take as it was heard is not kept)
                val before = io.github.bogdanr.polyorama.core.sampler.Clean.range(take.pcm, take.rate)
                val clean = io.github.bogdanr.polyorama.core.sampler.Clean.far(take.pcm, take.rate, take.lead)
                val after = io.github.bogdanr.polyorama.core.sampler.Clean.range(clean, take.rate)
                val id = SamplerHost.open(svc).put(clean, 1, take.rate)
                val e = VmsHost.vms.sampler
                e.put(p, id)
                e.settle(4000)
                AgentLog.add("sampler: pad ${p + 1}: ${"%.2f".format(java.util.Locale.ROOT, take.seconds)} s from the $state, ${Math.round(before)} -> ${Math.round(after)} dB over the room${if (take.clipped) ", too loud for the microphone" else ""}")
                VmsHost.vms.sampleHit(p, 100)          // it says hello
            } catch (t: Throwable) { AgentLog.add("sampler: pad ${p + 1}: the take was not kept: $t") }
        }, "sampler-take").apply { isDaemon = true }.start()
    }

    /** The take so far, for the creature being born: measured again ten times a second at most. */
    override fun soFar(): SoundShape? {
        if (pad < 0) return null
        val now = SystemClock.elapsedRealtime()
        if (now - shapeAt >= 100) { shapeAt = now; shape = synchronized(lock) { rec.soFar() } }
        return shape
    }
}
