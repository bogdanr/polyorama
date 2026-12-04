package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.connections.Connections
import io.github.bogdanr.polyorama.core.connections.Connections.ServiceState
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Connections (owner 2026-12-03): the home's Bluetooth devices as one list and its services with a
 * state that is always there, for the web, the phone and the wall. The rule is core [Connections];
 * this asks every projector and keeps the answer for a moment.
 *
 *   GET  /api/connections                      devices[], projectors[], services[]  (every projector asked;
 *                                              fresh=1: asked now, after a change, not a kept answer)
 *   GET  /api/connections?local=1              this projector's part (what the others ask for)
 *   POST /api/connections/test?service=        every projector asks the service now; answers like the GET
 *   POST /api/connections/key?service=&key=    the key, on every projector (clear=1 forgets it)
 *
 * A device is changed with the `/api/bluetooth/...` calls of the projector it is on; an address
 * is the room setting of the service (`immich_url`, `frigate_url`, `fono_url`).
 */
class RoomConnections(private val svc: AgentService) {
    class Out(val code: Int, val body: String)

    /** What this projector found when it last asked a service. [about]: the address and key it asked with. */
    private class Probe(val at: Long, val about: String, val ok: Boolean, val keyOk: Boolean?, val version: String?, val error: String?)

    private val probes = ConcurrentHashMap<String, Probe>()
    private val probing = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var kept: Pair<Long, Json.Obj>? = null
    /** The last answer, kept through [changed]: what a screen draws while a new one is on its way. */
    @Volatile private var last: Pair<Long, JSONObject>? = null
    private val refreshing = AtomicBoolean(false)
    private val lock = Any()

    fun handle(m: String, p: String, q: Map<String, String>, caller: String?): Out = when {
        m == "GET" && p == "/api/connections" -> ok(if (q["local"] == "1") localJson() else if (q["fresh"] == "1") ask(true) else roomJson())
        caller == null -> Out(401, Json.of("error" to "log in with the PIN first"))
        m == "POST" && p == "/api/connections/test" -> test(q)
        m == "POST" && p == "/api/connections/key" -> key(q, caller)
        else -> Out(404, Json.of("error" to "no such connections call"))
    }

    private fun ok(o: Json.Obj) = Out(200, Json.write(o) + "\n")
    private fun bad(msg: String) = Out(400, Json.of("error" to msg))

    /** Something changed here (a device, a key, an address): the next answer is asked for again. */
    fun changed() { kept = null }

    // ---- This projector --------------------------------------------------------------------------

    private fun address(s: Connections.Service): String = svc.store.effectiveCluster(s.urlKey).orEmpty().trim()

    private class Local(val address: Boolean, val keySet: Boolean, val keyHint: String?, val used: Boolean, val about: String)

    private fun local(s: Connections.Service): Local {
        val url = address(s)
        return when (s.id) {
            Connections.PHOTOS -> {
                val k = svc.immich.key
                Local(url.isNotEmpty(), k.isSet, k.hint, true, url + "|" + k.hint)
            }
            Connections.CAMERAS -> {
                val f = svc.kinect.frigate
                // Only a projector whose Kinect is a camera for the NVR sends anything to Frigate.
                Local(url.isNotEmpty(), f.isSet, f.hint, svc.settings.effective("kinect_camera") == "true", url + "|" + f.hint)
            }
            else -> {
                val e = svc.entity
                // fono found on the network counts as an address (the setting may stay empty).
                Local(e.fono.hasAddress || e.link() != null, e.key.isSet || (!e.fono.configured && e.link() != null), e.key.hint, true, url + "|" + e.key.hint)
            }
        }
    }

    /** Ask the service now. Blocking: a few seconds at worst. */
    private fun probe(s: Connections.Service): Probe {
        val l = local(s)
        val now = System.currentTimeMillis()
        val p = try {
            when (s.id) {
                Connections.PHOTOS -> {
                    val all = svc.immich.client.test()
                    val good = all.firstOrNull { it.ok }
                    Probe(now, l.about, good != null, good?.auth, good?.version, if (good == null) all.firstOrNull()?.error ?: "no address" else null)
                }
                Connections.CAMERAS -> {
                    val (code, text) = svc.kinect.frigate.probe()
                    val version = text.trim().takeIf { code in 200..299 && it.length in 1..40 && '<' !in it }
                    Probe(now, l.about, code > 0, if (code == 401 || code == 403) false else null, version,
                        if (code < 0) text else if (code in 200..299 || code == 401 || code == 403) null else "HTTP $code")
                }
                else -> {
                    val e = svc.entity
                    if (!e.fono.configured && e.link() != null) Probe(now, l.about, true, null, null, null) // Wyoming, found on the network
                    else e.fono.probe().let { Probe(now, l.about, it.ok, it.keyOk, null, it.error) }
                }
            }
        } catch (e: Exception) {
            Probe(now, l.about, false, null, null, "${e.javaClass.simpleName}: ${e.message}")
        }
        probes[s.id] = p
        return p
    }

