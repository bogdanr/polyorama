package io.github.bogdanr.polyorama.core.cast

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WfdTest {
    private fun msg(vararg lines: String, body: String = "") =
        Rtsp.read((lines.joinToString("\r\n") + "\r\n" + (if (body.isEmpty()) "" else "Content-Length: ${body.length}\r\n") + "\r\n" + body).byteInputStream())!!

    // What a Galaxy S25 Ultra said to p3 on 2026-12-22.
    private val m1 = msg("OPTIONS * RTSP/1.0", "CSeq: 1", "Server: AllShareCast/Galaxy/Android17", "Require: org.wfa.wfd1.0")
    private val m3 = msg("GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 2", "Content-Type: text/parameters",
        body = "wfd_video_formats\r\nwfd_audio_codecs\r\nwfd_uibc_capability\r\nwfd_client_rtp_ports\r\nwfd_content_protection\r\n" +
            "wfd_sec_screensharing\r\nwfd_sec_portrait_display\r\nwfd_sec_rotation\r\nwfd_sec_hw_rotation\r\nwfd_sec_framerate\r\n")
    private val m4 = msg("SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 3", "Content-Type: text/parameters",
        body = "wfd_video_formats: 00 00 02 04 00000080 00000000 00000000 00 0000 0000 00 none none\r\nwfd_audio_codecs: AAC 00000001 00\r\n" +
            "wfd_presentation_URL: rtsp://192.168.49.1/wfd1.0/streamid=0 none\r\nwfd_client_rtp_ports: RTP/AVP/UDP;unicast 45800 0 mode=play\r\n")
    private val m5 = msg("SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 4", "Content-Type: text/parameters", body = "wfd_trigger_method: SETUP\r\n")

    private class Talk {
        val sent = ArrayList<String>()
        var plays = 0
        var end: String? = null
        val pressed = ArrayList<WfdSink.Volume>()
        val sink = WfdSink(45800, send = { sent += it }, onPlay = { plays++ }, onEnd = { end = it }, onVolume = { pressed += it })
        fun last() = Rtsp.read(sent.last().byteInputStream())!!
    }

    private fun played() = Talk().apply {
        listOf(m1, m3, m4, m5).forEach { sink.on(it) }
        sink.on(msg("RTSP/1.0 200 OK", "CSeq: ${last().cseq}", "Session: 1804289383;timeout=30", "Transport: RTP/AVP/UDP;unicast;client_port=45800-45801;server_port=19000-19001"))
        sink.on(msg("RTSP/1.0 200 OK", "CSeq: ${last().cseq}", "Session: 1804289383;timeout=30"))
    }

    @Test fun aGalaxyIsAnsweredUntilItPlays() {
        val t = Talk()
        t.sink.on(m1)
        assertEquals(2, t.sent.size)
        assertTrue(t.sent[0].startsWith("RTSP/1.0 200 OK\r\nCSeq: 1\r\nPublic: org.wfa.wfd1.0"))
        assertTrue(t.sent[1].startsWith("OPTIONS * RTSP/1.0"))
        t.sink.on(msg("RTSP/1.0 200 OK", "CSeq: 1", "Public: org.wfa.wfd1.0, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER"))
        assertEquals(2, t.sent.size)

        t.sink.on(m3)
        val can = t.last()
        assertEquals(2, can.cseq)
        assertEquals(setOf("wfd_video_formats", "wfd_audio_codecs", "wfd_uibc_capability", "wfd_client_rtp_ports", "wfd_content_protection"), can.params.keys)
        assertEquals("none", can.params["wfd_content_protection"])
        assertEquals("RTP/AVP/UDP;unicast 45800 0 mode=play", can.params["wfd_client_rtp_ports"])

        t.sink.on(m4)
        assertEquals(200, t.last().status)
        t.sink.on(m5)
        assertEquals("SETUP rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0", t.last().first)
        assertEquals(0, t.plays)
        t.sink.on(msg("RTSP/1.0 200 OK", "CSeq: ${t.last().cseq}", "Session: 1804289383;timeout=30"))
        assertEquals("PLAY rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0", t.last().first)
        assertEquals("1804289383", t.last().headers["session"])
        t.sink.on(msg("RTSP/1.0 200 OK", "CSeq: ${t.last().cseq}", "Session: 1804289383;timeout=30"))
        assertEquals(1, t.plays)
        assertNull(t.end)
    }

    @Test fun theCheckEvery25SecondsGetsAnEmptyYes() {
        val t = played()
        t.sink.on(msg("GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 5", "Session: 1804289383", "Content-Type: text/parameters", body = "\r\n"))
        assertEquals("RTSP/1.0 200 OK\r\nCSeq: 5\r\n\r\n", t.sent.last())
        assertEquals(1, t.plays)
    }

    @Test fun aRefusedFreshPictureIsNotAskedForAgain() {
        val t = played()
        t.sink.keyframe()
        assertEquals("wfd_idr_request\r\n", t.last().body)
        val n = t.sent.size
        t.sink.on(msg("RTSP/1.0 400 Bad Request", "CSeq: ${t.last().cseq}"))
        t.sink.keyframe()
        assertEquals(n, t.sent.size)
        assertNull(t.end)
    }

    @Test fun theVolumeButtonsOfAGalaxyAreTheWalls() {
        val t = played()
        t.sink.volume(45, false)
        assertEquals("SET_PARAMETER", t.last().method)
        assertEquals("1804289383", t.last().headers["session"])
        assertEquals("wfd_sec_volume_support: set\r\nwfd_sec_volume_status: 0 100 45\r\n", t.last().body)
        t.sink.on(msg("RTSP/1.0 200 OK", "CSeq: ${t.last().cseq}"))
        for ((n, w) in listOf("up", "down", "mute_toggle=1", "mute_toggle=0", "sideways").withIndex()) {
            t.sink.on(msg("SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: ${20 + n}", "Content-Type: text/parameters", body = "wfd_sec_volume_control: $w\r\n"))
            assertEquals(200 to 20 + n, t.last().status to t.last().cseq)
        }
        assertEquals(listOf(WfdSink.Volume.UP, WfdSink.Volume.DOWN, WfdSink.Volume.MUTE, WfdSink.Volume.UNMUTE), t.pressed)
        t.sink.volume(50, true)
        assertEquals("wfd_sec_volume_status: 0 100 50 mute\r\n", t.last().body)
        val n = t.sent.size
        t.sink.on(msg("RTSP/1.0 400 Bad Request", "CSeq: ${t.last().cseq}"))
        t.sink.volume(55, false)
        assertEquals(n, t.sent.size)
        assertNull(t.end)
    }

    @Test fun anotherPhoneIsNotToldTheVolume() {
        val t = Talk()
        t.sink.on(m1)
        t.sink.on(msg("GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 2", body = "wfd_video_formats\r\nwfd_audio_codecs\r\n"))
        listOf(m4, m5).forEach { t.sink.on(it) }
        repeat(2) { t.sink.on(msg("RTSP/1.0 200 OK", "CSeq: ${t.last().cseq}", "Session: 7")) }
        assertEquals(1, t.plays)
        val n = t.sent.size
        t.sink.volume(45, false)
        assertEquals(n, t.sent.size)
    }

    @Test fun thePhoneStops() {
        val t = played()
        t.sink.on(msg("SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 9", body = "wfd_trigger_method: TEARDOWN\r\n"))
        assertEquals("TEARDOWN", t.last().method)
        assertEquals("the phone stopped", t.end)
    }

    @Test fun aRefusedSetupEnds() {
        val t = Talk()
        listOf(m1, m3, m4, m5).forEach { t.sink.on(it) }
        t.sink.on(msg("RTSP/1.0 461 Unsupported Transport", "CSeq: ${t.last().cseq}"))
        assertEquals("SETUP 461", t.end)
    }

    @Test fun twoMessagesInOneStream() {
        val s = "OPTIONS * RTSP/1.0\r\nCSeq: 1\r\n\r\nSET_PARAMETER x RTSP/1.0\r\ncseq: 2\r\ncontent-length: 5\r\n\r\na: b\n".byteInputStream()
        assertEquals("OPTIONS", Rtsp.read(s)!!.method)
        val b = Rtsp.read(s)!!
        assertEquals(2 to "b", b.cseq to b.params["a"])
        assertNull(Rtsp.read(s))
        assertNull(Rtsp.read("GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n".byteInputStream()))
    }

    @Test fun onlyAQuestionAboutMirroringShowsTheWall() {
        fun mdns(flags: Int, vararg names: String): ByteArray {
            val b = java.io.ByteArrayOutputStream()
            b.write(byteArrayOf(0, 0, flags.toByte(), 0, 0, 1, 0, 0, 0, 0, 0, 0))
            for (n in names) { b.write(n.length); b.write(n.toByteArray()) }
            b.write(byteArrayOf(0, 0, 12, 0, 1))
            return b.toByteArray()
        }
        val asked = mdns(0, "_674A0243", "_sub", "_googlecast", "_tcp", "local")
        assertTrue(MirrorSearch.isQuestion(asked, asked.size))
        val answered = mdns(0x84, "_674A0243", "_sub", "_googlecast", "_tcp", "local")
        assertFalse(MirrorSearch.isQuestion(answered, answered.size))
        val other = mdns(0, "_CC1AD845", "_sub", "_googlecast", "_tcp", "local")
        assertFalse(MirrorSearch.isQuestion(other, other.size))
        assertFalse(MirrorSearch.isQuestion(ByteArray(3), 3))
    }

    // ---- the stream

    private val counts = HashMap<Int, Int>()

    /** [data] as transport packets of [pid]. */
    private fun ts(pid: Int, data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var at = 0
        while (at < data.size) {
            val n = minOf(184, data.size - at)
            val p = ByteArray(188) { 0xFF.toByte() }
            val cc = counts.merge(pid, 1) { a, _ -> (a + 1) and 15 }!! and 15
            p[0] = 0x47; p[1] = ((if (at == 0) 0x40 else 0) or (pid shr 8)).toByte(); p[2] = pid.toByte()
            val pad = 184 - n
            p[3] = ((if (pad > 0) 0x30 else 0x10) or cc).toByte()
            if (pad > 0) { p[4] = (pad - 1).toByte(); if (pad > 1) p[5] = 0 }
            data.copyInto(p, 188 - n, at, at + n)
            out += p; at += n
        }
        return out
    }

    private fun pes(id: Int, t90k: Long, body: ByteArray, said: Boolean): ByteArray {
        val n = if (said) body.size + 8 else 0
        val pts = byteArrayOf((0x21 or ((t90k shr 29) and 0x0E).toInt()).toByte(), (t90k shr 22).toByte(), (((t90k shr 14) and 0xFE).toInt() or 1).toByte(),
            (t90k shr 7).toByte(), (((t90k shl 1) and 0xFE).toInt() or 1).toByte())
        return byteArrayOf(0, 0, 1, id.toByte(), (n shr 8).toByte(), n.toByte(), 0x80.toByte(), 0x80.toByte(), 5) + pts + body
    }

    private fun tables(): List<ByteArray> {
        fun table(id: Int, body: ByteArray): ByteArray {
            val n = 5 + body.size + 4
            return byteArrayOf(0, id.toByte(), (0xB0 or (n shr 8)).toByte(), n.toByte(), 0, 1, 0xC1.toByte(), 0, 0) + body + ByteArray(4)
        }
        val pat = table(0, byteArrayOf(0, 1, 0xE1.toByte(), 0x00))
        val pmt = table(2, byteArrayOf(0xF0.toByte(), 0, 0xF0.toByte(), 0, 0x1B, 0xF0.toByte(), 0x11, 0xF0.toByte(), 0, 0x83.toByte(), 0xF1.toByte(), 0x00, 0xF0.toByte(), 0))
        return ts(0, pat) + ts(0x100, pmt)
    }

    private fun rtp(seq: Int, payload: ByteArray) =
        byteArrayOf(0x80.toByte(), 33, (seq shr 8).toByte(), seq.toByte(), 0, 0, 0, 0, 0, 0, 0, 0) + payload

    private class Got {
        val pictures = ArrayList<Pair<Long, ByteArray>>()
        val sound = ArrayList<Pair<Long, ByteArray>>()
        var damage = 0
        val stream = WfdStream({ d, n, t -> pictures += t to d.copyOf(n) }, { d, o, n, t -> sound += t to d.copyOfRange(o, o + n) }, { damage++ })
        val order = RtpOrder(stream::feed) { stream.lost() }
        fun take(p: ByteArray) = order.packet(p, p.size)
    }

    private val pictures = List(6) { i -> Random(i).nextBytes(3_000 + 2_111 * i) }
    private val sound = List(6) { i -> Random(100 + i).nextBytes(1_920) }

    /** A stream of six pictures with their sound, seven transport packets in each RTP packet, numbered across 65535 -> 0. */
    private fun stream(): List<ByteArray> {
        counts.clear()
        val packets = tables() + (0 until 6).flatMap { i ->
            ts(0x1011, pes(0xE0, 1_500L * i + (1L shl 32), pictures[i], said = i % 2 == 0)) +
                ts(0x1100, pes(0xBD, 1_500L * i, byteArrayOf(0xA0.toByte(), 6, 0, 0x11) + sound[i], said = true))
        }
        return packets.chunked(7).mapIndexed { i, c -> rtp((65_530 + i) and 0xFFFF, c.reduce(ByteArray::plus)) }
    }

    private fun check(g: Got, want: List<Int>) {
        assertEquals(want.size, g.pictures.size)
        for ((k, i) in want.withIndex()) assertContentEquals(pictures[i], g.pictures[k].second)
    }

    @Test fun picturesAndSoundComeOutWhole() {
        val g = Got()
        stream().forEach(g::take)
        check(g, listOf(0, 1, 2, 3, 4)) // the last one's length isn't said: only a next one would end it
        assertEquals(6, g.sound.size)
        for (i in 0 until 6) assertContentEquals(sound[i], g.sound[i].second)
        assertEquals((1L shl 32) * 100 / 9, g.pictures[0].first)
        assertEquals(16_666L, g.sound[1].first)
        assertEquals("0x1b 0x83", g.stream.kinds)
        assertEquals(0, g.damage)
    }

    @Test fun packetsOutOfOrderAndTwice() {
        val g = Got()
        val s = stream().toMutableList()
        for (i in 3 until s.size - 4 step 5) { val x = s[i]; s[i] = s[i + 3]; s[i + 3] = x }
        s.add(9, s[8])
        s.forEach(g::take)
        check(g, listOf(0, 1, 2, 3, 4))
        assertEquals(0 to 0L, g.damage to g.order.missing)
    }

    @Test fun aLostPacketCostsItsPictureOnly() {
        val g = Got()
        stream().filterIndexed { i, _ -> i != 8 }.forEach(g::take)
        assertTrue(g.damage > 0)
        assertEquals(1L, g.order.missing)
        assertTrue(g.pictures.size in 3..4)
        for (p in g.pictures) assertTrue(pictures.any { it.contentEquals(p.second) }, "a damaged picture came through")
    }

    @Test fun aLongGapGoesOn() {
        val g = Got()
        val s = stream()
        g.take(s[0]); g.take(s[1])
        g.take(rtp(500, s[2].copyOfRange(12, s[2].size)))
        g.take(rtp(501, s[3].copyOfRange(12, s[3].size)))
        assertEquals(4L, g.order.packets)
        assertTrue(g.order.missing > 64)
        assertTrue(g.damage > 0)
    }

    @Test fun noise() {
        val g = Got()
        val r = Random(7)
        repeat(3_000) { val p = r.nextBytes(r.nextInt(0, 1_400)); if (p.size > 12) { p[0] = 0x80.toByte(); p[12] = 0x47 }; g.take(p) }
        stream().forEach { s -> val p = s.copyOf(); repeat(20) { p[r.nextInt(12, p.size)] = r.nextInt().toByte() }; g.take(p) }
    }

    @Test fun h264() {
        val sps = byteArrayOf(0x67, 0x64, 0, 0x20, 1, 2); val pps = byteArrayOf(0x68, 1, 2, 3)
        val key = byteArrayOf(0, 0, 0, 1, 9, 0x10, 0, 0, 0, 1) + sps + byteArrayOf(0, 0, 0, 1) + pps + byteArrayOf(0, 0, 1, 0x65, 5, 5, 5)
        assertTrue(H264.isKey(key, key.size))
        val p = assertNotNull(H264.parameters(key, key.size))
        assertContentEquals(byteArrayOf(0, 0, 0, 1) + sps, p.first)
        assertContentEquals(byteArrayOf(0, 0, 0, 1) + pps, p.second)
        val later = byteArrayOf(0, 0, 0, 1, 0x41, 5, 5, 5)
        assertFalse(H264.isKey(later, later.size))
        assertNull(H264.parameters(later, later.size))
        assertFalse(H264.isKey(ByteArray(0), 0))
    }
}
