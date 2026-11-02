package io.github.bogdanr.polyorama.probe

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Standby plan v3 4.1 (owner decision 2026-10-12): restarts a force-stopped agent.
 *
 * The agent owns the lamp and the fan watchdog property. After `am force-stop` (or an OEM task
 * killer, or a crash loop Android gives up on) nothing restarts it: no sticky restart, no
 * broadcasts, HOME only on a key press. The next idle sleep then happens unguarded, which this
 * firmware turns into a cold shutdown. This thread runs in the probe (a separate app), checks
 * every [PERIOD_MS] that the agent's API port accepts a connection and, after [MISSES] misses in a
 * row, sends the agent's KickReceiver an explicit broadcast that also reaches stopped packages.
 *
 * Nothing happens while the agent isn't installed or is disabled (stopping it on purpose:
 * `hy300-install --remove agent`, `pm disable`). Kicks are at least [KICK_GAP_MS] apart.
 *
 * Lamp backstop (lamp failsafes v1, owner 2026-11-02): the agent is the only thing that turns the
 * lamp off, and the screen timeout is "never". If the agent stays silent for [LAMP_BACKSTOP_MS]
 * despite the kicks while the lamp is lit, the unit goes to standby ([Probes.standby]: lockNow,
 * then the HY300's watchdog disarm once asleep; on the HY450, which has no watchdog, lockNow only).
 * Only Power wakes it then; that is the price of a broken agent, and it is logged.
 */
class AgentWatchdog(private val ctx: Context) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "agent-watchdog").apply { isDaemon = true; start() }
        Probes.log("agent watchdog: on (port $AGENT_PORT every ${PERIOD_MS / 1000} s)")
    }

    fun stop() {
        running = false
        thread?.interrupt()
    }

    private fun loop() {
        var misses = 0
        var lastKick = -KICK_GAP_MS
        var silentSince = -1L
        var backstopDone = false
        while (running) {
            try {
                Thread.sleep(PERIOD_MS)
            } catch (_: InterruptedException) {
                return
            }
            if (!agentEnabled()) { misses = 0; silentSince = -1; continue }
            if (agentAnswers()) {
                if (misses >= MISSES) Probes.log("agent watchdog: agent answers again")
                misses = 0
                silentSince = -1
                backstopDone = false
                continue
            }
            misses++
            val now = SystemClock.elapsedRealtime()
            if (silentSince < 0) silentSince = now
            if (!backstopDone && now - silentSince >= LAMP_BACKSTOP_MS && lampLit()) {
                backstopDone = true
                Probes.log("agent watchdog: agent silent for ${(now - silentSince) / 60_000} min with the lamp lit: standby\n${standby()}")
            }
            if (misses >= MISSES && now - lastKick >= KICK_GAP_MS) {
                lastKick = now
                Probes.log("agent watchdog: :$AGENT_PORT silent for $misses checks, restarting the agent: ${kick()}")
            }
        }
    }

    /** Lit: awake and not in the agent's lamp-off (which holds the guard property at 1 on both models). */
    private fun lampLit(): Boolean =
        ctx.getSystemService(PowerManager::class.java).isInteractive && Sys.getprop(Sys.PROP_GUARD) != "1"

    /** HY450 (no fan watchdog, its own fan switch): sleep only; the HY300: sleep, then disarm. */
    private fun standby(): String = runCatching {
        if (File(HY450_FAN).exists()) { Probes.lockNow(ctx); "HY450: lockNow" } else Probes.standby(ctx)
    }.getOrElse { "failed: $it" }

    private fun agentEnabled(): Boolean = runCatching {
        ctx.packageManager.getApplicationInfo(AGENT_PKG, 0).enabled
    }.getOrDefault(false)

    /** A plain TCP connect: refused at once when the process (or its server) is gone. */
    private fun agentAnswers(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", AGENT_PORT), CONNECT_MS) }
        true
    }.getOrDefault(false)

    private fun kick(): String = runCatching {
        val i = Intent(ACTION_KICK)
            .setComponent(ComponentName(AGENT_PKG, "$AGENT_PKG.KickReceiver"))
            // Not FLAG_RECEIVER_FOREGROUND: that gives the receiver 10 s, and a cold-starting agent's
            // main thread is busy longer than that on p4, so the kick itself got it killed (ANR,
            // 2026-11-02). A background broadcast has 60 s; the kick is not urgent to the second.
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        // The agent's receiver requires KICK_AGENT (signature) from the sender: us.
        ctx.sendBroadcast(i)
        "sent"
    }.getOrElse { "failed: $it" }

    private companion object {
        const val AGENT_PKG = "io.github.bogdanr.polyorama.agent"
        const val AGENT_PORT = 8400
        const val PERIOD_MS = 5_000L
        const val MISSES = 2
        const val CONNECT_MS = 1_500
        const val KICK_GAP_MS = 30_000L
        const val ACTION_KICK = "io.github.bogdanr.polyorama.action.KICK_AGENT"
        const val LAMP_BACKSTOP_MS = 15 * 60_000L
        const val HY450_FAN = "/sys/class/prj/fan2power"
    }
}
