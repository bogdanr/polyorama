package io.github.bogdanr.polyorama.musicviz

/**
 * Where the visualizer's audio comes from. Pulled once per rendered frame on the GL thread;
 * returns the number of NEW frames written into [dst] (interleaved, [channels] per frame),
 * at most dst.size / channels. Implementations must not block.
 *
 * Sources that live elsewhere: the synth's analysis tap (`:synth` SynthTapSource), a media
 * player (android.media.audiofx.Visualizer), a microphone. Sources that run on their own thread
 * can instead push with [Visualizer.pushPcm] and need no PcmSource at all.
 */
fun interface PcmSource {
    fun pull(dst: FloatArray): Int

    /** 1 (mono) or 2 (interleaved stereo). */
    val channels: Int get() = 1
}
