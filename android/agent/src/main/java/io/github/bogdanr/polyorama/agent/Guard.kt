package io.github.bogdanr.polyorama.agent

/**
 * The fan-watchdog guard (plan v3 1.4), as a state machine over a [Hw] interface so it runs
 * unchanged in unit tests. `hy300_standby.sh` (daemon/handle_wake/rearm) is the reference.
 *
 * Firmware facts it relies on (README "power"): PhoneWindowManager shuts the projector down after
 * ~7 s of stopped fan unless `sys.shutdown_backlight=1`; setting that property makes init switch
 * the lamp off, even under a running Android. Invariants:
 *  - disarm (`1`) only while Android is asleep;
 *  - never write `bl_power` ([Hw] has no way to);
 *  - re-arm (`0`) only after a fan peak ≥ [FAN_OK] and `bl_power=0` on two consecutive *full*
 *    tach windows;
 *  - a lamp that stays off is recovered with sleep → disarm → wake, at most [MAX_RECOVER] times,
 *    then the unit goes back to standby.
 *
 * The agent is the only writer of the property on a unit where it is installed (standby plan v3):
 * the guard has no modes, it always runs while the agent runs. The shell script and the probe
 * refuse their lamp commands when the agent is installed.
 */
class Guard(private val hw: Hw) {
    interface Hw {
        /** True when Android isn't interactive (lamp off); null if unknown. */
        fun asleep(): Boolean?
        fun blPower(): String
        /** Peak tach count over one full window (~2.2 s; the counter resets every 1.8 s). */
        fun fanPeak(): Int
        fun guardProp(): String
        /** Writes `sys.shutdown_backlight`. Returns false if the write failed. */
        fun setGuardProp(value: String): Boolean
        fun goToSleep()
        fun wakeUp()
        fun sleepMs(ms: Long)
        fun log(msg: String)
    }

    enum class Rearm { REARMED, FAILED, WENT_ASLEEP }

    companion object {
        const val FAN_OK = 200
        const val SPINUP_TRIES = 12 // ~30 s of tach windows for the lamp + fan to come back
        const val MAX_RECOVER = 2
        const val DISARMED = "1"
        const val ARMED = "0"
    }

    @Volatile
    var lastEvent = "not started"
        private set

    @Volatile
    var rearms = 0
        private set

    @Volatile
    var recoveries = 0
        private set

    /** The last property write failed: standby can't be guarded until a write succeeds again. */
    @Volatile
    var writeFailed = false
        private set

    private fun event(msg: String) {
        lastEvent = msg
        hw.log(msg)
    }

    /** Writes the property; refuses to disarm an awake unit. */
    private fun write(value: String, why: String): Boolean {
        if (value == DISARMED && hw.asleep() != true) {
            event("refused to disarm while awake ($why)")
            return false
        }
        val ok = hw.setGuardProp(value)
        writeFailed = !ok
        event(if (ok) "sys.shutdown_backlight=$value ($why)" else "FAILED to set sys.shutdown_backlight=$value ($why)")
        return ok
    }

    /** One poll. Call every ~1 s, and right away on screen on/off. */
    fun tick() {
        val asleep = hw.asleep() ?: return
        val prop = hw.guardProp()
        if (asleep) {
            if (prop != DISARMED) write(DISARMED, "standby: asleep, watchdog disarmed")
        } else if (prop == DISARMED) {
            handleWake()
        }
    }

    /** Woken with the watchdog disarmed: re-arm, with sleep/wake recovery if the lamp stays off. */
    fun handleWake() {
        event("woke up (bl_power=${hw.blPower()}), waiting for lamp + fan")
        var r = 0
        while (true) {
            when (rearm()) {
                Rearm.REARMED, Rearm.WENT_ASLEEP -> return
                Rearm.FAILED -> {}
            }
            if (r >= MAX_RECOVER) {
                event("ERROR: lamp still off after $r recovery cycles; back to standby")
                hw.goToSleep()
                return
            }
            r++
            recoveries++
            event("recovery cycle $r (sleep, disarm, wake)")
            recoverCycle()
        }
    }

    fun rearm(): Rearm {
        var ok = 0
        var peak = 0
        var t = 0
        while (t < SPINUP_TRIES) {
            if (hw.asleep() != false) return Rearm.WENT_ASLEEP
            peak = hw.fanPeak()
            if (peak >= FAN_OK && hw.blPower() == "0") {
                ok++
                if (ok >= 2) break
            } else {
                ok = 0
            }
            t++
        }
        if (hw.asleep() != false) return Rearm.WENT_ASLEEP
        if (ok >= 2) {
            write(ARMED, "awake: fan peak=$peak, watchdog re-armed")
            rearms++
            return Rearm.REARMED
        }
        event("lamp did not relight (bl_power=${hw.blPower()} fan peak=$peak)")
        return Rearm.FAILED
    }

    /** Sleep → disarm → wake: the only known way to relight a lamp that stayed off. */
    fun recoverCycle() {
        hw.goToSleep()
        var waited = 0L
        while (hw.asleep() != true && waited < 5000) { hw.sleepMs(250); waited += 250 }
        if (hw.asleep() == true) write(DISARMED, "recovery: asleep")
        hw.sleepMs(3000)
        hw.wakeUp()
    }
}
