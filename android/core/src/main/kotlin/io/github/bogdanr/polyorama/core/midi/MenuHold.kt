package io.github.bogdanr.polyorama.core.midi

/**
 * The pad's way back to the menu from anywhere (SMC-PAD plan PD9, owner 2026-12-04: "We need a universal go back to menu
 * key when using the SMC pad. [...] long press (3s) [...] It should work everywhere, instruments, schenes, apps,
 * everywhere. After 1s it should show an overlay that soon it will take us back to menu"; then: "instead of play button
 * let's use the < button everywhere for going back to the main menu. It makes more sense"): `<` ([ROLE]) held.
 *
 * - [SHOW_MS] held: [Event.SHOW] (the wall shows a home icon whose ring fills over the time left, owner: "maybe just a
 *   home icon is enough?").
 * - [GO_MS] held: [Event.GO] (Home), once; the release after it is nothing.
 * - Let go before [SHOW_MS]: a tap ([up] true), `<` as it always was. Let go after the icon showed: [Event.CANCEL], and
 *   nothing else (the icon said "keep holding for the menu"; letting go is changing one's mind).
 *
 * Not thread-safe: the owner calls it under its device's lock; [onEvent] is called there too. [clock] is in ms.
 */
class MenuHold(private val clock: () -> Long) {
    enum class Event { SHOW, CANCEL, GO }

    @Volatile var onEvent: ((Event) -> Unit)? = null

    /** `<` is down and the hold has not gone yet (a flag, not the time: a still surface's clock is 0). */
    var holding = false
        private set
    private var since = 0L
    private var shown = false

    /** `<` went down; a repeat of a press already held changes nothing. */
    fun down() {
        if (holding) return
        holding = true; shown = false; since = clock()
    }

    /** `<` came up: true = a tap (let go before [SHOW_MS]); false = cancelled, or nothing was held (it went already). */
    fun up(): Boolean {
        if (!holding) return false
        val held = clock() - since
        if (held >= GO_MS) { go(); return false }        // let go late without a tick in between: it still goes
        holding = false
        if (shown) { shown = false; onEvent?.invoke(Event.CANCEL); return false }
        return held < SHOW_MS
    }

    /** Fires what is due; true while the hold still waits (call again in ~50 ms). */
    fun tick(): Boolean {
        if (!holding) return false
        val held = clock() - since
        if (held >= GO_MS) { go(); return false }
        if (held >= SHOW_MS && !shown) { shown = true; onEvent?.invoke(Event.SHOW) }
        return true
    }

    /** Forgets a hold (the target changed, the device went): the icon goes if it showed. */
    fun reset() {
        if (!holding) return
        holding = false
        if (shown) { shown = false; onEvent?.invoke(Event.CANCEL) }
    }

    private fun go() {
        holding = false; shown = false
        onEvent?.invoke(Event.GO)
    }

    companion object {
        /** The button role held for the menu: `<`. */
        const val ROLE = "prev"
        /** The icon on the wall while it is held. */
        const val ICON = "home"
        /** The icon shows once `<` is held this long. */
        const val SHOW_MS = 1000L
        /** Held this long: Home. */
        const val GO_MS = 3000L
    }
}
