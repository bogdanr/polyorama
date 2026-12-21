package io.github.bogdanr.polyorama.remote.vms

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import io.github.bogdanr.polyorama.core.sampler.HoldRecorder
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine
import io.github.bogdanr.polyorama.core.sampler.SoundShape

/**
 * The phone's microphone for the sampler (plan sampler v1): open while the sampler's pads are on the phone's screen,
 * 48 kHz, one channel, with no processing of the phone's own (the unprocessed source where the phone has one). A pad
 * held is a take ([HoldRecorder]); what is heard while nothing is held lives a second in memory and is gone.
 * The take is handed to [onTake] on a thread of its own.
 */
class PhoneMic(private val onTake: (pad: Int, take: HoldRecorder.Take) -> Unit) : SamplerEngine.Mic {
    private val lock = Any()
    private val rec = HoldRecorder(RATE)
    @Volatile private var on = false
    @Volatile private var open = false
    @Volatile private var pad = -1
    private var shape: SoundShape? = null
    private var shapeAt = 0L

    override val live: Boolean get() = open
    override val seconds: Float get() = synchronized(lock) { rec.seconds }
    val level: Float get() = rec.level

    /** Opens the microphone (the app must hold RECORD_AUDIO). */
    fun start() {
        if (on) return
        on = true
        Thread({
            var r: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                for (source in intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)) {
                    @Suppress("MissingPermission")
                    val a = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE / 5))
                    if (a.state == AudioRecord.STATE_INITIALIZED) { r = a; break }
                    a.release()
                }
                val a = r ?: return@Thread
                a.startRecording()
                open = true
                val pcm = ShortArray(RATE / 100)
                while (on) {
                    val n = a.read(pcm, 0, pcm.size)
                    if (n < 0) break
                    if (n > 0) synchronized(lock) { rec.feed(pcm, n) }
                    if (pad >= 0 && synchronized(lock) { rec.full }) release(0)
                }
            } catch (t: Throwable) { android.util.Log.e("vms", "phone mic", t) }
            finally { open = false; runCatching { r?.stop() }; runCatching { r?.release() } }
        }, "sampler-phone-mic").apply { isDaemon = true }.start()
    }

    fun stop() { on = false; pad = -1; synchronized(lock) { rec.cancel() } }

    override fun press(pad: Int, lagMs: Int) { if (!open) return; synchronized(lock) { rec.press(lagMs) }; this.pad = pad; shape = SoundShape.EMPTY }

    override fun release(lagMs: Int) {
        val p = pad
        pad = -1
        val take = synchronized(lock) { rec.release(lagMs) }
        if (p >= 0 && take != null) Thread({ onTake(p, take) }, "sampler-phone-take").start()
    }

    override fun soFar(): SoundShape? {
        if (pad < 0) return null
        val now = SystemClock.elapsedRealtime()
        if (now - shapeAt >= 100) { shapeAt = now; shape = synchronized(lock) { rec.soFar() } }
        return shape
    }

    companion object { const val RATE = 48000 }
}
