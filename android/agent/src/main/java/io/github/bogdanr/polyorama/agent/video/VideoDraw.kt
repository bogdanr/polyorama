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
import kotlin.math.floor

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
    private var lastLoop = -1
    private var freeze = 0f
    private var audio: MediaPlayer? = null
    private var audioFile: String? = null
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
        val c = clip ?: run { pick(null, s); clip } ?: return 0
        if (w <= 0 || h <= 0) return 0

        val dt = if (lastT <= 0.0) 0.0 else (tS - lastT).coerceIn(0.0, 0.5)
        lastT = tS
        if (s.t0Ms != snapT0) {
            snapT0 = s.t0Ms
            t0 = -1.0
            lastLoop = -1
        }
        // The show clock can jump backwards (a ClockSync re-sync, a scene restarted under a new
        // t0Ms that arrived in the same frame). A t0 ahead of tS pins elapsed at 0 forever, which
        // freezes the clip on frame 0 behind a zero reveal alpha: restart the clip clock instead.
        if (t0 < 0.0 || tS < t0 - 0.5) t0 = tS
        val elapsed = (tS - t0).coerceAtLeast(0.0)
        val len = c.windowS(durS)

        // A clip that plays once hands over to the next one in the book.
        if (c.loop == LoopMode.OFF && len > 0.0 && elapsed >= len) {
            pick(c, s)
            return 0
        }

        // Loop wrap: the frozen last frame fades out over the new stream (VideoTiming.freezeAlpha).
        val loopIdx = if (len > 0.0) floor(elapsed / len).toInt() else 0
        if (loopIdx != lastLoop) {
            lastLoop = loopIdx
            if (c.loop == LoopMode.FREEZE && c.look.fadeS > 0.0) freeze = 1f
        }
        val since = VideoTiming.sinceLoopS(elapsed, c, durS)
        // Capture the last frame just before the wrap, while the wall still shows it.
        if (len > 0.0 && c.loop == LoopMode.FREEZE && since > len - 0.6) gl.capture(w, h)

        gl.play(VideoLibrary.path(ctx, c.file), c, durS)
        gl.update()

        val look = effectiveLook(c, s)
        val alpha = (VideoTiming.revealAlpha(elapsed, c, durS) * (1.0 - freeze)).toFloat()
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
        if (freeze > 0f) {
            gl.drawFreeze(freeze)
            val f = c.look.fadeS
            freeze = if (f > 0.0) (freeze - (dt / f).toFloat()).coerceAtLeast(0f) else 0f
        }
        return 1
    }

    // --- playlist -------------------------------------------------------------------------

    private fun reloadIfNeeded() {
        if (loadedGen == VideoLibrary.generation) return
        loadedGen = VideoLibrary.generation
        // Adult lock plan v3: while locked, 18+ clips don't exist for the player.
        book = VideoLibrary.readBook(ctx).playable(::playable) ?: VideoBook.EMPTY
        val cur = book.current()
        // An edit from the web UI (crop, in/out, look, placement) rewrites the book but keeps the
        // same file: take the new clip object without restarting the clock, or the wall would keep
        // playing the stale look until the scene was restarted.
        if (cur == null) {
            if (clip != null) pick(null, null)
        } else if (clip == null || cur.file != clip?.file) {
            pick(null, null)
        } else {
            clip = cur
        }
    }

    /** Load [c] (or the book's current clip) and start its clock. */
    private fun pick(c: VideoClip?, s: SceneSnap?) {
        val moved = if (c == null) book else book.advanced(::playable)
        val next = moved?.current()
        if (next == null) {
            clip = null
            gl.stop()
            stopAudio()
            return
        }
        book = moved
        clip = next
        durS = VideoLibrary.duration(ctx, next.file)
        val size = VideoLibrary.size(ctx, next.file)
        srcW = size.first
        srcH = size.second
        t0 = -1.0
        lastLoop = -1
        freeze = 0f
        startAudio(next, s)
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

    private fun startAudio(c: VideoClip, s: SceneSnap?) {
        val level = s?.def?.let { it.option(s.params, "sound") } ?: "off"
        if (!c.audio || level == "off") { stopAudio(); return }
        val path = VideoLibrary.path(ctx, c.file)
        if (path == audioFile && audio?.isPlaying == true) return
        stopAudio()
        try {
            val mp = MediaPlayer()
            mp.setDataSource(path)
            mp.setVolume(if (level == "normal") 0.9f else 0.45f, if (level == "normal") 0.9f else 0.45f)
            mp.isLooping = c.loop != LoopMode.OFF
            mp.setOnPreparedListener { p ->
                try {
                    if (c.startS > 0.0) p.seekTo((c.startS * 1000).toInt())
                    p.start()
                } catch (e: Exception) {
                    AgentLog.add("video: audio start failed: ${e.message}")
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                AgentLog.add("video: audio error $what/$extra")
                true
            }
            mp.prepareAsync()
            audio = mp
            audioFile = path
        } catch (e: Exception) {
            AgentLog.add("video: audio unavailable: ${e.message}")
            stopAudio()
        }
    }

    private fun stopAudio() {
        try { audio?.stop() } catch (_: Exception) {}
        try { audio?.release() } catch (_: Exception) {}
        audio = null
        audioFile = null
    }

    /** The GL target size, for the freeze capture (the renderer sets it before every draw). */
    @Suppress("unused")
    private fun targetW() = Gl.targetW
}
