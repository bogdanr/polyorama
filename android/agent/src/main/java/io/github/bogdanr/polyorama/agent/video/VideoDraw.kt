package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import android.media.MediaPlayer
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.core.video.LoopMode
import io.github.bogdanr.polyorama.core.video.VideoBook
import io.github.bogdanr.polyorama.core.video.VideoClip
import io.github.bogdanr.polyorama.core.video.VideoFit
import io.github.bogdanr.polyorama.core.video.VideoLook
import io.github.bogdanr.polyorama.core.video.VideoPresets
import io.github.bogdanr.polyorama.core.video.VideoTiming

/**
 * The `video` scene (plan `2026-10-19-polyorama-curtain-shadows-v1`, Part B0): the ambient video
 * player.
 *
 * It owns the playlist ([VideoBook], one per unit) and the timing; [VideoGl] owns the decoder and
 * the shader. Everything the wall shows is decided here from pure data ([VideoClip], [VideoTiming],
 * [VideoFit]), so the look, the crop, the in/out points and the loop can all be changed from the
 * web UI while the clip plays.
 *
 * The scene's own settings are the quick knobs (launcher strip, Home Assistant); the clip's look is
 * the fine control (web UI). The settings win where they are not neutral:
 * - `look` picks a preset only when the clip's own look is neutral,
 * - `brightness` multiplies the clip's brightness,
 * - `vignette` raises the clip's vignette to at least its level,
 * - `fade` is used when the clip has no fade of its own.
 */
internal class VideoDraw(private val ctx: Context) : SceneDraw {

    private val gl = VideoGl()
    private var book: VideoBook = VideoBook.EMPTY
    private var loadedGen = -1
    private var clip: VideoClip? = null
    private var durS = 0.0
    private var srcW = 0
    private var srcH = 0

    /** Scene-local time at which the current clip started. */
    private var t0 = -1.0
    /**
     * The scene's own start (`Snap.t0Ms`). [tS] is measured from it, so a scene restart (a new
     * `sceneT0`, which the launcher sets whenever the scene is started again) resets the clock:
     * without this the clip's elapsed time goes negative and the wall stays on frame 0.
     */
    private var snapT0 = Long.MIN_VALUE
    private var lastT = 0.0
    private var audio: MediaPlayer? = null
    private var audioFile: String? = null
    /** The scene's `sound` the playing audio was set for (its volume). */
    private var audioLevel: String? = null
    /** A file whose audio would not open: not tried again every frame, only for the next clip. */
    private var audioFailed: String? = null
    private var diag = 0

    override fun created() {
        gl.created()
    }

    override fun stopped() {
        gl.stop()
        gl.release()
        stopAudio()
        clip = null
        t0 = -1.0
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        gl.created()
        reloadIfNeeded()
        val c = clip ?: run { pick(null); clip } ?: return 0
        if (w <= 0 || h <= 0) return 0

        val dt = if (lastT <= 0.0) 0.0 else (tS - lastT).coerceIn(0.0, 0.5)
        lastT = tS
        if (s.t0Ms != snapT0) {
            snapT0 = s.t0Ms
            t0 = -1.0
        }
        // The show clock can jump backwards (a ClockSync re-sync, a scene restarted under a new
        // t0Ms that arrived in the same frame). A t0 ahead of tS pins elapsed at 0 forever, which
        // freezes the clip on frame 0 behind a zero reveal alpha: restart the clip clock instead.
        if (t0 < 0.0 || tS < t0 - 0.5) t0 = tS
        val elapsed = (tS - t0).coerceAtLeast(0.0)
        val len = c.windowS(durS)
        // Every frame: the scene's sound and the clip's own switch apply while the clip plays.
        syncAudio(c, s, elapsed, len)

        // A clip that plays once hands over to the next one in the book.
        if (c.loop == LoopMode.OFF && len > 0.0 && elapsed >= len) {
            pick(c)
            return 0
        }

        gl.play(ctx, VideoLibrary.source(ctx, c.file), c, durS)
        gl.update()

        val look = effectiveLook(c, s)
        // A loop (and a clip played once) fades up from black after the in-point and down to black
        // before the out-point, by where the decoder is: the clip's clock runs ahead of the picture
        // by every restart. A cut loop only fades in when the clip first starts.
        val alpha = (if (c.loop == LoopMode.CUT) VideoTiming.revealAlpha(elapsed, c, durS) else VideoTiming.fadeAlpha(gl.shownS, c, durS)).toFloat()
        val quad = VideoFit.quad(c.crop.aspect(srcW, srcH), w.toDouble() / h.toDouble(), c.placement)
        if (diag++ == 0) AgentLog.add(
            "video: play ${c.file} ${srcW}x${srcH} dur=%.1f loop=${c.loop}".format(durS))
        gl.draw(
            cx = quad.cx.toFloat(), cy = quad.cy.toFloat(),
            hw = quad.halfW.toFloat(), hh = quad.halfH.toFloat(),
            u0 = c.crop.x0.toFloat(), v0 = c.crop.y0.toFloat(),
            u1 = c.crop.x1.toFloat(), v1 = c.crop.y1.toFloat(),
            look = look, alpha = alpha,
        )
        return 1
    }

    // --- playlist -------------------------------------------------------------------------

