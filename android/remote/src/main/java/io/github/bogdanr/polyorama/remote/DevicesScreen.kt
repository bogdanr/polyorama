package io.github.bogdanr.polyorama.remote

import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Settings › Connections on the phone (owner 2026-12-03): the home's Bluetooth devices as one list,
 * each with the projector it is on, and its services with their state, as the web and the wall
 * show them ([connections], from `GET /api/connections`, core Connections). "Add a device" is the
 * same four steps as the web UI (Bluetooth devices plan v1, BT4). The phone has no event stream,
 * so the sheets poll while they are open (1.5 s while finding or pairing).
 */
class DevicesScreen(private val act: MainActivity, private val units: Map<Int, String>, private val names: Map<Int, String>) {
    private val main = Handler(Looper.getMainLooper())
    private val walls get() = units.keys.sorted()
    private fun wallName(w: Int) = "${w + 1} · ${names[w].orEmpty().ifEmpty { "Wall ${w + 1}" }}"
    private fun wallOf(unit: String) = units.entries.firstOrNull { it.value == unit }?.key ?: 0
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun glyph(kind: String) = when (kind) {
        "speaker" -> Glyph.SPEAKER
        "headphones" -> Glyph.HEADPHONES
        "gamepad" -> Glyph.GAMEPAD
        "midi" -> Glyph.KEYS
        "headband" -> Glyph.HEADBAND
        "keyboard" -> Glyph.KEYBOARD
        "remote" -> Glyph.REMOTE
        else -> Glyph.BT
    }

    private val kindName = linkedMapOf(
        "speaker" to "Audio", "gamepad" to "Controller", "midi" to "MIDI",
        "headband" to "Headband", "keyboard" to "Keyboard", "other" to "Something else",
    )

    private val hints = mapOf(
        "speaker" to "Switch the speaker or headphones on and hold the Bluetooth button until the light blinks quickly.",
        "gamepad" to "Hold Share and the PS button together until the light bar flashes twice, again and again.",
        "midi" to "Switch the MIDI device (keyboard, pads…) on with Bluetooth on, so its light blinks. Don't connect it to a phone at the same time.",
        "headband" to "Switch the headband on (hold its button until the lights move). Close the Muse app on your phone first.",
        "keyboard" to "Put the keyboard in pairing mode (usually a Bluetooth key held for 3 seconds, or Fn and a channel key).",
        "other" to "Put the device in pairing mode.",
    )

    private fun stateText(d: JSONObject): Pair<String, Int> {
        val st = d.optString("state", "")
        return when {
            st == "bonding" -> "Pairing…" to T.TEXT2
            st.startsWith("code:") -> "Type ${st.removePrefix("code:")} on it, then Enter" to T.TEXT
            st == "connecting" -> "Connecting…" to T.TEXT2
            st.startsWith("failed") -> "Didn't pair" to T.ALERT
            d.optBoolean("connected") -> "Connected" to T.OK
            st == "paired" -> "Paired, not connected" to T.TEXT2
            else -> "Not connected" to T.TEXT3
        }
    }

    // ---- Connections: one list of devices, the services ---------------------------------------------

    private class Projector(val unit: String, val wall: Int, val name: String, val online: Boolean, val bluetooth: String)

    private val deviceWords = mapOf("connected" to "Connected", "waiting" to "Press its Bluetooth button", "pairing" to "Pairing…",
        "connecting" to "Connecting…", "failed" to "Didn't connect", "off" to "Paired, not connected", "away" to "Not connected")
    private val serviceWords = mapOf("connected" to "Connected", "checking" to "Checking…", "unreachable" to "Can't reach it",
        "key_refused" to "Key refused", "no_key" to "Key missing", "not_set" to "Not set up", "unused" to "No camera is on")
    private val serviceNames = mapOf("photos" to "Photos", "cameras" to "Cameras", "voice" to "Voice", "assistant" to "Assistant")
    private fun serviceGlyph(id: String) = when (id) { "photos" -> Glyph.FRAME; "cameras" -> Glyph.CAMERA; else -> Glyph.WAVES }
    private fun serviceTone(state: String) = when (state) {
        "connected" -> T.OK
        "unreachable", "key_refused", "no_key" -> T.ALERT
        else -> T.TEXT3
    }

    private fun serviceLine(s: JSONObject): String {
        val state = s.optString("state")
        val some = s.optInt("of") > 1 && s.optInt("count") < s.optInt("of") && state !in setOf("connected", "checking")
        return serviceWords[state].orEmpty() + (if (some) " · ${s.optInt("count")} of ${s.optInt("of")} projectors" else "") +
            // It works without the key (fono's speech over Wyoming), and the key kept for the rest is refused.
            if (state == "connected" && s.optString("key_state") == "refused") " · key refused" else ""
    }

    /** A string of [k], or null: optString gives the word "null" for a JSON null. */
    private fun JSONObject.word(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }

    /** Where a service answers and how it got there, as the web says it (owner 2026-12-05: "I can't see what IP address it's connected to"). */
    private fun whereLine(s: JSONObject): String? = s.word("in_use")?.let { at ->
        listOfNotNull("Answers at $at", "Wyoming: speech only".takeIf { s.word("via") == "wyoming" }, "found on the network, no address set".takeIf { s.optBoolean("found") }).joinToString(" · ")
    }

