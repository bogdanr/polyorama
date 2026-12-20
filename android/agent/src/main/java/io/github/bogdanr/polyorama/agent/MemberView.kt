package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.cluster.PeerAuth
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * What every other member is doing, seen from this unit (cluster plan v1 C4.3): one Server-Sent
 * Events subscription per member (`GET /api/events` there, signed), the last `status`,
 * `telemetry`, `launcher`, `guard` and `alarm` of each kept here, and every event re-published to
 * this unit's cluster-scope clients (`/api/events?scope=cluster`). So the web UI and Home
 * Assistant can talk to any one wall and still see all of them.
 *
 * One thread per member, reconnecting every [RETRY_MS] while it is unreachable. The member's own
 * stream only carries its local events, so nothing loops.
 */
class MemberView(private val svc: AgentService) {
    companion object {
        private const val RETRY_MS = 5_000L
        /** The member pings every 15 s: a silent stream is dead after this. */
        private const val READ_MS = 40_000
        private val KEPT = setOf("status", "telemetry", "launcher", "guard", "alarm", "power", "settings", "kinect", "net", "lamp")
    }

    private class Link(val unit: String) {
        @Volatile var running = true
        @Volatile var connected = false
        @Volatile var conn: HttpURLConnection? = null
        @Volatile var lastMs = 0L
        @Volatile var error: String? = null
        val last = ConcurrentHashMap<String, String>()
    }

    private val links = ConcurrentHashMap<String, Link>()
    @Volatile private var running = true

    /** Members changed (join, leave, address): one link per other member, no more. */
    @Synchronized
    fun sync() {
        if (!running) return
        val want = svc.store.others().map { it.unitId }.toSet()
        for ((u, l) in links) if (u !in want) { l.running = false; l.conn?.disconnect(); links.remove(u) }
        for (u in want) if (!links.containsKey(u)) {
            val l = Link(u)
            links[u] = l
            thread(name = "member-$u", isDaemon = true) { loop(l) }
        }
    }

    fun stop() {
        running = false
        for (l in links.values) { l.running = false; l.conn?.disconnect() }
        links.clear()
    }

    fun connected(unit: String) = links[unit]?.connected == true
    fun lastSeen(unit: String): Long? = links[unit]?.lastMs?.takeIf { it > 0 }

    /** Cached state of [unit] (event type -> JSON text). */
    fun state(unit: String): Map<String, String> = links[unit]?.last?.toMap() ?: emptyMap()
    fun error(unit: String): String? = links[unit]?.error

    private fun loop(l: Link) {
        while (running && l.running) {
            val addr = svc.store.addrOf(l.unit)
            if (addr != null) {
                try {
                    stream(l, addr)
                } catch (e: Exception) {
                    l.error = "${e.javaClass.simpleName}: ${e.message}"
                } finally {
                    if (l.connected) {
                        l.connected = false
                        Events.publishCluster(l.unit, "member", Json.write(Json.obj("unit_id" to l.unit, "online" to false)))
                    }
                    l.conn = null
                }
            }
            if (!(running && l.running)) break
            Thread.sleep(RETRY_MS)
        }
    }

    /** The `lamp` object of a member's `status` event (the same JSON as its `lamp` event), or null. */
    private fun statusLamp(status: String): String? =
        runCatching { org.json.JSONObject(status).optJSONObject("lamp")?.toString() }.getOrNull()

    private fun stream(l: Link, addr: String) {
        val target = "/api/events"
        val host = if (addr.contains(':')) addr else "$addr:${AgentService.PORT}"
        val c = URL("http://$host$target").openConnection() as HttpURLConnection
        l.conn = c
        c.connectTimeout = 3000
        c.readTimeout = READ_MS
        c.useCaches = false
        c.setRequestProperty("Accept", "text/event-stream")
        Peers.signer?.invoke("GET", target, ByteArray(0))?.let { c.setRequestProperty(PeerAuth.HEADER, it) }
        if (c.responseCode != 200) { l.error = "HTTP ${c.responseCode}"; c.disconnect(); return }
        l.connected = true
        l.error = null
        l.lastMs = svc.showMs()
        svc.store.lastSeen[l.unit] = l.lastMs
        Events.publishCluster(l.unit, "member", Json.write(Json.obj("unit_id" to l.unit, "online" to true)))
        BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { rd ->
            var type = "message"
            val data = StringBuilder()
            while (running && l.running) {
                val line = rd.readLine() ?: break
                l.lastMs = svc.showMs()
                svc.store.lastSeen[l.unit] = l.lastMs
                when {
                    line.isEmpty() -> {
                        // `ready` ends the member's own replay: this wall sends its own to its clients.
                        if (data.isNotEmpty() && type != "ready") {
                            val d = data.toString()
                            if (type in KEPT) l.last[type] = d
                            // The full status a connect starts with carries the lamp; a `lamp` event comes only
                            // when it changes. Without this a wall that restarted never knew a peer was lit
                            // ([Lamp.othersLit]: a volume press for a film lit the room, 2026-12-19).
                            if (type == "status") statusLamp(d)?.let { l.last["lamp"] = it }
                            if (type == "kinect_presence") presence(l.unit, d)
                            if (type == "room_light") svc.roomLight.heard(l.unit, d)
                            Events.publishCluster(l.unit, type, d)
                        }
                        type = "message"; data.setLength(0)
                    }
                    line.startsWith("event:") -> type = line.substring(6).trim()
                    line.startsWith("data:") -> { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).trim()) }
                }
            }
        }
    }

    /** A member's Kinect saw the room (lamp plan 2026-10-18): every wall's lamp uses every Kinect. */
    private fun presence(unit: String, d: String) {
        try {
            val o = org.json.JSONObject(d)
            svc.lamp.report(unit, o.optBoolean("present"), o.optInt("count"))
        } catch (e: Exception) {}
    }

    /** `GET /api/cluster/state` part for one member. */
    fun json(unit: String): Json.Obj {
        val s = state(unit)
        fun raw(k: String) = s[k]?.let { Json.Raw(it) }
        return Json.obj(
            "connected" to connected(unit), "error" to error(unit),
            "status" to raw("status"), "telemetry" to raw("telemetry"), "launcher" to raw("launcher"),
            "guard" to raw("guard"), "alarm" to raw("alarm"), "power" to raw("power"), "kinect" to raw("kinect"),
            // How this unit last described its connection (plan connection-diagnostics 4.2): kept
            // while it is unreachable, so Home Assistant can still say what it saw before.
            "net" to raw("net"),
        )
    }
}
