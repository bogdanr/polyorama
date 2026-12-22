package io.github.bogdanr.polyorama.core.windows

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.net.URI
import java.net.URLEncoder

/*
 * Ferestre / Windows (plan camera-windows v1, owner 2026-12-11): live cameras shown as windows on the walls,
 * the home's own (the NVR's) and a few from around the world, "so the room feels like it is somewhere else".
 *
 * Plain data, no Android: the cameras the home knows ([Source]) and the windows each projector's wall shows
 * ([Pane]). The cluster document holds both (`windows.src.<id>`, `windows.at.<unit>`), so every wall knows every
 * window and a wall that was off catches up. Only two looks (owner): a modern PVC window and a monitor.
 */

/** One request of a stream's address lookup: GET [url] (`{name}` filled from earlier steps), then [take] names values of its JSON answer by dotted path. */
data class Step(val url: String, val take: Map<String, String>)

/** Nothing cut off a camera's picture ([Source.trim]). */
val NO_TRIM = listOf(0.0, 0.0, 0.0, 0.0)

/** Where a source came from: added by hand, imported from the NVR (Frigate), or the public catalog. */
enum class Origin(val id: String) {
    OWN("own"), NVR("nvr"), CATALOG("catalog");
    companion object { fun byId(s: String?): Origin = values().firstOrNull { it.id == s } ?: OWN }
}

/** A camera the walls can show. */
data class Source(
    val id: String,
    val name: String,
    /** The stream the walls play: `rtsp://` or `http(s)://` (HLS). With [steps], what the last step finds replaces it. */
    val url: String,
    /** A second, larger stream (an NVR camera's main one), taken only by a window bigger on the wall than [url]'s picture. */
    val main: String = "",
    /** Where it is, as people say it ("Maui, Hawaii"); empty for the home's own cameras. */
    val place: String = "",
    /** A still of it (a JPEG URL: the NVR's latest frame), for the web page and the first moment of an overlay. */
    val still: String = "",
    /** How its address is found when it changes (a session API); empty = [url] as it is. */
    val steps: List<Step> = emptyList(),
    val origin: Origin = Origin.OWN,
    /** Its sound is worth hearing (an NVR camera, the sea); false = never played (most webcams send silence). */
    val sound: Boolean = true,
    /** The NVR's name for it (a Frigate camera): an import updates it instead of adding it twice. */
    val nvr: String = "",
    /** Its place's time zone (IANA, "Pacific/Honolulu"): a monitor shows the time there; empty = the home's own camera. */
    val tz: String = "",
    /** Where it is (degrees), for the weather there; NaN = unknown. */
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    /** It looks under water (an aquarium, a reef): a new window on it is a porthole (owner 2026-12-12). */
    val underwater: Boolean = false,
    /** What to cut off its picture (left, top, right, bottom, fractions): burned-in text, visitors' heads. */
    val trim: List<Double> = NO_TRIM,
    /** Home's own cameras: which comes first (1 = the front wall, 0 = after the numbered ones), and its look there. */
    val order: Int = 0,
    val look: Style? = null,
) {
    /** One of the home's own (the NVR's, or typed in without a place in the world): shown by [HomeWindows]. */
    val home: Boolean get() = origin == Origin.NVR || (origin == Origin.OWN && place.isEmpty() && tz.isEmpty())
    val located: Boolean get() = !lat.isNaN() && !lon.isNaN()
}

/**
 * The looks of a window on the wall (owner 2026-12-12: "Fereastră modernă de termopan și monitor sunt suficiente"), and
 * the whole picture with no frame at all ("un stream pe perete full screen fără nicio ramă", the same night).
 * [PVC] keeps its id (stored windows) but is drawn as a modern anthracite aluminium window set in a lit reveal ("ceva
 * fotorealist modern gen schuco antracit", owner 2026-12-12); [PORTHOLE] is the round one for aquaria ("hublou").
 */
enum class Style(val id: String) {
    PVC("pvc"), MONITOR("monitor"), FULL("full"), PORTHOLE("porthole");
    companion object { fun byId(s: String?): Style = values().firstOrNull { it.id == s } ?: PVC }
}

