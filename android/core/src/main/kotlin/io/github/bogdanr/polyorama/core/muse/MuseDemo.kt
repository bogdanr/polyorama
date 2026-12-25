package io.github.bogdanr.polyorama.core.muse

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * A pretend Muse S (Muse plan v1, MU2): real-format packets at real rates, so Muse Live, the web
 * mirror and the toys can be tried and tuned without a band on anyone's head. It goes through the
 * same [Muse.feed] as the real thing.
 *
 * The story it tells, in a 40 s loop: eyes open (some alpha, beta), eyes closed from 15 s to 30 s
 * (alpha grows), a blink every few seconds while the eyes are open, a jaw clench at 34 s, a nod at
 * 8 s and a slow head sway; the heart at ~64 bpm, a little faster while the eyes are open.
 *
 * For the Muse lab's mind reader (ML2), [erp] adds a small bump ([ERP_UV] on the four electrodes,
 * [ERP_DELAY_S] after the time given): what a counted symbol should evoke, so the whole chain (frame
 * times, sample clock, epochs, the guess) can be checked without a person. Its Eyes and Face parts
 * get the same: [gaze] moves the eyes (the forehead pair swings apart, [GAZE_UV] between them) and
 * [face] makes the asked face (muscle on the forehead or the ears, or a blink), so the wall's glance,
 * brows and clench detectors are tried in the lab too.
 */
class MuseDemo(seed: Int = 1) {
    private val rnd = Random(seed)
    private var tEeg = 0.0
    private var tPpg = 0.0
    private var tImu = 0.0
    private var seqEeg = 0
    private var seqPpg = 0
    private var seqImu = 0
    private var seqTel = 0
    private var beatPhase = 0.0
    private var lastTel = -10.0
    private val uv = Array(5) { DoubleArray(MuseProtocol.EEG_PER_PACKET) }
    private val erps = ArrayDeque<Double>()
    private val gazes = ArrayDeque<Pair<Double, Int>>()
    private val faces = ArrayDeque<Pair<Double, String>>()

    /** A target shown at [atS] seconds (this demo's clock): a bump [ERP_DELAY_S] later. */
    fun erp(atS: Double) = synchronized(erps) { erps.addLast(atS) }

    /** A dot moved at [atS] to [side] (-1 left, 0 centre, 1 right): the eyes follow [REACT_S] later. */
    fun gaze(atS: Double, side: Int) = synchronized(gazes) { gazes.addLast(atS + REACT_S to side.coerceIn(-1, 1)); while (gazes.size > 8) gazes.removeFirst() }

    /** "Now" at [atS] for a face (brows, frown, clench, blink): made [REACT_S] later. */
    fun face(atS: Double, gesture: String) = synchronized(faces) { faces.addLast(atS + REACT_S to gesture); while (faces.size > 8) faces.removeFirst() }

