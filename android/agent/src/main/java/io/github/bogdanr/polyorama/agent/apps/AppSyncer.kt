package io.github.bogdanr.polyorama.agent.apps

import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.apps.AppSync
import io.github.bogdanr.polyorama.core.cluster.Keys
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The same apps on every wall (app sync plan v1, AS1/AS2/AS4). The cluster document lists the
 * wanted apps (`app.<package>` = rooms, [AppSync]); a wall that lacks one, or has an older copy,
 * copies it from the member with the newest one: base + split APKs straight from that member's
 * install, over signed peer calls. No server of ours. It installs as root (`pm install -r`), only
 * when nobody uses the wall ([AppSync.mayInstall]): never while something plays.
 *
 * Nothing is ever uninstalled: removing an app from the list only stops syncing it.
 */
class AppSyncer(private val svc: AgentService) {
    private val pool = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "app-sync").apply { isDaemon = true } }
    private val dir get() = File(svc.cacheDir, "appsync")

    /** Package -> last state ("ok", "waiting: …", "failed: …"), for GET /api/apps/sync. */
    private val states = ConcurrentHashMap<String, Json.Obj>()
    /** "<package> <versionCode>" -> elapsed ms of the last failed install (backoff). */
    private val failed = ConcurrentHashMap<String, Long>()

    fun start() {
        io.github.bogdanr.polyorama.agent.launcher.Apps.shared = { wantedHere() }
        svc.store.onChange { es -> if (es.any { it.key.startsWith(Keys.APP) }) { rowChanged(); soon() } }
        // First look a few minutes after start (boot is busy), then every 2 h.
        pool.scheduleWithFixedDelay({ safeRun() }, 3, 120, TimeUnit.MINUTES)
    }

    /** Sync soon; [now]: someone asked for it, so for ten minutes installs don't wait for an idle wall. */
    fun soon(now: Boolean = false) {
        if (now) nowUntil = SystemClock.elapsedRealtime() + 10 * 60_000L
        pool.execute { safeRun() }
    }
    @Volatile private var nowUntil = 0L

    /** The Apps row follows the list and what is installed: the wall's menu and the launcher event. */
    private fun rowChanged() {
        io.github.bogdanr.polyorama.agent.HomeActivity.current?.let { a -> a.runOnUiThread { a.refreshPages() } }
        svc.publishLauncher()
    }

    private fun safeRun() = try { sync() } catch (e: Throwable) { AgentLog.add("apps sync: ${e.javaClass.simpleName}: ${e.message}") }

    // ---- The wanted list (AS1) ------------------------------------------------------------------

    /** package -> rooms value, live entries only. */
    fun wanted(): Map<String, String> =
        svc.store.doc.live(Keys.APP).associate { it.key.removePrefix(Keys.APP) to it.value.orEmpty() }

    /** The packages wanted in this unit's room: its shared apps. */
    fun wantedHere(): Set<String> = myRoom().let { room -> wanted().filter { AppSync.wantedIn(it.value, room) }.keys }

    /**
     * Where a shared app that is not here yet stands, for the Apps page: installing, busy (the
     * projector is in use), unavailable (no projector and not Google Play has it), failed, waiting.
     */
    fun pendingState(pkg: String): String {
        val s = (states[pkg]?.get("state") as? String).orEmpty()
        return when {
            s == "downloading" || s == "installing" -> "installing"
            s.startsWith("waiting: the projector is in use") -> "busy"
            s.startsWith("waiting: no wall") -> "unavailable"
            s.startsWith("failed") || s.startsWith("waiting: this projector is not rooted") -> "failed"
            else -> "waiting"
        }
    }

    private fun myRoom() = svc.store.member(svc.store.unitId)?.room ?: Keys.DEFAULT_ROOM

    fun setWanted(pkg: String, on: Boolean, rooms: List<String>, who: String) {
        svc.store.put(Keys.app(pkg), if (on) AppSync.encodeRooms(rooms) else null, "apps: $pkg ${if (on) "wanted" else "not synced"} by $who")
    }

    // ---- What this wall has (served to peers) ---------------------------------------------------

    fun local(pkg: String): AppSync.Local? = info(pkg)?.let { AppSync.Local(it.longVersionCode, cert(it)) }

    private fun info(pkg: String) = try {
        svc.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
    } catch (_: PackageManager.NameNotFoundException) { null }

    private fun cert(pi: android.content.pm.PackageInfo): String {
        val s = pi.signingInfo?.apkContentsSigners?.firstOrNull() ?: return ""
        return MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** The APK files of [pkg] here: part name ("base" or the split name) -> file. */
    fun parts(pkg: String): Map<String, File> {
        val ai = info(pkg)?.applicationInfo ?: return emptyMap()
        val out = linkedMapOf("base" to File(ai.sourceDir))
        val names = ai.splitNames.orEmpty()
        val dirs = ai.splitSourceDirs.orEmpty()
        for (i in names.indices) if (i < dirs.size && AppSync.partOk(names[i])) out[names[i]] = File(dirs[i])
        return out.filterValues { it.isFile && it.canRead() }
    }

    /** GET /api/apps/have (peers): our copy of [pkg], or null. */
    fun have(pkg: String): Json.Obj? {
        val pi = info(pkg) ?: return null
        val parts = parts(pkg)
        if ("base" !in parts) return null
        return Json.obj(
            "package" to pkg, "version_code" to pi.longVersionCode, "version_name" to pi.versionName.orEmpty(),
            "cert" to cert(pi), "abi" to Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            "min_sdk" to (pi.applicationInfo?.minSdkVersion ?: 0),
            "parts" to parts.keys.toList(), "sizes" to parts.mapValues { it.value.length() },
        )
    }

    // ---- Sync (AS2 + AS4) -----------------------------------------------------------------------

    val play by lazy { PlaySource(svc) }

    /** This wall may ask Play: rooted, and the ABI the Play profile asks for (AS3). */
    fun playCapable(): Boolean = Build.SUPPORTED_ABIS.firstOrNull() == PlaySource.ABI && svc.updater.rooted()

    /** The one wall that asks Play: the smallest unit id among the online, capable ones (AS3). */
    private fun playWall(): String? {
        val capable = svc.store.others().filter { svc.store.online(it.unitId) }.mapNotNull { m ->
            val addr = svc.store.addrOf(m.unitId) ?: return@mapNotNull null
            val r = Peers.request(addr, "GET", "/api/apps/sync", 4000)
            val o = if (r.ok) runCatching { JSONObject(r.text) }.getOrNull() else null
            m.unitId.takeIf { o?.optBoolean("play_capable") == true }
        } + listOfNotNull(svc.store.unitId.takeIf { playCapable() })
        return capable.minOrNull()
    }
    @Volatile private var playWallId: String? = null

    @Synchronized
    fun sync(force: Boolean = false) {
        val room = myRoom()
        val want = wanted().filter { AppSync.wantedIn(it.value, room) }.keys.filter(AppSync::packageOk)
        states.keys.retainAll(want.toSet())
        if (want.isEmpty()) return
        playWallId = playWall()
        val fromPlay = if (playWallId == svc.store.unitId) play.latest(want, force) else emptyMap()
        for (pkg in want) syncOne(pkg, force, fromPlay[pkg])
    }

    private fun state(pkg: String, s: String, vararg extra: Pair<String, Any?>) {
        states[pkg] = Json.obj("package" to pkg, "state" to s, "at_ms" to System.currentTimeMillis(), *extra)
    }

    private fun syncOne(pkg: String, force: Boolean, playOffer: PlaySource.Offer?) {
        val local = local(pkg)
        val offers = svc.store.others().filter { svc.store.online(it.unitId) }.mapNotNull { m ->
            val addr = svc.store.addrOf(m.unitId) ?: return@mapNotNull null
            val r = Peers.request(addr, "GET", "/api/apps/have?package=${enc(pkg)}", 4000)
            if (!r.ok) return@mapNotNull null
            val o = runCatching { JSONObject(r.text) }.getOrNull() ?: return@mapNotNull null
            val parts = o.optJSONArray("parts")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            AppSync.Offer(m.unitId, o.optLong("version_code"), o.optString("version_name"), o.optString("cert"),
                o.optString("abi"), o.optInt("min_sdk"), parts) to o
        }
        val best = AppSync.pick(local, offers.map { it.first }, Build.SUPPORTED_ABIS.firstOrNull().orEmpty(), Build.VERSION.SDK_INT)
        // Play only when it has something newer than both our copy and every wall's (AS3).
        if (playOffer != null && playOffer.versionCode > maxOf(local?.versionCode ?: -1, best?.versionCode ?: -1)) {
            fromPlay(pkg, local, playOffer, force)
            return
        }
        if (best == null) {
            if (local != null) state(pkg, "ok", "version_code" to local.versionCode)
            else state(pkg, "waiting: no wall has a copy that runs here")
            return
        }
        val key = "$pkg ${best.versionCode}"
        failed[key]?.let { if (SystemClock.elapsedRealtime() - it < AppSync.RETRY_MS && !force) return }
        if (!svc.updater.rooted()) { state(pkg, "waiting: this projector is not rooted", "from" to best.unit); return }
        if (!free(pkg)) { state(pkg, "waiting: the projector is in use", "from" to best.unit, "version_code" to best.versionCode); return }

        val sizes = offers.first { it.first === best }.second.optJSONObject("sizes")
        val addr = svc.store.addrOf(best.unit) ?: return
        val d = File(dir, pkg).apply { deleteRecursively(); mkdirs() }
        try {
            state(pkg, "downloading", "from" to best.unit, "version_code" to best.versionCode)
            val files = best.parts.map { part ->
                val f = File(d, "$part.apk")
                val c = Peers.openStream(addr, "/api/apps/part?package=${enc(pkg)}&part=${enc(part)}", 4000, 30_000)
                    ?: throw IllegalStateException("$part: refused by ${best.unit}")
                try { c.inputStream.use { i -> f.outputStream().use { i.copyTo(it, 1 shl 16) } } } finally { c.disconnect() }
                val want = sizes?.optLong(part, -1) ?: -1
                if (want >= 0 && f.length() != want) throw IllegalStateException("$part: ${f.length()} of $want bytes")
                f
            }
            // Someone may have started watching while we downloaded.
            if (!free(pkg)) { state(pkg, "waiting: the projector is in use", "from" to best.unit); return }
            state(pkg, "installing", "from" to best.unit, "version_code" to best.versionCode)
            install(pkg, files)
            val now = local(pkg)
            if (now == null || now.versionCode != best.versionCode) throw IllegalStateException("installed, but the version is ${now?.versionCode}")
            state(pkg, "ok", "version_code" to now.versionCode, "from" to best.unit)
            AgentLog.add("apps: $pkg ${best.versionName} (${best.versionCode}) installed from ${best.unit}${if (local == null) "" else ", was ${local.versionCode}"}")
            failed.remove(key)
            rowChanged()
        } catch (e: Exception) {
            failed[key] = SystemClock.elapsedRealtime()
            state(pkg, "failed: ${e.message}", "from" to best.unit, "version_code" to best.versionCode)
            AgentLog.add("apps: $pkg from ${best.unit} failed: ${e.message}")
        } finally {
            d.deleteRecursively()
        }
    }

    /** Download [offer] from Play and install it (AS3); same gate and backoff as a copy. */
    private fun fromPlay(pkg: String, local: AppSync.Local?, offer: PlaySource.Offer, force: Boolean) {
        val key = "$pkg ${offer.versionCode}"
        failed[key]?.let { if (SystemClock.elapsedRealtime() - it < AppSync.RETRY_MS && !force) return }
        if (!free(pkg)) { state(pkg, "waiting: the projector is in use", "from" to "play", "version_code" to offer.versionCode); return }
        val d = File(dir, pkg).apply { deleteRecursively(); mkdirs() }
        try {
            state(pkg, "downloading", "from" to "play", "version_code" to offer.versionCode)
            val files = play.download(pkg, offer, d, local?.cert)
            if (!free(pkg)) { state(pkg, "waiting: the projector is in use", "from" to "play"); return }
            state(pkg, "installing", "from" to "play", "version_code" to offer.versionCode)
            install(pkg, files)
            val now = local(pkg)
            if (now == null || now.versionCode != offer.versionCode) throw IllegalStateException("installed, but the version is ${now?.versionCode}")
            state(pkg, "ok", "version_code" to now.versionCode, "from" to "play")
            AgentLog.add("apps: $pkg ${offer.versionName} (${offer.versionCode}) installed from Google Play${if (local == null) "" else ", was ${local.versionCode}"}")
            failed.remove(key)
            rowChanged()
        } catch (e: Exception) {
            failed[key] = SystemClock.elapsedRealtime()
            state(pkg, "failed: ${e.message}", "from" to "play", "version_code" to offer.versionCode)
            AgentLog.add("apps: $pkg from Google Play failed: ${e.message}")
        } finally {
            d.deleteRecursively()
        }
    }

    /** Nobody uses the wall, and [pkg] isn't on it (AS4). */
    private fun free(pkg: String): Boolean {
        val l = svc.lamp
        val t = SystemClock.elapsedRealtime()
        return AppSync.mayInstall(l.off, l.playing, if (t < nowUntil) AppSync.IDLE_MS else t - l.lastActivityMs, foreground(), pkg)
    }

    /** The app whose screen is in front now (usage events), or null when unknown. */
    private fun foreground(): String? {
        val usm = svc.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val ev = try { usm.queryEvents(now - 24 * 3600_000L, now) } catch (_: Exception) { return null }
        var front: String? = null
        val e = android.app.usage.UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            when (e.eventType) {
                android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED -> front = e.packageName
                android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED -> if (e.packageName == front) front = null
            }
        }
        return front
    }

    /** Root `pm install -r` of all the parts as one app. Copies first: root's pm reads /data/local/tmp. */
    private fun install(pkg: String, files: List<File>) {
        val tmp = "/data/local/tmp/polyorama-app-$pkg"
        val list = files.joinToString(" ") { "$tmp/${it.name}" }
        val cmd = "rm -rf $tmp && mkdir -p $tmp && cp ${files.joinToString(" ") { "'${it.path}'" }} $tmp/ && chmod 644 $tmp/* && " +
            "pm install -r -i ${svc.packageName} $list; s=\$?; rm -rf $tmp; exit \$s"
        val p = ProcessBuilder(Sys.SU, "-c", MagiskQuiet.prefix() + cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(300, TimeUnit.SECONDS) || p.exitValue() != 0) throw IllegalStateException("pm install: ${text.takeLast(200)}")
    }

    // ---- Views ----------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val room = myRoom()
        return Json.obj(
            "room" to room,
            "play_capable" to playCapable(),
            "play_wall" to playWallId,
            "play_error" to (if (playWallId == svc.store.unitId) play.lastError else null),
            "apps" to wanted().toSortedMap().map { (pkg, rooms) ->
                val l = info(pkg)
                Json.obj(
                    "package" to pkg, "rooms" to rooms, "here" to AppSync.wantedIn(rooms, room),
                    "installed" to (l != null), "version_code" to l?.longVersionCode, "version_name" to l?.versionName,
                    "label" to l?.applicationInfo?.loadLabel(svc.packageManager)?.toString(),
                    "sync" to states[pkg],
                    "play_version_code" to play.cached(pkg)?.versionCode,
                )
            },
        )
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