/** Which of a source's streams a window plays: the small one unless the window is bigger than its picture. */
enum class Quality(val id: String) {
    AUTO("auto"), SUB("sub"), MAIN("main");
    companion object { fun byId(s: String?): Quality = values().firstOrNull { it.id == s } ?: AUTO }
}

/**
 * One window on a projector's wall: which camera, where (centre, -1..1 across the picture, x right, y up, as a
 * video clip's placement) and how big (fractions of the picture's width and height). The picture fills the window,
 * cropped round its middle; a PVC window puts its frame inside that rectangle and its sill just under it.
 */
data class Pane(
    val source: String,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val w: Double = 0.5,
    val h: Double = 0.5,
    val style: Style = Style.PVC,
    val sound: Boolean = true,
    val quality: Quality = Quality.AUTO,
    /** Cameras to show instead while [source] is black, off air or silent on the line, in order. */
    val alt: List<String> = emptyList(),
) {
    fun clamped(): Pane {
        val ww = w.coerceIn(Windows.MIN_SIZE, 1.0)
        val hh = h.coerceIn(Windows.MIN_SIZE, 1.0)
        return copy(x = x.coerceIn(-1.0, 1.0), y = y.coerceIn(-1.0, 1.0), w = ww, h = hh)
    }
}

object Windows {
    /** The scene's id (launcher card, `POST /api/scene?id=windows`). */
    const val SCENE = "windows"
    /** Windows on one wall: each is a live decoder (W0 measures how many a wall takes). */
    const val MAX_PANES = 4
    const val MAX_SOURCES = 64
    const val MIN_SIZE = 0.08
    /** How long Home Assistant's camera stays over whatever the wall shows, by default (owner: 10 s). */
    const val OVERLAY_S = 10
    const val OVERLAY_MAX_S = 600

    private val ID = Regex("[a-z0-9][a-z0-9-]{0,39}")
    fun validId(id: String?): Boolean = id != null && ID.matches(id)

    /** An id made from [name] (lower case, dashes), unique against [taken]. */
    fun slug(name: String, taken: Set<String> = emptySet()): String {
        val folded = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        val base = folded.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trim('-').ifEmpty { "camera" }
        if (base !in taken) return base
        var i = 2
        while ("$base-$i" in taken) i++
        return "$base-$i"
    }

    /** Streams and stills the walls may open: RTSP and HTTP(S) only. */
    fun validUrl(u: String): Boolean {
        val s = u.trim()
        if (s.isEmpty() || s.length > 2048 || s.any { it.isWhitespace() }) return false
        val scheme = s.substringBefore("://", "").lowercase()
        return scheme in setOf("rtsp", "rtsps", "http", "https") && s.length > scheme.length + 3
    }

    private val SECRET_PARAM = Regex("(?i)^(pass|password|pwd|token|key|apikey|api_key|auth|sign|signature|sig|secret|wmsauthsign)$")

    /**
     * [u] as the web page and the logs may show it: a password in the address (`user:pass@`) and secret-looking
     * query values become `***`. Saving a source whose address comes back like this keeps the stored one ([keep]).
     */
    fun redact(u: String): String {
        if (u.isEmpty()) return u
        val scheme = u.substringBefore("://", "")
        if (scheme.isEmpty()) return u
        val rest = u.substring(scheme.length + 3)
        val authEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val auth = rest.substring(0, authEnd)
        val at = auth.lastIndexOf('@')
        val host = if (at < 0) auth else auth.substring(0, at).let { cred ->
            val user = cred.substringBefore(':')
            if (':' in cred) "$user:***@" else "$user@"
        } + auth.substring(at + 1)
        var tail = rest.substring(authEnd)
        val q = tail.indexOf('?')
        if (q >= 0) {
            val frag = tail.indexOf('#', q).let { if (it < 0) tail.length else it }
            val params = tail.substring(q + 1, frag).split('&').joinToString("&") { p ->
                val k = p.substringBefore('=')
                if ('=' in p && SECRET_PARAM.matches(k)) "$k=***" else p
            }
            tail = tail.substring(0, q + 1) + params + tail.substring(frag)
        }
        return "$scheme://$host$tail"
    }

