package io.github.bogdanr.polyorama.remote

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.util.Locale

/**
 * Settings › Cameras › Calibrate and Live camera on the phone (KC3, owner 2026-12-09: "From the phone
 * menu I can start calibration or the live camera. They both should be possible ... Live camera should
 * display the camera on the phone"). Both act on the wall picked in the sticky selector, through the
 * paired wall's relay.
 *
 *   Calibrate     starts the wall's automatic calibration (`POST /api/kinect/calibrate`, `mode=wall` =
 *                 nobody in front, a partial one) and follows it once a second: phase, progress, the
 *                 outcome or the reason it stopped; Cancel while it runs.
 *   Live camera   the Kinect's colour or depth picture (`GET /api/kinect/frame.jpg`), one frame after
 *                 the other while the sheet is open.
 */
class KinectScreen(
    private val act: MainActivity,
    private val unit: String,
    private val wallName: String,
    /** The projector's own colour ([T.wall]): every control in these sheets wears it, as the selector does. */
    private val accent: Int,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    /** Live camera: rgb, depth or ir (read by the frame thread). */
    @Volatile private var kind = "rgb"

    // ---- calibration -------------------------------------------------------------------------------

    fun calibrate() {
        val sheet = Sheet(act, "Calibrate the Kinect", wallName)
        val state = K.text(act, "Reading the wall…", T.BODY, T.TEXT)
        val detail = K.text(act, "", T.CAPTION, T.TEXT2)
        val buttons = K.row(act)
        sheet.content.addView(K.text(act,
            "Stripes flash on the wall: step out of the picture. Then stand still in the middle, about a metre " +
                "from the wall, facing it. Dark clothes and children are fine. With nobody in front, or with Wall only, " +
                "the wall alone gives a partial calibration.", T.CAPTION, T.TEXT2))
        sheet.content.addView(state, K.margins(K.lp(), act, t = 16f))
        sheet.content.addView(detail, K.margins(K.lp(), act, t = 6f))
        sheet.footer.addView(buttons, K.margins(K.lp(), act, t = 12f))
        sheet.onDismiss = { closed = true; main.removeCallbacksAndMessages(null) }
        var active: Boolean? = null

        fun post(arg: String) {
            Net.post(Net.relay(unit, "/api/kinect/calibrate$arg")) { r ->
                val why = r?.optString("error", "").orEmpty()
                if (r == null) act.say("The wall didn't answer", alert = true) else if (why.isNotEmpty()) act.say(why, alert = true)
            }
        }

        fun drawButtons(running: Boolean) {
            if (active == running) return
            active = running
            buttons.removeAllViews()
            if (running) {
                buttons.addView(K.button(act, "Cancel", style = K.Style.TONAL, accent = accent) { post("?cancel=1") }, K.lp(w = 0, weight = 1f))
            } else {
                buttons.addView(K.button(act, "Calibrate", style = K.Style.FILLED, accent = accent) { post("") }, K.lp(w = 0, weight = 1f))
                buttons.addView(K.button(act, "Wall only", style = K.Style.TONAL, accent = accent) { post("?mode=wall") },
                    K.margins(K.lp(w = 0, weight = 1f), act, l = 10f))
            }
        }

        fun poll() {
            if (closed) return
            Net.get(Net.relay(unit, "/api/kinect/calibrate")) { c ->
                if (closed) return@get
                if (c == null) {
                    state.text = "The wall didn't answer"
                    detail.text = ""
                } else {
                    val (s, d, running) = describe(c)
                    state.text = s
                    detail.text = d
                    drawButtons(running)
                }
                main.postDelayed({ poll() }, 1000)
            }
        }
        sheet.show()
        poll()
    }

    /** The calibration's state as a line, the detail under it and whether it runs. */
    private fun describe(c: JSONObject): Triple<String, String, Boolean> {
        val ses = c.optJSONObject("session")
        val phase = ses?.optString("phase").orEmpty()
        val running = ses != null && phase != "done" && phase != "failed"
        val m = c.optJSONObject("model")
        val saved = when {
            m == null -> "Not calibrated"
            m.optBoolean("partial") -> "Partly aligned (from the wall)"
            c.optBoolean("stale") -> "Needs re-aligning"
            else -> "Aligned"
        }
        if (ses == null) return Triple(saved, m?.let { "error %.1f %% of the picture, %d points".format(Locale.US, it.optDouble("error_pct"), it.optInt("points")) }.orEmpty(), false)
        val left = ses.optInt("place_left_s", 0)
        return when (phase) {
            "intro" -> Triple("Starting: step out of the picture", "", true)
            "scan_wall" -> Triple("Scanning the wall · ${(ses.optDouble("progress") * 100).toInt()} %", signal(ses), true)
            "place" -> Triple("Stand in the middle, about 1 m from the wall",
                if (ses.isNull("person_m")) "Nobody yet" + (if (left > 0) " · in $left s the wall alone is kept" else "")
                else "%.1f m from the wall".format(Locale.US, ses.optDouble("wall_m") - ses.optDouble("person_m")), true)
            "hold" -> Triple("Keep still", "", true)
            "scan_near" -> Triple("Scanning you · ${(ses.optDouble("progress") * 100).toInt()} %", signal(ses), true)
            "solving" -> Triple("Solving", "", true)
            "done" -> Triple(when (ses.optString("outcome")) {
                "still_aligned" -> "Still aligned"
                "refreshed" -> "Re-aligned from the wall"
                "partial" -> "Partly aligned"
                else -> "Aligned"
            }, listOfNotNull(
                ses.optDouble("error_cm").takeIf { !it.isNaN() }?.let { "about %.1f cm".format(Locale.US, it) },
                "${ses.optInt("wall_points")} points on the wall, ${ses.optInt("near_points")} on you",
                ses.optString("note").takeIf { it.isNotEmpty() && it != "null" },
            ).joinToString(" · "), false)
            else -> Triple("Couldn't align", ses.optString("error").takeIf { it != "null" }.orEmpty() + " · saved: $saved", false)
        }
    }

    private fun signal(ses: JSONObject) = if (ses.isNull("signal")) "" else "signal %.0f".format(Locale.US, ses.optDouble("signal"))

    // ---- live camera -------------------------------------------------------------------------------

    /**
     * [cams]: the projector's cameras (`kinect`, `projector`; CH6). Only the pictures it can give are offered:
     * the Kinect's colour, depth and infrared, and the built-in camera's. Empty (an older wall): the Kinect's.
     */
    fun camera(cams: Set<String> = emptySet()) {
        val sheet = Sheet(act, "Live camera", wallName)
        val opts = buildList {
            if (cams.isEmpty() || "kinect" in cams) addAll(listOf("rgb" to "Colour", "depth" to "Depth", "ir" to "Infrared"))
            if ("projector" in cams) add(BUILT_IN to if (cams.size > 1) "Projector" else "Camera")
        }
        kind = opts.first().first
        val img = ImageView(act).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        val info = K.text(act, "Connecting…", T.CAPTION, T.TEXT2)
        // K.segmented is drawn once with its selection: redrawn on every pick, so the highlight moves and
        // the first choice can be picked again (it never could: "on" was fixed when it was drawn)
        val seg = K.col(act)
        fun drawSeg() {
            seg.removeAllViews()
            seg.addView(K.segmented(act, opts, kind, accent) { kind = it; drawSeg() })
        }
        drawSeg()
        if (opts.size > 1) sheet.content.addView(seg)
        sheet.content.addView(img, K.margins(K.lp(), act, t = 12f))
        sheet.content.addView(info, K.margins(K.lp(), act, t = 8f))
        sheet.onDismiss = { closed = true }
        sheet.show()
        Thread {
            var frames = 0
            var since = System.currentTimeMillis()
            while (!closed) {
                val k = kind
                val bytes = Net.bytes(Net.relay(unit, if (k == BUILT_IN) "/api/camera/frame.jpg?q=70"
                    else "/api/kinect/frame.jpg?kind=$k&w=640&q=70&overlay=${if (k == "depth") 1 else 0}"))
                val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                frames++
                val now = System.currentTimeMillis()
                val fps = if (now - since > 0) frames * 1000.0 / (now - since) else 0.0
                if (now - since > 3000) { since = now; frames = 0 }
                main.post {
                    if (closed) return@post
                    if (bmp != null) { img.setImageBitmap(bmp); info.text = "%.1f frames a second".format(Locale.US, fps) }
                    else info.text = if (k == BUILT_IN) "No picture: the camera is measuring (auto align or focus) or a private scene is running"
                        else "No picture: the Kinect is off, unplugged, or a private scene is running"
                }
                try { Thread.sleep(if (bmp == null) 2000 else 80) } catch (e: InterruptedException) { break }
            }
        }.apply { isDaemon = true; name = "kinect-live" }.start()
    }

    private companion object {
        /** The built-in camera's picture in [kind]. */
        const val BUILT_IN = "builtin"
    }
}
