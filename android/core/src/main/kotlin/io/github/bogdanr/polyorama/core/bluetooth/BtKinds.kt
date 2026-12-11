package io.github.bogdanr.polyorama.core.bluetooth

/**
 * What a Bluetooth device is, from what it advertises (Bluetooth devices plan v1, BT1). Pure, so
 * the walls, the web UI and the phone show the same icon and the same "how to pair it" hint.
 *
 * Inputs are the Class of Device (classic devices; 24 bits, `BluetoothClass.hashCode()` on
 * Android), the service UUIDs (classic SDP or BLE advertising) and the name. The name is the last
 * resort: the DualShock 4 says "Wireless Controller", the Muse "Muse-XXXX".
 */
enum class BtKind(val id: String) {
    SPEAKER("speaker"),
    HEADPHONES("headphones"),
    GAMEPAD("gamepad"),
    MIDI("midi"),
    HEADBAND("headband"),
    KEYBOARD("keyboard"),
    REMOTE("remote"),
    OTHER("other");

    /** Key of the pairing hint in strings.xml (`bt_hint_<id>`): how to put it in pairing mode. */
    val hintKey get() = "bt_hint_$id"

    /**
     * How the agent connects it: classic devices are bonded and connect their own profiles
     * (A2DP, HID); BLE MIDI goes through MidiManager; the Muse is a plain GATT connection.
     */
    val link: BtLink get() = when (this) {
        MIDI -> BtLink.MIDI
        HEADBAND -> BtLink.GATT
        else -> BtLink.BOND
    }

    /** Speakers, headphones and pads are classic-only: the scan for them skips BLE (it starves inquiry). */
    val scansLe: Boolean get() = this !in setOf(SPEAKER, HEADPHONES, GAMEPAD, REMOTE)

    /**
     * Belongs to the room, not to one projector: paired once per projector, used on one at a time and
     * moved with "Use on" ([BtUse]). Speakers and headphones (A2DP), the headband (GATT) and MIDI
     * keyboards and pads (BLE MIDI: one projector at a time, the keyboard takes a single link).
     */
    val roams: Boolean get() = this == SPEAKER || this == HEADPHONES || this == HEADBAND || this == MIDI

    companion object {
        fun of(id: String?): BtKind? = entries.firstOrNull { it.id == id }
    }
}

enum class BtLink { BOND, MIDI, GATT }

object BtKinds {
    /** BLE MIDI service (MMA spec). */
    const val MIDI_SERVICE = "03b80e5a-ede8-4b33-a751-6ce34ec4c700"

    /** Interaxon (Muse) service, 16-bit 0xFE8D. */
    const val MUSE_SERVICE = "0000fe8d-0000-1000-8000-00805f9b34fb"

    private const val A2DP_SINK = "0000110b-0000-1000-8000-00805f9b34fb"
    private const val HID = "00001124-0000-1000-8000-00805f9b34fb"
    /** HID over GATT (BLE keyboards, remotes and pads; keyboard plan KB1). */
    const val HOGP = "00001812-0000-1000-8000-00805f9b34fb"

    // BLE appearance (GAP, AD type 0x19): category = bits 6-15, sub-category = bits 0-5.
    private const val APPEARANCE_REMOTE = 0x06
    private const val APPEARANCE_HID = 0x0F
    private const val HID_KEYBOARD = 0x01
    private const val HID_JOYSTICK = 0x03
    private const val HID_GAMEPAD = 0x04

    // Class of Device: major class bits 8-12, minor bits 2-7, service class bits 13-23.
    private const val MAJOR_MASK = 0x1F00
    private const val DEVICE_MASK = 0x1FFC
    private const val MAJOR_AUDIO_VIDEO = 0x0400
    private const val MAJOR_PERIPHERAL = 0x0500
    private const val MAJOR_WEARABLE = 0x0700
    private const val MAJOR_HEALTH = 0x0900
    private const val AV_HEADSET = 0x0404
    private const val AV_HANDSFREE = 0x0408
    private const val AV_LOUDSPEAKER = 0x0414
    private const val AV_HEADPHONES = 0x0418
    private const val AV_PORTABLE = 0x041C
    private const val AV_HIFI = 0x0428
    private const val PERIPH_KEYBOARD_BIT = 0x40
    private const val PERIPH_SUB_MASK = 0x3C
    private const val PERIPH_JOYSTICK = 0x04
    private const val PERIPH_GAMEPAD = 0x08
    private const val PERIPH_REMOTE = 0x0C

    /** A 16-bit UUID ("fe8d", "0xFE8D") or a full one, lower case, full form. */
    fun uuid(s: String): String {
        val t = s.trim().lowercase().removePrefix("0x")
        return if (t.length == 4) "0000$t-0000-1000-8000-00805f9b34fb" else t
    }

