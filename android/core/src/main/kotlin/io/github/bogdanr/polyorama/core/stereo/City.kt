package io.github.bogdanr.polyorama.core.stereo

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin

/**
 * Prism's city at night for ChromaDepth glasses: a ride down a busy avenue at night, at a seated
 * passenger's eye height on a tram line down its middle. Metres; z = along the avenue (the way
 * ahead), x = across it (+ = right), y = up. Each side, from the middle out: the tram's median with
 * its wire poles, three lanes of traffic (right: going ahead, left: coming), the kerb with trees and
 * lamps, a pavement with people, the front row of buildings with lit shops and neon signs, and the
 * city behind, towers rising over it. Cross streets every [CELL].
 *
 * Why it is made like this (plan 3d-glasses v1, 2026-12-04): the owner's room shows a thin band
 * round the eye's level (front ±15° up and down over 112° across, the sides ±11°). From above the
 * city showed no streets, cars or people ("Where are the cars? Where are the tick people"); from a
 * tram five metres up behind a park the trees hid the street and everything was small. At eye
 * height every layer stands in the band, big, at its own distance and so in its own colour: the
 * passing cars red and orange, people and shops yellow, the street ahead and the towers through
 * the cross streets green to blue (colour by distance: ChromaDepth's makers' rule and our
 * learnings).
 */
object City {
    const val EYE = 1.7
    const val SPEED = 6.0
    /** Distances from the middle: the median's kerb, the road's far kerb, the buildings' fronts. */
    const val MEDIAN = 2.6
    const val ROAD = 13.0
    const val FRONT = 19.5
    /** A cross street every [CELL] metres along, [CROSS] wide. */
    const val CELL = 70.0
    const val CROSS = 14.0
    /** Behind the front row: rows of lots [LOT_DEEP] deep with streets [BACK_STREET] wide between. */
    const val LOT_DEEP = 24.0
    const val BACK_STREET = 12.0
    /** Colour by distance: red at [NEAR], blue at [FAR] (by the logarithm: equal ratios, equal steps). */
    const val NEAR = 3.5
    const val FAR = 420.0
    const val SEE = 460.0

    fun eyeZ(tS: Double) = SPEED * tS

    /** The colour place 0 (far, blue) .. 1 (near, red) of a point whose distance squared is [d2]. */
    fun depth2(d2: Double): Double {
        if (d2 <= NEAR * NEAR) return 1.0
        val v = 1 - 0.5 * fastLn(d2 / (NEAR * NEAR)) * INV_SPAN
        return if (v < 0) 0.0 else v
    }

    /** ln([x]) for x > 0 to about 1e-4 (the colour has 256 steps), several times faster than [ln] on the units. */
    fun fastLn(x: Double): Double {
        val bits = java.lang.Double.doubleToRawLongBits(x)
        val e = ((bits ushr 52) and 0x7ff).toInt() - 1023
        val m = java.lang.Double.longBitsToDouble((bits and 0xFFFFFFFFFFFFFL) or 0x3FF0000000000000L)
        val t = (m - 1) / (m + 1); val t2 = t * t
        return e * LN2 + 2 * t * (1 + t2 * (1.0 / 3 + t2 * (0.2 + t2 / 7)))
    }
    private val LN2 = ln(2.0)
    private val INV_SPAN = 1 / ln(FAR / NEAR)

    fun blockStart(b: Int) = b * CELL + CROSS / 2
    fun blockEnd(b: Int) = (b + 1) * CELL - CROSS / 2

    // ---- buildings

    /** A building: up to three boxes stacked (listed top first), an optional spire, its style and seed. */
    class Building {
        var tiers = 0
        val x0 = DoubleArray(3); val x1 = DoubleArray(3)
        val z0 = DoubleArray(3); val z1 = DoubleArray(3)
        val y0 = DoubleArray(3); val y1 = DoubleArray(3)
        /** The spire's top (0: none); it stands on the top tier's middle. */
        var spire = 0.0
        /** 0 = flats (a grid of windows), 1 = offices (glass: fins and wide lit bays). */
        var style = 0
        var seed = 0
        /** In the front row: shops along the boulevard. */
        var front = false
        val height get() = if (tiers == 0) 0.0 else y1[0]

        internal fun tier(i: Int, ax: Double, bx: Double, az: Double, bz: Double, ay: Double, by: Double) {
            x0[i] = ax; x1[i] = bx; z0[i] = az; z1[i] = bz; y0[i] = ay; y1[i] = by
        }
    }

    /** How many lots a row of a block has along the boulevard. */
    const val LOTS_ALONG = 2
    /** How many rows of buildings each side. */
    const val ROWS = 7

    /** Where row [row]'s lots start and end, out from the middle. */
    fun rowU0(row: Int) = FRONT + row * (LOT_DEEP + BACK_STREET)

