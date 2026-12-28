package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/*
 * Advanced mode: projection mapping on the real room (room plan v8/v9).
 *
 * Two layers on top of the Easy layout (which stays the only truth for "who points where"):
 *  - Geometry: [Feature]s of the building, each a [Shape] (a flat surface or a box) whose faces
 *    have a [Look]: light on/off/dim/outline and their own point grid (4 to 49 points) for curved
 *    or uneven things. A feature is anchored to the projector it was put on (its picture's
 *    units: a horizontal picture is 16 x 9), so it moves with that projector when the Easy
 *    layout changes, the way the real object stays in that projector's light.
 *  - Calibration ([Calib], per projector): fine-tuning of the whole picture, a corner pin in
 *    panel coordinates. Only a fine-tuned, valid calibration is
 *    used; a stale one (the projector moved in Easy, was bumped, or its keystone changed) is
 *    kept but ignored until it is valid again or re-aligned.
 *
 * Contrast first (plan v9 D7): nothing here ever adds light. Outside the picture and on Black
 * faces the output is exactly 0; Dim scales content down; pictures meet edge to edge.
 */

/** A point. Surface/picture units (x right, y down) or panel coordinates 0..1 (x right, y down). */
data class Pt(val x: Double, val y: Double) {
    operator fun plus(o: Pt) = Pt(x + o.x, y + o.y)
    operator fun minus(o: Pt) = Pt(x - o.x, y - o.y)
    operator fun times(k: Double) = Pt(x * k, y * k)
    fun enc() = "${f3(x)},${f3(y)}"

    companion object {
        fun dec(s: String): Pt? {
            val p = s.split(',')
            if (p.size != 2) return null
            val x = p[0].toDoubleOrNull() ?: return null
            val y = p[1].toDoubleOrNull() ?: return null
            if (!x.isFinite() || !y.isFinite()) return null
            return Pt(x, y)
        }
        internal fun f3(v: Double): String {
            val r = Math.round(v * 1000.0) / 1000.0
            return if (r == Math.floor(r) && abs(r) < 1e9) r.toLong().toString() else r.toString()
        }
    }
}

/** What a face does with the light (plan v8 D2). */
enum class Role(val id: String) {
    /** The picture flows over it as if it were flat (walls, beams, pillars). */
    CONTINUE("continue"),
    /** No light: windows, TVs, mirrors. As dark as the projector goes. */
    BLACK("black"),
    /** The picture at a quarter: doors, cabinets. */
    DIM("dim"),
    /** Dark, with a thin bright line along its edges. */
    OUTLINE("outline");

    companion object {
        fun byId(id: String?) = values().firstOrNull { it.id == id }
    }
}

/**
 * The two tools of Advanced mode (owner feedback 2026-10-13): what matters is the shape a thing
 * makes on the wall, not what it is. A [SURFACE] is one flat face with 4 free corners (window,
 * door, TV, painting, one face of a beam); a [BOX] is a parallelepiped (beam, pillar, cabinet,
 * cube) seen from one side: a hexagon outline plus its near corner, at most 3 visible faces that
 * share edges. Moving a shared corner moves every face that touches it; angles follow from the
 * corners, nobody types degrees.
 *
 * Points (anchor picture units). SURFACE: TL, TR, BR, BL. BOX: 0 top, 1 upper right, 2 lower
 * right, 3 bottom, 4 lower left, 5 upper left (the outline, clockwise), 6 the near corner.
 */
enum class Shape(val id: String, val points: Int, val faces: List<Pair<String, IntArray>>) {
    SURFACE("surface", 4, listOf("face" to intArrayOf(0, 1, 2, 3))),
    BOX("box", 7, listOf("top" to intArrayOf(0, 1, 6, 5), "front" to intArrayOf(5, 6, 3, 4), "side" to intArrayOf(6, 1, 2, 3)));

    fun faceIndex(name: String) = faces.firstOrNull { it.first == name }?.second

    /**
     * The shape's edges as point pairs (lower index first), each once: a face's sides, shared
     * sides counted once. A box has 9 (6 outline, 3 from the near corner), a surface 4.
     */
    val edges: List<Pair<Int, Int>> by lazy {
        faces.flatMap { (_, idx) -> idx.indices.map { k -> val a = idx[k]; val b = idx[(k + 1) % idx.size]; if (a < b) a to b else b to a } }.distinct()
    }

    companion object {
        fun byId(id: String?) = values().firstOrNull { it.id == id }
    }
}

/**
 * A face's point grid: [cols] x [rows] cells over the face's 4 corners. [offs] = how far each grid
 * point sits from where the corners alone put it (row by row from the top-left), so the grid
 * follows when a corner moves. The 4 corners' offsets are always 0: corners belong to the shape.
 * 1 x 1 = a flat face (4 points); denser grids fit curved or uneven things.
 */
data class Grid(val cols: Int = 1, val rows: Int = 1, val offs: List<Pt> = List(4) { Pt(0.0, 0.0) }) {
    init { require(cols in 1..MAX && rows in 1..MAX && offs.size == (cols + 1) * (rows + 1)) { "grid: bad size" } }
    val flat get() = offs.all { it.x == 0.0 && it.y == 0.0 }
    fun at(c: Int, r: Int) = offs[r * (cols + 1) + c]
    fun isCorner(i: Int): Boolean { val c = i % (cols + 1); val r = i / (cols + 1); return (c == 0 || c == cols) && (r == 0 || r == rows) }
    /** Which shape corner (0 TL, 1 TR, 2 BR, 3 BL) grid point [i] is, or -1. */
    fun cornerOf(i: Int): Int { val c = i % (cols + 1); val r = i / (cols + 1); return when { c == 0 && r == 0 -> 0; c == cols && r == 0 -> 1; c == cols && r == rows -> 2; c == 0 && r == rows -> 3; else -> -1 } }

    /** Where face point (a, b) in 0..1 lands: the corners' homography plus the grid's bends. */
    fun map(quad: List<Pt>, a: Double, b: Double): Pt = map(Homography.square(quad), a, b)

    /** [map] with the quad's homography already solved (the warp mesh asks thousands of times). */
    fun map(h: Homography, a: Double, b: Double): Pt {
        val base = h.map(a, b)
        if (cols == 1 && rows == 1) return base
        val fc = (a * cols).coerceIn(0.0, cols.toDouble())
        val fr = (b * rows).coerceIn(0.0, rows.toDouble())
        val c0 = min(fc.toInt(), cols - 1)
        val r0 = min(fr.toInt(), rows - 1)
        val tx = fc - c0
        val ty = fr - r0
        val o = at(c0, r0) * ((1 - tx) * (1 - ty)) + at(c0 + 1, r0) * (tx * (1 - ty)) + at(c0, r0 + 1) * ((1 - tx) * ty) + at(c0 + 1, r0 + 1) * (tx * ty)
        return base + o
    }

