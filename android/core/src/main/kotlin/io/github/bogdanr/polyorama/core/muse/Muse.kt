package io.github.bogdanr.polyorama.core.muse

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Everything the headband sends, decoded and processed (Muse plan v1, MU1). Feed it each GATT
 * notification with [feed]; read it through [snap]. Plain Kotlin and single-threaded: the agent's
 * MuseHub serialises calls, host tests and [Recording] replays drive it directly.
 */
class Muse {
    val eeg = MuseEeg()
    val heart = MuseHeart()
    val pose = MusePose()

    /** Display rings: [TRACE_S] seconds of the filtered EEG (5 channels), pulse wave, accel and gyro. */
    val eegTrace = Array(5) { DoubleArray(TRACE_S * MuseProtocol.EEG_HZ) }
    val eegPos = IntArray(5)
    val imuTrace = Array(6) { DoubleArray(TRACE_S * MuseProtocol.IMU_HZ) }
    var imuPos = 0; private set
    val ppgRaw = DoubleArray(3)

    var batteryPct = -1.0; private set
    var temperature = 0; private set
    /** Last JSON line from the control characteristic (version, status). */
    var control: String? = null; private set
    val gaps = HashMap<String, MuseProtocol.SeqGaps>()
    /** Packets dropped because they repeated the one before (should stay 0). */
    var repeats = 0L; private set
    var packets = 0L; private set
    /** ms (caller's clock) of the last packet of each kind: eeg, ppg, imu. */
    var lastEegMs = 0L; private set
    var lastPpgMs = 0L; private set
    var lastImuMs = 0L; private set

    private val buf = DoubleArray(12)
    private val acc = DoubleArray(9)
    private var accFresh = false
    private val ctl = MuseProtocol.ControlReader()

    sealed class Event(val name: String) {
        class Eeg(val e: MuseEeg.Event) : Event(e.name)
        class Pose(val g: MusePose.Gesture) : Event(g.name)
        object Beat : Event("beat")
        class Control(val json: String) : Event("control")
    }

    /** One notification from characteristic [uuid] at [tMs]; events found go into [out]. */
    fun feed(uuid: String, p: ByteArray, tMs: Long, out: MutableList<Event>? = null) {
        packets++
        val u = uuid.lowercase()
        if (u == MuseProtocol.CONTROL) {
            ctl.feed(p)?.let { control = it; out?.add(Event.Control(it)) }
            return
        }
        val sq = MuseProtocol.seq(p)
        val gp = gaps.getOrPut(u) { MuseProtocol.SeqGaps() }
        // a repeated packet would play every sample twice: time at half speed for every detector
        if (gp.repeat(sq)) { repeats++; return }
        gp.add(sq)
        val ei = MuseProtocol.EEG.indexOf(u)
        if (ei >= 0) {
            if (!MuseProtocol.eeg(p, buf)) return
            val evs = if (out != null) ArrayList<MuseEeg.Event>(2) else null
            eeg.addPacket(ei, buf, events = evs)
            evs?.forEach { out?.add(Event.Eeg(it)) }
            val tr = eegTrace[ei]
            for (k in 0 until MuseProtocol.EEG_PER_PACKET) {
                // the filtered value of each sample: the channel ring holds the last 12
                val c = eeg.ch[ei]
                tr[eegPos[ei]] = c.ring[(c.pos - MuseProtocol.EEG_PER_PACKET + k + EegChannel.WINDOW) % EegChannel.WINDOW]
                eegPos[ei] = (eegPos[ei] + 1) % tr.size
            }
            lastEegMs = tMs
            return
        }
        val pi = MuseProtocol.PPG.indexOf(u)
        if (pi >= 0) {
            if (!MuseProtocol.ppg(p, buf)) return
            ppgRaw[pi] = buf[MuseProtocol.PPG_PER_PACKET - 1]
            if (pi == 1) for (k in 0 until MuseProtocol.PPG_PER_PACKET) if (heart.add(buf[k])) out?.add(Event.Beat)
            lastPpgMs = tMs
            return
        }
        when (u) {
            MuseProtocol.ACCEL -> { if (MuseProtocol.imu(p, MuseProtocol.ACCEL_G_PER_LSB, acc)) accFresh = true }
            MuseProtocol.GYRO -> {
                if (!accFresh || !MuseProtocol.imu(p, MuseProtocol.GYRO_DPS_PER_LSB, buf)) return
                for (k in 0 until MuseProtocol.IMU_PER_PACKET) {
                    val j = 3 * k
                    pose.add(acc[j], acc[j + 1], acc[j + 2], buf[j], buf[j + 1], buf[j + 2])?.let { out?.add(Event.Pose(it)) }
                    for (a in 0..2) { imuTrace[a][imuPos] = pose.accel[a]; imuTrace[3 + a][imuPos] = pose.gyro[a] }
                    val g = pose.gyro
                    if (g[0] * g[0] + g[1] * g[1] + g[2] * g[2] > MuseEeg.MOVING_DPS * MuseEeg.MOVING_DPS) eeg.headMoving()
                    imuPos = (imuPos + 1) % imuTrace[0].size
                }
                lastImuMs = tMs
            }
            MuseProtocol.TELEMETRY -> MuseProtocol.telemetry(p)?.let { batteryPct = it.batteryPct; temperature = it.temperature }
        }
    }