    /** The address to store for a source saved from the web page: [posted], unless it is [stored]'s redacted form. */
    fun keep(posted: String, stored: String?): String =
        if (stored != null && posted.isNotEmpty() && posted == redact(stored)) stored else posted

    /** [s] as the web page sees it: no passwords in its addresses. */
    fun redacted(s: Source): Source = s.copy(url = redact(s.url), main = redact(s.main), still = redact(s.still),
        steps = s.steps.map { it.copy(url = redact(it.url)) })

    // ---- codec -------------------------------------------------------------------------------------------------

    fun encode(s: Source): String = MiniJson.write(sourceMap(s))

    fun sourceMap(s: Source): Map<String, Any?> = linkedMapOf(
        "id" to s.id, "name" to s.name, "url" to s.url, "main" to s.main, "place" to s.place, "still" to s.still,
        "steps" to s.steps.map { linkedMapOf("url" to it.url, "take" to LinkedHashMap(it.take)) },
        "origin" to s.origin.id, "sound" to s.sound, "nvr" to s.nvr,
        "tz" to s.tz, "lat" to s.lat.takeIf { !it.isNaN() }, "lon" to s.lon.takeIf { !it.isNaN() }, "underwater" to s.underwater,
        "trim" to s.trim.takeIf { it != NO_TRIM }, "order" to s.order.takeIf { it != 0 }, "look" to s.look?.id,
    )

    /** Four fractions (left, top, right, bottom) that leave at least a third of the picture each way; else no trim. */
    fun validTrim(l: List<*>?): List<Double> {
        val t = l.orEmpty().map { (it as? Number)?.toDouble() ?: return NO_TRIM }
        return if (t.size == 4 && t.all { it in 0.0..0.6 } && t[0] + t[2] <= 0.67 && t[1] + t[3] <= 0.67) t else NO_TRIM
    }

    /** A time zone the walls know; anything else is dropped (empty). */
    fun validTz(tz: String?): String {
        val z = tz?.trim().orEmpty()
        if (z.isEmpty() || z.length > 40) return ""
        return if (java.util.TimeZone.getAvailableIDs().contains(z)) z else ""
    }

    /** A source from its stored text; null when it is not one (a wall never fails on a bad entry). */
    fun source(text: String): Source? = try { source(MiniJson.obj(text)) } catch (e: Exception) { null }