    /**
     * The building on side [side] (+1 right), row [row] (0 = the front row), block [block], lot
     * [k] along it (0 until [LOTS_ALONG]) into [b]; tiers listed top first. Empty lots: 0 tiers.
     */
    fun building(side: Int, row: Int, block: Int, k: Int, b: Building) {
        val seed = ((block * 16 + row) * 4 + k) * 2 + (if (side > 0) 0 else 1)
        b.seed = seed; b.front = row == 0; b.spire = 0.0; b.tiers = 0
        val u0 = rowU0(row)
        val u1 = u0 + LOT_DEEP
        val along = (CELL - CROSS) / LOTS_ALONG
        val za = blockStart(block) + k * along + 1.0
        val zb = za + along - 2.0
        val xa = if (side > 0) u0 else -u1
        val xb = if (side > 0) u1 else -u0
        val h = Layers.hash(seed, 1)
        val kind = Layers.hash(seed, 2)
        if (row > 0 && h < 0.08) return
        if (row == 0) {
            // the front row: flats over shops, some stepped back at the top
            val top = 12.0 + 30.0 * h
            b.style = 0
            if (kind < 0.35) {
                b.tiers = 2
                b.tier(0, xa + 2.5, xb - 2.5, za + 2.5, zb - 2.5, top * 0.75, top + 6)
                b.tier(1, xa, xb, za, zb, 0.0, top * 0.75)
            } else {
                b.tiers = 1
                b.tier(0, xa, xb, za, zb, 0.0, top)
            }
            return
        }
        // behind: towers of every kind, the farther rows taller
        val tall = 22.0 + (55.0 + 18.0 * row) * h * h + (if (Layers.hash(seed, 3) > 0.8) 70.0 else 0.0)
        when {
            kind < 0.4 -> {
                // a glass tower on a podium, a crown, often a spire
                b.style = 1
                b.tiers = 3
                b.tier(0, xa + 6, xb - 6, za + 6, zb - 6, tall, tall + 8)
                b.tier(1, xa + 3, xb - 3, za + 3, zb - 3, 12.0, tall)
                b.tier(2, xa, xb, za, zb, 0.0, 12.0)
                if (Layers.hash(seed, 4) < 0.6) b.spire = tall + 8 + 12 + 20 * Layers.hash(seed, 5)
            }
            kind < 0.7 -> {
                // stepped, as the old skyscrapers
                b.style = 0
                b.tiers = 3
                b.tier(0, xa + 7, xb - 7, za + 7, zb - 7, tall * 0.8, tall)
                b.tier(1, xa + 3.5, xb - 3.5, za + 3.5, zb - 3.5, tall * 0.55, tall * 0.8)
                b.tier(2, xa, xb, za, zb, 0.0, tall * 0.55)
                if (Layers.hash(seed, 4) < 0.3) b.spire = tall + 10
            }
            else -> {
                // a slab of flats
                b.style = 0
                b.tiers = 1
                b.tier(0, xa, xb, za, zb, 0.0, 0.6 * tall + 8)
            }
        }
    }

    /** A storey, and a window column. */
    const val STOREY = 3.4
    const val WIN_X = 3.0

    /**
     * How bright window ([col], [row]) of face [face] of building [seed] is at [tS]: 0 = dark,
     * else 0..1. A flat is two windows wide; its lights go on and off on their own, a few times an
     * hour, some dimmer behind curtains, a few flicker with a television (owner 2026-12-04: "like
     * there are some people actually living there, not a complete block lights up at once").
     */
    fun window(seed: Int, face: Int, col: Int, row: Int, tS: Double): Double {
        val flat = seed * 7919 + face * 104729 + (col / 2) * 131 + row * 17
        val period = 120.0 + 360.0 * Layers.hash(flat, 1)
        val phase = Layers.hash(flat, 2) * period
        val slot = floor((tS + phase) / period).toInt()
        if (Layers.hash(flat, slot) >= 0.36) return 0.0
        // one window of the pair now and then dark (a room not used)
        if (Layers.hash(flat + col, slot + 7) < 0.18) return 0.0
        val level = Layers.hash(flat, 3)
        val base = if (level < 0.3) 0.45 else if (level < 0.75) 0.7 else 0.95
        return if (Layers.hash(flat, 4) < 0.06) base * (0.72 + 0.28 * sin(tS * 9.0 + flat) * sin(tS * 3.7 + 2 * flat)) else base
    }

    // ---- traffic, people, trees, lamps: endless rows along the avenue

    /** Each side has three lanes, its traffic going one way (right: ahead). Lane [l] (0 nearest the middle) is centred this far out. */
    fun laneU(l: Int) = MEDIAN + 1.75 + 3.45 * l
    const val LANES = 3

