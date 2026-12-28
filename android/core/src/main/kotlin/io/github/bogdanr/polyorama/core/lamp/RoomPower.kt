package io.github.bogdanr.polyorama.core.lamp

/**
 * The remote drives a room, not one wall (owner 2026-12-12, plan room-power v1).
 *
 * - **Power** decides for the room: any wall of the room lit -> the whole room off, every wall dark
 *   -> the whole room on. Every wall in reach of the remote hears the same frame; each decides from the
 *   same picture of the room (taken before anything changed), and the first one also tells the others
 *   ([Word.OFF] / [Word.ON]), so a wall out of reach follows. A wall told within [SAME_PRESS_MS] takes
 *   its own reading of that press as the same press. Before this, a wall that was already dark (dark
 *   for a video, idle) toggled *on* and woke every wall that had just gone off (lamp logs 2026-12-11 22:30).
 * - **Other keys** light a dark wall only when they could be meant for it: while another wall of the
 *   room is lit, the remote is driving that wall (volume, arrows, OK in YouTube), and only Home and
 *   Power light the dark ones. With the whole room dark any key lights it, as before ([Word.WAKE]).
 */
object RoomPower {
    /** One press of Power reaches every wall within this; a second reading of it inside the window is the same press. */
    const val SAME_PRESS_MS = 3_000L

    /** What a wall tells the others of its room; [word] is what `POST /api/lamp/room?do=` carries. */
    enum class Word(val word: String) {
        /** Power, room off. */
        OFF("off"),
        /** Power, room on. */
        ON("on"),
        /** Another key lit a wall of a dark room: the room comes on. Not a Power press. */
        WAKE("wake");

        companion object {
            fun of(word: String?): Word? = entries.firstOrNull { it.word == word }
        }
    }

    /** A remote key as far as the lamp cares. */
    enum class Key { POWER, HOME, OTHER }

    /** The kernel IR decoder's device: Linux key codes. */
    const val IR_DEVICE = "sunxi-ir"
    /** The vendor's IR device on HY300 / HY350 (H713): its own code table ([key]). */
    const val IR_UINPUT_DEVICE = "sunxi-ir-uinput"

    /**
     * The key a [device]'s EV_KEY [code] names (-1: a frame with no key code). `sunxi-ir` sends Linux
     * codes (its `sunxi-ir.kl`: 102 HOME, 116 POWER); `sunxi-ir-uinput` sends the vendor's table, mostly
     * Android key codes (`sunxi-ir-uinput.kl`: 3 HOME, 116 POWER, 177 TV_POWER, 180 STB_POWER).
     */
    fun key(device: String, code: Int): Key = when (device) {
        IR_UINPUT_DEVICE -> when (code) { 3 -> Key.HOME; 116, 177, 180 -> Key.POWER; else -> Key.OTHER }
        else -> when (code) { 102, 172 -> Key.HOME; 116 -> Key.POWER; else -> Key.OTHER }
    }

    /** An Android key code (a key that reached a dark wall's black screen). */
    fun androidKey(keyCode: Int): Key = when (keyCode) {
        3 -> Key.HOME                 // KEYCODE_HOME
        26, 177, 180 -> Key.POWER     // KEYCODE_POWER, TV_POWER, STB_POWER
        else -> Key.OTHER
    }

    /** May [key] light a dark wall? [othersLit]: another wall of the room is lit. */
    fun keyLights(key: Key, othersLit: Boolean): Boolean = key != Key.OTHER || !othersLit

    /**
     * A short Power press on this wall. [selfLit]: this wall's lamp is lit; [othersLit]: another wall of
     * the room is; [toldAtMs]: when the room was last told a Power word (by a wall or this one), -1 = never;
     * [litByKeyAtMs]: when a remote key last lit this wall (the IR reader hears the same Power frame).
     */
    fun press(interactive: Boolean, selfLit: Boolean, othersLit: Boolean, nowMs: Long, toldAtMs: Long, litByKeyAtMs: Long): LampPolicy.PowerPress = when {
        !interactive -> LampPolicy.PowerPress.NONE
        toldAtMs >= 0 && nowMs - toldAtMs < SAME_PRESS_MS -> LampPolicy.PowerPress.NONE
        selfLit && litByKeyAtMs >= 0 && nowMs - litByKeyAtMs < LampPolicy.POWER_SAME_PRESS_MS -> LampPolicy.PowerPress.NONE
        selfLit || othersLit -> LampPolicy.PowerPress.OFF
        else -> LampPolicy.PowerPress.ON
    }

    /** The projector's own button, as its input devices are named (H726 and p10; H713), not a remote's. */
    fun ownButton(device: String): Boolean = device == "gpio_keys" || device == "sunxi-keyboard"

    /**
     * The own button of a dark projector lights that projector alone (owner 2026-12-28: he pressed it on the dark
     * floor to light it, and the whole room went off). Lit, or on a remote, [press] decides for the room.
     */
    fun lightsAlone(device: String, interactive: Boolean, selfLit: Boolean): Boolean = ownButton(device) && interactive && !selfLit

    /**
     * A word from another wall: act on it, unless this wall decided the other way for the same press
     * ([mine], at [mineAtMs]). Both read the room before anything changed, so that is only a race, and
     * the decision already made here stands: a wake right after this wall's Power off is what relit
     * half the room on 2026-12-11.
     */
    fun follow(word: Word, nowMs: Long, mine: Word?, mineAtMs: Long): Boolean {
        if (mine == null || mineAtMs < 0 || nowMs - mineAtMs >= SAME_PRESS_MS) return true
        return if (mine == Word.OFF) word == Word.OFF else word != Word.OFF
    }
}
