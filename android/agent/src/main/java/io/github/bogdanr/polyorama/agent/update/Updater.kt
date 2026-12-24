package io.github.bogdanr.polyorama.agent.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.InstallResult
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.update.UpdateChannel
import io.github.bogdanr.polyorama.core.update.UpdateManifest
import io.github.bogdanr.polyorama.core.update.UpdatePlan
import io.github.bogdanr.polyorama.core.update.UpdatePlan.Decision
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Automatic updates (plan updates-v1). `updates/latest.json` on the Polyorama bucket (written by
 * CI, `tools/release/publish_update.py`) is fetched each time the lamp goes off ([lampOff]; owner 2026-12-10: "every
 * time the lamp is off we check": not at boot, not on a timer, since the lamp never stays on more than a few hours).
 * The policy is [UpdatePlan.decide] (core, tested): the `updates` setting (prod / beta / off), the release's age,
 * root, idle (= lamp off, not dark for another wall's video or lesson), Play. Downloads and installs happen only
 * while the lamp is off: an install takes ~30 s on a HY300, so nobody ever watches it.
 *
 *  - Rooted: when the release is old enough and the lamp is off, the APKs are installed with
 *    `su -c pm install` (probe first, then the agent, which restarts through MY_PACKAGE_REPLACED
 *    and the probe's watchdog). Nobody is asked.
 *  - Not rooted: the next time someone uses the remote with the launcher in front,
 *    [UpdateAskActivity] asks (OK = install through the system installer, Back = 3 days later).
 *
 * Every APK is checked before installing: size + sha256 from the manifest, and signed with this
 * app's own certificate (the system would refuse another one after the download anyway).
 *
 *   GET  /api/update            installed, channel, available, decision, notes, last check
 *   POST /api/update/check      fetch the manifest now
 *   POST /api/update/install    install the channel's newer release now (no wait; asks at the wall without root)
 *
 * Test overrides (system properties, `setprop` over adb): `debug.polyorama.update_wait_s` (the
 * channel's wait), `debug.polyorama.update_prefix` (e.g. `updates-test`: a scratch manifest).
 */
class Updater(private val svc: AgentService) {
    private val prefs = svc.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val dir = File(svc.filesDir, "update")
    private val pm get() = svc.packageManager

    @Volatile var manifest: UpdateManifest? = null; private set
    @Volatile var checkedAtMs = 0L; private set
    @Volatile var error: String? = null; private set
    @Volatile var decision: Decision = Decision.None("not checked yet"); private set
    @Volatile var busy: String? = null; private set
    @Volatile private var askedAtMs = 0L
    private var thread: Thread? = null
    @Volatile private var rootCache: Boolean? = null
    private val lampWentOff = java.util.concurrent.LinkedBlockingQueue<Unit>()

    /** The lamp just went off ([io.github.bogdanr.polyorama.agent.Lamp.off]): check for an update now. */
    fun lampOff() { lampWentOff.offer(Unit) }

    /**
     * The probe watches over the agent, but Android starts nothing in a stopped app, not at a boot and not after its own
     * update (both gift projectors, after their data was cleared, 2026-12-24), and p10's firmware does not tell it of a boot at
     * all. So every start of the agent says it a word; a probe that runs already does nothing with it.
     */
    private fun wakeProbe() {
        try {
            val p = APPS.first { it.first == "probe" }.second
            val stopped = pm.getApplicationInfo(p, 0).flags and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0
            svc.sendBroadcast(android.content.Intent().setClassName(p, "$p.BootReceiver").addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
            if (stopped) AgentLog.add("probe: was stopped, started")
        } catch (_: PackageManager.NameNotFoundException) {
        } catch (e: Exception) { AgentLog.add("probe: not started: ${e.message}") }
    }

    fun start() {
        thread = Thread({
            wakeProbe()
            try { File(dir, "latest.json").takeIf { it.isFile }?.let { manifest = UpdateManifest.parse(it.readText()) } } catch (_: Exception) {}
            // Started with the lamp already off (an agent restart in the dark): that counts as a lamp-off.
            if (svc.lamp.off) lampOff()
            while (true) {
                // The tick only re-decides on the cached manifest (a release growing old enough during a long dark
                // spell, the question at the wall without root); the network is used only after a lamp-off.
                val wentOff = try { lampWentOff.poll(TICK_MS, TimeUnit.MILLISECONDS) != null } catch (e: InterruptedException) { return@Thread }
                try {
                    if (wentOff && idle()) fetch()
                    step()
                } catch (e: Exception) {
                    AgentLog.add("update: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }, "updater").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun prefix(): String = Sys.getprop("debug.polyorama.update_prefix").trim().takeIf { it.matches(Regex("^updates[a-z0-9-]*$")) } ?: "updates"

    /** Fetches the manifest; keeps the cached one when the network or the file fails. */
    fun fetch(): Boolean = try {
        val text = get("$BASE/${prefix()}/latest.json?t=${System.currentTimeMillis() / 60_000}", 64 * 1024).toString(Charsets.UTF_8)
        val m = UpdateManifest.parse(text)
        dir.mkdirs()
        File(dir, "latest.json.part").apply { writeText(text) }.renameTo(File(dir, "latest.json"))
        manifest = m; checkedAtMs = System.currentTimeMillis(); error = null
        true
    } catch (e: Exception) {
        error = e.message ?: e.javaClass.simpleName
        checkedAtMs = System.currentTimeMillis()
        AgentLog.add("update: manifest not fetched: $error")
        false
    }

    // ---- The unit as the plan sees it -----------------------------------------------------------

    private fun code(pkg: String): Int? = try { pm.getPackageInfo(pkg, 0).longVersionCode.toInt() } catch (_: PackageManager.NameNotFoundException) { null }

    private fun installed(): Map<String, Int> = APPS.mapNotNull { (app, pkg) -> code(pkg(app, pkg))?.let { app to it } }.toMap()

    private fun pkg(app: String, fallback: String) = if (app == "agent") svc.packageName else fallback

    fun channel(): UpdateChannel = UpdateChannel.of(svc.settings.effective("updates"))

    private fun channelSetByHand(): Boolean = svc.store.doc.get(Keys.set("updates")) != null

    private fun fromPlay(): Boolean = try {
        pm.getInstallSourceInfo(svc.packageName).installingPackageName == "com.android.vending"
    } catch (_: Exception) { false }

    private fun debugBuild(): Boolean = io.github.bogdanr.polyorama.agent.Sys.devBuild(svc)

    /** Root through su (Magisk), checked once per agent start. */
    fun rooted(): Boolean = rootCache ?: run {
        val ok = try {
            val p = ProcessBuilder(io.github.bogdanr.polyorama.agent.Sys.SU, "-c", MagiskQuiet.prefix() + "id -u").redirectErrorStream(true).start()
            p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0 && p.inputStream.bufferedReader().readText().trim().endsWith("0")
        } catch (_: Exception) { false }
        rootCache = ok
        ok
    }

    /**
     * The lamp is off, and not because another wall plays a video or a lesson: that wall wakes this one when it ends,
     * and an agent restarting through the update would miss the word and stay dark.
     */
    fun idle(): Boolean = svc.lamp.off && !svc.lamp.videoDark

    private fun unit() = UpdatePlan.Unit(
        unitId = svc.store.unitId,
        sdk = android.os.Build.VERSION.SDK_INT,
        installed = installed(),
        rooted = rooted(),
        idle = idle(),
        debugBuild = debugBuild(),
        channelSetByHand = channelSetByHand(),
        fromPlay = fromPlay(),
        snoozedUntilMs = prefs.getLong("snoozed_until", 0),
        waitOverrideMs = Sys.getprop("debug.polyorama.update_wait_s").trim().toLongOrNull()?.takeIf { it >= 0 }?.times(1000),
    )

    // ---- The loop ------------------------------------------------------------------------------

    private fun step() {
        val d = UpdatePlan.decide(manifest, channel(), unit(), System.currentTimeMillis())
        decision = d
        if (d !is Decision.Go || busy != null) return
        // Downloads only in the dark too (also the one a wall without root will ask about), so the question is quick.
        if (!idle() && !downloaded(d.release, d.apps)) return
        val files = download(d.release, d.apps) ?: return
        if (!d.ask) {
            if (!idle()) { AgentLog.add("update: the lamp came on during the download: ${d.release.versionName} installs at the next lamp-off"); return }
            install(d.release, files, silent = true)
            return
        }
        // Ask only when someone is at the wall: the launcher in front, the remote used in the last minute.
        val now = SystemClock.elapsedRealtime()
        if (HomeActivity.current != null && now - svc.lamp.lastHumanMs < 60_000 && now - askedAtMs > ASK_EVERY_MS) {
            askedAtMs = now
            UpdateAskActivity.show(svc, d.release.versionName, d.release.notes(lang()))
        }
    }

    private fun lang(): String = svc.settings.effective("lang")?.takeIf { it == "en" || it == "ro" }
        ?: java.util.Locale.getDefault().language.takeIf { it == "ro" } ?: "en"

    /** The wall's answer to [UpdateAskActivity]. */
    fun answer(install: Boolean) {
        if (!install) {
            prefs.edit().putLong("snoozed_until", System.currentTimeMillis() + UpdatePlan.SNOOZE_MS).apply()
            AgentLog.add("update: later (asked again in 3 days)")
            return
        }
        Thread({ installNow(fromWall = true) }, "update-install").start()
    }

    /** POST /api/update/install and the wall's OK: the channel's newer release, now. */
    fun installNow(fromWall: Boolean = false): String {
        if (busy != null) return Json.of("error" to "busy: $busy")
        val m = manifest ?: return Json.of("error" to "no manifest")
        val ch = channel()
        val r = m.channels[ch.id] ?: return Json.of("error" to "nothing on ${ch.id}")
        val inst = installed()
        if (r.versionCode <= (inst["agent"] ?: 0)) return Json.of("result" to "up to date")
        if (r.hold) return Json.of("error" to "${r.versionName} is on hold")
        val apps = r.apps.keys.filter { a -> inst[a]?.let { it < r.versionCode } == true }.sortedBy { if (it == "agent") 1 else 0 }
        val files = download(r, apps) ?: return Json.of("error" to (error ?: "download failed"))
        val silent = rooted()
        install(r, files, silent)
        return Json.of("result" to if (silent) "installing" else "confirm at the wall", "version" to r.versionName, "from_wall" to fromWall)
    }

    // ---- Download + checks ---------------------------------------------------------------------

    /** Every one of [apps] already downloaded (by size; [download] checks the sha256). */
    private fun downloaded(r: UpdateManifest.Release, apps: List<String>): Boolean =
        apps.all { app -> r.apps[app]?.let { File(dir, "$app-${r.versionCode}.apk").length() == it.size } ?: true }

    /** The release's [apps] in `files/update/`, every one checked; null (and [error]) when one fails. */
    private fun download(r: UpdateManifest.Release, apps: List<String>): List<Pair<String, File>>? {
        dir.mkdirs()
        // Old downloads go (one release at a time).
        dir.listFiles()?.filter { it.name.endsWith(".apk") && !it.name.contains("-${r.versionCode}.") }?.forEach { it.delete() }
        val out = ArrayList<Pair<String, File>>()
        for (app in apps) {
            val a = r.apps[app] ?: continue
            val f = File(dir, "$app-${r.versionCode}.apk")
            if (!(f.length() == a.size && sha256(f) == a.sha256)) {
                busy = "downloading $app ${r.versionName}"
                try {
                    val part = File(dir, f.name + ".part")
                    fetchTo("$BASE/${a.path}", part)
                    if (part.length() != a.size) throw IllegalStateException("$app: ${part.length()} bytes, expected ${a.size}")
                    if (sha256(part) != a.sha256) throw IllegalStateException("$app: sha256 mismatch")
                    part.renameTo(f)
                    AgentLog.add("update: downloaded $app ${r.versionName} (${a.size / 1024} KB)")
                } catch (e: Exception) {
                    error = "download: ${e.message}"; AgentLog.add("update: $error"); busy = null
                    return null
                } finally { busy = null }
            }
            signerProblem(f)?.let { error = it; AgentLog.add("update: $it"); return null }
            out += app to f
        }
        return out
    }

    /** null when [apk] is signed like this app; else why not. */
    private fun signerProblem(apk: File): String? = try {
        val mine = pm.getPackageInfo(svc.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo.apkContentsSigners.map { it.toCharsString() }.toSet()
        val theirs = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        when {
            theirs == null -> "${apk.name}: not an APK"
            theirs != mine -> "${apk.name}: signed with another key (this wall runs a build signed differently: migrate it once, plan updates-v1)"
            else -> null
        }
    } catch (e: Exception) { "${apk.name}: ${e.message}" }

    // ---- Install -------------------------------------------------------------------------------

    private fun install(r: UpdateManifest.Release, files: List<Pair<String, File>>, silent: Boolean) {
        busy = "installing ${r.versionName}"
        AgentLog.add("update: installing ${r.versionName} (${files.joinToString { it.first }}) ${if (silent) "with root" else "through the system installer"}")
        try {
            for ((app, f) in files) {
                val last = app == "agent"
                if (silent) rootInstall(f, last) else askInstall(f, last)
            }
        } catch (e: Exception) {
            error = "install: ${e.message}"; AgentLog.add("update: $error")
        } finally { busy = null }
    }

    /** `pm install` as root. The agent's own install ends this process: it runs detached, the agent comes back by MY_PACKAGE_REPLACED. */
    private fun rootInstall(f: File, self: Boolean) {
        val text = rootInstall(svc, f, self, File(dir, "install.log"))
        AgentLog.add(if (self) "update: agent install started (this agent restarts)" else "update: ${f.name}: $text")
    }

    /** The system installer (asks at the wall). Waits for the probe's result before the agent's own. */
    private fun askInstall(f: File, self: Boolean) {
        val latch = CountDownLatch(1)
        InstallResult.onDone = { status -> if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) latch.countDown() }
        try {
            commitSession(svc, f)
            if (!self && !latch.await(5, TimeUnit.MINUTES)) throw IllegalStateException("${f.name}: no answer at the wall")
        } finally { if (!self) InstallResult.onDone = null }
    }

    // ---- API -----------------------------------------------------------------------------------

    class Out(val code: Int, val body: String)

    fun handle(m: String, p: String): Out = when {
        m == "GET" && p == "/api/update" -> Out(200, status())
        m == "POST" && p == "/api/update/check" -> { fetch(); step(); Out(200, status()) }
        m == "POST" && p == "/api/update/install" -> Out(200, installNow())
        else -> Out(404, Json.of("error" to "not found"))
    }

    fun status(): String {
        val ch = channel()
        val r = manifest?.channels?.get(ch.id)
        val d = decision
        val info = pm.getPackageInfo(svc.packageName, 0)
        return Json.write(Json.obj(
            "installed" to info.versionName, "installed_code" to info.longVersionCode,
            "apps" to installed(),
            "channel" to ch.id, "channel_set" to channelSetByHand(), "prefix" to prefix(),
            "available" to r?.versionName, "available_code" to r?.versionCode,
            "published_ms" to r?.publishedMs, "hold" to r?.hold,
            "notes" to r?.notes(lang()),
            "state" to when (d) { is Decision.None -> "none"; is Decision.Wait -> "wait"; is Decision.Go -> if (d.ask) "ask" else "install" },
            "why" to when (d) { is Decision.None -> d.why; is Decision.Wait -> d.why; is Decision.Go -> null },
            "until_ms" to (d as? Decision.Wait)?.untilMs?.takeIf { it > 0 },
            "rooted" to rootCache, "idle" to idle(), "from_play" to fromPlay(), "debug_build" to debugBuild(),
            "busy" to busy, "checked_ms" to checkedAtMs.takeIf { it > 0 }, "error" to error,
            "snoozed_until_ms" to prefs.getLong("snoozed_until", 0).takeIf { it > System.currentTimeMillis() },
        )) + "\n"
    }

    companion object {
        const val BASE = "https://polyorama.vpn.cafe"
        val APPS = listOf("agent" to "io.github.bogdanr.polyorama.agent", "probe" to "io.github.bogdanr.polyorama.probe")
        const val TICK_MS = 5 * 60_000L
        const val ASK_EVERY_MS = 30 * 60_000L

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "polyorama-updater")
        }

        fun get(url: String, max: Int): ByteArray {
            val c = open(url)
            try {
                if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                return c.inputStream.use { readUpTo(it, max + 1) }.also { if (it.size > max) throw IllegalStateException("too big") }
            } finally { c.disconnect() }
        }

        /**
         * At most [n] bytes of [i]. Not `InputStream.readNBytes`: that is Android 13+, and the HY300s run
         * Android 11 (NoSuchMethodError on every update check there; found 2026-12-11 by the brain bench).
         */
        fun readUpTo(i: java.io.InputStream, n: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(minOf(n, 1 shl 16))
            val buf = ByteArray(1 shl 13)
            var left = n
            while (left > 0) {
                val r = i.read(buf, 0, minOf(buf.size, left))
                if (r < 0) break
                out.write(buf, 0, r); left -= r
            }
            return out.toByteArray()
        }

        fun fetchTo(url: String, out: File) {
            val c = open(url)
            try {
                if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                c.inputStream.use { i -> out.outputStream().use { i.copyTo(it, 1 shl 16) } }
            } finally { c.disconnect() }
        }

        /**
         * `pm install -r` of [apk] as root, no question at the wall. With [self] (the agent's own APK) it runs
         * detached, because the install ends this process; its output goes to [log]. Else it waits and
         * returns pm's output, throwing when pm fails.
         */
        fun rootInstall(ctx: Context, apk: File, self: Boolean, log: File): String {
            // A copy root's pm can read whatever the app dir's SELinux label says.
            val tmp = "/data/local/tmp/polyorama-${apk.name}"
            val cmd = "cp '${apk.path}' $tmp && chmod 644 $tmp && pm install -r -i ${ctx.packageName} $tmp; s=\$?; rm -f $tmp; exit \$s"
            if (self) {
                ProcessBuilder(io.github.bogdanr.polyorama.agent.Sys.SU, "-c", MagiskQuiet.prefix() + "setsid sh -c \"$cmd\" > ${log.path} 2>&1 < /dev/null &").start().waitFor(10, TimeUnit.SECONDS)
                return "started"
            }
            val p = ProcessBuilder(io.github.bogdanr.polyorama.agent.Sys.SU, "-c", MagiskQuiet.prefix() + cmd).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText().trim()
            if (!p.waitFor(180, TimeUnit.SECONDS) || p.exitValue() != 0) throw IllegalStateException("pm install ${apk.name}: $text")
            return text
        }

        /**
         * Hands [apk] to the system installer; the result (and the confirmation at the wall) goes through
         * [InstallResult]. Our older sessions still waiting for a confirmation are abandoned first: each one
         * keeps its own question for the wall, and repeated installs stacked them (p2, 2026-11-07).
         */
        fun commitSession(ctx: Context, apk: File) {
            val pi = ctx.packageManager.packageInstaller
            for (old in pi.mySessions) {
                try { pi.abandonSession(old.sessionId); AgentLog.add("install: abandoned the waiting session ${old.sessionId}") } catch (_: Exception) {}
            }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                s.openWrite("base.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) } }
                val done = Intent(ctx, InstallResult::class.java).setPackage(ctx.packageName)
                // FLAG_MUTABLE: the platform fills EXTRA_STATUS / EXTRA_INTENT in (Dev.install, 2026-10-20).
                s.commit(PendingIntent.getBroadcast(ctx, id, done, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
            }
        }
    }
}
