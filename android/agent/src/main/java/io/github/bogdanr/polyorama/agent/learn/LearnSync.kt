package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One answer history for the whole house (learn-v3 A1, owner 2026-12-12). Each wall writes its own log
 * ([LearnLog]); this copies every other wall's writers in, so the sky, the reviews and the parent page see what a
 * child did anywhere (one wall did not know a child's ×/÷ from p1, so they never came back for review).
 *
 * Every [EVERY_S] s it asks each member that is online for the writers it holds and their highest sequence
 * (`GET /api/learn/log`), then fetches the lines it lacks (`GET /api/learn/log?writer=&after=`), [PAGE] at a time.
 * Copies travel on: a wall that was off gets them from any wall later. Members only (signed calls); a wall on an
 * older build without the route is skipped quietly.
 */
class LearnSync(private val svc: AgentService, private val learn: LearnService) {
    private val pool = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "learn-sync").apply { isDaemon = true } }
    private val failing = HashMap<String, Long>()

    fun start() {
        pool.scheduleWithFixedDelay({ runCatching { pass() }.onFailure { AgentLog.add("learn sync: ${it.javaClass.simpleName}: ${it.message}") } },
            FIRST_S, EVERY_S, TimeUnit.SECONDS)
    }


    private fun pass() {
        val me = svc.store.unitId
        var added = 0
        for (m in svc.store.members()) {
            if (m.unitId == me || !svc.store.online(m.unitId)) continue
            val addr = svc.store.addrOf(m.unitId) ?: continue
            val r = Peers.call(addr, "GET", "/api/learn/log", 4000)
            if (r.startsWith("error") || !r.trimStart().startsWith("{")) { quiet(m.unitId, r); continue }
            val theirs = runCatching { JSONObject(r).getJSONObject("writers") }.getOrNull() ?: continue
            val mine = learn.log.writers()
            for (w in theirs.keys()) {
                if (w == learn.log.writer) continue
                var after = mine[w] ?: 0L
                val top = theirs.optLong(w)
                var pages = 0
                while (after < top && pages++ < MAX_PAGES) {
                    val q = "/api/learn/log?writer=${URLEncoder.encode(w, "UTF-8")}&after=$after"
                    val body = Peers.call(addr, "GET", q, 6000)
                    val lines = runCatching { JSONObject(body).getJSONArray("lines") }.getOrNull() ?: break
                    if (lines.length() == 0) break
                    val n = learn.log.merge(w, (0 until lines.length()).map { lines.getString(it) })
                    added += n
                    val now = learn.log.writers()[w] ?: after
                    if (now <= after) break
                    after = now
                }
            }
            failing.remove(m.unitId)
        }
        if (added > 0) {
            AgentLog.add("learn sync: $added line(s) from other walls")
            learn.changed()
        }
    }

    /** A wall that doesn't answer the route is logged once an hour, not every pass. */
    private fun quiet(unit: String, r: String) {
        val now = System.currentTimeMillis()
        if (now - (failing[unit] ?: 0L) < 3_600_000L) return
        failing[unit] = now
        AgentLog.add("learn sync: ${unit.take(8)} gave no log (${r.take(60)})")
    }

    companion object {
        const val FIRST_S = 20L
        const val EVERY_S = 60L
        /** Lines per call. */
        const val PAGE = 500
        const val MAX_PAGES = 20
    }
}
