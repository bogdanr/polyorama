package io.github.bogdanr.polyorama.core.midi

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PD7: the SMC-PAD's protocol against the frames captured from its MidiSuite editor in github.com/spectalive/smc-pad
 * (Apache-2.0): `reference/gatt_unlock.txt` (the logical packets, as written to AE41 over Bluetooth, confirmed live)
 * and `reference/replay_frames.txt` (the same session as USB SysEx). Each file: the 31-packet connect sequence, ten
 * polls, then one colour write (pad at 0x418 = note 36, black).
 */
class SmcPadProtocolTest {
    private fun hex(s: String): ByteArray = s.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    private val gatt = listOf(
        "00 59 11 00 00 00 FF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 05 00 00 00 00 F1 03 00 06",
        "00 59 23 08 00 00 05 F1 03 00 00 F1 03 00 12",
        "00 59 23 08 00 00 05 E2 07 00 00 F1 03 00 1D",
        "00 59 23 08 00 00 05 D3 0B 00 00 F1 03 00 28",
        "00 59 23 08 00 00 05 C4 0F 00 00 F1 03 00 33",
        "00 59 23 08 00 00 05 B5 13 00 00 F1 03 00 3E",
        "00 59 23 08 00 00 05 A6 17 00 00 F1 03 00 49",
        "00 59 23 08 00 00 05 97 1B 00 00 F1 03 00 54",
        "00 59 23 08 00 00 05 88 1F 00 00 F1 03 00 5F",
        "00 59 23 08 00 00 05 79 23 00 00 F1 03 00 6A",
        "00 59 23 08 00 00 05 6A 27 00 00 F1 03 00 75",
        "00 59 23 08 00 00 05 5B 2B 00 00 F1 03 00 80",
        "00 59 23 08 00 00 05 4C 2F 00 00 F1 03 00 8B",
        "00 59 23 08 00 00 05 3D 33 00 00 F1 03 00 96",
        "00 59 23 08 00 00 05 2E 37 00 00 F1 03 00 A1",
        "00 59 23 08 00 00 05 1F 3B 00 00 F1 03 00 AC",
        "00 59 23 08 00 00 05 10 3F 00 00 F1 03 00 B7",
        "00 59 23 08 00 00 05 01 43 00 00 F1 03 00 C2",
        "00 59 23 08 00 00 05 F2 46 00 00 F1 03 00 CE",
        "00 59 23 08 00 00 05 E3 4A 00 00 F1 03 00 D9",
        "00 59 23 08 00 00 05 D4 4E 00 00 F1 03 00 E4",
        "00 59 23 08 00 00 05 C5 52 00 00 F1 03 00 EF",
        "00 59 23 08 00 00 05 B6 56 00 00 F1 03 00 FA",
        "00 59 23 08 00 00 05 A7 5A 00 00 F1 03 00 05",
        "00 59 23 08 00 00 05 98 5E 00 00 F1 03 00 10",
        "00 59 23 08 00 00 05 89 62 00 00 F1 03 00 1B",
        "00 59 23 08 00 00 05 7A 66 00 00 F1 03 00 26",
        "00 59 23 08 00 00 05 6B 6A 00 00 F1 03 00 31",
        "00 59 23 08 00 00 05 5C 6E 00 00 3C 00 00 F4",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF",
        "00 59 22 0B 00 00 05 18 04 00 00 03 00 00 00 00 00 DB",
    ).map(::hex)

