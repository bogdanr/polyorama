package io.github.bogdanr.polyorama.agent

import android.app.ActivityManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import io.github.bogdanr.polyorama.core.telemetry.Counters
import io.github.bogdanr.polyorama.core.telemetry.CpuStat
import io.github.bogdanr.polyorama.core.telemetry.HistoryRing
import io.github.bogdanr.polyorama.core.telemetry.TempAlarm
import io.github.bogdanr.polyorama.core.telemetry.UsageMeter
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The one telemetry sampler (plan web-ui v1 W1.1-W1.4). Every consumer (HTTP, the coming event
 * stream and Home Assistant, the launcher alert) reads the cached [snapshot], so the cost doesn't
 * grow with the number of clients.
 *
 * Cadence: [AWAKE_MS] while interactive, [ASLEEP_MS] in standby, plus one sample right after each
 * screen on/off. The fan tach is read only while awake and at most once a minute (it is stopped in
 * standby, and a 2.2 s window is the most expensive read here).
 */
class Telemetry(private val ctx: Context, private val svc: AgentService) {
    companion object {
        const val AWAKE_MS = 15_000L
        const val ASLEEP_MS = 60_000L
        const val FAN_EVERY_MS = 60_000L
        private const val FILE = "counters.txt"
        private const val HISTORY_FILE = "history.txt"
        /** How often the history ring goes to flash (a power cut loses at most this much). */
        // An update kills the process without stop(): this is how much history an install can lose.
        const val HISTORY_SAVE_MS = 5 * 60_000L

        /**
         * History channels, in [HistoryRing] order (names are the JSON keys of /api/history and the
         * columns of `history.txt`). `temp_c` is the hotter of CPU and GPU (they track closely; the
         * alarm uses the same value); `lamp` is 0/1 and `alarm` 0 ok, 1 warn, 2 critical, both the
         * highest of the minute.
         */
        val CHANNELS = listOf("temp_c", "cpu_pct", "mem_avail_mb", "fan", "wifi_dbm", "lamp", "alarm", "gw_ms", "peer_loss")
        private val MAX_CHANNELS = setOf(CHANNELS.indexOf("lamp"), CHANNELS.indexOf("alarm"), CHANNELS.indexOf("peer_loss"))

        /** The unit's temperature in m°C: the hotter of CPU and GPU, -1 if neither could be read. */
        fun tempMc(s: Snapshot): Int = maxOf(s.cpuMc, s.gpuMc)

        /** The `/api/telemetry` body and the `telemetry` event (same shape, API v1). */
        fun json(s: Snapshot): Json.Obj {
            val c = s.counters
            return Json.obj(
                "t_ms" to s.wallMs,
                "uptime_s" to s.uptimeS,
                "power" to Json.obj("interactive" to s.interactive, "lamp_on" to s.lampOn, "bl_power" to s.blPower),
                // `c` is the unit's temperature (what the alarm, the web UI and Home Assistant show).
                "temp" to Json.obj("c" to tempMc(s) / 1000.0, "cpu_c" to s.cpuMc / 1000.0, "gpu_c" to s.gpuMc / 1000.0),
                "alarm" to Json.obj("level" to s.alarm.name.lowercase(), "warn_c" to s.warnC, "crit_c" to s.critC),
                "cpu" to Json.obj("usage_pct" to Json.round1(s.cpuPct), "load" to s.load),
                "memory" to Json.obj("total_mb" to s.memTotal / 1048576, "available_mb" to s.memAvail / 1048576, "low" to s.lowMemory),
                "storage" to Json.obj("total_mb" to s.dataTotal / 1048576, "free_mb" to s.dataFree / 1048576, "breakdown" to StorageUsage.json()),
                "fan" to Json.obj("tach" to s.fan, "age_s" to s.fanAgeS),
                "wifi" to Json.obj("rssi_dbm" to s.wifiRssi, "link_mbps" to s.wifiMbps),
                "overlay" to s.overlay,
                "clock_synced" to s.clockSynced,
                "guard" to s.guard,
                "counters" to Json.obj(
                    "since_ms" to c.sinceMs,
                    "boot_count" to s.bootCount,
                    "boots_seen" to c.bootsSeen,
                    "agent_starts" to c.agentStarts,
                    "wakes" to c.wakes,
                    "standbys" to c.standbys,
                    "lamp_starts" to c.lampStarts,
                    "lamp_hours" to Math.round(c.lampMs / 36_000.0) / 100.0,
                    "lamp_s" to c.lampMs / 1000,
                    "lamp_session_s" to s.sessionLampMs / 1000,
                    "guard_rearms" to c.guardRearms,
                    "guard_recoveries" to c.guardRecoveries,
                    "max_c" to maxOf(c.maxCpuMc, c.maxGpuMc) / 1000.0,
                    "max_at_ms" to if (c.maxGpuMc > c.maxCpuMc) c.maxGpuAtMs else c.maxCpuAtMs,
                    "max_cpu_c" to c.maxCpuMc / 1000.0, "max_cpu_at_ms" to c.maxCpuAtMs,
                    "max_gpu_c" to c.maxGpuMc / 1000.0, "max_gpu_at_ms" to c.maxGpuAtMs,
                ),
                "room_light" to s.roomLight,
            )
        }
    }

