package io.github.bogdanr.polyorama.agent.entity

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The entity's own voice (plan entity-v1, E2): plays fono's PCM and moves the avatar with exactly
 * what is heard: the loudness at the playback head (not at the write position, which runs ahead by
 * the buffer) and a syllable at each sharp rise. Asks for transient, ducking focus while it talks so
 * music and video go quiet under it. Blocking: call [play] from the conversation's thread.
 */
class EntityVoice(ctx: Context) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var focus: AudioFocusRequest? = null
    @Volatile private var stopped = false

    /** Media ducks (or pauses) under the entity until [release]. */
    fun hold() {
        if (focus != null) return
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            .also { runCatching { am.requestAudioFocus(it) } }
    }

    fun release() { focus?.let { runCatching { am.abandonAudioFocusRequest(it) } }; focus = null }

    fun stop() { stopped = true }

    /** Plays [pcm]; returns when it has been heard (or [stop]). */
    fun play(pcm: Fono.Pcm) {
        stopped = false
        val rate = pcm.rate
        val block = rate / 50   // 20 ms
        val env = envelope(pcm.samples, block)
        // The room's speakers, when the agent offers them: the mouth follows what they have played.
        val out = runCatching { roomOut?.invoke(pcm.samples, rate) }.getOrNull()
        if (out != null) {
            var shown = -1
            while (!stopped) {
                val heard = out.heardMs()
                val i = (heard * rate / 1000 / block).toInt().coerceAtMost(env.size - 1)
                if (i > shown) {
                    for (k in (shown + 1)..i) if (onset(env, k)) EntityStage.syllable()
                    shown = i
                    EntityStage.voice(env[i].toDouble())
                }
                if (heard >= out.ms) break
                Thread.sleep(16)
            }
            if (stopped) out.stop()
            EntityStage.voice(0.0)
            return
        }
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder().setAudioAttributes(attrs)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(max(min, block * 2 * 6)).setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            t.play()
            var at = 0
            var lastShown = -1
            fun show() {
                val i = (t.playbackHeadPosition / block).coerceAtMost(env.size - 1)
                if (i < 0 || i == lastShown) return
                for (k in (lastShown + 1)..i) if (onset(env, k)) EntityStage.syllable()
                lastShown = i
                EntityStage.voice(env[i].toDouble())
            }
            while (at < pcm.samples.size && !stopped) {
                val n = minOf(block, pcm.samples.size - at)
                val w = t.write(pcm.samples, at, n)
                if (w <= 0) break
                at += w
                show()
            }
            // the tail still in the buffer
            val end = pcm.samples.size
            while (!stopped && t.playbackHeadPosition < end - block) { show(); Thread.sleep(16) }
            EntityStage.voice(0.0)
        } finally {
            runCatching { t.stop() }; t.release()
        }
    }

    /** Another way out for the voice than the projector's own output. */
    interface Out {
        /** Its length. */
        val ms: Long
        /** How much of it has been heard. */
        fun heardMs(): Long
        fun stop()
    }

    companion object {
        /** Set by the agent: plays the samples (mono, at the rate) through the room's speakers, or null when there are none. */
        @Volatile var roomOut: ((ShortArray, Int) -> Out?)? = null

        /** 0..1 loudness per [block] (−50 dBFS → 0, −10 → 1). */
        fun envelope(s: ShortArray, block: Int): FloatArray = FloatArray((s.size + block - 1) / block) { b ->
            var sum = 0.0; val from = b * block; val to = minOf(s.size, from + block)
            for (i in from until to) { val v = s[i] / 32768.0; sum += v * v }
            val db = 20 * log10(max(sqrt(sum / max(1, to - from)), 1e-5))
            ((db + 50) / 40).coerceIn(0.0, 1.0).toFloat()
        }

        /** A syllable starts at block [k]: a clear rise over the quietest of the last 100 ms. */
        fun onset(env: FloatArray, k: Int): Boolean {
            if (k < 2) return false
            var lo = 1f
            for (j in maxOf(0, k - 5) until k) lo = minOf(lo, env[j])
            return env[k] > 0.35f && env[k] - lo > 0.25f && env[k - 1] - lo <= 0.25f
        }
    }
}
