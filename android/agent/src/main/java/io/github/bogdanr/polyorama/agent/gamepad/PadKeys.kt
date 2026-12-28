package io.github.bogdanr.polyorama.agent.gamepad

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.accessibility.AccessibilityEvent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.KeyLog
import io.github.bogdanr.polyorama.agent.launcher.Mouse
import io.github.bogdanr.polyorama.agent.launcher.QuickMenuActivity
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.KeyboardKeys

/**
 * The PS button, the PS4 way (Controller Live plan, CL2): press it anywhere, over any app, and
 * Polyorama's home comes back; hold it and a small quick menu opens over what is playing.
 *
 * Android turns the pad's PS (KEYCODE_BUTTON_MODE) into HOME by itself on release, so a hold could
 * never open anything; this key filter sees it first and keeps it (the only key it keeps). Every
 * other key goes on untouched: Circle is Back, Cross OK, Options Polyorama's menu, as Android
 * already maps them. Controller Live tests the PS button itself, so the filter lets it through there.
 *
 * The same filter keeps the IR remote to one projector over apps (owner 2026-12-04: with YouTube
 * on several projectors OK played one and paused another). Every projector's receiver hears every
 * press; our own screens already apply it only on the active wall, but an app in front (YouTube,
 * Plex) took it everywhere. Now a projector that isn't the active wall keeps the remote's keys from
 * the app in front ([remote]); the active wall's app gets them as before. Up held there opens the
 * wall picker over the app on every wall (then Left/Right/OK are the room's, as in the menu), so the
 * remote moves to another projector without leaving the app. Home stays room-wide (owner
 * 2026-11-14): every wall leaves its app, as before.
 *
 * A computer keyboard (Bluetooth, classic or BLE; keyboard plan KB, owner 2026-12-11) is the room's remote like
 * the pad: one keyboard on one projector commands the active wall, Esc and Backspace are Back, Enter is OK, 1-9 pick
 * the wall, and the keys that open Android things over the wall are kept ([KeyboardKeys]).
 *
 * Enabled by the agent itself ([ensureEnabled], it holds WRITE_SECURE_SETTINGS on our units).
 */
