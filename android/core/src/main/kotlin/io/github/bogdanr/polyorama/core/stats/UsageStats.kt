package io.github.bogdanr.polyorama.core.stats

import java.time.LocalDate

/**
 * What this projector tells about its use (`android/tools/stats`, the server; its `report.js` checks the same format):
 * for each day, which scenes and apps were on the lit wall, how often they were started and for how long. The totals of a
 * day are sent whole each time, so a report that is lost or sent twice changes nothing. Days that were not sent yet
 * wait here, on flash.
 *
 * Kept as text lines ([toText]); an unknown line is ignored.
 */
class UsageStats {
    /** `YYYYMMDD-xxxx`: the install's day and four random characters; empty until the clock is known. */
    var id = ""
        private set
    /** IDs the server still has to forget ([forget]). */
    val forgetting = LinkedHashSet<String>()
    /** The last "delete my data" of the home this projector has followed. */
    var forgetSeen = ""
    /** The day of the last report that was taken. */
    var sentDay = ""
        private set
    /** What that report said, without the envelope: nothing new to say = nothing to send. */
    private var sentKey = ""

    private class Use(var starts: Int = 0, var ms: Long = 0)
    private val days = LinkedHashMap<String, LinkedHashMap<String, Use>>()
    /** Devices seen on this projector and the day each was last there. */
    private val devices = LinkedHashMap<String, String>()

    /** How long the projector had power on each day, lamp lit or not, and how hot it got: the last [HEALTH_DAYS] days. */
    private class Power(var ms: Long = 0, var maxC: Int = 0)
    private val power = LinkedHashMap<String, Power>()
    /** The first day [power] was counted: a day after it without power is a day off, one before it is unknown. */
    private var poweredSince = ""
    private var powerMono = -1L
    private var earlyPower = Power()

    private var last: String? = null
    private var lastMono = -1L
    /** Seen before the clock was known (there is no battery clock): counted for the day it turns out to be. */
    private val early = LinkedHashMap<String, Use>()

    /** Gives the projector its ID. [sinceMs]: when the app first started here, if the clock was right then. */
    fun install(today: String, sinceDay: String?, random: () -> Int) {
        if (id.isNotEmpty()) return
        val day = sinceDay?.takeIf { it in EPOCH..today } ?: today
        id = day.replace("-", "") + "-" + (1..4).map { ALPHABET[Math.floorMod(random(), ALPHABET.length)] }.joinToString("")
    }

    private val installed get() = id.take(8).let { "${it.take(4)}-${it.substring(4, 6)}-${it.substring(6)}" }

    /**
     * One look at the wall: [item] is on it (null: the lamp is off, or it is something that is never counted).
     * [today] is null while the clock is not known. The time since the last look goes to what was there then.
     */
    fun look(monoMs: Long, today: String?, item: String?) {
        if (today != null && early.isNotEmpty()) {
            for ((k, u) in early) use(days, today, k)?.let { it.starts += u.starts; it.ms += u.ms }
            early.clear()
        }
        val dt = if (lastMono < 0) 0 else (monoMs - lastMono).coerceIn(0, MAX_GAP_MS)
        lastMono = monoMs
        val was = last
        last = item?.takeIf { ITEM.matches(it) }
        fun at(k: String) = if (today == null) early.getOrPut(k) { Use() } else use(days, today, k)
        if (was != null) at(was)?.let { it.ms += dt }
        if (last != null && last != was) at(last!!)?.let { it.starts++ }
        while (days.size > MAX_DAYS) days.remove(days.keys.min())
    }

    /** The projector is on, [c] degrees warm (0: unknown). Called with every sample, lit or dark. */
    fun powered(monoMs: Long, today: String?, c: Int) {
        val dt = if (powerMono < 0) 0 else (monoMs - powerMono).coerceIn(0, MAX_DARK_GAP_MS)
        powerMono = monoMs
        fun Power.add(ms: Long, t: Int) { this.ms += ms; if (t in 1..150) maxC = maxOf(maxC, t) }
        if (today == null) return earlyPower.add(dt, c)
        if (poweredSince.isEmpty()) poweredSince = today
        val p = power.getOrPut(today) { Power() }
        p.add(earlyPower.ms + dt, earlyPower.maxC); p.add(0, c)
        earlyPower = Power()
        val old = LocalDate.parse(today).minusDays(HEALTH_DAYS - 1L).toString()
        power.keys.removeAll { it < old || it > today }
    }

