package io.github.bogdanr.polyorama.agent.midi

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.media.midi.MidiInputPort
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.bluetooth.Bt
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.LiveModel
import io.github.bogdanr.polyorama.core.midi.SmcPadButtons
import io.github.bogdanr.polyorama.core.midi.SmcPadColours
import io.github.bogdanr.polyorama.core.midi.SmcPadPainter
import io.github.bogdanr.polyorama.core.midi.SmcPadProtocol
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The SMC-PAD's own pad lights (SMC-PAD plan PD7): the pads wear what the surface shows — the remote's keys, the synth's
 * and VMS-1's pads, Pad Live's chase and hits — over the pad's private protocol ([SmcPadProtocol]).
 *
 * - **Links:** USB = SysEx on the pad's "Private" port ([UsbMidi.openInput]; the answers come back as SysEx on that
 *   port's hub device, [sysex]). Bluetooth = GATT service AE40 (write AE41, answers on AE42) over the device's one GATT
 *   link of ours, its watcher ([Bt.gattUse]), beside Android's own MIDI link. A pad on both: USB only.
 * - **Session:** the editor's whole connect sequence ([SmcPadProtocol.handshake]: reads only), each read waiting for
 *   its answer; then the poll every [KEEP_MS] (the editor's ~2 Hz). Nothing heard for [LOST_MS]: connect again.
 * - **The gate:** the first colour is written, then read back from the pad's config; only a match turns the lights
 *   "on". A refused write, a different read-back or no answer at all: "unavailable (why)", and everything else works
 *   as before. Only colour records are ever written ([send] refuses anything else); the editor's Save (flash) is
 *   never sent. The protocol's own evidence says a colour write is volatile (Save is a separate command), so the
 *   lights follow every change ([POLICY], the plan's decision DL3); [SmcPadPainter.Policy.ON_MODE] is there if that
 *   proves wrong.
 * - **Output:** the 16 lights the pad shows (bank A or B, in the preset and bank its global block names, polled), only
 *   the changed ones, at most [PER_SECOND] a second ([SmcPadPainter]), our palette as LED RGB ([SmcPadColours]). A
 *   preset or bank painted before keeps our colours on the pad: going back to it sends nothing.
 * - **Stops** when the device goes, or when its surface has nothing to show (then the pad's own colours, read in the
 *   handshake, are put back first).
 * - **Off in Settings** (unit setting `pad_lights`): the pad's own colours back, the poll stops, the link is let go and
 *   nothing more is sent until it is on again (status off, reason `setting`).
 *
 * Everything runs on one thread (`pad-lights`); links hand their bytes over through a queue.
 */
class SmcPadLights(private val svc: AgentService, private val hub: MidiHub) {
    enum class Status { OFF, CONNECTING, ON, UNAVAILABLE }

    /** [reason]: a code (`midilive_led_reason_<code>` in the strings) or "". */
    class State(val status: Status, val reason: String = "")

    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pad-lights").apply { isDaemon = true } }
    private val sessions = HashMap<String, Session>()          // the exec thread's
    private var lookedAt = 0L
    /** The last config a session read (for the probe's dump), and which session holds it. */
    @Volatile private var lastConfig: SmcPadProtocol.Config? = null

    /**
     * A look at which of the pad's eight banks of records a bank on show is lit from (debug, `POST
     * /api/midi/lights/probe`): [PROBE_COLOURS], one a bank, are written over every pad record of preset [probeAsk]
     * (0-7; -1 = the preset the pad is on) and the usual painting waits; [PROBE_OFF] = back to the usual painting.
     */
    @Volatile var probeAsk = PROBE_OFF
    @Volatile var probeTick = 0

    /** [n] bytes of the pad's config from [from] as last read, hex; null when none was read. */
    fun configHex(from: Int, n: Int): String? {
        val c = lastConfig ?: return null
        val a = from.coerceIn(0, SmcPadProtocol.CONFIG_LEN); val b = (a + n).coerceIn(a, SmcPadProtocol.CONFIG_LEN)
        return c.bytes.copyOfRange(a, b).joinToString(" ") { "%02X".format(it) }
    }
    @Volatile private var usbKeys: Set<String> = emptySet()
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        try { exec.scheduleWithFixedDelay({ tick() }, 2000, TICK_MS, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
    }

    fun stop() {
        started = false
        try { exec.execute { for (s in sessions.values) s.close(); sessions.clear() } } catch (_: Exception) {}
        exec.shutdown()
    }

    /** The lights' state for device [d], for `GET /api/midi/state` and Pad Live. */
    fun state(d: MidiHub.Device): State {
        val key = keyOf(d) ?: return State(Status.OFF)
        if (key.startsWith("ble:") && usbKeys.isNotEmpty()) return State(Status.OFF, "over_usb")
        return synchronized(states) { states[key] } ?: State(Status.OFF)
    }

    fun json(d: MidiHub.Device): Map<String, Any?> {
        val st = state(d)
        val info = keyOf(d)?.let { synchronized(states) { infos[it] } }
        return linkedMapOf("status" to st.status.name.lowercase(), "reason" to st.reason) + (info ?: emptyMap())
    }

    private val states = HashMap<String, State>()
    private val infos = HashMap<String, Map<String, Any?>>()

    /**
     * A SysEx from a hub device (on its input thread): true when it is a USB pad's answer to us, which then stays out of
     * the device's log and Pad Live (the poll answers twice a second).
     */
    fun sysex(d: MidiHub.Device, bytes: ByteArray): Boolean {
        if (d.transport != "usb" || bytes.size < 4 || bytes[1] != 0x00.toByte() || bytes[2] != 0x32.toByte()) return false
        val key = keyOf(d) ?: return false
        if (key !in usbKeys) return false
        val logical = SmcPadProtocol.fromSysex(bytes) ?: return false
        try { exec.execute { sessions[key]?.bytes(logical) } } catch (_: Exception) {}
        return true
    }

    /** `ble:<mac>`, `usb:<sha>` (a USB pad's ports together), or null for anything that is not an SMC-PAD. */
    private fun keyOf(d: MidiHub.Device): String? {
        if (d.profile.id != PROFILE) return null
        return when (d.transport) {
            "ble" -> "ble:" + d.addr
            "usb" -> "usb:" + d.addr.removePrefix("usb:").substringBeforeLast(':')
            else -> null
        }
    }

    // ---- the loop ----------------------------------------------------------------------------------------

    @Volatile private var on = true
    @Volatile private var onAt = 0L

    /** The unit setting `pad_lights` (default on), read at most once a second. */
    fun enabled(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (onAt == 0L || now - onAt > 1000) { onAt = now; on = runCatching { svc.settings.effective("pad_lights") != "false" }.getOrDefault(true) }
        return on
    }

    private fun tick() {
        try {
            val now = SystemClock.elapsedRealtime()
            // No pad's lights held: look for one once a second, not 20 times (its lights come on up to 1 s later).
            if (sessions.isEmpty() && now - lookedAt < 1000) return
            lookedAt = now
            val lit = enabled()
            val byKey = LinkedHashMap<String, MutableList<MidiHub.Device>>()
            for (d in hub.devices()) if (d.connected) keyOf(d)?.let { byKey.getOrPut(it) { ArrayList() } += d }
            val usb = byKey.keys.filterTo(HashSet()) { it.startsWith("usb:") }
            usbKeys = usb
            // a pad on both links is lit over USB only
            if (usb.isNotEmpty()) byKey.keys.removeAll { it.startsWith("ble:") }
            for (k in sessions.keys.toList()) if (k !in byKey) { sessions.remove(k)?.close(); setState(k, null, null) }
            for ((k, ds) in byKey) {
                // off in Settings: a lit pad first gets its own colours back (desired() is null), then the session goes
                if (!lit && sessions[k]?.lit() != true) {
                    sessions.remove(k)?.let { it.close(); AgentLog.add("pad lights: $k off in Settings") }
                    setState(k, State(Status.OFF, "setting"), null)
                    continue
                }
                val s = sessions.getOrPut(k) { Session(k, if (k.startsWith("usb:")) UsbLink(k) else BleLink(k.removePrefix("ble:"))) }
                // the device whose pads play: a USB pad's "Master" port, not its "Private" one
                s.device = ds.firstOrNull { !it.name.contains("Private", ignoreCase = true) } ?: ds.first()
                s.tick(now)
            }
        } catch (e: Exception) { CrashLog.caught("pad lights", e) }
    }

    private fun setState(key: String, st: State?, info: Map<String, Any?>?) {
        synchronized(states) {
            if (st == null) { states.remove(key); infos.remove(key) } else { states[key] = st; if (info != null) infos[key] = info }
            Unit
        }
    }

    // ---- what the pads should show -------------------------------------------------------------------------

    private val snap = LiveModel.Snap()
    /** When each pad's (address) lights last came up after it was switched on: its rainbow intro. */
    private val introAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** The 32 lights (bank A, then bank B) and the key that changes with the target and mode; null = nothing to show. */
    private fun desired(s: Session, d: MidiHub.Device, now: Long): Pair<IntArray, String>? {
        if (!on) return null
        if (hub.liveAddr == d.addr) {
            if (s.liveSince == 0L) s.liveSince = now
            return live(d, now - s.liveSince) to "live"
        }
        s.liveSince = 0L
        // the pad was switched on (its lights just came up): Pad Live's rainbow once, then what it does here
        // (owner 2026-12-04: "When I power on the pad I want to see this demo intro")
        val intro = introAt[d.addr] ?: 0L
        if (intro > 0 && now - intro < CHASE_END_MS) return live(d, now - intro) to "intro"
        val a = hub.lightsView(d, 0) ?: return null
        val b = hub.lightsView(d, 1) ?: a
        return (SmcPadColours.of(a) + SmcPadColours.of(b)) to "${a.target}|${a.modeIndex}"
    }

    /**
     * Pad Live (PD1): a rainbow fills the pads one by one ([CHASE_STEP_MS] apart: within the light budget), then each
     * pad rests dim in its colour (the surface's, else its row's accent, as the wall draws it) and a held pad is full.
     */
    private fun live(d: MidiHub.Device, t: Long): IntArray {
        val out = IntArray(SmcPadPainter.SLOTS)
        val chaseEnd = CHASE_END_MS
        val down = BooleanArray(16)
        if (t >= chaseEnd) {
            hub.liveModel?.let { m ->
                m.copyTo(snap)
                val p = snap.profile
                if (p != null) for ((pos, e) in p.elements.withIndex()) if (e.kind == ControllerProfile.Kind.PAD && e.slot < 16 && pos < snap.down.size) down[e.slot] = snap.down[pos]
            }
        }
        val surf = if (t >= chaseEnd) hub.preview(d) else null
        for (i in 0 until 16) {
            val c = if (t < chaseEnd) {
                if (t >= i * CHASE_STEP_MS) SmcPadColours.scaled(SmcPadColours.rainbow(i, 16), 1.0) else 0
            } else {
                val col = surf?.pads?.getOrNull(i)?.color?.takeIf { it != 0 } ?: SurfaceView.ACCENTS[i / 4 % SurfaceView.ACCENTS.size]
                SmcPadColours.led(col, if (down[i]) SurfaceView.Level.BRIGHT else SurfaceView.Level.LIT)
            }
            out[i] = c; out[16 + i] = c
        }
        return out
    }

    // ---- a session with one pad ------------------------------------------------------------------------------

    private enum class Phase { OPENING, HANDSHAKE, GATE, RUNNING, RESTORING, IDLE, FAILED }

    private inner class Session(val key: String, val link: Link) {
        @Volatile var device: MidiHub.Device? = null
        var phase = Phase.OPENING
        var reason = ""
        /** When it last failed, and how many tries since it last ran ([RETRY_MS]). */
        var failedAt = 0L
        var retries = 0
        val parser = SmcPadProtocol.Parser()
        val replies = ConcurrentLinkedQueue<SmcPadProtocol.Reply>()
        var config = SmcPadProtocol.Config()
        val painter = SmcPadPainter(POLICY, PER_SECOND)
        val hs = SmcPadProtocol.handshake()
        var step = 0
        var waiting: ByteArray? = null
        var sentAt = 0L
        var tries = 0
        var answered = 0
        var openedAt = 0L
        var lastKeep = 0L
        var lastHeard = 0L
        var liveSince = 0L
        var originals = IntArray(SmcPadPainter.SLOTS) { -1 }
        val address = IntArray(SmcPadPainter.SLOTS) { -1 }
        /** The five buttons ([SmcPadButtons.ROLES]): the number each sends (-1 = not as the profile says: left alone), its
         *  light byte before us and as written now, and the light last sent (null = not since it became ours). */
        val btnNumber = IntArray(SmcPadButtons.ROLES.size) { -1 }
        val btnOriginal = IntArray(SmcPadButtons.ROLES.size) { SmcPadButtons.FACTORY }
        val btnNow = IntArray(SmcPadButtons.ROLES.size) { -1 }
        val btnLit = arrayOfNulls<Boolean>(SmcPadButtons.ROLES.size)
        var btnWrites = 0L
        // the gate
        var gateRead: ByteArray? = null
        var gateRgb = 0
        var gateSlot = -1
        var gateOk: Boolean? = null
        var gateBack: Int? = null
        var gateResult = "pending"
        // counts
        var writes = 0L
        var refused = 0
        var refusedRow = 0
        var keeps = 0L
        var handshakes = 0

        fun bytes(logical: ByteArray) {
            parser.feed(logical) { replies += it }
            pump(SystemClock.elapsedRealtime())
        }

        /** From a Bluetooth binder thread. */
        fun notified(value: ByteArray) {
            try { exec.execute { bytes(value) } } catch (_: Exception) {}
        }

        /** Our colours are on the pad, or the pad's own are being put back. */
        fun lit() = phase == Phase.RUNNING || phase == Phase.RESTORING

        fun tick(now: Long) {
            when (phase) {
                Phase.OPENING -> if (openedAt == 0L) { openedAt = now; publish(); link.open(this) }
                    else if (now - openedAt > OPEN_MS) fail(link.whyNotOpen())
                // A link that went quiet or away is tried again, later each time; a pad that refused or read back
                // wrong is not (p3 2026-12-04: after each BLE reconnect the gate timed out, 'no_readback', and the
                // lights stayed off for good)
                Phase.FAILED -> if (reason in RETRY && now - failedAt > RETRY_MS[minOf(retries, RETRY_MS.size - 1)]) {
                    retries++
                    AgentLog.add("pad lights: $key trying again ($reason, try $retries)")
                    phase = Phase.OPENING; reason = ""; openedAt = 0L; waiting = null; publish()
                }
                else -> {}
            }
            pump(now)
        }

        /** Called by the link once it can carry packets. */
        fun linkReady() {
            // A link that went away is not a refusal: once it is back, start again (p3 2026-12-04: the pad ran flat
            // and its lights stayed "unavailable (no_link)" after it came back).
            if (phase == Phase.FAILED && reason == "no_link") phase = Phase.OPENING
            if (phase != Phase.OPENING && phase != Phase.IDLE) return
            AgentLog.add("pad lights: $key link up, connecting")
            beginHandshake()
        }

        /** The link went (Bluetooth dropped): connect again when it is back. */
        fun linkLost() {
            if (phase == Phase.FAILED && reason != "no_link") return
            phase = Phase.OPENING; openedAt = SystemClock.elapsedRealtime(); waiting = null
            painter.forget(); parser.reset(); replies.clear()
            publish()
        }

        private fun beginHandshake() {
            phase = Phase.HANDSHAKE; step = 0; waiting = null; tries = 0; answered = 0; handshakes++
            config = SmcPadProtocol.Config(); address.fill(-1); originals.fill(-1); onPad.clear()
            btnNumber.fill(-1); btnNow.fill(-1); btnLit.fill(null)
            painter.forget(); parser.reset(); replies.clear()
            lastHeard = SystemClock.elapsedRealtime()
            publish()
        }

        fun fail(why: String) {
            if (phase == Phase.FAILED) return
            phase = Phase.FAILED; reason = why; failedAt = SystemClock.elapsedRealtime()
            AgentLog.add("pad lights: $key unavailable ($why)")
            publish()
        }

        /** The only way out: reads, and colour records. Anything else is refused here, whatever asked for it. */
        private fun send(p: ByteArray): Boolean {
            if (!SmcPadProtocol.isRead(p) && !SmcPadProtocol.isColourWrite(p) && !SmcPadProtocol.isButtonFeedback(p)) {
                AgentLog.add("pad lights: refused to send a packet that is not a read or a colour")
                return false
            }
            return link.send(p)
        }

        private fun pump(now: Long) {
            // answers
            while (true) {
                val r = replies.poll() ?: break
                lastHeard = now
                onReply(r, now)
            }
            when (phase) {
                Phase.HANDSHAKE -> handshake(now)
                Phase.GATE -> if (now - sentAt > GATE_MS) {
                    gateResult = "failed"
                    fail(if (gateOk == false) "refused" else if (gateBack != null) "readback" else "no_readback")
                }
                Phase.RUNNING, Phase.RESTORING, Phase.IDLE -> run(now)
                else -> {}
            }
        }

        /** The pad's global block as last polled (hex), and what it says the pad shows (null before the first read). */
        var global = ""
        private var shownNow: SmcPadProtocol.Shown? = null
        /** The PAD BANK the hub was last told (0 = A, 1 = B; -1 = nothing yet): told again only when the pad's answer changes. */
        private var toldBank = -1

        /**
         * A look past the status block's 12 bytes (owner 2026-12-20: "does it know of KNOB BANK?": nothing in the block
         * moves with that button, so the wall learns of it only when a knob turns). Asked once a session; only if the pad
         * answers with bytes is it asked again, every [BEYOND_MS], and each change is logged, to be read against what
         * the knobs then send. Nothing acts on it.
         */
        var beyond = ""
        private var beyondAt = 0L
        private var beyondAsked = false

        private fun lookBeyond(now: Long) {
            if (phase != Phase.RUNNING || link.busy() || now - beyondAt < BEYOND_MS) return
            if (beyondAsked && beyond.isEmpty()) return
            if (send(SmcPadProtocol.read(SmcPadProtocol.REGION_GLOBAL, SmcPadProtocol.GLOBAL_LEN, BEYOND_LEN))) { beyondAt = now; beyondAsked = true }
        }

        private fun onReply(r: SmcPadProtocol.Reply, now: Long) {
            val w = waiting
            if (r.region == SmcPadProtocol.REGION_GLOBAL && r.address == SmcPadProtocol.GLOBAL_LEN) {
                val g = r.payload.joinToString(" ") { "%02X".format(it) }
                if (g != beyond) { AgentLog.add("pad lights: $key beyond the status block ${beyond.ifEmpty { "(first look)" }} -> ${g.ifEmpty { "(nothing)" }}"); beyond = g }
                return
            }
            if (r.region == SmcPadProtocol.REGION_GLOBAL) {
                val g = r.payload.joinToString(" ") { "%02X".format(it) }
                if (g != global) { if (global.isNotEmpty()) AgentLog.add("pad lights: $key global $global -> $g"); global = g }
                shownNow = SmcPadProtocol.shown(r.payload)
                // PAD BANK sends no MIDI: this poll is how the wall learns of it before a pad is played
                val b = shownNow?.padBank ?: -1
                if (b >= 0 && b != toldBank) { toldBank = b; device?.let { hub.padBankSeen(it, b) } }
            }
            if (phase == Phase.HANDSHAKE && w != null && r.answers(w)) {
                if (r.region == SmcPadProtocol.REGION_CONFIG) { config.put(r); lastConfig = config }
                answered++; step++; waiting = null; tries = 0
                return
            }
            if (r.cmd == SmcPadProtocol.CMD_OK) {
                if (phase == Phase.GATE && gateOk == null) gateOk = r.accepted
                if (r.accepted) refusedRow = 0 else { refused++; refusedRow++ }
                if (phase == Phase.GATE && gateOk == false) { gateResult = "failed"; fail("refused") }
                else if (refusedRow >= REFUSED_MAX) fail("refused")
                return
            }
            val gr = gateRead
            if (phase == Phase.GATE && gr != null && r.answers(gr)) {
                val p = r.payload
                if (p.size >= 3) {
                    val back = ((p[0].toInt() and 0xFF) shl 16) or ((p[1].toInt() and 0xFF) shl 8) or (p[2].toInt() and 0xFF)
                    gateBack = back
                    if (back == gateRgb && gateOk != false) {
                        gateResult = "passed"
                        painter.sent(gateSlot, gateRgb); onPad[address[gateSlot]] = gateRgb
                        phase = Phase.RUNNING; retries = 0
                        AgentLog.add("pad lights: $key on (read back %06X at 0x%X)".format(back, address[gateSlot]))
                        // first light since the pad came on (a retry within [INTRO_AGAIN_MS] is the same power-on)
                        device?.addr?.let { a ->
                            val t = SystemClock.elapsedRealtime()
                            val last = introAt[a]
                            if (last == null || t - last > INTRO_AGAIN_MS) introAt[a] = t
                        }
                        publish()
                    } else { gateResult = "failed"; fail("readback") }
                }
            }
        }

        private fun handshake(now: Long) {
            val w = waiting
            if (w == null) {
                if (step >= hs.size) { afterHandshake(now); return }
                if (link.busy()) return
                if (send(hs[step])) { waiting = hs[step]; sentAt = now }
                return
            }
            val limit = if (step == 0) QUERY_MS else READ_MS
            if (now - sentAt < limit) return
            if (step == 0) {
                // the query unanswered: once more, then give up
                if (++tries <= 2) { waiting = null; return }
                fail("no_answer"); return
            }
            // a read unanswered: go on, as the editor's replay does
            step++; waiting = null
        }

        private fun afterHandshake(now: Long) {
            if (answered < 2) { fail("no_answer"); return }
            AgentLog.add("pad lights: $key handshake done ($answered of ${hs.size} answered, config ${config.filled} of ${SmcPadProtocol.CONFIG_LEN})")
            followShown(first = true)
            lastKeep = now
            val d = device
            val want = d?.let { desired(this, it, now) }
            if (d == null) { phase = Phase.IDLE; publish(); return }
            if (want == null) { phase = Phase.IDLE; publish(); return }
            gate(want, d, now)
        }

        /** Where each light's colour lives and what it was before us. */
        private fun locate() {
            val p = device?.profile ?: return
            btnNumber.fill(-1); btnLit.fill(null)
            // the buttons: a record whose number is the profile's for that role, in the preset the pad is on
            if (key.startsWith("ble:")) for ((i, role) in SmcPadButtons.ROLES.withIndex()) {
                val at = preset * SmcPadProtocol.PROFILE_BYTES + i * SmcPadProtocol.BUTTON_BYTES
                if (!config.has(at, SmcPadProtocol.BUTTON_BYTES)) continue
                val num = config.bytes[at + SmcPadButtons.NUMBER_AT].toInt() and 0xFF
                val e = p.elements.firstOrNull { it.role == role } ?: continue
                // (the first preset's number, or the DAW preset's: SmcPadDaw plays that preset's buttons as the profile's)
                if (!SmcPadButtons.ours(i, num, e.num(0))) continue
                val tail = config.bytes[at + SmcPadButtons.FEEDBACK_AT].toInt() and 0xFF
                btnNumber[i] = num
                btnNow[i] = tail
                // ours left from before (the agent restarted with the pad on): the pad's own is the factory value
                btnOriginal[i] = SmcPadButtons.original(i, num, tail)
            }
            // the pads: the records of the bank the pad shows (A) and of PAD BANK's other one (B), in that preset; a
            // record's place in its bank is the pad's (pad 1 first)
            for (e in p.pads) {
                if (e.slot >= 16) continue
                // PAD BANK's B is lit from another bank's records than the one whose notes it sends when the pad was
                // moved by OCTAVE (SmcPadProtocol.bankBLights: seen on the owner's pad with every bank in a colour of its own)
                for ((bank, idx) in listOf(0 to bankA, 1 to SmcPadProtocol.bankBLights(bankA))) {
                    val slot = bank * 16 + e.slot
                    address[slot] = SmcPadProtocol.bankPadAddress(idx, e.slot, preset)
                    originals[slot] = config.colourAt(address[slot]) ?: -1
                }
                // (magenta or violet, said as one word: the last bank takes B's colours too while that is not settled)
                val also = SmcPadProtocol.bankBLightsToo(bankA)
                addressToo[e.slot] = if (also < 0) -1 else SmcPadProtocol.bankPadAddress(also, e.slot, preset)
            }
        }

        /** PD7's gate: one colour written, then read back from the pad's config. */
        private fun gate(want: Pair<IntArray, String>, d: MidiHub.Device, now: Long) {
            painter.want(want.first, want.second)
            val first = if (d.bank == 1) 16 else 0
            // a light whose new colour differs from the pad's own, so the read-back proves the write
            var slot = -1
            for (k in 0 until SmcPadPainter.SLOTS) {
                val s = (first + k) % SmcPadPainter.SLOTS
                if (address[s] < 0 || painter.wanted(s) < 0) continue
                if (slot < 0) slot = s
                if (painter.wanted(s) != originals[s]) { slot = s; break }
            }
            if (slot < 0) { fail("no_pads"); return }
            val rgb = painter.wanted(slot)
            gateSlot = slot; gateRgb = rgb; gateOk = null; gateBack = null; gateResult = "pending"
            val w = SmcPadProtocol.colour(address[slot], rgb shr 16 and 0xFF, rgb shr 8 and 0xFF, rgb and 0xFF)
            val rd = SmcPadProtocol.read(SmcPadProtocol.REGION_CONFIG, address[slot], 3)
            phase = Phase.GATE; sentAt = now
            if (!send(w)) { fail("no_link"); return }
            writes++
            gateRead = rd
            send(rd)
            publish()
        }

        private fun run(now: Long) {
            val d = device ?: return
            if (phase != Phase.IDLE && now - lastHeard > LOST_MS) {
                // Not the whole config read again at once (31 reads, ~28 KB) over a link that is already struggling:
                // at 05:12:59 that was followed by the MIDI link dropping 3 s later. Stop, and try again after a pause.
                AgentLog.add("pad lights: $key heard nothing for ${LOST_MS / 1000} s, pausing")
                fail("no_answer"); return
            }
            if (phase != Phase.IDLE && now - lastKeep >= KEEP_MS && !link.busy()) { if (send(SmcPadProtocol.keepalive())) { lastKeep = now; keeps++ } }
            lookBeyond(now)
            // the surface's views ten times a second (two banks each): enough for a playhead, cheap for the targets
            if (now - lastWant < WANT_MS) { send(now, d); return }
            lastWant = now
            val want = desired(this, d, now)
            when {
                want == null && phase == Phase.RUNNING -> {
                    // nothing to show: the pad's own colours back, then quiet
                    val back = IntArray(SmcPadPainter.SLOTS) { if (originals[it] >= 0) originals[it] else -1 }
                    painter.policy = SmcPadPainter.Policy.FULL
                    painter.want(back, "restore")
                    phase = Phase.RESTORING; publish()
                }
                want == null && phase == Phase.RESTORING -> if (painter.pending() == 0 && buttonsBack()) { phase = Phase.IDLE; publish() }
                want != null && phase == Phase.IDLE -> { beginHandshake(); return }
                want != null -> {
                    if (phase == Phase.RESTORING) { phase = Phase.RUNNING; publish() }
                    painter.policy = POLICY
                    painter.want(shownOnly(want.first, d), want.second)
                }
            }
            send(now, d)
            if (now - lastInfo > 1000) { lastInfo = now; publish() }
        }

        private var lastWant = 0L
        private var probeSeen = 0
        private var probeOn = false
        private val probing = ArrayList<IntArray>()
        /** Where B's sixteen colours go as well ([SmcPadProtocol.bankBLightsToo]; -1 = nowhere), and what is still to be sent there. */
        private val addressToo = IntArray(16) { -1 }
        private val too = ArrayList<IntArray>()

        /**
         * The preset, and the bank (0-7) bank A's lights are painted on. The pad lights a pad from the record of the preset
         * and bank it shows, so on another preset, or after SHIFT + OCTAVE or TRANSPOSE (notes 4-19, 20-35 …), our colours
         * on preset 1's 36-51 were not shown (owner 2026-12-04: "the nice colors that indicate how to use my pad, with that
         * blue cross are not displayed anymore"; the pad was on another preset): follow it.
         */
        var preset = 0
        var bankA = SmcPadProtocol.BANK_A

        /** The preset and bank from the pad's global block ([SmcPadProtocol.shown]); paints them when they changed. */
        private fun followShown(first: Boolean = false) {
            val s = shownNow ?: run { if (first) locate(); return }
            val pr = s.preset
            val a = s.bankA(bankA)
            if (pr == preset && a == bankA && !first) return
            val moved = pr != preset || a != bankA
            preset = pr; bankA = a
            locate()
            if (first && !moved) return
            painter.forget()
            known()
            paintFrom = SystemClock.elapsedRealtime(); paintWrites = writes
            AgentLog.add("pad lights: $key painting preset ${pr + 1}, bank ${a + 1}")
        }

        /**
         * The pad keeps each preset's and bank's colours until it is switched off, ours included: a preset or bank we
         * painted before shows our colours again at once when the pad goes back to it (owner 2026-12-04). So after a
         * switch only the lights whose record does not already hold the colour are sent: none on a return, the changed
         * ones on a first visit (was: all 32 every time, 2-3 s over Bluetooth, the pad's battery for nothing).
         */
        private fun known() {
            for (s in 0 until SmcPadPainter.SLOTS) {
                val a = address[s]
                if (a < 0) continue
                val c = onPad[a] ?: originals[s]
                if (c >= 0) painter.sent(s, c)
            }
        }

        /** Colours we wrote since the handshake, by record address (the pad holds them until it is switched off). */
        private val onPad = HashMap<Int, Int>()

        private fun buttonsBack() = (btnNumber.indices).all { btnNumber[it] < 0 || btnNow[it] == btnOriginal[it] }

        /**
         * The buttons ([SmcPadButtons]): a light byte to change goes first, one per call (true = sent: the link has
         * work); then the lights of the buttons that are ours, as MIDI notes on the pad's MIDI link.
         */
        private fun buttons(now: Long, d: MidiHub.Device): Boolean {
            if (btnNumber.all { it < 0 }) return false
            val view = if (phase != Phase.RUNNING || hub.liveAddr == d.addr || (introAt[d.addr] ?: 0L).let { it > 0 && now - it < CHASE_END_MS }) null
                else hub.lightsView(d, d.bank)
            val held = HashSet<String>()
            runCatching { for (r in SmcPadButtons.ROLES) if ((d.values[r] ?: 0) > 0) held += r }
            val want = SmcPadButtons.want(view, held, now)
            for (i in want.indices) {
                if (btnNumber[i] < 0) continue
                val byte = if (want[i] == null) btnOriginal[i] else btnNumber[i]
                if (btnNow[i] == byte) continue
                if (!send(SmcPadProtocol.buttonFeedback(preset, i, byte))) return false
                config.bytes[preset * SmcPadProtocol.PROFILE_BYTES + i * SmcPadProtocol.BUTTON_BYTES + SmcPadButtons.FEEDBACK_AT] = byte.toByte()
                btnNow[i] = byte; btnLit[i] = null; btnWrites++
                return true
            }
            for (i in want.indices) {
                val w = want[i] ?: continue
                if (btnNumber[i] < 0 || btnLit[i] == w) continue
                val ok = svc.bluetooth.sendMidi(d.addr, byteArrayOf(0x90.toByte(), btnNumber[i].toByte(), if (w) 0x7F else 0))
                if (ok) btnLit[i] = w
            }
            return false
        }

        /** The changed lights, within the budget. */
        private fun send(now: Long, d: MidiHub.Device) {
            if (phase == Phase.IDLE || phase == Phase.GATE) return
            if (phase == Phase.RUNNING) followShown()
            if (link.busy()) return
            if (buttons(now, d)) return
            if (probeSeen != probeTick) {
                probeSeen = probeTick; probing.clear()
                if (probeAsk == PROBE_OFF) { painter.forget(); onPad.clear(); probeOn = false }
                else {
                    probeOn = true
                    val pr = if (probeAsk in 0..7) probeAsk else preset
                    for (bank in 0..7) for (slot in 0..15) probing.add(intArrayOf(SmcPadProtocol.bankPadAddress(bank, slot, pr), PROBE_COLOURS[bank]))
                    AgentLog.add("pad lights: $key probe: every bank of preset ${pr + 1} in its own colour")
                }
            }
            if (probeOn) {
                val p = probing.firstOrNull() ?: return
                if (send(SmcPadProtocol.colour(p[0], p[1] shr 16 and 0xFF, p[1] shr 8 and 0xFF, p[1] and 0xFF))) { probing.removeAt(0); writes++; if (probing.isEmpty()) AgentLog.add("pad lights: $key probe written") }
                return
            }
            for (s in painter.take(now, shownBank(d))) {
                val a = address[s]
                val rgb = painter.wanted(s)
                if (a < 0 || rgb < 0) { painter.sent(s, rgb); continue }
                if (!send(SmcPadProtocol.colour(a, rgb shr 16 and 0xFF, rgb shr 8 and 0xFF, rgb and 0xFF))) break
                painter.sent(s, rgb); onPad[a] = rgb; writes++
                if (s >= 16 && addressToo[s - 16] >= 0) { too.removeAll { it[0] == addressToo[s - 16] }; too.add(intArrayOf(addressToo[s - 16], rgb)) }
            }
            // B's colours once more, on the other bank it may be lit from: when the link has room
            while (too.isNotEmpty() && !link.busy()) {
                val t = too[0]
                if (!send(SmcPadProtocol.colour(t[0], t[1] shr 16 and 0xFF, t[1] shr 8 and 0xFF, t[1] and 0xFF))) break
                too.removeAt(0); writes++
            }
            if (paintFrom > 0 && painter.pending() == 0) {
                AgentLog.add("pad lights: $key painted ${writes - paintWrites} in ${now - paintFrom} ms")
                paintFrom = 0L
            }
        }

        /**
         * The bank the pad shows (its global block: 1 = PAD BANK's B), else the one it last played in. The block's own
         * PAD BANK byte says it ([SmcPadProtocol.GLOBAL_PAD_BANK]); before 2026-12-20 only "it stands on bank B's
         * records" was read, which a pad moved by OCTAVE never does: its bank B was then never painted.
         */
        private fun shownBank(d: MidiHub.Device) =
            shownNow?.let { if (it.onB) 1 else 0 } ?: d.bank

        /**
         * Only the 16 pads the pad shows are painted; the other bank's 16 wait until PAD BANK shows them (the poll sees
         * it). Was: both, 32 writes a switch, half of them for pads nobody sees (owner 2026-12-04: "We have 16 pads").
         */
        private fun shownOnly(c: IntArray, d: MidiHub.Device): IntArray {
            val from = shownBank(d) * 16
            return IntArray(c.size) { if (it in from until from + 16) c[it] else -1 }
        }

        /** When a preset or bank switch started a repaint, and the writes count then: for the "painted" log line. */
        private var paintFrom = 0L
        private var paintWrites = 0L

        var lastInfo = 0L

        fun close() {
            link.close()
            phase = Phase.FAILED
        }

        fun publish() {
            val st = when (phase) {
                Phase.OPENING, Phase.HANDSHAKE, Phase.GATE -> State(Status.CONNECTING)
                Phase.RUNNING, Phase.RESTORING -> State(Status.ON)
                Phase.IDLE -> State(Status.OFF, "no_surface")
                Phase.FAILED -> State(Status.UNAVAILABLE, reason)
            }
            setState(key, st, linkedMapOf(
                "link" to if (key.startsWith("usb:")) "usb" else "ble",
                "phase" to phase.name.lowercase(),
                "policy" to if (POLICY == SmcPadPainter.Policy.FULL) "full" else "on_mode",
                "gate" to linkedMapOf("result" to gateResult, "address" to address.getOrNull(gateSlot)?.takeIf { it >= 0 }?.let { "0x%X".format(it) },
                    "wrote" to "%06X".format(gateRgb), "read" to gateBack?.let { "%06X".format(it) }, "ok" to gateOk),
                "handshake" to linkedMapOf("answered" to answered, "of" to hs.size, "config" to config.filled, "times" to handshakes),
                "writes" to writes, "buttons" to SmcPadButtons.ROLES.indices.associate { SmcPadButtons.ROLES[it] to
                    when { btnNumber[it] < 0 -> "unknown"; btnNow[it] != btnNumber[it] -> "pad"; btnLit[it] == true -> "on"; else -> "off" } },
                "button_writes" to btnWrites, "global" to global, "beyond" to beyond, "preset" to preset + 1, "bank_shown" to bankA + 1, "refused" to refused, "polls" to keeps, "pending" to painter.pending(), "bad" to parser.bad,
            ))
        }
    }

    // ---- links -------------------------------------------------------------------------------------------------

    private interface Link {
        /** Starts opening; the session hears [Session.linkReady] or [Session.fail]. */
        fun open(s: Session)
        fun send(logical: ByteArray): Boolean
        /** Packets still waiting to go out (Bluetooth sends one at a time). */
        fun busy(): Boolean = false
        /** Why it did not open in time. */
        fun whyNotOpen(): String
        fun close()
    }

    /** USB: SysEx on the pad's "Private" port; the answers come back through [sysex]. */
    private inner class UsbLink(val key: String) : Link {
        private var port: MidiInputPort? = null
        override fun open(s: Session) {
            val p = hub.usb.openInput(key, "Private")
            if (p == null) { s.fail("no_port"); return }
            port = p
            s.linkReady()
        }
        override fun send(logical: ByteArray): Boolean {
            val p = port ?: return false
            val sx = SmcPadProtocol.toSysex(logical)
            return try { p.send(sx, 0, sx.size); true } catch (e: Exception) { AgentLog.add("pad lights: USB send: ${e.message}"); false }
        }
        override fun whyNotOpen() = "no_port"
        override fun close() { port?.let { runCatching { it.close() } }; port = null }
    }

    /**
     * Bluetooth: GATT AE40 over the device's watcher link ([Bt.gattUse]); notifications on AE42 switched on first. Writes
     * go one at a time (the next when the stack says the last went, or after [BLE_WRITE_MS]).
     */
    private inner class BleLink(val mac: String) : Link, Bt.GattUser {
        @Volatile private var g: BluetoothGatt? = null
        @Volatile private var write: BluetoothGattCharacteristic? = null
        @Volatile private var session: Session? = null
        @Volatile private var why = "no_link"
        private val queue = ConcurrentLinkedQueue<ByteArray>()
        @Volatile private var inFlightAt = 0L
        @Volatile private var ready = false

        override fun open(s: Session) {
            session = s
            if (!svc.bluetooth.gattLink(mac)) why = "no_link"
            svc.bluetooth.gattUse(mac, this)
        }

        override fun onReady(g: BluetoothGatt) {
            this.g = g
            val service = g.getService(UUID.fromString(SmcPadProtocol.SERVICE))
            val w = service?.getCharacteristic(UUID.fromString(SmcPadProtocol.WRITE_CHAR))
            val n = service?.getCharacteristic(UUID.fromString(SmcPadProtocol.NOTIFY_CHAR))
            if (w == null || n == null) {
                why = "no_service"
                exec.execute { session?.fail("no_service") }
                return
            }
            write = w
            ready = false
            g.setCharacteristicNotification(n, true)
            val cccd = n.getDescriptor(UUID.fromString(SmcPadProtocol.CCCD))
            @Suppress("DEPRECATION")
            val asked = cccd != null && run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) }
            if (!asked) { ready = true; exec.execute { session?.linkReady() } }
        }

        override fun onWritten(uuid: String, status: Int) {
            if (!ready && uuid.equals(SmcPadProtocol.CCCD, ignoreCase = true)) {
                ready = true
                if (status != BluetoothGatt.GATT_SUCCESS) AgentLog.add("pad lights: AE42 notifications: status $status")
                exec.execute { session?.linkReady() }
                return
            }
            inFlightAt = 0L
            exec.execute { next() }
        }

        override fun onChanged(uuid: String, value: ByteArray) {
            if (uuid.equals(SmcPadProtocol.NOTIFY_CHAR, ignoreCase = true)) session?.notified(value)
        }

        override fun onLost() {
            ready = false; g = null; write = null; queue.clear(); inFlightAt = 0L
            // Bt keeps this user: when the watcher's link is back it discovers the services and calls [onReady] again
            exec.execute { session?.linkLost() }
        }

        override fun send(logical: ByteArray): Boolean {
            if (!ready || g == null) return false
            if (queue.size >= QUEUE_MAX) return false
            queue += logical
            next()
            return true
        }

        /** On the exec thread. */
        private fun next() {
            val now = SystemClock.elapsedRealtime()
            if (inFlightAt != 0L && now - inFlightAt < BLE_WRITE_MS) return
            val p = queue.peek() ?: return
            val gg = g ?: return
            val c = write ?: return
            c.writeType = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            c.value = p
            @Suppress("DEPRECATION")
            val ok = runCatching { gg.writeCharacteristic(c) }.getOrDefault(false)
            if (ok) { queue.poll(); inFlightAt = now }
            // refused (the stack busy): the session's next tick tries again
        }

        override fun busy(): Boolean {
            if (queue.isNotEmpty()) { next(); return true }
            return inFlightAt != 0L && SystemClock.elapsedRealtime() - inFlightAt < BLE_WRITE_MS
        }

        override fun whyNotOpen() = why

        override fun close() {
            queue.clear()
            svc.bluetooth.gattRelease(mac, this)
            session = null
        }
    }

    companion object {
        const val PROFILE = "smc-pad"
        /** DL3: colour writes are volatile (the editor's Save is a separate command), so every change is followed. */
        val POLICY = SmcPadPainter.Policy.FULL
        /** Colour writes a second at most. Over Bluetooth the link itself carries only 10-15 a second (p1 2026-12-04:
         *  32 in 2.2-3.4 s with 40 allowed), so a higher budget buys nothing. */
        const val PER_SECOND = 20
        const val TICK_MS = 50L
        const val WANT_MS = 100L
        /** The editor's poll, about twice a second; it also shows us a preset or bank switch. Kept at the editor's rate
         *  (owner 2026-12-04: don't spend the pad's battery or the wall's CPU on a faster one). */
        const val KEEP_MS = 500L
        /** The look past the status block: how often, and how many bytes after its twelve. */
        const val BEYOND_MS = 2000L
        const val BEYOND_LEN = 20
        const val PROBE_OFF = -2
        /** Bank 1 to 8: red, green, blue, yellow, magenta, cyan, orange, violet. */
        val PROBE_COLOURS = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0xFF3000, 0x6000FF)
        /** Nothing from the pad this long while lit: connect again. */
        const val LOST_MS = 10_000L
        const val OPEN_MS = 15_000L
        const val QUERY_MS = 2_000L
        /** A 1,009-byte read answer comes in ~50 notifications over Bluetooth. */
        const val READ_MS = 3_000L
        /** Longer than one read answer ([READ_MS]): right after a reconnect the link also carries the pad's own notes. */
        const val GATE_MS = 6_000L
        /** Failures worth another try, and the pauses before each try (the last repeats). */
        val RETRY = setOf("no_answer", "no_readback", "no_link", "no_port")
        val RETRY_MS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L, 300_000L)
        const val REFUSED_MAX = 5
        const val CHASE_STEP_MS = 100L
        const val CHASE_HOLD_MS = 500L
        const val CHASE_END_MS = 16 * CHASE_STEP_MS + CHASE_HOLD_MS
        /** A pad's lights coming up again within this is the same power-on: no second rainbow. */
        const val INTRO_AGAIN_MS = 120_000L
        const val BLE_WRITE_MS = 300L
        const val QUEUE_MAX = 8
    }
}
