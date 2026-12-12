package io.github.bogdanr.polyorama.agent

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import io.github.bogdanr.polyorama.agent.journey.MediaListener

/**
 * What plays on this projector, and the buttons for it (phone-remote plan v2, S1.8).
 *
 * The phone's Now tab and the web UI show "what is playing" per wall and offer play/pause, next and
 * previous. Reading and steering another app's playback is the public media-session API, which
 * Android only allows while one of our notification listeners is enabled — [MediaListener] already
 * is (the lamp uses it to hold while something plays). Without that access every call answers
 * `access: false` and the phone hides the controls instead of failing.
 *
 * Only the transport is touched: no audio is read, nothing is launched, the app keeps its own
 * screen. `stop` is a pause, as everywhere else in this project (the app may not offer a stop).
 */
class Media(private val ctx: Context) {
    /** One active session. [posMs] was true at [atElapsed] (elapsedRealtime). */
    class Session(
        val pkg: String, val app: String, val title: String?, val artist: String?,
        val playing: Boolean, val posMs: Long, val atElapsed: Long, val speed: Float,
        val durationMs: Long, val canNext: Boolean, val canPrev: Boolean,
        /** What the session says names the thing that plays: its media id, its media and picture addresses. */
        val hints: List<String?> = emptyList(),
        /** The names of everything the session's metadata holds (to see what an app tells us). */
        val meta: List<String> = emptyList(),
    ) {
        /** Position now (extrapolated while playing). */
        fun posNow(nowElapsed: Long = SystemClock.elapsedRealtime()): Long =
            if (!playing) posMs else posMs + ((nowElapsed - atElapsed) * speed).toLong()
    }

    private val listener = ComponentName(ctx, MediaListener::class.java)
    private val msm get() = ctx.getSystemService(MediaSessionManager::class.java)

    /** The media-control (notification listener) access is on: without it no session can be read. */
    fun access(): Boolean = try {
        val s = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        s.split(':').any { ComponentName.unflattenFromString(it) == listener }
    } catch (e: Exception) {
        false
    }

    private fun controllers(): List<MediaController> = try {
        msm.getActiveSessions(listener).toList()
    } catch (e: Exception) {
        emptyList() // no access, or the service is not up yet
    }

    /** Every session that is actually doing something (playing, paused, buffering). */
    fun list(): List<Session> = controllers().mapNotNull { c ->
        val ps = c.playbackState ?: return@mapNotNull null
        if (ps.state == PlaybackState.STATE_NONE || ps.state == PlaybackState.STATE_STOPPED) return@mapNotNull null
        val md = c.metadata
        val a = ps.actions
        Session(
            pkg = c.packageName,
            app = label(c.packageName),
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE),
            artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            playing = ps.state == PlaybackState.STATE_PLAYING,
            posMs = ps.position.coerceAtLeast(0),
            atElapsed = ps.lastPositionUpdateTime.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = if (ps.playbackSpeed > 0f) ps.playbackSpeed else 1f,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: 0L,
            canNext = a and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            canPrev = a and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
            hints = HINTS.map { k -> try { md?.getString(k) } catch (e: Exception) { null } },
            meta = try { md?.keySet()?.sorted().orEmpty() } catch (e: Exception) { emptyList() },
        )
    }

    private fun label(pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    /** The session to steer: [pkg] if given, else the one that is playing, else the first. */
    private fun controller(pkg: String?): MediaController? {
        val all = controllers()
        if (pkg != null) return all.firstOrNull { it.packageName == pkg }
        return all.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: all.firstOrNull()
    }

    /**
     * One transport button: `play`, `pause`, `toggle`, `next`, `prev`, `stop`. False = no session
     * (or no access) to send it to.
     */
    fun send(action: String, pkg: String? = null): Boolean {
        val tc = controller(pkg)?.transportControls ?: return false
        when (action) {
            "play" -> tc.play()
            "pause" -> tc.pause()
            "toggle" -> {
                val playing = controller(pkg)?.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) tc.pause() else tc.play()
            }
            "next" -> tc.skipToNext()
            "prev" -> tc.skipToPrevious()
            "stop" -> tc.pause()
            else -> return false
        }
        AgentLog.add("media: $action${pkg?.let { " on $it" } ?: ""}")
        return true
    }

    /** Jump to [ms] in [pkg]'s session. False = no session, or it cannot seek. */
    fun seek(pkg: String, ms: Long): Boolean {
        val c = controller(pkg) ?: return false
        if ((c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO == 0L) return false
        c.transportControls.seekTo(ms)
        AgentLog.add("media: seek to ${ms / 1000} s on $pkg")
        return true
    }

    companion object {
        val ACTIONS = listOf("play", "pause", "toggle", "next", "prev", "stop")
        private val HINTS = listOf(
            MediaMetadata.METADATA_KEY_MEDIA_ID, MediaMetadata.METADATA_KEY_MEDIA_URI, MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
        )
    }
}