    fun source(o: Map<*, *>): Source? {
        val id = o["id"] as? String ?: return null
        val url = (o["url"] as? String).orEmpty().trim()
        if (!validId(id)) return null
        val steps = (o["steps"] as? List<*>).orEmpty().mapNotNull { st ->
            val m = st as? Map<*, *> ?: return@mapNotNull null
            val su = (m["url"] as? String)?.trim()?.takeIf { validUrl(it.replace(Regex("\\{\\w+\\}"), "x")) } ?: return@mapNotNull null
            val take = (m["take"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> if (k is String && v is String && k.isNotEmpty()) k to v else null }.toMap()
            Step(su, take)
        }
        if (!validUrl(url) && steps.isEmpty()) return null
        return Source(
            id = id,
            name = (o["name"] as? String)?.trim()?.take(60)?.ifEmpty { null } ?: id,
            url = url,
            main = (o["main"] as? String)?.trim()?.takeIf { validUrl(it) }.orEmpty(),
            place = (o["place"] as? String)?.trim()?.take(60).orEmpty(),
            still = (o["still"] as? String)?.trim()?.takeIf { validUrl(it) }.orEmpty(),
            steps = steps.take(4),
            origin = Origin.byId(o["origin"] as? String),
            sound = o["sound"] as? Boolean ?: true,
            nvr = (o["nvr"] as? String)?.trim()?.take(60).orEmpty(),
            tz = validTz(o["tz"] as? String),
            lat = (o["lat"] as? Number)?.toDouble()?.takeIf { it in -90.0..90.0 } ?: Double.NaN,
            lon = (o["lon"] as? Number)?.toDouble()?.takeIf { it in -180.0..180.0 } ?: Double.NaN,
            underwater = o["underwater"] as? Boolean ?: false,
            trim = validTrim(o["trim"] as? List<*>),
            order = (o["order"] as? Number)?.toInt()?.coerceIn(0, 99) ?: 0,
            look = (o["look"] as? String)?.let { l -> Style.values().firstOrNull { it.id == l } },
        )
    }

    /** The style a new window on [s] gets: a porthole on an aquarium, a window elsewhere. */
    fun defaultStyle(s: Source?): Style = if (s?.underwater == true) Style.PORTHOLE else Style.PVC

    fun encode(panes: List<Pane>): String = MiniJson.write(panes.map(::paneMap))

    fun paneMap(p: Pane): Map<String, Any?> = linkedMapOf(
        "source" to p.source, "x" to round(p.x), "y" to round(p.y), "w" to round(p.w), "h" to round(p.h),
        "style" to p.style.id, "sound" to p.sound, "quality" to p.quality.id,
    ) + (if (p.alt.isEmpty()) emptyMap() else mapOf("alt" to p.alt))

    private fun round(v: Double) = Math.round(v * 10000.0) / 10000.0

    /** A wall's windows from their stored text (bad entries dropped, at most [MAX_PANES]). */
    fun panes(text: String): List<Pane> = try { panes(MiniJson.parse(text) as? List<*> ?: emptyList<Any?>()) } catch (e: Exception) { emptyList() }

    fun panes(list: List<*>): List<Pane> = list.mapNotNull { pane(it as? Map<*, *> ?: return@mapNotNull null) }.take(MAX_PANES)

    fun pane(m: Map<*, *>): Pane? {
        val src = m["source"] as? String ?: return null
        if (!validId(src)) return null
        fun d(k: String, def: Double) = (m[k] as? Number)?.toDouble()?.takeIf { !it.isNaN() } ?: def
        return Pane(src, d("x", 0.0), d("y", 0.0), d("w", 0.5), d("h", 0.5), Style.byId(m["style"] as? String),
            m["sound"] as? Boolean ?: true, Quality.byId(m["quality"] as? String),
            (m["alt"] as? List<*>).orEmpty().mapNotNull { (it as? String)?.takeIf(::validId) }.take(3)).clamped()
    }
}

/** Where a window sits in a picture of `W` x `H` px, and what of the video fills it. */
object PaneFit {
    /** A rectangle in px, y up (GL). */
    data class Rect(val l: Double, val b: Double, val r: Double, val t: Double) {
        val w get() = r - l
        val h get() = t - b
        val cx get() = (l + r) / 2
        val cy get() = (b + t) / 2
        fun inset(d: Double) = Rect(l + d, b + d, r - d, t - d)
    }

    /** The window's outer rectangle (the PVC frame's outer edge, the monitor's outline); the whole picture for [Style.FULL]. */
    fun rect(p: Pane, width: Int, height: Int): Rect {
        if (p.style == Style.FULL) return Rect(0.0, 0.0, width.toDouble(), height.toDouble())
        val w = p.w * width
        val h = p.h * height
        val cx = (p.x + 1.0) / 2.0 * width
        val cy = (p.y + 1.0) / 2.0 * height
        return Rect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }

    /** A window's frame and sash together, px: about a tenth of its shorter side (a real one's 136 mm on 1.4 m), 0.6 % to 3.8 % of the picture's width. */
    fun profile(r: Rect, width: Int): Double = (minOf(r.w, r.h) * 0.095).coerceIn(width * 0.006, width * 0.038)

    /** The glass a style leaves for the picture inside its outer rectangle [r] (a porthole: the square round its round glass). */
    fun glass(p: Pane, r: Rect, width: Int): Rect = when (p.style) {
        Style.PVC -> r.inset(profile(r, width))
        Style.MONITOR -> r.inset(monitorLine(width))
        Style.FULL -> r
        Style.PORTHOLE -> { val g = portholeGlass(r); Rect(r.cx - g, r.cy - g, r.cx + g, r.cy + g) }
    }

    /** A porthole's outer radius: the biggest circle in its rectangle. */
    fun portholeRadius(r: Rect): Double = minOf(r.w, r.h) / 2

    /** A porthole's glass radius: inside the flange and the clamping ring. */
    fun portholeGlass(r: Rect): Double = portholeRadius(r) * PORTHOLE_GLASS

    const val PORTHOLE_GLASS = 0.83

