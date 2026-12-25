package io.github.bogdanr.polyorama.agent

import android.app.Activity
import android.content.Intent
import android.view.KeyEvent
import io.github.bogdanr.polyorama.core.remote.Key

/**
 * Keys sent from the phone while a wall screen other than the launcher is in front
 * (settings IA v1). The launcher is the HOME app and gets real key events, so it needs
 * nothing from here; every other wall screen registers in onResume and clears in onPause,
 * so a press reaches whichever screen is actually showing.
 */
object KeyBus {
    @Volatile
    private var screen: Activity? = null

    /** The screen that took the whole room's remote (`Cluster.keysHere`), while it is in front. */
    @Volatile
    private var owner: Activity? = null
    val takesRemote get() = owner.let { it != null && it === screen }

    fun takeRemote() { owner = screen }

    fun attach(a: Activity) { screen = a }

    fun detach(a: Activity) { if (screen === a) screen = null; if (owner === a) owner = null }

    /** True when a wall screen is in front and took the key. */
    fun press(k: Key): Boolean {
        val a = screen ?: return false
        // A HOME key event handed to an activity does nothing (only the system acts on it), so the
        // phone's Home left a wall stuck on Settings (p4 2026-11-02). Do what the remote's Home does:
        // the HOME intent, which brings the launcher back over every screen in its task.
        if (k == Key.HOME) {
            a.runOnUiThread {
                try {
                    a.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setPackage(a.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    AgentLog.add("keys: phone Home can't open the launcher: ${e.message}")
                }
            }
            return true
        }
        // The room's volume (volume plan v2), never a key event for the screen.
        when (k) {
            Key.VOL_UP, Key.VOL_DOWN -> { io.github.bogdanr.polyorama.agent.audio.Volume.step(k == Key.VOL_UP, "phone"); return true }
            Key.MUTE -> { io.github.bogdanr.polyorama.agent.audio.Volume.toggleMute("phone"); return true }
            else -> {}
        }
        val code = when (k) {
            Key.UP -> KeyEvent.KEYCODE_DPAD_UP
            Key.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            Key.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            Key.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            Key.OK -> KeyEvent.KEYCODE_DPAD_CENTER
            Key.BACK -> KeyEvent.KEYCODE_BACK
            Key.MENU -> KeyEvent.KEYCODE_MENU
            Key.HOME -> KeyEvent.KEYCODE_HOME
            Key.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            Key.NEXT_WALL -> KeyEvent.KEYCODE_TAB
            Key.VOL_UP, Key.VOL_DOWN, Key.MUTE -> return true
        }
        a.runOnUiThread {
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        return true
    }
}
