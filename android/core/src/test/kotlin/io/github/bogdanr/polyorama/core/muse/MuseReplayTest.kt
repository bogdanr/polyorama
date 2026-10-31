package io.github.bogdanr.polyorama.core.muse

import java.io.File
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Muse plan v1, MU0: replays a raw session recorded on a unit (`POST /api/muse/record`) and prints
 * what the thresholds are tuned from. Runs only when `MUSE_REC=<file.bin>` is set:
 *   MUSE_REC=/mnt/nvme0n1p6/hy300/spike/muse-…/x.bin hy300-build :core:test --tests '*MuseReplayTest*'
 * Recordings hold a person's signals: they stay in spike/, never in git.
 */
class MuseReplayTest {
    @Test
    fun replay() {
        val path = System.getenv("MUSE_REC") ?: return
        val m = Muse()
        val heartUp = MuseHeart(invert = false)
        val evs = ArrayList<Muse.Event>()
        val timeline = ArrayList<String>()
        val spreads = Array(4) { ArrayList<Double>() }
        val fits = Array(4) { IntArray(4) }
        val bpm = ArrayList<Pair<Int, Double>>()
        val bpmUp = ArrayList<Pair<Int, Double>>()
        val accSum = DoubleArray(3); var accN = 0
        val gyroSq = DoubleArray(3)
        val emg = Array(2) { ArrayList<Double>() }
        val ppgIr = ArrayList<Double>()
        var lastSec = -1
        var tEnd = 0
        val buf = DoubleArray(12)
        Recording.read(File(path).inputStream()) { t, u, p ->
            val before = evs.size
            m.feed(u, p, t.toLong(), evs)
            for (e in evs.subList(before, evs.size)) if (e !is Muse.Event.Beat && e !is Muse.Event.Control) timeline += "%.2f %s".format(t / 1000.0, e.name)
            if (u == MuseProtocol.PPG[1] && MuseProtocol.ppg(p, buf)) for (k in 0 until 6) { heartUp.add(buf[k]); ppgIr += buf[k] }
            if (u == MuseProtocol.ACCEL && MuseProtocol.imu(p, MuseProtocol.ACCEL_G_PER_LSB, buf)) {
                for (k in 0 until 3) for (a in 0..2) accSum[a] += buf[3 * k + a]; accN += 3
            }
            if (u == MuseProtocol.GYRO && MuseProtocol.imu(p, MuseProtocol.GYRO_DPS_PER_LSB, buf)) {
                for (k in 0 until 3) for (a in 0..2) gyroSq[a] += buf[3 * k + a] * buf[3 * k + a]
            }
            if (u == MuseProtocol.EEG[3]) { emg[0] += m.eeg.ch[0].emgRms; emg[1] += m.eeg.ch[3].emgRms }
            val sec = t / 1000
            if (sec != lastSec && m.eeg.ch[0].spread > 0) {
                lastSec = sec
                for (i in 0 until 4) { spreads[i] += m.eeg.ch[i].spread; fits[i][m.eeg.ch[i].fit.ordinal]++ }
                bpm += sec to m.heart.bpm; bpmUp += sec to heartUp.bpm
            }
            tEnd = t
        }
        fun pct(xs: List<Double>, q: Double) = xs.sorted().let { if (it.isEmpty()) 0.0 else it[((it.size - 1) * q).toInt()] }
        println("=== ${File(path).name}: ${tEnd / 1000} s, ${m.packets} packets, lost ${"%.2f".format(m.lostPct)} %, battery ${m.batteryPct}")
        for (i in 0 until 4) {
            val s = spreads[i]
            println("${MuseProtocol.EEG_NAMES[i]}: spread µV p10 %.1f p50 %.1f p90 %.1f max %.1f | fit off/poor/ok/good %s".format(
                pct(s, .1), pct(s, .5), pct(s, .9), s.maxOrNull() ?: 0.0, fits[i].toList()))
        }
        for ((j, n) in listOf("TP9", "TP10").withIndex()) println("$n emg rms p50 %.1f p90 %.1f p99 %.1f".format(pct(emg[j], .5), pct(emg[j], .9), pct(emg[j], .99)))
        println("events: " + evs.filter { it !is Muse.Event.Beat && it !is Muse.Event.Control }.groupingBy { it.name }.eachCount())
        println("beats: ${evs.count { it is Muse.Event.Beat }}")
        println("timeline: " + timeline.joinToString(", "))
        println("bpm (dip = beat) every 10 s: " + bpm.filter { it.first % 10 == 0 }.joinToString { "%d:%.0f".format(it.first, it.second) })
        println("bpm (peak = beat) every 10 s: " + bpmUp.filter { it.first % 10 == 0 }.joinToString { "%d:%.0f".format(it.first, it.second) })
        println("ppg ir: min %.0f p50 %.0f max %.0f".format(ppgIr.minOrNull() ?: 0.0, pct(ppgIr, .5), ppgIr.maxOrNull() ?: 0.0))
        println("accel mean g: x %.2f y %.2f z %.2f".format(accSum[0] / accN, accSum[1] / accN, accSum[2] / accN))
        println("gyro rms °/s: x %.1f y %.1f z %.1f".format(sqrt(gyroSq[0] / accN), sqrt(gyroSq[1] / accN), sqrt(gyroSq[2] / accN)))
        println("final pose: pitch %.1f roll %.1f yaw %.1f; bands %s; calm %.2f focus %.2f".format(
            m.pose.pitch, m.pose.roll, m.pose.yaw, Band.entries.map { "%s %.2f".format(it.id, m.eeg.rel[it.ordinal]) }, m.eeg.calm, m.eeg.focus))
    }
}