    /** What was said about the key, and by whom; null when nobody was asked. */
    private fun keySaid(s: JSONObject): String? {
        val at = s.word("key_at") ?: s.word("in_use") ?: s.optString("product")
        return when (s.word("key_state")) {
            "ok" -> "accepted by $at"
            "refused" -> "refused by $at"
            "unknown" -> "not checked: fono's own API did not answer".takeIf { s.word("via") == "wyoming" }
            else -> null
        }
    }

    /**
     * The Devices and Services groups of Settings › Connections, drawn into [into] under headings
     * made by [heading]. A wall from before Connections has no such answer: it gets the old row
     * that opens every wall's list.
     */
    fun connections(into: LinearLayout, heading: (String) -> View) {
        val slot = K.col(act)
        into.addView(slot)
        fun load(fresh: Boolean = false) {
            Net.get("/api/connections" + if (fresh) "?fresh=1" else "") { j ->
                slot.removeAllViews()
                val devs = j?.optJSONArray("devices")
                if (j == null || devs == null) {
                    slot.addView(heading("Devices"))
                    slot.addView(K.group(act, listOf(K.listRow(act, "Bluetooth devices", "Speakers, controllers, MIDI keyboards and headbands", Glyph.BT, chevron = true) { show() })))
                    return@get
                }
                val ps = j.optJSONArray("projectors")
                val projectors = (0 until (ps?.length() ?: 0)).map { ps!!.getJSONObject(it) }.map {
                    Projector(it.optString("unit"), it.optInt("wall"), it.optString("name"), it.optBoolean("online"), it.optString("bluetooth"))
                }
                val by = projectors.associateBy { it.unit }
                fun label(unit: String) = by[unit]?.let { "${it.wall + 1} · ${it.name}" } ?: unit

                slot.addView(heading("Devices"))
                val rows = (0 until devs.length()).map { devs.getJSONObject(it) }.map { d ->
                    val on = by[d.optString("unit")]
                    K.listRow(act, d.optString("name"), deviceWords[d.optString("state")] ?: "Not connected", glyph(d.optString("kind")),
                        trailing = label(d.optString("unit")), chevron = true,
                        accent = when { d.optString("state") == "failed" -> T.ALERT; d.optBoolean("connected") -> T.wall(on?.wall ?: 0); else -> T.TEXT3 }) {
                        device(d, projectors) { load(true) }
                    }
                }
                slot.addView(K.group(act, rows.ifEmpty { listOf(K.listRow(act, "No devices yet", "Speakers, headphones, controllers, MIDI keyboards and headbands show here once.", Glyph.BT)) }))
                for (p in projectors) {
                    val why = if (!p.online) "${p.name} is off: its devices show as not connected." else if (p.bluetooth == "off") "Bluetooth is off on ${p.name}." else continue
                    slot.addView(K.text(act, why, T.CAPTION, T.TEXT2), K.margins(K.lp(), act, l = 4f, t = 8f))
                }
                slot.addView(K.button(act, "Add a device", Glyph.PLUS, K.Style.TONAL) { add() }, K.margins(K.lp(), act, t = 12f))

                slot.addView(heading("Services"))
                val ss = j.optJSONArray("services")
                slot.addView(K.group(act, (0 until (ss?.length() ?: 0)).map { ss!!.getJSONObject(it) }.map { s ->
                    val id = s.optString("id")
                    val what = listOf(s.optString("product"), s.optString("version").takeIf { it.isNotEmpty() && it != "null" }).filterNotNull().joinToString(" ")
                    K.listRow(act, serviceNames[id] ?: id, listOfNotNull(what, s.word("in_use"), serviceLine(s)).joinToString(" · "), serviceGlyph(id), chevron = true, accent = serviceTone(s.optString("state"))) {
                        service(s, ::label) { load(true) }
                    }
                }))
            }
        }
        load()
    }

