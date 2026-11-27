package io.github.bogdanr.polyorama.agent.apps

import android.content.Context
import android.content.pm.PackageManager
import com.aurora.gplayapi.PlayClient
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.engine.OkHttpEngine
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.session.DefaultPlaySessions
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Google Play, account-free (app sync plan v1, AS3; spike `spike/play-2026-11-27`). gplayapi 4
 * registers an anonymous device with Google itself (no Google account, no Aurora dispenser, no
 * server of ours), using one fixed Android TV profile (`assets/play/adt3.properties`: ADT-3,
 * SDK 30, armeabi-v7a, xhdpi) so Play picks the splits our walls run. The files are the developer's
 * own signed APKs; each one is checked against the SHA-256 Play sends, and the set against the
 * signer of the copy already installed.
 *
 * Only one wall of the cluster asks Play ([AppSyncer]); the others copy from it. A session lives in
 * memory (the library's 8 h cache), so a wall registers at most a few times a day.
 */
class PlaySource(private val ctx: Context) {
    /** What Play offers for a package. */
    class Offer(val versionCode: Long, val versionName: String, val offerType: Int, val atMs: Long)

    private val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
    private val engine = OkHttpEngine(http)
    private val sessions by lazy {
        val props = Properties().apply { ctx.assets.open(PROFILE).reader().use { load(it) } }
        val main = Locale.getDefault()
        // English as well: the language splits follow the session's locales.
        val more = listOf(Locale.ENGLISH).filter { it.language != main.language }
        DefaultPlaySessions(engine, DeviceRegistry.parse("adt3", props), main, more)
    }
    private val client by lazy { PlayClient(engine, sessions) }
    private val offers = ConcurrentHashMap<String, Offer>()
    @Volatile var lastError: String? = null; private set
    @Volatile private var lastAskMs = 0L

    fun cached(pkg: String): Offer? = offers[pkg]

    /**
     * Play's current version of [pkgs]; asks at most every [ASK_MS] unless [force] (one request
     * for all of them). Returns what is known, possibly stale.
     */
    @Synchronized
    fun latest(pkgs: List<String>, force: Boolean = false): Map<String, Offer> {
        val now = System.currentTimeMillis()
        val stale = pkgs.filter { offers[it] == null } .isNotEmpty() && now - lastAskMs > MIN_GAP_MS
        if (pkgs.isNotEmpty() && (force || stale || now - lastAskMs > ASK_MS)) {
            lastAskMs = now
            try {
                val apps = runBlocking { client.apps.details(pkgs) }
                for (a in apps) if (a.isFree && a.versionCode > 0) offers[a.packageName] = Offer(a.versionCode, a.versionName, a.offerType, now)
                lastError = null
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                if (e is com.aurora.gplayapi.PlayException.Unauthorized) sessions.invalidateAnonymous()
            }
        }
        return pkgs.mapNotNull { p -> offers[p]?.let { p to it } }.toMap()
    }

    /**
     * Downloads [pkg] at [offer] into [dir] (base + splits, checked) and returns the files, base first.
     * [cert]: the SHA-256 of the installed copy's signer, if any: a set signed by someone else is refused.
     */
    fun download(pkg: String, offer: Offer, dir: File, cert: String?): List<File> {
        val files = runBlocking { client.delivery.resolve(pkg, offer.versionCode, offer.offerType) }
            .filter { it.type == AppFile.Type.BASE || it.type == AppFile.Type.SPLIT }
        if (files.none { it.type == AppFile.Type.BASE }) throw IllegalStateException("Play sent no base APK")
        dir.mkdirs()
        val out = files.sortedBy { if (it.type == AppFile.Type.BASE) 0 else 1 }.map { f ->
            val name = f.name.ifBlank { if (f.type == AppFile.Type.BASE) "base.apk" else "split.apk" }
            val safe = name.replace(Regex("[^A-Za-z0-9_.]"), "_").let { if (it.endsWith(".apk")) it else "$it.apk" }
            val target = File(dir, safe)
            val md = MessageDigest.getInstance("SHA-256")
            http.newCall(Request.Builder().url(f.url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("$safe: HTTP ${r.code}")
                r.body.byteStream().use { i ->
                    target.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n); o.write(buf, 0, n) }
                    }
                }
            }
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (f.sha256.isNotEmpty() && !got.equals(f.sha256, ignoreCase = true)) throw IllegalStateException("$safe: SHA-256 differs from Play's")
            if (f.size > 0 && target.length() != f.size) throw IllegalStateException("$safe: ${target.length()} of ${f.size} bytes")
            target
        }
        val signer = signerOf(out.first()) ?: throw IllegalStateException("base.apk has no readable signature")
        if (cert != null && cert.isNotEmpty() && signer != cert) throw IllegalStateException("signed by someone else than the installed copy")
        return out
    }

    private fun signerOf(apk: File): String? {
        val pi = ctx.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
        val s = pi.signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        return MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val PROFILE = "play/adt3.properties"
        /** The ABI the profile asks Play for: only a wall with this primary ABI asks. */
        const val ABI = "armeabi-v7a"
        /** New versions: once a day. */
        const val ASK_MS = 20 * 3600_000L
        /** A newly wanted app is looked up at once, but not more than once an hour. */
        const val MIN_GAP_MS = 3600_000L
    }
}
