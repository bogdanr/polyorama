package io.github.bogdanr.polyorama.remote

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * The one place that talks to a wall (plan phone-remote v2, S3.2).
 *
 * The phone keeps a `remote`-scope token (S1.6): it may read the room and send controls, and the
 * wall refuses cluster/settings/admin calls. Everything goes through [relay] so a call can target
 * another projector through the unit the phone is paired with.
 *
 * **Failover.** The phone remembers every wall it has seen ([base] plus [alts]). A call tries them
 * in order and only fails over when the wall genuinely cannot serve it: no answer, `404` (an older
 * build without the phone API) or `5xx`. A `403` is a real answer (the token lacks the scope), so
 * it is never retried elsewhere. The wall that answered becomes the new [base], so a single stale
 * projector can no longer blank the whole remote.
 *
 * **One room at a time.** Only walls of the chosen room ([cluster] + [room]) are ever in that list, so a
 * room whose walls are off reads "not connected" and never quietly becomes another room, or another home.
 */
object Net {
    /** e.g. `http://192.168.1.50:8400`, no trailing slash. The wall that last answered. */
    @Volatile var base: String = ""

    /** Other walls to try when [base] cannot serve a call. */
    @Volatile var alts: List<String> = emptyList()

    /** Called (on the IO thread) when a different wall answers, so the caller can persist it. */
    @Volatile var onPromote: ((String) -> Unit)? = null

    /** The `pol_…` phone token, or empty while unpaired (a fresh wall has no PIN). */
    @Volatile var token: String = ""

    private val io = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    /** A path for [unit] (`""` = the paired wall) through the paired wall's relay. */
    fun relay(unit: String?, path: String): String =
        if (unit.isNullOrEmpty()) path else "/api/u/$unit$path"

    /** The home and the room this phone drives; empty until a wall said (or on a wall from before rooms). */
    @Volatile var cluster: String = ""; private set
    @Volatile var room: String = ""; private set

    /** Counts up when the phone turns to another room or home: an answer asked for before that is dropped. */
    @Volatile var epoch = 0; private set

    /** The room or its walls changed, so the caller can persist them. */
    @Volatile var onScope: (() -> Unit)? = null

    private val scopeLock = Any()

    /** What [Store] remembers, at start. */
    fun restore(at: String, others: List<String>, home: String, inRoom: String) = synchronized(scopeLock) {
        base = at; alts = others.filter { it != at }; cluster = home; room = inRoom
    }

    /**
     * Drive [inRoom] of [home] through [walls]; the wall that answers now stays first if it is one of them, or if
     * [baseIsIn] (it said so itself, at an address the home doesn't list: a typed name, a forwarded port). True = another room.
     */
    fun drive(home: String, inRoom: String, walls: List<String>, baseIsIn: Boolean = false): Boolean {
        val other: Boolean
        synchronized(scopeLock) {
            other = room.isNotEmpty() && (room != inRoom || cluster != home)
            val same = cluster == home && room == inRoom
            val list = walls.map { it.trimEnd('/') }.distinct()
            val at = if (baseIsIn || base in list) base else list.firstOrNull() ?: base
            val rest = list.filter { it != at }
            if (same && at == base && rest == alts) return false
            cluster = home; room = inRoom; base = at; alts = rest
            if (other) epoch++
        }
        onScope?.invoke()
        return other
    }

    /** Pairing starts at the wall [at]: nothing known about the home before counts. */
    fun startOver(at: String) = synchronized(scopeLock) {
        base = at; alts = emptyList(); cluster = ""; room = ""; token = ""; epoch++
    }

    /** Every wall to try, in order, without duplicates. */
    fun bases(): List<String> {
        val b = base.trimEnd('/')
        val out = ArrayList<String>(alts.size + 1)
        if (b.isNotEmpty()) out.add(b)
        for (a in alts) if (a.isNotEmpty() && a != b && !out.contains(a)) out.add(a)
        return out
    }

