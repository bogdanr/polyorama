package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.LogCodec
import io.github.bogdanr.polyorama.core.learn.Share
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends the lesson answers of the children whose parent turned it on ([Share]: what goes and what never does), after each
 * round, to the statistics server's own table for lessons. Turning it off deletes them there: the cluster remembers the code
 * under [FORGET] until the server has said yes.
 *
 * `files/learn/shared.txt`: code and the last sequence of this projector's log sent under it.
 */
class LearnShare(private val svc: AgentService, private val log: () -> LearnLog, private val children: () -> List<Child>) {
    private val file = File(svc.filesDir, "learn/shared.txt")
    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "learn-share").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val waiting = AtomicBoolean()
    private var failing = false
    private val version by lazy { svc.packageManager.getPackageInfo(svc.packageName, 0).versionName.orEmpty() }

    fun start() {
        svc.store.onChange { es -> if (es.any { it.key.startsWith(FORGET) || it.key.startsWith(Child.KEY) }) poke() }
        // Answers given while the internet was away.
        io.scheduleWithFixedDelay({ run() }, 2, 60, TimeUnit.MINUTES)
    }

    /** Something may be waiting; a few seconds' calm so a burst goes once. */
    fun poke() { if (waiting.compareAndSet(false, true)) io.schedule({ waiting.set(false); run() }, 5, TimeUnit.SECONDS) }

    fun forget(code: String) { svc.store.put(FORGET + code, "1", "learn: delete what was shared") }

    private fun run() {
        try { work() } catch (e: Exception) { failed("${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun work() {
        val http = svc.statsIfStarted ?: return
        for (e in svc.store.doc.live(FORGET)) {
            val code = e.key.removePrefix(FORGET)
            if (Share.isCode(code)) { val (st, _) = http.post("/v1/lessons/forget", "{\"code\":\"$code\"}"); if (st != 200) return failed("HTTP $st") }
            svc.store.put(e.key, null, "learn: what was shared is deleted")
        }
        val kids = children().filter { it.share.isNotEmpty() && !it.preview }
        val sent = if (file.exists()) file.readLines().mapNotNull { l -> l.split(' ').takeIf { it.size == 2 }?.let { it[0] to (it[1].toLongOrNull() ?: 0L) } }.toMap(HashMap()) else HashMap()
        for (c in kids) while (true) {
            val after = sent[c.share] ?: 0L
            val lines = log().let { it.lines(it.writer, after, LINES) }.mapNotNull { LogCodec.decode(it) }
            if (lines.isEmpty()) break
            val b = Share.batch(c.id, after, lines.asSequence())
            if (b.answers.isNotEmpty()) {
                val (st, answer) = http.post("/v1/lessons", Share.body(c, log().writer, version, b))
                if (st != 200) return failed("HTTP $st ${answer.trim().take(60)}")
            }
            // A full page may have left some of these lines for the next one.
            sent[c.share] = if (b.answers.size == Share.PAGE) b.upTo else lines.last().seq
            file.parentFile?.mkdirs()
            file.writeText(sent.filterKeys { k -> kids.any { it.share == k } }.map { (k, v) -> "$k $v\n" }.joinToString(""))
        }
        failing = false
    }

    private fun failed(why: String) { if (!failing) AgentLog.add("learn: answers not shared: $why"); failing = true }

    companion object {
        const val FORGET = "learn.unshare."
        private const val LINES = 500
        private val random = SecureRandom()
        fun newCode(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
