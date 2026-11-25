package io.github.bogdanr.polyorama.agent

import java.io.File
import kotlin.concurrent.thread

/**
 * `http://<projector>/` without a port on a rooted wall (owner 2026-11-25: "we should go to port
 * 80"). An Android app cannot listen below 1024, so the API stays on [AgentService.PORT] and the
 * kernel hands incoming port 80 to it (nat PREROUTING, REDIRECT). Everything that talks to a wall
 * by itself (the other walls, the phone, Home Assistant, zeroconf) keeps using the real port: an
 * unrooted wall has no port 80, and neither has a wall on an older build.
 *
 * Checked at every agent start (the rule lives in the kernel and is gone after a reboot):
 *  - only packets addressed to this projector (`--dst-type LOCAL`) where the kernel can tell, so a
 *    wall that routes for other devices does not swallow their web traffic. The HY450C kernel has no
 *    addrtype match (p11, 2026-11-25): there the rule takes every incoming port 80, which is the
 *    same thing on a projector that is a plain Wi-Fi client (we never make one a hotspot);
 *  - never when something on the projector already listens on port 80 (it would lose its port);
 *  - IPv6 too where the kernel has an IPv6 nat table (p11 has none), silently skipped elsewhere.
 */
object Port80 {
    private const val TO = "-j REDIRECT --to-ports ${AgentService.PORT}"
    private val SCRIPT = """
        A="-p tcp --dport 80 -m addrtype --dst-type LOCAL $TO"
        B="-p tcp --dport 80 $TO"
        has() { iptables -w 5 -t nat -C PREROUTING ${'$'}1 2>/dev/null; }
        if has "${'$'}A" || has "${'$'}B"; then echo active
        elif netstat -ltn 2>/dev/null | grep -qE ':80[[:space:]]'; then echo "off: port 80 is taken on this projector"; exit 0
        elif iptables -w 5 -t nat -I PREROUTING ${'$'}A 2>/dev/null; then echo active
        elif E=${'$'}(iptables -w 5 -t nat -I PREROUTING ${'$'}B 2>&1); then echo active
        else echo "off: ${'$'}E"; exit 0
        fi
        for R in "${'$'}A" "${'$'}B"; do
          ip6tables -w 5 -t nat -C PREROUTING ${'$'}R 2>/dev/null || ip6tables -w 5 -t nat -I PREROUTING ${'$'}R 2>/dev/null
          [ ${'$'}? = 0 ] && break
        done
        true
    """.trimIndent()

    /** `not checked` | `no root` | `active` | `off: <why>` (`GET /api/info` → `port80`). */
    @Volatile var state = "not checked"; private set

    /** Once per agent start, off the main thread. */
    fun start() {
        thread(name = "port80", isDaemon = true) {
            state = if (!File(Sys.SU).exists()) "no root" else {
                val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + SCRIPT, timeoutS = 20)
                r.out.lineSequence().firstOrNull { it.isNotBlank() }?.take(160) ?: "off: ${r.err.ifEmpty { "su gave no answer" }.take(160)}"
            }
            AgentLog.add("port 80: $state")
        }
    }
}