    /** Grid point [i] on [quad]. */
    fun point(quad: List<Pt>, i: Int): Pt = map(quad, (i % (cols + 1)).toDouble() / cols, (i / (cols + 1)).toDouble() / rows)

    /** The same bends on a [c] x [r] grid: nothing moves on the wall. */
    fun regrid(quad: List<Pt>, c: Int, r: Int): Grid {
        val h = Homography.square(quad)
        return Grid(c, r, (0..r).flatMap { j -> (0..c).map { i -> val a = i.toDouble() / c; val b = j.toDouble() / r; map(quad, a, b) - h.map(a, b) } })
    }

    /** Puts grid point [i] at [p] (a corner can't move here: it is the shape's). */
    fun moved(quad: List<Pt>, i: Int, p: Pt): Grid {
        if (isCorner(i)) return this
        val c = i % (cols + 1); val r = i / (cols + 1)
        val o = p - Homography.square(quad).map(c.toDouble() / cols, r.toDouble() / rows)
        return copy(offs = offs.mapIndexed { k, x -> if (k == i) o else x })
    }

    fun scaled(kx: Double, ky: Double) = copy(offs = offs.map { Pt(it.x * kx, it.y * ky) })

    companion object {
        const val MAX = 6
        val FLAT = Grid()
        /** Cells per side for the densities the editors offer: 4, 9, 16, 25, 49 points. */
        val DENSITIES = listOf(1, 2, 3, 4, 6)
    }
}

/** How one face looks: its light ([Role]; on by default) and its point grid. */
data class Look(val role: Role = Role.CONTINUE, val grid: Grid = Grid.FLAT) {
    val plain get() = role == Role.CONTINUE && grid == Grid.FLAT
}

/**
 * One flat face as drawn: [quad] = TL, TR, BR, BL, [grid] its bends, [oval]: only the ellipse
 * inside the quad counts (a round thing: a column's end, a plate).
 */
data class Face(val name: String, val quad: List<Pt>, val role: Role, val grid: Grid = Grid.FLAT, val oval: Boolean = false) {
    init { require(quad.size == 4) { "a face has 4 corners" } }
    val center get() = Pt(quad.sumOf { it.x } / 4, quad.sumOf { it.y } / 4)
    private val h by lazy { Homography.square(quad) }
    fun map(a: Double, b: Double) = grid.map(h, a, b)
    /** Area of the corners' quad (0 = a face folded flat, drawn as nothing). */
    val area get() = abs((0 until 4).sumOf { i -> val p = quad[i]; val q = quad[(i + 1) % 4]; p.x * q.y - q.x * p.y }) / 2
    /** The same face through an affine map [f] that scales by [kx], [ky] (picture -> 0..1). */
    fun affine(f: (Pt) -> Pt, kx: Double, ky: Double) = copy(quad = quad.map(f), grid = grid.scaled(kx, ky))
}

/**
 * Something in the room, anchored to the picture of [anchor] (a unit id): a [shape] with its
 * [pts], a [Look] per face (missing = light on, flat), an optional [label] ("Window") that is only
 * a name, and [oval] (surfaces only).
 */
data class Feature(
    val id: String,
    val shape: Shape,
    val anchor: String,
    val pts: List<Pt>,
    val looks: Map<String, Look> = emptyMap(),
    val oval: Boolean = false,
    val label: String = "",
) {
    init { require(pts.size == shape.points) { "${shape.id}: ${shape.points} points" } }

    fun look(name: String) = looks[name] ?: Look()
    fun withLook(name: String, l: Look) = copy(looks = (looks - name).let { if (l.plain) it else it + (name to l) })
    val faces: List<Face> get() = shape.faces.map { (n, idx) -> Face(n, idx.map { pts[it] }, look(n).role, look(n).grid, oval && shape == Shape.SURFACE) }
    fun face(name: String) = faces.firstOrNull { it.name == name }

    /** Its points' bounding box in the anchor picture's units. */
    val bounds: Geometry.Rect get() {
        val xs = pts.map { it.x }; val ys = pts.map { it.y }
        return Geometry.Rect(xs.min(), ys.min(), xs.max() - xs.min(), ys.max() - ys.min())
    }

    fun translate(d: Pt) = copy(pts = pts.map { it + d })

    /** Scales about the bounding box's top-left corner to [w] x [h] (grids' bends too). */
    fun resize(w: Double, h: Double): Feature {
        val b = bounds
        val kx = if (b.w > 1e-9) w / b.w else 1.0
        val ky = if (b.h > 1e-9) h / b.h else 1.0
        return copy(pts = pts.map { Pt(b.x + (it.x - b.x) * kx, b.y + (it.y - b.y) * ky) }, looks = looks.mapValues { (_, l) -> l.copy(grid = l.grid.scaled(kx, ky)) })
    }

    companion object {
        /** A new [shape] centred on [c] (anchor picture units), light on everywhere. */
        fun preset(id: String, shape: Shape, anchor: String, c: Pt): Feature {
            val pts = when (shape) {
                Shape.SURFACE -> listOf(Pt(-2.0, -1.5), Pt(2.0, -1.5), Pt(2.0, 1.5), Pt(-2.0, 1.5))
                // A box seen a little from above and from the left: big front, thin top and side.
                Shape.BOX -> listOf(Pt(-1.4, -2.2), Pt(2.6, -2.2), Pt(2.6, 1.5), Pt(2.0, 2.2), Pt(-2.0, 2.2), Pt(-2.0, -1.5), Pt(2.0, -1.5))
            }
            return Feature(id, shape, anchor, pts.map { it + c })
        }

        const val MAX_LABEL = 24
        fun cleanLabel(s: String?) = s.orEmpty().replace(Regex("\\s+"), " ").trim().take(MAX_LABEL)
    }
}

/**
 * A corner pin or warp grid: [cols] x [rows] cells, (cols+1) x (rows+1) points row by row from the
 * top-left, in panel coordinates 0..1 (x right, y down). [face] = "<feature>.<face>", or [WHOLE]
 * for the whole picture.
 */
data class Pin(val face: String, val cols: Int, val rows: Int, val pts: List<Pt>) {
    init { require(cols in 1..MAX_GRID && rows in 1..MAX_GRID && pts.size == (cols + 1) * (rows + 1)) { "pin: bad grid" } }
    fun at(c: Int, r: Int) = pts[r * (cols + 1) + c]
    val corners: List<Pt> by lazy { listOf(at(0, 0), at(cols, 0), at(cols, rows), at(0, rows)) }
    private val h by lazy { Homography.square(corners) }