class PadKeys : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        service = this
        AgentLog.add("pad: PS key filter on")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (service === this) service = null
        return super.onUnbind(intent)
    }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && fromKeyboard(e)) synchronized(typed) { typed[e.downTime] = true }
        val taken = io.github.bogdanr.polyorama.agent.RemoteKeys.key(e) || ((!passThrough || e.keyCode in VOLUME) && key(this, e)) || remote(e)
        // A release goes where its press went, whatever changed in between. A press that went on and
        // lost its release repeats for ever (Cross on p3 kept "down" for 7 minutes, 2026-11-02, when
        // the remote's wall changed between press and release); a release whose press was kept still
        // acts in an app that acts on releases: YouTube for Android TV played/paused and moved on a
        // wall that wasn't the remote's (p6, 2026-12-04, every key logged as kept). PS: as decided.
        val id = (e.keyCode.toLong() shl 48) xor e.downTime
        return when (e.action) {
            KeyEvent.ACTION_DOWN -> synchronized(presses) { presses.getOrPut(id) { taken } }.let { first -> taken || first }
            KeyEvent.ACTION_UP -> if (e.keyCode == KeyEvent.KEYCODE_BUTTON_MODE) taken
                else synchronized(presses) { presses.remove(id) } ?: false
            else -> taken
        }
    }

    /** Whether each recent press (key code, downTime) was kept on its first down: its release follows it. */
    private val presses = object : LinkedHashMap<Long, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 64
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        const val HOLD_MS = 600L
        /** Controller Live is in front: PS is being tested, not pressed for home. */
        @Volatile var passThrough = false
        /** The filter while Android runs it: its global Back reaches an app in front ([io.github.bogdanr.polyorama.agent.apps.AppKeys]). */
        @Volatile var service: PadKeys? = null

        private val main = Handler(Looper.getMainLooper())
        /**
         * The remote's keys an app acts on. Power (the lamp, [io.github.bogdanr.polyorama.agent.PowerKey]),
         * volume (the room's, [VOLUME]), Home (room-wide: every wall leaves its app) and the
         * projector's own OEM keys (focus, keystone) are not here.
         */
        private val APP_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
        )

        /** Our screens that are resumed (main thread): while one is, the key is ours and our screen decides. */
        private val ours = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
        private var keptDown = 0L

        /** A screen of ours is in front (the launcher, settings, the black screen): no app is. */
        fun oursInFront(): Boolean = synchronized(ours) { ours.isNotEmpty() }
        /** The press fed to the room while the picker is open, and how often it repeated. */
        private var fedDown = -1L
        private var fedRepeat = 0
        /** The Up being held on the active wall (its downTime), for [UP_HOLD_MS]. */
        private var upDown = -1L
        private const val UP_HOLD_MS = 600L
        private val upHeld = Runnable {
            val svc = AgentService.instance ?: return@Runnable
            KeyLog.note(System.currentTimeMillis(), "remote Up held over an app: wall picker")
            svc.cluster.pickOver()
            main.postDelayed({ svc.lamp.nudge() }, 250) // walls dark for this video light at once (VideoRoom), once the picker is in the state
        }

        /**
         * A remote key while an app is in front (main or key thread; true = the app doesn't get it).
         * Our own screens get every key as before (the cluster pools them, the launcher draws the
         * picker). No cluster, no active wall yet, or alone: the key goes on, so a projector by
         * itself is never deaf.
         *  - The wall picker is open: the key is the room's, from every wall (the pool counts one
         *    IR press heard by three projectors once), and no app gets it.
         *  - The active wall: the app gets it, but Up held [UP_HOLD_MS] opens the picker (the first
         *    Up still reaches the app; its repeats don't, so holding doesn't scroll the app).
         *  - Another wall: the app doesn't get it.
         */
        private fun remote(e: KeyEvent): Boolean {
            if (synchronized(ours) { ours.isNotEmpty() }) return false
            val svc = AgentService.instance ?: return false
            // A key into an app is a person at this wall: without this, walls with no IR decoder
            // (H726) counted down to the lamp-off while someone browsed Plex (plan lamp-trust v1, F4).
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && svc.lamp.lit) svc.lamp.touch("remote key")
            if (e.keyCode !in APP_KEYS) return false
            val v = runCatching { svc.cluster.view() }.getOrNull() ?: return false
            if (v.active < 0) return false
            val here = v.active == svc.cluster.prefs.wall
            if (v.clustered && v.state.picker) {
                main.removeCallbacks(upHeld)
                val k = KeyLog.map(e.keyCode)
                if (k != null && e.action == KeyEvent.ACTION_DOWN) {
                    if (e.downTime == fedDown) fedRepeat++ else { fedDown = e.downTime; fedRepeat = 0 }
                    // The Up that opened the picker is still held: its repeats are not a second press.
                    val repeat = if (e.downTime == upDown) 1 else maxOf(fedRepeat, e.repeatCount)
                    svc.cluster.local(k, repeat, e.isLongPress, e.eventTime)
                }
                return true
            }
            if (here) {
                if (e.keyCode != KeyEvent.KEYCODE_DPAD_UP || !v.clustered || v.live.size < 2) return false
                when (e.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (e.downTime == upDown) return true // held: repeats stay here
                        upDown = e.downTime
                        main.removeCallbacks(upHeld)
                        main.postDelayed(upHeld, UP_HOLD_MS)
                    }
                    KeyEvent.ACTION_UP -> if (e.downTime == upDown) main.removeCallbacks(upHeld)
                }
                return false
            }
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && e.downTime != keptDown) {
                keptDown = e.downTime
                KeyLog.note(System.currentTimeMillis(), "remote ${KeyEvent.keyCodeToString(e.keyCode)} kept from the app: wall ${v.active + 1} is active")
            }
            return true
        }

        /** Pad keys for another wall, in order, off the key thread (each one is a peer call). */
        private val relay = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "pad-relay") }
        /** The last relayed down (downTime, repeat) and PS up, so a late filter call isn't sent twice. */
        private var sentDown = 0L
        private var sentRepeat = -1
        private var sentUp = 0L
        private var app: Context? = null
        /** downTime of the press being handled, and whether its up was seen: one press, one action. */
        private var pressDown = 0L
        private var upDone = true
        private var held = false
        private val hold = Runnable {
            held = true
            KeyLog.note(System.currentTimeMillis(), "pad PS held: quick menu")
            open(QuickMenuActivity::class.java, Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        /**
         * One key event (main thread), from the filter or a screen of ours. The pad is the room's
         * remote, like the IR one: while the remote commands this wall its keys work here as Android
         * maps them (PS: [ps]); while it commands another wall every pad key goes there instead
         * (Cross OK, Circle Back, Options menu, PS Home, R1 next wall) and nothing happens here.
         */
        private fun key(ctx: Context, e: KeyEvent): Boolean {
            // A mouse button Android turned into a key (the right or a side one as Back): on our screens only the left one
            // and the wheel do anything, children press the others by accident (owner 2026-12-24).
            if (e.isFromSource(InputDevice.SOURCE_MOUSE) && e.keyCode in MOUSE_KEYS && oursInFront()) return true
            VOLUME[e.keyCode]?.let { return volume(it, e) }
            val mode = e.keyCode == KeyEvent.KEYCODE_BUTTON_MODE
            // A computer keyboard is the room's remote too (keyboard plan KB2): its own keys first (KB4, KB5).
            val kb = !mode && fromKeyboard(e)
            if (kb) keyboard(ctx, e)?.let { return it }
            if (kb && KeyboardKeys.key(e.keyCode) == null) return false   // letters, Space…: this wall's screen or app
            // Something is typed on this wall (Tastez, a text field of ours): Enter, Esc, arrows and Backspace stay with
            // the letters, never relayed to the active wall (plan typing-v1).
            if (kb && oursInFront() && typing()) return false
            if (!mode && !kb && !fromPad(e)) return false
            val svc = AgentService.instance
            val v = svc?.let { runCatching { it.cluster.view() }.getOrNull() }
            if (svc == null || v == null || v.active < 0 || v.active == svc.cluster.prefs.wall) return mode && ps(ctx, e)
            if (e.action == KeyEvent.ACTION_DOWN) svc.lamp.touch(if (kb) "keyboard" else "pad")
            val k = when {
                mode -> if (e.action == KeyEvent.ACTION_UP && e.downTime != sentUp) { sentUp = e.downTime; Key.HOME } else null
                e.action != KeyEvent.ACTION_DOWN || (e.downTime == sentDown && e.repeatCount == sentRepeat) -> null
                else -> (if (kb) KeyboardKeys.key(e.keyCode) else PAD_KEYS[e.keyCode])?.also { sentDown = e.downTime; sentRepeat = e.repeatCount }
            } ?: return true
            val repeat = if (mode) 0 else e.repeatCount
            val long = e.isLongPress
            // A keyboard speaks the remote's words in lessons (Back, OK); a pad the DualShock's.
            val input = if (kb) io.github.bogdanr.polyorama.core.tutorial.Input.REMOTE else io.github.bogdanr.polyorama.core.tutorial.Input.DS4
            relay.execute {
                val why = try { svc.server?.padKey(k, repeat, long, input) ?: return@execute } catch (ex: Exception) { ex.message }
                AgentLog.add("${if (kb) "keyboard" else "pad"}: ${k.name.lowercase()} for wall ${v.active + 1} not sent: $why")
            }
            return true
        }

        /**
         * The remote's volume keys (volume plan v2), from any remote, over any app: the room's
         * volume, through the cluster remote like any key, so one IR press heard by three projectors
         * is one step for all of them. Android never sees them (no per-projector change, no bar).
         * Without the service (agent starting) they go on to Android as before.
         */
        private val VOLUME = mapOf(
            KeyEvent.KEYCODE_VOLUME_UP to Key.VOL_UP, KeyEvent.KEYCODE_VOLUME_DOWN to Key.VOL_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE to Key.MUTE,
        )

        private fun volume(k: Key, e: KeyEvent): Boolean {
            val svc = AgentService.instance ?: return false
            if (e.action == KeyEvent.ACTION_DOWN) svc.cluster.local(k, e.repeatCount, e.isLongPress, e.eventTime)
            return true
        }

        private val MOUSE_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_FORWARD, KeyEvent.KEYCODE_MENU)

        private val PAD_KEYS = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to Key.UP, KeyEvent.KEYCODE_DPAD_DOWN to Key.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to Key.LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to Key.RIGHT,
            KeyEvent.KEYCODE_BUTTON_A to Key.OK, KeyEvent.KEYCODE_DPAD_CENTER to Key.OK,
            KeyEvent.KEYCODE_BUTTON_B to Key.BACK, KeyEvent.KEYCODE_BUTTON_START to Key.MENU,
            KeyEvent.KEYCODE_BUTTON_R1 to Key.NEXT_WALL,
        )

        /** When the last keys were pressed that the filter saw on a computer keyboard (a [KeyEvent.getDownTime]). */
        private val typed = object : LinkedHashMap<Long, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 64
        }

        /**
         * A computer keyboard, Bluetooth or USB (keyboard plan KB2): external and alphabetic. The projector's own IR
         * receiver and button (internal) and a pad (not alphabetic) are not; a BT remote with a full keyboard report
         * would be, and then it acts like a keyboard (the room's remote, from the one projector that hears it).
         *
         * Android 11 hands a key that went through a key filter (ours, [onKeyEvent]) to the screen without its device
         * (id -1; p6, 2026-12-24): the filter saw it with one, so it is asked by the press's own time ([typed]).
         */
        fun fromKeyboard(e: KeyEvent): Boolean {
            if (!e.isFromSource(InputDevice.SOURCE_KEYBOARD) || e.isFromSource(InputDevice.SOURCE_GAMEPAD)) return false
            if (e.deviceId == -1) return synchronized(typed) { typed.containsKey(e.downTime) }
            val d = InputDevice.getDevice(e.deviceId) ?: return false
            return !d.isVirtual && d.isExternal && d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        }

        /**
         * A keyboard's own keys, before the relay (keyboard plan KB4, KB5). True = kept (never reaches Android or the
         * app), false = goes on, null = not one of them.
         *  - Keys a remote doesn't have that open something over the wall (calculator, mail, Alt+Tab, Meta+…): kept.
         *  - 1-9: the wall with that number takes the remote, unless something is being typed.
         *  - Backspace over an app: Back, unless something is being typed (our screens: [PsWindow] makes it Back).
         */
        private fun keyboard(ctx: Context, e: KeyEvent): Boolean? {
            val down = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
            if (KeyboardKeys.isHome(e.keyCode)) {
                if (down) keyboardHome(ctx)
                return true
            }
            if (KeyboardKeys.swallowed(e.keyCode, e.metaState)) {
                if (down) KeyLog.note(System.currentTimeMillis(), "keyboard ${KeyEvent.keyCodeToString(e.keyCode)} kept from Android")
                return true
            }
            KeyboardKeys.wall(e.keyCode, e.metaState)?.let { n ->
                if (typing()) return null
                if (down) pickWall(n)
                return true
            }
            if (e.keyCode == KeyEvent.KEYCODE_DEL && !oursInFront()) {
                val svc = AgentService.instance
                val v = svc?.let { runCatching { it.cluster.view() }.getOrNull() }
                val here = v == null || v.active < 0 || v.active == svc.cluster.prefs.wall
                if (!here || typing()) return null   // another wall: relayed as Back; typing: the app's
                if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) service?.performGlobalAction(GLOBAL_ACTION_BACK)
                return true
            }
            return null
        }

        /** Something is being typed: a text field of ours has the focus, our PIN pad is open, or the app's input focus is editable. */
        private fun typing(): Boolean {
            if (digitsTaken) return true
            val front = synchronized(ours) { ours.firstOrNull() }
            if (front != null) return front.currentFocus?.onCheckIsTextEditor() == true
            return try {
                service?.rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true
            } catch (_: Exception) { false }
        }

        /**
         * The Windows key (owner 2026-12-12): the remote's Home. Over anything on this wall when the remote commands it
         * (our launcher's HOME intent is a Home press for the whole room, as PS does); else sent to the wall it commands.
         * Lamp off: it lights the lamp, like any remote key, and does nothing else.
         */
        private fun keyboardHome(ctx: Context) {
            val svc = AgentService.instance
            val lamp = svc?.lamp
            if (lamp != null && !lamp.lit) { lamp.remoteKey(); return }
            val v = svc?.let { runCatching { it.cluster.view() }.getOrNull() }
            if (svc != null && v != null && v.active >= 0 && v.active != svc.cluster.prefs.wall) {
                svc.lamp.touch("keyboard")
                relay.execute {
                    val why = try { svc.server?.padKey(Key.HOME, 0, false, io.github.bogdanr.polyorama.core.tutorial.Input.REMOTE) ?: return@execute } catch (ex: Exception) { ex.message }
                    AgentLog.add("keyboard: home for wall ${v.active + 1} not sent: $why")
                }
                return
            }
            lamp?.touch("keyboard")
            app = ctx.applicationContext
            if (QuickMenuActivity.open) QuickMenuActivity.closeAll()
            KeyLog.note(System.currentTimeMillis(), "keyboard Windows key: home")
            open(null, Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        /** Set while a screen of ours takes digits itself (the PIN pad): 1-9 type, they don't pick a wall. */
        @Volatile var digitsTaken = false

        /** This wall takes the remote and shows its number: [who] (the mouse) clicked on it. */
        fun takeRemote(who: String) { AgentService.instance?.let { pickWall(it.cluster.prefs.wall, who) } }

        /** Keyboard 1-9 (KB4): wall [n] (0-based) takes the remote and shows its number, as the pad's wall arrows do. */
        private fun pickWall(n: Int, who: String = "keyboard") {
            val svc = AgentService.instance ?: return
            relay.execute {
                try {
                    val v = svc.cluster.view()
                    if (n !in v.live) { KeyLog.note(System.currentTimeMillis(), "$who ${n + 1}: no such wall awake"); return@execute }
                    svc.lamp.touch(who)
                    KeyLog.note(System.currentTimeMillis(), "$who ${n + 1}: wall ${n + 1} takes the remote")
                    svc.cluster.quietTarget(n)
                    if (svc.server?.onWall(n, "/api/midi/remote?arrived=1") == null && n == svc.cluster.prefs.wall)
                        io.github.bogdanr.polyorama.agent.midi.PadRemote.arrived(svc)
                } catch (ex: Exception) {
                    AgentLog.add("$who: wall ${n + 1}: ${ex.message}")
                }
            }
        }

        /**
         * A keyboard key as the remote key our screens were written for (KB3): Esc and Backspace = Back, Enter = OK,
         * except while a text field has the focus (the Wi-Fi password). The event is otherwise the same.
         */
        private fun forScreens(a: Activity, e: KeyEvent): KeyEvent {
            val code = KeyboardKeys.forScreens(e.keyCode) ?: return e
            if (!fromKeyboard(e) || a.currentFocus?.onCheckIsTextEditor() == true) return e
            return KeyEvent(e.downTime, e.eventTime, e.action, code, e.repeatCount, e.metaState, e.deviceId, e.scanCode, e.flags, e.source)
        }

        /** The DS4's D-pad is a hat: Android makes it D-pad keys in the screen in front, from the pad's device. */
        private fun fromPad(e: KeyEvent): Boolean {
            if (e.isFromSource(InputDevice.SOURCE_GAMEPAD)) return true
            val d = InputDevice.getDevice(e.deviceId) ?: return false
            return d.supportsSource(InputDevice.SOURCE_GAMEPAD) || d.supportsSource(InputDevice.SOURCE_JOYSTICK)
        }

        /**
         * One PS key event (main thread), from the key filter or from the screen in front when the
         * filter missed it. Android gives a filter 500 ms; a busy main thread (the launcher starting)
         * let PS through on p3 (2026-11-02), Android made it MENU, MENU opened the HY300's Settings, and
         * Settings turned the filter off: PS then did nothing anywhere. A late filter call for a press the
         * screen already handled is dropped by its downTime.
         */
        private fun ps(ctx: Context, e: KeyEvent): Boolean {
            app = ctx.applicationContext
            val lamp = AgentService.instance?.lamp
            when (e.action) {
                KeyEvent.ACTION_DOWN -> if (e.downTime != pressDown) {
                    pressDown = e.downTime; upDone = false; held = false
                    // Lamp off: PS lights it, like any remote key, and does nothing else.
                    if (lamp != null && !lamp.lit) { lamp.remoteKey(); upDone = true; return true }
                    lamp?.touch("pad PS")
                    main.postDelayed(hold, HOLD_MS)
                }
                KeyEvent.ACTION_UP -> if (e.downTime == pressDown && !upDone) {
                    upDone = true
                    main.removeCallbacks(hold)
                    if (!held) {
                        if (QuickMenuActivity.open) QuickMenuActivity.closeAll()
                        KeyLog.note(System.currentTimeMillis(), "pad PS: home")
                        // the same as the remote's Home: our launcher (the default HOME) closes its menus
                        open(null, Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
            }
            return true
        }

        private fun open(cls: Class<*>?, flags: Int) {
            val c = app ?: return
            try {
                val i = if (cls == null) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(c.packageName)
                else Intent(c, cls)
                c.startActivity(i.addFlags(flags))
            } catch (ex: Exception) {
                AgentLog.add("pad: PS can't open ${cls?.simpleName ?: "home"}: ${ex.message}")
            }
        }

        private var guarding = false

        /**
         * Our own screens take PS themselves too, so a press the filter missed (or one while the filter
         * is off) is still PS and never an unhandled key that Android turns into MENU.
         */
        fun guardScreens(app: Application) {
            if (guarding) return
            guarding = true
            app.registerActivityLifecycleCallbacks(screens)
        }

        private val screens = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                synchronized(ours) { ours.add(a) }
                io.github.bogdanr.polyorama.agent.apps.AppKeys.resumed(a)
                val w = a.window ?: return
                val cb = w.callback ?: return
                if (cb !is PsWindow) w.callback = PsWindow(a, cb)
                Mouse.resumed(a)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {
                synchronized(ours) { ours.remove(a) }
                io.github.bogdanr.polyorama.agent.apps.AppKeys.paused(a)
            }
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) { synchronized(ours) { ours.remove(a) } }
        }

        private class PsWindow(private val a: Activity, private val inner: Window.Callback) : Window.Callback by inner {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean =
                (!passThrough && key(a, e)) || inner.dispatchKeyEvent(forScreens(a, e))
            override fun dispatchTouchEvent(e: MotionEvent): Boolean { Mouse.seen(a, e); return inner.dispatchTouchEvent(e) }
            override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean { Mouse.seen(a, e); return inner.dispatchGenericMotionEvent(e) }
        }

        private const val REFUSED_MAX = 5
        private const val REFUSED_WINDOW_MS = 60_000L
        /** When we last put the filter back (main thread only); [REFUSED_MAX] in a minute = Android refuses it. */
        private val writes = ArrayList<Long>()
        private var gaveUp = false
        /**
         * After giving up, try again this much later: a burst of drops passes (p7, ADT-3, 2026-12-04:
         * dropped five times in 7 s while its Wi-Fi went away, then left off, and every remote volume
         * key there went to Android and drew Android's own bar beside the room's).
         */
        private const val RETRY_MS = 5 * 60_000L

        /**
         * Turns the filter on in Android's accessibility settings when we may write them. Checked again
         * a few times: right after an install Android hasn't rescanned the package yet and drops the
         * entry as unknown (p3, 2026-11-02). And watched: the HY300's own Settings app (the remote's
         * settings key) wipes every enabled accessibility service when it opens; put ours back.
         */
        fun ensureEnabled(ctx: Context) {
            val h = Handler(Looper.getMainLooper())
            for (ms in longArrayOf(0, 5_000, 20_000, 60_000)) h.postDelayed({ enableNow(ctx) }, ms)
            val again = Runnable { enableNow(ctx) }
            val watch = object : android.database.ContentObserver(h) {
                override fun onChange(selfChange: Boolean) { h.removeCallbacks(again); h.postDelayed(again, 500) }
            }
            val cr = ctx.contentResolver
            cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, watch)
            cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, watch)
        }

        private fun enableNow(ctx: Context) {
            if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
                AgentLog.add("pad: PS key filter off (no WRITE_SECURE_SETTINGS)")
                return
            }
            val me = ComponentName(ctx, PadKeys::class.java).flattenToString()
            val cr = ctx.contentResolver
            try {
                val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                val list = cur.split(':').filter { it.isNotBlank() }
                if (me in list && Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1) return
                // Android 13+ drops a sideloaded app's service at once while ACCESS_RESTRICTED_SETTINGS
                // is denied; putting it back after every drop was a 2 Hz loop on p4 (2026-11-02).
                val now = SystemClock.elapsedRealtime()
                writes.removeAll { now - it > REFUSED_WINDOW_MS }
                if (writes.size >= REFUSED_MAX) {
                    if (!gaveUp) {
                        AgentLog.add("pad: Android keeps turning the PS key filter off; trying again in ${RETRY_MS / 60_000} min (appops ACCESS_RESTRICTED_SETTINGS allow?)")
                        Handler(Looper.getMainLooper()).postDelayed({ writes.clear(); gaveUp = false; enableNow(ctx) }, RETRY_MS)
                    }
                    gaveUp = true
                    return
                }
                writes.add(now)
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list.filter { it != me } + me).joinToString(":"))
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                AgentLog.add("pad: PS key filter enabled in settings")
            } catch (e: Exception) {
                AgentLog.add("pad: PS key filter not enabled: ${e.message}")
            }
        }
    }
}
