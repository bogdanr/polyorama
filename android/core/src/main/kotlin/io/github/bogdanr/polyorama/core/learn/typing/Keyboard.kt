package io.github.bogdanr.polyorama.core.learn.typing

/*
 * Tastez (plan 2026-12-11-polyorama-typing-v1): the Romanian keyboard the wall draws and teaches. The
 * Romanian Standard layout (SR 13392:2004) on an ISO board: ă î after p, ș ț â after l, the rest as QWERTY.
 * Android 11 has no Romanian physical layout, so the wall maps the keys itself ([KeyMap]).
 */

/** The ten fingers, left pinky to right pinky; both thumbs are one (the space bar). */
enum class Finger(val left: Boolean) {
    L_PINKY(true), L_RING(true), L_MIDDLE(true), L_INDEX(true), THUMB(false),
    R_INDEX(false), R_MIDDLE(false), R_RING(false), R_PINKY(false);

    /** 0..4 from the outside in on its hand (pinky 0 .. index 3), the thumb 4. */
    val rank: Int get() = when (this) {
        L_PINKY, R_PINKY -> 0
        L_RING, R_RING -> 1
        L_MIDDLE, R_MIDDLE -> 2
        L_INDEX, R_INDEX -> 3
        THUMB -> 4
    }
}

/**
 * One key: what it types ([ch], lowercase; ' ' = the space bar), where it is ([row] 0 = digits .. 4 = space,
 * [x] its left edge in key widths from the board's left edge, [w] its width) and who presses it ([finger]).
 */
data class Key(val ch: Char, val row: Int, val x: Float, val w: Float, val finger: Finger) {
    /** The centre, in key widths. */
    val cx: Float get() = x + w / 2
}

object Keyboard {
    /** Row starts (key widths), as on an ISO board: each row a little further right. */
    private val ROW_X = floatArrayOf(1f, 1.5f, 1.75f, 2.25f)
    private val ROWS = listOf("1234567890-", "qwertyuiopăî", "asdfghjklșțâ", "zxcvbnm,.")

    /** Fingers by column within a row (column 0 = the row's first key), standard touch typing. */
    private fun fingerOf(@Suppress("UNUSED_PARAMETER") row: Int, c: Int): Finger {
        // Every row's n-th key is the same finger's (the digits and the three letter rows line up that way).
        return when {
            c <= 0 -> Finger.L_PINKY
            c == 1 -> Finger.L_RING
            c == 2 -> Finger.L_MIDDLE
            c == 3 || c == 4 -> Finger.L_INDEX
            c == 5 || c == 6 -> Finger.R_INDEX
            c == 7 -> Finger.R_MIDDLE
            c == 8 -> Finger.R_RING
            else -> Finger.R_PINKY
        }
    }

    /** Every key the wall draws, the space bar last. */
    val keys: List<Key> = ROWS.flatMapIndexed { r, s ->
        s.mapIndexed { i, ch -> Key(ch, r, ROW_X[r] + i, 1f, fingerOf(r, i)) }
    } + Key(' ', 4, 4.25f, 6f, Finger.THUMB)

    private val byChar: Map<Char, Key> = keys.associateBy { it.ch }

    /** The board's width in key widths (the longest row). */
    val width: Float = keys.maxOf { it.x + it.w }

    /** Rows drawn (digits, three letter rows, space). */
    const val ROW_COUNT = 5

    /** The home keys, where the fingers rest: the bumps are on F and J. */
    const val HOME = "asdfjklș"

    /** The key that types [ch] (any case); null for one the board has not got. */
    fun keyOf(ch: Char): Key? = byChar[lower(ch)] ?: when (ch) {
        '!' -> byChar['1']
        '?' -> byChar['.']    // Shift+/ on the Standard layout is past the drawn keys: shown on '.' 's finger
        ';' -> byChar[',']
        ':' -> byChar['.']
        else -> null
    }

    /** The finger for [ch]; null when no key types it. */
    fun fingerOf(ch: Char): Finger? = keyOf(ch)?.finger

