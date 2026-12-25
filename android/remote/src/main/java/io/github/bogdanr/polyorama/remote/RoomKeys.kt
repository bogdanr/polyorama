package io.github.bogdanr.polyorama.remote

import android.app.Activity
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast

/**
 * The phone's volume keys (owner 2026-11-14): on every screen of the app they turn the room up and down, the
 * volume the walls share (`POST /api/volume`), not the phone. Only where the phone itself is what makes the sound
 * (an instrument played on the phone, a video played here) they stay the phone's own. Without a wall to ask, or
 * with one that does not answer, they are the phone's own too, so the keys are never dead.
 */
object RoomKeys {
    private var sentAt = 0L
    private var toast: Toast? = null

    /** From an activity's `dispatchKeyEvent`. [own] = the phone makes the sound itself just now. True = the key is used up. */
    fun volume(act: Activity, e: KeyEvent, own: Boolean): Boolean {
        val ask = when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> "step=up"
            KeyEvent.KEYCODE_VOLUME_DOWN -> "step=down"
            KeyEvent.KEYCODE_VOLUME_MUTE -> "mute=toggle"
            else -> return false
        }
        if (own || Net.base.isEmpty()) return false
        if (e.action != KeyEvent.ACTION_DOWN) return true
        // a held key repeats faster than the walls should be asked
        val now = SystemClock.uptimeMillis()
        if (now - sentAt < EVERY_MS || (e.repeatCount > 0 && ask.startsWith("mute"))) return true
        sentAt = now
        Net.post("/api/volume?$ask" + if (e.repeatCount > 0) "&held=1" else "") { r ->
            if (act.isFinishing || act.isDestroyed) return@post
            if (r == null || !r.has("volume")) {
                // no wall answered: the phone's own volume after all
                val dir = when (e.keyCode) { KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE; KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER; else -> AudioManager.ADJUST_TOGGLE_MUTE }
                (act.getSystemService(Activity.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
                return@post
            }
            toast?.cancel()
            val text = if (r.optBoolean("muted")) act.getString(R.string.room_volume_muted) else act.getString(R.string.room_volume, r.optInt("volume"))
            toast = Toast.makeText(act, text, Toast.LENGTH_SHORT).also { it.show() }
        }
        return true
    }

    private const val EVERY_MS = 110L
}
