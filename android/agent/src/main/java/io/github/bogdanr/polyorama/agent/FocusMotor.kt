package io.github.bogdanr.polyorama.agent

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The focus motor (a stepper behind the lens), one step at a time. Two firmware families drive the
 * same `motor_ctr` node with different numbers:
 *
 * - **HY450 family** (H726, [Sys.HY450]; plan `2026-10-30-polyorama-hy450-keystone-off-v1`):
 *   `motor_ctrl` takes what its `PhoneWindowManager` writes for the remote's focus keys (commands 8 / 9).
 * - **H713 HY350** ([Sys.HY350], p8, 2026-11-16): its driver only knows commands 1 (up) / 2 (down)
 *   and ignores the HY450's. Value = command << 8 | 0x80 when held | steps (1..18). Read =
 *   `UD.count.sL`: U / D = an end was met going up / down (that direction is then refused), count =
 *   steps from 400 at boot, L = the limit switch (1 clear, 0 on it).
 *
 * The HY300 has the same driver and node, but no motor: only the model tells it from the HY350.
 * Works from the app uid because SELinux is permissive on these firmwares.
 */
object FocusMotor {
    const val NODE = "/sys/devices/platform/motor_ctr/motor_ctrl"

    val present: Boolean get() = Sys.H726 || Sys.HY350

    /** How often a held − / + repeats (the HY450 firmware's own key repeat; the H713's is faster still). */
    val repeatMs: Int get() = if (Sys.H726) 400 else 150

    /** HY450 key codes (keycode 317 = up, 318 = down): first press, then the bigger step while held. */
    private const val UP_450 = 2049
    private const val DOWN_450 = 2305
    private const val UP_450_HELD = 2178
    private const val DOWN_450_HELD = 2434

    /** H713 key codes, as its `PhoneWindowManager` writes them: 1 step, then 2 steps while held. */
    private const val UP_713 = 257
    private const val DOWN_713 = 513
    private const val UP_713_HELD = 386
    private const val DOWN_713_HELD = 642

    /**
     * Steps taken past the driver's lower limit through `motor_ctrl_no_limit`, which the driver does
     * not count. HY450: the factory limit (~340) stops short of the lens's mechanical end, and at a
     * short throw the sharp picture is at that end (p4, 2026-10-30). H713: the limit is a switch, and
     * p8's lens sat on it. Lost on restart: the driver's own count stays right, only this is forgotten.
     */
    @Volatile private var below = 0
    /** Most uncounted steps past the limit: the lens's end was ~60 below on p4; past it the motor only stalls. */
    private const val BELOW_MAX = 80
    /** HY450: the driver's limit flag is set at both ends; below this position it is the lower one. */
    private const val LOW_END = 400

    /** Why a step did nothing although nothing failed: the lens is as far as we take it that way. */
    const val END = "end"

    /** One focus step ([held] = the bigger step of a held key). Null = done, [END], or what failed. */
    @Synchronized
    fun focus(up: Boolean, held: Boolean): String? = when {
        Sys.H726 -> focus450(up, held)
        Sys.HY350 -> focus713(up, held)
        else -> "no focus motor on this projector"
    }

    /** A coarse press: [COARSE] times the step of [focus] (owner 2026-12-04), stopping at the end of travel. */
    const val COARSE = 10

    /** [n] steps one after the other; null = all done, else [END] or what failed (the steps before it were taken). */
    fun focusMany(up: Boolean, held: Boolean, n: Int): String? {
        for (k in 0 until n) {
            focus(up, held)?.let { return it }
            if (k < n - 1) Thread.sleep(if (Sys.H726) 40L else 20L)
        }
        return null
    }

    private fun focus450(up: Boolean, held: Boolean): String? {
        val n = if (held) 2 else 1
        val f = Sys.read(NODE).split('.')
        val atLow = f.getOrNull(0)?.trim() == "01" && (f.getOrNull(1)?.trim()?.toIntOrNull() ?: LOW_END) < LOW_END
        // Below the limit (or going there) both directions use the uncounted steps, so the driver's count stays where it stopped.
        if (below > 0 || (!up && atLow)) {
            val k = if (up) minOf(n, below) else minOf(n, BELOW_MAX - below)
            if (k <= 0) return null
            val why = noLimit(up, k) ?: run { below += if (up) -k else k; null }
            if (why != null || k == n || !up) return why
        }
        return write(if (up) (if (held) UP_450_HELD else UP_450) else (if (held) DOWN_450_HELD else DOWN_450))
    }