    /** Does [ch] need Shift ([isUpper] letters, ! ? ; :)? */
    fun needsShift(ch: Char): Boolean = ch.isUpperCase() || ch in "!?;:"

    /** The Shift a capital takes: the other hand's pinky (touch typing). */
    fun shiftFinger(ch: Char): Finger? = keyOf(ch)?.finger?.let { if (it.left) Finger.R_PINKY else Finger.L_PINKY }

    /** Lowercase, Romanian (Ș and Ț with the comma below). */
    fun lower(ch: Char): Char = when (ch) {
        'Ş' -> 'ș'; 'ş' -> 'ș'; 'Ţ' -> 'ț'; 'ţ' -> 'ț'
        else -> ch.lowercaseChar()
    }

    /** The plain letter behind a diacritic (ă â → a, î → i, ș → s, ț → t), the letter itself otherwise. */
    fun base(ch: Char): Char = when (lower(ch)) {
        'ă', 'â' -> 'a'
        'î' -> 'i'
        'ș' -> 's'
        'ț' -> 't'
        else -> lower(ch)
    }
}

/**
 * Key events to text, independent of the Android keyboard layout set on the wall. Keycodes are Android's
 * `KeyEvent.KEYCODE_*` numbers (copied here: core has no Android), the meta bits `KeyEvent.META_*`.
 *
 * Both Romanian layouts are understood at once, so any keyboard works without a setting:
 * - Standard: `[` ă, `]` î, `;` ș, `'` ț, `\` â;
 * - Programmers: AltGr+a ă, AltGr+q â, AltGr+i î, AltGr+s ș, AltGr+t ț.
 */
object KeyMap {
    const val SPACE = 62
    const val ENTER = 66
    const val NUMPAD_ENTER = 160
    const val DEL = 67
    const val ESCAPE = 111
    const val TAB = 61
    private const val A = 29
    private const val Z = 54
    private const val D0 = 7
    private const val D9 = 16
    private const val COMMA = 55
    private const val PERIOD = 56
    private const val MINUS = 69
    private const val EQUALS = 70
    private const val LEFT_BRACKET = 71
    private const val RIGHT_BRACKET = 72
    private const val BACKSLASH = 73
    private const val SEMICOLON = 74
    private const val APOSTROPHE = 75
    private const val SLASH = 76

    const val META_SHIFT = 0x1
    const val META_ALT_RIGHT = 0x20
    const val META_CTRL = 0x1000
    const val META_CAPS = 0x100000

    /**
     * The character [code] types with [meta], or null (not a typing key, or Ctrl held). [unicode] is what the
     * wall's own layout made of it (`KeyEvent.getUnicodeChar`), used only for a key this map doesn't know.
     */
    fun charOf(code: Int, meta: Int, unicode: Int = 0): Char? {
        if (meta and META_CTRL != 0) return null
        val shift = meta and META_SHIFT != 0
        val altGr = meta and META_ALT_RIGHT != 0
        val caps = meta and META_CAPS != 0
        fun letter(c: Char) = if (shift != caps) c.uppercaseChar() else c
        return when (code) {
            in A..Z -> {
                val c = 'a' + (code - A)
                if (altGr) when (c) {
                    'a' -> letter('ă'); 'q' -> letter('â'); 'i' -> letter('î'); 's' -> letter('ș'); 't' -> letter('ț')
                    else -> null
                } else letter(c)
            }
            in D0..D9 -> if (shift) ")!@#$%^&*("[code - D0] else '0' + (code - D0)
            SPACE -> ' '
            LEFT_BRACKET -> letter('ă')
            RIGHT_BRACKET -> letter('î')
            SEMICOLON -> letter('ș')
            APOSTROPHE -> letter('ț')
            BACKSLASH -> letter('â')
            COMMA -> if (shift) ';' else ','
            PERIOD -> if (shift) ':' else '.'
            SLASH -> if (shift) '?' else '/'
            MINUS -> if (shift) '_' else '-'
            EQUALS -> if (shift) '+' else '='
            else -> unicode.takeIf { it > 0 && !Character.isISOControl(it) }?.toChar()
        }
    }
}
