package io.github.bogdanr.polyorama.core.windows

import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.core.room.Surface
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * A place Ferestre takes the whole room to (owner 2026-12-22: "3-4 setări în funcție de locul în care vrem să fim
 * transportați"): what the front, side walls and ceiling show, all from one place, and what it sounds like. It is tied to
 * the room's surfaces, not to projectors: who shows the front is the room's map or a choice ([PlaceRoles]).
 *
 * [light]: when it looks good, by the sun at ([lat], [lon]); [from]..[to] ("12-01".."01-08", may cross New Year): its season.
 */
data class WindowPlace(
    val id: String,
    val name: String,
    val nameRo: String = "",
    val walls: Map<Surface, List<Pane>> = emptyMap(),
    val light: Light = Light.ANY,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    val tz: String = "",
    val from: String = "",
    val to: String = "",
    /** The sound bed ("waves-1", a file on the content bucket): most webcams are silent. */
    val ambience: String = "",
    val order: Int = 0,
) {
    enum class Light(val id: String) {
        ANY("any"), DAY("day"), NIGHT("night");
        companion object { fun byId(s: String?): Light = values().firstOrNull { it.id == s } ?: ANY }
    }

    fun title(lang: String): String = if (lang == "ro" && nameRo.isNotEmpty()) nameRo else name
    val seasonal: Boolean get() = from.isNotEmpty() && to.isNotEmpty()
    val sources: Set<String> get() = walls.values.flatten().flatMap { listOf(it.source) + it.alt }.toSet()
}

object WindowPlaces {
    /**
     * Home: the windows somebody put on each wall, and only those (owner 2026-12-23: "setăm unele care sunt agreate și le
     * lăsăm pe alea"). A camera that is merely added is never shown by itself.
     */
    const val OWN = "own"
    const val AUTO = "auto"
    const val MAX = 16
    private const val DAY_MS = 86_400_000L
    /** A choice made this long before the scene started still counts (the web page chooses, then starts). */
    const val EARLY_MS = 60_000L

    private val MMDD = Regex("(0[1-9]|1[0-2])-([0-2][0-9]|3[01])")
    private val SOUND = Regex("[a-z0-9][a-z0-9-]{0,39}")

    fun place(text: String): WindowPlace? = try { place(MiniJson.obj(text)) } catch (e: Exception) { null }

    fun place(o: Map<*, *>): WindowPlace? {
        val id = o["id"] as? String ?: return null
        if (!Windows.validId(id) || id == OWN || id == AUTO) return null
        val walls = (o["walls"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
            val s = Surface.byId(k as? String) ?: return@mapNotNull null
            Windows.panes(v as? List<*> ?: return@mapNotNull null).takeIf { it.isNotEmpty() }?.let { s to it }
        }.toMap()
        if (walls.isEmpty()) return null
        fun d(k: String, r: ClosedFloatingPointRange<Double>) = (o[k] as? Number)?.toDouble()?.takeIf { it in r } ?: Double.NaN
        fun day(k: String) = (o[k] as? String)?.takeIf { MMDD.matches(it) }.orEmpty()
        return WindowPlace(id, (o["name"] as? String)?.trim()?.take(40)?.ifEmpty { null } ?: id, (o["name_ro"] as? String)?.trim()?.take(40).orEmpty(),
            walls, WindowPlace.Light.byId(o["light"] as? String), d("lat", -90.0..90.0), d("lon", -180.0..180.0), Windows.validTz(o["tz"] as? String),
            day("from"), day("to"), validSound(o["ambience"] as? String), (o["order"] as? Number)?.toInt() ?: 0)
    }

    fun validSound(s: String?): String = s?.takeIf { SOUND.matches(it) }.orEmpty()

    fun map(p: WindowPlace): Map<String, Any?> = linkedMapOf(
        "id" to p.id, "name" to p.name, "name_ro" to p.nameRo,
        "walls" to p.walls.entries.sortedBy { it.key }.associate { (k, v) -> k.id to v.map(Windows::paneMap) },
        "light" to p.light.id, "lat" to p.lat.takeIf { !it.isNaN() }, "lon" to p.lon.takeIf { !it.isNaN() }, "tz" to p.tz,
        "from" to p.from, "to" to p.to, "ambience" to p.ambience, "order" to p.order,
    )

    fun encode(p: WindowPlace): String = MiniJson.write(map(p))

    fun sorted(all: Collection<WindowPlace>): List<WindowPlace> = all.sortedWith(compareBy({ it.order }, { it.id }))

    /** The sun's height above the horizon (degrees) at a place, good to about half a degree. */
    fun sunAltitude(tMs: Long, lat: Double, lon: Double): Double {
        val rad = PI / 180
        val n = tMs / DAY_MS.toDouble() - 10957.5 // days from J2000 (2000-01-01 12:00 UTC)
        val g = (357.528 + 0.9856003 * n) * rad
        val l = (280.460 + 0.9856474 * n + 1.915 * sin(g) + 0.020 * sin(2 * g)) * rad
        val e = 23.439 * rad
        val dec = asin(sin(e) * sin(l))
        val ra = kotlin.math.atan2(cos(e) * sin(l), cos(l))
        val gmst = (18.697374558 + 24.06570982441908 * n) * 15 * rad
        val ha = gmst + lon * rad - ra
        return asin(sin(lat * rad) * sin(dec) + cos(lat * rad) * cos(dec) * cos(ha)) / rad
    }

    fun inSeason(p: WindowPlace, tMs: Long): Boolean {
        if (!p.seasonal) return true
        val f = java.text.SimpleDateFormat("MM-dd", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val d = f.format(java.util.Date(tMs))
        return if (p.from <= p.to) d in p.from..p.to else d >= p.from || d <= p.to
    }

    /** The light there is right: up for a day view, down for a night one. */
    fun lit(p: WindowPlace, tMs: Long): Boolean {
        if (p.light == WindowPlace.Light.ANY || p.lat.isNaN() || p.lon.isNaN()) return true
        val a = sunAltitude(tMs, p.lat, p.lon)
        return if (p.light == WindowPlace.Light.DAY) a > 2.0 else a < 0.0
    }

    fun good(p: WindowPlace, tMs: Long): Boolean = inSeason(p, tMs) && lit(p, tMs)

    /**
     * Where the room goes by itself at [tMs]: a place in its season first (Christmas), then the day's turn among those whose
     * light is right, then one that looks good at any hour. The same answer on every wall: only the shared time decides.
     */
    fun auto(all: Collection<WindowPlace>, tMs: Long): WindowPlace? {
        val good = sorted(all).filter { good(it, tMs) }
        // A season over New Year is the holidays; any other one is only when a place is on offer.
        good.firstOrNull { it.seasonal && it.from > it.to }?.let { return it }
        val timed = good.filter { it.light != WindowPlace.Light.ANY }
        val from = timed.ifEmpty { good }.ifEmpty { return sorted(all).firstOrNull() }
        return from[Math.floorMod(floor(tMs / DAY_MS.toDouble()).toLong(), from.size.toLong()).toInt()]
    }

    /** What someone chose, and when ("sea 1797950137339"). */
    data class Choice(val id: String, val atMs: Long, val source: String = "") {
        fun encode() = "$id $atMs" + if (source.isEmpty()) "" else " $source"
        companion object {
            fun decode(s: String?): Choice? {
                val f = s?.trim()?.split(' ') ?: return null
                return Choice(f.getOrNull(0)?.takeIf { Windows.validId(it) } ?: return null, f.getOrNull(1)?.toLongOrNull() ?: return null,
                    f.getOrNull(2)?.takeIf { Windows.validId(it) }.orEmpty())
            }
        }
    }

    /**
     * The place of a scene that started at [t0Ms]: the choice made during it (or just before), else [auto] for that
     * moment (a place never changes by itself while people look at it). No places at all: [OWN].
     */
    fun current(all: Map<String, WindowPlace>, choice: Choice?, t0Ms: Long): String {
        if (choice != null && choice.atMs >= t0Ms - EARLY_MS && (choice.id == OWN || choice.id in all)) return choice.id
        return auto(all.values, t0Ms)?.id ?: OWN
    }

    /** One camera of a place on its own: what a projector alone in its room shows. */
    data class View(val place: String, val source: String)

    /**
     * Every camera with something to see now, place by place, each once, the front one first (owner 2026-12-24: alone in a
     * room the arrows did nothing by day, one place was lit and its other cameras were for walls that are not there).
     * Stand-ins stay stand-ins (Ocean Voyager opens with an advertisement).
     * A harbour made for the night is worth a look by day too; the Pacific at night is black.
     */
    fun views(all: Collection<WindowPlace>, tMs: Long): List<View> = sorted(all)
        .filter { inSeason(it, tMs) && (it.light == WindowPlace.Light.NIGHT || lit(it, tMs)) }
        .flatMap { p ->
            val panes = p.walls.entries.sortedBy { if (it.key == Surface.FRONT) -1 else it.key.ordinal }.flatMap { it.value }
            panes.map { View(p.id, it.source) }
        }.distinctBy { it.source }

    /** The next ([d] = 1) or previous of [views], round. */
    fun stepView(views: List<View>, cur: View, d: Int): View? {
        if (views.isEmpty()) return null
        val i = views.indexOf(cur).takeIf { it >= 0 } ?: views.indexOfFirst { it.source == cur.source }
        return views[if (i < 0) 0 else Math.floorMod(i + d, views.size)]
    }

    /**
     * [source] alone on the wall, in the window the place gives it (a porthole for the aquaria, the aluminium one at the
     * front wall's size for a view), with the place's stand-ins for it. Full only where the place has it full everywhere.
     */
    fun paneOf(p: WindowPlace, source: String): Pane? {
        val panes = p.walls.values.flatten()
        val own = panes.filter { it.source == source }
        val like = own.ifEmpty { panes.filter { source in it.alt } }
        val frame = like.firstOrNull { it.style != Style.FULL } ?: like.firstOrNull() ?: return null
        val size = panes.filter { it.style == frame.style }.maxByOrNull { it.w * it.h } ?: frame
        return Pane(source, 0.0, 0.0, size.w, size.h, frame.style, sound = own.any { it.sound }, alt = own.firstOrNull()?.alt.orEmpty())
    }

    /** Up / Down on the remote: the next place that looks good now, round; the home's own windows are one of them. */
    fun step(all: Collection<WindowPlace>, hasOwn: Boolean, cur: String, d: Int, tMs: Long): String {
        val ids = sorted(all).filter { it.id == cur || good(it, tMs) }.map { it.id } + (if (hasOwn || cur == OWN) listOf(OWN) else emptyList())
        if (ids.isEmpty()) return cur
        val i = ids.indexOf(cur)
        return ids[if (i < 0) 0 else Math.floorMod(i + d, ids.size)]
    }
}

/**
 * Which projector shows each surface of a place: a choice (a unit, or [NONE]), else the first one on that surface in the
 * room's map. One projector a surface: two copies of a view beside each other are no window.
 */
object PlaceRoles {
    const val NONE = "-"

    fun decode(text: String?): Map<Surface, String> = try {
        MiniJson.obj(text ?: "{}").mapNotNull { (k, v) -> Surface.byId(k)?.let { s -> (v as? String)?.takeIf { it.isNotEmpty() }?.let { s to it } } }.toMap()
    } catch (e: Exception) { emptyMap() }

    fun encode(m: Map<Surface, String>): String = MiniJson.write(m.entries.sortedBy { it.key }.associate { it.key.id to it.value })

    /** surface -> unit. [mapped]: the room's projectors in map order (row, then column) with their surface. */
    fun resolve(chosen: Map<Surface, String>, mapped: List<Pair<String, Surface>>): Map<Surface, String> {
        val here = mapped.map { it.first }.toSet()
        val out = chosen.filterValues { it in here }.toMutableMap()
        for ((unit, s) in mapped) if (s !in chosen || (chosen[s] != NONE && chosen[s] !in here)) if (s !in out && unit !in out.values) out[s] = unit
        return out
    }
}

/**
 * How a window behaves when its camera's picture goes away (owner 2026-12-23: a dropped stream looked like a glitch): the
 * last picture stays, then the glass mists over in that picture's own colours, then night falls outside. When the picture
 * is back it is morning first, then the mist goes. A window that has had no picture yet starts at night.
 */
class WindowVeil {
    /** How far the mist is, how far the night (0..1), and the live picture over the held one (0..1). */
    var mist = 1.0; private set
    var dusk = 1.0; private set
    var live = 0.0; private set
    private var c = DUSK_AT + DUSK_S
    /** Only the camera's picture, nothing over it. */
    val clear: Boolean get() = live >= 1.0 && mist <= 0.0 && dusk <= 0.0

    /** [dt] seconds more, with ([ok]) or without a picture. */
    fun step(dt: Double, ok: Boolean) {
        if (ok) {
            live = minOf(1.0, live + dt / FADE_S)
            val day = minOf(dusk * DAWN_S, dt)
            dusk = if (day < dt) 0.0 else dusk - day / DAWN_S
            mist = maxOf(0.0, mist - (dt - day) / CLEAR_S)
            // A picture that goes again half way through: on from here, not from the start.
            c = when { dusk > 0.0 -> DUSK_AT + dusk * DUSK_S; mist > 0.0 -> MIST_AT + mist * MIST_S; else -> 0.0 }
        } else {
            live = 0.0
            c = minOf(c + dt, DUSK_AT + DUSK_S)
            mist = ((c - MIST_AT) / MIST_S).coerceIn(0.0, 1.0)
            dusk = ((c - DUSK_AT) / DUSK_S).coerceIn(0.0, 1.0)
        }
    }

    companion object {
        const val MIST_AT = 5.0; const val MIST_S = 15.0
        const val DUSK_AT = 60.0; const val DUSK_S = 60.0
        const val DAWN_S = 0.8; const val CLEAR_S = 1.4; const val FADE_S = 0.6
    }
}

/**
 * The one wall a place is heard from (owner 2026-12-22: "audio on only one wall, preferably p3, where the sound card is"):
 * of the walls [showing] a window, the one that feeds the room's speakers ([usb] first, then a [jack]), else the front one.
 */
object SoundWall {
    fun of(showing: Map<Surface, String>, usb: Set<String>, jack: Set<String>): String? {
        val here = showing.entries.sortedBy { it.key }.map { it.value }
        return here.firstOrNull { it in usb } ?: here.firstOrNull { it in jack } ?: showing[Surface.FRONT] ?: here.firstOrNull()
    }
}

/** Is a camera's picture worth a window? Judged on a tiny copy of it. */
object PictureCheck {
    const val W = 16
    const val H = 9
    /** RGBA bytes: black (night, a dead camera) or one flat colour (an "off air" card). */
    fun dead(px: ByteArray): Boolean {
        var sum = 0.0; var n = 0
        val lo = intArrayOf(255, 255, 255); val hi = intArrayOf(0, 0, 0)
        for (i in 0 until px.size / 4) {
            for (c in 0..2) { val v = px[i * 4 + c].toInt() and 255; if (v < lo[c]) lo[c] = v; if (v > hi[c]) hi[c] = v; sum += v }
            n += 3
        }
        if (n == 0) return false
        return sum / n < 10.0 || (0..2).all { hi[it] - lo[it] <= 6 }
    }
}
