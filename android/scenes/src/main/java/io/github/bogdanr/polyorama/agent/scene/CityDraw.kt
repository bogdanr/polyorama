package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.agent.scene.gfx2d.FillBatch
import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.stereo.Chroma
import io.github.bogdanr.polyorama.core.stereo.City
import io.github.bogdanr.polyorama.core.stereo.Layers
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Prism's city at night ([City]) on one picture, for ChromaDepth glasses: the avenue in true
 * perspective from the tram, every corner coloured by how far it is ([ramp]: red near, through
 * yellow, green and cyan, to blue far, smoothly), on black. As ChromaDepth's makers ask and as the
 * owner's walls showed: dark solids with bright edges and lights ("black patterns ... to help
 * define its shape"), beads (tree crowns, lamps, lights) with a black rim, nothing white, no big
 * bright area (the lens film's copies show on them).
 *
 * In a [FillBatch], painted far to near: first the sky ([sky]); then the buildings go over it on
 * the GPU ([CityGl]); then ([street]) everything nearer than any building. From the tram in the
 * middle a ray only ever goes outwards, so the avenue's bands can be painted outermost first,
 * each sorted by distance: the pavements (the shops' light on them, people); the kerb (trees,
 * lamps, traffic lights); the road's markings; the traffic; the tram's median (rails, poles, the
 * wire).
 */
class CityDraw(private val fill: FillBatch) {
    // this picture's projection: the picture's right, up and into (Cabin.View.basis)
    private val basis = DoubleArray(9)
    private var dist = 1.0
    private var across = 0.0
    private var rise = 0.0
    private var unit = 1f
    private var cx = 0f
    private var cy = 0f
    private var ex = 0.0
    private var ey = 0.0
    private var ez = 0.0
    private var tS = 0.0
    private var left = 0f
    private var right = 0f
    private var top = 0f
    private var bottom = 0f
    private var coneX = 1.0
    private var coneY = 1.0
    private var halfWm = 1.0
    private var halfHm = 1.0
    // a level picture (the walls) sees heights from eye + d * tanLo to eye + d * tanHi at depth d
    private var level = true
    private var tanLo = -1.0
    private var tanHi = 1.0

    private fun depthAt(x: Double, z: Double) = (x - ex) * basis[6] + (z - ez) * basis[8]

    /** An upright edge from [y0] to [y1] at ([x], [z]), only the part on a level picture. */
    private fun upright(x: Double, z: Double, y0: Double, y1: Double, w: Double, k: Float, step: Double) {
        var a = y0; var c = y1
        if (level) {
            val d = depthAt(x, z)
            if (d < CLIP) return
            a = maxOf(a, ey + d * tanLo - 2); c = minOf(c, ey + d * tanHi + 2)
            if (c <= a) return
        }
        // its colour hardly changes up the short part on the picture: one piece
        edge(x, a, z, x, c, z, w, k, if (level) 1e9 else step)
    }

    /** Whether height [y] can be on a level picture somewhere between depths up to [dmax]. */
    private fun heightSeen(y: Double, dmax: Double): Boolean =
        !level || (dmax > CLIP && y - ey <= dmax * tanHi + 1 && y - ey >= dmax * tanLo - 1)
    private var light = Chroma.Light(1f, 1f, 1f)

    // the last point [proj] worked out: where, how far into the picture, its colour place
    private var px = 0f
    private var py = 0f
    private var pd = 0.0
    private var pt = 0.0

    private val qx = FloatArray(4)
    private val qy = FloatArray(4)
    private val qc = IntArray(4)
    private val at = DoubleArray(6)
    private val b = City.Building()

    // things to paint in one band, far to near: kind, three numbers, and (distance cm shl 20) or index
    private val kind = IntArray(MAX_THINGS)
    private val ia = IntArray(MAX_THINGS)
    private val ib = IntArray(MAX_THINGS)
    private val ic = IntArray(MAX_THINGS)
    private val keys = LongArray(MAX_THINGS)
    private val tall = FloatArray(MAX_THINGS)
    private var things = 0

    /** Sets this picture's projection at [tS] and draws the sky (first: the buildings go over it, [CityGl]). */
    fun sky(tS: Double, cab: Cabin.View, unit: Float, ox: Float, oy: Float, halfW: Float, halfH: Float, light: Chroma.Light) {
        System.arraycopy(cab.basis(), 0, basis, 0, 9)
        dist = cab.dist; across = cab.across; rise = cab.rise
        this.unit = unit; cx = ox; cy = oy; this.tS = tS
        left = ox - halfW; right = ox + halfW; top = oy - halfH; bottom = oy + halfH
        coneX = (abs(across) + halfW / unit) / dist
        coneY = (abs(rise) + halfH / unit) / dist
        halfWm = (halfW / unit).toDouble(); halfHm = (halfH / unit).toDouble()
        level = abs(basis[4]) > 0.995
        tanLo = (rise - halfHm) / dist; tanHi = (rise + halfHm) / dist
        if (light.red != this.light.red || light.green != this.light.green || light.blue != this.light.blue) tableUsed = 0
        this.light = light
        ex = 0.0; ey = City.EYE; ez = City.eyeZ(tS)
        stars()
    }

    /** Everything nearer than the buildings, over them, far to near (after [sky] on the same picture). */
    fun street() {
        pavements()
        kerb()
        road()
        traffic()
        median()
    }

    // ---- projection and colour

    private fun proj(x: Double, y: Double, z: Double): Boolean {
        val dx = x - ex; val dy = y - ey; val dz = z - ez
        val d = dx * basis[6] + dy * basis[7] + dz * basis[8]
        if (d < CLIP) return false
        val r = dx * basis[0] + dy * basis[1] + dz * basis[2]
        val u = dx * basis[3] + dy * basis[4] + dz * basis[5]
        px = cx + ((dist * r / d - across) * unit).toFloat()
        py = cy - ((dist * u / d - rise) * unit).toFloat()
        pd = d
        pt = City.depth2(dx * dx + dy * dy + dz * dz)
        return true
    }

    /** Whether a sphere of [rad] round a point can meet the picture's cone (no projection). */
    private fun nearView(x: Double, y: Double, z: Double, rad: Double): Boolean {
        val mx = x - ex; val my = y - ey; val mz = z - ez
        val d = mx * basis[6] + my * basis[7] + mz * basis[8]
        if (d < -rad) return false
        val r = mx * basis[0] + my * basis[1] + mz * basis[2]
        val u = mx * basis[3] + my * basis[4] + mz * basis[5]
        val dd = maxOf(d, 0.0); val slack = rad * 1.5
        return abs(r) <= dd * coneX + slack && abs(u) <= dd * coneY + slack
    }

    /** The colour of depth [t] at [k] of its light, from a table made once for each [k] in use ([k] in eighths). */
    private fun shade(t: Double, k: Float): Int {
        if (k <= 0f) return BLACK
        var slot = 0
        while (slot < tableUsed && tableK[slot] != k) slot++
        if (slot == tableUsed) {
            if (slot == TABLES) return dim(light.argb(ramp(t)), k)
            tableK[slot] = k
            val row = tables[slot]
            for (n in 0 until SHADES) row[n] = dim(light.argb(ramp(n / (SHADES - 1.0))), k)
            tableUsed++
        }
        return tables[slot][(t * (SHADES - 1) + 0.5).toInt().coerceIn(0, SHADES - 1)]
    }
    private val tables = Array(TABLES) { IntArray(SHADES) }
    private val tableK = FloatArray(TABLES)
    private var tableUsed = 0

    /** [k] to the nearest eighth, so the colour tables stay few. */
    private fun eighth(k: Double): Float = (Math.round(k * 8) / 8.0).toFloat()

    // ---- pieces

    private fun corner(n: Int, x: Double, y: Double, z: Double, k: Float): Boolean {
        if (!proj(x, y, z)) return false
        qx[n] = px; qy[n] = py; qc[n] = shade(pt, k)
        return true
    }

    private fun emit(small: Float = 0f) {
        if (qx[0] < left && qx[1] < left && qx[2] < left && qx[3] < left) return
        if (qx[0] > right && qx[1] > right && qx[2] > right && qx[3] > right) return
        if (qy[0] < top && qy[1] < top && qy[2] < top && qy[3] < top) return
        if (qy[0] > bottom && qy[1] > bottom && qy[2] > bottom && qy[3] > bottom) return
        if (small > 0f) {
            val w = maxOf(abs(qx[2] - qx[0]), abs(qx[3] - qx[1]))
            val h = maxOf(abs(qy[2] - qy[0]), abs(qy[3] - qy[1]))
            if (w < small && h < small) return
        }
        fill.next()
        fill.point(qx[0], qy[0], qc[0]); fill.point(qx[1], qy[1], qc[1])
        fill.point(qx[3], qy[3], qc[3]); fill.point(qx[2], qy[2], qc[2])
    }

    private fun wallX(x: Double, z0: Double, z1: Double, y0: Double, y1: Double, k: Float, small: Float = 0f) {
        if (corner(0, x, y1, z0, k) && corner(1, x, y0, z0, k) && corner(2, x, y0, z1, k) && corner(3, x, y1, z1, k)) emit(small)
    }

    private fun wallZ(z: Double, x0: Double, x1: Double, y0: Double, y1: Double, k: Float, small: Float = 0f) {
        if (corner(0, x0, y1, z, k) && corner(1, x0, y0, z, k) && corner(2, x1, y0, z, k) && corner(3, x1, y1, z, k)) emit(small)
    }

    /**
     * A small upright pane (a window) in one colour, fast: from ([xa], [za]) to ([xb], [zb]) along
     * the ground, [y0] to [y1] up. Only on pictures that look level (the walls).
     */
    private fun pane(xa: Double, za: Double, xb: Double, zb: Double, y0: Double, y1: Double, k: Float, small: Float) {
        val ax = xa - ex; val az = za - ez; val bx = xb - ex; val bz = zb - ez
        val da = ax * basis[6] + az * basis[8]; val db = bx * basis[6] + bz * basis[8]
        if (da < CLIP || db < CLIP) return
        val sa = dist / da; val sb = dist / db
        val pxa = cx + ((ax * basis[0] + az * basis[2]) * sa - across).toFloat() * unit
        val pxb = cx + ((bx * basis[0] + bz * basis[2]) * sb - across).toFloat() * unit
        if ((pxa < left && pxb < left) || (pxa > right && pxb > right)) return
        val ra = rise; val u0 = y0 - ey; val u1 = y1 - ey
        val a0 = cy - ((u0 * sa - ra) * unit).toFloat(); val a1 = cy - ((u1 * sa - ra) * unit).toFloat()
        val b0 = cy - ((u0 * sb - ra) * unit).toFloat(); val b1 = cy - ((u1 * sb - ra) * unit).toFloat()
        if ((a1 > bottom && b1 > bottom) || (a0 < top && b0 < top)) return
        if (abs(pxb - pxa) < small && abs(a0 - a1) < small) return
        val mx = (ax + bx) / 2; val mz = (az + bz) / 2; val my = (u0 + u1) / 2
        val c = shade(City.depth2(mx * mx + my * my + mz * mz), k)
        fill.next()
        fill.point(pxa, a1, c); fill.point(pxa, a0, c); fill.point(pxb, b1, c); fill.point(pxb, b0, c)
    }

    private fun flat(y: Double, x0: Double, x1: Double, z0: Double, z1: Double, k: Float) {
        if (corner(0, x0, y, z0, k) && corner(1, x1, y, z0, k) && corner(2, x1, y, z1, k) && corner(3, x0, y, z1, k)) emit()
    }

    /** A flat quad through four world points, in order round it. */
    private fun quad(
        x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double,
        x2: Double, y2: Double, z2: Double, x3: Double, y3: Double, z3: Double, k: Float, small: Float = 0f,
    ) {
        if (corner(0, x0, y0, z0, k) && corner(1, x1, y1, z1, k) && corner(2, x2, y2, z2, k) && corner(3, x3, y3, z3, k)) emit(small)
    }

    /** A line between two world points, [w] metres wide (at least [MIN_LINE] px), at [k] (black at 0). */
    private fun line(x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double, w: Double, k: Float, minPx: Float = MIN_LINE) {
        if (!proj(x1, y1, z1)) return
        val ax = px; val ay = py; val ad = pd; val ac = shade(pt, k)
        if (!proj(x2, y2, z2)) return
        val bx = px; val by = py; val bc = shade(pt, k)
        val half = maxOf((w * dist / ((ad + pd) / 2) * unit / 2).toFloat(), minPx / 2)
        var dx = bx - ax; var dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        if (len < 0.01f) { dx = 0f; dy = 1f } else { dx /= len; dy /= len }
        val nx = -dy * half; val ny = dx * half
        val sx = dx * half * 0.5f; val sy = dy * half * 0.5f
        qx[0] = ax + nx - sx; qy[0] = ay + ny - sy; qc[0] = ac
        qx[1] = ax - nx - sx; qy[1] = ay - ny - sy; qc[1] = ac
        qx[2] = bx - nx + sx; qy[2] = by - ny + sy; qc[2] = bc
        qx[3] = bx + nx + sx; qy[3] = by + ny + sy; qc[3] = bc
        emit()
    }

    /** [line] in pieces of at most [step] metres, so a long edge's colour follows its depth. */
    private fun edge(x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double, w: Double, k: Float, step: Double) {
        val len = sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1) + (z2 - z1) * (z2 - z1))
        val n = maxOf(1, ceil(len / step).toInt())
        for (i in 0 until n) {
            val a = i.toDouble() / n; val c = (i + 1.0) / n
            line(x1 + (x2 - x1) * a, y1 + (y2 - y1) * a, z1 + (z2 - z1) * a,
                x1 + (x2 - x1) * c, y1 + (y2 - y1) * c, z1 + (z2 - z1) * c, w, k)
        }
    }

    /** A round light of [r] metres (at least [minPx] across), a black rim round it when [rim]. */
    private fun dot(x: Double, y: Double, z: Double, r: Double, k: Float, rim: Boolean = false, minPx: Float = MIN_DOT) {
        if (!proj(x, y, z)) return
        var rr = maxOf((r * dist / pd * unit).toFloat(), minPx / 2)
        if (!onPicture(px, py, rr + 2)) return
        val c = shade(pt, k)
        if (rim) { disc(px, py, rr + maxOf(1.2f, rr * 0.25f), BLACK) }
        disc(px, py, rr, c)
    }

    private fun disc(x: Float, y: Float, rr: Float, c: Int) {
        fill.next()
        if (rr < ROUND_PX) {
            fill.point(x - rr, y - rr, c); fill.point(x - rr, y + rr, c)
            fill.point(x + rr, y - rr, c); fill.point(x + rr, y + rr, c)
            return
        }
        // the polygon as one strip, zig-zag across it: as many sides as it needs to look round
        val sides = if (rr < 10f) 8 else if (rr < 40f) 16 else DOT_SIDES
        val st = DOT_SIDES / sides
        fill.point(x + rr * COS[0], y + rr * SIN[0], c)
        var a = 1; var bb = sides - 1
        while (a <= bb) {
            fill.point(x + rr * COS[a * st], y + rr * SIN[a * st], c)
            if (a != bb) fill.point(x + rr * COS[bb * st], y + rr * SIN[bb * st], c)
            a++; bb--
        }
    }

    private fun onPicture(x: Float, y: Float, r: Float) = x + r >= left && x - r <= right && y + r >= top && y - r <= bottom

    /** How tall, design px, something [h] metres tall is at distance [d] into the picture. */
    private fun px(h: Double, d: Double): Float = (h * dist / maxOf(d, CLIP) * unit).toFloat()

    // ---- sorting

    private fun begin() { things = 0 }
    private fun add(k: Int, a: Int, bb: Int, c: Int, d: Double) {
        if (things >= MAX_THINGS) return
        kind[things] = k; ia[things] = a; ib[things] = bb; ic[things] = c
        keys[things] = ((d * 100).toLong().coerceAtLeast(0) shl 20) or things.toLong()
        things++
    }
    /** Calls [paint] for every thing added since [begin], far to near. */
    private inline fun farToNear(paint: (Int) -> Unit) {
        java.util.Arrays.sort(keys, 0, things)
        for (q in things - 1 downTo 0) paint((keys[q] and 0xFFFFF).toInt())
    }
    private fun along(z: Double) = z - ez
    private fun distTo(x: Double, z: Double) = sqrt(x * x + (z - ez) * (z - ez))

    // ---- the sky

    private fun stars() {
        for (i in 0 until STARS) {
            val az = 2 * Math.PI * Layers.hash(i, 71)
            val el = 0.05 + 0.5 * Layers.hash(i, 72) * Layers.hash(i, 73)
            val r = 4000.0
            val x = r * cos(el) * sin(az); val y = City.EYE + r * sin(el); val z = ez + r * cos(el) * cos(az)
            val tw = 0.55 + 0.45 * sin(tS * (0.7 + Layers.hash(i, 74)) + 6 * Layers.hash(i, 75))
            dot(x, y, z, 0.0, eighth(0.25 + 0.5 * Layers.hash(i, 76) * tw), minPx = 2.4f)
        }
    }

    // ---- the pavements: the shops' light on them, people

    private fun pavements() {
        begin()
        val za = ez - 160.0; val zb = ez + 160.0
        for (side in SIDES) {
            for (w in 0 until City.WALKS) {
                for (n in City.personFirst(side, w, tS, za)..City.personLast(side, w, tS, zb)) {
                    City.person(side, w, n, tS, at)
                    if (!nearView(at[0], 1.0, at[1], 1.5)) continue
                    add(PERSON, side, w, n, distTo(at[0], at[1]))
                }
            }
        }
        // the light of the shops on the pavement, a faint pool before each block
        for (side in SIDES) for (blk in floor(za / City.CELL).toInt()..floor(zb / City.CELL).toInt()) {
            val z0 = City.blockStart(blk); val z1 = City.blockEnd(blk)
            if (!nearView(side * (City.FRONT - 1.5), 0.0, (z0 + z1) / 2, (z1 - z0) / 2 + 2)) continue
            var z = z0
            while (z < z1 - 1e-6) {
                val ze = minOf(z1, z + maxOf(4.0, abs(z - ez) * 0.15))
                if (side > 0) flat(0.01, City.FRONT - 3.2, City.FRONT, z, ze, SPILL) else flat(0.01, -City.FRONT, -City.FRONT + 3.2, z, ze, SPILL)
                z = ze
            }
        }
        farToNear { i ->
            City.person(ia[i], ib[i], ic[i], tS, at); person(at[0], at[1], at[2], at[3], at[4], at[5])
        }
    }

    /**
     * A walking person: legs, a body, arms and a head, black round them first (the makers'
     * outline); some carry a bag or walk a dog, some talk on the phone. Far away, a short stroke.
     */
    private fun person(x: Double, z: Double, way: Double, phase: Double, height: Double, look: Double) {
        val d = distTo(x, z)
        val k0 = eighth(PERSON_K * (0.75 + 0.25 * look))
        val tallPx = px(height, d)
        if (tallPx < 7f) { line(x, 0.2, z, x, height, z, 0.45, k0, 1.5f); return }
        if (tallPx < 45f) {
            // far: a body and a head, outlined
            line(x, 0.0, z, x, 1.42 * height / 1.75, z, 0.38, 0f, 1.5f)
            line(x, 0.05, z, x, 1.4 * height / 1.75, z, 0.26, k0, 1.4f)
            dot(x, 1.62 * height / 1.75, z, 0.14, k0, minPx = 2f)
            return
        }
        val k = height / 1.75
        val swing = 0.3 * sin(phase) * way
        val hip = 0.93 * k; val shoulder = 1.42 * k; val head = 1.62 * k
        val bob = 0.03 * abs(sin(phase))
        val wide = 0.11 + 0.05 * look         // the body's half width
        val phone = look > 0.85
        val bag = look in 0.2..0.35
        for (pass in 0..1) {
            val o = if (pass == 0) OUTLINE else 0.0
            val c = if (pass == 0) 0f else k0
            val lw = LIMB + o
            // legs
            line(x, 0.0, z + swing, x, hip + bob, z, lw, c, 1.4f)
            line(x, 0.0, z - swing, x, hip + bob, z, lw, c, 1.4f)
            // the body: a block from hip to shoulder, a coat for some
            line(x, hip + bob - (if (look < 0.5) 0.25 else 0.0), z, x, shoulder + bob, z, 2 * wide + o, c, 1.8f)
            // arms
            if (phone) {
                line(x, shoulder + bob, z, x, shoulder - 0.25 + bob, z + 0.12 * way, lw, c, 1.4f)
                line(x, shoulder - 0.25 + bob, z + 0.12 * way, x, head + bob, z + 0.1 * way, lw, c, 1.4f)
            } else line(x, shoulder + bob, z, x, hip - 0.1 + bob, z - swing * 0.8, lw, c, 1.4f)
            line(x, shoulder + bob, z, x, hip - 0.1 + bob, z + swing * 0.8, lw, c, 1.4f)
            if (bag) line(x, hip - 0.1 + bob, z + swing * 0.8, x, hip - 0.45 + bob, z + swing * 0.8, 0.22 + o, c, 1.5f)
            dot(x, head + bob, z, if (pass == 0) 0.13 + o / 2 else 0.13, c, minPx = 2f)
        }
        if (phone) dot(x, head + bob - 0.02, z + 0.12 * way, 0.05, 1f, minPx = 1.5f)
    }

    // ---- the kerb: trees, lamps, traffic lights, far to near

    private fun kerb() {
        begin()
        for (side in SIDES) {
            for (m in ceil((ez - 220) / City.TREE_GAP).toInt()..floor((ez + 220) / City.TREE_GAP).toInt()) {
                val z = m * City.TREE_GAP + (if (side > 0) 0.0 else City.TREE_GAP / 2)
                if (City.inCross(z) || City.inCross(z - 2) || City.inCross(z + 2)) continue
                if (nearView(side * City.TREE_U, 4.0, z, 4.0)) add(TREE, side, m, 0, distTo(side * City.TREE_U, z))
            }
            for (m in ceil((ez - 330) / City.LAMP).toInt()..floor((ez + 330) / City.LAMP).toInt()) {
                val z = m * City.LAMP + (if (side > 0) 0.0 else City.LAMP / 2)
                if (City.inCross(z)) continue
                if (nearView(side * City.LAMP_U, 4.0, z, 5.0)) add(LAMP, side, m, 0, distTo(side * City.LAMP_U, z))
            }
            for (blk in floor((ez - 330) / City.CELL).toInt()..floor((ez + 330) / City.CELL).toInt()) for (end in 0..1) {
                val z = if (end == 0) City.blockEnd(blk) + 0.5 else City.blockStart(blk + 1) - 0.5
                val u = City.ROAD + 0.6
                if (nearView(side * u, 3.0, z, 4.0)) add(SIGNAL, side, blk, end, distTo(side * u, z))
            }
        }
        farToNear { i ->
            val side = ia[i]
            when (kind[i]) {
                TREE -> tree(side * City.TREE_U, ib[i] * City.TREE_GAP + (if (side > 0) 0.0 else City.TREE_GAP / 2), side * 1000 + ib[i])
                LAMP -> lamp(side * City.LAMP_U, ib[i] * City.LAMP + (if (side > 0) 0.0 else City.LAMP / 2), -side.toDouble(), 0.0)
                else -> signal(side, ib[i], ic[i])
            }
        }
    }

    /** A street lamp at ([x], [z]): its pole, its arm out over ([ax], [az]), a halo and its light with a black rim. */
    private fun lamp(x: Double, z: Double, ax: Double, az: Double) {
        val hx = x + ax * 2.2; val hz = z + az * 2.2
        line(x, 0.0, z, x, City.LAMP_Y, z, 0.2, POLE)
        line(x, City.LAMP_Y, z, hx, City.LAMP_Y + 0.25, hz, 0.14, POLE)
                dot(hx, City.LAMP_Y, hz, 0.4, 1f, rim = true)
    }

    /** A traffic light on the corner of a cross street: a pole and three lights, the one on bright. */
    private fun signal(side: Int, blk: Int, end: Int) {
        val z = if (end == 0) City.blockEnd(blk) + 0.5 else City.blockStart(blk + 1) - 0.5
        val x = side * (City.ROAD + 0.6)
        line(x, 0.0, z, x, 4.4, z, 0.16, POLE)
        val on = City.signal(blk * 2 + end + (if (side > 0) 0 else 7), tS)
        wallZ(z, x - 0.3, x + 0.3, 3.0, 4.4, 0f, 3f)
        for (l in 0..2) dot(x, 4.15 - 0.45 * l, z, 0.17, if (l == on) 1f else 0.125f, rim = l == on, minPx = 2f)
    }

    /** A tree: a dark trunk and a crown of beads, each with a black rim, swaying a little. */
    private fun tree(x: Double, z: Double, seed: Int) {
        val size = 0.85 + 0.35 * Layers.hash(seed, 81)
        line(x, 0.0, z, x, 3.2 * size, z, 0.3, TRUNK)
        val sway = 0.12 * sin(tS * 0.9 + seed)
        val beads = if (px(1.0, distTo(x, z)) < 12f) 4 else CROWN
        for (n in 0 until beads) {
            val a = 2 * Math.PI * n / beads + 3 * Layers.hash(seed, n)
            val rr = 1.5 * size * (0.3 + 0.7 * Layers.hash(seed, n + 20))
            val y = (3.4 + 2.2 * Layers.hash(seed, n + 40)) * size
            dot(x + rr * cos(a) + sway, y, z + rr * sin(a), (0.38 + 0.2 * Layers.hash(seed, n + 60)) * size, CROWN_K, rim = true)
        }
    }

    // ---- the road: markings, then the traffic

    private fun road() {
        val za = ez - 320.0; val zb = ez + 320.0
        for (side in SIDES) {
            // the kerbs: bright lines along the median and the pavement, in pieces
            for (u in doubleArrayOf(City.MEDIAN, City.ROAD)) {
                var z = za
                while (z < zb) {
                    val ze = z + maxOf(3.0, abs(z - ez) * 0.12)
                    if (!City.inCross(z) && !City.inCross(ze)) {
                        ground(side * u, z, ze, 0.25, KERB)
                        // the kerb's face, a step up
                        if (nearView(side * u, 0.1, (z + ze) / 2, (ze - z) / 2 + 1)) wallX(side * u, z, ze, 0.0, 0.15, KERB_FACE)
                    }
                    z = ze
                }
            }
            // lane lines: dashes
            for (l in 1 until City.LANES) {
                val u = City.laneU(l) - 1.725
                var z = floor(za / 9.0) * 9.0
                while (z < zb) { if (!City.inCross(z)) ground(side * u, z, z + 3.0, 0.15, MARK); z += 9.0 }
            }
        }
        // zebra crossings over the road at every cross street, both sides, and the stop lines
        for (blk in floor(za / City.CELL).toInt()..floor(zb / City.CELL).toInt()) {
            val zc = (blk + 1) * City.CELL
            for (side in SIDES) {
                var u = City.MEDIAN + 0.4
                while (u < City.ROAD - 0.6) {
                    ground(side * (u + 0.3), zc - City.CROSS / 2 + 0.8, zc - City.CROSS / 2 + 3.8, 0.6, ZEBRA)
                    u += 1.2
                }
                flatX(side * City.MEDIAN, side * City.ROAD, zc - City.CROSS / 2 - 0.4, 0.3, MARK)
            }
        }
    }

    /** A strip on the ground along z, [w] wide round [x]. */
    private fun ground(x: Double, z0: Double, z1: Double, w: Double, k: Float) {
        if (!nearView(x, 0.0, (z0 + z1) / 2, (z1 - z0) / 2 + 1)) return
        flat(0.02, x - w / 2, x + w / 2, z0, z1, k)
    }

    /** A strip on the ground across the road, from [xa] to [xb], [w] deep at [z]. */
    private fun flatX(xa: Double, xb: Double, z: Double, w: Double, k: Float) {
        if (!nearView((xa + xb) / 2, 0.0, z, abs(xb - xa) / 2 + 1)) return
        flat(0.02, minOf(xa, xb), maxOf(xa, xb), z, z + w, k)
    }

    private fun traffic() {
        begin()
        val za = ez - 300.0; val zb = ez + 300.0
        for (side in SIDES) for (l in 0 until City.LANES) {
            for (n in City.carFirst(side, l, tS, za)..City.carLast(side, l, tS, zb)) {
                City.car(side, l, n, tS, at)
                val x = side * City.laneU(l)
                // its headlights' light on the road ahead of it goes first: the road is under everything
                if (!nearView(x, 1.5, at[0] + at[1] / 2, at[1])) continue
                add(CAR, side, l, n, distTo(x, at[0] + at[1] / 2))
            }
        }
        farToNear { i ->
            City.car(ia[i], ib[i], ic[i], tS, at)
            car(ia[i] * City.laneU(ib[i]), at[0], ia[i].toDouble(), at[1], at[2].toInt(), at[3])
        }
    }

    /** The headlights' pool on the road ahead of a car, widening and fading. */
    private fun beam(x: Double, z0: Double, dir: Double, len: Double) {
        val f = if (dir > 0) z0 + len else z0
        if (distTo(x, f) > 120) return
        val n = 4
        for (i in 0 until n) {
            val a = 1.0 + 3.2 * i; val c = a + 3.2
            val wa = 0.8 + 0.12 * a; val wc = 0.8 + 0.12 * c
            val k = eighth(BEAM * (1 - i / n.toDouble()))
            quad(x - wa, 0.015, f + dir * a, x + wa, 0.015, f + dir * a, x + wc, 0.015, f + dir * c, x - wc, 0.015, f + dir * c, k)
        }
    }

    /**
     * A car, a van or a bus. A car: a body with a black line along its waist, a cabin with sloping
     * screens (glass dark, its frames lit), wheels, headlights with black rims and tail lights. A
     * bus: lit windows with people in them, its route's sign lit.
     */
    private fun car(x: Double, z0: Double, dir: Double, len: Double, type: Int, look: Double) {
        val z1 = z0 + len
        val d = distTo(x, (z0 + z1) / 2)
        val front = if (dir > 0) z1 else z0
        val back = if (dir > 0) z0 else z1
        val seesFront = (front - ez) * dir < 0
        val seesBack = (back - ez) * dir > 0
        fun pos(f: Double) = back + dir * len * f
        if (d > 170) {
            // far away only its lights
            if (seesFront) { dot(x - 0.6, 0.7, front, 0.3, 1f) ; dot(x + 0.6, 0.7, front, 0.3, 1f) }
            if (seesBack) { dot(x - 0.65, 0.85, back, 0.25, TAIL); dot(x + 0.65, 0.85, back, 0.25, TAIL) }
            return
        }
        // dark bodies with bright outlines (the makers: dark solids, bright edges; a near car's
        // big bright side showed the film's copies)
        val body = eighth(BODY * (0.7 + 0.3 * look))
        val edgeK = eighth(OUTLINE_K)
        val xs = if (x > 0) -1.0 else 1.0       // towards the middle, where the eye is
        when (type) {
            2 -> {
                val hw = 1.25
                box(x - hw, x + hw, 0.35, 3.1, z0, z1, body, body, eighth(BODY * 0.8))
                val sx = x + xs * hw
                outline(x, hw, 0.35, 3.1, z0, z1, xs, seesFront || seesBack, if (seesFront) front else back, edgeK)
                // a band of lit windows, a few people in them
                var f = 0.12
                var n = 0
                while (f < 0.92) {
                    val fa = f; val fb = f + 1.6 / len
                    wallX(sx + xs * 0.02, minOf(pos(fa), pos(fb)), maxOf(pos(fa), pos(fb)), 1.4, 2.6, BUS_WINDOW, 1f)
                    if (Layers.hash((look * 1e4).toInt() + n, 91) < 0.5) dot(sx + xs * 0.04, 2.15, pos(fa + 0.8 / len), 0.2, 0f)
                    f += 1.9 / len; n++
                }
                if (seesFront) wallZ(front + dir * 0.02, x - 0.9, x + 0.9, 2.65, 3.0, 1f, 1f)
                line(sx + xs * 0.03, 1.2, z0 + 0.3, sx + xs * 0.03, 1.2, z1 - 0.3, 0.1, 0f, 1f)
            }
            1 -> {
                val hw = 0.98
                box(x - hw, x + hw, 0.35, 2.3, z0, z1, body, body, eighth(BODY * 0.8))
                val sx = x + xs * hw
                outline(x, hw, 0.35, 2.3, z0, z1, xs, seesFront || seesBack, if (seesFront) front else back, edgeK)
                // the cab's window at the front
                wallX(sx + xs * 0.02, minOf(pos(0.78), pos(0.95)), maxOf(pos(0.78), pos(0.95)), 1.3, 2.05, GLASS)
                line(sx + xs * 0.03, 1.2, z0 + 0.3, sx + xs * 0.03, 1.2, z1 - 0.3, 0.08, 0f, 1f)
            }
            else -> {
                val hw = 0.88
                box(x - hw, x + hw, 0.3, 0.92, z0, z1, body, body, eighth(BODY * 0.8))
                outline(x, hw, 0.3, 0.92, z0, z1, xs, seesFront || seesBack, if (seesFront) front else back, edgeK)
                // the cabin: sloping back and front screens over the body
                val ya = 0.92; val yb = 1.42
                val wb = hw - 0.08; val wt = hw - 0.24
                val ca = pos(0.2); val cb = pos(0.34); val cc = pos(0.62); val cd = pos(0.78)
                val sx = x + xs * wb; val tx = x + xs * wt
                if (seesBack) quad(x - wb, ya, ca, x + wb, ya, ca, x + wt, yb, cb, x - wt, yb, cb, GLASS)
                if (seesFront) quad(x - wb, ya, cd, x + wb, ya, cd, x + wt, yb, cc, x - wt, yb, cc, GLASS)
                // the side windows, the pillar between them
                quad(sx, ya, ca, tx, yb, cb, tx, yb, cc, sx, ya, cd, GLASS)
                val mid = (cb + cc) / 2
                line(sx, ya, mid, tx, yb, mid, 0.1, body, 1f)
                // the roof, its edges lit
                quad(x - wt, yb, cb, x + wt, yb, cb, x + wt, yb, cc, x - wt, yb, cc, eighth(BODY * 0.9))
                line(tx, yb, cb, tx, yb, cc, 0.06, edgeK, 1.2f)
                line(sx, ya, ca, tx, yb, cb, 0.06, edgeK, 1.2f)
                line(sx, ya, cd, tx, yb, cc, 0.06, edgeK, 1.2f)
                // a black line along its waist
                line(x + xs * (hw + 0.01), 0.62, z0 + 0.15, x + xs * (hw + 0.01), 0.62, z1 - 0.15, 0.05, 0f, 1f)
            }
        }
        // wheels: black discs with a dim hub on the side turned to the eye
        val wx = x + xs * (if (type == 2) 1.27 else if (type == 1) 1.0 else 0.9)
        val r = if (type == 2) 0.5 else 0.34
        for (f in doubleArrayOf(0.17, 0.83)) {
            dot(wx, r, pos(f), r, 0f)
            dot(wx + xs * 0.01, r, pos(f), r * 0.4, HUB)
        }
        if (seesFront) {
            val y = if (type == 2) 0.75 else 0.68
            dot(x - 0.62, y, front + dir * 0.02, 0.17, 1f, rim = true); dot(x + 0.62, y, front + dir * 0.02, 0.17, 1f, rim = true)
        }
        if (seesBack) {
            val y = if (type == 0) 0.8 else 1.0
            wallZ(back - dir * 0.02, x - 0.85, x - 0.5, y - 0.1, y + 0.12, TAIL, 1.5f)
            wallZ(back - dir * 0.02, x + 0.5, x + 0.85, y - 0.1, y + 0.12, TAIL, 1.5f)
        }
    }

    /** The outline of a vehicle's box: its side towards the eye, and the end it shows. */
    private fun outline(x: Double, hw: Double, y0: Double, y1: Double, z0: Double, z1: Double, xs: Double, end: Boolean, ze: Double, k: Float) {
        val sx = x + xs * (hw + 0.01)
        line(sx, y1, z0, sx, y1, z1, 0.06, k, 1.2f)
        line(sx, y0, z0, sx, y0, z1, 0.06, k, 1.2f)
        line(sx, y0, z0, sx, y1, z0, 0.06, k, 1.2f)
        line(sx, y0, z1, sx, y1, z1, 0.06, k, 1.2f)
        if (end) {
            line(x - hw, y1, ze, x + hw, y1, ze, 0.06, k, 1.2f)
            line(x - hw, y0, ze, x + hw, y0, ze, 0.06, k, 1.2f)
            line(x - xs * hw, y0, ze, x - xs * hw, y1, ze, 0.06, k, 1.2f)
        }
    }

    /** A box's faces that turn to the eye. */
    private fun box(x0: Double, x1: Double, y0: Double, y1: Double, z0: Double, z1: Double, top: Float, side: Float, end: Float) {
        if (ez < z0) wallZ(z0, x0, x1, y0, y1, end)
        if (ez > z1) wallZ(z1, x0, x1, y0, y1, end)
        if (ex < x0) wallX(x0, z0, z1, y0, y1, side)
        if (ex > x1) wallX(x1, z0, z1, y0, y1, side)
        if (ey > y1) flat(y1, x0, x1, z0, z1, top)
    }

    // ---- the tram's median: rails, the wire's poles, the wire

    private fun median() {
        val za = ez - 260.0; val zb = ez + 260.0
        // rails
        for (r in doubleArrayOf(-0.72, 0.72)) {
            var z = za
            while (z < zb) {
                val ze = z + maxOf(2.0, abs(z - ez) * 0.1)
                ground(r, z, ze, 0.1, RAIL)
                z = ze
            }
        }
        // poles both sides and the span between them, far to near on each side of the eye
        begin()
        for (m in ceil(za / City.WIRE_GAP).toInt()..floor(zb / City.WIRE_GAP).toInt()) {
            val z = m * City.WIRE_GAP
            if (nearView(0.0, 4.0, z, 4.0)) add(POLE_K, m, 0, 0, abs(z - ez))
        }
        farToNear { i ->
            val z = ia[i] * City.WIRE_GAP
            for (s in SIDES) {
                val x = s * (City.MEDIAN - 0.6)
                line(x, 0.0, z, x, City.WIRE_Y + 0.6, z, 0.2, POLE)
                dot(x, City.WIRE_Y + 0.6, z, 0.12, 1f, minPx = 2f)
            }
            line(-(City.MEDIAN - 0.6), City.WIRE_Y + 0.4, z, City.MEDIAN - 0.6, City.WIRE_Y + 0.4, z, 0.04, WIRE, 1.2f)
        }
        // the wire over the track, near red to far blue: the clearest of the lines into the distance
        for (way in intArrayOf(1, -1)) {
            var f = 260.0
            while (f > 1.0) {
                val fe = maxOf(1.0, f - maxOf(2.0, f * 0.08))
                line(0.0, City.WIRE_Y, ez + way * f, 0.0, City.WIRE_Y, ez + way * fe, 0.03, WIRE, 1.5f)
                f = fe
            }
        }
    }

    companion object {
        /** Points the city may need in one frame. */
        const val POINTS = 200_000
        private const val MAX_THINGS = 4000

        private const val CLIP = 0.5
        private val SIDES = intArrayOf(1, -1)
        private const val TABLES = 24
        private const val SHADES = 256
        private const val STARS = 180

        private const val BUILDING = 0
        private const val CROSS_LAMP = 1
        private const val PERSON = 2
        private const val LAMP = 3
        private const val SIGNAL = 4
        private const val CAR = 5
        private const val TREE = 6
        private const val POLE_K = 7

        /** A building shorter than this on the picture is drawn simply; its windows come in over [FADE_PX] more. */
        private const val SMALL_PX = 26f
        private const val FADE_PX = 40f
        private const val CROWN = 9
        /** Blocks whose front row may hide something; windows smaller than [MIN_WINDOW_PX] are left out. */
        private const val FRONT_BLOCKS = 20
        private const val MIN_WINDOW_PX = 2.2f
        private const val MIN_COL_PX = 3.5
        /** The shops: the ground floor's height, a shop's width. */
        private const val SHOP_TOP = 4.0
        private const val SHOP_W = 5.2
        private const val SHOP_SEE = 160.0

        // how much of its colour's light each part gets, in eighths: solids dark, outlines and
        // lights bright (big bright areas show the lens film's copies)
        private const val FACE = 0.1875f
        private const val ROOF_EDGE = 1f
        private const val SIDE_EDGE = 0.75f
        private const val SPIRE = 0.75f
        private const val FIN = 0.375
        private const val LEDGE = 0.5
        private const val CROWN_LIGHT = 0.875
        private const val WINDOW = 1.0
        private const val SHOP = 0.875
        private const val SIGN = 1.0
        private const val NEON = 1.0
        private const val AWNING = 0.75
        private const val SPILL = 0.125f
        private const val PERSON_K = 1.0
        private const val POLE = 0.375f
        private const val WIRE = 0.75f
        private const val HALO = 0.25f
        private const val MARK = 0.5f
        private const val KERB = 0.625f
        private const val KERB_FACE = 0.375f
        private const val ZEBRA = 0.625f
        private const val RAIL = 0.625f
        private const val BODY = 0.25
        private const val OUTLINE_K = 0.875
        private const val GLASS = 0.125f
        private const val BUS_WINDOW = 0.875f
        private const val BEAM = 0.125
        private const val HUB = 0.375f
        private const val TAIL = 0.875f
        private const val TRUNK = 0.25f
        private const val CROWN_K = 0.875f
        private const val EDGE_W = 0.3
        private const val LIMB = 0.1
        private const val OUTLINE = 0.09
        private const val WIN_H = 1.8
        private const val BLACK = 0xFF000000.toInt()

        private const val MIN_LINE = 2f
        private const val MIN_DOT = 2.6f
        private const val ROUND_PX = 3.5f
        private const val DOT_SIDES = 32

        private val COS = FloatArray(DOT_SIDES + 1) { cos(2 * Math.PI * it / DOT_SIDES).toFloat() }
        private val SIN = FloatArray(DOT_SIDES + 1) { sin(2 * Math.PI * it / DOT_SIDES).toFloat() }

        private fun smooth(x: Double): Double { val c = x.coerceIn(0.0, 1.0); return c * c * (3 - 2 * c) }

        /** The five pure colours far to near, and where each sits on the ramp (as [PrismDraw.PLACES]). */
        private val STEPS = PrismDraw.STEPS
        private val PLACES = PrismDraw.PLACES

        /**
         * The colour of depth [t] (0 far .. 1 near), blended smoothly between the five pure ones
         * (the makers: "smoothly blending from one color to another across the surface"; red never
         * meets blue, as their order goes through yellow, green and cyan).
         */
        fun ramp(t: Double): Int {
            val x = t.coerceIn(0.0, 1.0)
            var k = 0
            while (k < PLACES.size - 2 && x > PLACES[k + 1]) k++
            val f = ((x - PLACES[k]) / (PLACES[k + 1] - PLACES[k])).coerceIn(0.0, 1.0)
            val c0 = STEPS[k]; val c1 = STEPS[k + 1]
            fun ch(sh: Int) = Math.round(((c0 shr sh) and 0xFF) * (1 - f) + ((c1 shr sh) and 0xFF) * f).toInt()
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        fun dim(argb: Int, k: Float): Int =
            (argb and 0xFF000000.toInt()) or (Math.round(((argb shr 16) and 0xFF) * k) shl 16) or
                (Math.round(((argb shr 8) and 0xFF) * k) shl 8) or Math.round((argb and 0xFF) * k)
    }
}