    /** One sample. Values that couldn't be read are -1 (ints) or NaN (doubles). */
    data class Snapshot(
        val wallMs: Long,
        val uptimeS: Long,
        val interactive: Boolean,
        val lampOn: Boolean,
        val blPower: String,
        val cpuMc: Int,
        val gpuMc: Int,
        val cpuPct: Double,
        val load: List<Double>,
        val memTotal: Long,
        val memAvail: Long,
        val lowMemory: Boolean,
        val dataTotal: Long,
        val dataFree: Long,
        val fan: Int,
        val fanAgeS: Long,
        val wifiRssi: Int,
        val wifiMbps: Int,
        val overlay: String,
        val clockSynced: Boolean,
        /** `ok` or the guard problem (standby plan v3 1.4). */
        val guard: String,
        val alarm: TempAlarm.Level,
        val warnC: Int,
        val critC: Int,
        val bootCount: Long,
        val counters: Counters,
        val sessionLampMs: Long,
        /** The room's light (plan lamp-light-gate v1, [RoomLightHub.json]); null = no reading. */
        val roomLight: Json.Obj? = null,
    )

    val alarm = TempAlarm()
    val history = HistoryRing(CHANNELS.size, maxChannels = MAX_CHANNELS)
    private val file = File(ctx.filesDir, FILE)
    private val historyFile = File(ctx.filesDir, HISTORY_FILE)
    private var historySavedAt = 0L
    private val meter = UsageMeter(load())
    private val poke = LinkedBlockingQueue<Unit>()
    @Volatile private var running = true
    @Volatile var snapshot: Snapshot? = null
        private set

    private var prevCpu: CpuStat? = null
    private var fan = -1
    private var fanAt = -1L

