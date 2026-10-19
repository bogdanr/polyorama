package io.github.bogdanr.polyorama.core.adult

/**
 * The adult section's lock (adult plan v2, 1.1). Unlocking records the Android boot id; the section
 * is open only while that id is still the current one. So an agent restart or update keeps it open
 * and a reboot locks it again, without anything having to run at shutdown.
 *
 * [bootId] reads `/proc/sys/kernel/random/boot_id` on the unit (a fake in tests); [store] keeps
 * the recorded id (a file in the agent's private dir). Fail-closed: an empty or unreadable boot
 * id never counts as unlocked.
 */
class AdultGate(private val bootId: () -> String?, private val store: Store) {
    interface Store {
        fun read(): String?
        fun write(v: String?)
    }

    /** Called after every change ([unlock], [lock]) with the new state. */
    @Volatile var onChange: ((Boolean) -> Unit)? = null

    fun isUnlocked(): Boolean {
        val b = bootId()?.trim().orEmpty()
        if (b.isEmpty()) return false
        return store.read()?.trim() == b
    }

    /** Opens the section until the next reboot; false when the boot id can't be read. */
    fun unlock(): Boolean {
        val b = bootId()?.trim().orEmpty()
        if (b.isEmpty()) return false
        val was = isUnlocked()
        store.write(b)
        if (!was) onChange?.invoke(true)
        return true
    }

    fun lock() {
        val was = isUnlocked()
        store.write(null)
        if (was) onChange?.invoke(false)
    }

    companion object {
        /** Below this head height (m above the floor) a real person counts as a child (1.7). */
        const val KID_HEIGHT_M = 1.40f
        /** Lower bound: shorter "people" are noise (a pet, a bag), not a child. */
        const val KID_MIN_M = 0.60f
        /** A child in view this long blacks the adult scenes out on every wall... */
        const val KID_HOLD_MS = 1000L
        /** ...until they have been gone this long. */
        const val KID_RESUME_MS = 30_000L

        /** Refusal text of every entry point (HTTP 403 body `error`). */
        const val LOCKED = "adult_locked"
    }
}