    /**
     * Where a window's sash is, 0 = closed, 1 = open: the [target] it moves to, [ms] since the last step, eased so
     * it starts and stops softly. Opening and closing take [OPEN_MS].
     */
    fun sashStep(now: Double, target: Boolean, ms: Double): Double {
        val d = ms / OPEN_MS
        return if (target) minOf(1.0, now + d) else maxOf(0.0, now - d)
    }

    /** The sash's swing angle (radians, into the room) for a linear position [x] 0..1: smooth start and stop, at most 70° (wider, the sash is seen edge-on and no longer reads as one). */
    fun swing(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) * Math.toRadians(70.0) }

    const val OPEN_MS = 900.0

    /** How much of the wall a window takes (a full-screen one: all of it). */
    fun area(p: Pane): Double = if (p.style == Style.FULL) 1.0 else p.w * p.h

    /** A monitor's outline, px (the design system's stroke, 4 px at 1280). */
    fun monitorLine(width: Int): Double = maxOf(3.0, 4.0 * width / 1280.0)

    /** A wide PVC window has two sashes and a mullion between them. */
    fun sashes(r: Rect): Int = if (r.w / r.h > 1.3) 2 else 1

    /**
     * The part of a [vw] x [vh] video that covers a [gw] x [gh] glass, centred: (u0, v0, u1, v1), v0 = the top.
     * Unknown size (0): all of it.
     */
    fun cover(vw: Int, vh: Int, gw: Double, gh: Double, trim: List<Double> = NO_TRIM): DoubleArray {
        if (trim != NO_TRIM && vw > 0 && vh > 0) {
            val tw = 1 - trim[0] - trim[2]; val th = 1 - trim[1] - trim[3]
            val c = cover(maxOf(1, (vw * tw).toInt()), maxOf(1, (vh * th).toInt()), gw, gh)
            return doubleArrayOf(trim[0] + c[0] * tw, trim[1] + c[1] * th, trim[0] + c[2] * tw, trim[1] + c[3] * th)
        }
        if (vw <= 0 || vh <= 0 || gw <= 0 || gh <= 0) return doubleArrayOf(0.0, 0.0, 1.0, 1.0)
        val va = vw.toDouble() / vh
        val ga = gw / gh
        return if (va > ga) { val k = ga / va; doubleArrayOf((1 - k) / 2, 0.0, (1 + k) / 2, 1.0) }
        else { val k = va / ga; doubleArrayOf(0.0, (1 - k) / 2, 1.0, (1 + k) / 2) }
    }

    /**
     * The main stream instead of the small one (owner 2026-12-12: the small one "atât timp cât fereastra ... nu are
     * rezoluție mai mare decât rezoluția stream-ului"): asked for, or the window is more than 10 % wider on the wall
     * than the small stream's picture. Unknown picture size: the small one.
     */
    fun useMain(p: Pane, hasMain: Boolean, glassW: Double, subW: Int): Boolean = hasMain && when (p.quality) {
        Quality.MAIN -> true
        Quality.SUB -> false
        Quality.AUTO -> subW > 0 && glassW > subW * 1.1
    }

    /** The one window of a wall whose sound plays: the biggest with sound on (one voice per wall); -1 = none. */
    fun voice(panes: List<Pane>, sources: Map<String, Source>): Int =
        panes.indices.filter { panes[it].sound && sources[panes[it].source]?.sound == true }.maxByOrNull { area(panes[it]) } ?: -1
}

/**
 * The corner of a monitor (owner 2026-12-12: our own clock "nu ajută la nimic"): where the camera is, the time there
 * and its weather, "Maui, Hawaii · 07:42 · 24°". The home's own cameras (no time zone) say nothing.
 */