    /** One device: where it is used, a test, forgetting it. A change is the device's, on every projector that has it. */
    private fun device(d: JSONObject, projectors: List<Projector>, reload: () -> Unit) {
        val addr = d.optString("addr")
        val unit = d.optString("unit")
        val kind = d.optString("kind")
        if (kind == "midi" && d.optBoolean("connected")) { midi(d, projectors, reload); return }
        val by = projectors.associateBy { it.unit }
        val w = by[unit]?.wall ?: 0
        val also = d.optJSONArray("also")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val having = (listOf(unit) + also).filter { by[it]?.online == true }
        val opts = mutableListOf<Pair<String, String>>()
        if (d.optBoolean("connected") && kind in setOf("speaker", "headphones", "midi")) opts += "test" to (if (kind == "midi") "Play sounds" else "Test")
        // A room device is used on one projector at a time: move it from here.
        if (d.optBoolean("roams")) for (p in projectors) {
            if (p.online && p.bluetooth != "none" && (p.unit != unit || d.optString("state") == "failed"))
                opts += "use:${p.unit}" to (if (p.unit == unit) "Try again on" else "Use on") + " ${p.wall + 1} · ${p.name}"
        }
        if (kind == "headband") { opts += "unwind" to "Start Unwind"; opts += "profiles" to "Unwind profiles"; opts += "live" to "Muse Live" }
        if (!d.optBoolean("protected") && having.isNotEmpty()) opts += "forget" to "Forget"
        if (opts.isEmpty()) { act.say(if (d.optBoolean("protected")) "Paired before Polyorama; it stays" else "Its projector is off"); return }
        Sheet.pick(act, d.optString("name"), opts, null) { o ->
            when {
                o == "test" -> Net.post(Net.relay(unit, "/api/bluetooth/test?addr=${enc(addr)}")) { r ->
                    if (r == null || r.has("error")) act.say("Not connected yet. Try again in a few seconds, or switch it off and on.", alert = true)
                    else act.say(if (kind == "midi") "Play some keys: the projector plays them for a minute" else "Playing…")
                }
                o.startsWith("use:") -> o.removePrefix("use:").let { to ->
                    Net.post(Net.relay(to, "/api/bluetooth/use?addr=${enc(addr)}&unit=${enc(to)}")) { r ->
                        if (r == null || r.has("error")) act.say(r?.optString("error") ?: "No answer", alert = true)
                        else { act.say("${d.optString("name")} → ${by[to]?.name ?: to}"); main.postDelayed(reload, 600) }
                    }
                }
                o == "unwind" -> profiles(unit, w, startOnly = true)
                o == "profiles" -> profiles(unit, w)
                o == "live" -> Net.post(Net.relay(unit, "/api/muse/open")) { r -> act.say(if (r == null) "No answer" else "On the wall") }
                o == "forget" -> {
                    var left = having.size
                    var failed: String? = null
                    for (u in having) Net.post(Net.relay(u, "/api/bluetooth/forget?addr=${enc(addr)}")) { r ->
                        if (r == null || r.has("error")) failed = r?.optString("error") ?: "No answer"
                        if (--left == 0) { if (failed != null) act.say(failed!!, alert = true) else act.say("Forgotten"); reload() }
                    }
                }
            }
        }
    }

    /**
     * A connected MIDI device (SMC-PAD plan PD6): "Show on the wall" opens Pad Live on its projector (`POST /api/midi/live`),
     * where every pad, knob and button is drawn and its pads play; the pill shows what it sends, as on the web's row (CN8).
     * The phone has no event stream: while the sheet is open it asks for the last message twice a second.
     */
    private fun midi(d: JSONObject, projectors: List<Projector>, reload: () -> Unit) {
        val addr = d.optString("addr")
        val unit = d.optString("unit")
        val by = projectors.associateBy { it.unit }
        val here = by[unit]
        val also = d.optJSONArray("also")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val having = (listOf(unit) + also).filter { by[it]?.online == true }
        val s = Sheet(act, d.optString("name"), listOfNotNull(here?.let { "${it.wall + 1} · ${it.name}" }, act.getString(R.string.midi_connected)).joinToString(" · "))
        val accent = T.wall(here?.wall ?: 0)

        // what it sends: a pill, as on the web's row
        val dot = K.dot(act, T.TEXT3, 10f)
        val pill = K.text(act, act.getString(R.string.midi_wait), T.BODY, T.TEXT2, lines = 1)
        val pillRow = K.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = K.surface(act, T.S2, 100f)
            setPadding(T.dp(act, 16f), T.dp(act, 12f), T.dp(act, 18f), T.dp(act, 12f))
            addView(dot, K.margins(LinearLayout.LayoutParams(T.dp(act, 10f), T.dp(act, 10f)), act, r = 12f))
            addView(pill, K.lp(w = 0, weight = 1f))
        }
        s.content.addView(pillRow, K.margins(K.lp(), act, b = 16f))

        // Pad Live on the wall, or not
        val wallLine = K.text(act, act.getString(R.string.midi_wall_hint), T.CAPTION + 1f, T.TEXT2)
        s.content.addView(wallLine, K.margins(K.lp(), act, l = 4f, b = 10f))
        val slot = K.col(act)
        s.content.addView(slot)
        var live = d.optBoolean("live")
        var layout: JSONObject? = null
        var closed = false
        fun showButton() {
            slot.removeAllViews()
            wallLine.text = act.getString(if (live) R.string.midi_on_wall else R.string.midi_wall_hint)
            wallLine.setTextColor(if (live) T.OK else T.TEXT2)
            slot.addView(if (live) K.button(act, act.getString(R.string.midi_close_wall), style = K.Style.OUTLINE, accent = T.TEXT) {
                Net.post(Net.relay(unit, "/api/midi/live?open=0")) { r -> if (r == null) act.say(act.getString(R.string.midi_no_answer), alert = true) else { live = false; showButton() } }
            } else K.button(act, act.getString(R.string.midi_show_wall), Glyph.PULSE, K.Style.FILLED, accent = accent) {
                Net.post(Net.relay(unit, "/api/midi/live?addr=${enc(addr)}")) { r ->
                    if (r == null || r.has("error")) act.say(r?.optString("error")?.takeIf { it.isNotEmpty() } ?: act.getString(R.string.midi_no_answer), alert = true)
                    else { live = true; showButton(); act.say(act.getString(R.string.midi_on_wall)) }
                }
            })
        }
        showButton()

