package io.github.bogdanr.polyorama.agent

/**
 * Magisk shows "Polyorama was granted superuser access" on the wall for every su session (owner
 * 2026-11-04: "very annoying"). Its per-app `notification` flag (`policies` table) turns that toast
 * off for this app only; root access itself is unchanged. The row exists once Magisk has granted
 * this uid, so the flag goes in front of a su call the agent makes anyway (no extra toast): the
 * first one after an install still shows, later ones don't. A reinstall gives a new uid and a new
 * row, set again the same way. Harmless without Magisk (the command fails quietly).
 */
object MagiskQuiet {
    /** A prefix for a `su -c` script: always succeeds, prints nothing. */
    fun prefix(): String =
        "magisk --sqlite \"UPDATE policies SET notification=0 WHERE uid=${android.os.Process.myUid()}\" >/dev/null 2>&1; "
}
