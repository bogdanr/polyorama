package io.github.bogdanr.polyorama.core.lamp

/**
 * When the lamp turns off by itself and when presence turns it back on (lamp plan 2026-10-18,
 * steps 4.1/4.3/4.4). Pure, so it runs in unit tests; the agent's `Lamp` feeds it once a second.
 *
 * One rule protects the projector: with the lamp on, no sign of use for [Input.offAfterMin]
 * minutes turns it off. Signs of use: a remote key, a command (API, HA, web UI), someone seen by
 * any Kinect of the cluster, or something playing (Plex, YouTube…). Turning the lamp on is the
 * other half: a key, a command, or (setting `presence_on`) someone entering an empty room.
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

    /** After a lamp-off by a person, presence can't turn it back on for this long. */
    const val MANUAL_HOLD_MS = 120_000L

    /**
     * The room, from 0..N Kinects: true = someone is seen by any fresh report, false = every
     * fresh report says empty, null = no fresh report (no Kinect, or none answering). Null never
     * holds the lamp on and never turns it off by itself.
     */
    fun room(reports: Collection<Report>, nowMs: Long, freshMs: Long = FRESH_MS): Boolean? {
        val fresh = reports.filter { nowMs - it.atMs in 0..freshMs }
        if (fresh.isEmpty()) return null
        return fresh.any { it.present }
    }

    /** People seen by the fresh reports (Kinects may see the same person: an upper bound). */
    fun count(reports: Collection<Report>, nowMs: Long, freshMs: Long = FRESH_MS): Int =
        reports.filter { nowMs - it.atMs in 0..freshMs && it.present }.sumOf { it.count }

    data class Input(
        val nowMs: Long,
        /** The lamp is on now (Android awake, no lamp-off). */
        val lit: Boolean,
        /** When the lamp came on (it counts as use: never off right after on). */
        val litSinceMs: Long,
        /** Last key, command or other sign of a person. */
        val lastActivityMs: Long,
        val room: Boolean?,
        val playing: Boolean,
        /** `standby_idle_min`: 0 = never. */
        val offAfterMin: Int,
    )

    data class Decision(
        val off: Boolean,
        /** Why the lamp stays on or goes off, for status and logs. */
        val reason: String,
        /** Seconds until the auto-off, null = not counting (held, never, or already off). */
        val secondsLeft: Long?,
    )

    fun autoOff(i: Input): Decision {
        if (!i.lit) return Decision(false, "off", null)
        if (i.offAfterMin <= 0) return Decision(false, "auto-off disabled", null)
        if (i.playing) return Decision(false, "held: something is playing", null)
        if (i.room == true) return Decision(false, "held: someone in the room", null)
        val since = maxOf(i.lastActivityMs, i.litSinceMs)
        val idle = (i.nowMs - since).coerceAtLeast(0)
        val limit = i.offAfterMin * 60_000L
        val left = limit - idle
        if (left <= 0) return Decision(true, "idle ${i.offAfterMin} min", 0)
        return Decision(false, "counting", (left + 999) / 1000)
    }

    /**
     * Arrival edge: the room turned occupied (from empty or unknown). One instance per unit; the
     * rule runs on every wall, so each wall turns itself on (no fan-out needed).
     */
    class Arrival {
        private var last: Boolean? = null

        /** True once per arrival; [manualUntilMs] swallows arrivals right after a manual off. */
        fun update(room: Boolean?, nowMs: Long, manualUntilMs: Long): Boolean {
            val prev = last
            last = room
            if (room != true || prev == true) return false
            return nowMs >= manualUntilMs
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
            const val RELIGHT_MC = 85_000
            const val RELIGHT_AFTER_MS = 60_000L
        }
    }

    /**
     * The fan without the lamp (HY450 only: its fan has its own switch). In the dark the fan goes on
     * at the critical alarm and off again [OFF_BELOW_WARN_MC] below the warning (owner, 2026-10-29).
     * Lit, the fan runs with the lamp and this stays out of the way.
     */
    class FanCool {
        var on = false; private set

        /** True: switch the fan on, false: off, null: leave it. Thresholds are the alarm's, milli-°C. */
        fun update(dark: Boolean, mc: Int, warnMc: Int, critMc: Int): Boolean? {
            if (!dark) { on = false; return null }
            if (mc <= 0) return null
            if (!on && mc >= critMc) { on = true; return true }
            if (on && mc <= warnMc - OFF_BELOW_WARN_MC) { on = false; return false }
            return null
        }

        companion object {
            const val OFF_BELOW_WARN_MC = 10_000
        }
    }
}
