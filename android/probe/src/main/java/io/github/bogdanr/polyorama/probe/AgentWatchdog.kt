package io.github.bogdanr.polyorama.probe

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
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
        while (running) {
            try {
                Thread.sleep(PERIOD_MS)
            } catch (_: InterruptedException) {
                return
            }
            if (!agentEnabled()) { misses = 0; continue }
            if (agentAnswers()) {
                if (misses >= MISSES) Probes.log("agent watchdog: agent answers again")
                misses = 0
                continue
            }
            misses++
            val now = SystemClock.elapsedRealtime()
            if (misses >= MISSES && now - lastKick >= KICK_GAP_MS) {
                lastKick = now
                Probes.log("agent watchdog: :$AGENT_PORT silent for $misses checks, restarting the agent: ${kick()}")
            }
        }
    }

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
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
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
    }
}