    /** Lost packets over all streams, %. */
    val lostPct: Double get() {
        var l = 0L; var n = 0L
        for (g in gaps.values) { l += g.lost; n += g.packets + g.lost }
        return if (n == 0L) 0.0 else 100.0 * l / n
    }

    fun reset() {
        eeg.reset(); heart.reset(); pose.reset(); gaps.clear(); packets = 0; repeats = 0; accFresh = false
        eegTrace.forEach { it.fill(0.0) }; imuTrace.forEach { it.fill(0.0) }
    }

    /** Copies the state readers need into [s] (render threads keep their own [MuseSnap]). */
    fun snap(s: MuseSnap, nowMs: Long) {
        for (i in 0 until 5) { System.arraycopy(eegTrace[i], 0, s.eeg[i], 0, eegTrace[i].size); s.eegPos[i] = eegPos[i] }
        for (i in 0 until 6) System.arraycopy(imuTrace[i], 0, s.imu[i], 0, imuTrace[i].size)
        s.imuPos = imuPos
        System.arraycopy(heart.wave, 0, s.pulse, 0, heart.wave.size)
        s.pulsePos = heart.pos
        for (i in 0 until 5) { s.fit[i] = eeg.ch[i].fit; s.spread[i] = eeg.ch[i].spread }
        System.arraycopy(eeg.rel, 0, s.rel, 0, s.rel.size)
        System.arraycopy(eeg.absLog, 0, s.absLog, 0, s.absLog.size)
        for (i in 0 until 4) System.arraycopy(eeg.ch[i].spectrum, 0, s.spectrum[i], 0, s.spectrum[i].size)
        s.calm = eeg.calm; s.focus = eeg.focus; s.baselineLeftS = eeg.baselineLeftS; s.clenching = eeg.clenching
        for (i in 0 until 4) s.emg[i] = if (eeg.ch[i].fit == Fit.OFF) Double.NaN else eeg.ch[i].emgRms
        s.alphaTp = eeg.alphaTp; s.bandsN = eeg.bandsN
        System.arraycopy(heart.logT, 0, s.ibiT, 0, MuseHeart.LOG); System.arraycopy(heart.logIbi, 0, s.ibi, 0, MuseHeart.LOG)
        s.ibiN = heart.logN; s.heartNowS = heart.nowS
        s.bpm = heart.bpm; s.rmssd = heart.rmssd; s.beatPhase = heart.phase; s.sinceBeatS = heart.sinceBeatS; s.heartLocked = heart.locked
        s.pitch = pose.pitch; s.roll = pose.roll; s.yaw = pose.yaw; s.motion = pose.motion
        s.pitchRate = pose.gyro[1]; s.rollRate = pose.gyro[0]; s.yawRate = pose.gyro[2]; s.imuAgeMs = nowMs - lastImuMs
        s.batteryPct = batteryPct; s.lostPct = lostPct
        s.eegLive = nowMs - lastEegMs < LIVE_MS; s.ppgLive = nowMs - lastPpgMs < LIVE_MS; s.imuLive = nowMs - lastImuMs < LIVE_MS
    }