    private fun use(m: LinkedHashMap<String, LinkedHashMap<String, Use>>, day: String, item: String): Use? {
        val d = m.getOrPut(day) { LinkedHashMap() }
        return d[item] ?: if (d.size >= MAX_ITEMS) null else Use().also { d[item] = it }
    }

    fun saw(today: String, now: Collection<String>) {
        for (d in now) if (DEVICE.matches(d)) devices[d] = today
        val old = LocalDate.parse(today).minusDays(KEEP_DEVICE_DAYS).toString()
        devices.entries.removeAll { it.value < old }
    }

    /** The parts of a report this class does not know. */
    data class About(val version: String, val code: Long, val channel: String, val dev: Boolean, val model: String, val soc: String,
                     val android: Int, val walls: Int, val hw: Hw)

    /** What the projector is: [panel] `1280x720`, [focus]: a focus motor, [fw]: the maker's firmware. */
    data class Hw(val panel: String, val focus: Boolean, val root: Boolean, val ramMb: Int, val fw: String)

    /** How it is doing now. [crashes]: of this version, in the last seven days. [wifiDbm]: 0 = no Wi-Fi. */
    data class Now(val lampHours: Int, val crashes: Int, val freeMb: Int, val wifiDbm: Int)

    /** A report ready to send, and what to remember when it was taken ([taken]). */
    class Report(val body: String, internal val key: String, internal val days: Map<String, String>, internal val id: String)

    // (An item that only ran a few seconds past midnight says nothing.)
    private fun use(items: Map<String, Use>) = items.entries.filter { it.value.starts > 0 || minutes(it.value.ms) > 0 }.joinToString(",", "{", "}") { (k, u) ->
        "\"$k\":[${u.starts.coerceAtMost(5000)},${minutes(u.ms)}]" }

    private fun health(n: Now): String {
        val newest = power.keys.maxOrNull() ?: return ""
        val first = LocalDate.parse(poweredSince)
        val days = generateSequence(LocalDate.parse(newest)) { it.minusDays(1) }.take(HEALTH_DAYS).takeWhile { it >= first }.map { power[it.toString()] }.toList()
        return "\"health\":{\"day\":\"$newest\",\"on\":[${days.joinToString(",") { minutes(it?.ms ?: 0).toString() }}]," +
            "\"max_c\":[${days.joinToString(",") { (it?.maxC ?: 0).toString() }}],\"lamp_h\":${n.lampHours.coerceIn(0, 200_000)}," +
            "\"crashes\":${n.crashes.coerceIn(0, 999)},\"free_mb\":${n.freeMb.coerceIn(0, 9_999_999)},\"wifi_dbm\":${n.wifiDbm.coerceIn(-126, 0)}},"
    }

