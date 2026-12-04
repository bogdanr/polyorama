package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.agent.scene.gfx2d.FillBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.core.room.Cabin
import io.github.bogdanr.polyorama.core.stereo.Chroma
import io.github.bogdanr.polyorama.core.stereo.Kelp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ChromaDepth's kelp forest ([Kelp]) on one level picture: a night sea drawn like a blacklight
 * poster for the glasses (owner 2026-12-04: "make the kelp forest feel like actual art that was
 * state of the art built for the glasses"; the bead version "has depth but it's seriously uggly").
 *
 * Everything is a solid shape with a black outline [RIM] px wide (the makers: each element its own
 * black "local background"), filled with one pure colour of its distance band, with black drawing
 * on it where it has a surface (a blade's midrib, a fish's band and eye, a jellyfish's ribs): the
 * brain reads depth at those edges. Giant kelp: a tapering stem, long wavy blades streaming in the
 * current, each on a gas bladder, brighter and a shade nearer towards the tip (the makers'
 * highlight, never white). Fish with tails, fins and a black band; jellyfish with a ribbed bell,
 * frilled arms and trailing tentacles; glowing plankton at every depth; a far blue reef along the
 * sea floor. Near things (red, yellow) fade towards the picture's top and bottom (they would
 * "snap down to the border").
 *
 * All of it is one [FillBatch] strip, sorted far to near, so every shape hides what is behind it
 * and the frame costs one draw.
 */
class KelpDraw(private val fill: FillBatch) {
    private val basis = DoubleArray(9)
    private var dist = 1.0
    private var across = 0.0
    private var rise = 0.0
    private var unit = 1f
    private var cx = 0f
    private var cy = 0f
    private var top = 0f
    private var bottom = 0f
    private var left = 0f
    private var right = 0f
    private var halfWu = 1.0
    private var halfHu = 1.0
    private var yaw = 0.0
    private val eye = DoubleArray(3)
    private var light = Chroma.Light(1f, 1f, 1f)
    private var tS = 0.0

    // what this picture shows, far to near: (distance cm shl 20) or slot
    private var items = 0
    private val keys = LongArray(MAX_ITEMS)
    private val kind = IntArray(MAX_ITEMS)
    private val iA = IntArray(MAX_ITEMS)
    private val iB = IntArray(MAX_ITEMS)
    private val stalkAt = Array(MAX_ITEMS) { DoubleArray(6) }
    private val tmp = DoubleArray(6)
    private val at = DoubleArray(5)

    // the last projected point: where, how far in, px per metre there
    private var px = 0f
    private var py = 0f
    private var pd = 0.0
    private var ps = 0f

    // a ribbon's spine on the picture: points, half widths, colours
    private val sx = FloatArray(MAX_SPINE)
    private val sy = FloatArray(MAX_SPINE)
    private val sw = FloatArray(MAX_SPINE)
    private val sc = IntArray(MAX_SPINE)
    private var sn = 0

    /** Draws the forest at [tS] on this picture (a level wall). Returns the points drawn. */
    fun draw(tS: Double, cab: Cabin.View, unit: Float, ox: Float, oy: Float, halfW: Float, halfH: Float, light: Chroma.Light, view: LineBatch.View): Int {
        System.arraycopy(cab.basis(), 0, basis, 0, 9)
        dist = cab.dist; across = cab.across; rise = cab.rise; yaw = cab.yaw
        this.unit = unit; cx = ox; cy = oy; this.light = light; this.tS = tS
        top = oy - halfH; bottom = oy + halfH; left = ox - halfW; right = ox + halfW
        halfWu = (halfW / unit).toDouble(); halfHu = (halfH / unit).toDouble()
        Kelp.eye(tS, eye)
        items = 0
        add(REEF, 0, 0, REEF_M)
        gatherStalks()
        gatherFish()
        gatherJellies()
        gatherMotes()
        java.util.Arrays.sort(keys, 0, items)
        fill.begin()
        for (q in items - 1 downTo 0) {
            val slot = (keys[q] and 0xFFFFF).toInt()
            when (kind[slot]) {
                REEF -> reef()
                STALK -> stalk(stalkAt[slot])
                FISH -> fish(iA[slot], iB[slot])
                JELLY -> jelly(iA[slot])
                else -> mote(iA[slot])
            }
        }
        fill.draw(view)
        return fill.count
    }

    private fun add(k: Int, a: Int, b: Int, d: Double): Int {
        if (items >= MAX_ITEMS) return -1
        val slot = items++
        kind[slot] = k; iA[slot] = a; iB[slot] = b
        keys[slot] = (Math.round(d * 100) shl 20) or slot.toLong()
        return slot
    }

    /** Whether a thing of half size [rad] m at horizontal (x, z) can be on this picture. */
    private fun inView(x: Double, z: Double, rad: Double): Boolean {
        val dx = x - eye[0]; val dz = z - eye[2]
        val d = dx * basis[6] + dz * basis[8]
        if (d < 0.5) return false
        val r = dx * basis[0] + dz * basis[2]
        return abs(dist * r / d - across) <= halfWu + dist * rad / d
    }

    // every stalk within reach of where the eye was (they stand still; the eye drifts 0.2 m/s)
    private var near = 0
    private val nearAt = DoubleArray(MAX_NEAR * 5)
    private var nearX = Double.NaN
    private var nearZ = 0.0

    private fun gatherStalks() {
        if (nearX.isNaN() || abs(eye[0] - nearX) > Kelp.CELL || abs(eye[2] - nearZ) > Kelp.CELL) {
            nearX = eye[0]; nearZ = eye[2]; near = 0
            val c = Kelp.CELL; val reach = Kelp.RANGE + 2 * c
            val i0 = floor((eye[0] - reach) / c).toInt(); val i1 = floor((eye[0] + reach) / c).toInt()
            val k0 = floor((eye[2] - reach) / c).toInt(); val k1 = floor((eye[2] + reach) / c).toInt()
            for (i in i0..i1) for (k in k0..k1) {
                if (near >= MAX_NEAR || !Kelp.stalk(i, k, tmp)) continue
                if (Kelp.dist(tmp[0], tmp[1], eye) > reach) continue
                System.arraycopy(tmp, 0, nearAt, near * 5, 5); near++
            }
        }
        for (q in 0 until near) {
            System.arraycopy(nearAt, q * 5, tmp, 0, 5)
            val d = Kelp.dist(tmp[0], tmp[1], eye)
            if (d > Kelp.RANGE) continue
            val keep = Kelp.keep(d, tmp[2])
            if (keep <= 0.0 || !inView(tmp[0], tmp[1], Kelp.BLADE + Kelp.SWAY + 0.3)) continue
            val slot = add(STALK, q, 0, d)
            if (slot < 0) return
            val s = stalkAt[slot]
            s[0] = tmp[0]; s[1] = tmp[1]; s[2] = keep; s[3] = tmp[3]; s[4] = tmp[4]; s[5] = d
        }
    }

    private fun gatherFish() {
        for (s in 0 until Kelp.SCHOOLS) for (f in 0 until Kelp.SCHOOL_FISH) {
            Kelp.fish(s, f, tS, eye, at)
            if (!inView(at[0], at[2], at[4])) continue
            add(FISH, s, f, Kelp.dist(at[0], at[2], eye))
        }
    }

    private fun gatherJellies() {
        for (j in 0 until Kelp.JELLIES) {
            Kelp.jelly(j, tS, eye, at)
            if (!inView(at[0], at[2], 3 * at[3])) continue
            add(JELLY, j, 0, Kelp.dist(at[0], at[2], eye))
        }
    }

    private fun gatherMotes() {
        for (m in 0 until Kelp.MOTES) {
            Kelp.mote(m, tS, eye, at)
            if (!inView(at[0], at[2], 0.2)) continue
            add(MOTE, m, 0, Kelp.dist(at[0], at[2], eye))
        }
    }

    private fun proj(x: Double, y: Double, z: Double): Boolean {
        val dx = x - eye[0]; val dy = y - eye[1]; val dz = z - eye[2]
        val d = dx * basis[6] + dy * basis[7] + dz * basis[8]
        if (d < 0.5) return false
        val r = dx * basis[0] + dy * basis[1] + dz * basis[2]
        val u = dx * basis[3] + dy * basis[4] + dz * basis[5]
        px = cx + ((dist * r / d - across) * unit).toFloat()
        py = cy - ((dist * u / d - rise) * unit).toFloat()
        pd = d
        ps = (dist * unit / d).toFloat()
        return true
    }

    /**
     * The colour of band [u] at brightness [k] (0..1), [warm] (0..1) of a step nearer (the makers'
     * highlight: "a color which is five percent closer", never white), within the room's light caps.
     */
    private fun colour(u: Double, k: Double, warm: Double = 0.0): Int {
        val v = (u - WARM * warm).coerceAtLeast(0.0)
        val i = floor(v).toInt().coerceIn(0, BANDS.size - 2)
        val f = (v - i).coerceIn(0.0, 1.0)
        val a = BANDS[i]; val b = BANDS[i + 1]
        val m = k * Kelp.bright(u)
        val r = ((((a shr 16) and 0xFF) * (1 - f) + ((b shr 16) and 0xFF) * f) * m * light.red).toInt().coerceIn(0, 255)
        val g = ((((a shr 8) and 0xFF) * (1 - f) + ((b shr 8) and 0xFF) * f) * m * light.green).toInt().coerceIn(0, 255)
        val bl = (((a and 0xFF) * (1 - f) + (b and 0xFF) * f) * m * light.blue).toInt().coerceIn(0, 255)
        return BLACK or (r shl 16) or (g shl 8) or bl
    }

    /** How much a near thing (band [u]) keeps at picture height [y]: it fades out at the top and bottom. */
    private fun edge(u: Double, y: Float): Double {
        val near = ((1.6 - u) / 1.0).coerceIn(0.0, 1.0)
        if (near == 0.0) return 1.0
        val room = minOf(y - top, bottom - y) / ((bottom - top) * EDGE_FADE)
        val e = room.toDouble().coerceIn(0.0, 1.0)
        return 1 - near * (1 - e * e * (3 - 2 * e))
    }

    // ---- shapes in the strip

    /** Adds a spine point: where (the last projection), half width px, colour. */
    private fun spine(w: Float, c: Int) {
        if (sn >= MAX_SPINE) return
        sx[sn] = px; sy[sn] = py; sw[sn] = w; sc[sn] = c; sn++
    }

    /**
     * The spine as a ribbon: each point widened across its direction by its half width (times
     * [scale], at least [minW]) plus [grow] px, in [solid] (black outlines) or, given [OWN], its own
     * colour; the ends reach [grow] further along it so an outline closes round them.
     */
    private fun ribbon(grow: Float, solid: Int, scale: Float = 1f, minW: Float = 0f) {
        if (sn < 2) return
        fill.next()
        for (i in 0 until sn) {
            val a = maxOf(i - 1, 0); val b = minOf(i + 1, sn - 1)
            var tx = sx[b] - sx[a]; var ty = sy[b] - sy[a]
            val l = sqrt(tx * tx + ty * ty)
            if (l < 1e-3f) { tx = 0f; ty = 1f } else { tx /= l; ty /= l }
            val w = maxOf(sw[i] * scale, minW) + grow
            var x = sx[i]; var y = sy[i]
            if (i == 0) { x -= tx * grow; y -= ty * grow }
            if (i == sn - 1) { x += tx * grow; y += ty * grow }
            val c = if (solid == OWN) sc[i] else solid
            fill.point(x - ty * w, y + tx * w, c)
            fill.point(x + ty * w, y - tx * w, c)
        }
    }

    /** A filled polygon of [n] corners round (x, y), radius [r] px (zig-zag order for the strip). */
    private fun disc(x: Float, y: Float, r: Float, c: Int, n: Int = 10) {
        fill.next()
        val step = 2 * PI.toFloat() / n
        fill.point(x + r, y, c)
        var lo = 1; var hi = n - 1
        while (lo <= hi) {
            fill.point(x + r * cos(step * lo), y + r * sin(step * lo), c)
            if (lo != hi) fill.point(x + r * cos(step * hi), y + r * sin(step * hi), c)
            lo++; hi--
        }
    }

    /** A disc of colour [c] with its black rim. */
    private fun bead(x: Float, y: Float, r: Float, c: Int, n: Int = 10) {
        disc(x, y, r + RIM, BLACK, n)
        disc(x, y, r, c, n)
    }

    // ---- the things

    /** The far reef along the sea floor: a ridge of rock at [REEF_M] m, blue, with black cracks. */
    private fun reef() {
        val cols = REEF_COLS
        val dx = (right - left) / cols
        val u = Kelp.band(REEF_M)
        val face = colour(u, REEF_LIGHT)
        sn = 0
        var any = false
        for (i in 0..cols) {
            val az = yaw + atan2(((left + i * dx - cx) / unit) + across, dist)
            val h = Kelp.FLOOR + 0.8 + 1.6 * sin(3 * az + 0.7) + 1.0 * sin(7 * az + 2.1) + 0.5 * sin(17 * az)
            val gx = eye[0] + REEF_M * sin(az); val gz = eye[2] + REEF_M * cos(az)
            // a ridge [REEF_T] m deep, ragged underneath, black below it (the floor is lost in the dark)
            if (!proj(gx, h - REEF_T * (0.6 + 0.4 * sin(5 * az + 1.3) * sin(13 * az)), gz)) return
            val under = py
            if (!proj(gx, h, gz)) return
            spine(minOf(under, bottom + 4), face)
            if (py < bottom) any = true
        }
        if (!any) return
        // the black edge over what is behind, then the rock down to the bottom of the picture
        fill.next()
        for (i in 0 until sn) { fill.point(sx[i], sy[i] - RIM, BLACK); fill.point(sx[i], sy[i], BLACK) }
        fill.next()
        for (i in 0 until sn) { fill.point(sx[i], sy[i], face); fill.point(sx[i], sw[i], face) }
        // cracks: black upright lines down the face (upright edges carry the depth)
        var i = 2
        while (i < sn - 1) {
            val x = sx[i]; val y0 = sy[i] + 6
            val h = (sw[i] - y0) * (0.35f + 0.4f * ((i * 7) % 5) / 5f)
            if (h > 8) {
                fill.next()
                fill.point(x - 1.2f, y0, BLACK); fill.point(x + 1.2f, y0, BLACK)
                fill.point(x - 1.2f + 3, y0 + h, BLACK); fill.point(x + 1.2f + 3, y0 + h, BLACK)
            }
            i += 3 + (i % 4)
        }
    }

    private fun stalk(s: DoubleArray) {
        val x = s[0]; val z = s[1]; val keep = s[2]; val phase = s[3]; val tip = s[4]
        val u = Kelp.band(s[5])
        if (!proj(x, 0.0, z)) return
        val per = ps
        val seenLo = eye[1] + (rise - halfHu) * pd / dist - 1.5
        val seenHi = eye[1] + (rise + halfHu) * pd / dist + 1.5
        val y0 = maxOf(Kelp.FLOOR, seenLo); val y1 = minOf(tip, seenHi)
        if (y1 <= y0) return
        // the stem: tapering up, swaying
        sn = 0
        val stepM = maxOf(0.35, (STEM_PX / per).toDouble())
        var y = y0
        while (true) {
            val yy = minOf(y, y1)
            if (proj(x + Kelp.sway(yy, phase, tS), yy, z)) {
                val up = ((yy - Kelp.FLOOR) / (tip - Kelp.FLOOR)).toFloat()
                spine(maxOf(Kelp.R_STIPE.toFloat() * ps * (1f - 0.45f * up), MIN_HALF), colour(u, keep * 0.92 * edge(u, py)))
            }
            if (yy >= y1) break
            y += stepM
        }
        ribbon(RIM, BLACK)
        ribbon(0f, OWN)
        // the blades, streaming with the current, sides in turn
        val seg = when { u < 0.5 -> 6; u < 1.5 -> 5; u < 2.5 -> 3; else -> 2 }
        val every = when { u < 1.5 -> 1; u < 2.5 -> 2; else -> 4 }
        var n = Math.ceil((y0 - Kelp.FLOOR) / Kelp.BLADE_GAP).toInt()
        while (true) {
            val by = Kelp.FLOOR + n * Kelp.BLADE_GAP + 0.25 * sin(phase + n)
            if (by > y1 - 0.1) break
            if (n % every == 0) blade(x, z, by, n, phase, u, keep, seg)
            n++
        }
    }

    /** One blade of a stalk at ([x], [z]) on its bladder at height [by]. */
    private fun blade(x: Double, z: Double, by: Double, n: Int, phase: Double, u: Double, keep: Double, seg: Int) {
        val bx = x + Kelp.sway(by, phase, tS)
        val side = if (n % 2 == 0) 1.0 else -1.0
        val wave = 2 * PI * tS / Kelp.SWAY_S + phase + 0.7 * n
        val a = Kelp.CURRENT + side * 0.95 + Kelp.FLUTTER * sin(wave)
        val ax = sin(a); val az = cos(a)
        val len = Kelp.BLADE * (0.75 + 0.5 * Kelp.hash(n, (phase * 1000).toInt(), 51))
        sn = 0
        var widest = 0f
        for (m in 0..seg) {
            val f = m.toDouble() / seg
            val reach = len * f
            // out with the current, rising then drooping, a ripple running along it
            val yy = by + len * (0.42 * f - 0.3 * f * f) + 0.05 * sin(6 * f - 1.7 * wave)
            val xx = bx + ax * reach
            val zz = z + az * reach
            if (!proj(xx, yy, zz)) continue
            val ruffle = 1 + 0.2 * sin(13 * f + 2.3 * tS + n)
            val w = (Kelp.BLADE_W * sin(PI * f.pow(0.65)) * ruffle).toFloat() * ps
            widest = maxOf(widest, w)
            spine(w, colour(u, keep * (0.88 + 0.12 * f) * edge(u, py), f))
        }
        if (sn < 2) return
        ribbon(RIM, BLACK, minW = 0.8f)
        ribbon(0f, OWN)
        // the midrib: black down the middle, the black pattern that shows the blade's twist
        if (u < 1.5 && widest > 7f) ribbon(0f, BLACK, scale = 0.14f, minW = 0.7f)
        // the gas bladder it grows from
        if (u < 2.5 && proj(bx, by, z)) {
            val r = maxOf(0.035f * ps, 2.2f)
            bead(px, py, r, colour(u, keep * 0.95 * edge(u, py), 0.4), if (r > 6) 8 else 6)
        }
    }

    private fun fish(s: Int, f: Int) {
        Kelp.fish(s, f, tS, eye, at)
        val d = Kelp.dist(at[0], at[2], eye)
        val u = Kelp.band(d)
        val hx = sin(at[3]); val hz = cos(at[3]); val len = at[4]
        if (!proj(at[0] + hx * len / 2, at[1], at[2] + hz * len / 2)) return
        val nx = px; val ny = py
        if (!proj(at[0] - hx * len / 2, at[1], at[2] - hz * len / 2)) return
        val tx = px; val ty = py
        if (!proj(at[0], at[1], at[2])) return
        val e = edge(u, py)
        if (e < 0.05) return
        val h = (len * 0.2).toFloat() * ps                 // half the body's height, px
        var vx = nx - tx; var vy = ny - ty
        val l = sqrt(vx * vx + vy * vy)
        if (l < h * 1.2f) { val k = h * 1.2f / maxOf(l, 1e-3f); vx *= k; vy *= k } // head on: still a fish
        val ll = sqrt(vx * vx + vy * vy)
        // across the body, "up" on the picture
        var qx = -vy / ll; var qy = vx / ll
        if (qy > 0) { qx = -qx; qy = -qy }
        val wag = (0.25 * sin(3.2 * tS + 5 * f + s)).toFloat()
        val body = colour(u, e)
        val belly = colour(u, e, 0.5)
        // tail: a forked fin behind the body
        fun tail(grow: Float, c: Int) {
            fill.next()
            val bx = tx + vx * 0.08f; val by = ty + vy * 0.08f
            val ex = tx - vx * 0.3f - vx / ll * grow; val ey = ty - vy * 0.3f - vy / ll * grow
            val spread = h * 1.15f + grow
            fill.point(bx + qx * (h * 0.25f + grow), by + qy * (h * 0.25f + grow), c)
            fill.point(bx - qx * (h * 0.25f + grow), by - qy * (h * 0.25f + grow), c)
            fill.point(ex + qx * (spread + wag * h), ey + qy * (spread + wag * h), c)
            fill.point(ex - qx * (spread - wag * h), ey - qy * (spread - wag * h), c)
        }
        tail(RIM, BLACK)
        tail(0f, body)
        // dorsal fin (behind the body's outline)
        val fx = tx + vx * 0.45f; val fy = ty + vy * 0.45f
        fill.next()
        fill.point(fx + qx * h * 0.5f - vx * 0.16f, fy + qy * h * 0.5f - vy * 0.16f, BLACK)
        fill.point(fx + qx * h * 0.5f + vx * 0.22f, fy + qy * h * 0.5f + vy * 0.22f, BLACK)
        fill.point(fx + qx * (h * 1.55f + RIM) - vx * 0.06f, fy + qy * (h * 1.55f + RIM) - vy * 0.06f, BLACK)
        fill.next()
        val fin = colour(u, e * 0.95)
        fill.point(fx + qx * h * 0.6f - vx * 0.12f, fy + qy * h * 0.6f - vy * 0.12f, fin)
        fill.point(fx + qx * h * 0.6f + vx * 0.17f, fy + qy * h * 0.6f + vy * 0.17f, fin)
        fill.point(fx + qx * h * 1.45f - vx * 0.05f, fy + qy * h * 1.45f - vy * 0.05f, fin)
        // body: a lens from tail to nose, deeper in front of the middle
        sn = 0
        for (k in 0..BODY_SEG) {
            val g = k / BODY_SEG.toFloat()
            px = tx + vx * g; py = ty + vy * g
            val prof = (g.toDouble().pow(0.55) * (1 - g).toDouble().pow(0.4) * 1.9).toFloat()
            spine(h * prof.coerceAtLeast(0.06f), if (k > BODY_SEG / 2) belly else body)
        }
        ribbon(RIM, BLACK)
        ribbon(0f, OWN)
        if (h < 4f) return
        // a black band round the body and a black eye: black rides with the colour it is on
        val bandW = maxOf(ll * 0.045f, 1.2f)
        val gx = tx + vx * 0.58f; val gy = ty + vy * 0.58f
        fill.next()
        fill.point(gx + qx * h * 1.1f - vx / ll * bandW, gy + qy * h * 1.1f - vy / ll * bandW, BLACK)
        fill.point(gx + qx * h * 1.1f + vx / ll * bandW, gy + qy * h * 1.1f + vy / ll * bandW, BLACK)
        fill.point(gx - qx * h * 1.1f - vx / ll * bandW, gy - qy * h * 1.1f - vy / ll * bandW, BLACK)
        fill.point(gx - qx * h * 1.1f + vx / ll * bandW, gy - qy * h * 1.1f + vy / ll * bandW, BLACK)
        disc(tx + vx * 0.84f + qx * h * 0.2f, ty + vy * 0.84f + qy * h * 0.2f, maxOf(h * 0.17f, 1.3f), BLACK, 8)
    }

    private fun jelly(j: Int) {
        Kelp.jelly(j, tS, eye, at)
        val d = Kelp.dist(at[0], at[2], eye)
        val u = Kelp.band(d)
        val bellR = at[3]; val ph = at[4]
        if (!proj(at[0], at[1], at[2])) return
        val bx = px; val by = py; val r = (bellR * ps).toFloat(); val per = ps
        val e = edge(u, by)
        if (e < 0.05 || r < 2f) return
        val body = colour(u, e)
        val dim = colour(u, e * 0.85)
        val t = tS.toFloat()
        // tentacles first: thin ribbons trailing down and waving, behind the bell
        val tentacles = if (r > 12) 8 else 4
        for (k0 in 0 until tentacles) {
            val a = (k0 + 0.5f) / tentacles
            val ox = bx + (a - 0.5f) * 1.7f * r
            val long = (1.8 + 1.2 * Kelp.hash(j, k0, 31)).toFloat() * per
            sn = 0
            for (k in 0..10) {
                val g = k / 10f
                px = ox + 0.18f * per * g * sin(1.1f * t + 5 * g + k0 + ph.toFloat())
                py = by + 0.15f * r + long * g
                spine(maxOf(0.012f * per * (1 - 0.6f * g), 0.9f), dim)
            }
            ribbon(RIM * 0.7f, BLACK)
            ribbon(0f, OWN)
        }
        // oral arms: four frilled ribbons under the middle
        for (k0 in 0 until 4) {
            val ox = bx + (k0 - 1.5f) * 0.22f * r
            sn = 0
            for (k in 0..8) {
                val g = k / 8f
                px = ox + 0.09f * per * sin(1.6f * t + 7 * g + 2 * k0)
                py = by + 0.1f * r + 1.4f * r * g
                spine(maxOf(r * 0.11f * (1 - 0.5f * g) * (1 + 0.35f * sin(18 * g + k0)), 0.9f), body)
            }
            ribbon(RIM, BLACK)
            ribbon(0f, OWN)
        }
        // the bell: a dome with a scalloped rim, black ribs down it
        fun dome(grow: Float, c: Int) {
            fill.next()
            val n = 14
            for (k in 0..n) {
                val a = PI.toFloat() * k / n
                val rr = r + grow
                val scallop = if (k % 2 == 0) 0f else r * 0.1f
                fill.point(bx - rr * cos(a), by - rr * 0.85f * sin(a), c)
                fill.point(bx - rr * cos(a) * 0.98f, by + r * 0.18f + scallop + grow, c)
            }
        }
        dome(RIM, BLACK)
        dome(0f, body)
        if (r > 7f) for (k in 1..4) {
            val a = PI.toFloat() * k / 5
            fill.next()
            val w = maxOf(r * 0.035f, 0.9f)
            val apex = by - r * 0.78f
            fill.point(bx - w, apex, BLACK); fill.point(bx + w, apex, BLACK)
            fill.point(bx - r * 0.9f * cos(a) - w, by + r * 0.1f, BLACK); fill.point(bx - r * 0.9f * cos(a) + w, by + r * 0.1f, BLACK)
        }
    }

    private fun mote(m: Int) {
        Kelp.mote(m, tS, eye, at)
        if (!proj(at[0], at[1], at[2])) return
        val d = Kelp.dist(at[0], at[2], eye)
        val u = Kelp.band(d)
        val e = edge(u, py)
        if (e < 0.05) return
        val r = maxOf(MOTE_M * ps, MIN_MOTE)
        val twinkle = 0.75 + 0.25 * sin(1.3 * tS + m)
        bead(px, py, r, colour(u, e * twinkle, 0.3), if (r > 7) 10 else 6)
    }

    companion object {
        const val MAX_ITEMS = 2000
        const val MAX_SPINE = 256
        const val MAX_NEAR = 4000
        /** Every shape's black rim (design px, the picture 1280 wide): thick enough for the glasses. */
        const val RIM = 2.5f
        const val MIN_HALF = 1.6f
        /** A stem's strip has a point every this many px (or 0.35 m) up it. */
        const val STEM_PX = 24f
        const val EDGE_FADE = 0.1f
        const val BODY_SEG = 8
        const val MOTE_M = 0.045f
        const val MIN_MOTE = 2.2f
        /** How far towards the next nearer colour a blade's tip goes (in bands). */
        const val WARM = 0.18
        const val REEF_M = 58.0
        const val REEF_LIGHT = 0.5
        const val REEF_T = 9.0
        const val REEF_COLS = 40
        const val REEF = 0
        const val STALK = 1
        const val FISH = 2
        const val JELLY = 3
        const val MOTE = 4
        const val BLACK = 0xFF000000.toInt()
        /** [ribbon]: each point in its own colour. */
        const val OWN = 0
        val BANDS = intArrayOf(0xFFFF0000.toInt(), 0xFFFFFF00.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt())
    }
}
