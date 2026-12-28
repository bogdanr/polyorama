package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * The Power key as the lamp switch (plan power-key v1, owner 2026-11-15): a short press turns the
 * lamp off or on, Android stays awake; a long press still shuts the projector down (the framework's
 * `LONG_PRESS_POWER_SHUT_OFF_NO_CONFIRM`), the way out when nothing else answers.
 *
 * The framework eats the key before any app sees it, so it is read from the input devices themselves,
 * like [IrKeys]: on the HY300 family every `/dev/input/event*` is world-readable (p8, H713 Android 11),
 * no root needed. Every device that declares KEY_POWER counts: the projector's own button
 * (`sunxi-keyboard`), the IR remote (`sunxi-ir-uinput`) and a Bluetooth remote once it connects (the
 * devices are scanned again every [RESCAN_MS]).
 *
 * Only while at least one is readable does Android's own short press go quiet
 * (`power_button_short_press` = 0, "nothing"; the factory 6 opens a power menu or, on some channels,
 * shuts down at once). The factory value is kept in [ORIG_FILE] and put back when no device can be
 * read any more, so the button is never dead. Never 1 (sleep): on these units it broke the video
 * pipeline (NOTES-hardware "Things that went wrong").
 *
 * H726 (HY450 / HY350 Max, Android 14; p3 firmware 2026-12-09): the short press behaviour is a framework
 * resource, 8 = the vendor's dialog, started by name (`com.htc.closedialog/.WeiMiMainActivity`, a
 * 15 s countdown to power off; owner 2026-12-09: half the walls showed it at a Power press). No setting
 * or property moves it there, but the framework catches ActivityNotFoundException around that start
 * (services.jar decompiled, DATA tmp/p3-h726-fw), so with root the activity alone is disabled and the
 * press does nothing; the rest of the app (fan error, over-temperature shutdown) keeps running. The
 * IR remote's device is world-readable; the rear button's (`gpio_keys`) is made readable with root.
 * A long press still shuts down (LONG_PRESS_POWER_SHUT_OFF_NO_CONFIRM), so the button is never dead.
 *
 * HY300HIFI: see [closeVendorConfirm].
 *
 * HY300 family with root: Android's half-second long press is off too, the hold is ours ([HOLD_MS]).
 */
class PowerKey(private val ctx: Context, private val onShortPress: (device: String) -> Unit) {
    companion object {
        private const val SETTING = "power_button_short_press"
        private const val QUIET = 0
        private const val ORIG_FILE = "power_short_press.orig"
        private const val DIALOG_PKG = "persist.sys.power_package"
        private const val DIALOG_CLASS = "persist.sys.power_class"
        private const val DIALOG_ORIG = "power_dialog.orig"
        /** H726: the vendor's power dialog, disabled while the agent reads the key. */
        private const val H726_DIALOG = "com.htc.closedialog/com.htc.closedialog.WeiMiMainActivity"
        private const val KEY_POWER = 116
        private const val EV_KEY = 1
        /** `struct input_event` on armeabi-v7a: timeval (2 x 32 bit), type u16, code u16, value s32. */
        private const val EVENT_BYTES = 16
        /** The framework's long press (getDeviceGlobalActionKeyTimeout, 500 ms) shuts down: never also toggle. */
        const val LONG_MS = 450L
        /** HY300HIFI: "0" while the framework's own power-off question is open. */
        private const val CONFIRM_OPEN = "persist.sys.power.cancel"
        private const val LONG_SETTING = "power_button_long_press"
        /** With root the hold is ours: up to here a press is the lamp switch, from here the projector shuts down. */
        const val HOLD_MS = 3_000L
        /** One press can arrive on two devices (IR decoder + its uinput twin): count it once. */
        private const val DEBOUNCE_MS = 400L
        private const val RESCAN_MS = 10_000L
    }