    /** [now] never makes a report due by itself ([news]): it goes along with the next one, at least once a day. */
    fun report(a: About, now: Now): Report {
        // A day before the install can only come from a changed time zone.
        val d = LinkedHashMap<String, String>()
        for ((day, items) in days.entries.sortedBy { it.key }) if (day >= installed) use(items).takeIf { it != "{}" }?.let { d[day] = it }
        val about = "\"version\":\"${a.version}\",\"code\":${a.code},\"channel\":\"${a.channel}\",\"dev\":${a.dev}," +
            "\"model\":\"${word(a.model)}\",\"soc\":\"${word(a.soc)}\",\"android\":${a.android},\"walls\":${a.walls.coerceIn(1, 64)}," +
            "\"devices\":[${devices.keys.sorted().take(24).joinToString(",") { "\"$it\"" }}]," +
            "\"hw\":{\"panel\":\"${a.hw.panel}\",\"focus\":${a.hw.focus},\"root\":${a.hw.root},\"ram_mb\":${a.hw.ramMb},\"fw\":\"${word(a.hw.fw)}\"}"
        val use = d.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
        return Report("{\"v\":1,\"id\":\"$id\",$about,${health(now)}\"days\":$use}", "$about $use".hashCode().toString(16), d, id)
    }

    /** Something to tell that the server does not have. */
    fun news(r: Report) = r.days.isNotEmpty() && r.key != sentKey

    /** The server took [r]: the days that are over and have not changed since are done with. */
    fun taken(r: Report, today: String) {
        if (r.id != id) return
        sentDay = today
        sentKey = r.key
        for ((day, sent) in r.days) if (day < today && days[day]?.let(::use) == sent) days.remove(day)
    }

    /** The server refuses the report for good: whatever is wrong with the past days must not block those to come. */
    fun refused(today: String) { days.keys.removeAll { it < today } }

    /** Turned off: nothing is counted, and what was not sent yet never will be. */
    fun pause() { days.clear(); early.clear(); last = null; power.clear(); poweredSince = ""; powerMono = -1; earlyPower = Power() }

    /** The owner wants the data gone: forgets it here and remembers which ID the server must forget. */
    fun forget() {
        if (id.isNotEmpty()) forgetting += id
        // Counted again one day, it is a new projector to the server, installed on the same day.
        kept = id.takeIf { it.isNotEmpty() }?.let { installed } ?: kept
        id = ""
        pause()
        devices.clear()
        sentDay = ""; sentKey = ""
    }

    /** The install's day, kept when the ID is forgotten. */
    var kept: String? = null
        private set

    fun toText() = buildString {
        fun line(vararg s: Any) { append(s.joinToString(" ")).append('\n') }
        if (id.isNotEmpty()) line("id", id)
        kept?.let { line("installed", it) }
        if (sentDay.isNotEmpty()) line("sent", sentDay, sentKey)
        if (forgetSeen.isNotEmpty()) line("forget_seen", forgetSeen)
        for (f in forgetting) line("forget", f)
        for ((d, day) in devices) line("device", d, day)
        if (poweredSince.isNotEmpty()) line("power_since", poweredSince)
        for ((day, p) in power) line("power", day, p.ms, p.maxC)
        for ((day, items) in days) for ((k, u) in items) line("use", day, k, u.starts, u.ms)
    }

    companion object {
        const val MAX_DAYS = 40
        const val MAX_ITEMS = 60
        /** A stalled sampler must not invent hours. */
        const val MAX_GAP_MS = 60_000L
        /** The same in the dark, where a sample is taken once a minute. */
        const val MAX_DARK_GAP_MS = 120_000L
        const val KEEP_DEVICE_DAYS = 30L
        const val HEALTH_DAYS = 30
        /** The server takes no install from before this day (a clock that was not set yet). */
        const val EPOCH = "2026-10-01"
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
        private val ITEM = Regex("[a-z0-9][a-z0-9_.:-]{0,47}")
        private val DEVICE = Regex("kinect|bt:[a-z]{1,16}|usb:[0-9a-f]{4}:[0-9a-f]{4}:[a-z]{1,12}")
        private val ID = Regex("\\d{8}-[a-z0-9]{4}")
        private val DAY = Regex("\\d{4}-\\d\\d-\\d\\d")

        /** Whole minutes, rounded: something looked at for ten seconds was started, for 0 minutes. */
        private fun minutes(ms: Long) = ((ms + 30_000) / 60_000).coerceAtMost(1500)

        private fun word(s: String) = s.replace(Regex("[^A-Za-z0-9 _.+()-]"), "").trimStart(' ', '_', '.', '+', '(', ')', '-').take(40).ifEmpty { "unknown" }

        fun fromText(text: String) = UsageStats().apply {
            for (l in text.lineSequence()) {
                val p = l.split(' ')
                when {
                    p[0] == "id" && p.size == 2 && ID.matches(p[1]) -> id = p[1]
                    p[0] == "installed" && p.size == 2 && DAY.matches(p[1]) -> kept = p[1]
                    p[0] == "sent" && p.size == 3 -> { sentDay = p[1]; sentKey = p[2] }
                    p[0] == "forget_seen" && p.size == 2 -> forgetSeen = p[1]
                    p[0] == "forget" && p.size == 2 && ID.matches(p[1]) -> forgetting += p[1]
                    p[0] == "device" && p.size == 3 && DEVICE.matches(p[1]) && DAY.matches(p[2]) -> devices[p[1]] = p[2]
                    p[0] == "power_since" && p.size == 2 && DAY.matches(p[1]) -> poweredSince = p[1]
                    p[0] == "power" && p.size == 4 && DAY.matches(p[1]) -> {
                        val ms = p[2].toLongOrNull(); val c = p[3].toIntOrNull()
                        if (ms != null && c != null && ms >= 0) power[p[1]] = Power(ms, c)
                    }
                    p[0] == "use" && p.size == 5 && DAY.matches(p[1]) && ITEM.matches(p[2]) -> {
                        val s = p[3].toIntOrNull(); val ms = p[4].toLongOrNull()
                        if (s != null && ms != null && s >= 0 && ms >= 0) use(days, p[1], p[2])?.let { it.starts = s; it.ms = ms }
                    }
                }
            }
        }
    }
}