    private fun reloadIfNeeded() {
        if (loadedGen == VideoLibrary.generation) return
        loadedGen = VideoLibrary.generation
        // Adult lock plan v3: while locked, 18+ clips don't exist for the player.
        book = VideoEdits.apply(VideoLibrary.readBook(ctx)).playable(::playable) ?: VideoBook.EMPTY
        val cur = book.current()
        // An edit from the web UI keeps the same file (the clip's shared edit changed in the
        // document, or its placement in the book): take the new clip object without restarting the clock, or the wall would keep
        // playing the stale look until the scene was restarted.
        if (cur == null) {
            if (clip != null) pick(null)
        } else if (clip == null || cur.file != clip?.file) {
            pick(null)
        } else {
            clip = cur
        }
    }

    /** Load [c] (or the book's current clip) and start its clock. */
    private fun pick(c: VideoClip?) {
        val moved = if (c == null) book else book.advanced(::playable)
        val next = moved?.current()
        if (next == null) {
            clip = null
            VideoCache.playing = null
            gl.stop()
            stopAudio()
            return
        }
        book = moved
        clip = next
        // A clip from another projector streams; cache it here while there is room.
        VideoCache.playing = next.file
        if (VideoLibrary.file(ctx, next.file) == null) VideoFetch.fill(ctx, next.file) else VideoCache.markPlayed(ctx, next.file)
        durS = VideoLibrary.duration(ctx, next.file)
        val size = VideoLibrary.size(ctx, next.file)
        srcW = size.first
        srcH = size.second
        t0 = -1.0
        // The next draw starts its audio (syncAudio): a new clip's sound starts from its in-point.
        stopAudio()
        audioFailed = null
    }

    private fun playable(c: VideoClip) = !io.github.bogdanr.polyorama.core.adult.AdultLabels.videoHidden(c.file)

    // --- look -----------------------------------------------------------------------------

    private fun effectiveLook(c: VideoClip, s: SceneSnap): VideoLook {
        val def = s.def
        fun opt(key: String): String? = if (def == null) null else def.option(s.params, key)
        val base = if (c.look.neutral) {
            when (opt("look")) {
                "curtain" -> VideoPresets.CURTAIN
                "ambient" -> VideoPresets.AMBIENT
                else -> VideoPresets.PLAIN
            }
        } else c.look
        val bright = when (opt("brightness")) {
            "low" -> 0.6
            "high" -> 1.35
            else -> 1.0
        }
        val vig = when (opt("vignette")) {
            "off" -> 0.0
            "strong" -> 0.85
            else -> 0.5
        }
        val fade = if (base.fadeS > 0.0) base.fadeS else when (opt("fade")) {
            "cut" -> 0.0
            "very_slow" -> 25.0
            else -> 10.0
        }
        return base.copy(
            brightness = (base.brightness * bright).coerceIn(0.1, 2.0),
            vignette = maxOf(base.vignette, vig),
            fadeS = fade,
        ).clamped()
    }

    // --- audio ----------------------------------------------------------------------------

    /**
     * The clip's audio follows the scene's `sound` and the clip's own switch at every frame: it
     * starts (at the picture's place in the clip) when both are on, stops when either goes off,
     * and changes volume with the level, without waiting for the next clip.
     */
    private fun syncAudio(c: VideoClip, s: SceneSnap, elapsed: Double, len: Double) {
        val level = s.def?.option(s.params, "sound") ?: "off"
        if (!c.audio || level == "off") { if (audio != null) stopAudio(); return }
        if (audioFailed == c.file) return
        val mp = audio
        if (mp != null && audioFile == c.file) {
            if (level != audioLevel) { setVolume(mp, level); audioLevel = level }
            return
        }
        stopAudio()
        val src = VideoLibrary.source(ctx, c.file)
        try {
            val p = MediaPlayer()
            if (src.path != null) p.setDataSource(src.path) else p.setDataSource(VideoStream(ctx, c.file))
            setVolume(p, level)
            p.isLooping = c.loop != LoopMode.OFF
            // Where the picture is now: a sound turned on mid-clip joins it, not the in-point.
            val at = c.startS + if (len > 0.0 && c.loop != LoopMode.OFF) elapsed % len else elapsed
            p.setOnPreparedListener { m ->
                try {
                    if (at > 0.0) m.seekTo((at * 1000).toInt())
                    m.start()
                } catch (e: Exception) {
                    AgentLog.add("video: audio start failed: ${e.message}")
                }
            }
            p.setOnErrorListener { _, what, extra ->
                AgentLog.add("video: audio error $what/$extra")
                true
            }
            p.prepareAsync()
            audio = p
            audioFile = c.file
            audioLevel = level
        } catch (e: Exception) {
            AgentLog.add("video: audio unavailable: ${e.message}")
            stopAudio()
            audioFailed = c.file
        }
    }

    private fun setVolume(mp: MediaPlayer, level: String) {
        val v = if (level == "normal") 0.9f else 0.45f
        mp.setVolume(v, v)
    }

    private fun stopAudio() {
        try { audio?.stop() } catch (_: Exception) {}
        try { audio?.release() } catch (_: Exception) {}
        audio = null
        audioFile = null
        audioLevel = null
    }

    /** The GL target size (the renderer sets it before every draw). */
    @Suppress("unused")
    private fun targetW() = Gl.targetW
}