    /** Packets due up to [nowS] seconds since start, in order, to [out] (characteristic, bytes). */
    fun until(nowS: Double, out: (String, ByteArray) -> Unit) {
        while (tEeg + MuseProtocol.EEG_PER_PACKET.toDouble() / MuseProtocol.EEG_HZ <= nowS) {
            for (k in 0 until MuseProtocol.EEG_PER_PACKET) {
                val t = tEeg + k.toDouble() / MuseProtocol.EEG_HZ
                for (c in 0 until 5) uv[c][k] = eeg(c, t)
            }
            for (c in 0 until 5) out(MuseProtocol.EEG[c], eegPacket(seqEeg, uv[c]))
            seqEeg = (seqEeg + 1) and 0xFFFF
            tEeg += MuseProtocol.EEG_PER_PACKET.toDouble() / MuseProtocol.EEG_HZ
        }
        while (tPpg + MuseProtocol.PPG_PER_PACKET.toDouble() / MuseProtocol.PPG_HZ <= nowS) {
            val v = IntArray(MuseProtocol.PPG_PER_PACKET)
            for (k in 0 until MuseProtocol.PPG_PER_PACKET) {
                val t = tPpg + k.toDouble() / MuseProtocol.PPG_HZ
                beatPhase += bpm(t) / 60.0 / MuseProtocol.PPG_HZ
                if (beatPhase >= 1) beatPhase -= 1
                // a beat is a dip in the reflected light that comes back slowly
                v[k] = (400_000 - 2500 * exp(-beatPhase * 7) + 600 * sin(2 * PI * 0.2 * t) + rnd.nextDouble(-40.0, 40.0)).roundToInt()
            }
            // in the band's order: red (its pulse 0.7 x infrared's, relative), infrared, ambient
            out(MuseProtocol.PPG[MuseOptics.RED], ppgPacket(seqPpg, IntArray(6) { (2500 + (v[it] - 2500) * 0.9 * 0.7 + 400_000 * 0.9 * 0.3).roundToInt() }))
            out(MuseProtocol.PPG[MuseOptics.IR], ppgPacket(seqPpg, v))
            out(MuseProtocol.PPG[MuseOptics.AMBIENT], ppgPacket(seqPpg, IntArray(6) { 2500 }))
            seqPpg = (seqPpg + 1) and 0xFFFF
            tPpg += MuseProtocol.PPG_PER_PACKET.toDouble() / MuseProtocol.PPG_HZ
        }
        while (tImu + MuseProtocol.IMU_PER_PACKET.toDouble() / MuseProtocol.IMU_HZ <= nowS) {
            val acc = DoubleArray(9); val gyr = DoubleArray(9)
            for (k in 0 until MuseProtocol.IMU_PER_PACKET) {
                val t = tImu + k.toDouble() / MuseProtocol.IMU_HZ
                val roll = Math.toRadians(8 * sin(2 * PI * t / 9))
                val pitch = Math.toRadians(5 * sin(2 * PI * t / 13))
                acc[3 * k] = -sin(pitch); acc[3 * k + 1] = sin(roll); acc[3 * k + 2] = kotlin.math.cos(roll) * kotlin.math.cos(pitch)
                gyr[3 * k] = 8 * 2 * PI / 9 * kotlin.math.cos(2 * PI * t / 9)
                // a nod at 8 s: chin down then up
                val l = loop(t)
                gyr[3 * k + 1] = if (l in 8.0..8.15) -110.0 else if (l in 8.15..8.3) 110.0 else 0.0
                gyr[3 * k + 2] = 5 * sin(2 * PI * t / 17) // slow enough that glances still count
            }
            out(MuseProtocol.ACCEL, imuPacket(seqImu, acc, MuseProtocol.ACCEL_G_PER_LSB))
            // the band's own gyro signs (see MusePose.AXES)
            for (k in 0 until 9) gyr[k] *= MusePose.AXES[3 + k % 3]
            out(MuseProtocol.GYRO, imuPacket(seqImu, gyr, MuseProtocol.GYRO_DPS_PER_LSB))
            seqImu = (seqImu + 1) and 0xFFFF
            tImu += MuseProtocol.IMU_PER_PACKET.toDouble() / MuseProtocol.IMU_HZ
        }
        if (nowS - lastTel >= 10) {
            lastTel = nowS
            val b = ByteArray(20)
            b[0] = (seqTel shr 8).toByte(); b[1] = seqTel.toByte(); seqTel++
            val bat = (0.82 * 100 * 512).roundToInt()
            b[2] = (bat shr 8).toByte(); b[3] = bat.toByte()
            b[9] = 31
            out(MuseProtocol.TELEMETRY, b)
        }
    }

    private fun loop(t: Double) = t % LOOP_S
    private fun eyesClosed(t: Double) = loop(t) in 15.0..30.0
    private fun bpm(t: Double) = if (eyesClosed(t)) 61.0 else 67.0

    private fun eeg(c: Int, t: Double): Double {
        val l = loop(t)
        val closed = eyesClosed(t)
        var v = (if (closed) 18.0 else 6.0) * sin(2 * PI * 10.2 * t + c) +
            (if (closed) 3.0 else 6.0) * sin(2 * PI * 19.0 * t + 2 * c) +
            5.0 * sin(2 * PI * 5.5 * t + c * 0.7) + 9.0 * sin(2 * PI * 1.8 * t) +
            rnd.nextDouble(-4.0, 4.0)
        // blinks while the eyes are open: they move the reference over the nose, so they show mirrored
        // and big behind the ears, small on the forehead pair next to it
        if (!closed) {
            val b = l % 4.7
            if (b < 0.3) v += (if (c == 0 || c == 3) -120.0 else -25.0) * sin(2 * PI * b / 0.3)
        }
        // a jaw clench on the ear electrodes
        if ((c == 0 || c == 3) && l in 34.0..35.2) v += rnd.nextDouble(-90.0, 90.0)
        if (c < 4) v += erpAt(t)
        if (c == 1) v -= gazeAt(t) else if (c == 2) v += gazeAt(t) // AF7 rises looking left
        if (c < 4) v += faceAt(c, t)
        if (c == 4) v *= 0.4
        return v
    }

