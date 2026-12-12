package io.github.bogdanr.polyorama.core.remote

/**
 * A computer keyboard as the room's remote (keyboard plan KB2-KB5, owner 2026-12-11): arrows move, Enter is OK,
 * Esc and Backspace are Back, 1-9 pick the wall, and the keys a remote doesn't have (app launchers, Alt+Tab,
 * brightness) never reach Android, which would open something over the wall.
 *
 * Pure, so it is tested on the host. The codes are Android's `KeyEvent.KEYCODE_*` and `META_*` values (public,
 * stable API), copied because core has no Android classes.
 */
object KeyboardKeys {
    const val HOME = 3
    const val BACK = 4
    const val DPAD_UP = 19
    const val DPAD_DOWN = 20
    const val DPAD_LEFT = 21
    const val DPAD_RIGHT = 22
    const val DPAD_CENTER = 23
    const val TAB = 61
    const val ENTER = 66
    const val DEL = 67
    const val MENU = 82
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val PAGE_DOWN = 93
    const val ESCAPE = 111
    const val META_LEFT = 117
    const val META_RIGHT = 118
    const val NUMPAD_ENTER = 160
    const val CHANNEL_UP = 166
    const val SETTINGS = 176
    private const val DIGIT_1 = 8
    private const val DIGIT_9 = 16
    private const val NUMPAD_1 = 145
    private const val NUMPAD_9 = 153

    const val META_SHIFT_ON = 0x1
    const val META_ALT_ON = 0x2
    const val META_CTRL_ON = 0x1000
    const val META_META_ON = 0x10000
    const val META_NUM_LOCK_ON = 0x200000
    private const val MODIFIERS = META_SHIFT_ON or META_ALT_ON or META_CTRL_ON or META_META_ON

    /**
     * Keys a keyboard has and a remote doesn't, that make Android open something over the wall (a browser, mail,
     * the calculator, recent apps, the assistant) or change the panel's brightness. SEARCH stays: apps use it.
     */
    private val SWALLOWED = setOf(
        64,  // EXPLORER
        65,  // ENVELOPE
        120, // SYSRQ (screenshot)
        174, // BOOKMARK
        187, // APP_SWITCH
        204, // LANGUAGE_SWITCH
        207, // CONTACTS
        208, // CALENDAR
        209, // MUSIC
        210, // CALCULATOR
        219, // ASSIST
        220, // BRIGHTNESS_DOWN
        221, // BRIGHTNESS_UP
        231, // VOICE_ASSIST
        284, // ALL_APPS
    )

    /** The room's key for a keyboard key (what the pad relay sends to the active wall), or null: it stays here. */
    fun key(code: Int): Key? = when (code) {
        DPAD_UP -> Key.UP
        DPAD_DOWN -> Key.DOWN
        DPAD_LEFT -> Key.LEFT
        DPAD_RIGHT -> Key.RIGHT
        ENTER, NUMPAD_ENTER, DPAD_CENTER -> Key.OK
        ESCAPE, DEL, BACK -> Key.BACK
        MENU, SETTINGS -> Key.MENU
        // The Windows key is the remote's Home (owner 2026-12-12): out of anything, on every wall.
        HOME, META_LEFT, META_RIGHT -> Key.HOME
        MEDIA_PLAY_PAUSE -> Key.PLAY_PAUSE
        TAB, PAGE_DOWN, MEDIA_NEXT, CHANNEL_UP -> Key.NEXT_WALL
        else -> null
    }

    /**
     * The wall (0-based index; walls are numbered from 1 on screen) a digit picks: 1-9 on the top row with no
     * modifier, or on the numpad with Num Lock on (off, the numpad's 2/4/6/8 are arrows). Null for anything else.
     */
    fun wall(code: Int, meta: Int): Int? {
        if (meta and MODIFIERS != 0) return null
        return when (code) {
            in DIGIT_1..DIGIT_9 -> code - DIGIT_1
            in NUMPAD_1..NUMPAD_9 -> if (meta and META_NUM_LOCK_ON != 0) code - NUMPAD_1 else null
            else -> null
        }
    }

    /** The Windows key alone: Home. */
    fun isHome(code: Int): Boolean = code == META_LEFT || code == META_RIGHT

    /** Never given to Android: see [SWALLOWED]; also Alt/Meta+Tab (recent apps) and any Meta shortcut. */
    fun swallowed(code: Int, meta: Int): Boolean =
        code in SWALLOWED || (!isHome(code) && meta and META_META_ON != 0) || (code == TAB && meta and META_ALT_ON != 0)

    /**
     * On our own screens (not while typing in a text field): the keyboard key as the remote key the screens were
     * written for, or null (unchanged). Esc and Backspace are Back, Enter is the D-pad's centre.
     */
    fun forScreens(code: Int): Int? = when (code) {
        ESCAPE, DEL -> BACK
        ENTER, NUMPAD_ENTER -> DPAD_CENTER
        else -> null
    }
}
