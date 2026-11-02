package io.github.bogdanr.polyorama.agent

/**
 * A sampling profile of the agent's boot thread (fast start): every [EVERY_MS] it notes the deepest
 * frame of our own code on [target]'s stack; [stop] logs the hottest spots. Costs nothing after boot.
 */
class BootProfile(private val target: Thread) {
    private val hits = HashMap<String, Int>()
    @Volatile private var on = true
    private var samples = 0
    private val t = Thread({
        while (on) {
            try { Thread.sleep(EVERY_MS) } catch (_: InterruptedException) { break }
            val st = target.stackTrace
            val ours = st.firstOrNull { it.className.startsWith("io.github.bogdanr.polyorama") && !it.className.endsWith("BootProfile") } ?: continue
            // The deepest frame of ours, plus what it called (a library or platform frame), if any.
            val i = st.indexOf(ours)
            val callee = if (i > 0) st[i - 1].let { " > ${it.className.substringAfterLast('.')}.${it.methodName}" } else ""
            val key = "${ours.className.substringAfterLast('.')}.${ours.methodName}:${ours.lineNumber}$callee"
            synchronized(hits) { hits[key] = (hits[key] ?: 0) + 1; samples++ }
        }
    }, "boot-profile").apply { isDaemon = true; start() }

    fun stop() {
        on = false
        t.interrupt()
        val top = synchronized(hits) { hits.entries.sortedByDescending { it.value }.take(10).joinToString(", ") { "${it.key} ${it.value * EVERY_MS} ms" } }
        AgentLog.add("startup profile ($samples samples): $top")
    }

    companion object { const val EVERY_MS = 50L }
}
