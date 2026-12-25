package io.github.bogdanr.polyorama.remote

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The Muse headband's screens from the phone (owner 2026-12-25: "I see nothing to add or pick a profile"): who wears
 * the band (a name, Guest, or a new name), then the wall starts with that person; in the Muse lab the parts and the
 * wall's OK and Back are here too. Everything goes to the projector that has the band, whichever wall the phone is
 * paired with, and the band's own state (not connected, upside down, an electrode without contact) is on top.
 */
class MuseSheet(private val act: MainActivity) {
    private val main = Handler(Looper.getMainLooper())
    private var unit = ""
    private var open = true
    private lateinit var sheet: Sheet
    private lateinit var status: LinearLayout
    private lateinit var body: LinearLayout
    private var lastStatus = ""
    private var app = ""

    private fun s(id: Int, vararg a: Any) = act.getString(id, *a)
    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    private fun at(path: String) = Net.relay(RoomModel.relayFor(unit), path)

    /** [item]: the catalogue's id (`relax`, `muselab`, `muse`). */
    fun open(item: String, label: String) {
        app = item
        sheet = Sheet(act, label, if (item == "muse") null else s(R.string.muse_who))
        status = K.col(act); body = K.col(act)
        sheet.content.addView(status)
        sheet.content.addView(body, K.margins(K.lp(), act, t = 12f))
        sheet.onDismiss = { open = false; main.removeCallbacksAndMessages(null) }
        body.addView(K.skeleton(act, 120f))
        sheet.show()
        find()
    }

    /** The projector the band is connected to, else the one it is paired with. */
    private fun find(): Unit = Net.get("/api/connections") { j ->
        if (!open) return@get
        val a = j?.optJSONArray("devices")
        val bands = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.filter { it.str("kind") == "headband" }
        val band = bands.firstOrNull { it.optBoolean("connected") } ?: bands.firstOrNull()
        if (band == null) {
            body.removeAllViews()
            body.addView(K.text(act, s(if (j == null) R.string.muse_no_answer else R.string.muse_no_band), T.BODY, T.TEXT2))
            return@get
        }
        unit = band.str("unit")
        poll()
        if (app == "muse") live() else people()
    }

    // ---- The band ------------------------------------------------------------------------------------

    private fun poll() {
        if (!open) return
        Net.get(at("/api/muse")) { j ->
            if (!open) return@get
            val (text, colour) = say(j)
            if (text != lastStatus) {
                lastStatus = text
                status.removeAllViews()
                status.addView(K.group(act, listOf(K.listRow(act, wall(), text, Glyph.HEADBAND, accent = colour,
                    trailing = j?.takeIf { !it.isNull("battery_pct") }?.let { "${it.optInt("battery_pct")}%" }))))
            }
            main.postDelayed(::poll, 1500)
        }
    }

    private fun wall(): String {
        val u = RoomModel.units().firstOrNull { it.str("unit") == unit }
        return s(R.string.muse_on_wall, u?.str("name").orEmpty().ifEmpty { "${(u?.num("wall", 0) ?: 0) + 1}" })
    }

    private fun say(j: JSONObject?): Pair<String, Int> {
        if (j == null) return s(R.string.muse_no_answer) to T.ALERT
        if (!j.optBoolean("eeg_live")) return s(R.string.muse_looking) to T.TEXT2
        if (j.optBoolean("upside_down")) return s(R.string.muse_upside_down) to T.ALERT
        val fit = j.optJSONArray("fit")
        val bad = (0 until (fit?.length() ?: 0)).mapNotNull { fit!!.optJSONObject(it) }.filter { it.str("fit") in setOf("off", "poor") }.map { it.str("ch") }
        return when {
            bad.isEmpty() -> s(R.string.muse_fits) to T.OK
            j.optBoolean("humming") -> s(R.string.muse_humming) to T.ALERT
            bad.any { it.startsWith("TP") } -> s(R.string.muse_fit_ears) to T.TEXT2
            else -> s(R.string.muse_fit_forehead) to T.TEXT2
        }
    }

    // ---- Who -----------------------------------------------------------------------------------------

