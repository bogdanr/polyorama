package io.github.bogdanr.polyorama.core.room

/**
 * Each projector's own colour (owner 2026-11-15): the colour Identify, the corner number, the web's
 * device cards and the phone's wall chips show for it. Not the general palette (`Design.accent`,
 * used by instruments, Learn, games), which stays as it is.
 *
 * - Projectors pointing at a wall, in projector-number order, take [WALLS] one by one.
 * - Ceiling and floor projectors, and wall projectors past the eighth, are [WHITE]: one look,
 *   unmistakably "not a wall".
 *
 * [WALLS] was computed, not picked by eye (`tmp/wall-clash/palette/pick.py` on DATA): sRGB
 * candidates bright enough for a dim projector (OKLab L >= 0.62) and clearly coloured (OKLab
 * C >= 0.15), choosing the eight with the largest smallest CIEDE2000 distance to each other and to
 * white, scored both as sent and through a model of a cheap LCD projector (35 % pulled toward grey,
 * plus room light), with protan/deutan colour blindness (Machado 2009) as a secondary score. Result:
 * at least 26.8 apart as sent, 22.8 through the projector model, ~9.5 for red-green colour
 * blindness. The order is farthest-first, so a home with only a few walls gets the best-separated
 * few. Mirrored as `Design.wall` (wall), `Theme.wall` (phone) and `wallColor` (web).
 */
object ProjectorColors {
    val WALLS = intArrayOf(
        0xFF00B4, // pink
        0x00A52D, // green
        0xFF5A00, // orange
        0x00C3FF, // sky blue
        0xF0B42D, // gold
        0xD2FF00, // chartreuse
        0x7878E1, // violet
        0x1EF0D2, // aquamarine
    )
    const val WHITE = 0xFFFFFF

    /**
     * Unit id -> colour (0xRRGGBB) for the projectors of one room. [room]: the resolved layout
     * (`Arrange.resolve`, so a unit nobody placed sits where its tilt sensor says); [numbers]: unit
     * id -> projector number. A unit without a spot counts as a wall projector.
     */
    fun of(room: Room, numbers: Map<String, Int>): Map<String, Int> {
        val walls = numbers.keys.filter { (room.spot(it)?.surface?.kind ?: Kind.WALL) == Kind.WALL }
            .sortedWith(compareBy({ numbers[it] }, { it }))
        return numbers.keys.associateWith { u -> WALLS.getOrNull(walls.indexOf(u)) ?: WHITE }
    }

    /** Projector number -> colour, from [of]. */
    fun byNumber(room: Room, numbers: Map<String, Int>): Map<Int, Int> =
        of(room, numbers).entries.associate { (u, c) -> numbers.getValue(u) to c }

    /** Colour of projector number [n] when nothing is known about its room yet. */
    fun fallback(n: Int): Int = WALLS[Math.floorMod(n, WALLS.size)]

    fun hex(c: Int): String = "#%06x".format(c and 0xFFFFFF)
}