    /** Where picture point (a, b) in 0..1 lands: the corners' homography + the grid's bends. */
    fun map(a: Double, b: Double): Pt {
        val base = h.map(a, b)
        if (cols == 1 && rows == 1) return base
        val fc = (a * cols).coerceIn(0.0, cols.toDouble())
        val fr = (b * rows).coerceIn(0.0, rows.toDouble())
        val c0 = min(fc.toInt(), cols - 1)
        val r0 = min(fr.toInt(), rows - 1)
        val tx = fc - c0
        val ty = fr - r0
        fun off(c: Int, r: Int) = at(c, r) - h.map(c.toDouble() / cols, r.toDouble() / rows)
        val o = off(c0, r0) * ((1 - tx) * (1 - ty)) + off(c0 + 1, r0) * (tx * (1 - ty)) +
            off(c0, r0 + 1) * ((1 - tx) * ty) + off(c0 + 1, r0 + 1) * (tx * ty)
        return base + o
    }

    /** The same pin with a finer/coarser grid that bends nothing: the points follow [map]. */
    fun regrid(c: Int, r: Int): Pin = Pin(face, c, r, (0..r).flatMap { j -> (0..c).map { i -> map(i.toDouble() / c, j.toDouble() / r) } })

    fun moved(index: Int, to: Pt) = copy(pts = pts.mapIndexed { i, p -> if (i == index) to else p })

    fun enc() = "pin $face ${cols}x$rows ${pts.joinToString(" ") { it.enc() }}"

    companion object {
        const val WHOLE = "*"
        const val MAX_GRID = 6
        fun of(face: String, corners: List<Pt>) = Pin(face, 1, 1, listOf(corners[0], corners[1], corners[3], corners[2]))
    }
}

/**
 * One projector's fine-tuning. [tuned]: on (Polyorama's own correction is used) or off (kept as an
 * inactive copy, one tap restores it). [ref]: the layout it was made for ([Mapping.ref]); another
 * layout makes it stale. [keystone]: the OEM keystone it was made on (a short digest); [bumped]:
 * the tilt sensor saw the projector move. Both also make it stale.
 */
data class Calib(
    val unitId: String,
    val tuned: Boolean = false,
    val ref: String = "",
    val keystone: String = "",
    val bumped: Boolean = false,
    val pins: List<Pin> = emptyList(),
) {
    fun pin(face: String) = pins.firstOrNull { it.face == face }
    fun withPin(p: Pin) = copy(pins = pins.filter { it.face != p.face } + p)
}

/** How a projector is set up, for badges (web, remote, Home Assistant). */
enum class Alignment(val id: String) { EASY("easy"), FINE_TUNED("fine_tuned"), STALE("stale") }

/** The Advanced layers of the room. Every unit computes the same mesh from the same inputs. */
data class Mapping(val features: List<Feature> = emptyList(), val calibs: List<Calib> = emptyList()) {
    val empty get() = features.isEmpty() && calibs.isEmpty()
    fun feature(id: String) = features.firstOrNull { it.id == id }
    fun calib(unitId: String) = calibs.firstOrNull { it.unitId == unitId }
    fun with(f: Feature) = copy(features = features.map { if (it.id == f.id) f else it }.let { if (it.any { x -> x.id == f.id }) it else it + f })
    fun with(c: Calib) = copy(calibs = calibs.filter { it.unitId != c.unitId } + c)
    fun without(featureId: String) = copy(features = features.filter { it.id != featureId })

    fun nextId(): String = "f" + ((features.mapNotNull { it.id.removePrefix("f").toIntOrNull() }.maxOrNull() ?: 0) + 1)

    /**
     * Lines: `feat <id> <shape> <anchor> <oval 0|1> <points…>`, `look <id>.<face> <role> <c>x<r>
     * <offsets…>` (only faces that aren't "light on, flat"), `label <id> <text…>`, then `calib` and
     * `pin` (the whole picture's corners).
     */
    fun encodeTo(sb: StringBuilder) {
        for (f in features) {
            sb.append("feat ${f.id} ${f.shape.id} ${f.anchor} ${if (f.oval) 1 else 0} ${f.pts.joinToString(" ") { it.enc() }}\n")
            for ((n, l) in f.looks.toSortedMap()) sb.append("look ${f.id}.$n ${l.role.id} ${l.grid.cols}x${l.grid.rows} ${l.grid.offs.joinToString(" ") { it.enc() }}\n")
            if (f.label.isNotEmpty()) sb.append("label ${f.id} ${f.label}\n")
        }
        for (c in calibs) {
            sb.append("calib ${c.unitId} ${if (c.tuned) 1 else 0} ${if (c.bumped) 1 else 0} ${c.ref.ifEmpty { "-" }} ${c.keystone.ifEmpty { "-" }}\n")
            for (p in c.pins) sb.append("${p.enc().replaceFirst("pin ", "pin ${c.unitId} ")}\n")
        }
    }

    /**
     * The status of [unitId]'s projector in [g]. A stale calibration is never applied; it comes
     * back by itself when the layout returns to the one it was made for.
     */
    fun alignment(g: Geometry, unitId: String, keystoneNow: String? = null): Alignment {
        val c = calib(unitId) ?: return Alignment.EASY
        if (!c.tuned) return Alignment.EASY
        if (c.bumped || !samePlace(c.ref, ref(g, unitId)) || (keystoneNow != null && c.keystone.isNotEmpty() && keystoneNow != c.keystone)) return Alignment.STALE
        return Alignment.FINE_TUNED
    }

    /**
     * The fine-tuning is still drawn (and still the projector's keystone): fine-tuned, or stale only
     * because the tilt sensor saw the projector move. A move asks for a look ("Looks right" or a new
     * drag); dropping the alignment meanwhile left a flat, uncorrected picture (p4, 2026-11-05).
     */
    fun inUse(g: Geometry, unitId: String, keystoneNow: String? = null): Boolean {
        val c = calib(unitId) ?: return false
        return (if (c.bumped) with(c.copy(bumped = false)) else this).alignment(g, unitId, keystoneNow) == Alignment.FINE_TUNED
    }

    /** One line in plain words for both screens (plan v8 D5.3), e.g. "2 surface, box · fine-tuned: 3". */
    fun summary(g: Geometry, numberOf: Map<String, Int>): String {
        val parts = mutableListOf<String>()
        if (features.isNotEmpty()) parts += features.groupBy { it.shape }.entries.joinToString(", ") { (k, l) -> if (l.size > 1) "${l.size} ${k.id}" else k.id }
        val tuned = g.tiles.map { it.spot.unitId }.filter { alignment(g, it) == Alignment.FINE_TUNED }.mapNotNull { numberOf[it] }.sorted()
        val stale = g.tiles.map { it.spot.unitId }.filter { alignment(g, it) == Alignment.STALE }.mapNotNull { numberOf[it] }.sorted()
        if (tuned.isNotEmpty()) parts += "fine-tuned: ${tuned.joinToString(", ")}"
        if (stale.isNotEmpty()) parts += "check alignment: ${stale.joinToString(", ")}"
        return parts.joinToString(" · ")
    }

