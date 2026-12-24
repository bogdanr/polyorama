package io.github.bogdanr.polyorama.agent

/**
 * The fan-watchdog guard (plan v3 1.4), as a state machine over a [Hw] interface so it runs
 * unchanged in unit tests. `hy300_standby.sh` (daemon/handle_wake/rearm) is the reference.
 *
 * Firmware facts it relies on (README "power"): PhoneWindowManager shuts the projector down after
 * ~7 s of stopped fan unless `sys.shutdown_backlight=1`; setting that property makes init switch
 * the lamp off, even under a running Android. Invariants:
 *  - disarm (`1`) only while Android is asleep, or for an intended lamp-off ([lampOff], lamp plan
 *    2026-10-18): then the disarm *is* the lamp-off (init writes `bl_power=5`, the fan stops);
 *  - never write `bl_power` ([Hw] has no way to);
 *  - re-arm (`0`) only after a fan peak ≥ [FAN_OK] and a lit lamp on two consecutive *full*
 *    tach windows (`bl_power=0`; after a PQ 19 relight also `6`, which that path leaves and
 *    which looks the same on the wall);
 *  - never re-arm while a lamp-off is wanted (checked under the same lock as the disarm);
 *  - a lamp that stays off is recovered with sleep → disarm → wake, at most [MAX_RECOVER] times,
 *    then the unit goes back to standby.
 *
 * HY450 ([Hw.watchdog] false, see [Sys.HY450]): the property is only the lamp switch. The guard
 * holds it while a lamp-off is wanted and resets it after; it never disarms in standby (the lamp
 * would stay off after the wake) and never runs the sleep/wake recovery (it can't relight there).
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
        /** False on the HY450 and an H713 without a fan counter ([Sys.FAN_WATCHDOG]): no fan watchdog, the property only switches the lamp (and fan) off. */
        val watchdog: Boolean get() = true
    }

    enum class Rearm { REARMED, FAILED, WENT_ASLEEP, TURNED_OFF }

    companion object {
        /**
         * The fan counts as running from here. The vendor watchdog shuts down below 85 (PhoneWindowManager,
         * same constant on the HY300 and the H713 HY350); this keeps a margin above it. Lit peaks: HY300
         * 330-350, HY350 (p8) 130-147, off 0. It was 200, which the HY350's slower fan never reaches: the
         * guard took a lit lamp for dark and ran its sleep/wake recovery into standby (p8 2026-11-15).
         */
        const val FAN_OK = 110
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

    /** An intended lamp-off while Android stays awake: the watchdog stays disarmed. */
    @Volatile
    var lampOff = false
        private set

    /** The lamp was relit with PQ 19: `bl_power=6` counts as lit for the next re-arm. */
    @Volatile
    private var relit = false

    /** Disarm and re-arm decisions against [lampOff] are atomic. */
    private val lock = Any()

    /**
     * Lamp off with Android awake: disarming makes init switch the lamp off. False if the write
     * failed (the lamp then stays on and armed).
     */
    fun turnLampOff(why: String): Boolean = synchronized(lock) {
        lampOff = true
        if (hw.guardProp() == DISARMED) { event("lamp off ($why): watchdog already disarmed"); return true }
        val ok = write(DISARMED, "lamp off: $why")
        if (!ok) lampOff = false
        ok
    }

    /**
     * The lamp-off is over. [relitWithPq]: the caller relit it with PQ 19 (Android awake), so the
     * re-arm also accepts `bl_power=6`. The next [tick] re-arms after the fan check.
     */
    fun lampOffEnded(relitWithPq: Boolean) = synchronized(lock) {
        if (relitWithPq) relit = true
        lampOff = false
    }

    private fun event(msg: String) {
        lastEvent = msg
        hw.log(msg)
    }

    /** Writes the property; refuses to disarm an awake unit unless a lamp-off is wanted. */
    private fun write(value: String, why: String): Boolean {
        if (value == DISARMED && !lampOff && hw.asleep() != true) {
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
        if (!hw.watchdog) {
            if (lampOff) {
                if (prop != DISARMED) synchronized(lock) { if (lampOff) write(DISARMED, "lamp off while awake") }
            } else if (prop == DISARMED) synchronized(lock) {
                if (lampOff) return
                write(ARMED, "lamp-off over (no fan watchdog here)")
                relit = false
                rearms++
            }
            return
        }
        if (asleep) {
            if (prop != DISARMED) write(DISARMED, "standby: asleep, watchdog disarmed")
        } else if (lampOff) {
            if (prop != DISARMED) synchronized(lock) { if (lampOff) write(DISARMED, "lamp off while awake") }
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
                Rearm.REARMED, Rearm.WENT_ASLEEP, Rearm.TURNED_OFF -> return
                Rearm.FAILED -> {}
            }
            if (lampOff) return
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
            if (lampOff) return Rearm.TURNED_OFF
            peak = hw.fanPeak()
            if (peak >= FAN_OK && lit(hw.blPower())) {
                ok++
                if (ok >= 2) break
            } else {
                ok = 0
            }
            t++
        }
        if (hw.asleep() != false) return Rearm.WENT_ASLEEP
        if (ok >= 2) {
            synchronized(lock) {
                if (lampOff) return Rearm.TURNED_OFF
                write(ARMED, "awake: fan peak=$peak, watchdog re-armed")
                relit = false
            }
            rearms++
            return Rearm.REARMED
        }
        event("lamp did not relight (bl_power=${hw.blPower()} fan peak=$peak)")
        return Rearm.FAILED
    }

    private fun lit(bl: String) = bl == "0" || (relit && bl == "6")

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
