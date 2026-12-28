package io.github.bogdanr.polyorama.core.lamp

/**
 * When the lamp turns off by itself and when presence turns it back on (lamp plan 2026-10-18,
 * steps 4.1/4.3/4.4). Pure, so it runs in unit tests; the agent's `Lamp` feeds it once a second.
 *
 * Two rules protect the projector (the lamp wears out when it never rests):
 * - with the lamp on, no sign of use for [Input.offAfterMin] minutes ([MIN_OFF_MIN]..[MAX_OFF_MIN],
 *   never "never") turns it off. Signs of use: a remote key, a command (API, HA, web UI), someone
 *   seen by any Kinect of the cluster, or something playing (Plex, YouTube…);
 * - whatever holds it (presence, playback), the lamp goes off [CAP_MIN] minutes after the last
 *   real input of a person ([Input.lastHumanMs]: a key, a command, an action), lamp failsafes v1.
 * Turning the lamp on is the other half: a key, a command, or (setting `presence_on`) someone
 * entering an empty room — but never after a [Decision.cap] off, which waits for a person.
 */
object LampPolicy {
    /** What someone entering an empty room does (`presence_on`). */
    enum class OnArrival(val id: String) {
        /** Nothing: Home Assistant (or a key) decides. */
        OFF("off"),
        /** The lamp comes back with whatever was in front. */
        RESUME("resume"),
        /** The walls turn on as lights. */
        LIGHT("light");

        companion object {
            val ids = values().map { it.id }
            fun of(id: String?): OnArrival = values().firstOrNull { it.id == id } ?: RESUME
        }
    }

    /** One Kinect's last word: [atMs] is when *this* unit heard it (its own clock, no skew). */
    data class Report(val present: Boolean, val count: Int, val atMs: Long)

    /** A report older than this no longer counts: an unplugged or offline Kinect is "unknown". */
    const val FRESH_MS = 10_000L

    /** Lamp-on reasons the agent gives by itself (not a person's): heat, someone seen, a scene with a picture here. */
    private val AUTO_ON = setOf("hot", "presence", "surface content", "fan-error guard")

    /**
     * The lamp came on for a person ([why] as given to the agent's `Lamp.on`): Power, a key, phone, web, Home Assistant,
     * a cast. A video's or a lesson's hold leaves such a wall lit; a wall lit by itself (or by the end of a video's
     * dark, "… ended") goes dark again at the next hold.
     */
    fun byPerson(why: String): Boolean = why !in AUTO_ON && !why.endsWith(" ended")

    /** After a lamp-off by a person, presence can't turn it back on for this long. */
    const val MANUAL_HOLD_MS = 120_000L

    /** `standby_idle_min` range (owner 2026-11-02): never shorter, never longer, no "never". */
    const val MIN_OFF_MIN = 5
    const val MAX_OFF_MIN = 120
    /** The lamp is off at most this long after the last real input, whatever holds it. */
    const val CAP_MIN = 120

    /** A stored `standby_idle_min` as the timer uses it: "never" (≤ 0) and too long → [MAX_OFF_MIN]. */
    fun offAfterMin(stored: String?): Int {
        val v = stored?.trim()?.toIntOrNull() ?: return 10
        return if (v <= 0) MAX_OFF_MIN else v.coerceIn(MIN_OFF_MIN, MAX_OFF_MIN)
    }

    /**
     * The room, from 0..N Kinects: true = someone is seen by any fresh report, false = every
     * fresh report says empty, null = no fresh report (no Kinect, or none answering). Null never
     * holds the lamp on and never turns it off by itself.
     */
    fun room(reports: Collection<Report>, nowMs: Long, freshMs: Long = FRESH_MS): Boolean? {
        // A report stamped after the caller read its clock is fresh too: dropped, the room read
        // "unknown" for one step and the next step lit the lamp as an arrival (2026-12-05).
        val fresh = reports.filter { nowMs - it.atMs <= freshMs }
        if (fresh.isEmpty()) return null
        return fresh.any { it.present }
    }

