package io.github.bogdanr.polyorama.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.util.Locale

/**
 * Settings › Projectors › Keystone on the phone (owner 2026-11-27: "a much better UX"). One place,
 * three ways, instead of an Auto keystone switch, "Correct keystone" and "Keystone off":
 *
 *   Automatic   the tilt sensor squares the picture after every move (`auto_keystone`, the wall's sync)
 *   By hand     the picture's four corners, moved on the phone's whole screen ([CornersActivity])
 *   Off         flat corners, nothing follows the sensor (`POST /api/keystone/off`)
 *
 * Which one is on is read back from the wall: a fine-tuned whole picture = By hand, else the auto
 * switch. Nothing here touches the tilt sensor's zero point.
 */
class KeystoneScreen(
    private val act: MainActivity,
    private val unit: String,
    private val wallName: String,
    private val accent: Int,
) {
    private val main = Handler(Looper.getMainLooper())
    private val sheet = Sheet(act, "Keystone", wallName)
    private val modeBox = K.col(act)
    private val body = K.col(act)
    /** Auto align / Auto focus (CH4): only on a projector whose camera can run them. */
    private val camBox = K.col(act)
    private var mode = ""          // "" until the wall answered
    private var busy = false
    private var rev = -1L
    private var model = ""
    private var closed = false

    fun show() {
        sheet.content.addView(modeBox)
        sheet.content.addView(body, K.margins(K.lp(), act, t = 14f))
        sheet.content.addView(camBox, K.margins(K.lp(), act, t = 18f))
        sheet.onDismiss = { closed = true; main.removeCallbacksAndMessages(null) }
        body.addView(K.text(act, "Reading the projector…", T.BODY, T.TEXT2))
        sheet.show()
        load()
    }

    // ---- reading the wall --------------------------------------------------------------------------

    private fun load() {
        Net.get(Net.relay(unit, "/api/projector")) { p ->
            if (closed) return@get
            Net.get("/api/room") { room ->
                if (closed) return@get
                if (p == null || room == null) {
                    body.removeAllViews()
                    body.addView(K.text(act, "The projector didn't answer.", T.BODY, T.ALERT))
                    return@get
                }
                val ks = p.optJSONObject("keystone")
                model = ks?.optString("model").orEmpty()
                takeRoom(room)
                mode = when {
                    calib(room)?.optBoolean("tuned") == true -> "hand"
                    ks?.optBoolean("auto") == true -> "auto"
                    else -> "off"
                }
                render(ks)
                cameraButtons()
            }
        }
    }

    /**
     * The projector camera's two runs (owner 2026-12-10: on the phone and the wall too, only where there is a
     * camera). Asked of the wall each time: a projector without one says why not, and nothing is shown.
     */
    private fun cameraButtons() {
        Net.get(Net.relay(unit, "/api/align/auto")) { a ->
            Net.get(Net.relay(unit, "/api/focus/auto")) { f ->
                if (closed) return@get
                camBox.removeAllViews()
                val align = a?.optBoolean("available") == true
                val focus = f?.optBoolean("available") == true
                if (!align && !focus) return@get
                camBox.addView(K.text(act, "With the projector's camera · keep out of the picture for a few seconds", T.CAPTION, T.TEXT2))
                val r = K.row(act)
                if (align) r.addView(K.button(act, "Auto align", style = K.Style.TONAL, accent = accent) { autoAlign() }, K.lp(w = 0, weight = 1f))
                if (focus) r.addView(K.button(act, "Auto focus", style = K.Style.TONAL, accent = accent) { autoFocus() },
                    K.margins(K.lp(w = 0, weight = 1f), act, l = if (align) 10f else 0f))
                camBox.addView(r, K.margins(K.lp(), act, t = 8f))
            }
        }
    }

    /** Takes seconds (measures, then writes the alignment): straight to the wall, with time to answer. */
    private fun autoAlign() {
        act.say("Aligning…")
        val at = direct?.takeIf { !directFailed }
        Thread {
            fun relayed() = Net.execAt(Net.base, "POST", Net.relay(unit, "/api/align/auto"), readMs = 90_000)
            // The wall refusing this phone's token directly (401/403) or an old build (404): through the paired wall.
            val (code, r) = if (at != null) Net.execAt(at, "POST", "/api/align/auto", readMs = 90_000).let { if (it.first in setOf(401, 403, 404)) relayed() else it }
                else relayed()
            main.post {
                if (closed) return@post
                val why = r?.optString("error", "").orEmpty()
                when {
                    code == 0 || r == null -> act.say("The projector didn't answer", alert = true)
                    why.isNotEmpty() -> act.say(why, alert = true)
                    else -> { act.say("Aligned"); load() }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun autoFocus() {
        Net.post(Net.relay(unit, "/api/focus/auto")) { r ->
            val why = r?.optString("error", "").orEmpty()
            when {
                r == null -> act.say("The projector didn't answer", alert = true)
                why.isNotEmpty() -> act.say(why, alert = true)
                else -> act.say("Focusing: a pattern shows for a few seconds")
            }
        }
    }

    private fun takeRoom(room: JSONObject) {
        rev = room.optLong("rev", rev)
        val ps = room.optJSONArray("projectors")
        for (i in 0 until (ps?.length() ?: 0)) ps?.optJSONObject(i)?.takeIf { it.optString("unit_id") == unit }?.let {
            if (direct == null && !directFailed) direct = Net.wallAt(it.optString("addr"))
        }
    }

    private fun calib(room: JSONObject): JSONObject? {
        val a = room.optJSONObject("advanced")?.optJSONArray("calibs") ?: return null
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("unit_id") == unit }
    }

    // ---- the screen ----------------------------------------------------------------------------------

    private fun render(ks: JSONObject?) {
        modeBox.removeAllViews()
        modeBox.addView(K.segmented(act, listOf("auto" to "Automatic", "hand" to "By hand", "off" to "Off"), mode, accent) { m -> choose(m) })
        body.removeAllViews()
        when (mode) {
            "auto" -> {
                body.addView(K.text(act, "The tilt sensor squares the picture by itself every time the projector is moved.", T.BODY, T.TEXT2))
                val t = ks?.optJSONObject("tilt")
                val pitch = t?.optDouble("pitch", Double.NaN) ?: Double.NaN
                val roll = t?.optDouble("roll", Double.NaN) ?: Double.NaN
                if (!pitch.isNaN()) body.addView(K.text(act, tiltWords(pitch, roll), T.BODY, T.TEXT),
                    K.margins(K.lp(), act, t = 12f))
                if (ks?.optBoolean("oem_auto") == true) body.addView(K.text(act,
                    "The projector's own auto keystone is on in its menu, so it does the correcting.", T.CAPTION, T.TEXT2),
                    K.margins(K.lp(), act, t = 10f))
                body.addView(K.text(act, "Not quite right on this wall? Choose By hand and move the corners.", T.CAPTION, T.TEXT3),
                    K.margins(K.lp(), act, t = 12f))
            }
            "hand" -> renderHand()
            "off" -> body.addView(K.text(act,
                "No correction: the picture is the projector's full rectangle. Moving the projector changes nothing.", T.BODY, T.TEXT2))
        }
    }

    private fun tiltWords(pitch: Double, roll: Double): String {
        fun f(v: Double) = String.format(Locale.US, "%.1f°", Math.abs(v))
        val up = when { Math.abs(pitch) < 0.3 -> "level"; pitch > 0 -> "tilted ${f(pitch)} up"; else -> "tilted ${f(pitch)} down" }
        val side = if (roll.isNaN() || Math.abs(roll) < 0.3) "" else ", leaning ${f(roll)} to the ${if (roll > 0) "right" else "left"}"
        return "Now: $up$side."
    }

    private fun renderHand() {
        body.addView(K.text(act, "The picture stays as you set its corners.", T.BODY, T.TEXT2))
        body.addView(K.button(act, "Move the corners", Glyph.KEYSTONE, K.Style.FILLED, accent) { corners() }, K.margins(K.lp(), act, t = 14f))
        body.addView(K.button(act, "Full picture", Glyph.UNDO, K.Style.TONAL, accent = T.TEXT) {
            room("op=corners_reset") { act.say("The full picture, nothing corrected") }
        }, K.margins(K.lp(), act, t = 10f))
    }

    private fun corners() {
        act.startActivity(CornersActivity.intent(act, unit, wallName, accent))
        sheet.dismiss()
    }

    // ---- changing it -------------------------------------------------------------------------------

    private fun choose(m: String) {
        if (m == mode || busy) return
        // By hand begins where the picture is now, and with the first corner moved.
        if (m == "hand") return corners()
        busy = true
        val from = mode
        mode = m
        fun done(why: String?) {
            busy = false
            if (closed) return
            if (why != null) { act.say(why, alert = true); mode = from }
            load()
        }
        when (m) {
            // The hand corners are kept (turned off), so By hand brings them back.
            "auto" -> room("op=tune&on=0", quiet = true) {
                Net.post(Net.relay(unit, "/api/settings?auto_keystone=true")) { r ->
                    r?.optString("error")?.takeIf { it.isNotEmpty() }?.let { return@post done(it) }
                    Net.post(Net.relay(unit, "/api/keystone/correct")) { done(null) }
                }
            }
            else -> room("op=tune&on=0", quiet = true) {
                Net.post(Net.relay(unit, "/api/keystone/off")) { r -> done(r?.optString("error")?.takeIf { it.isNotEmpty() }) }
            }
        }
    }

    /**
     * One room edit for this projector. A stale revision is retried once with the one the wall
     * sends back.
     */
    private fun room(args: String, quiet: Boolean = false, retry: Boolean = true, ok: () -> Unit) {
        Net.post("/api/room?$args&unit=${enc(unit)}${if (rev >= 0) "&rev=$rev" else ""}") { r ->
            if (closed) return@post
            val why = r?.optString("error").orEmpty()
            when {
                r == null -> { act.say("The room didn't answer", alert = true); busy = false }
                why.isEmpty() -> { takeRoom(r); ok() }
                retry && r.has("rev") -> { takeRoom(r); room(args, quiet, false, ok) }
                // Turning off a hand alignment that isn't there is fine.
                quiet && why.contains("not fine-tuned") -> ok()
                else -> { act.say(why, alert = true); busy = false; load() }
            }
        }
    }

    /** This projector's own address: Auto align goes straight there. */
    private var direct: String? = null
    private var directFailed = false

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
