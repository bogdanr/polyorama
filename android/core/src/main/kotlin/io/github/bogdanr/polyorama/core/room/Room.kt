package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.math.max

/** What a surface is: the sensor can tell these apart, not which wall (room plan v7). */
enum class Kind(val id: String) {
    WALL("wall"), CEILING("ceiling"), FLOOR("floor");

    companion object {
        fun byId(id: String?) = values().firstOrNull { it.id == id }
    }
}

/**
 * The surfaces of the room, in the order of the unfolded room on the setup screen (room plan v6):
 * the walls in a row as you turn round in the room (left, front, right, back), the ceiling above
 * the front wall and the floor below it. The front wall is simply the wall chosen first.
 */
enum class Surface(val id: String, val kind: Kind) {
    LEFT("left", Kind.WALL),
    FRONT("front", Kind.WALL),
    RIGHT("right", Kind.WALL),
    BACK("back", Kind.WALL),
    CEILING("ceiling", Kind.CEILING),
    FLOOR("floor", Kind.FLOOR);

    companion object {
        val WALLS = listOf(LEFT, FRONT, RIGHT, BACK)
        fun byId(id: String?) = values().firstOrNull { it.id == id }
        /** Where a projector goes when the sensor says [kind] and nobody chose a surface. */
        fun home(kind: Kind) = when (kind) { Kind.WALL -> FRONT; Kind.CEILING -> CEILING; Kind.FLOOR -> FLOOR }
    }
}

/** Directions of the remote's arrows, on the unfolded room. */
enum class Dir { LEFT, RIGHT, UP, DOWN }

/**
 * Where one projector's picture is (Easy mode, room plan v6/v7): a cell of a small grid on a
 * surface. Same row = side by side, same column in different rows = one above the other.
 *
 * [pinKind] / [pinRotation]: the user chose the kind of surface / the orientation against what
 * the tilt sensor says. Pinned values are never changed by the sensor; unpinned ones follow it.
 */
data class Spot(
    val unitId: String,
    val surface: Surface,
    val row: Int,
    val col: Int,
    /** 0 = horizontal; 90 / 270 = vertical (the projector lies on one side or the other). */
    val rotation: Int = 0,
    val pinKind: Boolean = false,
    val pinRotation: Boolean = false,
    /**
     * The measured width of this projector's picture on its surface, in cm (0 = not measured).
     * It belongs to the projector, not the cell, so it follows the unit when it moves; scenes
     * that show things at their real size (the art gallery) read it.
     */
    val widthCm: Int = 0,
    /**
     * How high the picture's lower edge is above the floor, in cm (0 = not measured). With
     * [widthCm] it places things at a real height: the art gallery centres works at 145 cm.
     */
    val bottomCm: Int = 0,
) {
    val vertical get() = rotation == 90 || rotation == 270
}

/**
 * The room (the cluster document's `room` value): one [Spot] per projector, keyed by unit id.
 * Units with no spot (new members) get the default one: the front wall, side by side, in
 * projector-number order. Spots of units that left the cluster are kept, so a reinstall can be
 * given its place back, but they are ignored.
 *
 * [rev] counts saves: an editor sends back the rev it loaded, and a stale save is refused.
 * [mapping]: the Advanced layers (features, fine-tuning; room plan v8/v9). Easy edits carry it
 * along untouched: switching modes never loses anything.
 *
 * [id] / [name] (home + rooms v3): which room of the home this is and what it is called. The
 * geometry lives under `room.<id>`; the id is stable, the name is what the user sees.
 */
