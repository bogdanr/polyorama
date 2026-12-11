package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test

/**
 * Muse lab plan (ML5): turns a lab recording (`files/muse/lab/<person>-<part>-<time>.bin`, copied to
 * DATA) into flat little-endian arrays for the host's analysis, through the same decoder the wall
 * uses. Runs only when `MUSE_LAB=<file.bin>` is set; output in `MUSE_LAB_OUT` (default `<file>.export/`):
 *   MUSE_LAB=/mnt/nvme0n1p6/hy300/spike/muse-lab-…/p1-mind-….bin hy300-build :core:test --tests '*MuseLabExportTest*'
 *
 * - `eeg.f32`: samples x 4 (TP9, AF7, AF8, TP10), µV, sample index = row; `eeg_filled.u8`: 1 where a
 *   lost packet was filled in.
 * - `ppg.f32`: samples x 3 (ambient, infrared, red), raw counts, 64 Hz.
 * - `imu.f32`: samples x 6 (accel x y z in g, gyro x y z in °/s, the band's axes), 52 Hz.
 * - `first_seq` in meta.json: the band's packet number of row 0 (the demo band counts from its start).
 * - `*_packets.f64`: per packet (index of its last sample, arrival ms on the recording clock), so the
 *   host can fit its own clock; `meta.json` has a fit already: t_ms = a + b x sample index (lower
 *   envelope of the arrivals, 10 s buckets).
 * Recordings hold a person's signals: they and their exports stay on DATA, never in git.
 */
class MuseLabExportTest {
    private class Stream(val rate: Int, val per: Int, val ch: Int) {
        var first = -1L
        val last = IntArray(ch) { -1 }
        val unwrapped = LongArray(ch) { -1 }
        val values = HashMap<Long, FloatArray>()  // sample index -> values per channel
        val packets = ArrayList<Pair<Long, Double>>()
        var lost = 0L

        fun add(c: Int, seq: Int, v: DoubleArray, t: Double) {
            val u = if (unwrapped[c] < 0) {
                if (first < 0) first = seq.toLong()
                var x = seq.toLong(); while (x < first - 32768) x += 65536; x
            } else {
                val d = ((seq - last[c]) and 0xFFFF).let { if (it >= 32768) it - 65536 else it }
                if (d <= 0) return
                if (d > 1) lost += d - 1
                unwrapped[c] + d
            }
            unwrapped[c] = u; last[c] = seq
            val i0 = (u - first) * per
            for (k in 0 until per) values.getOrPut(i0 + k) { FloatArray(ch) { Float.NaN } }[c] = v[k].toFloat()
            if (c == 0) packets += (i0 + per - 1) to t
        }

        /** Rows 0..max, NaN gaps filled linearly per channel; returns (data, filled). */
        fun rows(): Pair<Array<FloatArray>, BooleanArray> {
            val n = ((values.keys.maxOrNull() ?: -1L) + 1).toInt()
            val out = Array(n) { values[it.toLong()] ?: FloatArray(ch) { Float.NaN } }
            val filled = BooleanArray(n)
            for (c in 0 until ch) {
                var lastGood = -1
                for (i in 0 until n) {
                    if (out[i][c].isNaN()) continue
                    if (lastGood >= 0 && i - lastGood > 1) for (j in lastGood + 1 until i) {
                        out[j][c] = out[lastGood][c] + (out[i][c] - out[lastGood][c]) * (j - lastGood) / (i - lastGood); filled[j] = true
                    }
                    lastGood = i
                }
            }
            return out to filled
        }

        /** t = a + b * index through the lowest arrival of each 10 s bucket. */
        fun clock(): Pair<Double, Double> {
            if (packets.isEmpty()) return Double.NaN to Double.NaN
            val b0 = 1000.0 / rate
            val byBucket = packets.groupBy { (it.second / 10_000).toLong() }.values.map { l -> l.minBy { it.second - it.first * b0 } }
            if (byBucket.size < 2) { val p = byBucket[0]; return (p.second - p.first * b0) to b0 }
            val xs = byBucket.map { it.first.toDouble() }; val ys = byBucket.map { it.second }
            val mx = xs.average(); val my = ys.average()
            var sxy = 0.0; var sxx = 0.0
            for (i in xs.indices) { sxy += (xs[i] - mx) * (ys[i] - my); sxx += (xs[i] - mx) * (xs[i] - mx) }
            val b = if (sxx == 0.0) b0 else sxy / sxx
            return (my - b * mx) to b
        }
    }