    companion object {
        const val MAX_FEATURES = 24

        /**
         * A fine-tuning still fits [now] when the projector still throws on the same kind of
         * surface with the same turn. The pins are where its light lands on the real wall:
         * renaming the wall or new neighbours in the arrangement move nothing (owner 2026-10-31:
         * a new picture arrangement dropped every keystone until a corner was nudged). A real move
         * shows as [Calib.bumped] (tilt sensor).
         */
        fun samePlace(made: String, now: String): Boolean {
            fun kind(r: String) = r.substringBefore(':').let { if (it == Surface.CEILING.id || it == Surface.FLOOR.id) it else "wall" }
            fun turn(r: String) = r.split(':').getOrNull(1)
            return made == now || (kind(made) == kind(now) && turn(made) == turn(now))
        }

        /**
         * The layout a calibration belongs to: the surface, the orientation and who is next to
         * the picture on that surface. Moving the projector elsewhere or changing its neighbours
         * (new seams) changes it; projectors added elsewhere don't.
         */
        fun ref(g: Geometry, unitId: String): String {
            val me = g.room.spot(unitId) ?: return ""
            val same = g.room.spots.filter { it.surface == me.surface && it.unitId != unitId }
            fun at(r: Int, c: Int) = same.firstOrNull { it.row == r && it.col == c }?.unitId?.take(4) ?: "-"
            val above = same.firstOrNull { it.row == me.row - 1 }?.unitId?.take(4) ?: "-"
            val below = same.firstOrNull { it.row == me.row + 1 }?.unitId?.take(4) ?: "-"
            return "${me.surface.id}:${me.rotation}:${at(me.row, me.col - 1)}:${at(me.row, me.col + 1)}:$above:$below"
        }

        /** Parses one Advanced line into [b]; false = not an Advanced line. Bad lines are dropped. */
        internal fun decodeLine(f: List<String>, b: Builder): Boolean {
            when (f.firstOrNull()) {
                "feat" -> {
                    if (f.size < 5) return true
                    val shape = Shape.byId(f[2]) ?: return true
                    if (!validId(f[1]) || !Room.validUnit(f[3]) || f.size != 5 + shape.points) return true
                    val pts = f.drop(5).map { Pt.dec(it) ?: return true }
                    b.feats += Feature(f[1], shape, f[3], pts, oval = f[4] == "1" && shape == Shape.SURFACE)
                }
                "look" -> {
                    if (f.size < 4) return true
                    val (fid, name) = f[1].split('.', limit = 2).let { if (it.size == 2) it[0] to it[1] else return true }
                    val role = Role.byId(f[2]) ?: return true
                    val cr = f[3].split('x').mapNotNull { it.toIntOrNull() }
                    if (cr.size != 2) return true
                    val offs = f.drop(4).map { Pt.dec(it) ?: return true }
                    val grid = runCatching { Grid(cr[0], cr[1], offs) }.getOrNull() ?: return true
                    val i = b.feats.indexOfFirst { it.id == fid }
                    if (i < 0 || b.feats[i].shape.faceIndex(name) == null) return true
                    b.feats[i] = b.feats[i].withLook(name, Look(role, grid))
                }
                "label" -> {
                    val i = b.feats.indexOfFirst { it.id == f.getOrNull(1) }
                    if (i >= 0) b.feats[i] = b.feats[i].copy(label = Feature.cleanLabel(f.drop(2).joinToString(" ")))
                }
                "calib" -> {
                    if (f.size < 6 || !Room.validUnit(f[1])) return true
                    b.calibs += Calib(f[1], f[2] == "1", f[4].takeIf { it != "-" }.orEmpty(), f[5].takeIf { it != "-" }.orEmpty(), f[3] == "1")
                }
                "pin" -> {
                    // Only the whole picture has a pin (faces bend through their own grid).
                    if (f.size < 4 || f[2] != Pin.WHOLE) return true
                    val i = b.calibs.indexOfFirst { it.unitId == f[1] }
                    val g = f[3].split('x').mapNotNull { it.toIntOrNull() }
                    if (i < 0 || g.size != 2) return true
                    val pts = f.drop(4).map { Pt.dec(it) ?: return true }
                    val pin = runCatching { Pin(f[2], g[0], g[1], pts) }.getOrNull() ?: return true
                    b.calibs[i] = b.calibs[i].withPin(pin)
                }
                // Lines of the first Advanced format (8 kinds, per-face pins): dropped, no users yet (plan v9).
                "face" -> {}
                else -> return false
            }
            return true
        }

        internal class Builder {
            val feats = mutableListOf<Feature>()
            val calibs = mutableListOf<Calib>()
            fun build() = Mapping(feats.distinctBy { it.id }, calibs.distinctBy { it.unitId })
        }

        fun validId(s: String) = s.matches(Regex("[a-z0-9_]{1,16}"))
    }
}

/**
 * A map from the unit square (a, b) onto a quad (corners TL, TR, BR, BL): projective (true
 * perspective) when the quad is convex, bilinear otherwise. A concave or folded quad has no
 * perspective map: its denominator crosses zero inside the square and points fly off to infinity
 * (owner report 2026-10-13: a corner pulled inwards drew bars across the wall). Bilinear stays
 * finite and inside the corners' hull, which is what mapping tools do there.
 */
class Homography private constructor(private val m: DoubleArray?, private val q: List<Pt>?) {
    /** True perspective (false: the bilinear fallback for a concave or degenerate quad). */
    val projective get() = m != null

    fun map(a: Double, b: Double): Pt {
        if (m == null) {
            val (p0, p1, p2, p3) = q!!
            return Pt(
                (1 - a) * (1 - b) * p0.x + a * (1 - b) * p1.x + a * b * p2.x + (1 - a) * b * p3.x,
                (1 - a) * (1 - b) * p0.y + a * (1 - b) * p1.y + a * b * p2.y + (1 - a) * b * p3.y,
            )
        }
        val w = m[6] * a + m[7] * b + 1.0
        return Pt((m[0] * a + m[1] * b + m[2]) / w, (m[3] * a + m[4] * b + m[5]) / w)
    }

