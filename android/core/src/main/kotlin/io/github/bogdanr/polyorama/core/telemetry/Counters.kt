package io.github.bogdanr.polyorama.core.telemetry

/**
 * Lifetime counters of one projector (plan web-ui v1 W1.2): how often it was switched on and how
 * long the lamp has burned since Polyorama was installed (the firmware keeps no lamp counter,
 * spike W0.2). Stored as `key=value` lines; unknown keys are ignored and missing ones read as 0,
 * so fields can be added later without a migration.
 */
data class Counters(
    /** Wall time (ms) of the first agent start that created the file. */
    var sinceMs: Long = 0,
    var agentStarts: Long = 0,
    /** Boots the agent saw (Settings.Global.BOOT_COUNT changed since the last start). */
    var bootsSeen: Long = 0,
    var lastBootCount: Long = -1,
    var wakes: Long = 0,
    var standbys: Long = 0,
    var lampStarts: Long = 0,
    var lampMs: Long = 0,
    var guardRearms: Long = 0,
    var guardRecoveries: Long = 0,
    var maxCpuMc: Long = 0,
    var maxCpuAtMs: Long = 0,
    var maxGpuMc: Long = 0,
    var maxGpuAtMs: Long = 0,
) {
    fun toText(): String = buildString {
        for ((k, v) in fields()) append(k).append('=').append(v).append('\n')
    }

    private fun fields() = listOf(
        "since_ms" to sinceMs, "agent_starts" to agentStarts, "boots_seen" to bootsSeen,
        "last_boot_count" to lastBootCount, "wakes" to wakes, "standbys" to standbys,
        "lamp_starts" to lampStarts, "lamp_ms" to lampMs, "guard_rearms" to guardRearms,
        "guard_recoveries" to guardRecoveries, "max_cpu_mc" to maxCpuMc, "max_cpu_at_ms" to maxCpuAtMs,
        "max_gpu_mc" to maxGpuMc, "max_gpu_at_ms" to maxGpuAtMs,
    )

    companion object {
        fun fromText(text: String): Counters {
            val m = text.lineSequence().mapNotNull { l ->
                val i = l.indexOf('=')
                if (i <= 0) null else l.substring(0, i).trim() to (l.substring(i + 1).trim().toLongOrNull() ?: return@mapNotNull null)
            }.toMap()
            fun g(k: String, d: Long = 0) = m[k] ?: d
            return Counters(
                g("since_ms"), g("agent_starts"), g("boots_seen"), g("last_boot_count", -1), g("wakes"),
                g("standbys"), g("lamp_starts"), g("lamp_ms"), g("guard_rearms"), g("guard_recoveries"),
                g("max_cpu_mc"), g("max_cpu_at_ms"), g("max_gpu_mc"), g("max_gpu_at_ms"),
            )
        }
    }
}

/**
 * Updates [c] from periodic observations (monotonic ms) of the power state. Lamp time is the
 * integral of "interactive and bl_power == 0": a full interval when both ends saw the lamp on,
 * half when it changed in between, and never more than [maxGapMs] per interval (a stalled sampler
 * must not invent hours). [observe] says when to persist: on every power transition, and every
 * [checkpointMs] while the lamp is on, so a power cut loses at most that much lamp time.
 */
class UsageMeter(
    val c: Counters,
    val checkpointMs: Long = 5 * 60_000L,
    val maxGapMs: Long = 120_000L,
) {
    private var prevMono = -1L
    private var prevInteractive = false
    private var prevLamp = false
    private var newBoot = false
    private var lastCheckpoint = -1L
    private var lastRearms = 0
    private var lastRecoveries = 0

    /** Lamp time since the lamp last came on (0 while it is off). */
    var sessionLampMs = 0L
        private set

    /** Call once per agent start. [bootCount] < 0 means unknown (no boot is counted). */
    fun start(nowWallMs: Long, bootCount: Long) {
        if (c.sinceMs == 0L) c.sinceMs = nowWallMs
        c.agentStarts++
        newBoot = bootCount >= 0 && bootCount != c.lastBootCount
        if (newBoot) { c.bootsSeen++; c.lastBootCount = bootCount }
    }

    /** Returns true when the counters should be written now. */
    fun observe(monoMs: Long, interactive: Boolean, lampOn: Boolean): Boolean {
        if (prevMono < 0) {
            // First look after the agent started: a lamp already on counts as a start only on a
            // fresh boot (an agent restart in the middle of a show is not a new switch-on).
            if (lampOn && newBoot) c.lampStarts++
            prevMono = monoMs; prevInteractive = interactive; prevLamp = lampOn
            lastCheckpoint = monoMs
            return true
        }
        val dt = (monoMs - prevMono).coerceIn(0, maxGapMs)
        val lampMs = when {
            prevLamp && lampOn -> dt
            prevLamp != lampOn -> dt / 2
            else -> 0
        }
        c.lampMs += lampMs
        var transition = false
        if (interactive != prevInteractive) {
            transition = true
            if (interactive) c.wakes++ else c.standbys++
        }
        if (lampOn != prevLamp) {
            transition = true
            if (lampOn) { c.lampStarts++; sessionLampMs = 0 }
        }
        sessionLampMs = if (lampOn) sessionLampMs + lampMs else 0
        prevMono = monoMs; prevInteractive = interactive; prevLamp = lampOn
        val due = transition || (lampOn && monoMs - lastCheckpoint >= checkpointMs)
        if (due) lastCheckpoint = monoMs
        return due
    }

    /** Folds the guard's per-session counters into the lifetime totals. */
    fun guard(rearms: Int, recoveries: Int) {
        if (rearms >= lastRearms) c.guardRearms += rearms - lastRearms
        if (recoveries >= lastRecoveries) c.guardRecoveries += recoveries - lastRecoveries
        lastRearms = rearms
        lastRecoveries = recoveries
    }

    /** Records peak temperatures (milli-°C) with the wall time they were seen. */
    fun temps(cpuMc: Int, gpuMc: Int, wallMs: Long) {
        if (cpuMc > c.maxCpuMc) { c.maxCpuMc = cpuMc.toLong(); c.maxCpuAtMs = wallMs }
        if (gpuMc > c.maxGpuMc) { c.maxGpuMc = gpuMc.toLong(); c.maxGpuAtMs = wallMs }
    }
}