data class Room(
    val spots: List<Spot> = emptyList(),
    val rev: Long = 0,
    val mapping: Mapping = Mapping(),
    val id: String = "main",
    val name: String = "",
) {
    fun spot(unitId: String) = spots.firstOrNull { it.unitId == unitId }

    fun encode(): String = buildString {
        append("id $id\n")
        if (name.isNotEmpty()) append("name ${name.replace('\n', ' ')}\n")
        append("rev $rev\n")
        for (s in spots) {
            val pins = (if (s.pinKind) "k" else "") + (if (s.pinRotation) "r" else "")
            append("spot ${s.unitId} ${s.surface.id} ${s.row} ${s.col} ${s.rotation} ${pins.ifEmpty { "-" }}")
            // Optional fields: older builds read six.
            if (s.widthCm > 0 || s.bottomCm > 0) append(" ${s.widthCm}")
            if (s.bottomCm > 0) append(" ${s.bottomCm}")
            append('\n')
        }
        mapping.encodeTo(this)
    }

    /** Replaces (or adds) the spot of [s.unitId]. */
    fun with(s: Spot) = copy(spots = spots.filter { it.unitId != s.unitId } + s)

    companion object {
        const val MAX = 6
        /** Largest picture width accepted, in cm (a 10 m wall). */
        const val MAX_WIDTH_CM = 1000
        val ROTATIONS = setOf(0, 90, 270)

        fun decode(text: String?): Room {
            if (text.isNullOrBlank()) return Room()
            var rev = 0L
            var id = "main"
            var name = ""
            val spots = mutableListOf<Spot>()
            val mb = Mapping.Companion.Builder()
            for (l in text.lines()) {
                val f = l.trim().split(' ').filter { it.isNotEmpty() }
                when (f.firstOrNull()) {
                    "id" -> id = f.getOrNull(1)?.takeIf { validId(it) } ?: "main"
                    "name" -> name = l.trim().removePrefix("name").trim()
                    "rev" -> rev = f.getOrNull(1)?.toLongOrNull() ?: 0L
                    "spot" -> {
                        if (f.size < 6) continue
                        val surface = Surface.byId(f[2]) ?: continue
                        val pins = f.getOrElse(6) { "-" }
                        spots += Spot(f[1], surface, f[3].toIntOrNull() ?: 0, f[4].toIntOrNull() ?: 0,
                            f[5].toIntOrNull()?.takeIf { it in ROTATIONS } ?: 0, 'k' in pins, 'r' in pins,
                            f.getOrNull(7)?.toIntOrNull()?.takeIf { it in 1..MAX_WIDTH_CM } ?: 0,
                            f.getOrNull(8)?.toIntOrNull()?.takeIf { it in 1..MAX_WIDTH_CM } ?: 0)
                    }
                    else -> Mapping.decodeLine(f, mb)
                }
            }
            return Room(spots.distinctBy { it.unitId }, rev, mb.build(), id, name)
        }

        /** A room id as stored (`main`, `living-room`, …); anything else is refused by the API. */
        fun validId(id: String) = id.matches(Regex("[a-z0-9][a-z0-9-]{0,23}"))

        /** A unit id as stored (16 hex chars); anything else is refused by the API. */
        fun validUnit(id: String) = id.matches(Regex("[0-9a-f]{16}"))
    }
}

/**
 * The room as it is right now: stored choices + defaults for new units + the tilt sensors.
 * Every unit computes it from the same inputs, so every unit agrees.
 */
object Arrange {
    /**
     * [units]: the cluster's members in projector-number order. [poses]: what each unit's sensor
     * says (missing = no sensor, detection off, or not known yet).
     */
    fun resolve(room: Room, units: List<String>, poses: Map<String, Pose> = emptyMap()): Room {
        var out = room.copy(spots = emptyList())
        // Stored spots keep their cells; units the sensor moved and new units go to the end of
        // the top row of their surface (in projector-number order), so nobody jumps around.
        var tail = END
        for (u in units) {
            val p = poses[u]
            var s = room.spot(u)
            if (s == null) {
                s = Spot(u, Surface.home(p?.kind ?: Kind.WALL), 0, tail++)
            } else if (p != null && !s.pinKind && p.kind != s.surface.kind) {
                s = s.copy(surface = Surface.home(p.kind), row = 0, col = tail++)
            }
            out = out.with(applyRotation(s, p))
        }
        return normalize(out)
    }

    private fun applyRotation(s: Spot, p: Pose?): Spot =
        if (p == null || s.pinRotation || s.surface.kind != Kind.WALL || p.kind != Kind.WALL) s else s.copy(rotation = p.rotation)

    /** Column past any real one: normalize() turns it into "last in the row". */
    private const val END = 10_000

    /** Rows of every surface numbered 0.., columns of every row 0.., in their current order. */
    fun normalize(r: Room): Room {
        val out = mutableListOf<Spot>()
        for (surface in Surface.values()) {
            val on = r.spots.filter { it.surface == surface }
            val rows = on.map { it.row }.distinct().sorted()
            for ((ri, row) in rows.withIndex()) {
                on.filter { it.row == row }.sortedWith(compareBy({ it.col }, { it.unitId }))
                    .forEachIndexed { ci, s -> out += s.copy(row = ri, col = ci) }
            }
        }
        // Keep the stored order of spots stable (it doesn't matter, but diffs stay small).
        val order = r.spots.map { it.unitId }
        return r.copy(spots = out.sortedBy { order.indexOf(it.unitId) })
    }