    private val prefs get() = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)

    fun start() {
        alarm.configure(prefs.getInt("alarm_warn_c", 80), prefs.getInt("alarm_crit_c", 90))
        meter.start(System.currentTimeMillis(), bootCount())
        thread(name = "telemetry", isDaemon = true) {
            loadHistory()
            historySavedAt = SystemClock.elapsedRealtime()
            loop()
        }
    }

    fun stop() {
        running = false
        poke.offer(Unit)
        synchronized(meter) { save() }
        saveHistory()
    }

    /** Sample now (screen on/off), instead of at the next tick. */
    fun poke() { poke.offer(Unit) }

    /** New alarm thresholds (°C), persisted; false if out of range or warn >= crit. */
    fun setThresholds(warnC: Int, critC: Int): Boolean {
        if (!alarm.configure(warnC, critC)) return false
        prefs.edit().putInt("alarm_warn_c", warnC).putInt("alarm_crit_c", critC).apply()
        AgentLog.add("alarm thresholds -> warn $warnC °C, critical $critC °C")
        poke()
        return true
    }

    private fun loop() {
        while (running) {
            val interactive = try {
                sample()
            } catch (e: Throwable) {
                AgentLog.add("telemetry: ${e.javaClass.simpleName}: ${e.message}")
                true
            }
            poke.poll(if (interactive) AWAKE_MS else ASLEEP_MS, TimeUnit.MILLISECONDS)
            poke.clear()
        }
    }

    /** Takes one sample; returns whether the unit is interactive (to pick the next interval). */
    private fun sample(): Boolean {
        val p = svc.power
        val mono = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val interactive = p.interactive
        val bl = p.blPower()
        // Lit is `0`, and `6` on units whose firmware reports that while lit (p2/p3 on .20260417);
        // `5` is off (lamp plan 2026-10-18 bench).
        val lampOn = interactive && (bl == "0" || (bl == "6" && !Sys.FAN_ALONE))
        val cpuMc = Sys.milliC(Sys.T_CPU)
        val gpuMc = Sys.milliC(Sys.T_GPU)

        val stat = CpuStat.parse(Sys.read("/proc/stat"))
        val cpuPct = stat?.let { s -> prevCpu?.let { s.percentSince(it) } } ?: Double.NaN
        if (stat != null) prevCpu = stat
        val load = Sys.read("/proc/loadavg").split(' ').take(3).map { it.toDoubleOrNull() ?: Double.NaN }

        val mi = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        StorageUsage.request(ctx)
        val fs = StatFs(Environment.getDataDirectory().path)

        if (interactive && (fanAt < 0 || mono - fanAt >= FAN_EVERY_MS)) { fan = if (Sys.HY450 || Sys.FAN_WATCHDOG) Sys.fanPeak() else -1; fanAt = mono }
        if (!interactive) { fan = 0; fanAt = -1 } // stopped in standby; not measured

        @Suppress("DEPRECATION")
        val wifi = try { ctx.getSystemService(WifiManager::class.java)?.connectionInfo } catch (e: Exception) { null }

        val prevLevel = alarm.level
        val level = alarm.update(maxOf(cpuMc, gpuMc))
        if (level != prevLevel) {
            val change = "${prevLevel.name.lowercase()} -> ${level.name.lowercase()}"
            AgentLog.add("temperature alarm $change (CPU ${cpuMc / 1000} °C, GPU ${gpuMc / 1000} °C, ${if (interactive) "awake" else "standby"})")
            // Who is heating it (plan parallel-lanes v2 A7): a runaway process shows up in the log.
            CpuReport.logAsync(ctx, "alarm $change")
        }

        val counters: Counters
        val session: Long
        synchronized(meter) {
            val due = meter.observe(mono, interactive, lampOn)
            meter.guard(svc.guard.rearms, svc.guard.recoveries)
            meter.temps(cpuMc, gpuMc, wall)
            if (due) save()
            counters = meter.c.copy()
            session = meter.sessionLampMs
        }

        val overlay = try { svc.cluster.view().state.overlay.name.lowercase() } catch (e: Exception) { "?" }
        val prev = snapshot
        val snap = Snapshot(
            wallMs = wall, uptimeS = mono / 1000, interactive = interactive, lampOn = lampOn, blPower = bl,
            cpuMc = cpuMc, gpuMc = gpuMc, cpuPct = cpuPct, load = load,
            memTotal = mi.totalMem, memAvail = mi.availMem, lowMemory = mi.lowMemory,
            dataTotal = fs.totalBytes, dataFree = fs.availableBytes,
            fan = fan, fanAgeS = if (fanAt < 0) -1 else (mono - fanAt) / 1000,
            wifiRssi = wifi?.rssi ?: -1, wifiMbps = wifi?.linkSpeed ?: -1,
            overlay = overlay, clockSynced = svc.clock.status(System.nanoTime()).synced,
            guard = svc.guardState(),
            alarm = level, warnC = alarm.warnMc / 1000, critC = alarm.critMc / 1000,
            bootCount = bootCount(), counters = counters, sessionLampMs = session,
            roomLight = try { svc.roomLight.json() } catch (e: Exception) { null },
        )
        snapshot = snap
        try { svc.statsIfStarted?.look(counters.sinceMs, maxOf(cpuMc, gpuMc).toInt() / 1000) } catch (e: Exception) { CrashLog.caught("usage statistics", e) }
        if (prev == null || prev.interactive != interactive || prev.lampOn != lampOn) {
            Events.publish("power", Json.write(Json.obj("interactive" to interactive, "lamp_on" to lampOn, "bl_power" to bl)))
        }
        if (level != prevLevel) {
            Events.publish("alarm", Json.write(Json.obj("level" to level.name.lowercase(), "c" to tempMc(snap) / 1000.0,
                "cpu_c" to cpuMc / 1000.0, "gpu_c" to gpuMc / 1000.0, "warn_c" to snap.warnC, "crit_c" to snap.critC)))
        }
        Events.publish("telemetry", Json.write(json(snap)))
        val temp = tempMc(snap)
        // No RTC: until NTP sets it, Android's clock sits at the firmware build time, which would
        // file these minutes months back (and persist them there). The agent's own NTP clock is
        // preferred; Android's only once it is clearly past the build time.
        val histMs = svc.clock.showNs(System.nanoTime())?.div(1_000_000)
            ?: wall.takeIf { it > android.os.Build.TIME + 86_400_000L }
        val (gwMs, peerLoss) = svc.netOrNull?.historySample() ?: (Double.NaN to Double.NaN)
        if (histMs != null) history.add(histMs, doubleArrayOf(
            if (temp > 0) temp / 1000.0 else Double.NaN,
            cpuPct,
            mi.availMem / 1048576.0,
            if (fan >= 0 && interactive) fan.toDouble() else Double.NaN,
            wifi?.rssi?.takeIf { it in -126..-1 }?.toDouble() ?: Double.NaN,
            if (lampOn) 1.0 else 0.0,
            level.ordinal.toDouble(),
            gwMs,
            peerLoss,
        ))
        if (mono - historySavedAt >= HISTORY_SAVE_MS) { historySavedAt = mono; saveHistory() }
        return interactive
    }

    @Volatile private var historyLoaded = false

    /** The history saved by the previous run (agent restart, update, reboot). */
    private fun loadHistory() {
        try {
            if (historyFile.exists()) {
                val n = history.load(historyFile.readText(), CHANNELS)
                AgentLog.add("history: $n minutes restored")
            }
        } catch (e: Exception) {
            AgentLog.add("history: cannot read ${historyFile.name}: ${e.message}; starting empty")
        }
        historyLoaded = true
    }

    /** Same atomic write as [save]; skipped until [loadHistory] ran, so it never overwrites it with nothing. */
    private fun saveHistory() {
        if (!historyLoaded) return
        synchronized(historyFile) { writeHistory() }
    }

    private fun writeHistory() {
        try {
            val tmp = File(historyFile.path + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(history.encode(CHANNELS).toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(historyFile)) AgentLog.add("history: rename failed")
        } catch (e: Exception) {
            AgentLog.add("history: save failed: ${e.message}")
        }
    }

    private fun bootCount(): Long = try {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT).toLong()
    } catch (e: Exception) {
        -1
    }

    private fun load(): Counters = try {
        if (file.exists()) Counters.fromText(file.readText()) else Counters()
    } catch (e: Exception) {
        AgentLog.add("counters: cannot read ${file.name}: ${e.message}; starting from zero")
        Counters()
    }

    /** Atomic: write a temp file, sync it, then rename over the old one (survives a power cut). */
    private fun save() {
        try {
            val tmp = File(file.path + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(meter.c.toText().toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) AgentLog.add("counters: rename failed")
        } catch (e: Exception) {
            AgentLog.add("counters: save failed: ${e.message}")
        }
    }
}
