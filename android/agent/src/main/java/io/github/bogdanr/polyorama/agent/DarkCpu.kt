package io.github.bogdanr.polyorama.agent

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * The CPU held at its lowest speed while the wall is dark (owner 2026-11-16). On the HY300 family
 * the fan stops with the lamp (one enable pin switches both, p8 pin test 2026-11-16), so in the dark
 * every bit of CPU work is heat that stays in the box: p8 reached 85 °C within 7 minutes of a
 * lamp-off and the hot rule relit it, again and again.
 *
 * Measured on p8 in the dark: the machine was 10 % busy, and the largest single user was the
 * kernel's own speed governor (`sugov`, 15 % of a core, 54 speed changes a second). The `powersave`
 * governor pins the lowest speed (672 MHz, lowest voltage) and that thread goes quiet: 6 % busy at
 * half the speed and less voltage. The normal governor comes back with the picture.
 *
 * Every family (owner 2026-11-17: nothing needs the speed with the light off): the H713 walls
 * (672-1320 MHz) and the H726 ones (480-1608 MHz, HY450 / HY350 Max), where less heat also means
 * the fan runs less in the dark. Root only (the governor file is root's), and not while this
 * projector's Kinect is in use: watching for people in the dark needs the CPU (not measured yet).
 */
object DarkCpu {
    private const val POLICIES = "/sys/devices/system/cpu/cpufreq/policy*"
    private const val CAP = "powersave"
    private const val PREFS = "dark_cpu"
    /** The governors to go back to when the one from before the cap is not known. */
    private const val FALLBACK = "schedutil interactive ondemand"

    /** `capped` | `normal` | why not (status: `lamp.cpu`). */
    @Volatile var state = "normal"; private set

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "dark-cpu").apply { isDaemon = true } }
    private var svc: AgentService? = null
    private var capped = false

    fun start(svc: AgentService) {
        this.svc = svc
        Dark.listen { worker.execute(::sync) }
        // An agent that died in the dark left the cap on: the saved governors say so.
        capped = prefs(svc).all.isNotEmpty()
        if (capped || Dark.on) worker.execute(::sync)
    }

    /**
     * The cap again if something took it away. Called now and then while dark; a file read when the
     * cap is still there.
     *
     * The H726 walls have Allwinner's power service (`android.hardware.power-service.aw-v2`): on every
     * boost it is asked for (an app launch, Wi-Fi) it writes `performance` and then `schedutil` into
     * the governor, over `powersave` (p11, 2026-11-25: a 1.5 s launch boost did it; 2026-11-24: 85 °C
     * in the dark with the fan stopped). So the cap is also the speed ceiling, which that service does
     * not write: 480 MHz through a boost, whatever the governor. Its own switch
     * (`persist.vendor.power.disable`) is no use: it leaves the CPU on `performance` from boot.
     */
    fun recheck() {
        if (!capped || !Dark.on) return
        val held = File("/sys/devices/system/cpu/cpufreq").listFiles { f -> f.name.startsWith("policy") }.orEmpty().all {
            val max = Sys.read("${it.path}/scaling_max_freq")
            max.isNotEmpty() && max == Sys.read("${it.path}/cpuinfo_min_freq")
        }
        if (!held) worker.execute { runCatching { svc?.let { if (capped && Dark.on && !it.kinect.present) cap(it) } } }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Brings the governor in line with [Dark.on] as it is now (several quick changes collapse into the last). */
    private fun sync() {
        val svc = svc ?: return
        try {
            val want = Dark.on && !svc.kinect.present
            if (want == capped) {
                state = if (want) "capped" else if (Dark.on) "normal: the Kinect is in use" else "normal"
                return
            }
            if (!File(Sys.SU).exists()) { state = "not rooted"; return }
            if (want) cap(svc) else restore(svc)
        } catch (e: Throwable) {
            state = "${e.javaClass.simpleName}: ${e.message}"
            AgentLog.add("dark cpu: $state")
        }
    }

    private fun cap(ctx: Context) {
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() +
            "for p in $POLICIES; do g=\$(cat \$p/scaling_governor); echo \"\$p \$g\"; cat \$p/cpuinfo_min_freq > \$p/scaling_max_freq; " +
            "if [ \"\$g\" != $CAP ] && grep -qw $CAP \$p/scaling_available_governors; then echo $CAP > \$p/scaling_governor; fi; done")
        if (!r.ok) { state = "su: ${r.err.ifEmpty { r.out }.take(120)}"; AgentLog.add("dark cpu: $state"); return }
        val e = prefs(ctx).edit()
        val was = ArrayList<String>()
        for (line in r.out.lines()) {
            val (policy, governor) = line.trim().split(' ').takeIf { it.size == 2 } ?: continue
            if (governor == CAP) continue // capped already (an agent restart in the dark): keep what was saved
            e.putString(policy, governor)
            was += governor
        }
        e.putBoolean("capped", true).apply()
        val again = capped
        capped = true
        state = "capped"
        if (again) { AgentLog.add("dark cpu: the cap was gone, put back"); return }
        AgentLog.add("dark cpu: $CAP (was ${was.distinct().joinToString(", ").ifEmpty { "already $CAP" }})")
    }

    private fun restore(ctx: Context) {
        val saved = prefs(ctx).all.filter { it.key.startsWith("/sys/") && it.value is String && Regex("[a-z_]+").matches(it.value as String) }
        val known = saved.entries.joinToString("") { "[ \"\$(cat ${it.key}/scaling_governor)\" = $CAP ] && echo ${it.value} > ${it.key}/scaling_governor; " }
        // A policy still capped with nothing saved for it: the first governor it has from the usual ones.
        val rest = "for p in $POLICIES; do cat \$p/cpuinfo_max_freq > \$p/scaling_max_freq; if [ \"\$(cat \$p/scaling_governor)\" = $CAP ]; then " +
            "for g in $FALLBACK; do if grep -qw \$g \$p/scaling_available_governors; then echo \$g > \$p/scaling_governor; break; fi; done; fi; " +
            "cat \$p/scaling_governor; done"
        val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + known + rest)
        if (!r.ok) { state = "su: ${r.err.ifEmpty { r.out }.take(120)}"; AgentLog.add("dark cpu: $state"); return }
        prefs(ctx).edit().clear().apply()
        capped = false
        state = "normal"
        AgentLog.add("dark cpu: ${r.out.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")}")
    }
}