/** The name the projector is sold under. `ro.product.model` is often just what the firmware was copied from (`ADT-3`, `rk3566_rgo`). */
object ShopName {
    /** Where the makers write it, best first. */
    val PROPS = listOf("ro.miracast.name", "persist.sys.modelName", "ro.product.ashd.custom", "ro.product.system.model", "ro.product.model")
    private val COPIED = Regex("(?i)adt-?3|rk\\d{4}.*|.*tuna.*|h7\\d\\d.*|sun\\d+.*|generic.*|unknown|aosp.*")

    fun of(getprop: (String) -> String): String {
        val all = PROPS.map { getprop(it).trim() }.filter { it.isNotEmpty() }
        return all.firstOrNull { !COPIED.matches(it) } ?: all.lastOrNull().orEmpty()
    }
}

/** What a USB device is, from its interfaces' (class, subclass, protocol): the numbers alone say nothing. */
object UsbKind {
    fun of(faces: List<Triple<Int, Int, Int>>): String {
        fun has(test: (Int, Int, Int) -> Boolean) = faces.any { (c, s, p) -> test(c, s, p) }
        return when {
            has { c, s, _ -> c == 1 && s == 3 } -> "midi"
            has { c, _, _ -> c == 1 } && !has { c, _, _ -> c == 14 } -> "audio"
            has { c, _, _ -> c == 14 } -> "camera"
            has { c, s, _ -> c == 255 && (s == 93 || s == 71) } -> "gamepad" // Xbox 360, Xbox One
            has { c, _, _ -> c == 8 } -> "storage"
            has { c, _, p -> c == 3 && p == 1 } -> "keyboard"
            has { c, _, p -> c == 3 && p == 2 } -> "mouse"
            has { c, _, _ -> c == 3 } -> "input"
            has { c, _, _ -> c == 2 || c == 10 } -> "serial"
            has { c, _, _ -> c == 224 } -> "radio"
            has { c, _, _ -> c == 7 } -> "printer"
            else -> "other"
        }
    }
}

/**
 * When a report goes out. Someone who plays for twenty minutes and pulls the plug must be counted, so the first one goes
 * after a minute of light, then every five minutes for an hour and every fifteen after that, and when the lamp goes off. A
 * projector left plugged in says once a day that it is there. All times are monotonic ms.
 */
class ReportPace {
    private var litSince = -1L
    private var wasLit = false
    private var okAt = -1L
    private var failedAt = -1L
    private var fails = 0
    private var waitMs = 0L
    private var minGapMs = 0L

    fun lamp(now: Long, lit: Boolean) {
        if (lit && !wasLit) litSince = now
        wasLit = lit
    }

    /** [news]: there is use the server does not know; [today]: a report was already taken today. */
    fun due(now: Long, news: Boolean, today: Boolean): Boolean {
        if (failedAt >= 0 && now - failedAt < waitMs) return false
        if (okAt >= 0 && now - okAt < minGapMs) return false
        if (!news) return !today
        if (!wasLit) return true // the lamp just went off, or something could not be sent before
        val on = now - litSince
        if (on < FIRST_MS) return false
        return okAt < litSince || now - okAt >= if (on < HOUR_MS) SOON_MS else LATER_MS
    }

    fun ok(now: Long, nextS: Int) { okAt = now; failedAt = -1; fails = 0; minGapMs = nextS.coerceIn(0, 86_400) * 1000L }

    /** Not taken: again in one, two, four, ... at most fifteen minutes. [busy]: the server asked for calm. */
    fun failed(now: Long, busy: Boolean) {
        failedAt = now
        waitMs = if (busy) HOUR_MS else minOf(FIRST_MS shl fails.coerceAtMost(4), LATER_MS)
        fails++
    }

    companion object {
        const val FIRST_MS = 60_000L
        const val SOON_MS = 5 * 60_000L
        const val LATER_MS = 15 * 60_000L
        const val HOUR_MS = 60 * 60_000L
    }
}