    // ---- Edits (the setup screen: drag on the phone, arrows on the remote) -------------------

    /**
     * Puts [unitId] on [surface] in cell ([row], [col]). [newRow]: insert a new row at [row]
     * (stack above / below) instead of joining it. The others on the target row move right.
     * [pose]: the unit's sensor, to set or clear the pin.
     */
    fun place(room: Room, unitId: String, surface: Surface, row: Int, col: Int, newRow: Boolean, pose: Pose?): Room {
        val me = room.spot(unitId) ?: Spot(unitId, surface, 0, 0)
        val others = room.spots.filter { it.unitId != unitId }.map { s ->
            if (s.surface != surface) s
            else if (newRow && s.row >= row) s.copy(row = s.row + 1)
            else if (!newRow && s.row == row && s.col >= col) s.copy(col = s.col + 1)
            else s
        }
        val pin = if (pose == null) me.pinKind else surface.kind != pose.kind
        val moved = me.copy(surface = surface, row = row, col = col, pinKind = pin)
        return normalize(room.copy(spots = others + moved))
    }

    /** Sets the orientation by hand. It is pinned only if it differs from what the sensor says. */
    fun rotate(room: Room, unitId: String, rotation: Int, pose: Pose?): Room {
        require(rotation in Room.ROTATIONS) { "rotation must be 0, 90 or 270" }
        val me = room.spot(unitId) ?: return room
        val pin = if (pose == null || pose.kind != Kind.WALL || me.surface.kind != Kind.WALL) me.pinRotation else rotation != pose.rotation
        return room.with(me.copy(rotation = rotation, pinRotation = pin))
    }

    /** The rotate button: horizontal → vertical → vertical the other way → horizontal. */
    fun nextRotation(r: Int) = when (r) { 0 -> 90; 90 -> 270; else -> 0 }

    /** The measured width of [unitId]'s picture in cm (0 = forget it); [bottomCm] its height above the floor (null = keep). */
    fun width(room: Room, unitId: String, cm: Int, bottomCm: Int? = null): Room {
        require(cm in 0..Room.MAX_WIDTH_CM) { "width_cm: 0..${Room.MAX_WIDTH_CM}" }
        require(bottomCm == null || bottomCm in 0..Room.MAX_WIDTH_CM) { "bottom_cm: 0..${Room.MAX_WIDTH_CM}" }
        val me = room.spot(unitId) ?: return room
        return room.with(me.copy(widthCm = cm, bottomCm = bottomCm ?: me.bottomCm))
    }

    /** Back to automatic: the sensor decides the kind of surface and the orientation again. */
    fun unpin(room: Room, unitId: String): Room {
        val me = room.spot(unitId) ?: return room
        return room.with(me.copy(pinKind = false, pinRotation = false))
    }

    /**
     * Two projectors trade places ("1 and 2 are the wrong way round"): surface and cell. The
     * pins follow the place where they differ from the sensor, like [place].
     */
    fun swap(room: Room, a: String, b: String, poses: Map<String, Pose> = emptyMap()): Room {
        val sa = room.spot(a) ?: return room
        val sb = room.spot(b) ?: return room
        fun pin(s: Spot, to: Surface, p: Pose?) = if (p == null) s.pinKind else to.kind != p.kind
        val na = sa.copy(surface = sb.surface, row = sb.row, col = sb.col, pinKind = pin(sa, sb.surface, poses[a]))
        val nb = sb.copy(surface = sa.surface, row = sa.row, col = sa.col, pinKind = pin(sb, sa.surface, poses[b]))
        return normalize(room.with(na).with(nb))
    }

