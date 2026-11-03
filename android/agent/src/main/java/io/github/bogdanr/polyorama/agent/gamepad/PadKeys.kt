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
import android.view.Window
import android.view.accessibility.AccessibilityEvent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.KeyLog
import io.github.bogdanr.polyorama.agent.launcher.QuickMenuActivity
import io.github.bogdanr.polyorama.core.remote.Key

/**
 * The PS button, the PS4 way (Controller Live plan, CL2): press it anywhere, over any app, and
 * Polyorama's home comes back; hold it and a small quick menu opens over what is playing.
 *
 * Android turns the pad's PS (KEYCODE_BUTTON_MODE) into HOME by itself on release, so a hold could
 * never open anything; this key filter sees it first and keeps it (the only key it keeps). Every
 * other key goes on untouched: Circle is Back, Cross OK, Options Polyorama's menu, as Android
 * already maps them. Controller Live tests the PS button itself, so the filter lets it through there.
 *
 * Enabled by the agent itself ([ensureEnabled], it holds WRITE_SECURE_SETTINGS on our units).
 */
class PadKeys : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        AgentLog.add("pad: PS key filter on")
    }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        val taken = (!passThrough || e.keyCode in VOLUME) && key(this, e)
        // A release always goes on (but PS's, whose press never does): Android drops a release it never
        // saw pressed, while a press that went on and lost its release repeats for ever (Cross on p3 kept
        // "down" for 7 minutes, 2026-11-02, when the remote's wall changed between press and release).
        return taken && (e.action != KeyEvent.ACTION_UP || e.keyCode == KeyEvent.KEYCODE_BUTTON_MODE)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        const val HOLD_MS = 600L
        /** Controller Live is in front: PS is being tested, not pressed for home. */
        @Volatile var passThrough = false

        private val main = Handler(Looper.getMainLooper())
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
            VOLUME[e.keyCode]?.let { return volume(it, e) }
            val mode = e.keyCode == KeyEvent.KEYCODE_BUTTON_MODE
            if (!mode && !fromPad(e)) return false
            val svc = AgentService.instance
            val v = svc?.let { runCatching { it.cluster.view() }.getOrNull() }
            if (svc == null || v == null || v.active < 0 || v.active == svc.cluster.prefs.wall) return mode && ps(ctx, e)
            if (e.action == KeyEvent.ACTION_DOWN) svc.lamp.touch("pad")
            val k = when {
                mode -> if (e.action == KeyEvent.ACTION_UP && e.downTime != sentUp) { sentUp = e.downTime; Key.HOME } else null
                e.action != KeyEvent.ACTION_DOWN || (e.downTime == sentDown && e.repeatCount == sentRepeat) -> null
                else -> PAD_KEYS[e.keyCode]?.also { sentDown = e.downTime; sentRepeat = e.repeatCount }
            } ?: return true
            val repeat = if (mode) 0 else e.repeatCount
            val long = e.isLongPress
            relay.execute {
                val why = try { svc.server?.padKey(k, repeat, long) ?: return@execute } catch (ex: Exception) { ex.message }
                AgentLog.add("pad: ${k.name.lowercase()} for wall ${v.active + 1} not sent: $why")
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

        private val PAD_KEYS = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to Key.UP, KeyEvent.KEYCODE_DPAD_DOWN to Key.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to Key.LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to Key.RIGHT,
            KeyEvent.KEYCODE_BUTTON_A to Key.OK, KeyEvent.KEYCODE_DPAD_CENTER to Key.OK,
            KeyEvent.KEYCODE_BUTTON_B to Key.BACK, KeyEvent.KEYCODE_BUTTON_START to Key.MENU,
            KeyEvent.KEYCODE_BUTTON_R1 to Key.NEXT_WALL,
        )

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
                val w = a.window ?: return
                val cb = w.callback ?: return
                if (cb !is PsWindow) w.callback = PsWindow(a, cb)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        }

        private class PsWindow(private val a: Activity, private val inner: Window.Callback) : Window.Callback by inner {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean =
                (!passThrough && key(a, e)) || inner.dispatchKeyEvent(e)
        }

        private const val REFUSED_MAX = 5
        private const val REFUSED_WINDOW_MS = 60_000L
        /** When we last put the filter back (main thread only); [REFUSED_MAX] in a minute = Android refuses it. */
        private val writes = ArrayList<Long>()
        private var gaveUp = false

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
                    if (!gaveUp) AgentLog.add("pad: Android keeps turning the PS key filter off; stopped (appops ACCESS_RESTRICTED_SETTINGS allow?)")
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