    private val usb = listOf(
        "F0 00 32 45 00 00 00 40 7F F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 40 02 00 00 00 00 10 7E 00 00 06 00 F7",
        "F0 00 32 0D 41 00 00 40 02 71 07 00 00 10 7E 00 00 12 00 F7",
        "F0 00 32 0D 41 00 00 40 02 62 0F 00 00 10 7E 00 00 1D 00 F7",
        "F0 00 32 0D 41 00 00 40 02 53 17 00 00 10 7E 00 00 28 00 F7",
        "F0 00 32 0D 41 00 00 40 02 44 1F 00 00 10 7E 00 00 33 00 F7",
        "F0 00 32 0D 41 00 00 40 02 35 27 00 00 10 7E 00 00 3E 00 F7",
        "F0 00 32 0D 41 00 00 40 02 26 2F 00 00 10 7E 00 00 49 00 F7",
        "F0 00 32 0D 41 00 00 40 02 17 37 00 00 10 7E 00 00 54 00 F7",
        "F0 00 32 0D 41 00 00 40 02 08 3F 00 00 10 7E 00 00 5F 00 F7",
        "F0 00 32 0D 41 00 00 40 02 79 46 00 00 10 7E 00 00 6A 00 F7",
        "F0 00 32 0D 41 00 00 40 02 6A 4E 00 00 10 7E 00 00 75 00 F7",
        "F0 00 32 0D 41 00 00 40 02 5B 56 00 00 10 7E 00 00 00 01 F7",
        "F0 00 32 0D 41 00 00 40 02 4C 5E 00 00 10 7E 00 00 0B 01 F7",
        "F0 00 32 0D 41 00 00 40 02 3D 66 00 00 10 7E 00 00 16 01 F7",
        "F0 00 32 0D 41 00 00 40 02 2E 6E 00 00 10 7E 00 00 21 01 F7",
        "F0 00 32 0D 41 00 00 40 02 1F 76 00 00 10 7E 00 00 2C 01 F7",
        "F0 00 32 0D 41 00 00 40 02 10 7E 00 00 10 7E 00 00 37 01 F7",
        "F0 00 32 0D 41 00 00 40 02 01 06 01 00 10 7E 00 00 42 01 F7",
        "F0 00 32 0D 41 00 00 40 02 72 0D 01 00 10 7E 00 00 4E 01 F7",
        "F0 00 32 0D 41 00 00 40 02 63 15 01 00 10 7E 00 00 59 01 F7",
        "F0 00 32 0D 41 00 00 40 02 54 1D 01 00 10 7E 00 00 64 01 F7",
        "F0 00 32 0D 41 00 00 40 02 45 25 01 00 10 7E 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 40 02 36 2D 01 00 10 7E 00 00 7A 01 F7",
        "F0 00 32 0D 41 00 00 40 02 27 35 01 00 10 7E 00 00 05 00 F7",
        "F0 00 32 0D 41 00 00 40 02 18 3D 01 00 10 7E 00 00 10 00 F7",
        "F0 00 32 0D 41 00 00 40 02 09 45 01 00 10 7E 00 00 1B 00 F7",
        "F0 00 32 0D 41 00 00 40 02 7A 4C 01 00 10 7E 00 00 26 00 F7",
        "F0 00 32 0D 41 00 00 40 02 6B 54 01 00 10 7E 00 00 31 00 F7",
        "F0 00 32 0D 41 00 00 40 02 5C 5C 01 00 40 07 00 00 74 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 0D 41 00 00 00 02 00 00 00 00 40 01 00 00 6F 01 F7",
        "F0 00 32 09 59 00 00 40 02 18 08 00 00 30 00 00 00 00 00 00 58 0D F7",
    ).map(::hex)

    @Test
    fun handshakeIsTheCapturedConnectSequence() {
        val hs = SmcPadProtocol.handshake()
        assertEquals(31, hs.size)
        for (i in hs.indices) assertEquals(gatt[i].hex(), hs[i].hex(), "packet ${i + 1}")
        assertTrue(hs.all { SmcPadProtocol.isRead(it) && !SmcPadProtocol.isColourWrite(it) })
    }

    @Test
    fun keepaliveIsTheCapturedPoll() {
        for (i in 31 until 41) assertEquals(gatt[i].hex(), SmcPadProtocol.keepalive().hex())
        assertEquals("00 59 23 08 00 00 04 00 00 00 00 0C 00 00 EF", SmcPadProtocol.keepalive().hex())
    }