    /**
     * One press of an arrow on the remote's setup screen (room plan v6, S1):
     *  - Left/Right: along the row; past the end of a wall, onto the next wall round the room.
     *  - Up/Down: sharing a row → a new row above/below (stacked); alone at the top/bottom of a
     *    wall → the ceiling/floor. From the ceiling Down (from the floor Up) → the front wall.
     */
    fun move(room: Room, unitId: String, dir: Dir, pose: Pose?): Room {
        val me = room.spot(unitId) ?: return room
        val s = me.surface
        val row = room.spots.filter { it.surface == s && it.row == me.row }.sortedBy { it.col }
        val rows = room.spots.filter { it.surface == s }.maxOfOrNull { it.row }?.plus(1) ?: 1
        fun end(on: Surface, r: Int) = room.spots.filter { it.surface == on && it.row == r && it.unitId != unitId }.size
        return when (dir) {
            Dir.LEFT, Dir.RIGHT -> {
                val d = if (dir == Dir.LEFT) -1 else 1
                val i = row.indexOfFirst { it.unitId == unitId }
                val j = i + d
                if (j in row.indices) {
                    // Swap places with the neighbour in the row.
                    val other = row[j]
                    normalize(room.with(other.copy(col = me.col)).with(me.copy(col = other.col)))
                } else if (s.kind == Kind.WALL) {
                    val w = Surface.WALLS
                    val next = w[Math.floorMod(w.indexOf(s) + d, w.size)]
                    val r = 0
                    place(room, unitId, next, r, if (d > 0) 0 else end(next, r), false, pose)
                } else room
            }
            Dir.UP -> when {
                s == Surface.FLOOR -> {
                    val last = room.spots.filter { it.surface == Surface.FRONT }.maxOfOrNull { it.row } ?: 0
                    place(room, unitId, Surface.FRONT, last, end(Surface.FRONT, last), false, pose)
                }
                s == Surface.CEILING -> room
                row.size > 1 -> place(room, unitId, s, me.row, 0, true, pose)
                me.row > 0 -> place(room, unitId, s, me.row - 1, end(s, me.row - 1), false, pose)
                else -> place(room, unitId, Surface.CEILING, 0, end(Surface.CEILING, 0), false, pose)
            }
            Dir.DOWN -> when {
                s == Surface.CEILING -> place(room, unitId, Surface.FRONT, 0, end(Surface.FRONT, 0), false, pose)
                s == Surface.FLOOR -> room
                row.size > 1 -> place(room, unitId, s, me.row + 1, 0, true, pose)
                me.row < rows - 1 -> place(room, unitId, s, me.row + 1, end(s, me.row + 1), false, pose)
                else -> place(room, unitId, Surface.FLOOR, 0, end(Surface.FLOOR, 0), false, pose)
            }
        }
    }
}

/**
 * Geometry derived from a resolved [Room], for drawing the unfolded room and for everything that
 * must follow it (scene slices, the remote's wall picker). Units: a horizontal picture is
 * [TW] x [TH] (16:9), a vertical one [TH] x [TW]. y grows downwards.
 */
class Geometry(val room: Room) {
    data class Rect(val x: Double, val y: Double, val w: Double, val h: Double) {
        val cx get() = x + w / 2
        val cy get() = y + h / 2
    }

    /** One projector's picture: on its surface and on the unfolded room ([net]). */
    data class Tile(val spot: Spot, val onSurface: Rect, val net: Rect)

    val surfaces: Map<Surface, Rect>
    val tiles: List<Tile>

    init {
        // Pictures on each surface: rows stacked top to bottom, every row centred.
        val local = HashMap<String, Rect>()
        val size = HashMap<Surface, Pair<Double, Double>>()
        for (s in Surface.values()) {
            val on = room.spots.filter { it.surface == s }
            val rows = on.groupBy { it.row }.toSortedMap().values.map { r -> r.sortedBy { it.col } }
            val widths = rows.map { r -> r.sumOf { w(it) } }
            val heights = rows.map { r -> r.maxOf { h(it) } }
            val sw = max(widths.maxOrNull() ?: 0.0, TW)
            val sh = max(heights.sum(), TH)
            var y = (sh - heights.sum()) / 2
            for ((i, r) in rows.withIndex()) {
                var x = (sw - widths[i]) / 2
                for (sp in r) {
                    local[sp.unitId] = Rect(x, y + (heights[i] - h(sp)) / 2, w(sp), h(sp))
                    x += w(sp)
                }
                y += heights[i]
            }
            size[s] = sw to sh
        }
        // The unfolded room: walls in a row on a shared middle line, ceiling above the front wall,
        // floor below it.
        val boxes = HashMap<Surface, Rect>()
        val wallH = Surface.WALLS.maxOf { size[it]!!.second }
        val ceilH = size[Surface.CEILING]!!.second
        val mid = ceilH + GAP + wallH / 2
        var x = 0.0
        for (s in Surface.WALLS) {
            val (sw, sh) = size[s]!!
            boxes[s] = Rect(x, mid - sh / 2, sw, sh)
            x += sw + GAP
        }
        val front = boxes[Surface.FRONT]!!
        size[Surface.CEILING]!!.let { (sw, sh) -> boxes[Surface.CEILING] = Rect(front.cx - sw / 2, mid - wallH / 2 - GAP - sh, sw, sh) }
        size[Surface.FLOOR]!!.let { (sw, sh) -> boxes[Surface.FLOOR] = Rect(front.cx - sw / 2, mid + wallH / 2 + GAP, sw, sh) }
        surfaces = boxes
        tiles = room.spots.mapNotNull { sp ->
            val l = local[sp.unitId] ?: return@mapNotNull null
            val b = boxes[sp.surface]!!
            Tile(sp, l, Rect(b.x + l.x, b.y + l.y, l.w, l.h))
        }
    }