        // where it is used, forgetting it: the same as any device
        val rows = mutableListOf<View>()
        if (d.optBoolean("roams")) for (p in projectors) {
            if (p.online && p.bluetooth != "none" && p.unit != unit)
                rows += K.listRow(act, act.getString(R.string.midi_use_on, "${p.wall + 1} · ${p.name}"), null, Glyph.BT, chevron = true) {
                    Net.post(Net.relay(p.unit, "/api/bluetooth/use?addr=${enc(addr)}&unit=${enc(p.unit)}")) { r ->
                        if (r == null || r.has("error")) act.say(r?.optString("error") ?: act.getString(R.string.midi_no_answer), alert = true)
                        else { act.say("${d.optString("name")} → ${p.name}"); s.dismiss(); main.postDelayed(reload, 600) }
                    }
                }
        }
        if (!d.optBoolean("protected") && having.isNotEmpty()) rows += K.listRow(act, act.getString(R.string.midi_forget), null, Glyph.BT, accent = T.ALERT) {
            var left = having.size
            var failed: String? = null
            for (u in having) Net.post(Net.relay(u, "/api/bluetooth/forget?addr=${enc(addr)}")) { r ->
                if (r == null || r.has("error")) failed = r?.optString("error") ?: act.getString(R.string.midi_no_answer)
                if (--left == 0) { if (failed != null) act.say(failed!!, alert = true) else act.say(act.getString(R.string.midi_forgotten)); s.dismiss(); reload() }
            }
        }
        if (rows.isNotEmpty()) s.content.addView(K.group(act, rows), K.margins(K.lp(), act, t = 18f))

