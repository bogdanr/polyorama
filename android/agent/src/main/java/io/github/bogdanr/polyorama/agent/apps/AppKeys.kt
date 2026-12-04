package io.github.bogdanr.polyorama.agent.apps

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.gamepad.PadKeys
import io.github.bogdanr.polyorama.core.remote.Key
import java.io.File
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keys for an app in front of this wall (SMC-PAD plan PD2): the pad's (and a DualShock's relayed) arrows, OK, Back and
 * play/pause reach YouTube or Plex as this projector's own IR remote does. The IR remote and a DualShock on this wall need
 * nothing (Android hands their keys to the window in front); a key that came as a call (another wall's pad, MIDI) has no
 * input device, so it is put into Android's input here:
 * - Back: the key filter's global Back (an accessibility action: no root, instant);
 * - arrows and OK on Android 13+: its global D-pad actions;
 * - otherwise a root shell kept open (`cmd input keyevent`, ~50 ms a key; no root = only Back and Home reach the app).
 */
object AppKeys {
    /** Our screens resumed now (the activity callbacks [PadKeys] already watches), and when the last one left. */
    private val resumed = AtomicInteger()
    @Volatile private var leftAt = 0L

    fun resumed(@Suppress("UNUSED_PARAMETER") a: Activity) {
        if (resumed.incrementAndGet() == 1) for (l in forward) runCatching { l() }
    }

    /** Told (main thread) when one of our screens comes forward after none was: the Kinect's rate goes back up at once. */
    private val forward = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    fun onForward(l: () -> Unit) { forward += l }
    fun paused(@Suppress("UNUSED_PARAMETER") a: Activity) {
        if (resumed.decrementAndGet() < 0) resumed.set(0)
        leftAt = SystemClock.elapsedRealtime()
    }

    /**
     * Another app is in front: none of our screens is resumed (one closing into another resumes well within
     * [SETTLE_MS]) and the launcher isn't either (its own mark, should the callbacks have come late).
     */
    val foreign: Boolean
        get() = resumed.get() == 0 && HomeActivity.current == null && SystemClock.elapsedRealtime() - leftAt > SETTLE_MS

    private val KEYCODES = mapOf(
        Key.UP to KeyEvent.KEYCODE_DPAD_UP, Key.DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
        Key.LEFT to KeyEvent.KEYCODE_DPAD_LEFT, Key.RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        Key.OK to KeyEvent.KEYCODE_DPAD_CENTER, Key.BACK to KeyEvent.KEYCODE_BACK,
        Key.PLAY_PAUSE to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    )

    /** Android 13's global D-pad actions (AccessibilityService.GLOBAL_ACTION_DPAD_*), by value: we compile against 34 but run on 30. */
    private val GLOBAL = mapOf(Key.UP to 16, Key.DOWN to 17, Key.LEFT to 18, Key.RIGHT to 19, Key.OK to 20)

    /**
     * [k] for the app in front; false = not ours to give (our screen is in front, or a key apps don't take here),
     * so the caller does what it did before. Never blocks: the root shell is fed on its own thread.
     */
    fun press(k: Key): Boolean {
        val code = KEYCODES[k] ?: return false
        if (!foreign) return false
        val filter = PadKeys.service
        if (k == Key.BACK && filter != null && filter.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) return true
        if (Build.VERSION.SDK_INT >= 33 && filter != null) GLOBAL[k]?.let { if (filter.performGlobalAction(it)) return true }
        if (!rooted) return false
        // a held arrow's repeats are dropped while earlier keys still wait (as the pad's remote does)
        if (waiting.get() > 2) return true
        waiting.incrementAndGet()
        shellThread.execute {
            try { send("cmd input keyevent $code 2>/dev/null || input keyevent $code") } finally { waiting.decrementAndGet() }
        }
        return true
    }

    private val rooted: Boolean get() = File(Sys.SU).exists()
    private val waiting = AtomicInteger()
    private val shellThread = Executors.newSingleThreadExecutor { r -> Thread(r, "app-keys").apply { isDaemon = true } }
    private var shell: Process? = null
    private var input: OutputStreamWriter? = null

    /** One line into the root shell (opened on first use, opened again when it died). Only on [shellThread]. */
    private fun send(line: String) {
        for (attempt in 0..1) {
            try {
                val w = input?.takeIf { shell?.isAlive == true } ?: open()
                w.write(line + "\n")
                w.flush()
                return
            } catch (e: Exception) {
                close()
                if (attempt == 1) AgentLog.add("apps: key into the app failed: ${e.message}")
            }
        }
    }

    private fun open(): OutputStreamWriter {
        close()
        val p = ProcessBuilder(Sys.SU).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
        val w = OutputStreamWriter(p.outputStream)
        w.write(MagiskQuiet.prefix() + "\n")
        w.flush()
        shell = p
        input = w
        AgentLog.add("apps: root shell for keys into apps opened")
        return w
    }

    private fun close() {
        runCatching { input?.close() }
        runCatching { shell?.destroy() }
        input = null
        shell = null
    }

    private const val SETTLE_MS = 1_500L
}