    companion object {
        /** Smallest perspective weight allowed at a corner (keeps the map far from infinity). */
        private const val MIN_W = 0.05

        /** Heckbert's square-to-quad, or bilinear when that isn't a valid (finite, unfolded) map. */
        fun square(q: List<Pt>): Homography {
            val (p0, p1, p2, p3) = q
            val sx = p0.x - p1.x + p2.x - p3.x
            val sy = p0.y - p1.y + p2.y - p3.y
            val bilinear = Homography(null, q.toList())
            if (abs(sx) < 1e-12 && abs(sy) < 1e-12) return bilinear // a parallelogram: both agree
            if (!convex(q)) return bilinear
            val dx1 = p1.x - p2.x; val dx2 = p3.x - p2.x
            val dy1 = p1.y - p2.y; val dy2 = p3.y - p2.y
            val den = dx1 * dy2 - dx2 * dy1
            if (abs(den) < 1e-12) return bilinear
            val g = (sx * dy2 - dx2 * sy) / den
            val h = (dx1 * sy - sx * dy1) / den
            // w is linear in (a, b): positive at the 4 corners = positive everywhere inside.
            if (minOf(1.0, 1 + g, 1 + h, 1 + g + h) < MIN_W) return bilinear
            return Homography(doubleArrayOf(
                p1.x - p0.x + g * p1.x, p3.x - p0.x + h * p3.x, p0.x,
                p1.y - p0.y + g * p1.y, p3.y - p0.y + h * p3.y, p0.y,
                g, h,
            ), null)
        }

        /**
         * The inverse of the perspective square-to-[q] map: a panel point back to (a, b), or null
         * when [q] has no perspective map (concave, folded, degenerate). Parallelograms included.
         */
        fun inverse(q: List<Pt>): ((Pt) -> Pt)? {
            if (!convex(q)) return null
            val (p0, p1, p2, p3) = q
            val sx = p0.x - p1.x + p2.x - p3.x
            val sy = p0.y - p1.y + p2.y - p3.y
            val dx1 = p1.x - p2.x; val dx2 = p3.x - p2.x
            val dy1 = p1.y - p2.y; val dy2 = p3.y - p2.y
            val den = dx1 * dy2 - dx2 * dy1
            if (abs(den) < 1e-12) return null
            val g = if (abs(sx) < 1e-12 && abs(sy) < 1e-12) 0.0 else (sx * dy2 - dx2 * sy) / den
            val h = if (abs(sx) < 1e-12 && abs(sy) < 1e-12) 0.0 else (dx1 * sy - sx * dy1) / den
            val a = p1.x - p0.x + g * p1.x; val b = p3.x - p0.x + h * p3.x; val c = p0.x
            val d = p1.y - p0.y + g * p1.y; val e = p3.y - p0.y + h * p3.y; val f = p0.y
            // Adjugate of [[a b c][d e f][g h 1]]; the scale cancels in the division.
            val i00 = e - f * h; val i01 = c * h - b; val i02 = b * f - c * e
            val i10 = f * g - d; val i11 = a - c * g; val i12 = c * d - a * f
            val i20 = d * h - e * g; val i21 = b * g - a * h; val i22 = a * e - b * d
            if (abs(i22) < 1e-12 && abs(i20) < 1e-12 && abs(i21) < 1e-12) return null
            return { p ->
                val w = i20 * p.x + i21 * p.y + i22
                Pt((i00 * p.x + i01 * p.y + i02) / w, (i10 * p.x + i11 * p.y + i12) / w)
            }
        }

        /** Every turn along TL, TR, BR, BL goes the same way (and none is flat). */
        fun convex(q: List<Pt>): Boolean {
            var sign = 0
            for (i in 0 until 4) {
                val a = q[i]; val b = q[(i + 1) % 4]; val c = q[(i + 2) % 4]
                val z = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
                if (abs(z) < 1e-12) return false
                val s = if (z > 0) 1 else -1
                if (sign == 0) sign = s else if (s != sign) return false
            }
            return true
        }
    }
}

/**
 * The warp mesh of one projector (plan v8 D6): triangles in panel coordinates with, per vertex,
 * where to sample the projector's own upright picture and what to do there. Null = nothing to do:
 * the picture goes to the panel as today (zero cost).
 *
 * Vertex = [STRIDE] floats: panel x, y (0..1, y down), picture u, v (0..1, y down; outside = 0
 * light), code ([code]: role + oval + face flags), face a, b (0..1 across the face), face width
 * and height on the panel in panel pixels (for the outline).
 */
object Warp {
    const val STRIDE = 9
    /** Cells per side when a quad is cut into triangles (keeps the projective map exact enough). */
    const val TESS = 8
    const val OVAL = 8
    const val FACE = 16

    /** The per-vertex code: role ordinal, + [OVAL] (only the ellipse counts), + [FACE] (not the picture). */
    fun code(role: Role, oval: Boolean, face: Boolean) = role.ordinal + (if (oval) OVAL else 0) + (if (face) FACE else 0)