    private fun erpAt(t: Double): Double = synchronized(erps) {
        while (erps.isNotEmpty() && erps.first() + ERP_DELAY_S + 4 * ERP_SD_S < t) erps.removeFirst()
        var v = 0.0
        for (a in erps) { val d = (t - a - ERP_DELAY_S) / ERP_SD_S; if (d > -4 && d < 4) v += ERP_UV * exp(-d * d / 2) }
        v
    }

    /**
     * Half the forehead pair's swing at [t]: a pulse per eye movement ([PULSE_S]), up looking right, and
     * no lasting level, as the owner's band shows it (2026-12-25).
     */
    private fun gazeAt(t: Double): Double = synchronized(gazes) {
        var side = 0; var v = 0.0
        for ((s, to) in gazes) {
            val d = (t - s - PULSE_S) / (PULSE_S / 2)
            if (d > -4 && d < 4) v += (to - side) * GAZE_UV / 2 * exp(-d * d / 2)
            side = to
        }
        v
    }

    private fun faceAt(c: Int, t: Double): Double = synchronized(faces) {
        var v = 0.0
        for ((s, g) in faces) {
            val d = t - s
            if (d < 0 || d > FACE_S) continue
            val forehead = c == 1 || c == 2
            v += when (g) {
                "brows" -> if (forehead) 40 * sin(2 * PI * 70 * t) + rnd.nextDouble(-10.0, 10.0) else 0.0
                "frown" -> if (forehead) rnd.nextDouble(-25.0, 25.0) else 0.0
                "clench" -> if (!forehead) rnd.nextDouble(-90.0, 90.0) else 0.0
                "blink" -> if (d < 0.3) (if (forehead) -25.0 else -120.0) * sin(2 * PI * d / 0.3) else 0.0
                else -> 0.0
            }
        }
        v
    }

    companion object {
        const val LOOP_S = 40.0
        const val GAZE_UV = 60.0
        const val PULSE_S = 0.12
        const val REACT_S = 0.25
        const val FACE_S = 1.2
        const val ERP_UV = 3.0
        const val ERP_DELAY_S = 0.3
        const val ERP_SD_S = 0.06
        fun eegPacket(seq: Int, uv: DoubleArray): ByteArray {
            val p = ByteArray(20)
            p[0] = (seq shr 8).toByte(); p[1] = seq.toByte()
            val raw = IntArray(12) { ((uv[it] / MuseProtocol.EEG_UV_PER_LSB).roundToInt() + 0x800).coerceIn(0, 0xFFF) }
            for (k in 0 until 6) {
                val a = raw[2 * k]; val b = raw[2 * k + 1]; val i = 2 + 3 * k
                p[i] = (a shr 4).toByte(); p[i + 1] = (((a and 0xF) shl 4) or (b shr 8)).toByte(); p[i + 2] = b.toByte()
            }
            return p
        }

        fun ppgPacket(seq: Int, v: IntArray): ByteArray {
            val p = ByteArray(20)
            p[0] = (seq shr 8).toByte(); p[1] = seq.toByte()
            for (k in 0 until 6) { val i = 2 + 3 * k; p[i] = (v[k] shr 16).toByte(); p[i + 1] = (v[k] shr 8).toByte(); p[i + 2] = v[k].toByte() }
            return p
        }

        fun imuPacket(seq: Int, v: DoubleArray, scale: Double): ByteArray {
            val p = ByteArray(20)
            p[0] = (seq shr 8).toByte(); p[1] = seq.toByte()
            for (k in 0 until 9) { val x = (v[k] / scale).roundToInt().coerceIn(-32768, 32767); p[2 + 2 * k] = (x shr 8).toByte(); p[3 + 2 * k] = x.toByte() }
            return p
        }
    }
}
