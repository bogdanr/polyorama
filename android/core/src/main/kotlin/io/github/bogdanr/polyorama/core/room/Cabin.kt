package io.github.bogdanr.polyorama.core.room

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The room as a box seen from its middle (plan time-machine v1): where each wall picture really is,
 * so a scene can draw one space on all of them in true perspective (the time tunnel: straight
 * lines stay straight across two pictures on the same wall and turn only at the room's corners).
 *
 * The room is taken as a box as wide as its front or back wall's pictures and as deep as its side
 * walls' (a pair of walls without pictures takes the other pair's size), with the viewer in the
 * middle. Everything is in picture widths (one horizontal picture = 1).
 */
object Cabin {
    /**
     * One picture: its wall's normal is turned [yaw] radians (to the right) from the way ahead,
     * the wall is [dist] away, and the picture's middle is [across] to the right and [rise] up
     * from the point of the wall straight in front of the viewer.
     */
    data class View(
        val yaw: Double, val dist: Double, val across: Double, val rise: Double,
        /**
         * What the projector points at: 0 = a wall, [UP] = the ceiling, [DOWN] = the floor. Overhead
         * and underfoot [yaw] is the turn of the room's front from the way ahead, [dist] the height
         * of the ceiling above the eye (the depth of the floor below it), and the picture's top
         * edge is towards the back wall on the ceiling, towards the front wall on the floor: the
         * room unfolded, the ceiling above the front wall and the floor below it ([Surface]).
         */
        val pitch: Int = 0,
        /**
         * Whether this is its wall's one picture for words (owner 2026-11-27: "Vreau să nu mai arăți
         * timpul și alte texte pe toate proiectoarele. Alege maxim 4 din ele, câte unul pe fiecare
         * perete"): on the wall ahead the picture the way ahead goes through, on the others the one
         * nearest the wall's middle. Never overhead or underfoot.
         */
        val words: Boolean = true,
        /**
         * The size of this picture's wall: the box round all its pictures, in picture widths (plan
         * snow-globe v1: one photograph per wall, fitted to the wall, not to the picture).
         */
        val wallW: Double = 1.0,
        val wallH: Double = Geometry.TH / Geometry.TW,
        /**
         * The same for the pictures of this wall that are on ([views]' `on`): the box round them and this picture's
         * place in it (the Snow Globe lays its painting over the pictures that show, owner 2026-12-08: with the
         * middle and right front projectors off, the square's tree was on neither of the others).
         */
        val onW: Double = wallW,
        val onH: Double = wallH,
        val onAcross: Double = across,
        val onRise: Double = rise,
    ) {
        /**
         * The picture's right, its up, and the way into it (away from the viewer): nine numbers, x y z
         * each, in the machine's frame (z = the way ahead, y up). A point p is on the picture at
         * ((p.right * dist - across * d) / d, (p.up * dist - rise * d) / d) with d = p.into.
         */
        fun basis(): DoubleArray {
            val c = cos(yaw); val s = sin(yaw)
            return when (pitch) {
                UP -> doubleArrayOf(c, 0.0, -s, -s, 0.0, -c, 0.0, 1.0, 0.0)
                DOWN -> doubleArrayOf(c, 0.0, -s, s, 0.0, c, 0.0, -1.0, 0.0)
                else -> doubleArrayOf(c, 0.0, -s, 0.0, 1.0, 0.0, s, 0.0, c)
            }
        }
    }

    const val UP = 1
    const val DOWN = -1

    /** The eye's height under the ceiling and over the floor when the room does not say (picture widths). */
    const val CEILING = 0.55
    const val FLOOR = 0.75

    private fun angle(s: Surface) = when (s) { Surface.LEFT -> -PI / 2; Surface.RIGHT -> PI / 2; Surface.BACK -> PI; else -> 0.0 }