    /** Where the upright picture's corners (TL, TR, BR, BL) land on the panel for [rotation]. */
    fun defaultCorners(rotation: Int): List<Pt> = when (rotation) {
        90 -> listOf(Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0), Pt(0.0, 0.0))
        270 -> listOf(Pt(0.0, 1.0), Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0))
        else -> listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))
    }

    /** The whole-picture pin a fresh fine-tuning starts from. */
    fun wholePin(rotation: Int) = Pin.of(Pin.WHOLE, defaultCorners(rotation))

    /** Anchor picture units of [anchor] -> [unitId]'s picture 0..1, or null if not on one surface. */
    fun toPicture(g: Geometry, anchor: String, unitId: String): ((Pt) -> Pt)? {
        val me = g.tiles.firstOrNull { it.spot.unitId == unitId } ?: return null
        val a = g.tiles.firstOrNull { it.spot.unitId == anchor } ?: return null
        if (a.spot.surface != me.spot.surface) return null
        val r = me.onSurface
        return { p -> Pt((a.onSurface.x + p.x - r.x) / r.w, (a.onSurface.y + p.y - r.y) / r.h) }
    }

    /**
     * The faces that fall on [unitId]'s picture as "<feature>.<face>" -> the face in that
     * picture's 0..1 coordinates (x right, y down, upright), grid included. Faces folded flat
     * (a box face seen edge-on) are left out.
     */
    fun facesOn(g: Geometry, m: Mapping, unitId: String): List<Pair<String, Face>> {
        val me = g.tiles.firstOrNull { it.spot.unitId == unitId } ?: return emptyList()
        val out = mutableListOf<Pair<String, Face>>()
        for (f in m.features) {
            val to = toPicture(g, f.anchor, unitId) ?: continue
            for (x in f.faces) {
                if (x.area < 1e-6) continue
                val uv = x.affine(to, 1.0 / me.onSurface.w, 1.0 / me.onSurface.h)
                val pts = uv.quad
                if (pts.all { it.x < 0 } || pts.all { it.x > 1 } || pts.all { it.y < 0 } || pts.all { it.y > 1 }) continue
                out += "${f.id}.${x.name}" to uv
            }
        }
        return out
    }

    /**
     * The mesh for [unitId] on a [panelW] x [panelH] panel; null when the projector needs none
     * (not fine-tuned and no feature on its picture) unless [force] (the alignment grid shows).
     *
     * A face samples the picture where the face sits flat (so the picture flows on as if the
     * thing weren't there) and draws it where its grid bends it to (so it fits the real object).
     */
    fun mesh(g: Geometry, m: Mapping, unitId: String, panelW: Int, panelH: Int, keystoneNow: String? = null, force: Boolean = false, projector: List<Pt>? = null, squared: Boolean = false): FloatArray? {
        val spot = g.room.spot(unitId) ?: return null
        val tuned = m.inUse(g, unitId, keystoneNow)
        val calib = if (tuned) m.calib(unitId) else null
        val faces = facesOn(g, m, unitId).take(MAX_FACES)
        // The projector's own keystone already bends the panel ([projector], set by us): draw
        // through its inverse, so the two together land where the pin says.
        val undo = projector?.let { Homography.inverse(it) }
        // [squared]: those corners square the picture from the tilt sensor (no whole pin of the
        // owner's): the picture is the projector's to bend, only the faces stay where they were put.
        val square = squared && undo != null
        if (calib == null && faces.isEmpty() && !force && (undo == null || square)) return null
        val pin = calib?.pin(Pin.WHOLE) ?: wholePin(spot.rotation)
        val whole = if (undo == null || square) pin else pin.copy(pts = pin.pts.map(undo))
        var out = FloatArray(TESS * TESS * 6 * STRIDE * (1 + faces.size))
        var n = 0
        fun panelSize(q: List<Pt>) = Pair(
            max(hypot((q[1].x - q[0].x) * panelW, (q[1].y - q[0].y) * panelH), hypot((q[2].x - q[3].x) * panelW, (q[2].y - q[3].y) * panelH)),
            max(hypot((q[3].x - q[0].x) * panelW, (q[3].y - q[0].y) * panelH), hypot((q[2].x - q[1].x) * panelW, (q[2].y - q[1].y) * panelH)),
        )
        fun quad(pos: (Double, Double) -> Pt, uv: (Double, Double) -> Pt, code: Int, size: Pair<Double, Double>, ta: Int, tb: Int) {
            val cf = code.toFloat()
            // Each grid vertex is mapped once (a cell's six corners share them).
            val w = ta + 1
            val px = FloatArray(w * (tb + 1)); val py = FloatArray(px.size); val tx = FloatArray(px.size); val ty = FloatArray(px.size)
            for (j in 0..tb) for (i in 0..ta) {
                val a = i.toDouble() / ta; val b = j.toDouble() / tb
                val p = pos(a, b); val t = uv(a, b); val k = j * w + i
                px[k] = p.x.toFloat(); py[k] = p.y.toFloat(); tx[k] = t.x.toFloat(); ty[k] = t.y.toFloat()
            }
            val sw = size.first.toFloat(); val sh = size.second.toFloat()
            fun v(i: Int, j: Int) {
                if (n + STRIDE > out.size) out = out.copyOf(out.size * 2)
                val k = j * w + i
                out[n++] = px[k]; out[n++] = py[k]; out[n++] = tx[k]; out[n++] = ty[k]
                out[n++] = cf; out[n++] = (i.toDouble() / ta).toFloat(); out[n++] = (j.toDouble() / tb).toFloat(); out[n++] = sw; out[n++] = sh
            }
            for (j in 0 until tb) for (i in 0 until ta) {
                v(i, j); v(i + 1, j); v(i + 1, j + 1)
                v(i, j); v(i + 1, j + 1); v(i, j + 1)
            }
        }
        // The picture itself.
        quad({ a, b -> whole.map(a, b) }, { a, b -> Pt(a, b) }, 0, panelSize(whole.corners), TESS, TESS)
        // Faces on top, in order (later ones cover earlier ones).
        for ((_, face) in faces) {
            val flat = Homography.square(face.quad)
            // Squared: a face sits on the panel where it was put, drawn through the projector's
            // inverse, and shows the squared picture that lands around it.
            val pos: (Double, Double) -> Pt = if (square) { a, b -> undo!!(face.map(a, b)) } else { a, b -> face.map(a, b).let { whole.map(it.x, it.y) } }
            val uv: (Double, Double) -> Pt = if (square) { a, b -> undo!!(flat.map(a, b)) } else { a, b -> flat.map(a, b) }
            val corners = listOf(pos(0.0, 0.0), pos(1.0, 0.0), pos(1.0, 1.0), pos(0.0, 1.0))
            // Grid cells are cut evenly so the bends land on triangle edges.
            val ta = face.grid.cols * ((TESS + face.grid.cols - 1) / face.grid.cols)
            val tb = face.grid.rows * ((TESS + face.grid.rows - 1) / face.grid.rows)
            quad(pos, uv, code(face.role, face.oval, true), panelSize(corners), ta, tb)
        }
        return out.copyOf(n)
    }

    /**
     * The corners the projector's own keystone should take for [unitId] (TL, TR, BR, BL on the
     * panel, 0..1), or null = flat (plan alignment-keystone-v1 A1). Only a fine-tuned, unrotated
     * whole picture moved by its four corners alone and convex: that is exactly what the
     * projector's keystone does, and then video, photos and other apps follow it too. A corner past
     * the panel's edge (no light there) counts as on the edge: the apps keep all but that sliver of the
     * correction, where they used to lose all of it.
     */
    fun keystoneTarget(g: Geometry, m: Mapping, unitId: String, keystoneNow: String? = null): List<Pt>? {
        val spot = g.room.spot(unitId) ?: return null
        if (spot.rotation != 0 || !m.inUse(g, unitId, keystoneNow)) return null
        val pin = m.calib(unitId)?.pin(Pin.WHOLE) ?: return null
        if (pin.cols != 1 || pin.rows != 1) return null
        if (!Homography.convex(pin.corners)) return null
        val c = pin.corners.map { Pt(it.x.coerceIn(0.0, 1.0), it.y.coerceIn(0.0, 1.0)) }
        if (!Homography.convex(c)) return null
        return if (c == defaultCorners(0)) null else c
    }

    /**
     * May the projector's keystone square [unitId]'s picture to [projector] (TL, TR, BR, BL on the
     * panel) from the tilt sensor? Not over the owner's own whole-picture pin, and only when every
     * face on the picture (its part on the panel) stays inside the squared picture, where
     * [mesh] with `squared` can still draw it in place.
     */
    fun mayBeSquared(g: Geometry, m: Mapping, unitId: String, projector: List<Pt>, keystoneNow: String? = null): Boolean {
        val spot = g.room.spot(unitId) ?: return false
        if (spot.rotation != 0) return false
        val pin = m.calib(unitId)?.takeIf { m.inUse(g, unitId, keystoneNow) }?.pin(Pin.WHOLE)
        if (pin != null && pin.pts != wholePin(0).pts) return false
        val undo = Homography.inverse(projector) ?: return false
        return facesOn(g, m, unitId).all { (_, f) ->
            f.quad.map { Pt(it.x.coerceIn(0.0, 1.0), it.y.coerceIn(0.0, 1.0)) }.map(undo)
                .all { it.x in -EDGE..1 + EDGE && it.y in -EDGE..1 + EDGE }
        }
    }

    /** How far outside the panel a pinned corner may sit and still count as on its edge. */
    private const val EDGE = 0.002

    /** Most faces drawn on one projector (GPU budget; plan v8 A1.1 refines it). */
    const val MAX_FACES = 24

    /**
     * A reference rasteriser for tests (and the "true zero" check, plan v9 D7): the light at the
     * centre of panel pixel ([px], [py]) for a picture [content] (u, v -> brightness). Mirrors the
     * shader: later triangles win, outside the mesh = 0, outside the picture = 0, an oval face
     * only covers its ellipse.
     */
    fun shade(mesh: FloatArray?, panelW: Int, panelH: Int, px: Int, py: Int, content: (Double, Double) -> Double): Double {
        val x = (px + 0.5) / panelW
        val y = (py + 0.5) / panelH
        if (mesh == null) return content(x, y)
        var result = 0.0
        val n = mesh.size / (STRIDE * 3)
        for (t in 0 until n) {
            val o = t * STRIDE * 3
            fun vx(k: Int) = mesh[o + k * STRIDE].toDouble()
            fun vy(k: Int) = mesh[o + k * STRIDE + 1].toDouble()
            val d = (vy(1) - vy(2)) * (vx(0) - vx(2)) + (vx(2) - vx(1)) * (vy(0) - vy(2))
            if (abs(d) < 1e-15) continue
            val l0 = ((vy(1) - vy(2)) * (x - vx(2)) + (vx(2) - vx(1)) * (y - vy(2))) / d
            val l1 = ((vy(2) - vy(0)) * (x - vx(2)) + (vx(0) - vx(2)) * (y - vy(2))) / d
            val l2 = 1 - l0 - l1
            if (l0 < -1e-9 || l1 < -1e-9 || l2 < -1e-9) continue
            fun at(k: Int) = l0 * mesh[o + k].toDouble() + l1 * mesh[o + STRIDE + k].toDouble() + l2 * mesh[o + 2 * STRIDE + k].toDouble()
            val u = at(2); val v = at(3)
            var code = mesh[o + 4].toInt()
            if (code >= FACE) code -= FACE
            val oval = code >= OVAL
            if (oval) code -= OVAL
            val a = at(5); val b = at(6)
            if (oval && hypot(a * 2 - 1, b * 2 - 1) > 1.0) continue
            val inside = u in 0.0..1.0 && v in 0.0..1.0
            val c = if (inside) content(u, v) else 0.0
            result = when (code) {
                Role.BLACK.ordinal -> 0.0
                Role.DIM.ordinal -> c * DIM
                Role.OUTLINE.ordinal -> {
                    val dpx = if (oval) (1 - hypot(a * 2 - 1, b * 2 - 1)) * min(at(7), at(8)) / 2
                        else min(min(a, 1 - a) * at(7), min(b, 1 - b) * at(8))
                    if (dpx < OUTLINE_PX) OUTLINE else 0.0
                }
                else -> c
            }
        }
        return result
    }

    const val DIM = 0.25
    const val OUTLINE = 0.85
    const val OUTLINE_PX = 2.5
}