    fun laneGap(side: Int, lane: Int) = 22.0 + 16.0 * Layers.hash(lane * 2 + (if (side > 0) 0 else 1), 9)
    fun laneSpeed(side: Int, lane: Int) = (if (side > 0) 10.0 + 3.0 * (2 - lane) else 9.0 + 2.5 * lane) * side

    /**
     * Car [n] of lane [lane] on side [side] at [tS] into [out]: z of its back, its length, kind (0
     * car, 1 van, 2 bus), its look (0..1). Endless: car n is at n * gap plus its own place, all
     * moving together.
     */
    fun car(side: Int, lane: Int, n: Int, tS: Double, out: DoubleArray) {
        val s = lane * 2 + (if (side > 0) 0 else 1)
        val gap = laneGap(side, lane)
        val kind = Layers.hash(s * 1000 + n, 3)
        // buses keep to the kerb's lane
        out[2] = if (kind < 0.7) 0.0 else if (kind < 0.88 || lane != LANES - 1) 1.0 else 2.0
        out[1] = when (out[2]) { 0.0 -> 4.2 + 0.6 * Layers.hash(s * 1000 + n, 5); 1.0 -> 5.4; else -> 12.0 }
        out[0] = n * gap + 0.35 * gap * Layers.hash(s * 1000 + n, 4) + laneSpeed(side, lane) * tS
        if (out.size > 3) out[3] = Layers.hash(s * 1000 + n, 6)
    }
    /** The first and last car numbers of a lane that can be between [za] and [zb] at [tS]. */
    fun carFirst(side: Int, lane: Int, tS: Double, za: Double) = floor((za - laneSpeed(side, lane) * tS - 14) / laneGap(side, lane)).toInt()
    fun carLast(side: Int, lane: Int, tS: Double, zb: Double) = floor((zb - laneSpeed(side, lane) * tS) / laneGap(side, lane)).toInt()

    /** People walk the pavement in [WALKS] files, each its own way and pace. */
    const val WALKS = 3
    fun walkU(w: Int) = ROAD + 1.7 + 1.5 * w
    fun walkGap(side: Int, w: Int) = 5.0 + 6.0 * Layers.hash(w * 2 + (if (side > 0) 0 else 1), 19)
    fun walkSpeed(side: Int, w: Int) = (if (w % 2 == 0) 1.0 else -1.0) * (1.1 + 0.4 * Layers.hash(w * 2 + (if (side > 0) 0 else 1), 18))

    /** Person [n] of file [w] on side [side] at [tS] into [out]: x, z, way (+1 ahead), stride phase, height, look (0..1). */
    fun person(side: Int, w: Int, n: Int, tS: Double, out: DoubleArray) {
        val s = w * 2 + (if (side > 0) 0 else 1)
        val gap = walkGap(side, w)
        val v = walkSpeed(side, w)
        out[0] = side * (walkU(w) + 0.5 * (Layers.hash(s * 997 + n, 6) - 0.5))
        out[1] = n * gap + 0.7 * gap * Layers.hash(s * 997 + n, 5) + v * tS
        out[2] = if (v > 0) 1.0 else -1.0
        out[3] = (Math.abs(v) * tS + 10 * Layers.hash(s * 997 + n, 7)) / 0.72 * Math.PI
        out[4] = 1.55 + 0.35 * Layers.hash(s * 997 + n, 8)
        if (out.size > 5) out[5] = Layers.hash(s * 997 + n, 9)
    }
    fun personFirst(side: Int, w: Int, tS: Double, za: Double) = floor((za - walkSpeed(side, w) * tS - walkGap(side, w)) / walkGap(side, w)).toInt()
    fun personLast(side: Int, w: Int, tS: Double, zb: Double) = floor((zb - walkSpeed(side, w) * tS) / walkGap(side, w)).toInt()

    /** Trees along the kerb, this far out, one every [TREE_GAP] (none in the cross streets). */
    const val TREE_U = ROAD + 0.9
    const val TREE_GAP = 17.0

    /** Street lamps on the kerb, one every [LAMP] along, their heads over the road. */
    const val LAMP = 25.0
    const val LAMP_Y = 7.5
    const val LAMP_U = ROAD + 0.4

    /** The tram's wires: poles on the median every [WIRE_GAP], the wire over each track at [WIRE_Y]. */
    const val WIRE_GAP = 30.0
    const val WIRE_Y = 5.8

    /** The traffic light at a cross street: which of its three lights (0 top .. 2 bottom) is on at [tS]. */
    fun signal(block: Int, tS: Double): Int {
        val c = ((tS + 40 * Layers.hash(block, 61)) / 34.0) % 1.0
        return if (c < 0.45) 2 else if (c < 0.55) 1 else 0
    }

    /** Whether [z] is in a cross street. */
    fun inCross(z: Double): Boolean {
        val m = z - floor(z / CELL) * CELL
        return m < CROSS / 2 || m > CELL - CROSS / 2
    }
}
