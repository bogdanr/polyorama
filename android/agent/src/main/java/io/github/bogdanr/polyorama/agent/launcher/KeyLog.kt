package io.github.bogdanr.polyorama.agent.launcher

import android.view.KeyEvent
import io.github.bogdanr.polyorama.core.remote.Key
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Every key event the launcher sees, mapped or not (GET /api/keys). Feeds the IR spikes of the
 * launcher plan: S-a (which unit hears which press, and how far apart in shared time) and S-b
 * (which remote keys reach apps at all, repeat and long-press behaviour).
 */
object KeyLog {
    private val lines = ArrayDeque<String>()

    fun add(e: KeyEvent, showMs: Long, mapped: Key?, note: String = "") = synchronized(lines) {
        val action = when (e.action) { KeyEvent.ACTION_DOWN -> "down"; KeyEvent.ACTION_UP -> "up"; else -> "multi" }
        lines.addLast(String.format(Locale.US, "%d %s %s %-24s scan=%d rep=%d long=%b dev=%d src=0x%x -> %s%s",
            showMs, SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(showMs)), action,
            KeyEvent.keyCodeToString(e.keyCode), e.scanCode, e.repeatCount, e.isLongPress, e.deviceId, e.source,
            mapped?.name ?: "system", if (note.isEmpty()) "" else " ($note)"))
        while (lines.size > 400) lines.removeFirst()
    }

    fun note(showMs: Long, msg: String) = synchronized(lines) {
        lines.addLast("$showMs ${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(showMs))} $msg")
        while (lines.size > 400) lines.removeFirst()
    }

    fun dump(): String = synchronized(lines) { lines.joinToString("\n", postfix = "\n") }

    /**
     * Remote keys the launcher consumes. Everything else (volume, Power, PRJ_* OEM keys…) goes to
     * the system as before. NEXT_WALL candidates are a guess until spike S-b lists the real keys.
     */
    fun map(code: Int): Key? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> Key.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
        // A game pad (Bluetooth devices plan v1, BT5): DualShock Cross / Circle / Options / R1.
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> Key.OK
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> Key.BACK
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_BUTTON_START -> Key.MENU
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> Key.PLAY_PAUSE
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_BUTTON_R1 -> Key.NEXT_WALL
        else -> null
    }
}