/**
 * Advanced edits (plan v8 A3.1), pure: each takes the resolved room and its geometry and returns
 * the next room. None of them touches the Easy layout, so Easy always stays valid (plan v8 D5.2).
 * Feature points are in their anchor picture's units.
 */
object Advanced {
    class Refused(msg: String) : IllegalArgumentException(msg)

    private fun tile(g: Geometry, unitId: String) = g.tiles.firstOrNull { it.spot.unitId == unitId } ?: throw Refused("unit: not in the room")

    /** A new [shape] on [anchor]'s picture, centred on [center] (picture units) or its middle. Light on. */
    fun addFeature(room: Room, g: Geometry, shape: Shape, anchor: String, center: Pt? = null): Pair<Room, Feature> {
        if (room.mapping.features.size >= Mapping.MAX_FEATURES) throw Refused("at most ${Mapping.MAX_FEATURES} features")
        val t = tile(g, anchor)
        val f = Feature.preset(room.mapping.nextId(), shape, anchor, center ?: Pt(t.onSurface.w / 2, t.onSurface.h / 2))
        return room.copy(mapping = room.mapping.with(f)) to f
    }

    private fun feature(room: Room, id: String) = room.mapping.feature(id) ?: throw Refused("feature: unknown id")
    private fun put(room: Room, f: Feature) = room.copy(mapping = room.mapping.with(f))
    private fun faceOf(f: Feature, face: String): IntArray = f.shape.faceIndex(face) ?: throw Refused("face: ${f.shape.faces.joinToString("|") { it.first }}")

    /** Moves a whole feature so its bounding box's top-left is at [x], [y], [w] x [h] big. */
    fun placeFeature(room: Room, id: String, x: Double, y: Double, w: Double?, h: Double?): Room {
        var f = feature(room, id)
        if (w != null || h != null) f = f.resize((w ?: f.bounds.w).coerceIn(MIN, MAX), (h ?: f.bounds.h).coerceIn(MIN, MAX))
        val b = f.bounds
        return put(room, f.translate(Pt(x - b.x, y - b.y)))
    }

    fun removeFeature(room: Room, id: String): Room { feature(room, id); return room.copy(mapping = room.mapping.without(id)) }

    fun setRole(room: Room, id: String, face: String, role: Role): Room {
        val f = feature(room, id)
        faceOf(f, face)
        return put(room, f.withLook(face, f.look(face).copy(role = role)))
    }

    fun setLabel(room: Room, id: String, label: String?): Room = put(room, feature(room, id).copy(label = Feature.cleanLabel(label)))

    fun setOval(room: Room, id: String, on: Boolean): Room {
        val f = feature(room, id)
        if (f.shape != Shape.SURFACE) throw Refused("oval: surfaces only")
        return put(room, f.copy(oval = on))
    }

    /**
     * Moves shape point [index] to [p]. A box's shared corners are single points, so every face
     * that touches one follows; the faces' grids keep their bends relative to the corners.
     */
    fun movePoint(room: Room, id: String, index: Int, p: Pt): Room {
        val f = feature(room, id)
        if (index !in f.pts.indices) throw Refused("point: 0..${f.pts.size - 1}")
        return put(room, f.copy(pts = f.pts.mapIndexed { i, q -> if (i == index) clampPt(p) else q }))
    }

