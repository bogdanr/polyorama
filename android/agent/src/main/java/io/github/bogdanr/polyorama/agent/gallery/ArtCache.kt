package io.github.bogdanr.polyorama.agent.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.gallery.ArtItem
import io.github.bogdanr.polyorama.core.gallery.ArtPack
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Small offline copies of art works (art gallery plan): `files/artcache/<item key>.img`, about
 * one wall's worth of pixels ([LONG] px on the long side, ~200-400 KB). A show starts from these
 * at once and keeps running without internet; only what is missing is fetched.
 *
 *  - From a peer first (`GET /api/art/img/<key>`): a cluster downloads each work once, and walls
 *    cover each other while the internet is down. Then from the work's URL, one at a time,
 *    with a real User-Agent (Wikimedia asks for one) and redirects followed (http(s) only).
 *  - A link that is gone (404, not an image) is skipped for a day; a network error for a couple
 *    of minutes. [stats] counts both for the web UI ("3 broken links").
 *  - The folder stays under the `art_cache_mb` cluster setting: least recently shown first out.
 *  - Immich photos never come here (they stay RAM-only, owner's choice).
 */
class ArtCache(private val svc: AgentService) {
    private val dir = File(svc.filesDir, "artcache").apply { mkdirs() }
    private class Fail(val atMs: Long, val retryMs: Long, val why: String)
    private val failed = ConcurrentHashMap<String, Fail>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val warmPool = Executors.newSingleThreadExecutor { r -> Thread(r, "art-warm").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    /** Pack id -> (done, total) while it is being made available offline. */
    val warming = ConcurrentHashMap<String, Pair<Int, Int>>()
    @Volatile private var trimmedAt = 0L

    class Unavailable(msg: String) : IOException(msg)

    fun file(key: String): File = File(dir, "$key.img")
    fun has(key: String) = key.matches(KEY) && file(key).isFile

    /** Why [key] failed last, while it is skipped. */
    fun failure(key: String): String? = failed[key]?.takeIf { System.currentTimeMillis() - it.atMs < it.retryMs }?.why

    /** The image of [item], from here, a peer or its URL (blocking; the loader's thread). */
    fun get(item: ArtItem): ByteArray = synchronized(locks.getOrPut(item.key) { Any() }) {
        val f = file(item.key)
        if (f.isFile) {
            f.setLastModified(System.currentTimeMillis())
            return f.readBytes()
        }
        failure(item.key)?.let { throw Unavailable(it) }
        val got = fromPeers(item.key) ?: try {
            // A light painting from the wall that painted it (the URL's host is made up: PaintGallery).
            shrink(io.github.bogdanr.polyorama.agent.kinect.PaintGallery.fetch(svc, item.url) ?: download(item.url))
        } catch (e: Http) {
            fail(item, if (e.code == 429 || e.code >= 500) 10 * MIN else DAY, "HTTP ${e.code}")
        } catch (e: NotImage) {
            fail(item, DAY, e.message ?: "not an image")
        } catch (e: IOException) {
            fail(item, 2 * MIN, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        }
        store(item.key, got)
        failed.remove(item.key)
        got
    }

    private fun fail(item: ArtItem, retryMs: Long, why: String): Nothing {
        failed[item.key] = Fail(System.currentTimeMillis(), retryMs, why)
        AgentLog.add("art: ${item.key} failed ($why): ${item.url.take(120)}")
        throw Unavailable(why)
    }

    private fun fromPeers(key: String): ByteArray? {
        for (a in svc.store.peerAddrs()) {
            val r = Peers.request(a, "GET", "/api/art/img/$key", 8000)
            if (r.ok && r.body.size > 64 && isImage(r.body)) return r.body
        }
        return null
    }

    private class Http(val code: Int) : IOException("HTTP $code")
    private class NotImage(msg: String) : IOException(msg)

    private fun download(url: String): ByteArray {
        var u = URL(url)
        repeat(6) {
            if (u.protocol != "https" && u.protocol != "http") throw NotImage("not an http(s) address")
            val c = u.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 8000
                c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Accept", "image/jpeg,image/png,image/webp,image/*;q=0.8")
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw Http(code)
                    u = URL(u, loc)
                    return@repeat
                }
                if (code != 200) throw Http(code)
                val type = c.contentType.orEmpty().lowercase()
                if (type.isNotEmpty() && !type.startsWith("image/") && !type.startsWith("application/octet-stream")) throw NotImage("not an image ($type)")
                val len = c.contentLengthLong
                if (len > MAX_DOWNLOAD) throw NotImage("too large (${len / 1_048_576} MB)")
                c.inputStream.use { inp ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_DOWNLOAD) throw NotImage("too large")
                    }
                    return out.toByteArray()
                }
            } finally { c.disconnect() }
        }
        throw IOException("too many redirects")
    }

    /** About one wall: kept as it is when already small, else decoded, scaled and saved as JPEG. */
    private fun shrink(b: ByteArray): ByteArray {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) throw NotImage("not an image")
        val long = maxOf(o.outWidth, o.outHeight)
        if (long <= LONG * 9 / 8 && b.size <= 1_500_000) return b
        var sample = 1
        while (long / (sample * 2) >= LONG) sample *= 2
        var bmp = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw NotImage("decode failed")
        val l = maxOf(bmp.width, bmp.height)
        if (l > LONG) {
            val k = LONG.toFloat() / l
            val s = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true)
            if (s !== bmp) { bmp.recycle(); bmp = s }
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun store(key: String, b: ByteArray) {
        val tmp = File(dir, ".$key.tmp")
        tmp.writeBytes(b)
        if (!tmp.renameTo(file(key))) { tmp.delete(); return }
        val now = System.currentTimeMillis()
        if (now - trimmedAt > 60_000) { trimmedAt = now; trim() }
    }

    fun budgetBytes(): Long = (svc.store.effectiveCluster("art_cache_mb")?.toLongOrNull() ?: 300L) * 1_048_576

    /** Oldest-shown first until under the budget. */
    @Synchronized
    fun trim() {
        val files = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".img") }
        var used = files.sumOf { it.length() }
        val budget = budgetBytes()
        if (used <= budget) return
        var n = 0
        for (f in files.sortedBy { it.lastModified() }) {
            if (used <= budget * 9 / 10) break
            used -= f.length()
            if (f.delete()) n++
        }
        AgentLog.add("art: cache trimmed, $n works out, ${used / 1_048_576} MB kept")
    }

    /** (works cached here, works whose link failed) for [pack]. */
    fun stats(pack: ArtPack): Pair<Int, Int> =
        pack.items.count { file(it.key).isFile } to pack.items.count { !file(it.key).isFile && failure(it.key) != null }

    fun usedBytes(): Long = dir.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
    fun count(): Int = dir.listFiles().orEmpty().count { it.isFile && it.name.endsWith(".img") }

    /** Fetch every work of [pack] in the background (the web UI's "Keep offline"); one at a time. */
    fun warm(pack: ArtPack) {
        if (warming.containsKey(pack.id)) return
        val todo = pack.items.filter { !file(it.key).isFile }
        warming[pack.id] = 0 to todo.size
        warmPool.execute {
            var done = 0
            for (it in todo) {
                try { get(it) } catch (e: Exception) { /* counted as broken */ }
                done++
                warming[pack.id] = done to todo.size
            }
            warming.remove(pack.id)
            AgentLog.add("art: ${pack.id} offline: ${stats(pack).first}/${pack.items.size}")
        }
    }

    /** Forget the failures of [pack] (the user fixed links, or wants to retry now). */
    fun retry(pack: ArtPack) { for (it in pack.items) failed.remove(it.key) }

    companion object {
        const val LONG = 1600
        const val MAX_DOWNLOAD = 15L * 1024 * 1024
        const val MIN = 60_000L
        const val DAY = 24 * 3_600_000L
        const val USER_AGENT = "Polyorama/1 (art gallery; https://github.com/bogdanr/polyorama)"
        val KEY = Regex("^[0-9a-f]{16}$")

        fun isImage(b: ByteArray): Boolean {
            if (b.size < 12) return false
            val jpeg = b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
            val png = b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()
            val webp = b[0] == 'R'.code.toByte() && b[8] == 'W'.code.toByte()
            val gif = b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte()
            return jpeg || png || webp || gif
        }
    }
}
