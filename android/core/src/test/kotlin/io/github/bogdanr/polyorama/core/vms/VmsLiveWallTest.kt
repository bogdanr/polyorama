package io.github.bogdanr.polyorama.core.vms

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Plays a phone's part against a real wall, over the real network: for looking into a room whose link misbehaves.
 * It does nothing unless `VMS_LIVE_WALL` names a wall that runs VMS-1 (its address, as the phone app would be paired
 * with it):
 *
 *     VMS_LIVE_WALL=<address> hy300-build -q :core:cleanTest :core:test --tests '*VmsLiveWall*' -i
 *
 * It draws on the last drum voice's row of the room's instrument and puts the row back as it was. The link's key is
 * asked from the wall like a phone asks it, and never shown.
 */
class VmsLiveWallTest {
    private class Clock : SynthPort {
        private val t0 = System.nanoTime()
        override fun send(wire: String) = Unit
        override fun sendAt(atMs: Long, wire: String) = Unit
        override fun nowMs() = 5000 + (System.nanoTime() - t0) / 1_000_000
        override fun heardMs() = nowMs()
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = nowMs() * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
    }

    private class Join(val running: Boolean, val host: String, val port: Int, val key: ByteArray, val relayed: Int, val members: Int)

    private fun join(wall: String): Join {
        val c = URL("http://$wall:8400/api/vms/join").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 4000; c.readTimeout = 4000
        val j = c.inputStream.bufferedReader().readText()
        fun text(k: String) = Regex("\"$k\"\\s*:\\s*\"([^\"]*)\"").find(j)?.groupValues?.get(1)
        fun number(k: String) = Regex("\"$k\"\\s*:\\s*(-?\\d+)").find(j)?.groupValues?.get(1)?.toInt() ?: 0
        val hex = text("key").orEmpty()
        return Join(j.contains("\"running\":true"), text("host")?.ifEmpty { wall } ?: wall, number("port").takeIf { it > 0 } ?: VmsLink.PORT,
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, number("relayed"), number("members"))
    }

    /** A phone of the room: its instrument, its link to the wall that is heard, and a thread that keeps both going. */
    private inner class Phone(j: Join) {
        val vms = VmsInstrument(Clock()).also { it.init() }
        private lateinit var link: VmsLink
        private val socket = VmsSocket(0) { from, data, n -> link.receive(from, data, n) }
        private val host = InetSocketAddress(InetAddress.getByName(j.host), j.port)
        @Volatile private var on = true
        init {
            link = VmsLink(java.util.Random().nextInt() or 1, j.key, { -1 }, Clock(), socket::send, { listOf(host) })
            link.vms = vms
            Thread { while (on) { vms.pump(); link.tick(); Thread.sleep(10) } }.apply { isDaemon = true; start() }
        }
        val linked get() = link.role == VmsLink.Role.MIRROR
        fun row(v: DrumVoice) = (0 until DrumPattern.STEPS).map { vms.drums.pattern[v, it] }
        fun close() { on = false; Thread.sleep(30); socket.close() }
    }

