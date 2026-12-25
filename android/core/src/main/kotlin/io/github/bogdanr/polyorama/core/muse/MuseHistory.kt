package io.github.bogdanr.polyorama.core.muse

/**
 * The last [seconds] of raw EEG (µV) from the four scalp electrodes, sample by sample, with each
 * sample's time on the receiver's clock (Muse lab plan, ML1).
 *
 * One source, two uses: the live detectors keep their own 256 Hz chain ([MuseEeg]); whatever needs to
 * look back properly (the mind reader's end-of-run guess, the model's input) reads this history.
 *
 * **Sample clock.** Packets carry a sequence number (the same number on every electrode for the same
 * 12 samples), so a sample's index is exact: (packet - first packet) x 12 + k. Its time is not: packets
 * arrive late by a varying Bluetooth delay. A packet can only arrive after its last sample was taken,
 * so the least-delayed packets of the last [OFFSET_S] seconds set the offset between sample index and
 * the receiver's clock (a lower envelope; clock drift over that span is well under a millisecond).
 *
 * **Losses.** A gap in the sequence is filled with a straight line on that electrode and every filled
 * sample is marked ([filledIn]), so readers can skip or flag windows with holes.
 */
class MuseHistory(val seconds: Int = 120, val rate: Int = MuseProtocol.EEG_HZ) {
    val cap = seconds * rate
    /** Ring per electrode (TP9, AF7, AF8, TP10), index = sample index modulo [cap]. */
    val data = Array(CH) { FloatArray(cap) }
    /** Per sample, one bit per electrode whose value there was filled in for a lost packet. */
    private val filledBits = ByteArray(cap)

    private var first = -1L            // unwrapped sequence of the first packet seen
    private val lastSeq = IntArray(CH) { -1 }
    private val unwrapped = LongArray(CH) { -1 }
    /** Samples written per electrode (one past the newest). */
    private val written = LongArray(CH)

    /** One past the newest sample every electrode has. */
    val end: Long get() = written.min()
    /** The oldest sample still held. */
    val start: Long get() = maxOf(0L, end - cap)

    private val offT = DoubleArray(OFFSET_BUCKETS)  // per-second minima of (arrival - sample time)
    private val offSec = LongArray(OFFSET_BUCKETS) { -1 }
    /** Receiver time (ms) of sample 0 = the estimated offset; NaN until the first packet. */
    var offsetMs = Double.NaN; private set
    /** Packets lost (summed over electrodes). */
    var lost = 0L; private set

    fun reset() {
        first = -1; lastSeq.fill(-1); unwrapped.fill(-1); written.fill(0); filledBits.fill(0)
        offT.fill(0.0); offSec.fill(-1); offsetMs = Double.NaN; lost = 0
        for (d in data) d.fill(0f)
    }

    /**
     * One EEG packet of electrode [ch] (0..3) with sequence [seq], its [uv] samples, arriving at
     * [tMs] on the receiver's clock. Returns the packet's number since the first one, the same on every
     * electrode for the same moment, or -1 when it was ignored.
     */
    fun add(ch: Int, seq: Int, uv: DoubleArray, tMs: Long): Long {
        if (ch !in 0 until CH || seq < 0) return -1
        val n = MuseProtocol.EEG_PER_PACKET
        // unwrap the 16-bit sequence per electrode
        val u = if (unwrapped[ch] < 0) {
            if (first < 0) first = seq.toLong()
            // another electrode may have started the count: place this one on the same scale
            val ref = first
            var v = seq.toLong()
            while (v < ref - 32768) v += 65536
            v
        } else {
            val d = ((seq - lastSeq[ch]) and 0xFFFF).let { if (it >= 32768) it - 65536 else it }
            if (d <= 0) return -1  // repeated or old: ignore
            unwrapped[ch] + d
        }
        val p = u - first
        if (p < 0) return -1
        val idx0 = p * n
        // a hole since this electrode's last packet: a straight line from its last sample
        if (written[ch] in 1 until idx0) {
            val from = written[ch] - 1
            val a = data[ch][(from % cap).toInt()]
            val b = uv[0].toFloat()
            val gap = (idx0 - from).toInt()
            lost += (idx0 - written[ch]) / n
            for (i in 1 until gap) {
                val k = from + i
                if (k < idx0 - cap) continue
                val j = (k % cap).toInt()
                data[ch][j] = a + (b - a) * i / gap
                filledBits[j] = (filledBits[j].toInt() or (1 shl ch)).toByte()
            }
        }
        for (k in 0 until n) {
            val j = ((idx0 + k) % cap).toInt()
            data[ch][j] = uv[k].toFloat()
            filledBits[j] = (filledBits[j].toInt() and (1 shl ch).inv()).toByte()
        }
        written[ch] = maxOf(written[ch], idx0 + n)
        unwrapped[ch] = u; lastSeq[ch] = seq
        // the clock: the last sample of this packet was taken no later than its arrival
        val sampleMs = (idx0 + n - 1) * 1000.0 / rate
        val late = tMs - sampleMs
        val sec = tMs / 1000
        val b = (sec % OFFSET_BUCKETS).toInt()
        if (offSec[b] != sec) { offSec[b] = sec; offT[b] = late } else if (late < offT[b]) offT[b] = late
        var m = Double.POSITIVE_INFINITY
        for (i in 0 until OFFSET_BUCKETS) if (offSec[i] >= 0 && sec - offSec[i] < OFFSET_BUCKETS) m = minOf(m, offT[i])
        offsetMs = m
        return p
    }

    /** Receiver time (ms) of sample [idx]. */
    fun timeMs(idx: Double): Double = offsetMs + idx * 1000.0 / rate

    /** Sample index (fractional) at receiver time [tMs]. */
    fun indexAt(tMs: Double): Double = (tMs - offsetMs) * rate / 1000.0

    /** True when samples [from, from + n) are all held. */
    fun holds(from: Long, n: Int): Boolean = from >= start && from + n <= end

    /** Copies samples [from, from + n) of every electrode into [out] (as doubles); false if not held. */
    fun copy(from: Long, n: Int, out: Array<DoubleArray>): Boolean {
        if (!holds(from, n)) return false
        for (c in 0 until CH) { val d = data[c]; val o = out[c]; for (i in 0 until n) o[i] = d[((from + i) % cap).toInt()].toDouble() }
        return true
    }

    /** [out][i] = whether sample [from] + i was filled in (any electrode). */
    fun filledMask(from: Long, n: Int, out: BooleanArray) {
        for (i in 0 until n) out[i] = filledBits[((from + i) % cap).toInt()].toInt() != 0
    }

    /** Filled samples in [from, from + n). */
    fun filledIn(from: Long, n: Int): Int {
        var k = 0
        for (i in 0 until n) if (filledBits[((from + i) % cap).toInt()].toInt() != 0) k++
        return k
    }

    companion object {
        const val CH = 4
        const val OFFSET_S = 20
        private const val OFFSET_BUCKETS = OFFSET_S
    }
}