    @Test
    fun colourWriteIsTheCapturedOne() {
        val w = SmcPadProtocol.colour(SmcPadProtocol.padAddress(36), 0, 0, 0)
        assertEquals(gatt[41].hex(), w.hex())
        assertTrue(SmcPadProtocol.isColourWrite(w))
        // FINDINGS.md's worked example: preset note 0x07 red at 0x126
        assertEquals(0x126, SmcPadProtocol.padAddress(0x07))
        assertEquals("00 59 22 0B 00 00 05 26 01 00 00 03 00 00 FF 00 00 D1", SmcPadProtocol.colour(0x126, 0xFF, 0, 0).hex())
        assertEquals("F0 00 32 09 59 00 00 40 02 26 02 00 00 30 00 00 00 7F 01 00 08 0D F7",
            SmcPadProtocol.toSysex(SmcPadProtocol.colour(0x126, 0xFF, 0, 0)).hex())
    }

    @Test
    fun usbFramesArePackedLsbFirst() {
        assertEquals(gatt.size, usb.size)
        for (i in gatt.indices) {
            assertEquals(usb[i].hex(), SmcPadProtocol.toSysex(gatt[i]).hex(), "frame ${i + 1}")
            assertEquals(gatt[i].hex(), SmcPadProtocol.fromSysex(usb[i])!!.hex(), "frame ${i + 1} back")
            assertTrue(usb[i].drop(1).dropLast(1).all { it >= 0 }, "7-bit data")
        }
    }

    @Test
    fun capturedAnswersDecode() {
        // FINDINGS.md: the pad's status (the global block) and OK frames, captured on USB
        val ok = SmcPadProtocol.fromSysex(hex("F0 00 32 01 08 00 00 00 00 7F 01 F7"))!!
        assertEquals("00 59 00 01 00 00 00 FF", ok.hex())
        val got = ArrayList<SmcPadProtocol.Reply>()
        SmcPadProtocol.Parser().feed(ok) { got += it }
        assertEquals(1, got.size)
        assertTrue(got[0].accepted)

        val status = hex("00 59 23 14 00 00 04 00 00 00 00 0C 00 00 78 00 32 04 00 00 01 01 03 01 01 00 3A")
        val back = SmcPadProtocol.fromSysex(SmcPadProtocol.toSysex(status))!!
        assertEquals(status.hex(), back.copyOf(status.size).hex())
        got.clear()
        SmcPadProtocol.Parser().feed(status) { got += it }
        val r = got.single()
        assertEquals(SmcPadProtocol.REGION_GLOBAL, r.region)
        assertEquals(0, r.address)
        assertEquals(12, r.length)
        assertEquals(12, r.payload.size)
        assertTrue(r.answers(SmcPadProtocol.keepalive()))
        assertFalse(r.answers(SmcPadProtocol.read(5, 0, 3)))
    }

    @Test
    fun parserJoinsNotificationsAndSkipsJunk() {
        // a read answer of 1,009 bytes arriving in 20-byte notifications, with junk and a broken packet before it
        val payload = ByteArray(1009) { (it * 7).toByte() }
        val data = ByteArray(8 + payload.size)
        SmcPadProtocol.read(5, 0x3F1, 1009).copyInto(data, 0, 6, 14)
        payload.copyInto(data, 8)
        val pkt = ByteArray(7 + data.size)
        pkt[1] = 0x59; pkt[2] = 0x23; pkt[3] = data.size.toByte(); pkt[4] = (data.size shr 8).toByte()
        data.copyInto(pkt, 6); pkt[pkt.size - 1] = SmcPadProtocol.checksum(data).toByte()
        val broken = hex("00 59 00 01 00 00 00 00")   // bad checksum
        val stream = hex("12 34") + broken + pkt
        val p = SmcPadProtocol.Parser()
        val got = ArrayList<SmcPadProtocol.Reply>()
        var i = 0
        while (i < stream.size) { val n = minOf(20, stream.size - i); p.feed(stream, i, n) { got += it }; i += n }
        assertEquals(1, p.bad)
        val r = got.single()
        assertEquals(5, r.region); assertEquals(0x3F1, r.address); assertEquals(1009, r.length)
        assertContentEquals(payload, r.payload)
        assertTrue(r.answers(SmcPadProtocol.read(5, 0x3F1, 1009)))
    }