    /** Reading order: walls left to right round the room (top row first), then ceiling, floor. */
    val order: List<String> by lazy {
        tiles.sortedWith(compareBy({ it.spot.surface.ordinal }, { it.spot.row }, { it.spot.col })).map { it.spot.unitId }
    }

    /**
     * For the remote ([io.github.bogdanr.polyorama.core.remote.RemoteNode]): projector numbers in
     * reading order, and the numbers of the projectors on the ceiling or the floor (no menu page).
     */
    fun menuOrder(numberOf: Map<String, Int>): Pair<List<Int>, Set<Int>> =
        order.mapNotNull { numberOf[it] } to
            tiles.filter { it.spot.surface.kind != Kind.WALL }.mapNotNull { numberOf[it.spot.unitId] }.toSet()

    /**
     * The slice of a scene's world this unit shows, until the scenes know about surfaces (room
     * plan v3, E4 compat adapter): the walls' pictures in order left → right form the world
     * strip; ceiling and floor pictures are a world of their own.
     */
    data class Slice(
        val index: Int, val count: Int, val kind: Kind, val rotation: Int,
        /**
         * Where this picture sits in the world strip, in wall widths (one horizontal picture =
         * 1.0): it starts at [x0] and is [span] wide; the strip is [total] wide. A vertical
         * picture is as tall as the strip, so it covers (9/16)² of a wall width: the strip stays
         * continuous and nothing is stretched.
         */
        val x0: Double = index.toDouble(), val span: Double = 1.0, val total: Double = count.toDouble(),
    ) {
        val vertical get() = rotation == 90 || rotation == 270
    }

    fun slice(unitId: String): Slice? {
        val t = tiles.firstOrNull { it.spot.unitId == unitId } ?: return null
        val kind = t.spot.surface.kind
        if (kind != Kind.WALL) return Slice(0, 1, kind, t.spot.rotation)
        val walls = tiles.filter { it.spot.surface.kind == Kind.WALL }
            .sortedWith(compareBy({ it.spot.surface.ordinal }, { it.onSurface.cx }, { it.onSurface.cy }))
        val spans = walls.map { span(it.spot) }
        val i = walls.indexOf(t)
        return Slice(i, walls.size, kind, t.spot.rotation, spans.take(i).sum(), spans[i], spans.sum())
    }

    /**
     * The projector the remote reaches from [from] with arrow [dir], among [among] (live units):
     * the nearest picture in that direction on the unfolded room, preferring ones straight
     * ahead. Null = nothing that way.
     */
    fun neighbour(from: String, dir: Dir, among: Collection<String> = tiles.map { it.spot.unitId }): String? {
        val a = tiles.firstOrNull { it.spot.unitId == from }?.net ?: return null
        return tiles.filter { it.spot.unitId != from && it.spot.unitId in among }.mapNotNull { t ->
            val dx = t.net.cx - a.cx
            val dy = t.net.cy - a.cy
            val (ahead, side) = when (dir) {
                Dir.LEFT -> -dx to dy
                Dir.RIGHT -> dx to dy
                Dir.UP -> -dy to dx
                Dir.DOWN -> dy to dx
            }
            if (ahead <= 1e-6 || abs(side) > ahead * 1.8) null else t.spot.unitId to (ahead + 2 * abs(side))
        }.minByOrNull { it.second }?.first
    }

    companion object {
        const val TW = 16.0
        const val TH = 9.0
        /** Space between surfaces on the unfolded room. */
        const val GAP = 3.0
        /** Width in the world strip (wall widths) of a picture, see [Slice.x0]. */
        fun span(s: Spot) = if (s.vertical) (TH / TW) * (TH / TW) else 1.0
        private fun w(s: Spot) = if (s.vertical) TH else TW
        private fun h(s: Spot) = if (s.vertical) TW else TH
    }
}