    /**
     * H713. A counted step that meets the limit switch makes the driver back the lens off (up to 40
     * steps the other way) and then refuse that direction; a lens resting on the switch gets the
     * same treatment whichever way it is asked to go. So on the switch, and past the lower limit,
     * every step is an uncounted one and the driver's back-off never runs (p8: the switch stays on
     * all the way below its edge, and lets go ~4 steps higher on the way back up).
     */
    private fun focus713(up: Boolean, held: Boolean): String? {
        val n = if (held) 2 else 1
        val f = Sys.read(NODE).split('.')
        val flags = f.getOrNull(0)?.trim().orEmpty()
        if (flags.length != 2 || f.size != 3) return "focus motor: unreadable state"
        val onSwitch = f[2].trim().endsWith("0")
        if (onSwitch || (!up && flags[1] == '1')) {
            val k = if (up) n else minOf(n, BELOW_MAX - below)
            if (k <= 0) return END
            return noLimit(up, k) ?: run { below = (below + if (up) -k else k).coerceAtLeast(0); null }
        }
        below = 0
        if (up && flags[0] == '1') return END
        return write(if (up) (if (held) UP_713_HELD else UP_713) else (if (held) DOWN_713_HELD else DOWN_713))
    }

    /** The driver's own count (400 at boot; it goes on counting where the lens has stopped, p3 2026-12-08). */
    fun count(): Int? = Sys.read(NODE).split('.').getOrNull(1)?.trim()?.toIntOrNull()

    /** Most steps one write takes on the HY450 (a bigger number is cut to it; p3 2026-12-08). */
    const val CHUNK = 18

    /**
     * Starts [n] (1..[CHUNK]) counted steps in one write and returns at once: the driver steps at its own pace
     * (~18 ms a step at its defaults) and drops a write that comes while it moves (plan focus-v2 FX8). HY450 only.
     */
    @Synchronized
    fun start(up: Boolean, n: Int): String? =
        if (!Sys.H726) "not an HY450" else write(((if (up) 8 else 9) shl 8) or n.coerceIn(1, CHUNK))

    /** The driver's pace: `motor_cycle` (2 at boot = ~18 ms a step, 1 = ~8 ms; p3 2026-12-08). Root to change. */
    private const val CYCLE = "/sys/devices/platform/motor_ctr/motor_cycle"
    fun cycle(): Int? = Sys.read(CYCLE).trim().toIntOrNull()
    /** Writable by the agent itself after one chmod as root (a su call costs ~100 ms: too long mid-move). */
    fun cycleWritable(): Boolean {
        val f = File(CYCLE)
        if (!f.canWrite()) Sys.exec(Sys.SU, "-c", "chmod 666 $CYCLE")
        return f.canWrite()
    }
    fun setCycle(v: Int): Boolean {
        if (cycle() == v) return true
        val f = File(CYCLE)
        cycleWritable()
        return (runCatching { f.writeText(v.toString()) }.isSuccess || Sys.exec(Sys.SU, "-c", "echo $v > $CYCLE").ok) && cycle() == v
    }

    /** When Polyorama last wrote to the motor ([android.os.SystemClock.elapsedRealtime]): [FocusGuard] tells its moves from others'. */
    @Volatile var lastWriteMs = 0L; private set

    private fun write(v: Int): String? {
        lastWriteMs = android.os.SystemClock.elapsedRealtime()
        return try { File(NODE).writeText(v.toString()); null } catch (e: Exception) { "focus motor: ${e.message}" }
    }

    /**
     * [k] uncounted steps (`motor_ctrl_no_limit`: 1 = up, 2 = down; the write returns when the step is
     * done). The node is open to everyone on the H713 and root-only on the HY450: there through su (Magisk).
     */
    private fun noLimit(up: Boolean, k: Int): String? = try {
        lastWriteMs = android.os.SystemClock.elapsedRealtime() + k * 150L
        val node = File(NODE + "_no_limit")
        val v = if (up) "1" else "2"
        if (node.canWrite()) { repeat(k) { node.writeText(v) }; null } else {
            val cmd = List(k) { "echo $v > ${node.path}" }.joinToString("; sleep 0.15; ")
            val p = ProcessBuilder(Sys.SU, "-c", cmd).redirectErrorStream(true).start()
            if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroy(); "focus motor: su timed out" }
            else if (p.exitValue() != 0) "focus motor: ${p.inputStream.bufferedReader().readText().trim().ifEmpty { "su refused" }}"
            else null
        }
    } catch (e: Exception) { "focus motor: ${e.message}" }

    /** The lens position: the driver's count (the middle field) minus the uncounted steps below its limit. */
    fun position(): Int? = Sys.read(NODE).split('.').getOrNull(1)?.trim()?.toIntOrNull()?.let { it - below }
}