    @Test
    fun configFindsEachNotesRecordAndItsColour() {
        // records as in the capture (config_decoded.bin): ?? 09 <note> 00 7F R G B FF, record i = note i + 4
        val c = SmcPadProtocol.Config()
        val region = ByteArray(SmcPadProtocol.CONFIG_LEN)
        for (i in 0 until 128) {
            val r = SmcPadProtocol.PADS_AT + i * SmcPadProtocol.PAD_BYTES
            region[r + 1] = 0x09; region[r + 2] = (i + 4).toByte(); region[r + 4] = 0x7F
            region[r + 5] = 0x96.toByte(); region[r + 6] = 0xC8.toByte(); region[r + 7] = 0xF0.toByte(); region[r + 8] = 0xFF.toByte()
        }
        // pad 1 of bank A remapped by the owner to note 40: its record (record 32) now names 40
        region[SmcPadProtocol.PADS_AT + 32 * 26 + 2] = 40
        region[SmcPadProtocol.PADS_AT + 36 * 26 + 2] = 99
        for (h in SmcPadProtocol.handshake().drop(2)) {
            val a = SmcPadProtocol.u32(h, 7); val n = SmcPadProtocol.u24(h, 11)
            val data = h.copyOfRange(6, 14) + region.copyOfRange(a, a + n)
            c.put(SmcPadProtocol.Reply(SmcPadProtocol.CMD_READ, data))
        }
        assertTrue(c.complete)
        assertEquals(0x418, SmcPadProtocol.padAddress(36))
        assertEquals(0x5B8, SmcPadProtocol.padAddress(52))
        assertEquals(0x418, c.addressOf(40))                 // the record that names it
        assertEquals(0x5B8, c.addressOf(52))
        assertEquals(0x96C8F0, c.colourAt(0x418))
        assertNull(SmcPadProtocol.Config().colourAt(0x418))
        assertEquals(SmcPadProtocol.padAddress(36), SmcPadProtocol.Config().addressOf(36))   // nothing read: the factory place
    }

    @Test
    fun theGlobalBlockSaysWhichPresetAndBankThePadShows() {
        // the owner's pad, 2026-12-04: factory bank A (notes 36-51) is bank 2; OCTAVE down shows bank 0; SHIFT + pad 4 preset 3
        val g = ByteArray(SmcPadProtocol.GLOBAL_LEN)
        g[SmcPadProtocol.GLOBAL_BANK] = 2
        assertEquals(SmcPadProtocol.Shown(preset = 0, bank = SmcPadProtocol.BANK_A, padBank = 0), SmcPadProtocol.shown(g))
        g[SmcPadProtocol.GLOBAL_BANK] = 0; g[SmcPadProtocol.GLOBAL_PRESET] = 3
        assertEquals(SmcPadProtocol.Shown(preset = 3, bank = 0, padBank = 0), SmcPadProtocol.shown(g))
        g[SmcPadProtocol.GLOBAL_PRESET] = 8
        assertNull(SmcPadProtocol.shown(g), "no such preset")
        assertNull(SmcPadProtocol.shown(ByteArray(8)), "too short")
    }

