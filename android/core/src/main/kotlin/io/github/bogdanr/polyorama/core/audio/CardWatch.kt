package io.github.bogdanr.polyorama.core.audio

/**
 * Notices a USB sound card that the kernel reset while Android kept its output open.
 *
 * Measured on p3 (2026-12-19, plan room-sound-v2 "RS5c"): the kernel reset the card twelve seconds into a
 * YouTube video. The sound driver let go of the card and took it again half a second later, under the same
 * number; Android never saw it leave, so its output stayed open and went on counting what it wrote while two
 * to three seconds of it went nowhere. From then on that output's clock was 3.5 s behind for good (our own
 * check read 3340 ms written-to-heard instead of 189). A player that feeds sound by that clock (YouTube, and
 * any other that keeps picture and sound together) writes a third of a second, sees nothing played, and
 * stalls; it tried again every 25 s for ten minutes. Only a new output cures it: the audio services again.
 *
 * What gives the reset away: the card's kernel object is another one (its sysfs entry has a new number) while
 * the card kept its name. A card that was unplugged for longer than [goneMs] is a card someone plugged in:
 * Android saw that one leave and opens a clean output by itself.
 *
 * Who reset it that evening: the kernel's keyboard driver (usbhid), which holds the card's volume buttons. After a
 * second of transfer errors on those it resets the whole device, and the sound driver cannot stay on a card
 * through a reset. The mini keyboard on the same port was reset every few seconds in the same minutes. So the
 * agent also takes the buttons from that driver (`RoomReceiver.detachButtons`); this watch is for what is left.
 *
 * Resets in a row (two came 13 s apart): the first [maxHeals] in [windowMs] are cured at once, later ones when the
 * card has been left alone for [quietMs], so that a card that keeps resetting costs one restart a minute at most
 * and is still left with a right clock in the end.
 */
class CardWatch(private val maxHeals: Int = 3, private val windowMs: Long = 600_000, private val goneMs: Long = 5_000, private val quietMs: Long = 60_000) {
    /** Card name -> its kernel object and when it was last there. */
    private val seen = HashMap<String, Pair<Long, Long>>()
    private val heals = ArrayDeque<Long>()
    private var lastReset = 0L

    /** Resets noticed since the start, cured or not. */
    var resets = 0; private set
    /** A reset is not cured yet (the cure waits for a quiet minute, or for the caller to be free). */
    var owed = false; private set
    /** True while cures wait for a quiet minute: the card keeps resetting. */
    var storm = false; private set

    /**
     * [cards]: every USB sound card now, name -> the number of its kernel object. True when one of them was
     * reset and the audio services must start again now.
     */
    fun step(now: Long, cards: Map<String, Long>): Boolean {
        for ((name, id) in cards) {
            val was = seen[name]
            if (was != null && was.first != id && now - was.second <= goneMs) { resets++; owed = true; lastReset = now }
            seen[name] = id to now
        }
        seen.entries.removeAll { it.key !in cards && now - it.value.second > goneMs }
        if (!owed) return false
        while (heals.isNotEmpty() && now - heals.first() > windowMs) heals.removeFirst()
        storm = heals.size >= maxHeals
        if (storm && now - lastReset < quietMs) return false
        owed = false
        heals.addLast(now)
        return true
    }
}