    /** Devices read now, by path -> name. */
    private val reading = ConcurrentHashMap<String, String>()
    @Volatile var active = false; private set
    @Volatile var presses = 0; private set
    private var lastPressAt = 0L
    /** Android's own long press (0.5 s: it shut a gift projector down under a slow finger, owner 2026-12-24) is off. */
    @Volatile private var holdOurs = false
    private val holds = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "power-key-hold").apply { isDaemon = true } }

    fun start() {
        // H726: only where the framework's short press is the vendor dialog (8) and root can disable it.
        if (Sys.FAN_ALONE) {
            val behaviour = Sys.exec("dumpsys", "window", "policy", timeoutS = 10).out.lineSequence()
                .map { it.trim() }.firstOrNull { it.startsWith("mShortPressOnPowerBehavior=") }?.substringAfter('=')
            if (behaviour != "8" || !File(Sys.SU).exists()) {
                AgentLog.add("power key: H726 with short press $behaviour${if (File(Sys.SU).exists()) "" else ", no root"}: the framework keeps the key")
                return
            }
        }
        thread(name = "power-key-scan", isDaemon = true) {
            while (true) {
                try { scan() } catch (e: Throwable) { AgentLog.add("power key: scan ${e.javaClass.simpleName}: ${e.message}") }
                Thread.sleep(RESCAN_MS)
            }
        }
    }

    fun json(): Json.Obj = Json.obj("active" to active, "devices" to reading.values.sorted().joinToString(","), "presses" to presses)

    /** H726 devices made readable with root that still could not be read: not tried again. */
    private val unreadable = ConcurrentHashMap.newKeySet<String>()

    private fun scan() {
        File("/sys/class/input").listFiles { f -> f.name.startsWith("event") }?.forEach { e ->
            val path = "/dev/input/${e.name}"
            if (reading.containsKey(path) || path in unreadable || !hasPowerKey(e)) return@forEach
            val name = runCatching { File(e, "device/name").readText().trim() }.getOrDefault(e.name)
            if (!File(path).canRead() && File(Sys.SU).exists()) {
                // The rear button (gpio_keys; H726, and p10's H713) is group input only; ueventd puts it back at every boot.
                Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "chmod o+r $path", timeoutS = 10)
                if (!File(path).canRead()) { unreadable += path; AgentLog.add("power key: $path ($name) not readable"); return@forEach }
            }
            if (!File(path).canRead()) return@forEach
            reading[path] = name
            AgentLog.add("power key: reading $path ($name)")
            thread(name = "power-key-${e.name}", isDaemon = true) { read(path, name) }
        }
        quietFramework(reading.isNotEmpty())
    }

    /** `capabilities/key`: hex words, most significant first, one `long` (32 bit here) each. */
    private fun hasPowerKey(e: File): Boolean {
        val words = runCatching { File(e, "device/capabilities/key").readText().trim().split(Regex("\\s+")) }.getOrNull() ?: return false
        val bits = 32
        val w = words.reversed().getOrNull(KEY_POWER / bits)?.toLongOrNull(16) ?: return false
        return (w shr (KEY_POWER % bits)) and 1L == 1L
    }

    private fun read(path: String, name: String) {
        var downAt = -1L
        var hold: java.util.concurrent.ScheduledFuture<*>? = null
        try {
            FileInputStream(path).use { input ->
                val buf = ByteArray(EVENT_BYTES)
                val ev = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
                while (true) {
                    var n = 0
                    while (n < EVENT_BYTES) {
                        val r = input.read(buf, n, EVENT_BYTES - n)
                        if (r < 0) throw java.io.EOFException("closed")
                        n += r
                    }
                    val type = ev.getShort(8).toInt() and 0xffff
                    val code = ev.getShort(10).toInt() and 0xffff
                    if (type != EV_KEY || code != KEY_POWER) continue
                    val now = SystemClock.elapsedRealtime()
                    when (ev.getInt(12)) {
                        1 -> {
                            downAt = now
                            hold?.cancel(false)
                            hold = if (holdOurs) holds.schedule({ powerOff(name) }, HOLD_MS, java.util.concurrent.TimeUnit.MILLISECONDS) else null
                        }
                        0 -> {
                            hold?.cancel(false)
                            if (downAt >= 0 && now - downAt < (if (holdOurs) HOLD_MS else LONG_MS)) press(name)
                            downAt = -1
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AgentLog.add("power key: $path ($name) closed: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            hold?.cancel(false) // a remote that went away with its key down is no hold
            reading.remove(path) // a Bluetooth remote that disconnects; the next scan picks it up again
        }
    }

    /** Held for [HOLD_MS]: off for real, the way Android's own long press did it. */
    private fun powerOff(device: String) {
        AgentLog.add("power key: held ${HOLD_MS / 1000} s ($device): shutting down")
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "svc power shutdown", timeoutS = 10)
        if (!r.ok) AgentLog.add("power key: shutdown refused ($r)")
    }

    /**
     * Android's long press off while we can both read the key and shut down (root), the factory's back otherwise. Its very long
     * press is only looked at when the long one does something (PhoneWindowManager), so the hold is timed here.
     */
    private fun quietLongPress(quiet: Boolean) {
        val cr = ctx.contentResolver
        val want = quiet && File(Sys.SU).exists()
        val cur = runCatching { Settings.Global.getString(cr, LONG_SETTING) }.getOrNull()
        val ok = when {
            want && cur == "0" -> true
            want -> runCatching { Settings.Global.putString(cr, LONG_SETTING, "0") }.getOrDefault(false)
                .also { AgentLog.add(if (it) "power key: held under ${HOLD_MS / 1000} s it is the lamp switch, longer shuts down" else "power key: $LONG_SETTING not writable") }
            else -> { if (cur == "0") runCatching { Settings.Global.putString(cr, LONG_SETTING, null) }; false }
        }
        holdOurs = ok
    }

    @Synchronized
    private fun press(device: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPressAt < DEBOUNCE_MS) return
        lastPressAt = now
        presses++
        AgentLog.add("power key: short press ($device)")
        try { onShortPress(device) } catch (e: Throwable) { AgentLog.add("power key: ${e.javaClass.simpleName}: ${e.message}") }
        holds.schedule({ closeVendorConfirm() }, 700, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /**
     * HY300HIFI (p10): 0.5 s after every press, whatever the settings say, the framework asks "Power off? Cancel / OK", and a
     * second press while that is open shuts down (lamp off, lamp on, gone: owner 2026-12-24). Closed, it does no harm. The
     * property says it is open; where the key layout has no POWER (`hy300-power-layout.sh`) it never opens.
     */
    private fun closeVendorConfirm() {
        try {
            if (Sys.getprop(CONFIRM_OPEN).trim() != "0") return
            ctx.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
        } catch (e: Throwable) { AgentLog.add("power key: vendor's power-off question not closed: ${e.message}") }
    }

    /**
     * The vendor's own power dialog (HY300 Pro+, firmware projector.20250721). There the framework
     * opens the activity named by these two properties on every Power release, before and instead
     * of Android's power-key handling (so `power_button_short_press` is never looked at), and that
     * dialog (`com.htc.closedialog` WeiMiMainActivity) shuts the projector down by itself after about
     * 15 s (owner 2026-11-18: "That one should be disabled"). With either property empty the
     * framework falls through to Android's handling, where the short press is ours. The factory
     * values are kept in [DIALOG_ORIG] and put back with the short press.
     */
    private fun quietDialog(quiet: Boolean) {
        val orig = File(ctx.filesDir, DIALOG_ORIG)
        val pkg = Sys.getprop(DIALOG_PKG).trim()
        val cls = Sys.getprop(DIALOG_CLASS).trim()
        fun set(name: String, value: String): Boolean =
            Sys.setprop(name, value) || (File(Sys.SU).exists() &&
                Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "setprop $name '$value'").ok && Sys.getprop(name).trim() == value)
        if (quiet) {
            if (pkg.isEmpty() || cls.isEmpty()) return
            if (!orig.exists()) runCatching { orig.writeText("$pkg\n$cls\n") }
            // The class alone decides (either one empty is enough); the package stays as the factory set it.
            AgentLog.add(if (set(DIALOG_CLASS, "")) "power key: the vendor's power dialog is off ($DIALOG_CLASS was $cls)"
                else "power key: $DIALOG_CLASS not writable, the vendor's power dialog still opens")
        } else {
            val back = runCatching { orig.readLines() }.getOrNull()?.takeIf { it.size >= 2 } ?: return
            if (cls.isEmpty() && set(DIALOG_CLASS, back[1].trim())) {
                orig.delete()
                AgentLog.add("power key: the vendor's power dialog is back")
            }
        }
    }

    /** H726: the vendor dialog's activity off while we read the key, on again when we cannot. */
    @Volatile private var h726Failed = false

    private fun quietH726(quiet: Boolean) {
        // The marker says we turned it off (kept across agent restarts), so we only ever undo our own change.
        val marker = File(ctx.filesDir, "power_dialog_h726.off")
        if (quiet == active && (quiet || !marker.exists())) return
        if (quiet && h726Failed) return // tried once this start: the log says why
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "pm ${if (quiet) "disable" else "enable"} $H726_DIALOG", timeoutS = 20)
        val ok = r.out.contains(if (quiet) "new state: disabled" else "new state: enabled")
        if (ok) { if (quiet) runCatching { marker.writeText("1\n") } else marker.delete() }
        active = quiet && ok
        if (quiet && !ok) h726Failed = true
        AgentLog.add(when {
            quiet && ok -> "power key: short press is the lamp switch now (vendor power dialog off; long press still shuts down)"
            quiet -> "power key: vendor power dialog not disabled ($r), the framework keeps the key"
            ok -> "power key: no device readable, the vendor's power dialog is back"
            else -> "power key: vendor power dialog not enabled again ($r)"
        })
    }

    /** [quiet]: Android's short press does nothing (we act); false: the factory value is back. */
    private fun quietFramework(quiet: Boolean) {
        if (Sys.FAN_ALONE) { quietH726(quiet); return }
        quietDialog(quiet)
        quietLongPress(quiet)
        val cr = ctx.contentResolver
        val orig = File(ctx.filesDir, ORIG_FILE)
        val cur = runCatching { Settings.Global.getInt(cr, SETTING) }.getOrNull()
        if (quiet) {
            if (cur == QUIET) { active = true; return }
            if (cur != null && !orig.exists()) runCatching { orig.writeText("$cur\n") }
            val ok = runCatching { Settings.Global.putInt(cr, SETTING, QUIET) }.getOrDefault(false)
            active = ok
            AgentLog.add(if (ok) "power key: short press is the lamp switch now ($SETTING $cur -> $QUIET; long press still shuts down)"
                else "power key: $SETTING not writable (WRITE_SECURE_SETTINGS?), Android keeps the key")
        } else {
            active = false
            val back = runCatching { orig.readText().trim().toInt() }.getOrNull() ?: return
            if (cur == QUIET && runCatching { Settings.Global.putInt(cr, SETTING, back) }.getOrDefault(false)) {
                orig.delete()
                AgentLog.add("power key: no device readable, Android's own short press is back ($SETTING -> $back)")
            }
        }
    }
}
