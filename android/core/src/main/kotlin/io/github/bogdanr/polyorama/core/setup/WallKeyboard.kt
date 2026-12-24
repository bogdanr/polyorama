package io.github.bogdanr.polyorama.core.setup

/**
 * A keyboard for the remote's arrows and OK: ten columns that never shift between pages, edges that wrap round (the
 * far side is one press away), and OK held on a letter for its capital. Types every character a Wi-Fi password may
 * have (ASCII 32-126).
 */
class WallKeyboard(text: String = "", val max: Int = 63) {
    enum class Page { LOWER, UPPER, SYMBOLS }
    enum class Act { SHIFT, SYMBOLS, SPACE, DELETE, DONE }

    /** One key over columns [from]..[to]: a character or an action. */
    data class K(val from: Int, val to: Int, val ch: Char? = null, val act: Act? = null) {
        val mid get() = (from + to) / 2f
    }

    companion object {
        const val COLS = 10
        private val LOWER = listOf("1234567890", "qwertyuiop", "asdfghjkl-", "zxcvbnm._@")
        private val UPPER = LOWER.map { it.uppercase() }
        private val SYMBOLS = listOf("!@#$%^&*()", "-_=+[]{}\\|", ";:'\",.<>/?", "`~")
        private val ACTIONS = listOf(
            K(0, 1, act = Act.SHIFT), K(2, 3, act = Act.SYMBOLS), K(4, 5, act = Act.SPACE),
            K(6, 7, act = Act.DELETE), K(8, 9, act = Act.DONE))

        fun rows(p: Page): List<List<K>> = when (p) {
            Page.LOWER -> LOWER
            Page.UPPER -> UPPER
            Page.SYMBOLS -> SYMBOLS
        }.map { r -> r.mapIndexed { i, c -> K(i, i, c) } } + listOf(ACTIONS)
    }

    var text: String = text.take(max)
        private set
    var page = Page.LOWER
        private set
    /** Capitals stay on (Shift pressed twice); else the next letter turns them off. */
    var locked = false
        private set
    var row = 1
        private set
    var key: K = rows(page)[1][0]
        private set
    /** The column the arrows travel in, kept through wide and missing keys. */
    private var col = 0f
    /** OK is down on a letter that was typed and may still become its capital. */
    private var holding = false

    val rows get() = rows(page)

    fun move(dx: Int, dy: Int) {
        holding = false
        val all = rows
        if (dy != 0) {
            row = Math.floorMod(row + dy, all.size)
            key = all[row].minByOrNull { kotlin.math.abs(it.mid - col).let { d -> if (col >= it.from && col <= it.to) 0f else d } }!!
        }
        if (dx != 0) {
            val r = all[row]
            key = r[Math.floorMod(r.indexOf(key) + dx, r.size)]
            col = key.mid
        }
    }

    /** OK went down on the focused key; [repeat] counts the ticks while it is held. Returns the action to carry out, if it is DONE. */
    fun ok(repeat: Int = 0): Act? {
        val c = key.ch
        if (repeat > 0) {
            if (key.act == Act.DELETE) delete()
            else if (c != null && holding && c.isLowerCase() && text.isNotEmpty()) { text = text.dropLast(1) + c.uppercaseChar(); holding = false }
            return null
        }
        holding = false
        if (c != null) {
            holding = text.length < max
            type(c)
            if (page == Page.UPPER && !locked && c.isLetter()) turn(Page.LOWER)
            return null
        }
        when (key.act) {
            Act.SHIFT -> when {
                page != Page.UPPER -> { locked = false; turn(Page.UPPER) }
                !locked -> locked = true
                else -> { locked = false; turn(Page.LOWER) }
            }
            Act.SYMBOLS -> { locked = false; turn(if (page == Page.SYMBOLS) Page.LOWER else Page.SYMBOLS) }
            Act.SPACE -> type(' ')
            Act.DELETE -> delete()
            else -> return key.act
        }
        return null
    }

    /** A character from here or from a real keyboard. */
    fun type(c: Char) { if (c in ' '..'~' && text.length < max) text += c }

    fun delete() { holding = false; text = text.dropLast(1) }

    /** Another page under the same finger. */
    private fun turn(p: Page) {
        val i = rows[row].indexOf(key)
        page = p
        key = rows[row].let { it[i.coerceIn(0, it.size - 1)] }
    }
}
