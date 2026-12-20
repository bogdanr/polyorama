package io.github.bogdanr.polyorama.core.midi

/**
 * The M-VAVE SMC-PAD's private protocol, the one its MidiSuite editor speaks (SMC-PAD plan PD7): only what the pad
 * lights need. The pads' RGB does not answer notes or CCs; it takes this protocol, reverse-engineered and captured in
 * github.com/spectalive/smc-pad (`reference/replay_frames.txt`, `reference/gatt_unlock.txt`, `reference/FINDINGS.md`,
 * `docs/smc-pad-led.md`; Apache-2.0). The unit tests check every builder here against those captured frames.
 *
 * - **Packet:** `00 59 <cmd> <data length, 3 bytes LE> <data…> <checksum>`, checksum = `~sum(data) & 0xFF` (the header
 *   is not summed). Commands: [CMD_QUERY] (name and version, no data), [CMD_READ] and [CMD_WRITE] (data
 *   `<region> <address, 4 bytes LE> <length, 3 bytes LE>`, a write followed by its bytes), [CMD_OK] (the pad's answer
 *   to a write: one byte, 0 = accepted). A read's answer is a [CMD_READ] packet whose data repeats the request's
 *   8 bytes, then the bytes read.
 * - **USB:** the same packet bit-packed least-significant bit first into 7-bit bytes between F0 and F7 ([toSysex]), on
 *   the "Private" port. The `F0 00 32 …` prefix is the packed `00 59`, not a manufacturer id.
 * - **Bluetooth LE:** the packet as it is, written to characteristic [WRITE_CHAR] of service [SERVICE]; the answers
 *   come as notifications on [NOTIFY_CHAR], split at the link's MTU ([Parser] puts them back together).
 * - **Session:** a write is ignored until the client has replayed the editor's whole connect sequence on that same
 *   link ([handshake]: the query, the 12-byte global read, then the whole 28,312-byte config in 1,009-byte reads).
 *   The editor then polls the global block about twice a second ([keepalive]), which keeps the session.
 * - **Colours:** region 5 holds 8 user profiles of [PROFILE_BYTES]; each has 128 pad records of [PAD_BYTES] from
 *   [PADS_AT], a record being `?? 09 <note> 00 7F R G B FF …` (RGB at [RGB_AT]); in the factory map record i is note
 *   i + 4, so note 36 (bank A pad 1) is at 0x418 and note 52 (bank B pad 1) at 0x5B8.
 *
 * The editor saves to flash with a separate command (a zero-length write to region 5, `SysexCodec.save0Packet`) bound
 * to its Save button; a colour write alone changes the pad at once and is not that. This object has no builder for it,
 * nor for any write but a colour record ([colour]) and a button record's light byte ([buttonFeedback], owner 2026-12-04:
 * Play, Pause and Rec lit in the synths): the agent must never write anything else ([isColourWrite], [isButtonFeedback]).
 */
object SmcPadProtocol {
    const val CMD_OK = 0x00
    const val CMD_QUERY = 0x11
    const val CMD_WRITE = 0x22
    const val CMD_READ = 0x23

    /** The 12-byte global block (the editor's poll). */
    const val REGION_GLOBAL = 4
    /** The config: user profiles, pad records with their colours. */
    const val REGION_CONFIG = 5
    const val GLOBAL_LEN = 12
    const val CONFIG_LEN = 28_312
    /** The editor reads at most this much per request. */
    const val CHUNK = 0x3F1

