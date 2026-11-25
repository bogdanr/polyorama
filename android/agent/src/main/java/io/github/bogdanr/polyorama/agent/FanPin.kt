package io.github.bogdanr.polyorama.agent

import java.io.File

/**
 * The HY450C's fan switch (p11, firmware Projector_20251121, 2026-11-24). Its fan is powered from
 * PL7, which the bootloader drives high and nothing in Android ever touches: the kernel's
 * `fan2power` toggles PB6, a pin this board's fan is not on, so the fan ran day and night, lamp off
 * included. We drive PL7 through the kernel's GPIO device, which only root may open: root hands
 * the device to this app once per boot.
 *
 * Nothing but this switches the fan back on, so [Lamp] puts it on with every lamp-on and watches a
 * lit lamp for a stopped fan. Without root the pin is never touched and the fan keeps running.
 */
object FanPin {
    private const val CHIP = "/dev/gpiochip0"
    private const val LABEL = "7022000.pinctrl" // the PL/PM controller
    private const val LINE = 7                  // PL7
    private const val EACCES = 13

    private val loaded by lazy { runCatching { System.loadLibrary("pcam") }.isSuccess }
    @JvmStatic private external fun nSet(chip: String, label: String, line: Int, value: Int): Int

    /** What the last switch did, for the status. */
    @Volatile var state = "untouched"; private set

    /** True while we hold the fan off. */
    @Volatile var low = false; private set

    @Synchronized
    fun set(on: Boolean): Boolean {
        if (!loaded) { state = "no native library"; return false }
        var r = nSet(CHIP, LABEL, LINE, if (on) 1 else 0)
        if (r == -EACCES && File(Sys.SU).exists()) {
            val su = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "chown ${android.os.Process.myUid()} $CHIP && chmod 600 $CHIP")
            if (!su.ok) AgentLog.add("fan pin: su: ${su.err.ifEmpty { su.out }.take(120)}")
            r = nSet(CHIP, LABEL, LINE, if (on) 1 else 0)
        }
        if (r == 0) low = !on
        state = if (r == 0) (if (on) "on" else "off") else "${if (on) "on" else "off"} failed: errno ${-r}"
        return r == 0
    }
}