    /** The last answer while it is about the same address and key; an old or missing one is asked for again, apart. */
    private fun known(s: Connections.Service, l: Local): Probe? {
        val p = probes[s.id]?.takeIf { it.about == l.about }
        val due = p == null || System.currentTimeMillis() - p.at > RECHECK_MS
        if (due && l.address && l.used && (l.keySet || !s.keyNeeded) && probing.add(s.id)) {
            thread(name = "connections-${s.id}", isDaemon = true) {
                try { probe(s); changed(); Events.publish("connections", Json.write(Json.obj("service" to s.id))) } catch (_: Exception) {} finally { probing.remove(s.id) }
            }
        }
        return p
    }

    private fun serviceJson(s: Connections.Service): Json.Obj {
        val l = runCatching { local(s) }.getOrElse { Local(address(s).isNotEmpty(), false, null, false, "") }
        val p = known(s, l)
        val state = Connections.state(s, Connections.Fact(l.address, l.keySet, l.used, p?.ok, p?.keyOk, p?.error))
        return Json.obj("id" to s.id, "state" to state.id, "key_set" to l.keySet, "key_hint" to l.keyHint,
            "version" to p?.version, "error" to p?.error.takeIf { state == ServiceState.UNREACHABLE })
    }

    fun localJson(): Json.Obj {
        val bt = svc.bluetooth.handle("GET", "/api/bluetooth", emptyMap(), "connections")
        return Json.obj(
            "unit" to svc.store.unitId,
            "bluetooth" to if (bt.code == 200) Json.Raw(bt.body.trim()) else Json.obj("error" to (runCatching { JSONObject(bt.body).optString("error") }.getOrNull() ?: "HTTP ${bt.code}")),
            "services" to Connections.SERVICES.map { serviceJson(it) },
        )
    }

    // ---- Every projector ---------------------------------------------------------------------------

    /**
     * Under 1.5 s old: given again. Under [STALE_MS] (10 min): given at once as `stale` while a new one
     * is asked for (web load plan WL5: a page opened after 30 s waited for every projector, 1.7 s and
     * more, behind a skeleton; it now draws the last answer and takes the new one a moment later).
     */
    fun roomJson(): Json.Obj {
        kept?.let { (at, o) ->
            val age = System.currentTimeMillis() - at
            if (age < FRESH_MS) return o
            if (age < STALE_MS) {
                if (refreshing.compareAndSet(false, true)) thread(name = "connections-room", isDaemon = true) { try { ask() } finally { refreshing.set(false) } }
                return o + Json.obj("stale" to true)
            }
        }
        return ask()
    }

    /**
     * The last answer without waiting, for the wall's own screens (they draw on the main thread);
     * null until the first one is in. One older than [PEEK_MS] is asked for again, apart.
     */
    fun peek(): JSONObject? {
        val l = last
        if ((l == null || System.currentTimeMillis() - l.first > PEEK_MS) && refreshing.compareAndSet(false, true)) {
            thread(name = "connections-room", isDaemon = true) { try { ask(true) } catch (_: Exception) {} finally { refreshing.set(false) } }
        }
        return l?.second
    }

    /** The home's devices, for the wall's own screens (same process). */
    fun devices(): List<Connections.Device> = peek()?.let { runCatching { parse(it) }.getOrNull() } ?: emptyList()

    /** Unit id to (number, name), as the last answer knew the projectors. */
    fun projectors(): Map<String, Pair<Int, String>> {
        val a = peek()?.optJSONArray("projectors") ?: return emptyMap()
        return (0 until a.length()).map { a.getJSONObject(it) }.associate { it.optString("unit") to (it.optInt("wall") to it.optString("name")) }
    }

    private fun parse(o: JSONObject): List<Connections.Device> {
        val a = o.optJSONArray("devices") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { d ->
            Connections.Device(d.getString("addr"), d.optString("name"), d.optString("kind"),
                Connections.DeviceState.entries.first { it.id == d.optString("state") }, d.str("detail"),
                d.getString("unit"), d.optJSONArray("also")?.let { x -> (0 until x.length()).map { x.getString(it) } } ?: emptyList(),
                d.optBoolean("roams"), d.optBoolean("protected"))
        }
    }