    /** People seen by the fresh reports (Kinects may see the same person: an upper bound). */
    fun count(reports: Collection<Report>, nowMs: Long, freshMs: Long = FRESH_MS): Int =
        reports.filter { nowMs - it.atMs <= freshMs && it.present }.sumOf { it.count }

    data class Input(
        val nowMs: Long,
        /** The lamp is on now (Android awake, no lamp-off). */
        val lit: Boolean,
        /** When the lamp came on (it counts as use: never off right after on). */
        val litSinceMs: Long,
        /** Last key, command or other sign of a person (presence and playback included). */
        val lastActivityMs: Long,
        val room: Boolean?,
        val playing: Boolean,
        /** `standby_idle_min`, clamped to [MIN_OFF_MIN]..[MAX_OFF_MIN]. */
        val offAfterMin: Int,
        /** Last real input of a person (key, command, action, a lamp-on asked for): presence and playback don't count. */
        val lastHumanMs: Long = lastActivityMs,
        val capMin: Int = CAP_MIN,
    )

    data class Decision(
        val off: Boolean,
        /** Why the lamp stays on or goes off, for status and logs. */
        val reason: String,
        /** Seconds until the auto-off, null = not counting (held or already off). */
        val secondsLeft: Long?,
        /** Seconds until the cap turns the lamp off whatever holds it, null = off. */
        val capLeft: Long? = null,
        /** This off is the cap's: presence must not turn the lamp back on, only a person. */
        val cap: Boolean = false,
    )

    fun autoOff(i: Input): Decision {
        if (!i.lit) return Decision(false, "off", null)
        val capIdle = (i.nowMs - maxOf(i.lastHumanMs, i.litSinceMs)).coerceAtLeast(0)
        val capLeftMs = i.capMin * 60_000L - capIdle
        if (capLeftMs <= 0) return Decision(true, "no input for ${i.capMin} min", 0, 0, cap = true)
        val capLeft = (capLeftMs + 999) / 1000
        if (i.playing) return Decision(false, "held: something is playing", null, capLeft)
        if (i.room == true) return Decision(false, "held: someone in the room", null, capLeft)
        val offAfter = i.offAfterMin.coerceIn(MIN_OFF_MIN, MAX_OFF_MIN)
        val since = maxOf(i.lastActivityMs, i.litSinceMs)
        val idle = (i.nowMs - since).coerceAtLeast(0)
        val left = offAfter * 60_000L - idle
        if (left <= 0) return Decision(true, "idle $offAfter min", 0, capLeft)
        return Decision(false, "counting", (left + 999) / 1000, capLeft)
    }

    /**
     * Arrival with the lamp off: may presence turn it on? Not during a person's manual hold, and
     * never after a cap off ([capOff]): the room has been "occupied" for two hours without anyone
     * touching anything, so presence is not trusted again until a person does.
     */
    fun mayRelight(nowMs: Long, manualUntilMs: Long, capOff: Boolean): Boolean = !capOff && nowMs >= manualUntilMs

    /** What a short Power press does on a wall whose agent reads the power key itself (plan power-key v1, [RoomPower.press]). */
    enum class PowerPress { ON, OFF, NONE }

    /**
     * The remote's Power frame reaches the IR reader (any key: lamp on) and the power-key reader at
     * the same moment. A lamp a remote key lit less than this ago was lit by this very press, so the
     * press must not switch it straight off again.
     */
    const val POWER_SAME_PRESS_MS = 1_000L

    /**
     * A projector aimed at the ceiling or the floor whose scene has no picture for it shows black
     * (ceiling-floor plan v1, CF4): its lamp goes off after this. The wait keeps a quick scene flip
     * from switching the lamp off and on again.
     */
    const val SURFACE_DARK_MS = 20_000L