    const val PROFILE_BYTES = 3539
    const val PADS_AT = 211
    /** The five button records at the start of a profile (`<`, `>`, Play, Pause, Rec), 23 bytes each. */
    const val BUTTON_RECORDS = 5
    const val BUTTON_BYTES = 23
    const val PAD_BYTES = 26
    const val PAD_RECORDS = 128
    const val RGB_AT = 5
    /** Record 0's note in the factory map. */
    const val FIRST_NOTE = 4
    /**
     * In the global block: the bank the pad shows (0-7, 16 records each; PAD BANK, OCTAVE and TRANSPOSE move it) and its
     * preset (0-7, SHIFT + a pad). Measured 2026-12-04 on the owner's pad: bank 2 = notes 36-51, 0 after OCTAVE down;
     * the preset byte moved when the preset was switched. The pad lights a pad from that preset's and bank's record only.
     */
    const val GLOBAL_BANK = 6
    const val GLOBAL_PRESET = 10
    /**
     * In the global block: PAD BANK, 0 = A, 1 = B. Measured 2026-12-20 on the owner's pad, moved three octaves up
     * ([GLOBAL_BANK] 5, bank A's notes 84-99): this byte went 0, 1, 0 … with each of 24 presses of PAD BANK, 1 exactly
     * while the pads sent bank B's notes (52-67), and [GLOBAL_BANK] stayed 5 throughout. So [GLOBAL_BANK] is where
     * bank A stands, and this byte says which of the two the pad shows. (KNOB BANK moves nothing in the block.)
     */
    const val GLOBAL_PAD_BANK = 11
    /** The factory PAD BANK pair: A = notes 36-51 (bank 2), B = 52-67 (bank 3). */
    const val BANK_A = 2
    const val BANK_B = 3
    /**
     * The bank whose records light the pads while PAD BANK shows B, when A's are on bank [a] (0-7). On the factory pair
     * it is B's own (3). On the owner's pad moved up by OCTAVE (A on bank 6 of 8, 2026-12-20), with every bank painted
     * a colour of its own, B showed the fifth bank's ("mov": magenta) while it still sent bank 3's notes: the bank
     * under A's. [bankBLightsToo]: the last bank (violet) was the other colour that word could mean.
     */
    fun bankBLights(a: Int): Int = if (a == BANK_A || a !in 1..7) BANK_B else a - 1
    fun bankBLightsToo(a: Int): Int = if (a == BANK_A || a !in 1..6 || bankBLights(a) == 7) -1 else 7

    const val SERVICE = "0000ae40-0000-1000-8000-00805f9b34fb"
    const val WRITE_CHAR = "0000ae41-0000-1000-8000-00805f9b34fb"
    const val NOTIFY_CHAR = "0000ae42-0000-1000-8000-00805f9b34fb"
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"

    /** The longest packet the [Parser] takes (a read answer is 1,018 bytes). */
    const val MAX_PACKET = 4096

    fun checksum(data: ByteArray, off: Int = 0, len: Int = data.size): Int {
        var s = 0
        for (i in off until off + len) s += data[i].toInt() and 0xFF
        return s.inv() and 0xFF
    }

    /** The logical packet for [cmd] with [data]. Private: the agent builds packets only with the builders below. */
    private fun packet(cmd: Int, data: ByteArray): ByteArray {
        val out = ByteArray(7 + data.size)
        out[0] = 0x00; out[1] = 0x59; out[2] = cmd.toByte()
        out[3] = data.size.toByte(); out[4] = (data.size shr 8).toByte(); out[5] = (data.size shr 16).toByte()
        data.copyInto(out, 6)
        out[out.size - 1] = checksum(data).toByte()
        return out
    }

    /** `<region> <address LE32> <length LE24>`, the head of a read or write. */
    private fun head(region: Int, address: Int, length: Int, extra: Int = 0): ByteArray {
        val d = ByteArray(8 + extra)
        d[0] = region.toByte()
        for (i in 0 until 4) d[1 + i] = (address shr (8 * i)).toByte()
        for (i in 0 until 3) d[5 + i] = (length shr (8 * i)).toByte()
        return d
    }

    /** The name-and-version query, the editor's first packet. */
    fun query(): ByteArray = packet(CMD_QUERY, ByteArray(0))

    fun read(region: Int, address: Int, length: Int): ByteArray {
        require(region in 0..255 && address >= 0 && length in 1..0xFFFFFF)
        return packet(CMD_READ, head(region, address, length))
    }

    /** The editor's poll, about twice a second: the global block. */
    fun keepalive(): ByteArray = read(REGION_GLOBAL, 0, GLOBAL_LEN)

    /**
     * The editor's whole connect sequence, as captured: the query, the global block, then the config region in
     * [CHUNK]-byte reads (29 of them). Only reads: nothing is written.
     */
    fun handshake(): List<ByteArray> {
        val out = ArrayList<ByteArray>(31)
        out += query()
        out += keepalive()
        var a = 0
        while (a < CONFIG_LEN) { val n = minOf(CHUNK, CONFIG_LEN - a); out += read(REGION_CONFIG, a, n); a += n }
        return out
    }