    @Test
    fun export() {
        val path = System.getenv("MUSE_LAB") ?: return
        val src = File(path)
        val out = File(System.getenv("MUSE_LAB_OUT") ?: "$path.export").apply { mkdirs() }
        val eeg = Stream(MuseProtocol.EEG_HZ, MuseProtocol.EEG_PER_PACKET, 4)
        val ppg = Stream(MuseProtocol.PPG_HZ, MuseProtocol.PPG_PER_PACKET, 3)
        val imu = Stream(MuseProtocol.IMU_HZ, MuseProtocol.IMU_PER_PACKET, 6)
        val buf = DoubleArray(12); val acc = DoubleArray(9); val gyr = DoubleArray(9)
        var accSeq = -1; var accT = 0.0
        Recording.read(src.inputStream()) { t, u, p ->
            val seq = MuseProtocol.seq(p)
            val ei = MuseProtocol.EEG.indexOf(u)
            val pi = MuseProtocol.PPG.indexOf(u)
            when {
                ei in 0..3 -> if (MuseProtocol.eeg(p, buf)) eeg.add(ei, seq, buf, t.toDouble())
                pi >= 0 -> if (MuseProtocol.ppg(p, buf)) ppg.add(pi, seq, buf, t.toDouble())
                u == MuseProtocol.ACCEL -> if (MuseProtocol.imu(p, MuseProtocol.ACCEL_G_PER_LSB, acc)) { accSeq = seq; accT = t.toDouble() }
                u == MuseProtocol.GYRO -> if (accSeq >= 0 && MuseProtocol.imu(p, MuseProtocol.GYRO_DPS_PER_LSB, gyr)) {
                    // accel and gyro packets come in pairs; stored as one 6-channel stream on the accel's sequence
                    for (a in 0..2) {
                        val va = DoubleArray(3) { acc[3 * it + a] }; val vg = DoubleArray(3) { gyr[3 * it + a] }
                        imu.add(a, accSeq, va, accT); imu.add(3 + a, accSeq, vg, accT)
                    }
                    accSeq = -1
                }
            }
        }
        val meta = linkedMapOf<String, Any?>("source" to src.name)
        for ((name, s) in listOf("eeg" to eeg, "ppg" to ppg, "imu" to imu)) {
            val (rows, filled) = s.rows()
            write(File(out, "$name.f32")) { b -> for (r in rows) for (v in r) b.putFloat(v) }
            if (name == "eeg") write(File(out, "eeg_filled.u8")) { b -> for (f in filled) b.put(if (f) 1 else 0) }
            write(File(out, "${name}_packets.f64")) { b -> for ((i, t) in s.packets) { b.putDouble(i.toDouble()); b.putDouble(t) } }
            val (a, k) = s.clock()
            meta[name] = linkedMapOf("rate" to s.rate, "channels" to s.ch, "samples" to rows.size, "packets" to s.packets.size,
                "first_seq" to s.first,
                "lost_packets" to s.lost, "filled_samples" to filled.count { it }, "clock_a_ms" to a, "clock_b_ms_per_sample" to k)
        }
        File(src.path.removeSuffix(".bin") + ".events.jsonl").takeIf { it.isFile }?.let { meta["events"] = it.path }
        File(out, "meta.json").writeText(MiniJson.write(meta) + "\n")
        println("muse lab export: ${out.path}\n${MiniJson.write(meta)}")
    }

    private fun write(f: File, fill: (ByteBuffer) -> Unit) {
        val bb = ByteBuffer.allocate(64 * 1024 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        fill(bb)
        DataOutputStream(f.outputStream().buffered()).use { it.write(bb.array(), 0, bb.position()) }
    }
}