    companion object {
        const val TRACE_S = 4
        const val LIVE_MS = 1500L
    }
}

/** A copy of [Muse]'s state for one reader (no allocation per frame). */
class MuseSnap {
    val eeg = Array(5) { DoubleArray(Muse.TRACE_S * MuseProtocol.EEG_HZ) }
    val eegPos = IntArray(5)
    val imu = Array(6) { DoubleArray(Muse.TRACE_S * MuseProtocol.IMU_HZ) }
    var imuPos = 0
    val pulse = DoubleArray(MuseHeart.WAVE)
    var pulsePos = 0
    val fit = Array(5) { Fit.OFF }
    val spread = DoubleArray(5)
    val rel = DoubleArray(Band.entries.size)
    val absLog = DoubleArray(Band.entries.size)
    /** Per scalp channel, 1 Hz bins 0..128. */
    val spectrum = Array(4) { DoubleArray(EegChannel.WINDOW / 2 + 1) }
    var calm = 0.5; var focus = 0.5; var baselineLeftS = 0.0; var clenching = false
    /** > 30 Hz RMS per scalp electrode, µV (muscle: jaw, temples, forehead); NaN where it is off. */
    val emg = DoubleArray(4)
    var alphaTp = Double.NaN; var bandsN = 0L
    /** Accepted beats ([MuseHeart.logT] clock, [heartNowS] = now on it), [ibiN] counts all. */
    val ibiT = DoubleArray(MuseHeart.LOG); val ibi = DoubleArray(MuseHeart.LOG); var ibiN = 0L; var heartNowS = 0.0
    var bpm = 0.0; var rmssd = 0.0; var beatPhase = 0.0; var sinceBeatS = Double.POSITIVE_INFINITY; var heartLocked = false
    var pitch = 0.0; var roll = 0.0; var yaw = 0.0; var motion = 0.0
    /** °/s now, and how old the last IMU packet is: readers draw the pose ahead to the frame time. */
    var pitchRate = 0.0; var rollRate = 0.0; var yawRate = 0.0; var imuAgeMs = 0L
    var batteryPct = -1.0; var lostPct = 0.0
    var eegLive = false; var ppgLive = false; var imuLive = false

    /** All four scalp electrodes good. */
    val allGood get() = (0 until 4).all { fit[it] == Fit.GOOD }
}

/**
 * Raw sessions for replay (MU1): every notification as (ms since start, characteristic index in
 * [CHARS], bytes). Small (~25 KB/s), decoded by the same [Muse.feed] on the host.
 */
object Recording {
    private const val MAGIC = 0x4D555345 // "MUSE"
    val CHARS: List<String> = listOf(MuseProtocol.CONTROL) + MuseProtocol.EEG + MuseProtocol.PPG +
        listOf(MuseProtocol.ACCEL, MuseProtocol.GYRO, MuseProtocol.TELEMETRY)

    class Writer(out: OutputStream) : AutoCloseable {
        private val d = DataOutputStream(out.buffered())
        init { d.writeInt(MAGIC); d.writeInt(1) }
        fun add(tMs: Int, uuid: String, p: ByteArray) {
            val i = CHARS.indexOf(uuid.lowercase()); if (i < 0) return
            d.writeInt(tMs); d.writeByte(i); d.writeByte(p.size); d.write(p)
        }
        override fun close() = d.close()
    }

    /** Calls [each] for every record in order. */
    fun read(input: InputStream, each: (tMs: Int, uuid: String, p: ByteArray) -> Unit) {
        val d = DataInputStream(input.buffered())
        require(d.readInt() == MAGIC) { "not a Muse recording" }
        d.readInt()
        while (true) {
            val t = try { d.readInt() } catch (_: EOFException) { return }
            val i = d.readUnsignedByte(); val n = d.readUnsignedByte()
            val p = ByteArray(n); d.readFully(p)
            each(t, CHARS[i], p)
        }
    }
}
