package io.github.bogdanr.polyorama.agent.journey

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.audiofx.Visualizer
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.core.journey.SongLink

/**
 * The song on the hero unit (life journey plan v4, S0/2.1). Our app never plays it: the music app
 * the owner signed in to (YouTube Music with Premium: no ads, background play) does. This class
 *  - opens the song with a normal Android link and brings the launcher back to the front;
 *  - follows that app's media session (title, length, position, playing/paused): the public API
 *    smartwatches and car dashboards use, through the [MediaListener] access;
 *  - pauses, resumes and stops it through the same session;
 *  - hears the output's loudness ([LevelMeter], Visualizer on session 0: a level, no audio data).
 */
class SongController(private val ctx: Context) {
    /** The session as last read. [posMs] was true at [atElapsed] (elapsedRealtime). */
    class State(
        val pkg: String, val playing: Boolean, val ended: Boolean, val posMs: Long, val atElapsed: Long, val speed: Float,
        val durationMs: Long, val title: String?,
    ) {
        /** Position now (extrapolated while playing). */
        fun posNow(nowElapsed: Long = SystemClock.elapsedRealtime()): Long =
            if (!playing) posMs else posMs + ((nowElapsed - atElapsed) * speed).toLong()
    }

    private val listener = ComponentName(ctx, MediaListener::class.java)
    private val msm get() = ctx.getSystemService(MediaSessionManager::class.java)

    /** Notification (media control) access granted: without it no session can be read. */
    fun listenerEnabled(): Boolean {
        val s = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        return s.split(':').any { ComponentName.unflattenFromString(it) == listener }
    }

    fun installed(pkg: String): Boolean = try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: PackageManager.NameNotFoundException) { false }

    fun recordGranted(): Boolean = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun overlayGranted(): Boolean = Settings.canDrawOverlays(ctx)

    /**
     * The app that plays [link] here, with the link it understands; null = none installed. A
     * YouTube song goes to YouTube Music first; the YouTube app (signed in with Premium: no ads
     * either) is the second choice. Never a browser or an embed (S0).
     */
    fun player(link: SongLink): Pair<String, String>? = when (link.kind) {
        SongLink.Kind.YOUTUBE -> when {
            installed(SongLink.YT_MUSIC) -> SongLink.YT_MUSIC to link.appUrl()
            else -> YT_APPS.firstOrNull { installed(it) }?.let { it to "https://www.youtube.com/watch?v=${link.id}" }
        }
        SongLink.Kind.SPOTIFY -> if (installed(SongLink.SPOTIFY)) SongLink.SPOTIFY to link.appUrl() else null
        SongLink.Kind.WEB -> ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(link.appUrl())), 0)
            .map { it.activityInfo.packageName }.firstOrNull { it !in BROWSERS }?.let { it to link.appUrl() }
        SongLink.Kind.QUIET -> null // no song: the hero's own silent clock
    }

    /** Opens the song in [pkg]. True if an activity took it. */
    fun open(pkg: String, url: String): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        AgentLog.add("journey: song opened in $pkg")
        true
    } catch (e: Exception) {
        AgentLog.add("journey: cannot open the song in $pkg: ${e.message}")
        false
    }

    /**
     * The launcher back in front of the music app (risk 3). Allowed without any special right for
     * ~10 s after this process started an activity (Android's grace for an app that just launched
     * one); later only with the overlay right.
     */
    fun front() {
        try {
            ctx.startActivity(Intent(ctx, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) {
            AgentLog.add("journey: launcher to front failed: ${e.message}")
        }
    }

    private fun controller(pkg: String?): MediaController? = try {
        msm.getActiveSessions(listener).firstOrNull { pkg == null || it.packageName == pkg }
    } catch (e: SecurityException) {
        null
    }

    /** The music app's session now; null = no session (not started, or no access). */
    fun state(pkg: String?): State? {
        val c = controller(pkg) ?: return null
        val ps = c.playbackState ?: return null
        val md = c.metadata
        val st = ps.state
        // Buffering counts as paused: the position doesn't move, so the walls wait with the song.
        val playing = st == PlaybackState.STATE_PLAYING
        return State(
            pkg = c.packageName,
            playing = playing,
            ended = st == PlaybackState.STATE_STOPPED || st == PlaybackState.STATE_NONE,
            posMs = ps.position.coerceAtLeast(0),
            atElapsed = ps.lastPositionUpdateTime.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = if (ps.playbackSpeed > 0f) ps.playbackSpeed else 1f,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: 0L,
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)?.let { t ->
                md.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }?.let { "$t – $it" } ?: t
            },
        )
    }

    fun pause(pkg: String?) { controller(pkg)?.transportControls?.pause() }
    fun play(pkg: String?) { controller(pkg)?.transportControls?.play() }
    fun stop(pkg: String?) { controller(pkg)?.transportControls?.pause() }

    companion object {
        val YT_APPS = listOf("com.google.android.youtube.tv", "com.google.android.youtube", "com.google.android.youtube.googletv")
        val BROWSERS = setOf("com.android.chrome", "org.chromium.webview_shell", "com.android.browser", "org.mozilla.firefox")
    }
}

/**
 * The loudness of what the unit plays (S4, F7): Android's Visualizer on the output mix
 * (session 0) in peak/RMS mode. It gives a level, never the audio. Needs RECORD_AUDIO; without it
 * (or on a firmware that refuses session 0) [level] stays null and the fixed rhythm runs (S3).
 */
class LevelMeter {
    private var v: Visualizer? = null
    private val m = Visualizer.MeasurementPeakRms()
    @Volatile var error: String? = null
        private set

    fun start(): Boolean = try {
        v = Visualizer(0).apply {
            enabled = false
            captureSize = Visualizer.getCaptureSizeRange()[0]
            measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            enabled = true
        }
        true
    } catch (e: Throwable) {
        error = e.message ?: e.javaClass.simpleName
        v = null
        false
    }

    /** 0..1 (−50 dB .. 0 dB RMS), null if not available. */
    fun level(): Float? {
        val vz = v ?: return null
        return try {
            if (vz.getMeasurementPeakRms(m) != Visualizer.SUCCESS) return null
            ((m.mRms / 100f + 50f) / 50f).coerceIn(0f, 1f)
        } catch (e: Throwable) { null }
    }

    fun stop() {
        try { v?.enabled = false; v?.release() } catch (_: Throwable) {}
        v = null
    }
}