    /**
     * Moves one edge: its two points go to [pa] and [pb] (absolute, so a repeated live drag
     * message can't add up). Every face sharing either point follows, like [movePoint].
     */
    fun moveEdge(room: Room, id: String, a: Int, b: Int, pa: Pt, pb: Pt): Room {
        val f = feature(room, id)
        val e = if (a < b) a to b else b to a
        if (e !in f.shape.edges) throw Refused("edge: ${f.shape.edges.joinToString("|") { "${it.first}-${it.second}" }}")
        return put(room, f.copy(pts = f.pts.mapIndexed { i, q -> when (i) { a -> clampPt(pa); b -> clampPt(pb); else -> q } }))
    }

    /** A face's point grid: [n] cells per side (1 = flat, 4 points). Nothing moves on the wall. */
    fun faceGrid(room: Room, id: String, face: String, n: Int): Room {
        if (n !in 1..Grid.MAX) throw Refused("grid: 1..${Grid.MAX}")
        val f = feature(room, id)
        val quad = faceOf(f, face).map { f.pts[it] }
        val l = f.look(face)
        return put(room, f.withLook(face, l.copy(grid = if (n == 1) Grid.FLAT else l.grid.regrid(quad, n, n))))
    }

    /** Moves grid point [index] of [face] to [p]. A grid corner is the shape's corner: that moves instead. */
    fun moveGridPoint(room: Room, id: String, face: String, index: Int, p: Pt): Room {
        val f = feature(room, id)
        val idx = faceOf(f, face)
        val l = f.look(face)
        if (index !in l.grid.offs.indices) throw Refused("point: 0..${l.grid.offs.size - 1}")
        val corner = l.grid.cornerOf(index)
        if (corner >= 0) return movePoint(room, id, idx[corner], p)
        val quad = idx.map { f.pts[it] }
        return put(room, f.withLook(face, l.copy(grid = l.grid.moved(quad, index, clampPt(p)))))
    }

    /** Smooths a face flat again (its 4 corners stay). */
    fun flatten(room: Room, id: String, face: String): Room {
        val f = feature(room, id)
        faceOf(f, face)
        return put(room, f.withLook(face, f.look(face).copy(grid = Grid.FLAT)))
    }

    private fun clampPt(p: Pt) = Pt(p.x.coerceIn(-MAX, MAX), p.y.coerceIn(-MAX, MAX))

    /**
     * Fine-tuning on or off. On: picks up the kept copy if there is one, else starts from the
     * picture as it is now (nothing moves on the wall). Off: kept as an inactive copy. Turned back on it belongs to
     * the keystone there is now: its old one is gone for good once the projector went flat meanwhile.
     */
    fun tune(room: Room, g: Geometry, unitId: String, on: Boolean, keystone: String): Room {
        val t = tile(g, unitId)
        val c = room.mapping.calib(unitId)
        val next = when {
            !on -> (c ?: return room).copy(tuned = false)
            c == null -> Calib(unitId, true, Mapping.ref(g, unitId), keystone, false, listOf(Warp.wholePin(t.spot.rotation)))
            else -> c.copy(tuned = true, keystone = if (c.tuned) c.keystone else keystone.ifEmpty { c.keystone })
        }
        return room.copy(mapping = room.mapping.with(next))
    }

    /** "Looks right": the calibration now belongs to this layout and this keystone. */
    fun accept(room: Room, g: Geometry, unitId: String, keystone: String): Room {
        val c = room.mapping.calib(unitId) ?: throw Refused("not fine-tuned")
        return room.copy(mapping = room.mapping.with(c.copy(ref = Mapping.ref(g, unitId), keystone = keystone, bumped = false)))
    }

    /** The tilt sensor saw the projector move: its fine-tuning needs a look (never auto-corrected). */
    fun bump(room: Room, unitId: String): Room {
        val c = room.mapping.calib(unitId)?.takeIf { it.tuned && !it.bumped } ?: return room
        return room.copy(mapping = room.mapping.with(c.copy(bumped = true)))
    }

    /** The whole picture's corners as drawn now (a kept pin, or where they are without one). */
    fun currentPin(room: Room, g: Geometry, unitId: String): Pin =
        room.mapping.calib(unitId)?.pin(Pin.WHOLE) ?: Warp.wholePin(tile(g, unitId).spot.rotation)

    /**
     * Moves one corner of the whole picture (0 TL, 1 TR, 2 BL, 3 BR: the pin's row order; panel
     * 0..1). Turns fine-tuning on when it was off; it belongs to the current layout and [keystone] from then on
     * (left on an older keystone it stayed stale, and the wall ignored every drag).
     */
    fun moveCorner(room: Room, g: Geometry, unitId: String, index: Int, p: Pt, keystone: String): Room {
        val pin = currentPin(room, g, unitId).let { if (it.cols == 1 && it.rows == 1) it else Pin.of(Pin.WHOLE, it.corners) }
        if (index !in pin.pts.indices) throw Refused("corner: 0..3")
        val q = Pt(p.x.coerceIn(-0.5, 1.5), p.y.coerceIn(-0.5, 1.5))
        val r = tune(room, g, unitId, true, keystone)
        val c = r.mapping.calib(unitId)!!
        return r.copy(mapping = r.mapping.with(c.withPin(pin.moved(index, q)).copy(ref = Mapping.ref(g, unitId), keystone = keystone.ifEmpty { c.keystone }, bumped = false)))
    }

    /**
     * All four corners of the whole picture at once ([q]: TL, TR, BR, BL, panel 0..1), e.g. from the
     * camera's auto keystone: one edit, one undo step, never a half-moved picture.
     */
    fun setCorners(room: Room, g: Geometry, unitId: String, q: List<Pt>, keystone: String): Room {
        if (q.size != 4) throw Refused("corners: 4 points (TL, TR, BR, BL)")
        val r = tune(room, g, unitId, true, keystone)
        val c = r.mapping.calib(unitId)!!
        val pts = q.map { Pt(it.x.coerceIn(-0.5, 1.5), it.y.coerceIn(-0.5, 1.5)) }
        return r.copy(mapping = r.mapping.with(c.withPin(Pin.of(Pin.WHOLE, pts)).copy(ref = Mapping.ref(g, unitId), keystone = keystone.ifEmpty { c.keystone }, bumped = false)))
    }

    /** The whole picture is square again. */
    fun resetCorners(room: Room, unitId: String): Room {
        val c = room.mapping.calib(unitId) ?: return room
        return room.copy(mapping = room.mapping.with(c.copy(pins = c.pins.filter { it.face != Pin.WHOLE })))
    }

    /** "Start over" in Advanced: no features, no fine-tuning. The Easy layout stays. */
    fun clear(room: Room) = room.copy(mapping = Mapping())

    const val MIN = 0.2
    const val MAX = 64.0
}