    /**
     * [appearance]: a BLE device's GAP appearance from its advertising (null = not sent). BLE keyboards have no
     * Class of Device: they say what they are with the HID-over-GATT service (0x1812) and their appearance.
     */
    fun classify(cod: Int?, uuids: Collection<String> = emptyList(), name: String? = null, appearance: Int? = null): BtKind {
        val u = uuids.map(::uuid).toSet()
        val n = name.orEmpty().lowercase()
        // Services first: a BLE device has no Class of Device, and a MIDI keyboard may say "audio".
        if (MIDI_SERVICE in u) return BtKind.MIDI
        if (MUSE_SERVICE in u || n.startsWith("muse")) return BtKind.HEADBAND
        // Projectors (ours and the neighbours') advertise an A2DP sink: never offer them as speakers.
        if (PROJECTOR_NAME.matches(n.trim())) return BtKind.OTHER
        if (appearance != null && appearance > 0) {
            val sub = appearance and 0x3F
            when (appearance shr 6) {
                APPEARANCE_HID -> when (sub) {
                    HID_KEYBOARD -> return BtKind.KEYBOARD
                    HID_JOYSTICK, HID_GAMEPAD -> return BtKind.GAMEPAD
                }
                APPEARANCE_REMOTE -> return BtKind.REMOTE
            }
        }
        if (cod != null && cod != 0) {
            val dev = cod and DEVICE_MASK
            when (cod and MAJOR_MASK) {
                MAJOR_AUDIO_VIDEO -> return when (dev) {
                    AV_HEADSET, AV_HANDSFREE, AV_HEADPHONES -> BtKind.HEADPHONES
                    AV_LOUDSPEAKER, AV_PORTABLE, AV_HIFI -> BtKind.SPEAKER
                    else -> if (A2DP_SINK in u || dev == MAJOR_AUDIO_VIDEO) BtKind.SPEAKER else BtKind.OTHER
                }
                MAJOR_PERIPHERAL -> {
                    val sub = dev and PERIPH_SUB_MASK
                    return when {
                        sub == PERIPH_GAMEPAD || sub == PERIPH_JOYSTICK -> BtKind.GAMEPAD
                        sub == PERIPH_REMOTE -> BtKind.REMOTE
                        dev and PERIPH_KEYBOARD_BIT != 0 -> BtKind.KEYBOARD
                        else -> byName(n) ?: BtKind.OTHER
                    }
                }
                MAJOR_WEARABLE, MAJOR_HEALTH -> return byName(n) ?: BtKind.OTHER
            }
        }
        if (A2DP_SINK in u) return BtKind.SPEAKER
        return byName(n) ?: if (HID in u || HOGP in u) BtKind.KEYBOARD else BtKind.OTHER
    }

    /**
     * The GAP appearance in a raw BLE advertising record (AD structures: length, type, data), or null.
     * Android 11's ScanRecord has no getter for it.
     */
    fun appearance(adv: ByteArray?): Int? {
        if (adv == null) return null
        var i = 0
        while (i < adv.size) {
            val len = adv[i].toInt() and 0xFF
            if (len == 0 || i + len > adv.size - 1) break  // the structure is bytes i..i+len
            val type = adv[i + 1].toInt() and 0xFF
            if (type == 0x19 && len >= 3) return (adv[i + 2].toInt() and 0xFF) or ((adv[i + 3].toInt() and 0xFF) shl 8)
            i += len + 1
        }
        return null
    }

    private val PROJECTOR_NAME = Regex("(projector|proiector|hy\\d{3}).*")

    private fun byName(n: String): BtKind? = when {
        n.isEmpty() -> null
        "wireless controller" in n || "dualshock" in n || "dualsense" in n || "gamepad" in n -> BtKind.GAMEPAD
        "microkey" in n || "midi" in n -> BtKind.MIDI
        "keyboard" in n || "tastatur" in n -> BtKind.KEYBOARD
        "remote" in n -> BtKind.REMOTE
        "speaker" in n || "soundcore" in n || "boom" in n -> BtKind.SPEAKER
        else -> null
    }

    /**
     * Which projector should own a device, from the signal each one heard (dBm). The strongest
     * wins, but [current] keeps it unless another beats it by [margin] dB: RSSI jumps by several
     * dB between scans and the suggestion must not flicker while someone is about to tap it.
     */
    fun closestUnit(rssiByUnit: Map<String, Int>, current: String? = null, margin: Int = 6): String? {
        val best = rssiByUnit.maxByOrNull { it.value } ?: return null
        val cur = current?.let { rssiByUnit[it] } ?: return best.key
        return if (best.value - cur >= margin) best.key else current
    }
}