        // the last message, twice a second; the wall's Pad Live and the layout every few seconds
        var lastMs = -1L
        var n = 0
        val poll = object : Runnable {
            override fun run() {
                if (closed) return
                if (n++ % 6 == 0) Net.get(Net.relay(unit, "/api/midi/state?addr=${enc(addr)}")) { j ->
                    val dev = j?.optJSONArray("devices")?.optJSONObject(0) ?: return@get
                    layout = dev.optJSONObject("layout")
                    val now = dev.optBoolean("live")
                    if (now != live && !closed) { live = now; showButton() }
                }
                Net.get(Net.relay(unit, "/api/midi/log?addr=${enc(addr)}&n=1")) { j ->
                    val line = j?.optJSONArray("lines")?.optJSONObject(0) ?: return@get
                    val ms = line.optLong("ms")
                    if (ms == lastMs || closed) return@get
                    val first = lastMs < 0
                    lastMs = ms
                    if (first) return@get   // what it sent before the sheet opened is not news
                    val (text, colour) = midiLine(line, layout, accent)
                    pill.text = text; pill.setTextColor(if (colour == T.ALERT) T.ALERT else T.TEXT)
                    dot.background = K.oval(colour)
                }
                main.postDelayed(this, 500)
            }
        }
        s.onDismiss = { closed = true; main.removeCallbacks(poll) }
        main.post(poll)
        s.show()
    }

    /** A logged message as the pill says it: "Pad 5 · 100", "Knob 3 · 64", "Play", "C4", "Unknown · B0 63 01"; and its colour. */
    private fun midiLine(l: JSONObject, layout: JSONObject?, wall: Int): Pair<String, Int> {
        val kind = l.optString("kind")
        val num = l.optInt("num")
        val value = l.optInt("value")
        val id = l.optString("element").takeIf { it.isNotEmpty() && it != "null" }
        val els = layout?.optJSONArray("elements")
        val e = id?.let { want -> (0 until (els?.length() ?: 0)).map { els!!.getJSONObject(it) }.firstOrNull { it.optString("id") == want } }
        val slot = e?.optInt("slot") ?: 0
        val names = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        fun note(n: Int) = names[n % 12] + (n / 12 - 1)
        return when {
            e == null && layout?.optBoolean("generic") == false && kind != "sysex" ->
                act.getString(R.string.midi_unknown, l.optString("hex")) to T.ALERT
            e?.optString("kind") == "pad" -> act.getString(R.string.midi_pad, slot + 1, value) to T.accent(slot / 4)   // the row's accent, as on the wall (D12)
            e?.optString("kind") == "knob" -> act.getString(R.string.midi_knob, slot + 1, value) to wall
            e?.optString("kind") == "button" -> when (e.optString("role")) {
                "prev" -> act.getString(R.string.midi_b_prev); "next" -> act.getString(R.string.midi_b_next)
                "play" -> act.getString(R.string.midi_b_play); "stop" -> act.getString(R.string.midi_b_stop)
                "record" -> act.getString(R.string.midi_b_record); else -> e.optString("label")
            } to wall
            kind == "note_on" || kind == "note_off" -> note(num) to wall
            kind == "cc" -> act.getString(R.string.midi_cc, num, value) to wall
            kind == "bend" -> act.getString(R.string.midi_bend, (value - 8192).let { if (it > 0) "+$it" else "$it" }) to wall
            else -> (l.optString("text").ifEmpty { kind }) to wall
        }
    }

    /** One service: is it connected (and where not), its address, asking it again. Its key is the web's to set. */
    private fun service(s: JSONObject, label: (String) -> String, reload: () -> Unit) {
        val id = s.optString("id")
        val state = s.optString("state")
        val sheet = Sheet(act, serviceNames[id] ?: id, "${s.optString("product")} · ${serviceLine(s)}")
        val units = s.optJSONObject("units")
        val rows = mutableListOf<View>()
        val states = HashSet<String>()
        val reached = HashSet<String>()
        for (u in units?.keys()?.asSequence()?.toList().orEmpty()) {
            val x = units!!.getJSONObject(u)
            val st = x.optString("state")
            if (st == "unused") continue
            states += st
            reached += x.word("in_use").orEmpty()
            rows += K.listRow(act, label(u), listOfNotNull(serviceWords[st].orEmpty(), x.word("error") ?: x.word("in_use"), "key refused".takeIf { x.word("key_state") == "refused" }).joinToString(" · "),
                serviceGlyph(id), accent = serviceTone(st))
        }
        whereLine(s)?.let { sheet.content.addView(K.text(act, it, T.CAPTION, T.TEXT), K.margins(K.lp(), act, b = 14f)) }
        // Each projector's own answer only when they differ (in state, in where they reach it), or when one says why.
        if (states.size > 1 || state == "unreachable" || (reached - "").size > 1) sheet.content.addView(K.group(act, rows), K.margins(K.lp(), act, b = 14f))
        sheet.content.addView(K.text(act, "Address", T.LABEL, T.TEXT2, T.MEDIUM), K.margins(K.lp(), act, b = 6f))
        val field = K.field(act, "http://192.168.…", s.optString("address"))
        sheet.content.addView(field)
        val wyoming = s.word("via") == "wyoming"
        val keyLine = when {
            s.word("key_hint") != null -> "Key set (${s.word("key_hint")})${keySaid(s)?.let { ": $it" }.orEmpty()}."
            wyoming -> "No key yet."
            s.optBoolean("key_set") -> "Key set."
            s.optBoolean("key_needed") -> "No key yet."
            else -> "It takes no key without sign-in."
        } + if (wyoming) " Speech works without a key here. The key is for fono's own API, which the assistant uses." else ""
        sheet.content.addView(K.text(act, "$keyLine A key is set in the web interface: Settings, Connections.", T.CAPTION, T.TEXT2), K.margins(K.lp(), act, t = 10f))
        val r = K.row(act)
        r.addView(K.button(act, "Test", style = K.Style.OUTLINE, accent = T.TEXT) {
            act.say("Asking every projector…")
            Net.post("/api/connections/test?service=${enc(id)}") { res ->
                val now = res?.optJSONArray("services")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("id") == id } }
                if (now == null) act.say("No answer", alert = true) else act.say("${serviceNames[id]}: ${serviceLine(now)}", alert = serviceTone(now.optString("state")) == T.ALERT)
                sheet.dismiss(); reload()
            }
        }, K.lp(w = 0, weight = 1f))
        r.addView(View(act), LinearLayout.LayoutParams(T.dp(act, 10f), 1))
        r.addView(K.button(act, "Save address", style = K.Style.FILLED) {
            val v = field.text.toString().trim()
            Net.post("/api/settings?${enc(s.optString("setting"))}=${enc(v)}") { res ->
                val why = res?.optString("error", "").orEmpty()
                if (res == null) act.say("The room didn't answer", alert = true) else if (why.isNotEmpty()) act.say(why, alert = true) else act.say("Saved · every projector")
                sheet.dismiss(); main.postDelayed(reload, 400)
            }
        }, K.lp(w = 0, weight = 1f))
        sheet.footer.addView(r, K.margins(K.lp(), act, t = 8f))
        sheet.show()
    }

    // ---- Every wall's list (a wall from before Connections) -------------------------------------------

    fun show() {
        val s = Sheet(act, "Bluetooth", "Speakers, controllers, MIDI keyboards and headbands")
        val body = K.col(act)
        s.content.addView(K.button(act, "Add a device", Glyph.PLUS, K.Style.FILLED) { s.dismiss(); add() },
            K.margins(K.lp(), act, b = 16f))
        s.content.addView(body)
        fun load() {
            body.removeAllViews()
            for (w in walls) {
                val unit = units[w] ?: continue
                // One slot per wall, in wall order, whatever order the answers come back in.
                val slot = K.col(act)
                body.addView(slot)
                Net.get(Net.relay(unit, "/api/bluetooth")) { j ->
                    slot.addView(K.text(act, wallName(w), T.LABEL, T.wall(w), T.MEDIUM), K.margins(K.lp(), act, t = 12f, b = 8f))
                    val devs = j?.optJSONArray("devices")
                    val rows = mutableListOf<View>()
                    if (j == null) rows += K.listRow(act, "No answer", "This projector is offline", Glyph.WARNING, accent = T.ALERT)
                    else {
                        j.optJSONArray("problems")?.let { p ->
                            if (p.length() > 0) rows += K.listRow(act, "Can't scan", p.optString(0).substringBefore(':').replace('_', ' '), Glyph.WARNING, accent = T.ALERT)
                        }
                        for (i in 0 until (devs?.length() ?: 0)) {
                            val d = devs!!.getJSONObject(i)
                            val st = stateText(d).first
                            rows += K.listRow(act, d.optString("name"), st, glyph(d.optString("kind")),
                                accent = if (d.optBoolean("connected")) T.wall(w) else T.TEXT3, chevron = true) {
                                actions(unit, w, d) { load() }
                            }
                        }
                        if (rows.isEmpty()) rows += K.listRow(act, "No devices yet", null, Glyph.BT)
                    }
                    slot.addView(K.group(act, rows))
                }
            }
        }
        load()
        s.show()
    }

    private fun actions(unit: String, w: Int, d: JSONObject, reload: () -> Unit) {
        val addr = d.optString("addr")
        val opts = mutableListOf<Pair<String, String>>()
        val kind = d.optString("kind")
        if (d.optBoolean("connected") && kind in setOf("speaker", "headphones", "midi")) opts += "test" to (if (kind == "midi") "Play sounds" else "Test")
        if (kind == "headband") { opts += "unwind" to "Start Unwind"; opts += "profiles" to "Unwind profiles"; opts += "live" to "Muse Live" }
        if (!d.optBoolean("protected")) opts += "forget" to "Forget"
        if (opts.isEmpty()) { act.say("Paired before Polyorama; it stays"); return }
        Sheet.pick(act, d.optString("name"), opts, null) { o ->
            when (o) {
                // In place: no second sheet. Audio chimes; MIDI keys play the synth for a minute.
                "test" -> Net.post(Net.relay(unit, "/api/bluetooth/test?addr=${enc(addr)}")) { r ->
                    if (r == null || r.has("error")) act.say("Not connected yet. Try again in a few seconds, or switch it off and on.", alert = true)
                    else act.say(if (kind == "midi") "Play some keys: the projector plays them for a minute" else "Playing…")
                }
                "unwind" -> profiles(unit, w, startOnly = true)
                "profiles" -> profiles(unit, w)
                "live" -> Net.post(Net.relay(unit, "/api/muse/open")) { r -> act.say(if (r == null) "No answer" else "On the wall") }
                "forget" -> Net.post(Net.relay(unit, "/api/bluetooth/forget?addr=${enc(addr)}")) { r ->
                    if (r?.has("error") == true) act.say(r.optString("error"), alert = true) else { act.say("Forgotten"); reload() }
                }
            }
        }
    }

    // ---- Unwind's profiles (Muse plan v2): the names on the wall and their history ------------------

    private val lengths = linkedMapOf("adaptive" to "Until relaxed (up to 12 min)", "5" to "5 minutes", "8" to "8 minutes", "12" to "12 minutes")

    /** The people who unwind with this wall's headband; [startOnly]: tap a name to start right away. */
    private fun profiles(unit: String, w: Int, startOnly: Boolean = false, where: String? = null) {
        val s = Sheet(act, if (startOnly) "Who is unwinding?" else "Unwind profiles",
            if (startOnly) where ?: "→ ${wallName(w)}" else "Each person keeps their own history. Their names show on the wall.")
        val body = K.col(act)
        s.content.addView(body)
        fun load() {
            Net.get(Net.relay(unit, "/api/muse/profiles")) { j ->
                body.removeAllViews()
                if (j == null) { body.addView(K.text(act, "No answer from the projector", T.BODY, T.ALERT)); return@get }
                val ps = j.optJSONArray("profiles")
                val rows = mutableListOf<View>()
                for (i in 0 until (ps?.length() ?: 0)) {
                    val p = ps!!.getJSONObject(i)
                    val n = p.optInt("sessions")
                    rows += K.listRow(act, p.optString("name"), if (n == 0) "No sessions yet" else "$n sessions", Glyph.HEADBAND,
                        trailing = if (startOnly) null else lengths[p.optString("length")]?.substringBefore(" ("),
                        chevron = true, accent = T.accent(p.optInt("accent"))) {
                        if (startOnly) { s.dismiss(); start(unit, p.optString("id")) } else profileActions(unit, p) { load() }
                    }
                }
                rows += K.listRow(act, "Guest", "Not saved", Glyph.HEADBAND, chevron = startOnly, accent = T.TEXT3) {
                    if (startOnly) { s.dismiss(); start(unit, "guest") }
                }
                body.addView(K.group(act, rows))
                if (!startOnly && (ps?.length() ?: 0) < j.optInt("max", 12)) {
                    val name = K.field(act, "Name")
                    body.addView(name, K.margins(K.lp(), act, t = 16f))
                    body.addView(K.button(act, "Add", Glyph.PLUS, K.Style.FILLED) {
                        val n = name.text.toString().trim()
                        if (n.isNotEmpty()) Net.post(Net.relay(unit, "/api/muse/profiles/add?name=${enc(n)}")) { r ->
                            if (r == null || r.has("error")) act.say(r?.optString("error") ?: "No answer", alert = true) else load()
                        }
                    }, K.margins(K.lp(), act, t = 8f))
                }
            }
        }
        load()
        s.show()
    }

    /** Library's Unwind tile: pick a name, start on [unit] (`""` = the paired wall). */
    fun unwind(unit: String, where: String) = profiles(unit, -1, startOnly = true, where = where)

    private fun start(unit: String, id: String) =
        Net.post(Net.relay(unit, "/api/muse/relax?profile=${enc(id)}")) { r -> act.say(if (r == null) "No answer" else "On the wall") }

    private fun profileActions(unit: String, p: JSONObject, reload: () -> Unit) {
        val id = p.optString("id"); val name = p.optString("name")
        fun done(r: JSONObject?) { if (r == null || r.has("error")) act.say(r?.optString("error") ?: "No answer", alert = true) else reload() }
        Sheet.pick(act, name, listOf("start" to "Start on the wall", "length" to "Session length", "colour" to "Colour",
            "rename" to "Rename", "delete" to "Delete"), null) { o ->
            when (o) {
                "start" -> start(unit, id)
                "length" -> Sheet.pick(act, "Session length", lengths.toList(), p.optString("length")) { l ->
                    Net.post(Net.relay(unit, "/api/muse/profiles/set?id=${enc(id)}&length=${enc(l)}"), ::done)
                }
                "colour" -> Sheet.pick(act, "Colour", COLOURS.mapIndexed { i, c -> "$i" to c }, "${p.optInt("accent")}") { a ->
                    Net.post(Net.relay(unit, "/api/muse/profiles/set?id=${enc(id)}&accent=$a"), ::done)
                }
                "rename" -> {
                    val s = Sheet(act, "Rename", name)
                    val f = K.field(act, "Name", name)
                    s.content.addView(f)
                    s.content.addView(K.button(act, "Save", style = K.Style.FILLED) {
                        val n = f.text.toString().trim()
                        if (n.isNotEmpty() && n != name) Net.post(Net.relay(unit, "/api/muse/profiles/rename?id=${enc(id)}&name=${enc(n)}"), ::done)
                        s.dismiss()
                    }, K.margins(K.lp(), act, t = 12f))
                    s.show()
                }
                "delete" -> Sheet.pick(act, "Delete $name?", listOf("delete" to "Delete $name and all their sessions", "keep" to "Keep"), null) { c ->
                    if (c == "delete") Net.post(Net.relay(unit, "/api/muse/profiles/delete?id=${enc(id)}"), ::done)
                }
            }
        }
    }

    // ---- Add a device ----------------------------------------------------------------------------

    private fun add() {
        val s = Sheet(act, "Add a device", "What would you like to connect?")
        s.content.addView(K.group(act, kindName.map { (k, label) ->
            K.listRow(act, label, null, glyph(k), accent = T.PRIMARY, chevron = true) { s.dismiss(); find(k) }
        }))
        s.show()
    }

    private class Found(val addr: String, var name: String, var kind: String, val rssi: MutableMap<String, Int> = mutableMapOf(), var target: String? = null, var known: Boolean = false)

    private fun find(kind: String) {
        val s = Sheet(act, kindName[kind] ?: "Device", hints[kind])
        val status = K.text(act, "${walls.size} projectors are listening…", T.LABEL, T.TEXT2)
        val list = K.col(act)
        s.content.addView(status, K.margins(K.lp(), act, b = 10f))
        s.content.addView(list)
        val found = linkedMapOf<String, Found>()
        var open = true
        s.onDismiss = {
            open = false
            for (u in units.values) Net.post(Net.relay(u, "/api/bluetooth/scan?stop=1"))
        }
        fun render() {
            list.removeAllViews()
            val xs = found.values.filter { kind == "other" || it.kind == kind ||
                (kind == "speaker" && it.kind == "headphones") || (kind == "headphones" && it.kind == "speaker") }
                .sortedByDescending { it.rssi.values.maxOrNull() ?: -200 }
            if (xs.isEmpty()) { list.addView(K.text(act, "Nothing yet. Keep it in pairing mode.", T.BODY, T.TEXT3)); return }
            list.addView(K.group(act, xs.map { f ->
                // The strongest signal wins, unless the current pick is within 6 dB (as on the web and the walls).
                val best = f.rssi.maxByOrNull { it.value }!!.key
                val cur = f.target?.let { f.rssi[it] }
                if (cur == null || f.rssi[best]!! - cur >= 6) f.target = best
                val tw = wallOf(f.target!!)
                K.listRow(act, f.name, (if (f.known) "Paired before · " else "") + "Closest: ${wallName(tw)} · hold to choose", glyph(f.kind), accent = T.wall(tw), chevron = true) {
                    open = false; s.dismiss(); pair(f.target!!, f.addr, f.name, if (f.kind == "other") kind else f.kind)
                }.also { row ->
                    row.setOnLongClickListener {
                        Sheet.pick(act, "Pair with", f.rssi.keys.map { u -> u to wallName(wallOf(u)) + if (u == best) " · closest" else "" }, f.target) { u ->
                            open = false; s.dismiss(); pair(u, f.addr, f.name, if (f.kind == "other") kind else f.kind)
                        }
                        true
                    }
                }
            }))
        }
        fun merge(unit: String, j: JSONObject?) {
            val a = j?.optJSONArray("found") ?: return
            for (i in 0 until a.length()) {
                val d = a.getJSONObject(i)
                val f = found.getOrPut(d.optString("addr")) { Found(d.optString("addr"), d.optString("name"), d.optString("kind")) }
                f.name = d.optString("name", f.name)
                if (d.optString("kind") != "other") f.kind = d.optString("kind")
                f.rssi[unit] = d.optInt("rssi", -100)
                if (d.optBoolean("known")) f.known = true
            }
        }
        // Speakers and pads are classic-only; a BLE scan beside them starves inquiry.
        val scan = "/api/bluetooth/scan?s=40&ble=" + (if (kind in setOf("speaker", "headphones", "gamepad")) 0 else 1)
        for (u in units.values) Net.post(Net.relay(u, scan)) { merge(u, it); render() }
        var ticks = 0
        val poll = object : Runnable {
            override fun run() {
                if (!open) return
                ticks++
                // Scans stop after 40 s; keep listening while the sheet is open.
                if (ticks % 25 == 0) for (u in units.values) Net.post(Net.relay(u, scan))
                for (u in units.values) Net.get(Net.relay(u, "/api/bluetooth")) { merge(u, it); if (open) render() }
                main.postDelayed(this, 1500)
            }
        }
        render()
        main.postDelayed(poll, 1500)
        s.show()
    }

    private fun pair(unit: String, addr: String, name: String, kind: String) {
        val w = wallOf(unit)
        val s = Sheet(act, name, "→ ${wallName(w)}")
        val icon = K.icon(act, glyph(kind), T.wall(w), 64f, 2.4f)
        val st = K.text(act, "Pairing…", T.HEADLINE, T.TEXT).apply { gravity = Gravity.CENTER }
        val detail = K.text(act, "", T.BODY, T.TEXT2).apply { gravity = Gravity.CENTER }
        val box = K.col(act).apply { gravity = Gravity.CENTER_HORIZONTAL }
        box.addView(icon, K.margins(K.wrap(), act, t = 8f, b = 12f))
        box.addView(st)
        box.addView(detail, K.margins(K.lp(), act, t = 8f, b = 8f))
        s.content.addView(box)
        var open = true
        s.onDismiss = { open = false }
        Net.post(Net.relay(unit, "/api/bluetooth/pair?addr=${enc(addr)}&kind=${enc(kind)}")) { r ->
            if (r?.has("error") == true) { st.text = "Didn't pair"; detail.text = r.optString("error") }
        }
        val poll = object : Runnable {
            override fun run() {
                if (!open) return
                Net.get(Net.relay(unit, "/api/bluetooth")) { j ->
                    val d = j?.optJSONArray("devices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("addr") == addr } }
                    val state = d?.optString("state", "").orEmpty()
                    when {
                        d?.optBoolean("connected") == true && !state.startsWith("failed") -> {
                            open = false; st.text = "Connected"; st.setTextColor(T.OK)
                            main.postDelayed({ s.dismiss(); tryIt(unit, w, addr, name, kind) }, 900)
                        }
                        state == "bonding" -> st.text = "Pairing…"
                        // A keyboard's pairing code (keyboard plan KB1): the wall shows it too.
                        state.startsWith("code:") -> { st.text = state.removePrefix("code:").toCharArray().joinToString(" "); detail.text = "Type this code on the keyboard, then press Enter." }
                        state == "connecting" -> { st.text = "Connecting…"; detail.text = "" }
                        state == "paired" -> { st.text = "Paired"; detail.text = if (kind == "keyboard") "Press a key on the keyboard to connect it." else "If it doesn't connect in a few seconds, switch it off and on again." }
                        state.startsWith("failed") -> {
                            open = false; st.text = "Didn't pair"; st.setTextColor(T.ALERT)
                            detail.text = state.removePrefix("failed:").trim() + "\n\n" + hints[kind].orEmpty()
                            s.content.addView(K.button(act, "Try again", style = K.Style.FILLED) { s.dismiss(); find(kind) },
                                K.margins(K.lp(), act, t = 12f))
                        }
                    }
                }
                if (open) main.postDelayed(this, 1500)
            }
        }
        main.postDelayed(poll, 1000)
        s.show()
    }

    private fun tryIt(unit: String, w: Int, addr: String, name: String, kind: String) {
        val s = Sheet(act, "$name is ready", "→ ${wallName(w)}")
        val test = { Net.post(Net.relay(unit, "/api/bluetooth/test?addr=${enc(addr)}")) }
        val msg = when (kind) {
            "speaker", "headphones" -> "It plays three notes now."
            "midi" -> "Play a few keys: the projector plays them for the next minute."
            "gamepad" -> "Press a button: the projector shows it on the wall."
            "headband" -> "Connected. Put it on, then open Muse Live or Unwind from the menu."
            else -> "Connected."
        }
        if (kind in setOf("speaker", "headphones", "midi")) test()
        s.content.addView(K.icon(act, glyph(kind), T.OK, 64f, 2.4f), K.margins(K.wrap(), act, t = 8f, b = 12f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        s.content.addView(K.text(act, msg, T.BODY, T.TEXT).apply { gravity = Gravity.CENTER }, K.margins(K.lp(), act, b = 16f))
        val row = K.row(act).apply { gravity = Gravity.CENTER }
        row.addView(K.button(act, "Done", style = K.Style.FILLED) { s.dismiss() })
        if (kind == "speaker" || kind == "headphones") row.addView(K.button(act, "Play again", style = K.Style.OUTLINE) { test() },
            K.margins(K.wrap(), act, l = 10f))
        s.content.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        s.show()
    }

    private companion object {
        /** The walls' accents in order (Design.accent / T.accent): a profile keeps one. */
        val COLOURS = listOf("Cyan", "Amber", "Magenta", "Lime", "Violet", "Blue")
    }
}