object PlaceLine {
    fun text(s: Source, nowMs: Long, tempC: Double?): String {
        if (s.tz.isEmpty()) return ""
        val f = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone(s.tz) }
        val parts = mutableListOf<String>()
        if (s.place.isNotEmpty()) parts += s.place
        parts += f.format(java.util.Date(nowMs))
        if (tempC != null && !tempC.isNaN()) parts += "${Math.round(tempC)}°"
        return parts.joinToString(" · ")
    }

    /** Open-Meteo's forecast call for the temperature now at [s] (no key, no account; coordinates of a public place only). */
    fun weatherUrl(s: Source): String? = if (!s.located || s.origin == Origin.NVR) null else
        "https://api.open-meteo.com/v1/forecast?latitude=${"%.3f".format(java.util.Locale.ROOT, s.lat)}" +
            "&longitude=${"%.3f".format(java.util.Locale.ROOT, s.lon)}&current=temperature_2m"

    /** The temperature in Open-Meteo's answer; null when it has none. */
    fun temperature(json: String): Double? = try {
        ((MiniJson.obj(json)["current"] as? Map<*, *>)?.get("temperature_2m") as? Number)?.toDouble()
    } catch (e: Exception) { null }
}

/** A stream's address found through its [Step]s (a session API that hands out the current one). */
object Resolve {
    /** Runs [steps] with [get] (URL -> body); the address is the `url` value the last step took. Throws on failure. */
    fun run(steps: List<Step>, get: (String) -> String, nowMs: Long = System.currentTimeMillis()): String {
        val vars = linkedMapOf("now" to nowMs.toString())
        for (s in steps) {
            val body = get(fill(s.url, vars))
            val json = MiniJson.parse(body)
            for ((name, path) in s.take) {
                val v = path(json, path) ?: throw IllegalStateException("no '$path' in the answer of ${Windows.redact(s.url)}")
                vars[name] = when (v) { is Double -> if (v == Math.floor(v)) v.toLong().toString() else v.toString(); else -> v.toString() }
            }
        }
        val u = vars["url"] ?: throw IllegalStateException("no step took 'url'")
        if (!Windows.validUrl(u)) throw IllegalStateException("not a stream address: ${Windows.redact(u)}")
        return u
    }

    /** [template] with `{name}` replaced by [vars] (URL-encoded inside a query, as they are elsewhere). */
    fun fill(template: String, vars: Map<String, String>): String {
        val q = template.indexOf('?')
        return Regex("\\{(\\w+)\\}").replace(template) { m ->
            val v = vars[m.groupValues[1]] ?: return@replace m.value
            if (q >= 0 && m.range.first > q) URLEncoder.encode(v, "UTF-8") else v
        }
    }

    /** The value at [path] (`a.b.0.c`) of a parsed JSON value; null when it is not there. */
    fun path(json: Any?, path: String): Any? {
        var cur = json
        for (part in path.split('.')) {
            val c = cur
            val i = part.toIntOrNull()
            cur = when {
                c is Map<*, *> -> c[part]
                c is List<*> && i != null -> c.getOrNull(i)
                else -> null
            } ?: return null
        }
        return cur
    }
}

/** The NVR's cameras as sources (Frigate's `/api/config`; go2rtc restreams them over RTSP, no password). */
object FrigateImport {
    class Cam(val name: String, val sub: String, val main: String)

    /** The Frigate camera name our Kinect bridge gives a projector's Kinect by default. */
    const val KINECT = "kinect_"

    /** go2rtc's RTSP port (`go2rtc.rtsp.listen`, ":8554" by default). */
    fun rtspPort(config: Map<String, Any?>): Int {
        val listen = ((config["go2rtc"] as? Map<*, *>)?.get("rtsp") as? Map<*, *>)?.get("listen") as? String
        return listen?.substringAfterLast(':')?.toIntOrNull() ?: 8554
    }