    /** True when [address] is the R of a pad record in some user profile of the config region. */
    fun isPadRgb(address: Int): Boolean {
        if (address < 0 || address + 3 > PROFILE_BYTES * 8) return false
        val inProfile = address % PROFILE_BYTES - PADS_AT
        return inProfile >= 0 && inProfile < PAD_RECORDS * PAD_BYTES && inProfile % PAD_BYTES == RGB_AT
    }

    /** A colour write: pad record RGB at [address] (see [padAddress]) set to [r], [g], [b] (0-255). The only write. */
    fun colour(address: Int, r: Int, g: Int, b: Int): ByteArray {
        require(isPadRgb(address)) { "not a pad colour address: 0x%X".format(address) }
        val d = head(REGION_CONFIG, address, 3, extra = 3)
        d[8] = r.toByte(); d[9] = g.toByte(); d[10] = b.toByte()
        return packet(CMD_WRITE, d)
    }

    /**
     * The second write ([SmcPadButtons]): button [record] (0-4) of [profile] lit by the host (its own [number]) or by
     * the pad ([SmcPadButtons.FACTORY]): the record's last byte, nothing else in it.
     */
    fun buttonFeedback(profile: Int, record: Int, value: Int): ByteArray {
        require(profile in 0..7 && record in 0 until BUTTON_RECORDS && value in 0..255)
        val d = head(REGION_CONFIG, profile * PROFILE_BYTES + record * BUTTON_BYTES + SmcPadButtons.FEEDBACK_AT, 1, extra = 1)
        d[8] = value.toByte()
        return packet(CMD_WRITE, d)
    }

    /** The send gate's check for [buttonFeedback]: a whole one-byte write to a button record's last byte. */
    fun isButtonFeedback(logical: ByteArray): Boolean {
        if (logical.size != 16 || logical[0] != 0x00.toByte() || logical[1] != 0x59.toByte() || (logical[2].toInt() and 0xFF) != CMD_WRITE) return false
        if (logical[3] != 9.toByte() || logical[4] != 0.toByte() || logical[5] != 0.toByte()) return false
        if ((logical[6].toInt() and 0xFF) != REGION_CONFIG) return false
        if (logical[11] != 1.toByte() || logical[12] != 0.toByte() || logical[13] != 0.toByte()) return false
        val addr = u32(logical, 7)
        if (addr < 0 || addr >= PROFILE_BYTES * 8) return false
        val inProfile = addr % PROFILE_BYTES
        return inProfile < BUTTON_RECORDS * BUTTON_BYTES && inProfile % BUTTON_BYTES == SmcPadButtons.FEEDBACK_AT &&
            (logical[15].toInt() and 0xFF) == checksum(logical, 6, 9)
    }

    /** The send gate's check: [logical] is a whole, well-formed colour write and nothing else. */
    fun isColourWrite(logical: ByteArray): Boolean {
        if (logical.size != 18 || logical[0] != 0x00.toByte() || logical[1] != 0x59.toByte() || (logical[2].toInt() and 0xFF) != CMD_WRITE) return false
        if (logical[3] != 11.toByte() || logical[4] != 0.toByte() || logical[5] != 0.toByte()) return false
        if ((logical[6].toInt() and 0xFF) != REGION_CONFIG) return false
        val addr = u32(logical, 7)
        if (logical[11] != 3.toByte() || logical[12] != 0.toByte() || logical[13] != 0.toByte()) return false
        return isPadRgb(addr) && (logical[17].toInt() and 0xFF) == checksum(logical, 6, 11)
    }

    /** True for a packet that only reads (the query or a read): the handshake and the keepalive. */
    fun isRead(logical: ByteArray): Boolean = logical.size >= 7 && logical[0] == 0x00.toByte() && logical[1] == 0x59.toByte() &&
        ((logical[2].toInt() and 0xFF) == CMD_READ || (logical[2].toInt() and 0xFF) == CMD_QUERY)