    /**
     * A person at work on this projector (lit from its own page or button, corners by hand, a fit): it stays lit this
     * long after the last touch, picture or not (owner 2026-12-28: the floor went dark while its corners were being set).
     */
    const val WORK_HOLD_MS = 5 * 60_000L

    /** [why] (as given to the agent's `Lamp.on`): a person lit this very projector, not the room it is in. */
    fun litHere(why: String): Boolean = why.startsWith("api ") || why == "power key"

    /**
     * Turn the lamp off now for a dark surface? [darkSinceMs]: since when the surface is dark (-1 =
     * it isn't). Counted from the later of that and the lamp coming on (a wake, a key, Home
     * Assistant), and never during a person's manual hold. Playback and presence don't hold it:
     * the media and the people are on the walls.
     */
    fun surfaceDarkOff(nowMs: Long, darkSinceMs: Long, litSinceMs: Long, manualUntilMs: Long): Boolean =
        darkSinceMs >= 0 && nowMs >= manualUntilMs && nowMs - maxOf(darkSinceMs, litSinceMs) >= SURFACE_DARK_MS

    /**
     * Arrival edge: the room was seen empty and is now occupied. One instance per unit; the rule
     * runs on every wall, so each wall turns itself on (no fan-out needed). Unknown is not empty: a
     * Kinect that went quiet for a moment (a stalled feed, a member's link, an agent start) and
     * comes back with "someone here" is no arrival unless the last thing it said was "empty".
     */
    class Arrival {
        /** The last word that wasn't "unknown". */
        private var known: Boolean? = null

        /** True once per arrival; [manualUntilMs] swallows arrivals right after a manual off, [capOff] all of them. */
        fun update(room: Boolean?, nowMs: Long, manualUntilMs: Long, capOff: Boolean = false): Boolean {
            val was = known
            if (room != null) known = room
            if (room != true || was != false) return false
            return mayRelight(nowMs, manualUntilMs, capOff)
        }
    }

    /**
     * The lamp is never lit without the fan (owner 2026-12-05; the fan alone in the dark is fine,
     * [FanCool]). Walls with a fan switch only: the lamp-on switches the fan on once, and anything
     * that switched it off afterwards (p2 2026-12-05: a bench script, 1 h 40 min lit at 81-94 °C with
     * the fan at 0) went unseen. Every step the switch is read; every [checkMs] the tach too. A fan
     * still under [MIN_RPM] one check after it was switched on again: lamp off.
     */
    class LitFan(private val graceMs: Long = 5_000L, private val checkMs: Long = 10_000L, private val minRpm: Int = MIN_RPM) {
        enum class Action { NONE, FAN_ON, LAMP_OFF }
        companion object {
            /**
             * Under this the fan is not doing its work (owner 2026-12-05: "make sure the fan actually
             * still works"). The walls with a switch (p1, p2, p3, p7) turn at 1800-2600 with the lamp
             * lit, and 1725 was the lowest in the second a switched-off fan took to come back.
             */
            const val MIN_RPM = 500
        }
        private var checkedAt = 0L
        /** When a stopped fan was switched on again, -1 = it turns. */
        private var stoppedAt = -1L

        /** [switchOn]: the fan switch reads on; [rpm]: the tach, read only when a check is due (null = unreadable). */
        fun update(lit: Boolean, litSinceMs: Long, switchOn: Boolean, nowMs: Long, rpm: () -> Int?): Action {
            if (!lit) { stoppedAt = -1; return Action.NONE }
            if (nowMs - litSinceMs < graceMs) return Action.NONE // the lamp starts at once, the fan spins up
            if (!switchOn) {
                if (stoppedAt < 0) { stoppedAt = nowMs; checkedAt = nowMs }
                return Action.FAN_ON
            }
            if (nowMs - checkedAt < checkMs) return Action.NONE
            checkedAt = nowMs
            if ((rpm() ?: return Action.NONE) >= minRpm) { stoppedAt = -1; return Action.NONE }
            if (stoppedAt >= 0) { stoppedAt = -1; return Action.LAMP_OFF }
            stoppedAt = nowMs
            return Action.FAN_ON
        }
    }