    /**
     * Every enabled camera with its go2rtc streams: a "Sub"/"Main" pair from its live view's streams when it has
     * one, its only stream (as the small one) otherwise, or a go2rtc stream of its own name. The projectors' own
     * Kinects (`kinect_<unit>`, [KINECT]) look into the room, not out of it: they are no window.
     */
    fun cameras(config: Map<String, Any?>): List<Cam> {
        val cams = config["cameras"] as? Map<*, *> ?: return emptyList()
        val go2rtc = ((config["go2rtc"] as? Map<*, *>)?.get("streams") as? Map<*, *>)?.keys?.map { it.toString() }?.toSet().orEmpty()
        return cams.mapNotNull { (k, v) ->
            val name = k as? String ?: return@mapNotNull null
            val cam = v as? Map<*, *> ?: return@mapNotNull null
            if (cam["enabled"] == false || name.startsWith(KINECT)) return@mapNotNull null
            val streams = ((cam["live"] as? Map<*, *>)?.get("streams") as? Map<*, *>).orEmpty()
                .mapNotNull { (l, s) -> if (l is String && s is String && s.isNotEmpty()) l to s else null }
            val sub = streams.firstOrNull { it.first.contains("sub", ignoreCase = true) }?.second
            val main = streams.firstOrNull { it.first.contains("main", ignoreCase = true) && it.second != sub }?.second
            when {
                sub != null -> Cam(name, sub, main.orEmpty())
                streams.size == 1 -> Cam(name, streams[0].second, "")
                streams.size >= 2 -> Cam(name, streams[1].second, streams[0].second) // no labels: first = main, as Frigate lists them
                name in go2rtc -> Cam(name, name, "")
                else -> null
            }
        }
    }

    /** Which cameras send pictures now, from Frigate's `/api/stats` ([Source.nvr] names); null when it does not say. */
    fun alive(stats: Map<String, Any?>): Set<String>? {
        val cams = stats["cameras"] as? Map<*, *> ?: return null
        return cams.mapNotNull { (k, v) -> (k as? String)?.takeIf { (((v as? Map<*, *>)?.get("camera_fps") as? Number)?.toDouble() ?: 0.0) > 0.0 } }.toSet()
    }

    /** [config]'s cameras as sources, streamed by the go2rtc next to the Frigate at [frigateUrl]. */
    fun sources(config: Map<String, Any?>, frigateUrl: String, taken: Set<String> = emptySet()): List<Source> {
        val base = frigateUrl.trim().trimEnd('/')
        val host = try { URI(base).host } catch (e: Exception) { null } ?: return emptyList()
        val port = rtspPort(config)
        val used = taken.toMutableSet()
        return cameras(config).map { c ->
            val id = Windows.slug(c.name, used).also { used += it }
            Source(
                id = id,
                name = pretty(c.name),
                url = "rtsp://$host:$port/${c.sub}",
                main = if (c.main.isEmpty()) "" else "rtsp://$host:$port/${c.main}",
                still = "$base/api/${c.name}/latest.jpg?h=360",
                origin = Origin.NVR,
                nvr = c.name,
            )
        }
    }

    /** "front_yard" -> "Front yard". */
    fun pretty(name: String): String = name.replace('_', ' ').replace('-', ' ').trim().replaceFirstChar { it.uppercaseChar() }
}

/** The public catalog (R2 `windows/catalog.json`): `{"version":1,"sources":[...]}`, each one as [Windows.source]. */
object WindowsCatalog {
    /**
     * [s] with what the catalog knows of it and it lacks (time zone, coordinates, under water): a camera added from
     * the catalog before those were in it gets them without being added again.
     */
    fun enrich(s: Source, catalog: Map<String, Source>): Source {
        val c = catalog[s.id] ?: return s
        // The catalog's own, or the same camera typed in by hand (same address): never a home camera of the same name.
        if (s.origin != Origin.CATALOG && (s.origin == Origin.NVR || s.url != c.url || s.steps != c.steps)) return s
        return s.copy(
            tz = s.tz.ifEmpty { c.tz },
            lat = if (s.lat.isNaN()) c.lat else s.lat,
            lon = if (s.lon.isNaN()) c.lon else s.lon,
            underwater = s.underwater || c.underwater,
            place = s.place.ifEmpty { c.place },
            trim = if (s.trim == NO_TRIM) c.trim else s.trim,
        )
    }

    /** The catalog's places (the room as a whole somewhere else), next to its cameras. */
    fun places(text: String): List<WindowPlace> = try {
        (MiniJson.obj(text)["places"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let(WindowPlaces::place) }.distinctBy { it.id }
    } catch (e: Exception) { emptyList() }

    fun parse(text: String): List<Source> = try {
        (MiniJson.obj(text)["sources"] as? List<*>).orEmpty()
            .mapNotNull { (it as? Map<*, *>)?.let { m -> Windows.source(m) } }
            .map { it.copy(origin = Origin.CATALOG) }
            .distinctBy { it.id }
    } catch (e: Exception) { emptyList() }
}
