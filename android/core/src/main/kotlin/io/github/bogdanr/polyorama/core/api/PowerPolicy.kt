package io.github.bogdanr.polyorama.core.api

/**
 * Power safety for requests coming over the API (plan web-ui v1 W2.5): a chattering PIR or a
 * looping automation must not cycle the lamp or bypass the watchdog invariants (v3 1.4).
 *
 * - Standby is refused, for every caller, only when this unit can't do it safely (standby plan v3
 *   1.3): the agent passes the problem (no device admin, last watchdog write failed), which names
 *   the fix. The guard has no modes: the agent alone owns the lamp.
 * - External callers (HA, scripts) can't put a wall to sleep less than [minOnMs] after it woke,
 *   and can't wake it more often than every [minWakeGapMs]. The walls' own peers and local calls
 *   are exempt: those are a person pressing a key on the remote.
 * - Asking for the state the unit is already in is a no-op that always succeeds.
 */
class PowerPolicy(val minOnMs: Long = 120_000, val minWakeGapMs: Long = 60_000) {
    data class Decision(val run: Boolean, val ok: Boolean, val reason: String)

    private var lastWakeMs = Long.MIN_VALUE

    @Synchronized
    fun standby(nowMs: Long, interactive: Boolean, problem: String?, awakeForMs: Long, exempt: Boolean): Decision = when {
        !interactive -> Decision(run = false, ok = true, reason = "already in standby")
        problem != null -> Decision(false, false, "refused: $problem")
        !exempt && awakeForMs in 0 until minOnMs -> Decision(false, false,
            "refused: awake for ${awakeForMs / 1000} s, minimum ${minOnMs / 1000} s before standby")
        else -> Decision(true, true, "standby")
    }

    @Synchronized
    fun wake(nowMs: Long, interactive: Boolean, exempt: Boolean): Decision {
        if (interactive) return Decision(run = false, ok = true, reason = "already awake")
        if (!exempt && lastWakeMs != Long.MIN_VALUE && nowMs - lastWakeMs < minWakeGapMs) {
            return Decision(false, false,
                "refused: last wake ${(nowMs - lastWakeMs) / 1000} s ago, minimum ${minWakeGapMs / 1000} s between wakes")
        }
        lastWakeMs = nowMs
        return Decision(true, true, "wake")
    }
}