    /** The R address of [note]'s record in user [profile], by the factory map (record = note − [FIRST_NOTE]). */
    fun padAddress(note: Int, profile: Int = 0): Int {
        require(note in FIRST_NOTE until FIRST_NOTE + PAD_RECORDS && profile in 0..7)
        return profile * PROFILE_BYTES + PADS_AT + (note - FIRST_NOTE) * PAD_BYTES + RGB_AT
    }

    /** The R address of pad [slot] (0-15, pad 1 first) in [bank] (0-7) of user [profile]: record bank × 16 + slot. */
    fun bankPadAddress(bank: Int, slot: Int, profile: Int): Int {
        require(bank in 0..7 && slot in 0..15)
        return padAddress(FIRST_NOTE + bank * 16 + slot, profile)
    }

    /**
     * The preset (0-7) and the bank (0-7) the pad shows, from its global block ([GLOBAL_PRESET], [GLOBAL_BANK]), and
     * which PAD BANK it is on ([GLOBAL_PAD_BANK]: 0 = A, 1 = B; -1 = the block does not say).
     */
    data class Shown(val preset: Int, val bank: Int, val padBank: Int = -1) {
        /** True when the pad shows PAD BANK's B: its own flag; a block without one says it by standing on [BANK_B]. */
        val onB: Boolean get() = if (padBank >= 0) padBank == 1 else bank == BANK_B
        /** Where bank A's sixteen records are (0-7), [was] when the block cannot tell (it stands on B and has no flag). */
        fun bankA(was: Int): Int = if (bank == BANK_B && padBank != 0) was else bank
    }

    /** [global] (a read of region [REGION_GLOBAL]) as [Shown]; null when it is short or a byte is out of range. */
    fun shown(global: ByteArray): Shown? {
        val preset = (global.getOrNull(GLOBAL_PRESET) ?: return null).toInt() and 0xFF
        val bank = (global.getOrNull(GLOBAL_BANK) ?: return null).toInt() and 0xFF
        val flag = global.getOrNull(GLOBAL_PAD_BANK)?.let { it.toInt() and 0xFF }
        return if (preset in 0..7 && bank in 0..7) Shown(preset, bank, if (flag == 0 || flag == 1) flag else -1) else null
    }

    // ---- USB: 7-bit SysEx ------------------------------------------------------------------------------

    /** `SysexCodec.toMidi`: [logical] as a continuous LSB-first bit stream cut into 7-bit bytes, between F0 and F7. */
    fun toSysex(logical: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(logical.size * 8 / 7 + 3)
        out.write(0xF0)
        var acc = 0; var bits = 0
        for (b in logical) {
            acc = acc or ((b.toInt() and 0xFF) shl bits); bits += 8
            while (bits >= 7) { out.write(acc and 0x7F); acc = acc ushr 7; bits -= 7 }
        }
        if (bits > 0) out.write(acc and 0x7F)
        out.write(0xF7)
        return out.toByteArray()
    }

    /** `SysexCodec.fromMidi`, the inverse of [toSysex]; null when [sx] is not F0 … F7 with 7-bit bytes between. */
    fun fromSysex(sx: ByteArray, off: Int = 0, len: Int = sx.size): ByteArray? {
        if (len < 2 || (sx[off].toInt() and 0xFF) != 0xF0 || (sx[off + len - 1].toInt() and 0xFF) != 0xF7) return null
        val out = java.io.ByteArrayOutputStream(len)
        var acc = 0; var bits = 0
        for (i in off + 1 until off + len - 1) {
            val b = sx[i].toInt() and 0xFF
            if (b >= 0x80) return null
            acc = acc or (b shl bits); bits += 7
            if (bits >= 8) { out.write(acc and 0xFF); acc = acc ushr 8; bits -= 8 }
        }
        return out.toByteArray()   // leftover bits are the encoder's padding
    }

    // ---- answers -----------------------------------------------------------------------------------------