    /**
     * The view of every wall picture of [g], with the way ahead through the middle of [heroUnit]'s
     * picture (the middle of the front wall when it has none). Ceiling and floor pictures look up
     * and down from the same eye, which is halfway up the walls' pictures. [on]: the units whose pictures show
     * now (null = all), for [View.onW] and the rest.
     */
    fun views(g: Geometry, heroUnit: String?, on: Set<String>? = null): Map<String, View> {
        val walls = g.tiles.filter { it.spot.surface.kind == Kind.WALL }
        fun width(s: Surface) = if (walls.any { it.spot.surface == s }) (g.surfaces[s]?.w ?: 0.0) / Geometry.TW else 0.0
        var wide = max(width(Surface.FRONT), width(Surface.BACK))
        var deep = max(width(Surface.LEFT), width(Surface.RIGHT))
        if (wide <= 0.0) wide = max(deep, 1.0)
        if (deep <= 0.0) deep = wide
        class Raw(val theta: Double, val dist: Double, val across: Double, val rise: Double)
        val raw = walls.associate { t ->
            val s = t.spot.surface
            val box = g.surfaces[s]
            val sw = box?.w ?: Geometry.TW
            val sh = box?.h ?: Geometry.TH
            t.spot.unitId to Raw(angle(s), if (s == Surface.LEFT || s == Surface.RIGHT) wide / 2 else deep / 2,
                (t.onSurface.cx - sw / 2) / Geometry.TW, (sh / 2 - t.onSurface.cy) / Geometry.TW)
        }
        // The way ahead: from the middle of the room to the middle of the hero's picture.
        val h = raw[heroUnit]
        val ahead = if (h == null) 0.0 else atan2(sin(h.theta) * h.dist + cos(h.theta) * h.across, cos(h.theta) * h.dist - sin(h.theta) * h.across)
        val out = HashMap<String, View>()
        // One picture per wall for words: the one nearest the point straight ahead on the wall it goes
        // through, nearest the middle on the others; on a tie the higher, then the right-hand one (the
        // way ahead between two pictures belongs to the right one, as in TimeMachine.ahead).
        val wordsAt = walls.groupBy { it.spot.surface }.values.mapNotNull { onWall ->
            onWall.minWithOrNull(compareBy<Geometry.Tile>(
                { t -> raw.getValue(t.spot.unitId).let { r ->
                    val turn = r.theta - ahead
                    val x = if (cos(turn) > 0.5) -kotlin.math.tan(turn) * r.dist else 0.0
                    Math.round(kotlin.math.hypot(r.across - x, r.rise) * 1e6) } },
                { t -> -Math.round(raw.getValue(t.spot.unitId).rise * 1e6) },
                { t -> -Math.round(raw.getValue(t.spot.unitId).across * 1e6) },
                { t -> t.spot.unitId }))?.spot?.unitId
        }.toSet()
        val box = walls.associate { t ->
            val b = g.surfaces[t.spot.surface]
            t.spot.unitId to ((b?.w ?: Geometry.TW) / Geometry.TW to (b?.h ?: Geometry.TH) / Geometry.TW)
        }
        // The box round each wall's pictures that are on (all of them when none is: nothing to fit to).
        val onBox = walls.groupBy { it.spot.surface }.mapValues { (_, onWall) ->
            val lit = onWall.filter { on == null || it.spot.unitId in on }.ifEmpty { onWall }
            val x0 = lit.minOf { it.onSurface.x }; val x1 = lit.maxOf { it.onSurface.x + it.onSurface.w }
            val y0 = lit.minOf { it.onSurface.y }; val y1 = lit.maxOf { it.onSurface.y + it.onSurface.h }
            Geometry.Rect(x0, y0, x1 - x0, y1 - y0)
        }
        for (t in walls) {
            val u = t.spot.unitId
            val r = raw.getValue(u)
            val ob = onBox.getValue(t.spot.surface)
            out[u] = View(r.theta - ahead, r.dist, r.across, r.rise, words = u in wordsAt,
                wallW = box[u]?.first ?: 1.0, wallH = box[u]?.second ?: Geometry.TH / Geometry.TW,
                onW = ob.w / Geometry.TW, onH = ob.h / Geometry.TW,
                onAcross = (t.onSurface.cx - ob.cx) / Geometry.TW, onRise = (ob.cy - t.onSurface.cy) / Geometry.TW)
        }
        // Overhead and underfoot: as far from the eye as the walls' pictures reach up and down, at least
        // a room's usual (the pictures rarely reach the ceiling or the floor).
        val tall = walls.maxOfOrNull { (g.surfaces[it.spot.surface]?.h ?: Geometry.TH) / Geometry.TW } ?: 0.0
        for (t in g.tiles) {
            val kind = t.spot.surface.kind
            if (kind == Kind.WALL) continue
            val box = g.surfaces[t.spot.surface]
            val sw = box?.w ?: Geometry.TW
            val sh = box?.h ?: Geometry.TH
            val up = kind == Kind.CEILING
            out[t.spot.unitId] = View(-ahead, max(tall / 2, if (up) CEILING else FLOOR), (t.onSurface.cx - sw / 2) / Geometry.TW,
                (sh / 2 - t.onSurface.cy) / Geometry.TW, if (up) UP else DOWN, words = false)
        }
        return out
    }
}
