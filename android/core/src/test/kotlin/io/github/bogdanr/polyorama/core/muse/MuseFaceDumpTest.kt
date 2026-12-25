package io.github.bogdanr.polyorama.core.muse

import java.io.File
import kotlin.math.sqrt
import kotlin.test.Test

/** `MUSE_FACE=<dir>[,<file.bin>…]`: replays recordings and writes what the face detectors saw, a line a packet, to the dir (tuning). */
class MuseFaceDumpTest {
    @Test
    fun dump() {
        val arg = System.getenv("MUSE_FACE")?.split(',') ?: return
        for (f in arg.drop(1)) {
            val m = Muse(); val evs = ArrayList<Muse.Event>(); val s = MuseSnap()
            val uvs = listOf(20.0, 24.0, 28.0, 34.0, 40.0); val gs = uvs.map { MuseGlance(minUv = it) }
            File(arg[0], File(f).name.removeSuffix(".bin") + ".csv").printWriter().use { w ->
                w.println("t,gaze,brows,clench,blink_s,big,fore,ear,gyro,yaw,pitch,fit,hum,g20,g24,g28,g34,g40,ev")
                Recording.read(File(f).inputStream()) { t, u, p ->
                    evs.clear(); m.feed(u, p, t.toLong(), evs)
                    if (u == MuseProtocol.GYRO) { val g = m.pose.gyro; if (g[0] * g[0] + g[1] * g[1] + g[2] * g[2] > MuseGlance.TURN_DPS * MuseGlance.TURN_DPS) gs.forEach { it.headMoving() } }
                    if (u == MuseProtocol.EEG[3]) {
                        gs.forEach { it.update(m.history, true, null) }
                        m.snap(s, t.toLong())
                        val c = m.eeg.ch; val g = m.pose.gyro
                        w.println(listOf(t, s.gaze, if (s.brows) 1 else 0, if (s.clenching) 1 else 0, "%.2f".format(m.eeg.sinceBlinkS.coerceAtMost(99.0)), if (m.eeg.bigSwing) 1 else 0,
                            "%.1f".format((c[1].emgRms + c[2].emgRms) / 2), "%.1f".format((c[0].emgRms + c[3].emgRms) / 2), "%.1f".format(sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])),
                            "%.1f".format(s.yaw), "%.1f".format(s.pitch), s.fit.take(4).joinToString("") { it.ordinal.toString() }, "%.0f".format(s.hum.take(4).max()),
                            gs.joinToString(",") { it.gaze.toInt().toString() }, evs.filter { it !is Muse.Event.Beat && it !is Muse.Event.Control }.joinToString("+") { it.name }).joinToString(","))
                    }
                }
            }
        }
    }
}