    /**
     * PAD BANK is the block's last byte (the owner's pad, 2026-12-20, three octaves up: these are its blocks as the wall
     * logged them, bank A's notes 84-99 and bank B's 52-67 between them); where bank A stands does not move with it.
     */
    @Test
    fun theGlobalBlockSaysWhichPadBankThePadIsOn() {
        fun block(hex: String) = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
        val a = SmcPadProtocol.shown(block("78 00 41 03 00 00 05 00 02 01 06 00"))!!
        val b = SmcPadProtocol.shown(block("78 00 41 03 00 00 05 00 02 01 06 01"))!!
        assertEquals(SmcPadProtocol.Shown(preset = 6, bank = 5, padBank = 0), a)
        assertEquals(SmcPadProtocol.Shown(preset = 6, bank = 5, padBank = 1), b)
        assertTrue(!a.onB); assertTrue(b.onB)
        assertEquals(5, a.bankA(was = 2)); assertEquals(5, b.bankA(was = 2), "bank A's lights stay on the records of bank 5 while B shows")
        // a flag that is neither: the block does not say, and standing on bank B's own records means B, as before
        val odd = SmcPadProtocol.shown(block("78 00 41 03 00 00 03 00 02 01 00 09"))!!
        assertEquals(-1, odd.padBank); assertTrue(odd.onB); assertEquals(2, odd.bankA(was = 2))
        // bank A moved one octave up stands on the same records as B: the flag tells them apart
        val up = SmcPadProtocol.shown(block("78 00 41 03 00 00 03 00 02 01 00 00"))!!
        assertTrue(!up.onB); assertEquals(3, up.bankA(was = 2))
        val upB = SmcPadProtocol.shown(block("78 00 41 03 00 00 03 00 02 01 00 01"))!!
        assertTrue(upB.onB); assertEquals(2, upB.bankA(was = 2), "on B it cannot tell where A is: where it was")
    }

    @Test
    fun aBanksPadIsItsRecordInThePresetShown() {
        assertEquals(0x418, SmcPadProtocol.bankPadAddress(SmcPadProtocol.BANK_A, 0, 0))   // note 36, pad 1
        assertEquals(0x5B8, SmcPadProtocol.bankPadAddress(SmcPadProtocol.BANK_B, 0, 0))   // note 52
        assertEquals(SmcPadProtocol.padAddress(19), SmcPadProtocol.bankPadAddress(0, 15, 0))  // after OCTAVE down: 4-19
        assertEquals(3 * SmcPadProtocol.PROFILE_BYTES + 0x418, SmcPadProtocol.bankPadAddress(SmcPadProtocol.BANK_A, 0, 3))
        assertTrue(SmcPadProtocol.isPadRgb(SmcPadProtocol.bankPadAddress(7, 15, 7)))      // the last record of the last preset
        assertFailsWith<IllegalArgumentException> { SmcPadProtocol.bankPadAddress(0, 16, 0) }
    }

    @Test
    fun onlyPadColourRecordsCanBeWritten() {
        assertFailsWith<IllegalArgumentException> { SmcPadProtocol.colour(0, 1, 2, 3) }            // region start: not a pad
        assertFailsWith<IllegalArgumentException> { SmcPadProtocol.colour(0x419, 1, 2, 3) }        // inside a record
        assertFailsWith<IllegalArgumentException> { SmcPadProtocol.colour(8 * 3539, 1, 2, 3) }     // past the profiles
        assertTrue(SmcPadProtocol.isPadRgb(3539 + SmcPadProtocol.padAddress(36)))                 // profile 2
        // the editor's Save (a zero-length write at region 5, address 0) is never a colour write
        val save = hex("00 59 22 08 00 00 05 00 00 00 00 00 00 00 FA")
        assertEquals("F0 00 32 09 41 00 00 40 02 00 00 00 00 00 00 00 00 7A 01 F7", SmcPadProtocol.toSysex(save).hex())
        assertFalse(SmcPadProtocol.isColourWrite(save))
        assertFalse(SmcPadProtocol.isRead(save))
        val w = SmcPadProtocol.colour(0x418, 1, 2, 3)
        val tampered = w.copyOf().also { it[17] = (it[17] + 1).toByte() }
        assertFalse(SmcPadProtocol.isColourWrite(tampered))
        assertNotNull(SmcPadProtocol.fromSysex(SmcPadProtocol.toSysex(w)))
        assertNull(SmcPadProtocol.fromSysex(hex("F0 80 F7")))
    }
}
