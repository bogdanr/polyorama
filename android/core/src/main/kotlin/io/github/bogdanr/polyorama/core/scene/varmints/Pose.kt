package io.github.bogdanr.polyorama.core.scene.varmints

/**
 * A creature's parts at one instant, in creature units, written into flat arrays so a frame of
 * 60 creatures allocates nothing (the wall has ~495 MB of RAM and a 30 fps budget).
 *
 * Two layers:
 * - **white**: the silhouette, a union of the parts (capsules, ellipses, triangles);
 * - **dark**: lines carved back to black *inside* the silhouette (body segments, wing veins, bat
 *   finger bones, eyes, stripes). That is how a strictly black-and-white picture still shows
 *   fine features.
 *
 * Part layout in [pW]/[pD], six doubles per part:
 * - [CAP]: ax, ay, bx, by, ra, rb (tapered capsule)
 * - [ELL]: cx, cy, rx, ry, rot, unused
 * - [TRI]: ax, ay, bx, by, cx, cy
 */
class PoseBuf(capacity: Int = 256) {
    var white = 0
        private set
    var dark = 0
        private set

    val kindW = ByteArray(capacity)
    val pW = DoubleArray(capacity * 6)
    val kindD = ByteArray(capacity)
    val pD = DoubleArray(capacity * 6)

    fun clear() {
        white = 0
        dark = 0
    }

    fun cap(ax: Double, ay: Double, bx: Double, by: Double, ra: Double, rb: Double) {
        val i = white++
        kindW[i] = CAP
        val o = i * 6
        pW[o] = ax; pW[o + 1] = ay; pW[o + 2] = bx; pW[o + 3] = by; pW[o + 4] = ra; pW[o + 5] = rb
    }

    fun ell(cx: Double, cy: Double, rx: Double, ry: Double, rot: Double = 0.0) {
        val i = white++
        kindW[i] = ELL
        val o = i * 6
        pW[o] = cx; pW[o + 1] = cy; pW[o + 2] = rx; pW[o + 3] = ry; pW[o + 4] = rot
    }

    fun tri(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) {
        val i = white++
        kindW[i] = TRI
        val o = i * 6
        pW[o] = ax; pW[o + 1] = ay; pW[o + 2] = bx; pW[o + 3] = by; pW[o + 4] = cx; pW[o + 5] = cy
    }

    fun darkCap(ax: Double, ay: Double, bx: Double, by: Double, ra: Double, rb: Double) {
        val i = dark++
        kindD[i] = CAP
        val o = i * 6
        pD[o] = ax; pD[o + 1] = ay; pD[o + 2] = bx; pD[o + 3] = by; pD[o + 4] = ra; pD[o + 5] = rb
    }

    fun darkEll(cx: Double, cy: Double, rx: Double, ry: Double, rot: Double = 0.0) {
        val i = dark++
        kindD[i] = ELL
        val o = i * 6
        pD[o] = cx; pD[o + 1] = cy; pD[o + 2] = rx; pD[o + 3] = ry; pD[o + 4] = rot
    }

    fun darkTri(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) {
        val i = dark++
        kindD[i] = TRI
        val o = i * 6
        pD[o] = ax; pD[o + 1] = ay; pD[o + 2] = bx; pD[o + 3] = by; pD[o + 4] = cx; pD[o + 5] = cy
    }

    companion object {
        const val CAP: Byte = 0
        const val ELL: Byte = 1
        const val TRI: Byte = 2
    }
}
