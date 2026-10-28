package io.github.bogdanr.polyorama.agent

import android.app.Activity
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

    fun attach(a: Activity) { screen = a }

    fun detach(a: Activity) { if (screen === a) screen = null }

    /** True when a wall screen is in front and took the key. */
    fun press(k: Key): Boolean {
        val a = screen ?: return false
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
        }
        a.runOnUiThread {
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        return true
    }
}
