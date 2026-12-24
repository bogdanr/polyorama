package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Dark
import io.github.bogdanr.polyorama.agent.archeology.ArchInput
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.agent.scene.VarmintsInput
import io.github.bogdanr.polyorama.core.remote.MouseTravel
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.Scenes

/**
 * A mouse or a keyboard's touchpad on this projector (plan mouse v1, owner 2026-12-24). It works on the wall it is
 * plugged into: the menu ([HomeMouse]), light painting ([PaintActivity]) and archaeology's artefact. Only the left button
 * and the wheel do anything: children press the right one by accident, so it is never Back.
 *
 * Android's arrow shows on our screens only while the mouse moves ([seen]).
 */
object Mouse {
    /** A screen that draws the mouse itself: no arrow over it. */
    interface OwnCursor

    /** The arrow goes this long after the last move. */
    const val HIDE_MS = 3000L
    private const val TOUCH_EVERY_MS = 5000L
    private const val SONY = 0x054C

    private val main = Handler(Looper.getMainLooper())
    private val travel = MouseTravel()
    private var screen: java.lang.ref.WeakReference<Activity>? = null
    private var shown = false
    private var touchedAt = 0L
    private val hide = Runnable { screen?.get()?.let { icon(it, false) } }

    /** From a mouse or a touchpad; not a DualShock's touch surface, which Android takes for a mouse too. */
    fun from(e: MotionEvent): Boolean {
        if (!e.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        if (e.deviceId >= 0) return e.device?.vendorId != SONY
        // Android 11 loses the device in our key filter ([gamepad.PadKeys.fromKeyboard]): then any real mouse here will do.
        return InputDevice.getDeviceIds().any { id ->
            InputDevice.getDevice(id)?.let { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_MOUSE) && it.vendorId != SONY } == true
        }
    }

    /** The lamp is off: the mouse does nothing (the bench's "awake", `POST /api/perf?action=awake`, tries it on a dark wall). */
    val asleep get() = Dark.on && !SceneView.benchAwake

    /** The left button is what is down (none named: `input mouse`, the tests' way in). */
    fun left(e: MotionEvent): Boolean = e.buttonState == 0 || e.buttonState and MotionEvent.BUTTON_PRIMARY != 0

    /** A screen of ours came to the front: no arrow until the mouse moves. */
    fun resumed(a: Activity) {
        screen = java.lang.ref.WeakReference(a)
        icon(a, false)
    }

    /** Every pointer event of our screens, before the screen gets it (main thread). */
    fun seen(a: Activity, e: MotionEvent) {
        if (!from(e)) return
        val moved = travel.moved(e.rawX, e.rawY)
        if (!moved && e.actionMasked != MotionEvent.ACTION_DOWN && e.actionMasked != MotionEvent.ACTION_SCROLL) return
        main.removeCallbacks(hide)
        screen = java.lang.ref.WeakReference(a)
        if (asleep) return
        icon(a, a !is OwnCursor)
        main.postDelayed(hide, HIDE_MS)
        // Somebody is here: the lamp's auto-off counts from now. A mouse never lights a lamp that is off.
        val now = SystemClock.elapsedRealtime()
        if (now - touchedAt > TOUCH_EVERY_MS) {
            touchedAt = now
            AgentService.instance?.lamp?.let { if (it.lit) it.touch("mouse") }
        }
    }

    private fun icon(a: Activity, show: Boolean) {
        val v = a.window?.peekDecorView() ?: return
        if (show == shown && (v.pointerIcon == null) == show) return
        shown = show
        v.pointerIcon = if (show) null else PointerIcon.getSystemIcon(a, PointerIcon.TYPE_NULL)
    }
}

/**
 * The mouse on the launcher. On the open menu: pointing at an item gives it the focus, a click opens it, a click on a
 * mood opens that mood, the wheel goes along the row. On archaeology with the menu closed: a drag turns the artefact, the
 * wheel zooms it. On the creatures: [VarmintsInput]. A click on a wall the remote doesn't command brings the remote here.
 */
class HomeMouse(private val menu: MenuView, private val cluster: () -> Cluster?, private val wake: () -> Unit, private val takeRemote: () -> Unit) {
    private val travel = MouseTravel()
    private var wheel = 0f
    private var down: Pair<Int, Int>? = null
    private var pressed = false
    private var onCreature = false
    private var dragX = Float.NaN
    private var dragged = 0f