    /** A packet from the pad: [cmd], its [data] (checksum already checked). */
    class Reply(val cmd: Int, val data: ByteArray) {
        /** A read's answer: the region, address and length it repeats, then the bytes read. */
        val region get() = if (cmd == CMD_READ && data.size >= 8) data[0].toInt() and 0xFF else -1
        val address get() = if (cmd == CMD_READ && data.size >= 8) u32(data, 1) else -1
        val length get() = if (cmd == CMD_READ && data.size >= 8) u24(data, 5) else -1
        val payload: ByteArray get() = if (cmd == CMD_READ && data.size >= 8) data.copyOfRange(8, data.size) else ByteArray(0)
        /** A write's answer: accepted. */
        val accepted get() = cmd == CMD_OK && data.isNotEmpty() && data[0] == 0.toByte()
        /** For a read answer: does it answer [request] (same region and address)? */
        fun answers(request: ByteArray): Boolean {
            val rc = request[2].toInt() and 0xFF
            if (rc != cmd) return false
            if (cmd != CMD_READ) return true
            return request.size >= 15 && region == (request[6].toInt() and 0xFF) && address == u32(request, 7)
        }
        override fun toString() = "Reply(cmd=0x%02X, %d bytes)".format(cmd, data.size)
    }

    /**
     * Puts the pad's packets back together from whatever pieces they arrive in (BLE notifications at the MTU; whole
     * decoded SysEx on USB). Bytes before a `00 59` header are skipped; a packet whose checksum fails is dropped and
     * counted in [bad]. Not thread-safe.
     */
    class Parser {
        private val buf = ByteArray(MAX_PACKET + 7)
        private var n = 0
        var bad = 0
            private set

        fun reset() { n = 0 }

        fun feed(bytes: ByteArray, off: Int = 0, len: Int = bytes.size, out: (Reply) -> Unit) {
            for (i in off until off + len) {
                val b = bytes[i]
                when {
                    n == 0 -> if (b == 0x00.toByte()) buf[n++] = b
                    n == 1 -> if (b == 0x59.toByte()) buf[n++] = b else if (b != 0x00.toByte()) n = 0
                    else -> {
                        buf[n++] = b
                        if (n >= 6) {
                            val dl = u24(buf, 3)
                            if (dl > MAX_PACKET) { bad++; n = 0; continue }
                            if (n == 7 + dl) {
                                if ((buf[n - 1].toInt() and 0xFF) == checksum(buf, 6, dl)) out(Reply(buf[2].toInt() and 0xFF, buf.copyOfRange(6, 6 + dl)))
                                else bad++
                                n = 0
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- what the handshake read -------------------------------------------------------------------------

    /**
     * The config region as the handshake read it: where each note's colour lives and what colour the pad had before
     * we touched it (put back when the lights stop).
     */
    class Config {
        val bytes = ByteArray(CONFIG_LEN)
        private val have = BooleanArray(CONFIG_LEN)
        var filled = 0
            private set

        /** A read answer of region 5. */
        fun put(r: Reply) {
            if (r.region != REGION_CONFIG) return
            val p = r.payload
            val a = r.address
            for (i in p.indices) {
                val k = a + i
                if (k !in 0 until CONFIG_LEN) break
                bytes[k] = p[i]
                if (!have[k]) { have[k] = true; filled++ }
            }
        }

        val complete get() = filled == CONFIG_LEN

        fun has(address: Int, n: Int = 3) = address >= 0 && address + n <= CONFIG_LEN && (address until address + n).all { have[it] }

        /**
         * The R address of the record of [note] in user [profile]: the record that names that note (a remapped pad
         * keeps its colour with its record), else the factory place ([padAddress]).
         */
        fun addressOf(note: Int, profile: Int = 0): Int {
            val base = profile * PROFILE_BYTES + PADS_AT
            for (i in 0 until PAD_RECORDS) {
                val r = base + i * PAD_BYTES
                if (!has(r, PAD_BYTES)) break
                if (bytes[r + 1] == 0x09.toByte() && (bytes[r + 2].toInt() and 0xFF) == note && bytes[r + 4] == 0x7F.toByte()) return r + RGB_AT
            }
            return padAddress(note, profile)
        }

        /** The colour at R address [address] as 0xRRGGBB, or null when it was not read. */
        fun colourAt(address: Int): Int? = if (!has(address)) null
            else ((bytes[address].toInt() and 0xFF) shl 16) or ((bytes[address + 1].toInt() and 0xFF) shl 8) or (bytes[address + 2].toInt() and 0xFF)
    }

    internal fun u32(b: ByteArray, off: Int) = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)
    internal fun u24(b: ByteArray, off: Int) = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or ((b[off + 2].toInt() and 0xFF) shl 16)
}