    /**
     * Learn the other walls from the LAN (S3 fix). `/api/remote/room` lists the walls but carries no
     * addresses, so the phone probes the /24 around [base] for walls (`/api/info`) of the room it drives.
     * Returns true when it found at least one wall that was not already known.
     *
     * The paired wall stays first: discovery only ever adds alternatives, so the normal path is
     * unchanged and a single stale projector can no longer blank the whole remote.
     */
    @Volatile private var lastScanMs = 0L
    private val scanLock = Any()

    fun discover(): Boolean = synchronized(scanLock) {
        val now = System.currentTimeMillis()
        if (now - lastScanMs < 5000) return false   // one scan per 5 s at most
        lastScanMs = now
        val asked = epoch
        val at = base.trimEnd('/')
        if (at.isEmpty()) return false
        val m = Regex("^(https?://)(\\d+\\.\\d+\\.\\d+)\\.(\\d+)(:\\d+)?$").find(at) ?: return false
        val scheme = m.groupValues[1]
        val prefix = m.groupValues[2]
        val port = m.groupValues[4]

        val found = java.util.Collections.synchronizedList(ArrayList<Pair<String, JSONObject>>())
        val pool = Executors.newFixedThreadPool(32)
        val latch = java.util.concurrent.CountDownLatch(254)
        for (i in 1..254) {
            val cand = "$scheme$prefix.$i$port"
            if (cand == at) { latch.countDown(); continue }
            pool.execute {
                try {
                    val c = URL("$cand/api/info").openConnection() as HttpURLConnection
                    c.requestMethod = "GET"
                    c.connectTimeout = 350
                    c.readTimeout = 1500
                    if (c.responseCode in 200..299) {
                        val text = c.inputStream.bufferedReader().use { it.readText() }
                        if (text.contains("\"version\"")) found.add(cand to JSONObject(text))
                    }
                    c.disconnect()
                } catch (e: Exception) {
                    // not a wall
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        pool.shutdownNow()

        val answers = synchronized(found) { found.toList() }
        val fresh = synchronized(scopeLock) {
            if (asked != epoch) return false // another room or home was chosen meanwhile
            val known = bases()
            // Until a wall said which room this is, any wall will do (it says so with its first answer).
            answers.filter { (_, i) -> room.isEmpty() || (i.str("cluster_id") == cluster && i.str("room") == room) }
                .map { it.first }.filter { it !in known }.also { alts = alts + it }
        }
        if (fresh.isNotEmpty()) onScope?.invoke()
        fresh.isNotEmpty()
    }

    fun get(path: String, cb: (JSONObject?) -> Unit) = call("GET", path, cb)
    fun post(path: String, cb: (JSONObject?) -> Unit = {}) = call("POST", path, cb)

    /** Like [get], but the callback also gets the HTTP status (0 = no answer). A 403 is not a
     *  network failure: it means this phone's token lacks the scope (see `PhonePolicy`). */
    fun getCode(path: String, cb: (Int, JSONObject?) -> Unit) {
        val walls = bases()
        io.execute {
            val (code, out) = try { execCode("GET", path, walls) } catch (e: Exception) { 0 to null }
            main.post { cb(code, out) }
        }
    }

    /** Like [post], with the HTTP status (0 = no answer): a refusal's reason is in the body's `error`. */
    fun postCode(path: String, cb: (Int, JSONObject?) -> Unit) {
        val walls = bases()
        io.execute {
            val (code, out) = try { execCode("POST", path, walls) } catch (e: Exception) { 0 to null }
            main.post { cb(code, out) }
        }
    }

    /** A POST with a body (a recording for the sampler); the callback gets the status (0 = no answer). Fails over across walls. */
    fun postBody(path: String, body: ByteArray, type: String, cb: (Int, JSONObject?) -> Unit) {
        val walls = bases()
        io.execute {
            var res: Pair<Int, JSONObject?> = 0 to null
            for (at in walls) {
                val c = open(at, "POST", path, 4000, 20000) ?: continue
                res = try {
                    c.doOutput = true; c.setRequestProperty("Content-Type", type); c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use { it.write(body) }
                    val code = c.responseCode
                    val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                    code to (if (text.isBlank()) JSONObject() else runCatching { JSONObject(text) }.getOrNull())
                } catch (e: Exception) { 0 to null } finally { c.disconnect() }
                if (!shouldFailOver(res.first)) break
            }
            main.post { cb(res.first, res.second) }
        }
    }

    /** A POST to the wall at [at] alone (`http://ip:port`), no failover; the callback gets the status (0 = no answer). */
    fun postAt(at: String, path: String, asPhone: Boolean = true, cb: (Int, JSONObject?) -> Unit) {
        io.execute {
            // A short connect: a wall the phone can't reach falls back to the relay without a long stall.
            val (code, out) = try { execAt(at, "POST", path, connectMs = 800, keep = true, asPhone = asPhone) } catch (e: Exception) { 0 to null }
            main.post { cb(code, out) }
        }
    }

    /** [addr] (an IP, no port) on the port the paired wall answers on: how the phone reaches another wall directly. */
    fun wallAt(addr: String): String? {
        if (addr.isEmpty()) return null
        val port = try { URL(base).port.takeIf { it > 0 } } catch (e: Exception) { null } ?: 8400
        return "http://$addr:$port"
    }

    // The walls are taken when a call is made, not when its turn comes: a tap meant for one room never lands in the next.
    private fun call(method: String, path: String, cb: (JSONObject?) -> Unit) {
        val walls = bases()
        io.execute {
            val out = try { execCode(method, path, walls).second } catch (e: Exception) { null }
            main.post { cb(out) }
        }
    }

    /** Blocking call; returns the parsed body or null on any error. A 4xx/5xx body is parsed too:
     *  the wall puts the reason in `result` (e.g. "refused: SoC 82 °C …"), and the phone shows it. */
    fun exec(method: String, path: String): JSONObject? = execCode(method, path).second

    /** Blocking call that also reports the HTTP status (0 = no answer). Fails over across walls. */
    fun execCode(method: String, path: String, candidates: List<String> = bases()): Pair<Int, JSONObject?> {
        if (candidates.isEmpty()) return 0 to null
        var last: Pair<Int, JSONObject?> = 0 to null
        for (at in candidates) {
            val (code, body) = execAt(at, method, path)
            if (!shouldFailOver(code)) {
                promote(at)
                return code to body
            }
            last = code to body
        }
        return last
    }

    /** Raw bytes (app icons, thumbnails). Fails over like [exec]. */
    fun bytes(path: String): ByteArray? {
        for (at in bases()) {
            val c = open(at, "GET", path) ?: continue
            try {
                val code = c.responseCode
                if (code in 200..299) {
                    promote(at)
                    return c.inputStream.use { it.readBytes() }
                }
                if (!shouldFailOver(code)) return null
            } catch (e: Exception) {
                // try the next wall
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    /** One blocking call to the wall at [at] (one of [bases]) and no other; that wall does not become the paired one. */
    fun execAt(at: String, method: String, path: String, connectMs: Int = 4000, readMs: Int = 8000, keep: Boolean = false, asPhone: Boolean = true): Pair<Int, JSONObject?> {
        val c = open(at, method, path, connectMs, readMs, asPhone) ?: return 0 to null
        return try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            code to (if (text.isBlank()) JSONObject() else JSONObject(text))
        } catch (e: Exception) {
            0 to null
        } finally {
            // A drag sends the next step on the same connection (the answer was read to its end).
            if (!keep) c.disconnect()
        }
    }

    /** The bytes the wall at [at] gives for [path], or null; that wall does not become the paired one. */
    fun bytesAt(at: String, path: String): ByteArray? {
        val c = open(at, "GET", path) ?: return null
        return try { if (c.responseCode in 200..299) c.inputStream.use { it.readBytes() } else null } catch (e: Exception) { null } finally { c.disconnect() }
    }

    /** No answer, an endpoint this build does not have, or a server error: try another wall. */
    private fun shouldFailOver(code: Int): Boolean = code == 0 || code == 404 || code >= 500

    private fun promote(at: String) {
        synchronized(scopeLock) {
            // A late answer from the room just left changes nothing.
            if (at.isEmpty() || at == base || at !in alts) return
            alts = listOf(base) + (alts - at)
            base = at
        }
        onPromote?.invoke(at)
    }

    private fun open(at: String, method: String, path: String, connectMs: Int = 4000, readMs: Int = 8000, asPhone: Boolean = true): HttpURLConnection? {
        if (at.isEmpty()) return null
        return try {
            val c = URL(at + path).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            if (asPhone && token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
            if (method == "POST") {
                c.doOutput = true
                c.setFixedLengthStreamingMode(0)
            }
            c
        } catch (e: Exception) {
            null
        }
    }

    // ---- the phone's own copy (owner 2026-11-08: the Library while the projectors are off) -------

    /**
     * Where the last answers of the Library's calls are kept (`files/offline`), so the phone still
     * has the Library, the art, the visuals and the room's layout when no wall answers. Set by the
     * activities at start; null = nothing is kept.
     */
    @Volatile var keepDir: java.io.File? = null

    fun keepIn(ctx: android.content.Context) { if (keepDir == null) keepDir = java.io.File(ctx.applicationContext.filesDir, "offline") }

    /** No wall answered the last room poll: kept calls answer from the copy at once, no timeouts. */
    @Volatile var offline = false

    private fun keptFile(path: String): java.io.File? {
        val d = keepDir ?: return null
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(path.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return java.io.File(d, h)
    }

    /** Answers that differ from room to room are kept per room; pictures, files and the home itself once. */
    private fun keptAs(path: String, inRoom: String): String =
        if (inRoom.isNotEmpty() && path.startsWith("/api/") && !path.startsWith("/api/info")) "$cluster/$inRoom$path" else path

    fun keepJson(path: String, o: JSONObject, inRoom: String = room) = keep(keptAs(path, inRoom), o.toString().toByteArray())

    fun keep(path: String, bytes: ByteArray) {
        val f = keptFile(path) ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
        } catch (e: Exception) { /* a full disk only loses the copy */ }
    }

    /** The kept answer for [path], or null. */
    fun kept(path: String): ByteArray? = keptFile(path)?.takeIf { it.isFile }?.let { f -> try { f.readBytes() } catch (e: Exception) { null } }

    fun keptJson(path: String, inRoom: String = room): JSONObject? = kept(keptAs(path, inRoom))?.let { b -> try { JSONObject(String(b)) } catch (e: Exception) { null } }

    /**
     * GET that keeps what the wall answered and, when no wall answers (or the phone is [offline]),
     * gives the copy kept last time.
     */
    fun getKept(path: String, cb: (JSONObject?) -> Unit) {
        val walls = bases()
        val inRoom = room
        io.execute {
            val out = try { execKept(path, walls, inRoom) } catch (e: Exception) { null }
            main.post { cb(out) }
        }
    }

    /** Blocking [getKept]. */
    fun execKept(path: String, walls: List<String> = bases(), inRoom: String = room): JSONObject? {
        if (!offline) {
            val (code, body) = try { execCode("GET", path, walls) } catch (e: Exception) { 0 to null }
            if (code in 200..299 && body != null) { keepJson(path, body, inRoom); return body }
            if (code in 400..499 && code != 404) return body
        }
        return keptJson(path, inRoom)
    }

    /** [bytes] that keeps what it got; the kept copy when no wall answers. */
    fun bytesKept(path: String): ByteArray? {
        if (!offline) bytes(path)?.let { keep(path, it); return it }
        return kept(path)
    }

    /** A file from the internet (an artwork's own address), kept like a wall's answer. */
    fun webKept(url: String): ByteArray? {
        kept(url)?.let { return it }
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "Polyorama/1 (phone)")
            try { if (c.responseCode in 200..299) c.inputStream.use { it.readBytes() }.also { keep(url, it) } else null }
            finally { c.disconnect() }
        } catch (e: Exception) { null }
    }

    /** True when any known wall answers (used by the connection banner). */
    fun ping(cb: (Boolean) -> Unit) = get("/api/status") { cb(it != null) }
}