    private val onMenu get() = menu.visibility == android.view.View.VISIBLE

    private fun onArtefact(): Boolean {
        val s = cluster()?.view()?.state ?: return false
        return s.overlay == Overlay.SCENE && s.scene == Scenes.ARCHEOLOGY.id && !s.menu && !s.picker
    }

    /** The creatures' scene with the menu closed: the nearest one comes to the mouse (plan varmints v3). */
    private fun creatures(e: MotionEvent): Boolean = at(e) { x, y -> VarmintsInput.mouse(x, y) }

    /** Where on the picture. The menu has no size of its own until it was open once: then the whole window counts. */
    private inline fun at(e: MotionEvent, f: (Float, Float) -> Boolean): Boolean {
        val v = if (menu.width > 0) menu else menu.rootView
        return v.width > 0 && f((e.x / v.width).coerceIn(0f, 1f), (e.y / v.height).coerceIn(0f, 1f))
    }

    /** Hover and the wheel; true = it was the mouse's (nothing else acts on it). */
    fun generic(e: MotionEvent): Boolean {
        if (!Mouse.from(e)) return false
        if (Mouse.asleep) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> if (travel.moved(e.x, e.y) && !creatures(e) && onMenu) menu.hit(e.x, e.y)?.let { (page, card) ->
                if (card in 0 until MenuView.MORE && (card != menu.focus || menu.onBar)) cluster()?.point(page, card, false, e.eventTime)
            }
            MotionEvent.ACTION_SCROLL -> scroll(e)
        }
        return true
    }

    private fun scroll(e: MotionEvent) {
        val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL).let { if (it != 0f) it else -e.getAxisValue(MotionEvent.AXIS_HSCROLL) }
        if (v == 0f || VarmintsInput.wheel(if (v < 0) 1 else -1)) return
        if (onMenu) {
            // Down = on along the row. A touchpad sends parts of a notch: they add up.
            wheel = if (wheel * -v < 0f) -v else wheel - v
            val steps = wheel.toInt()
            if (steps == 0) return
            wheel -= steps
            val n = menu.rows.getOrNull(menu.pageIndex)?.size ?: return
            if (n > 0) cluster()?.let { c -> c.point(menu.pageIndex, (c.view().state.focusOn(menu.pageIndex) + steps).coerceIn(0, n - 1), false, e.eventTime) }
        } else if (onArtefact()) { ArchInput.wheel(v.toDouble()); wake() }
    }

    /** The left button: a click is a press and a release on the same thing. */
    fun touch(e: MotionEvent): Boolean {
        if (!Mouse.from(e)) return false
        if (Mouse.asleep) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = Mouse.left(e)
                onCreature = pressed && at(e) { x, y -> VarmintsInput.press(x, y) }
                down = if (pressed && onMenu) menu.hit(e.x, e.y) else null
                dragX = if (pressed && onArtefact()) e.x else Float.NaN
                dragged = 0f
            }
            MotionEvent.ACTION_MOVE -> if (dragX.isNaN()) creatures(e) else if (menu.width > 0) {
                val d = (e.x - dragX) / menu.width
                dragX = e.x
                dragged += kotlin.math.abs(d)
                if (d != 0f) { ArchInput.drag(d.toDouble()); wake() }
            }
            MotionEvent.ACTION_UP -> {
                if (onCreature) { onCreature = false; VarmintsInput.release() } else if (pressed) up(e)
                pressed = false; down = null; dragX = Float.NaN
            }
            MotionEvent.ACTION_CANCEL -> { if (onCreature) VarmintsInput.release(); onCreature = false; pressed = false; down = null; dragX = Float.NaN }
        }
        return true
    }

    private fun up(e: MotionEvent) {
        val c = cluster() ?: return
        val v = c.view()
        if (v.clustered && v.active >= 0 && v.active != c.prefs.wall) { if (dragged < CLICK_MAX) takeRemote(); return }
        val at = down ?: return
        if (!onMenu || menu.hit(e.x, e.y) != at) return
        val (page, card) = at
        when {
            card < 0 -> c.point(page, -1, false, e.eventTime)
            card >= MenuView.MORE -> c.point(page, card - MenuView.MORE, false, e.eventTime)
            else -> c.point(page, card, true, e.eventTime)
        }
    }

    private companion object {
        /** A button that moved less than this share of the wall was a click, not a drag. */
        const val CLICK_MAX = 0.01f
    }
}