    /**
     * Hot in the dark (plan dark-pause v1 D2). The fan runs only with the lamp, so a dark wall cools
     * by itself only as far as its idle load allows. First shed (the Kinect presence slows down);
     * light the lamp for the fan only when the SoC stays at [RELIGHT_MC] for [RELIGHT_AFTER_MS];
     * go dark again once it is back under [COOL_MC], unless someone used the wall meanwhile.
     */
    class HotDark(
        /** False where the fan can run with the lamp off (HY450, [FanCool]): never light the lamp for the fan. */
        private val relight: Boolean = true,
    ) {
        enum class Action { NONE, SHED, UNSHED, RELIGHT, REDARK }

        var shed = false; private set
        /** The lamp is on because we lit it for the fan. */
        var relit = false; private set
        private var hotSinceMs = -1L
        private var relitActivityMs = 0L

        /** [dark]: lamp off now; [mc]: SoC milli-°C; [activityMs]: the wall's last activity. */
        fun update(dark: Boolean, mc: Int, nowMs: Long, activityMs: Long): Action {
            if (relit) {
                if (dark) { relit = false } // someone turned it off again: a new dark spell
                else {
                    if (activityMs != relitActivityMs) { relit = false; return Action.NONE } // in use: stays lit
                    if (mc >= COOL_MC) return Action.NONE
                    relit = false
                    return Action.REDARK
                }
            }
            if (!dark) { shed = false; hotSinceMs = -1; return Action.NONE }
            if (relight && mc >= RELIGHT_MC) {
                if (hotSinceMs < 0) hotSinceMs = nowMs
                if (nowMs - hotSinceMs >= RELIGHT_AFTER_MS) {
                    hotSinceMs = -1; shed = false; relit = true
                    return Action.RELIGHT
                }
            } else hotSinceMs = -1
            if (!shed && mc >= SHED_MC) { shed = true; return Action.SHED }
            if (shed && mc < COOL_MC) { shed = false; return Action.UNSHED }
            return Action.NONE
        }

        /** After the RELIGHT: the relight itself counts as activity, so remember where it left it. */
        fun noteRelit(activityMs: Long) { relitActivityMs = activityMs }

        companion object {
            const val SHED_MC = 75_000
            const val COOL_MC = 70_000
            /**
             * 90 °C since 2026-11-16 (owner; was 85): p8 peaks at ~86 °C after every lit session (the
             * lamp's heat with the fan stopped) and settles near 78 °C, so 85 relit it every ~13 min.
             * The kernel only throttles from 90 °C and shuts down at 115 °C.
             */
            const val RELIGHT_MC = 90_000
            const val RELIGHT_AFTER_MS = 60_000L
        }
    }

    /**
     * The fan without the lamp (HY450 only: its fan has its own switch). In the dark the fan goes on
     * at the critical alarm and off again [OFF_BELOW_WARN_MC] below the warning (owner, 2026-10-29).
     * Never later than [ON_MAX_MC]: the critical alarm went to 90 °C for the walls that can't cool in
     * the dark (2026-11-16), and a wall that can has no reason to wait that long.
     * Lit, the fan runs with the lamp and this stays out of the way.
     */
    class FanCool {
        var on = false; private set

        /** True: switch the fan on, false: off, null: leave it. Thresholds are the alarm's, milli-°C. */
        fun update(dark: Boolean, mc: Int, warnMc: Int, critMc: Int): Boolean? {
            if (!dark) { on = false; return null }
            if (mc <= 0) return null
            if (!on && mc >= minOf(critMc, ON_MAX_MC)) { on = true; return true }
            if (on && mc <= warnMc - OFF_BELOW_WARN_MC) { on = false; return false }
            return null
        }

        companion object {
            const val OFF_BELOW_WARN_MC = 10_000
            const val ON_MAX_MC = 85_000
        }
    }
}