    private fun people(): Unit = Net.get(at("/api/muse/profiles")) { j ->
        if (!open) return@get
        body.removeAllViews()
        if (j == null) { body.addView(K.text(act, s(R.string.muse_no_answer), T.BODY, T.ALERT)); return@get }
        val ps = j.optJSONArray("profiles")
        val rows = mutableListOf<View>()
        for (i in 0 until (ps?.length() ?: 0)) {
            val p = ps!!.getJSONObject(i)
            rows += K.listRow(act, p.str("name"), null, Glyph.HEADBAND, chevron = true, accent = T.accent(p.optInt("accent"))) { chosen(p.str("id"), p.str("name")) }
        }
        rows += K.listRow(act, s(R.string.muse_guest), s(R.string.muse_guest_sub), Glyph.HEADBAND, chevron = true, accent = T.TEXT3) { chosen("guest", s(R.string.muse_guest)) }
        body.addView(K.group(act, rows))
        if ((ps?.length() ?: 0) >= j.optInt("max", 12)) return@get
        val name = K.field(act, s(R.string.muse_name))
        body.addView(name, K.margins(K.lp(), act, t = 16f))
        body.addView(K.button(act, s(R.string.muse_add), Glyph.PLUS, K.Style.FILLED) {
            val n = name.text.toString().trim()
            if (n.isNotEmpty()) Net.post(at("/api/muse/profiles/add?name=${enc(n)}")) { r ->
                if (r == null || r.has("error")) act.say(r?.str("error") ?: s(R.string.muse_no_answer), alert = true) else people()
            }
        }, K.margins(K.lp(), act, t = 8f))
    }

    private fun chosen(id: String, name: String) {
        if (app == "relax") start("/api/muse/relax?profile=${enc(id)}") { sheet.dismiss() }
        else start("/api/muse/lab/start?profile=${enc(id)}") { parts(id, name) }
    }

    private fun start(path: String, then: () -> Unit) = Net.post(at(path)) { r ->
        if (r == null || r.has("error")) act.say(r?.str("error") ?: s(R.string.muse_no_answer), alert = true)
        else { act.say(s(R.string.muse_on_the_wall)); if (open) then() }
    }

    // ---- The lab ---------------------------------------------------------------------------------------

    private val parts = listOf("mind" to R.string.muse_part_mind, "eyes" to R.string.muse_part_eyes, "face" to R.string.muse_part_face,
        "breath" to R.string.muse_part_breath, "hold" to R.string.muse_part_hold)

    private fun parts(id: String, name: String): Unit = Net.get(at("/api/muse/lab/files")) { j ->
        if (!open) return@get
        val files = j?.optJSONArray("files")
        val done = (0 until (files?.length() ?: 0)).mapNotNull { files!!.optJSONObject(it) }
            .filter { it.str("person") == id && it.optBoolean("done") }.groupingBy { it.str("part") }.eachCount()
        body.removeAllViews()
        body.addView(K.text(act, name, T.TITLE, T.TEXT, T.MEDIUM))
        body.addView(K.group(act, parts.map { (part, label) ->
            K.listRow(act, s(label), done[part]?.let { s(R.string.muse_recorded, it) }, Glyph.HEADBAND, chevron = true) {
                start("/api/muse/lab/start?profile=${enc(id)}&part=$part") {}
            }
        }), K.margins(K.lp(), act, t = 12f))
        keys()
        body.addView(K.button(act, s(R.string.muse_someone_else), style = K.Style.TEXT) { people() }, K.margins(K.lp(), act, t = 8f))
    }

    private fun live() {
        body.removeAllViews()
        body.addView(K.button(act, s(R.string.muse_open_wall), style = K.Style.FILLED) { start("/api/muse/open") { sheet.dismiss() } })
        body.addView(K.group(act, listOf(K.listRow(act, "Muse lab", s(R.string.muse_lab_sub), Glyph.HEADBAND, chevron = true) { app = "muselab"; people() })), K.margins(K.lp(), act, t = 12f))
    }

    /** The wall's OK and Back: the lab is waiting for them. */
    private fun keys() {
        val row = K.row(act)
        for ((k, label) in listOf("back" to R.string.muse_back, "ok" to R.string.muse_ok))
            row.addView(K.button(act, s(label), style = if (k == "ok") K.Style.FILLED else K.Style.TONAL) {
                Net.post(at("/api/remote/key?key=$k")) { r -> if (r == null || r.has("error")) act.say(s(R.string.muse_no_answer), alert = true) }
            }, K.margins(K.lp(w = 0, weight = 1f), act, l = if (k == "ok") 8f else 0f))
        sheet.footer.removeAllViews()
        sheet.footer.addView(row, K.margins(K.lp(), act, t = 12f))
    }
}
