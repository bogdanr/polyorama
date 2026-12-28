package io.github.bogdanr.polyorama.agent.stats

import android.app.ActivityManager
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.FocusMotor
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.launcher.CatalogRunner
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.lamp.VideoDark
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.stats.ReportPace
import io.github.bogdanr.polyorama.core.stats.ShopName
import io.github.bogdanr.polyorama.core.stats.UsageStats
import io.github.bogdanr.polyorama.core.stats.UsbKind
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Usage statistics: which scenes and apps this projector shows, for how long, what is connected to it and how it is
 * doing (hours with power, hottest of each day, lamp hours, crashes, Wi-Fi, free space), sent to
 * `android/tools/stats`. On unless the home turned it off (Settings > System, `usage_stats`).
 *
 * [Telemetry][io.github.bogdanr.polyorama.agent.Telemetry]'s sampler looks at the wall every 15 s while it is lit
 * ([look]); what counts and when it is sent is core's [UsageStats] and [ReportPace]. Never told: anything labelled 18+,
 * names (projector, room, Wi-Fi, devices), the unit's id, installed moods (they count as `mood`) or apps we do not
 * know (`app:other`), and nothing from lessons (a parent may share those apart: LearnShare) or the headband.
 *
 *   GET  /api/stats           on, the id, the last day sent, and the report exactly as it would go out now
 *   POST /api/stats/forget    turns it off in the whole home and deletes what its projectors sent
 *   POST /api/stats/send      development builds: send now
 *
 * `setprop debug.polyorama.stats_url http://127.0.0.1:8787` (with `adb reverse`) sends to a local server.
 */
