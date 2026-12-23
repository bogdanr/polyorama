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

    /** Remember the walls this phone knows. [primary] is tried first. */
    fun setBases(primary: String, others: Collection<String>) {
        val p = primary.trimEnd('/')
        if (p.isNotEmpty()) base = p
        alts = others.map { it.trimEnd('/') }.filter { it.isNotEmpty() && it != p }.distinct()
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
     * addresses, so the phone probes the /24 around [base] for anything answering `/api/status`.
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
        val at = base.trimEnd('/')
        if (at.isEmpty()) return false
        val m = Regex("^(https?://)(\\d+\\.\\d+\\.\\d+)\\.(\\d+)(:\\d+)?$").find(at) ?: return false
        val scheme = m.groupValues[1]
        val prefix = m.groupValues[2]
        val port = m.groupValues[4]

        val found = java.util.Collections.synchronizedList(ArrayList<String>())
        val pool = Executors.newFixedThreadPool(32)
        val latch = java.util.concurrent.CountDownLatch(254)
        for (i in 1..254) {
            val cand = "$scheme$prefix.$i$port"
            if (cand == at) { latch.countDown(); continue }
            pool.execute {
                try {
                    val c = URL("$cand/api/status").openConnection() as HttpURLConnection
                    c.requestMethod = "GET"
                    c.connectTimeout = 350
                    c.readTimeout = 600
                    if (c.responseCode in 200..299) {
                        val text = c.inputStream.bufferedReader().use { it.readText() }
                        if (text.contains("\"version\"")) found.add(cand)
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

        val known = bases()
        val fresh = found.filter { it != at && !known.contains(it) }
        if (found.isNotEmpty()) {
            alts = (alts + found).map { it.trimEnd('/') }.filter { it.isNotEmpty() && it != at }.distinct()
        }
        fresh.isNotEmpty()
    }

    fun get(path: String, cb: (JSONObject?) -> Unit) = call("GET", path, cb)
    fun post(path: String, cb: (JSONObject?) -> Unit = {}) = call("POST", path, cb)

    /** Like [get], but the callback also gets the HTTP status (0 = no answer). A 403 is not a
     *  network failure: it means this phone's token lacks the scope (see `PhonePolicy`). */
    fun getCode(path: String, cb: (Int, JSONObject?) -> Unit) {
        io.execute {
            val (code, out) = try { execCode("GET", path) } catch (e: Exception) { 0 to null }
            main.post { cb(code, out) }
        }
    }

    /** Like [post], with the HTTP status (0 = no answer): a refusal's reason is in the body's `error`. */
    fun postCode(path: String, cb: (Int, JSONObject?) -> Unit) {
        io.execute {
            val (code, out) = try { execCode("POST", path) } catch (e: Exception) { 0 to null }
            main.post { cb(code, out) }
        }
    }

    /** A POST with a body (a recording for the sampler); the callback gets the status (0 = no answer). Fails over across walls. */
    fun postBody(path: String, body: ByteArray, type: String, cb: (Int, JSONObject?) -> Unit) {
        io.execute {
            var res: Pair<Int, JSONObject?> = 0 to null
            for (at in bases()) {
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
    fun postAt(at: String, path: String, cb: (Int, JSONObject?) -> Unit) {
        io.execute {
            // A short connect: a wall the phone can't reach falls back to the relay without a long stall.
            val (code, out) = try { execAt(at, "POST", path, connectMs = 800) } catch (e: Exception) { 0 to null }
            main.post { cb(code, out) }
        }
    }

    /** [addr] (an IP, no port) on the port the paired wall answers on: how the phone reaches another wall directly. */
    fun wallAt(addr: String): String? {
        if (addr.isEmpty()) return null
        val port = try { URL(base).port.takeIf { it > 0 } } catch (e: Exception) { null } ?: 8400
        return "http://$addr:$port"
    }

    private fun call(method: String, path: String, cb: (JSONObject?) -> Unit) {
        io.execute {
            val out = try { exec(method, path) } catch (e: Exception) { null }
            main.post { cb(out) }
        }
    }

    /** Blocking call; returns the parsed body or null on any error. A 4xx/5xx body is parsed too:
     *  the wall puts the reason in `result` (e.g. "refused: SoC 82 °C …"), and the phone shows it. */
    fun exec(method: String, path: String): JSONObject? = execCode(method, path).second

    /** Blocking call that also reports the HTTP status (0 = no answer). Fails over across walls. */
    fun execCode(method: String, path: String): Pair<Int, JSONObject?> {
        val candidates = bases()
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
    fun execAt(at: String, method: String, path: String, connectMs: Int = 4000, readMs: Int = 8000): Pair<Int, JSONObject?> {
        val c = open(at, method, path, connectMs, readMs) ?: return 0 to null
        return try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            code to (if (text.isBlank()) JSONObject() else JSONObject(text))
        } catch (e: Exception) {
            0 to null
        } finally {
            c.disconnect()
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
        if (at.isEmpty() || at == base) return
        base = at
        onPromote?.invoke(at)
    }

    private fun open(at: String, method: String, path: String, connectMs: Int = 4000, readMs: Int = 8000): HttpURLConnection? {
        if (at.isEmpty()) return null
        return try {
            val c = URL(at + path).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            if (token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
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

    fun keptJson(path: String): JSONObject? = kept(path)?.let { b -> try { JSONObject(String(b)) } catch (e: Exception) { null } }

    /**
     * GET that keeps what the wall answered and, when no wall answers (or the phone is [offline]),
     * gives the copy kept last time.
     */
    fun getKept(path: String, cb: (JSONObject?) -> Unit) {
        io.execute {
            val out = try { execKept(path) } catch (e: Exception) { null }
            main.post { cb(out) }
        }
    }

    /** Blocking [getKept]. */
    fun execKept(path: String): JSONObject? {
        if (!offline) {
            val (code, body) = try { execCode("GET", path) } catch (e: Exception) { 0 to null }
            if (code in 200..299 && body != null) { keep(path, body.toString().toByteArray()); return body }
            if (code in 400..499 && code != 404) return body
        }
        return keptJson(path)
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
