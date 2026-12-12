package io.github.bogdanr.polyorama.core.api

/**
 * Power safety for requests coming over the API (plan web-ui v1 W2.5): a chattering PIR or a
 * looping automation must not cycle the lamp or bypass the watchdog invariants (v3 1.4).
 *
 * - Standby is refused, for every caller, only when this unit can't do it safely (standby plan v3
 *   1.3): the agent passes the problem (no device admin, last watchdog write failed), which names
 *   the fix. The guard has no modes: the agent alone owns the lamp.
 * - External callers (HA, scripts) may switch the lamp whenever they like, except in a loop: more
 *   than [maxSwitches] switches in [windowMs] are refused until the window clears. The LED lamp has
 *   no minimum on-time (owner 2026-12-12: the old 30 s minimum before an off helped nobody). The
 *   walls' own peers and local calls are exempt: those are a person pressing a key on the remote.
 * - Asking for the state the unit is already in is a no-op that always succeeds.
 */
class PowerPolicy(val maxSwitches: Int = 6, val windowMs: Long = 120_000) {
    data class Decision(val run: Boolean, val ok: Boolean, val reason: String)

    /** When external callers switched the lamp, newest last (only the last [maxSwitches] kept). */
    private val switches = ArrayDeque<Long>()

    @Synchronized
    fun standby(nowMs: Long, interactive: Boolean, problem: String?, exempt: Boolean): Decision = when {
        !interactive -> Decision(run = false, ok = true, reason = "already in standby")
        problem != null -> Decision(false, false, "refused: $problem")
        else -> switch(nowMs, exempt, "standby")
    }

    @Synchronized
    fun wake(nowMs: Long, interactive: Boolean, exempt: Boolean): Decision =
        if (interactive) Decision(run = false, ok = true, reason = "already awake") else switch(nowMs, exempt, "wake")

    private fun switch(nowMs: Long, exempt: Boolean, what: String): Decision {
        if (exempt) return Decision(true, true, what)
        while (switches.isNotEmpty() && nowMs - switches.first() >= windowMs) switches.removeFirst()
        if (switches.size >= maxSwitches) return Decision(false, false,
            "refused: switched ${switches.size} times in ${windowMs / 60_000} min, a loop? again in ${(windowMs - (nowMs - switches.first()) + 999) / 1000} s")
        switches.addLast(nowMs)
        return Decision(true, true, what)
    }
}