class Stats(private val svc: AgentService) {
    private val file = File(svc.filesDir, "stats.txt")
    private val s: UsageStats = try { UsageStats.fromText(if (file.exists()) file.readText() else "") } catch (e: Exception) { UsageStats() }
    private val pace = ReportPace()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "stats").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val busy = AtomicBoolean()
    private var saved = s.toText()
    private var savedAt = 0L
    private var forgetAt = 0L
    private var devicesAt = -1L
    private var wasLit = false
    private var item: String? = null
    private var nameless = 0
    @Volatile private var error: String? = null

    val on: Boolean get() = svc.settings.effective(KEY) != "false"

    fun start() {
        svc.store.onChange { es -> if (es.any { it.key == FORGET_KEY || it.key.endsWith(KEY) }) svc.telemetry.poke() }
    }

    fun stop() = save()

    /** One look at the wall, from the telemetry sampler. */
    fun look(sinceMs: Long, tempC: Int) {
        val mono = SystemClock.elapsedRealtime()
        val lit = svc.lamp.lit
        val today = today()
        val order = svc.store.doc.get(FORGET_KEY).orEmpty()
        val on = on
        val seen = if (on && lit) showing() else null
        val devices = if (on && lit && today != null && (devicesAt < 0 || mono - devicesAt >= DEVICES_MS)) devices().also { devicesAt = mono } else null
        val work: Boolean
        synchronized(s) {
            // Asked by any projector of the home; one that was off then does it when it is back.
            if (order != s.forgetSeen) { if (order.isNotEmpty()) s.forget(); s.forgetSeen = order }
            if (on) {
                if (today != null) s.install(today, s.kept ?: day(sinceMs)) { RANDOM.nextInt(1 shl 20) }
                s.look(mono, today, seen)
                s.powered(mono, today, tempC)
                if (devices != null) s.saw(today!!, devices)
            } else s.pause()
            pace.lamp(mono, lit)
            work = mono - savedAt >= (if (lit) SAVE_MS else SAVE_DARK_MS) || lit != wasLit || !on || order != savedOrder ||
                (s.forgetting.isNotEmpty() && mono >= forgetAt) || (on && today != null && pace.due(mono, s.news(report()), s.sentDay == today))
            wasLit = lit; savedOrder = order
        }
        if (work && busy.compareAndSet(false, true)) io.execute {
            try { work(mono, today) } catch (e: Exception) { failed("${e.javaClass.simpleName}: ${e.message}", mono, false) } finally { busy.set(false) }
        }
    }
    private var savedOrder = ""

    private fun work(mono: Long, today: String?) {
        save()
        countCrashes(mono)
        val old = synchronized(s) { if (mono >= forgetAt) s.forgetting.toList() else emptyList() }
        for (id in old) {
            forgetAt = mono + FORGET_AGAIN_MS
            val (code, _) = post("/v1/forget", "{\"id\":\"$id\"}")
            if (code != 200) { error = "HTTP $code"; break }
            synchronized(s) { s.forgetting -= id }
            AgentLog.add("stats: what this projector sent is deleted")
            forgetAt = 0
            save()
        }
        if (today == null || !on) return
        val r = synchronized(s) { report().takeIf { pace.due(mono, s.news(it), s.sentDay == today) } } ?: return
        send(r, mono, today)
    }

    private fun send(r: UsageStats.Report, mono: Long, today: String) {
        val (code, answer) = post("/v1/report", r.body)
        if (code == 200) {
            synchronized(s) { s.taken(r, today); pace.ok(mono, NEXT.find(answer)?.groupValues?.get(1)?.toIntOrNull() ?: 0) }
            error = null
            save()
            return
        }
        if (code == 400) synchronized(s) { s.refused(today) }
        failed("HTTP $code ${answer.trim().take(80)}", mono, code == 429)
    }

    private fun failed(why: String, mono: Long, calm: Boolean) {
        // Offline is ordinary: one line, not one per try.
        if (error == null) AgentLog.add("stats: not sent: $why")
        error = why
        synchronized(s) { pace.failed(mono, calm) }
    }

    /** Off the main thread. Also carries what [io.github.bogdanr.polyorama.agent.learn.LearnShare] sends, to its own address and table. */
    internal fun post(path: String, body: String): Pair<Int, String> {
        val c = URL((Sys.getprop("debug.polyorama.stats_url").trim().ifEmpty { SERVER }) + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("User-Agent", "polyorama")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(400) }.orEmpty()
            return code to text
        } finally { c.disconnect() }
    }

    // ---- What there is to say -------------------------------------------------------------------

    private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    /** Today here, or null while the clock is not known (no battery clock: it starts at the firmware's build time). */
    private fun today(): String? {
        val ms = svc.clock.showNs(System.nanoTime())?.div(1_000_000) ?: System.currentTimeMillis().takeIf { it > Build.TIME + 86_400_000L } ?: return null
        return day(ms).takeIf { it >= UsageStats.EPOCH }
    }

    private val about by lazy {
        val p = svc.packageManager.getPackageInfo(svc.packageName, 0)
        UsageStats.About(p.versionName.orEmpty(), p.longVersionCode, "prod", Sys.devBuild(svc), ShopName.of { Sys.getprop(it) }, Build.HARDWARE, Build.VERSION.SDK_INT, 1,
            UsageStats.Hw(panel(), FocusMotor.present, File(Sys.SU).exists(), ram(), Build.DISPLAY))
    }

    private fun panel() = runCatching {
        svc.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).mode.let { m -> "${maxOf(m.physicalWidth, m.physicalHeight)}x${minOf(m.physicalWidth, m.physicalHeight)}" }
    }.getOrDefault("0x0")

    private fun ram() = ActivityManager.MemoryInfo().also { svc.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.let { (it.totalMem / 1048576).toInt() }

    @Volatile private var crashes = 0
    private var crashesAt = -1L

    /** Reads files: on the sender's thread only. */
    private fun countCrashes(mono: Long) {
        if (crashesAt >= 0 && mono - crashesAt < CRASHES_MS) return
        crashesAt = mono
        val installed = runCatching { svc.packageManager.getPackageInfo(svc.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        val from = maxOf(installed, System.currentTimeMillis() - 7 * 86_400_000L)
        // Android sees native crashes too, but remembers few exits; our own record has the rest.
        crashes = maxOf(CrashLog.entries(svc).count { it.optBoolean("fatal") && it.optLong("t") >= from },
            CrashLog.exits(svc).count { it["reason"] in CRASHES && (it["t"] as Long) >= from })
    }

    private fun now() = svc.telemetry.snapshot.let { t ->
        UsageStats.Now(((t?.counters?.lampMs ?: 0) / 3_600_000).toInt(), crashes, ((t?.dataFree ?: 0) / 1048576).toInt(), t?.wifiRssi?.takeIf { it in -126..-1 } ?: 0)
    }

    private fun report() = s.report(about.copy(channel = svc.updaterIfStarted?.channel()?.id ?: "prod", walls = svc.store.members().size), now())

    /** What this wall shows, as the statistics name it; null = nothing that is counted. */
    private fun showing(): String? {
        if (svc.appFronts.foreign) {
            val pkg = CatalogRunner.lastApp
            // Between two of our screens there is no app and no name either: only counted when it stays so.
            if (pkg.isEmpty() && nameless++ == 0) return item
            item = APPS[pkg] ?: if (pkg.endsWith(".settings")) "menu" else "app:other"
            return item
        }
        nameless = 0
        item = when (val screen = svc.appFronts.screen) {
            "HomeActivity", "" -> launcher()
            "LampOffActivity" -> null
            else -> SCREENS[screen] ?: "menu"
        }
        return item
    }

    private fun launcher(): String? {
        val st = svc.cluster.view().state
        return when (st.overlay) {
            Overlay.SCENE -> when {
                AdultLabels.labelled(AdultLabels.scene(st.scene)) || Scenes.byId(st.scene)?.adult == true -> null
                Scenes.canonical(st.scene).let { id -> Scenes.isVms(id) || Scenes.builtIn.any { it.id == id } } -> Scenes.canonical(st.scene)
                Scenes.byId(st.scene) == Scenes.STEREO || Scenes.byId(st.scene) == Scenes.CHROMA -> "menu" // the glasses' calibration
                else -> "mood"
            }
            Overlay.LIGHT -> "light"
            Overlay.AMBIENT -> "ambient"
            Overlay.EXTERNAL -> "app:other"
            Overlay.MENU, Overlay.STATUS -> "menu"
        }
    }

    private fun devices(): Set<String> {
        val out = LinkedHashSet<String>()
        runCatching { if (svc.kinect.plugged || svc.kinect.present) out += "kinect" }
        runCatching { for (d in svc.bluetooth.devices()) if (d.connected && d.onName == null) out += "bt:${d.kind.id}" }
        runCatching {
            for (d in svc.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty()) {
                if (d.deviceClass == 9 || d.vendorId == 0x1d6b || (d.vendorId == 0x045e && d.productId in KINECT)) continue
                if (d.vendorId == 0x9876 && d.productId == 0xabcd) continue // the HY450's and HY350 Max's own camera
                val faces = (0 until d.interfaceCount).map { i -> d.getInterface(i).let { Triple(it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol) } }
                out += "usb:%04x:%04x:%s".format(d.vendorId, d.productId, UsbKind.of(faces))
            }
        }
        return out
    }

    // ---- Flash and API --------------------------------------------------------------------------

    private fun save() = synchronized(file) {
        savedAt = SystemClock.elapsedRealtime()
        val text = synchronized(s) { s.toText() }
        if (text == saved) return@synchronized
        try {
            val tmp = File(file.path + ".tmp")
            java.io.FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            if (tmp.renameTo(file)) saved = text else AgentLog.add("stats: rename failed")
        } catch (e: Exception) { AgentLog.add("stats: save failed: ${e.message}") }
    }

    class Out(val code: Int, val body: String)

    fun handle(m: String, p: String): Out = when {
        m == "GET" && p == "/api/stats" -> Out(200, status())
        m == "POST" && p == "/api/stats/forget" -> {
            svc.settings.set(mapOf(KEY to "false"), "delete my data").error?.let { return Out(400, Json.of("error" to it)) }
            svc.store.put(FORGET_KEY, "%08x".format(RANDOM.nextInt()), "usage statistics: delete what was sent")
            Out(200, Json.of("ok" to true))
        }
        m == "POST" && p == "/api/stats/send" && Sys.devBuild(svc) -> {
            val day = today()
            if (!on || day == null) Out(409, Json.of("error" to if (on) "the clock is not set yet" else "off"))
            else { io.submit { send(synchronized(s) { report() }, SystemClock.elapsedRealtime(), day) }.get(); Out(200, status()) }
        }
        else -> Out(404, Json.of("error" to "not found"))
    }

    private fun status(): String = synchronized(s) {
        val on = on
        Json.of("on" to on, "id" to s.id.ifEmpty { null }, "sent_day" to s.sentDay.ifEmpty { null }, "deleting" to s.forgetting.isNotEmpty(),
            "error" to error, "showing" to item.takeIf { on }, "report" to if (on && s.id.isNotEmpty()) Json.Raw(report().body) else null)
    }

    companion object {
        const val KEY = "usage_stats"
        /** Cluster document: the home's last "delete my data" (any new word); every projector follows it once. */
        const val FORGET_KEY = "stats.forget"
        const val SERVER = "https://polyorama.nimblex.net"
        private const val SAVE_MS = 60_000L
        /** Dark: only the hours with power change. */
        private const val SAVE_DARK_MS = 15 * 60_000L
        private const val CRASHES_MS = 10 * 60_000L
        private val CRASHES = setOf("crash", "crash_native", "anr")
        private const val DEVICES_MS = 60_000L
        private const val FORGET_AGAIN_MS = 15 * 60_000L
        private val RANDOM = java.security.SecureRandom()
        private val NEXT = Regex("\"next_s\":(\\d{1,6})")
        /** Kinect cameras, motors and microphones: they are `kinect`. */
        private val KINECT = setOf(0x02ae, 0x02ad, 0x02b0, 0x02bb, 0x02be, 0x02bf, 0x02c2, 0x02c4, 0x02d8, 0x02d9)

        /** The screens of our own that are something to use; every other one is `menu`. */
        private val SCREENS = mapOf(
            "MuseActivity" to Catalog.MUSE, "RelaxActivity" to Catalog.RELAX, "PongActivity" to Catalog.PONG, "PongBoardActivity" to Catalog.PONG,
            "FightActivity" to Catalog.FIGHT, "DuckActivity" to Catalog.DUCK, "HoopsActivity" to Catalog.HOOPS, "PaintActivity" to Catalog.PAINT,
            "LearnActivity" to Catalog.LEARN, "HackWallActivity" to Catalog.LEARN, "TypingActivity" to Catalog.TYPING, "SportActivity" to Catalog.SPORT,
            "InstrumentActivity" to Catalog.INSTRUMENT, "MusicActivity" to Catalog.MUSIC, "MirrorActivity" to "mirror",
            "MidiLiveActivity" to "midilive", "ControllerActivity" to "controller", "KinectActivity" to "kinectlive",
        )
        private val APPS = VideoDark.APPS.associateWith { p ->
            "app:" + when {
                "youtube" in p -> "youtube"
                "plex" in p -> "plex"
                "hbo" in p || "wbd" in p -> "hbo"
                "netflix" in p -> "netflix"
                "disney" in p -> "disney"
                else -> "prime"
            }
        }
    }
}
