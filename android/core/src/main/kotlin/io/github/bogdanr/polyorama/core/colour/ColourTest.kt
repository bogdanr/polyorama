package io.github.bogdanr.polyorama.core.colour

/**
 * The colour test (plan colour-test v1, CT1): one plain field over the whole panel, to look at a
 * projector's picture itself: white (stains, dust, a burnt polariser), the three primaries (a dead
 * channel, dead pixels) and black (how much light leaks). Full code values, no gamma or tint of ours.
 *
 * Plain data: the agent draws it, the action catalogue offers [OPTIONS].
 */
enum class TestColour(val id: String, val rgb: Int) {
    WHITE("white", 0xFFFFFF),
    RED("red", 0xFF0000),
    GREEN("green", 0x00FF00),
    BLUE("blue", 0x0000FF),
    BLACK("black", 0x000000);

    /** The neighbour in the order above; wraps around. */
    fun step(by: Int): TestColour = values()[Math.floorMod(ordinal + by, values().size)]

    /** A mark drawn on this field reads in black on the light ones, in white on the dark ones. */
    val light: Boolean get() = this == WHITE || this == GREEN

    companion object {
        fun byId(id: String): TestColour? = values().firstOrNull { it.id == id }
    }
}

object ColourTest {
    /** Ends the test. */
    const val OFF = "off"

    /** What the `colour_test` action takes: every field, then [OFF]. */
    val OPTIONS: List<String> = TestColour.values().map { it.id } + OFF

    /** A wall left on a test field goes back to its content by itself (no wall lit indefinitely). */
    const val MAX_MS = 15 * 60_000L
}