    /** One service's state for the room, for the wall's Settings (same process). */
    fun serviceStates(): List<Triple<Connections.Service, Connections.Room, String?>> {
        val a = peek()?.optJSONArray("services")
        return Connections.SERVICES.map { s ->
            val j = a?.let { x -> (0 until x.length()).map { x.getJSONObject(it) }.firstOrNull { it.optString("id") == s.id } }
            Triple(s, Connections.Room(ServiceState.of(j?.optString("state")) ?: ServiceState.CHECKING, j?.optInt("count") ?: 0, j?.optInt("of") ?: 0),
                j?.str("version"))
        }
    }

    private fun ask(now: Boolean = false): Json.Obj = synchronized(lock) {
        if (!now) kept?.let { (at, o) -> if (System.currentTimeMillis() - at < FRESH_MS) return o }
        val st = svc.store
        val answers = LinkedHashMap<String, JSONObject?>()
        answers[st.unitId] = JSONObject(Json.write(localJson()))
        val others = st.others().filter { st.online(it.unitId) }
        if (others.isNotEmpty()) {
            val pool = Executors.newFixedThreadPool(others.size)
            try {
                val asked = others.mapNotNull { mb ->
                    val addr = st.addrOf(mb.unitId) ?: return@mapNotNull null
                    mb.unitId to pool.submit<JSONObject?> { askMember(addr) }
                }
                val deadline = System.currentTimeMillis() + WAIT_MS
                for ((unit, f) in asked) {
                    answers[unit] = try { f.get(maxOf(1L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS) } catch (e: Exception) { null }
                }
            } finally {
                pool.shutdownNow()
            }
        }
        val o = merge(answers)
        kept = System.currentTimeMillis() to o
        last = System.currentTimeMillis() to JSONObject(Json.write(o))
        o
    }

    /** A member's part; one that is too old for this call still says which Bluetooth devices it has. */
    private fun askMember(addr: String): JSONObject? {
        val r = Peers.request(addr, "GET", "/api/connections?local=1", WAIT_MS)
        if (r.ok) return runCatching { JSONObject(r.text) }.getOrNull()
        if (r.code != 404) return null
        val bt = Peers.request(addr, "GET", "/api/bluetooth", WAIT_MS)
        return if (bt.ok) runCatching { JSONObject().put("bluetooth", JSONObject(bt.text)) }.getOrNull() else null
    }

    private fun merge(answers: Map<String, JSONObject?>): Json.Obj {
        val st = svc.store
        val seen = ArrayList<Connections.Seen>()
        val projectors = st.members().sortedWith(compareBy({ it.room }, { it.wall }, { it.unitId })).map { m ->
            val bt = answers[m.unitId]?.optJSONObject("bluetooth")
            val devs = bt?.optJSONArray("devices")
            if (devs != null) for (i in 0 until devs.length()) {
                val d = devs.getJSONObject(i)
                seen += Connections.Seen(m.unitId, d.optString("addr"), d.optString("name").filter { it >= ' ' }.trim(), d.optString("kind"),
                    if (d.isNull("state")) null else d.optString("state"), d.optBoolean("connected"), d.optBoolean("here"),
                    d.optBoolean("roams"), if (d.isNull("on")) null else d.optString("on"), d.optBoolean("protected"))
            }
            val problems = bt?.optJSONArray("problems")?.let { a -> (0 until a.length()).map { a.optString(it).substringBefore(':') } } ?: emptyList()
            Json.obj("unit" to m.unitId, "name" to m.name, "wall" to m.wall, "room" to m.room, "online" to st.online(m.unitId),
                "answered" to (answers[m.unitId] != null),
                "bluetooth" to when {
                    bt == null -> null
                    bt.has("error") -> "none"
                    !bt.optBoolean("enabled", true) -> "off"
                    else -> "on"
                },
                "audio_out" to bt?.str("audio_out"), "problems" to problems)
        }
        val devices = Connections.devices(seen).map { d ->
            Json.obj("addr" to d.addr, "name" to d.name, "kind" to d.kind, "state" to d.state.id, "detail" to d.detail,
                "connected" to d.connected, "unit" to d.unit, "also" to d.also, "roams" to d.roams, "protected" to d.protected)
        }
        val services = Connections.SERVICES.map { s ->
            val units = LinkedHashMap<String, JSONObject>()
            for ((unit, a) in answers) {
                val list = a?.optJSONArray("services") ?: continue
                for (i in 0 until list.length()) list.getJSONObject(i).takeIf { it.optString("id") == s.id }?.let { units[unit] = it }
            }
            val states = units.mapValues { ServiceState.of(it.value.optString("state")) ?: ServiceState.CHECKING }
            val room = Connections.room(states.values)
            val using = units.filterKeys { states[it] != ServiceState.UNUSED }.values
            val first = units.entries.firstOrNull { states[it.key] == room.state }?.value
            Json.obj("id" to s.id, "product" to s.product, "setting" to s.urlKey, "key_needed" to s.keyNeeded,
                "address" to address(s), "state" to room.state.id, "count" to room.count, "of" to room.of,
                "version" to units.values.firstNotNullOfOrNull { it.str("version") },
                "detail" to first?.str("error"),
                "key_set" to (using.isNotEmpty() && using.all { it.optBoolean("key_set") }),
                "key_hint" to using.firstNotNullOfOrNull { it.str("key_hint") },
                "units" to Json.obj(units.map { (u, j) -> u to Json.obj("state" to states[u]!!.id, "error" to j.str("error"), "key_set" to j.optBoolean("key_set")) }))
        }
        return Json.obj("devices" to devices, "projectors" to projectors, "services" to services)
    }

    // ---- Test, key ---------------------------------------------------------------------------------

    private fun everyMember(target: String, body: String?, timeoutMs: Int): Map<String, Peers.Resp?> {
        val st = svc.store
        val others = st.others().filter { st.online(it.unitId) }
        if (others.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(others.size)
        try {
            val asked = others.map { mb ->
                mb.unitId to st.addrOf(mb.unitId)?.let { addr -> pool.submit<Peers.Resp> { Peers.request(addr, "POST", target, timeoutMs, body?.toByteArray()) } }
            }
            val deadline = System.currentTimeMillis() + timeoutMs + 500
            return asked.associate { (unit, f) ->
                unit to try { f?.get(maxOf(1L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS) } catch (e: Exception) { null }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun test(q: Map<String, String>): Out {
        val s = Connections.service(q["service"]) ?: return bad("service=photos|cameras|voice")
        if (q["local"] == "1") { probe(s); changed(); return ok(localJson()) }
        val mine = thread(name = "connections-test", isDaemon = true) { probe(s) }
        everyMember("/api/connections/test?service=${s.id}&local=1", null, TEST_MS)
        mine.join(TEST_MS.toLong())
        changed()
        return ok(ask(true))
    }

    private fun key(q: Map<String, String>, caller: String): Out {
        val s = Connections.service(q["service"]) ?: return bad("service=photos|cameras|voice")
        val clear = q["clear"] == "1"
        val k = q["key"]?.trim().orEmpty()
        if (!clear && k.isEmpty()) return bad("key=<the key> or clear=1")
        val here = try {
            when (s.id) {
                // Through the photo service: it also drops the photo lists the old key fetched.
                Connections.PHOTOS -> svc.immich.handle("POST", "/api/immich/key",
                    (if (clear) mapOf("clear" to "1") else mapOf("key" to k)) + ("target" to "self"), caller)?.code == 200
                Connections.CAMERAS -> if (clear) svc.kinect.frigate.clearKey() else svc.kinect.frigate.setKey(k)
                else -> if (clear) { svc.entity.key.clear(); true } else svc.entity.key.set(k)
            }
        } catch (e: Exception) { false }
        if (!here) return bad("this does not look like a ${s.product} key")
        AgentLog.add("connections: ${s.product} key ${if (clear) "cleared" else "set"} by $caller")
        probes.remove(s.id)
        changed()
        val units = LinkedHashMap<String, Any?>()
        units[svc.store.unitId] = if (clear) "cleared" else "set"
        // A member relaying this only sets itself.
        if (q["local"] != "1" && !caller.startsWith("peer")) {
            val body = "service=${s.id}&local=1&" + if (clear) "clear=1" else "key=" + URLEncoder.encode(k, "UTF-8")
            for ((unit, r) in everyMember("/api/connections/key", body, 5000)) units[unit] = when {
                r == null || r.code < 0 -> "unreachable"
                r.ok -> if (clear) "cleared" else "set"
                r.code == 404 -> "too old"
                else -> "refused (${r.code})"
            }
            for (m in svc.store.others()) if (m.unitId !in units) units[m.unitId] = "offline"
        }
        return ok(Json.obj("ok" to true, "units" to Json.obj(units.toList())))
    }

    private companion object {
        const val FRESH_MS = 1500L
        const val STALE_MS = 10 * 60_000L
        const val WAIT_MS = 2500
        const val TEST_MS = 12_000
        const val PEEK_MS = 5000L
        /** A service that answered is asked again after this long, while someone is looking. */
        const val RECHECK_MS = 5 * 60_000L
    }
}

/** A string of [k], or null: Android's optString gives the word "null" for a JSON null. */
private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }
