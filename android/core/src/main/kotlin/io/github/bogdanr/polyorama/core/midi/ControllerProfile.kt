package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * What a MIDI controller is made of (SMC-PAD plan PD0): its pads, knobs and buttons, the message each
 * one sends, and where each one sits, so the hub can name what arrives and every screen (Pad Live, the
 * web, the phone) can draw the same device.
 *
 * - A factory profile is an asset (`assets/midi/<id>.json`); an override with the same id
 *   (`files/midi/profiles/<id>.json`, `POST /api/midi/profile`) wins over it, so a wrong factory guess
 *   is fixed without an APK.
 * - A device with no profile gets a [generic] one, built from what it has sent: a row of keys for the
 *   notes, a row of knobs for the controllers.
 *
 * Layout is in profile units: x right, y down, from the top-left of a [width] × [height] box.
 */
data class ControllerProfile(
    val id: String,
    val name: String,
    /** A device whose name contains one of these (case, spaces and dashes ignored) takes this profile. */
    val names: List<String>,
    /** The USB port names it has, for the USB side ("Master" plays, "Private" talks to the LEDs). */
    val usbPorts: List<String> = emptyList(),
    /** Bank names, in the order an element's [Element.nums] lists its numbers. */
    val banks: List<String> = listOf("A"),
    val width: Double = 100.0,
    val height: Double = 100.0,
    val elements: List<Element>,
    /** How VMS-1's drums take its notes when nothing else does: "white" keys (a keyboard) or "chromatic" (pads). */
    val vmsDrums: String = "white",
    /** True when the [Surface] (modes, banks, value scaling) drives targets from it. */
    val surface: Boolean = false,
    /** Built from what a device sent, not written by anyone. */
    val generic: Boolean = false,
    /** The device's own outline, drawn under its elements (null: none, as before PD1's drawing). */
    val body: Body? = null,
    /**
     * The device sends channel pressure (aftertouch: one value for every pad held, `"aftertouch": "channel"`): known, never
     * "unknown", drawn on the pads held (owner 2026-12-04: the SMC-PAD's pressure filled Pad Live's unknowns).
     */
    val aftertouch: Boolean = false,
    /**
     * How the device's SysEx is read, "" = not at all: [SmcPadDaw.ID] (`"sysex": "smc-daw"`) plays the SMC-PAD's DAW
     * preset, whose buttons and knobs come as SysEx, as these elements' own messages.
     */
    val sysex: String = "",
) {
    /**
     * The device's case seen from above: the whole [width] × [height] box with rounded corners of [radius] (profile units),
     * and a plain [label] printed on it (the model's name, never a brand's logo), "" for none.
     */
    data class Body(val radius: Double = 0.0, val label: String = "")

    enum class Kind { PAD, KNOB, BUTTON, KEY }

    /** The kind of message an element sends; NONE for a control that sends nothing (SHIFT, PAD BANK). */
    enum class Msg(val status: Int) { NOTE(0x90), CC(0xB0), PROGRAM(0xC0), BEND(0xE0), PRESSURE(0xD0), NONE(0) }

    enum class KnobMode { ABSOLUTE, RELATIVE }

    data class Element(
        val id: String,
        val kind: Kind,
        val msg: Msg,
        /** 1-16, or 0 for any channel. */
        val ch: Int,
        /** The note or controller number in each bank; one number = the same in every bank. */
        val nums: List<Int>,
        val x: Double, val y: Double, val w: Double, val h: Double,
        val label: String = "",
        val mode: KnobMode = KnobMode.ABSOLUTE,
        /** What a button is for: one of [ROLES] (prev, next, play, stop, record, bank, shift…); "" for others. */
        val role: String = "",
        /** Its place among the elements of its kind (pad 1 = 0), counted in the order they are listed. */
        val slot: Int = 0,
        /** Text printed on the case under it (the SMC-PAD's RATE under knob 1), "" for none. */
        val caption: String = "",
        /** The small lines printed on a pad (the SMC-PAD's SHIFT functions, "PRESETS 1", "1/4"), top first. */
        val print: List<String> = emptyList(),
    ) {
        fun num(bank: Int): Int = nums.getOrElse(bank) { nums.firstOrNull() ?: -1 }
    }

    /** An element hit by a message, the bank its number belongs to, and the element's place in [elements]. */
    data class Hit(val element: Element, val bank: Int, val pos: Int = -1)

    /**
     * Every (message type, channel, number) an element answers to, in a flat table: [find] runs once per
     * message on the input thread, so it neither hashes nor boxes (SMC-PAD plan PD1, latency).
     */
    private val table: Array<Hit?> = arrayOfNulls<Hit>(TYPES * 17 * 129).also { t ->
        elements.forEachIndexed { pos, e ->
            val ty = typeIndex(e.msg.status)
            if (ty >= 0) e.nums.ifEmpty { listOf(-1) }.forEachIndexed { b, n ->
                val k = slot(ty, e.ch, n)
                // a number past the named banks plays as the first bank: the SMC-PAD's own OCTAVE and TRANSPOSE move every
                // pad by 16 notes (20, 4, 68 …), and only PAD BANK (36 / 52) is a bank of ours (owner's test 2026-12-04)
                if (k >= 0 && t[k] == null) t[k] = Hit(e, if (b < banks.size) b else 0, pos)
            }
        }
    }

    val pads: List<Element> get() = elements.filter { it.kind == Kind.PAD }
    val knobs: List<Element> get() = elements.filter { it.kind == Kind.KNOB }
    val buttons: List<Element> get() = elements.filter { it.kind == Kind.BUTTON }
    fun element(id: String) = elements.firstOrNull { it.id == id }
    /** [m] is the channel pressure this profile knows ([aftertouch]). */
    fun isAftertouch(m: MidiMsg) = aftertouch && m.type == 0xD0
    fun role(role: String) = elements.firstOrNull { it.role == role }

    /**
     * The element [m] comes from, or null. A note-off finds its note's element. The channel must match,
     * unless the element takes any channel; failing that, the same number on another channel is taken
     * (a pad set to another channel in its editor still lands on its pad).
     */
    fun find(m: MidiMsg): Hit? {
        val ty = typeIndex(if (m.type == 0x80) 0x90 else m.type)
        if (ty < 0) return null
        val num = if (ty >= 3) -1 else m.d1
        table[slot(ty, m.ch, num)]?.let { return it }
        table[slot(ty, 0, num)]?.let { return it }
        for (c in 1..16) if (c != m.ch) table[slot(ty, c, num)]?.let { return it }
        return null
    }

    /** True when a device called [deviceName] takes this profile. */
    fun matches(deviceName: String): Boolean {
        val n = norm(deviceName)
        return n.isNotEmpty() && names.any { norm(it).let { w -> w.isNotEmpty() && w in n } }
    }

    fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id, "name" to name, "match" to linkedMapOf("name" to names, "usb_ports" to usbPorts),
        "banks" to banks, "size" to listOf(width, height), "vms_drums" to vmsDrums, "surface" to surface,
        "generic" to generic, "aftertouch" to if (aftertouch) "channel" else null,
    ).also { o ->
        if (sysex.isNotEmpty()) o["sysex"] = sysex
        body?.let { b -> o["body"] = linkedMapOf("radius" to b.radius, "label" to b.label) }
        o["elements"] = elements.map { e ->
            linkedMapOf<String, Any?>("id" to e.id, "kind" to e.kind.name.lowercase(), "type" to e.msg.name.lowercase(),
                "ch" to e.ch, "num" to (if (e.nums.size == 1) e.nums[0] else e.nums),
                "x" to e.x, "y" to e.y, "w" to e.w, "h" to e.h, "label" to e.label).also {
                if (e.kind == Kind.KNOB) it["mode"] = e.mode.name.lowercase()
                if (e.role.isNotEmpty()) it["role"] = e.role
                if (e.caption.isNotEmpty()) it["caption"] = e.caption
                if (e.print.isNotEmpty()) it["print"] = e.print
                it["slot"] = e.slot
            }
        }
    }

    companion object {
        private const val TYPES = 5
        /** Note, CC, program, bend, pressure → 0-4; anything else -1. */
        private fun typeIndex(status: Int) = when (status) { 0x90 -> 0; 0xB0 -> 1; 0xC0 -> 2; 0xE0 -> 3; 0xD0 -> 4; else -> -1 }
        /** [num] -1 (bend, pressure) or 0-127; [ch] 0 (any) to 16. */
        private fun slot(ty: Int, ch: Int, num: Int) = (ty * 17 + ch) * 129 + num + 1
        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val ID = Regex("[a-z0-9][a-z0-9_-]{0,47}")
        /**
         * Button roles: the transport and banks the surfaces use; `help` opens the cheat sheet (PD8, for a button that sends
         * something; `<` + `>` together always do); knob_bank, repeat (NOTE REPEAT) and bluetooth only pick a drawing.
         */
        val ROLES = setOf("prev", "next", "play", "stop", "record", "bank", "shift", "knob_bank", "repeat", "bluetooth", "help")

        /**
         * A profile from its JSON. Errors name what is wrong, for people and agents writing overrides:
         * MiniJson's line and column for bad JSON, the element's id for a bad element.
         */
        fun parse(text: String): ControllerProfile = from(MiniJson.obj(text))

        fun from(o: Map<String, Any?>): ControllerProfile {
            fun fail(msg: String): Nothing = throw MiniJson.Error(msg)
            val id = o["id"] as? String ?: fail("a profile needs an \"id\"")
            if (!ID.matches(id)) fail("id '$id': lower-case letters, digits, - and _ only, up to 48")
            val match = o["match"] as? Map<*, *>
            val names = strings(match?.get("name")).ifEmpty { fail("$id: \"match\": {\"name\": [...]} is needed") }
            val banks = strings(o["banks"]).ifEmpty { listOf("A") }
            val size = (o["size"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
            val raw = o["elements"] as? List<*> ?: fail("$id: \"elements\" must be a list")
            if (raw.size > 256) fail("$id: at most 256 elements")
            val count = HashMap<Kind, Int>()
            val seen = HashSet<String>()
            val elements = raw.mapIndexed { i, r ->
                val e = r as? Map<*, *> ?: fail("$id: element $i is not an object")
                val eid = e["id"] as? String ?: fail("$id: element $i has no \"id\"")
                if (!seen.add(eid)) fail("$id: two elements are called '$eid'")
                val kind = enumOf<Kind>(e["kind"]) ?: fail("$id/$eid: kind must be pad, knob, button or key")
                val msg = enumOf<Msg>(e["type"] ?: "none") ?: fail("$id/$eid: type must be note, cc, program, bend, pressure or none")
                val nums = when (val n = e["num"]) {
                    is Number -> listOf(n.toInt())
                    is List<*> -> n.map { (it as? Number)?.toInt() ?: fail("$id/$eid: num must be numbers") }
                    null -> emptyList()
                    else -> fail("$id/$eid: num must be a number or a list of numbers")
                }
                if (msg != Msg.NONE && msg != Msg.BEND && msg != Msg.PRESSURE && nums.isEmpty()) fail("$id/$eid: a ${msg.name.lowercase()} needs \"num\"")
                if (nums.any { it !in 0..127 }) fail("$id/$eid: num must be 0-127")
                val ch = (e["ch"] as? Number)?.toInt() ?: 0
                if (ch !in 0..16) fail("$id/$eid: ch must be 1-16, or 0 for any")
                val role = (e["role"] as? String).orEmpty()
                if (role.isNotEmpty() && role !in ROLES) fail("$id/$eid: role must be one of ${ROLES.joinToString()}")
                val slot = count.getOrDefault(kind, 0); count[kind] = slot + 1
                val print = strings(e["print"])
                if (print.size > 4 || print.any { it.length > 32 }) fail("$id/$eid: print is at most 4 lines of 32 characters")
                val caption = (e["caption"] as? String).orEmpty()
                if (caption.length > 32) fail("$id/$eid: caption is at most 32 characters")
                Element(eid, kind, msg, ch, nums,
                    num(e["x"]), num(e["y"]), num(e["w"], 1.0), num(e["h"], 1.0),
                    (e["label"] as? String).orEmpty(), enumOf<KnobMode>(e["mode"]) ?: KnobMode.ABSOLUTE, role, slot, caption, print)
            }
            val body = (o["body"] as? Map<*, *>)?.let { b ->
                val label = (b["label"] as? String).orEmpty()
                if (label.length > 32) fail("$id: body label is at most 32 characters")
                Body(num(b["radius"]).coerceAtLeast(0.0), label)
            }
            return ControllerProfile(id, (o["name"] as? String) ?: id, names, strings(match?.get("usb_ports")), banks,
                size?.getOrNull(0) ?: 100.0, size?.getOrNull(1) ?: 100.0, elements,
                (o["vms_drums"] as? String)?.takeIf { it == "chromatic" } ?: "white", o["surface"] == true, body = body,
                aftertouch = o["aftertouch"] == "channel",
                sysex = (o["sysex"] as? String).orEmpty().also { if (it.isNotEmpty() && it != SmcPadDaw.ID) fail("$id: sysex must be \"${SmcPadDaw.ID}\" or left out") })
        }

        private fun num(v: Any?, d: Double = 0.0) = (v as? Number)?.toDouble() ?: d
        private fun strings(v: Any?): List<String> = when (v) { is String -> listOf(v); is List<*> -> v.mapNotNull { it as? String }; else -> emptyList() }
        private inline fun <reified E : Enum<E>> enumOf(v: Any?): E? = (v as? String)?.let { s -> enumValues<E>().firstOrNull { it.name.equals(s, true) } }

        /** The first of [profiles] a device called [deviceName] takes; overrides go first in the list. */
        fun pick(profiles: List<ControllerProfile>, deviceName: String) = profiles.firstOrNull { it.matches(deviceName) }

        /**
         * A device with no profile, drawn from what it sent: the notes as a row of keys (lowest left), the
         * controllers as a row of knobs above them. At most 128 keys and 32 knobs.
         */
        fun generic(id: String, name: String, notes: Collection<Int>, ccs: Collection<Int>): ControllerProfile {
            val keys = notes.filter { it in 0..127 }.distinct().sorted().take(128)
            val knobs = ccs.filter { it in 0..127 }.distinct().sorted().take(32)
            val cols = maxOf(keys.size, knobs.size, 1)
            val els = ArrayList<Element>()
            knobs.forEachIndexed { i, cc -> els += Element("cc$cc", Kind.KNOB, Msg.CC, 0, listOf(cc), i * 10.0 + 1, 1.0, 8.0, 8.0, "CC $cc", slot = i) }
            keys.forEachIndexed { i, n -> els += Element("n$n", Kind.KEY, Msg.NOTE, 0, listOf(n), i * 10.0 + 1, 12.0, 8.0, 24.0, MidiFrames.noteName(n), slot = i) }
            return ControllerProfile(id, name, listOf(name), elements = els, width = cols * 10.0, height = 37.0, generic = true)
        }
    }
}
