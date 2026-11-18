package io.github.bogdanr.polyorama.agent

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Lamp off without the firmware powering the projector off, on the HY300 Pro+ (owner 2026-11-18:
 * "we absolutely need to be able to turn lamp on / off in half a second").
 *
 * The older HY300 firmware has a fan watchdog that skips its check while `sys.shutdown_backlight`
 * is 1, which is what [Guard] sets. This firmware (projector.20250721) has no such gate: its kernel
 * reports `FAN_STATE=RPM_ERR` once a second from 10 s after the fan stops, `PhoneWindowManager`
 * turns every report into the broadcast `com.htc.fanError`, and the vendor's `com.htc.closedialog`
 * (`ManualFocusService`) shows a notice and calls `PowerManager.shutdown` 4 s later. Nothing in that
 * chain reads a property. And the fan cannot be kept on in the dark: one switch (`fan2power`)
 * powers lamp and fan together (measured with the owner: the picture came back with the fan).
 *
 * So the guard here is the vendor app itself: stopped (`am force-stop`, it stays stopped) while
 * the lamp is off, started again the way a boot starts it once the lamp is lit and the fan turns
 * (measured: 116 reports in two dark minutes, the unit stayed up; none after the relight). While it
 * is stopped the vendor's own over-temperature shutdown (`com.htc.tempHigh`, same app) is gone too:
 * the agent's hot rule ([Lamp], relight when hot) is what protects the dark projector, as on every
 * HY300. Root only; without root the lamp-off goes ahead and the firmware powers the unit off.
 */
object FanErrorGuard {
    private const val PKG = "com.htc.closedialog"
    private const val BOOT = "am broadcast --include-stopped-packages -a com.htc.intent.action.BOOT_COMPLETED -n $PKG/.BootReceiver"
    /** Lit this long before the vendor's handler comes back: the fan is up to speed and the reports have stopped. */
    private const val REARM_MS = 8_000L

    /** True where the lamp-off needs it. */
    val needed: Boolean get() = Sys.HY300_PLUS

    /** `not needed` | `armed` | `disarmed` | why not (status: `lamp.fan_error_guard`). */
    @Volatile var state = "not needed"; private set

    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fan-error-guard").apply { isDaemon = true } }
    @Volatile private var svc: AgentService? = null
    /** Counts lamp switches: a re-arm scheduled before the latest one is dropped. */
    @Volatile private var turn = 0

    private fun rooted() = File(Sys.SU).exists()
    private fun su(cmd: String) = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + cmd, timeoutS = 6)

    /** After [Lamp.adopt]: a lamp found off stays guarded, a lit one gets the vendor's handler back (the agent may have died in the dark). */
    fun start(svc: AgentService) {
        this.svc = svc
        if (!needed) return
        if (!rooted()) { state = "not rooted: a lamp-off powers this projector off"; return }
        state = "armed"
        if (svc.lamp.off) disarm()?.let { AgentLog.add("fan-error guard: $it") } else rearmLater()
    }

    /**
     * Right after the lamp went off, before the first report (10 s): stops the vendor's handler.
     * Null = the dark projector stays on; else why not (the caller lights the lamp again).
     */
    fun disarm(): String? {
        if (!needed) return null
        turn++
        if (!rooted()) { AgentLog.add("fan-error guard: no root, the firmware powers the projector off"); return null }
        val r = su("am force-stop $PKG; sleep 0.2; if pidof $PKG > /dev/null; then echo running; else echo stopped; fi")
        return if (r.ok && r.out.trim().endsWith("stopped")) { state = "disarmed"; null }
        else "fan-error guard: $PKG not stopped (${r.err.ifEmpty { r.out }.take(100)})".also { state = it }
    }

    /** The lamp is lit again: the vendor's handler comes back once the fan has had [REARM_MS], unless the lamp went off meanwhile. */
    fun rearmLater() {
        if (!needed || !rooted()) return
        val mine = ++turn
        worker.schedule({
            try {
                if (mine != turn || svc?.lamp?.off == true) return@schedule
                val r = su("pidof $PKG > /dev/null || $BOOT > /dev/null; sleep 1; pidof $PKG > /dev/null && echo running")
                state = if (r.ok && r.out.trim().endsWith("running")) "armed"
                else "re-arm failed (${r.err.ifEmpty { r.out }.take(100)})".also { AgentLog.add("fan-error guard: $it") }
            } catch (e: Throwable) {
                state = "${e.javaClass.simpleName}: ${e.message}"
            }
        }, REARM_MS, TimeUnit.MILLISECONDS)
    }
}