    private fun wait(ms: Long, until: () -> Boolean = { false }): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (until()) return true; Thread.sleep(20) }
        return until()
    }

    private fun http(method: String, url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 4000; c.readTimeout = 4000
        return c.inputStream.bufferedReader().readText()
    }

    /**
     * How loud the room's instrument leaves the wall that is heard (`VMS_LIVE_LEVEL=1` as well): the engine's highest
     * sample over a few bars, 1 = full scale. A beat that is not playing is played for it without a sound in the room
     * (the wall's output is gated meanwhile; a debug build's `/api/dev/synth-mute`) and stopped again.
     */
    @Test fun howLoudTheInstrumentLeavesTheWall() {
        val wall = System.getenv("VMS_LIVE_WALL")?.takeIf { it.isNotBlank() } ?: return
        if (System.getenv("VMS_LIVE_LEVEL") != "1") return
        val j = join(wall)
        assertTrue(j.running, "VMS-1 is not up on $wall")
        val a = Phone(j)
        var gated = false
        try {
            assertTrue(wait(4000) { a.linked }, "the phone was not taken into the room")
            wait(600)
            val was = a.vms.clock.playing
            if (!was) { http("POST", "http://${j.host}:8400/api/dev/synth-mute?on=1"); gated = true; a.vms.play(true) }
            var peak = 0.0
            val end = System.currentTimeMillis() + 4000
            while (System.currentTimeMillis() < end) {
                Regex("\"out_peak\"\\s*:\\s*([0-9.]+)").find(http("GET", "http://${j.host}:8400/api/audio"))?.let { peak = maxOf(peak, it.groupValues[1].toDouble()) }
                Thread.sleep(60)
            }
            if (!was) { a.vms.play(false); wait(700) }
            println("live: the instrument's highest sample on ${j.host} over four seconds of ${if (was) "what was playing" else "its beat (played without a sound)"}: $peak of full scale")
            assertTrue(peak > 0.0, "nothing was measured")
        } finally {
            if (gated) http("POST", "http://${j.host}:8400/api/dev/synth-mute?on=0")
            a.close()
        }
    }

    @Test fun aPhonesStrokesReachTheWallThatIsHeardAndStay() {
        val wall = System.getenv("VMS_LIVE_WALL")?.takeIf { it.isNotBlank() } ?: return
        val before = join(wall)
        assertTrue(before.running, "VMS-1 is not up on $wall")
        println("live: the wall that is heard is ${before.host}, it sends to ${before.members} devices")
        val voice = DrumVoice.PERC
        val a = Phone(before)
        val b = Phone(before)                       // a second one, to see what the room has without having done it
        try {
            assertTrue(wait(4000) { a.linked && b.linked }, "the phones were not taken into the room")
            wait(600)
            val was = b.row(voice)
            println("live: both follow the wall; the row was ${was.joinToString("") { if (it == DrumPattern.OFF) "." else "x" }}")
            assertEquals(was, a.row(voice))

            // one touch: it is on the other phone within a moment, and still on this one seconds later
            val step = was.indexOf(DrumPattern.OFF).coerceAtLeast(0)
            val t0 = System.nanoTime()
            a.vms.gridTouch(voice.ordinal, step)
            val wanted = a.vms.drums.pattern[voice, step]
            assertTrue(wait(2000) { b.vms.drums.pattern[voice, step] == wanted }, "a touch did not reach the room")
            println("live: one touch was in the room after ${(System.nanoTime() - t0) / 1_000_000} ms")
            wait(2500)
            assertEquals(wanted, a.vms.drums.pattern[voice, step], "the phone was put back")
            a.vms.gridTouch(voice.ordinal, step)    // and back
            assertTrue(wait(2000) { b.row(voice) == was }, "the touch back did not reach the room")

            // a stroke along the whole row as fast as a hand never is, then a wipe along it: each arrives whole
            val t1 = System.nanoTime()
            a.vms.gridTouch(voice.ordinal, 0)
            val lays = a.vms.drums.pattern[voice, 0] != DrumPattern.OFF
            for (s in 1 until DrumPattern.STEPS) a.vms.gridDrag(voice.ordinal, s)
            for (k in 1..40) a.vms.set(VmsFocus.Grid, 15 / 15.0)
            val drawn = a.row(voice)
            assertTrue(wait(3000) { b.row(voice) == drawn }, "a stroke did not arrive whole: ${b.row(voice)}")
            println("live: a stroke of 16 steps and 40 more things done at once were in the room after ${(System.nanoTime() - t1) / 1_000_000} ms (it ${if (lays) "laid hits" else "wiped"})")
            wait(2500)
            assertEquals(drawn, a.row(voice), "the phone was put back")

            // the row as it was
            for (s in 0 until DrumPattern.STEPS) if (a.vms.drums.pattern[voice, s] != was[s]) { a.vms.gridTouch(voice.ordinal, s); wait(40) }
            assertTrue(wait(3000) { b.row(voice) == was && a.row(voice) == was }, "the row was not put back: ${b.row(voice)}")
            val after = join(wall)
            println("live: the row is as it was; the wall did ${after.relayed - before.relayed} things for the phones")
        } finally { a.close(); b.close() }
    }
}
