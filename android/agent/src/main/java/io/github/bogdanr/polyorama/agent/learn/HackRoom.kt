package io.github.bogdanr.polyorama.agent.learn

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.learn.hack.HackWire
import io.github.bogdanr.polyorama.core.learn.hack.Machine
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Agentul T (plan hacker v1): the mission's wall talks to the other walls of the room. Each peer has its own ordered
 * queue (a slow wall never holds the others back, and its steps arrive in order); [HackWire.HOLD] every
 * [HackWire.HOLD_MS] keeps them; [end] lets them go (and a wall not held lets go by itself, [HackWire.LEASE_MS]).
 * One mission at a time on this wall.
 */
object HackRoom {
    private class Peer(val m: Machine, val addr: String, val q: ExecutorService)

    private val peers = ConcurrentHashMap<String, Peer>()
    private val pool = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "hack-room").apply { isDaemon = true } }
    private var hold: ScheduledFuture<*>? = null
    @Volatile private var svc: AgentService? = null

    /** This wall as a machine. */
    fun me(s: AgentService) = Machine(s.cluster.prefs.wall, s.store.unitId)

    /**
     * Umbra takes the room (off the main thread): every other wall of this room that is free shows her static.
     * [done] gets the walls that took it (empty: alone, or every wall busy: the mission then runs on its own wall).
     */
    fun open(s: AgentService, accent: Int, done: (List<Machine>) -> Unit) {
        end()
        svc = s
        pool.execute {
            val me = s.store.unitId
            val room = runCatching { s.room.myRoom() }.getOrNull()
            val cands = runCatching {
                s.store.members().filter { it.room == room && it.unitId != me }
                    .mapNotNull { m -> s.store.addrOf(m.unitId)?.let { Machine(m.wall, m.unitId) to it } }
            }.getOrDefault(emptyList())
            val took = java.util.Collections.synchronizedList(ArrayList<Peer>())
            cands.map { (m, addr) ->
                Thread({
                    val r = Peers.call(addr, "POST", path(HackWire.OPEN, me, "accent" to "$accent"), 4000)
                    if (r.contains("\"ok\":true")) took += Peer(m, addr, Executors.newSingleThreadExecutor { t -> Thread(t, "hack-${m.name}").apply { isDaemon = true } })
                    else AgentLog.add("hack: ${m.name} stays out (${r.take(80)})")
                }, "hack-open-${m.wall}").apply { isDaemon = true; start() }
            }.forEach { it.join(6000) }
            for (p in took) peers[p.m.unit] = p
            hold = pool.scheduleAtFixedRate({ for (p in peers.values) send(p.m, HackWire.HOLD) }, HackWire.HOLD_MS, HackWire.HOLD_MS, TimeUnit.MILLISECONDS)
            AgentLog.add("hack: the room is Umbra's (${took.size} of ${cands.size} walls)")
            done(took.map { it.m }.sortedBy { it.wall })
        }
    }

    /** [w] to wall [m] (in order after what was sent to it before); [afterMs] waits first (staggered names). */
    fun send(m: Machine, w: HackWire, vararg args: Pair<String, String>, afterMs: Long = 0) {
        val p = peers[m.unit] ?: return
        val s = svc ?: return
        p.q.execute {
            if (afterMs > 0) Thread.sleep(afterMs)
            val r = Peers.call(p.addr, "POST", path(w, s.store.unitId, *args), 4000)
            if (!r.contains("\"ok\":true")) AgentLog.add("hack: ${w.word} to ${m.name}: ${r.take(80)}")
        }
    }

    /** A real round trip to [m], ms (null: it did not answer). Off the main thread. */
    fun ping(m: Machine): Long? {
        val p = peers[m.unit] ?: return null
        val t0 = SystemClock.elapsedRealtimeNanos()
        val r = Peers.call(p.addr, "GET", "/api/learn/hack/ping", 2000)
        return if (r.contains("\"ok\":true")) (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000 else null
    }

    /** The mission is over: every wall goes back. */
    @Synchronized
    fun end() {
        hold?.cancel(false); hold = null
        val s = svc ?: return
        val all = peers.values.toList()
        peers.clear()
        if (all.isEmpty()) return
        AgentLog.add("hack: the room goes back (${all.size} walls)")
        for (p in all) p.q.execute { Peers.call(p.addr, "POST", path(HackWire.END, s.store.unitId), 4000); p.q.shutdown() }
    }

    private fun path(w: HackWire, from: String, vararg args: Pair<String, String>): String =
        "/api/learn/hack/wall?do=${w.word}&from=${enc(from)}" + args.joinToString("") { (k, v) -> "&$k=${enc(v)}" }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
