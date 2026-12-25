package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * No vendor bloat and no factory backdoors on a rooted wall, re-checked at every agent start (owner
 * 2026-11-16: "It's very important they don't run bloat or malware"; "make it automatic"). Before,
 * only the provisioner's first boot debloated, so walls rooted another way (p1-p3 cloned, p4/p5
 * never provisioned) kept the vendor app store, its updaters and their update prompts.
 *
 *  1. Root notices off ([RootQuiet]) first, so the su calls below stay silent.
 *  2. Debloat: the provisioner's profile for this family (`assets/profiles/`, matched like
 *     provision.sh: ro.hardware, sdk, device-tree compatible, a model-specific profile first). Every
 *     package of its disable, uninstall and post.disable lists that is enabled is turned off with
 *     `pm disable-user` (reversible: `pm enable`). A package the owner wants back stays on when it
 *     is in the unit's keep list (`POST /api/hardening?keep=a,b`).
 *     The profile's uninstall list also leaves the data partition ([uninstall]).
 *  3. Backdoors (spike survey-2026-11-15-p8-hy350): a Magisk module `polyorama-hardening` puts idle
 *     stand-ins over the factory `dbgserver` (a root TV-DSP debug server listening on the LAN, with
 *     system()) and `qw` (a su daemon, local only, that gives root to every system-uid vendor app),
 *     and blocks the vendor telemetry, remote-management and app-install hosts in /etc/hosts. Both
 *     services are stopped at once (`ctl.stop`), the module keeps them off from the next boot on.
 *     The H713 runs without `qw` since 2026-11-15. On the H726 nothing in the firmware calls it
 *     (every app, library and program searched, stopped on p2, 2026-12-25).
 *  4. Firewall ([firewall]): on the H726 the same TV-DSP console is inside `tvserver`, a telnet on
 *     TCP 1234 without a login. tvserver drives the picture and cannot go, so the port is closed to
 *     everything but the projector itself; so is the audio HAL's tuning port 14035.
 *
 * Root only: without root the agent cannot disable packages; `hy300-install` does it over adb.
 */
object Hardening {
    private const val MODULE = "/data/adb/modules/polyorama-hardening"
    private const val KEEP = "debloat_keep.txt"
    private const val BEGIN = "# Polyorama hardening begin"
    private const val END = "# Polyorama hardening end"
    /** Vendor telemetry, remote management, app install, ad and casting-licence hosts (p8 and HY300 Pro+ surveys). */
    private val HOSTS = listOf(
        "hmma.baidu.com", "dxp.baidu.com", "mtjsocket.baidu.com", "store-api.aodintech.com",
        "event-api.aodintech.com", "pb-api.aodintech.com", "api.ipdatacloud.com",
        "ota.triplesai.com", "otaapi.triplesai.com", "api.bigbigcloud.cn", "ws.bigbigcloud.cn",
        "server.mphotool.com", "server2.mphotool.com", "develop.waxrain.com", "stat.visionular.com", "stat.visionular.cn",
        "cdn-store.aodintech.com", "ota-api.aodintech.com", "euads-o.api.leiniao.com", "log.saas.zeasn.tv",
        // The malware some of these projectors ship with (com.hotack.silentsdk and what it downloads: proxy, ad fraud).
        // Public analyses: github.com/Kavan00/Android-Projector-C2-Malware, github.com/battleof3/magcubic-h726-cleanup.
        "api.pixelpioneerss.com", "sta.smartinnovate.net", "bur.thedynamicleap.com", "balancer.api.net2fast.com",
        "syslogcollector.com", "sd002.jaguar-distributor.syslogcollector.com", "o.fecebbbk.xyz", "www.sda-1.xyz",
        "shortx.srafx.com", "int.vaicore.site", "int.dewrain.life", "int.akisinn.info", "kkoip.com", "usmyip.kkoip.com",
    )
    private const val STANDIN = "#!/system/bin/sh\n# Polyorama hardening: factory %s disarmed (see module.prop)\nexec sleep 2147483647\n"

    @Volatile var profile = "not checked"; private set
    @Volatile var debloat = "not checked"; private set
    @Volatile var backdoors = "not checked"; private set
    @Volatile var uninstall = "not checked"; private set

    fun json(ctx: Context) = Json.obj("profile" to profile, "debloat" to debloat, "uninstall" to uninstall, "backdoors" to backdoors,
        "root_notices" to RootQuiet.state, "keep" to keep(ctx).toList())

    fun keep(ctx: Context): Set<String> =
        runCatching { File(ctx.filesDir, KEEP).readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() }.getOrDefault(emptySet())

    fun setKeep(ctx: Context, pkgs: List<String>) {
        File(ctx.filesDir, KEEP).writeText(pkgs.joinToString("\n") { it.trim() }.trim() + "\n")
    }

    /** Once per agent start, off the main thread. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        thread(name = "hardening", isDaemon = true) {
            RootQuiet.run(app)
            run(app)
        }
    }

    /** Also from `POST /api/hardening` (apply again now). */
    fun run(ctx: Context) {
        val su = Sys.SU.takeIf { File(it).exists() }
        if (su == null) { profile = "no root"; debloat = "no root (hy300-install debloats over adb)"; backdoors = "no root"; return }
        val prof = try { matchProfile(ctx, su) } catch (e: Exception) { null.also { profile = "failed: ${e.message}" } }
        if (prof != null) {
            profile = prof.first
            debloat = try { debloat(ctx, su, prof.second) } catch (e: Exception) { "failed: ${e.javaClass.simpleName}: ${e.message}" }
        } else if (!profile.startsWith("failed")) { profile = "no profile for this projector"; debloat = "skipped" }
        AgentLog.add("hardening: profile $profile, debloat $debloat")
        backdoors = try { backdoors(ctx, su) } catch (e: Exception) { "failed: ${e.javaClass.simpleName}: ${e.message}" }
        AgentLog.add("hardening: backdoors $backdoors")
    }

    // ---- profile

    private fun list(o: JSONObject?, key: String): List<String> {
        val a = o?.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.get(it) }.map { if (it is JSONObject) it.optString("package") else it.toString() }.filter { it.isNotEmpty() }
    }

    private fun matchProfile(ctx: Context, su: String): Pair<String, JSONObject>? {
        val hw = prop("ro.hardware")
        val sdk = Build.VERSION.SDK_INT.toString()
        val model = prop("ro.product.model")
        val compat = (runCatching { File("/proc/device-tree/compatible").readText() }.getOrNull()
            ?: sh(su, "cat /proc/device-tree/compatible").second).split('\u0000', ' ', '\n').filter { it.isNotEmpty() }.toSet()
        val all = ctx.assets.list("profiles").orEmpty().filter { it.endsWith(".json") }.sorted().map { name ->
            name.removeSuffix(".json") to JSONObject(ctx.assets.open("profiles/$name").bufferedReader().use { it.readText() })
        }
        fun matches(p: JSONObject): Boolean {
            val m = p.getJSONObject("match")
            if (hw !in list(m, "ro.hardware") || sdk !in list(m, "ro.build.version.sdk")) return false
            if (!compat.containsAll(list(m, "device_tree_compatible_contains"))) return false
            val models = list(m, "ro.product.model")
            return models.isEmpty() || model in models
        }
        // A profile that names models is more specific and wins (the H713 HY350 has the HY300's hardware + sdk).
        return all.filter { list(it.second.getJSONObject("match"), "ro.product.model").isNotEmpty() }.firstOrNull { matches(it.second) }
            ?: all.filter { list(it.second.getJSONObject("match"), "ro.product.model").isEmpty() }.firstOrNull { matches(it.second) }
    }

    // ---- debloat

    private fun debloat(ctx: Context, su: String, p: JSONObject): String {
        val never = list(p, "never_disable").toSet() + keep(ctx)
        val want = (list(p, "disable") + list(p, "uninstall") + list(p.optJSONObject("post"), "disable")).distinct().filter { it !in never }
        // One call: enabled packages, then every package installed for user 0 (the uninstall list's check).
        val (ok, out) = sh(su, "pm list packages -e; echo ---; pm list packages")
        if (!ok) return "failed: pm list: ${out.take(80)}"
        fun pkgs(s: String) = s.lineSequence().map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() }.toSet()
        val enabled = pkgs(out.substringBefore("---"))
        val installed = pkgs(out.substringAfter("---", ""))
        val todo = want.filter { it in enabled }
        val off = if (todo.isEmpty()) "ok (${want.size} off)" else {
            val script = todo.joinToString("; ") { "pm disable-user --user 0 $it >/dev/null 2>&1 && echo ok $it || echo fail $it" }
            val res = sh(su, script, timeoutS = 120).second.lines()
            val done = res.filter { it.startsWith("ok ") }.map { it.removePrefix("ok ") }
            val failed = res.filter { it.startsWith("fail ") }.map { it.removePrefix("fail ") }
            AgentLog.add("hardening: disabled ${done.joinToString(" ")}")
            if (failed.isEmpty()) "applied (${done.size} turned off)" else "applied (${done.size} off), failed: ${failed.joinToString(" ")}"
        }
        // Only what is still installed for user 0: nothing to run on an ordinary start.
        val gone = list(p, "uninstall").filter { it !in never }
        val left = gone.filter { it in installed }
        uninstall = if (left.isEmpty()) "ok (${gone.size} gone)"
            else try { uninstall(su, left) } catch (e: Exception) { "failed: ${e.javaClass.simpleName}: ${e.message}" }
        if (left.isNotEmpty()) AgentLog.add("hardening: uninstall $uninstall")
        return off
    }

    /**
     * The profile's uninstall list off the data partition too (owner 2026-12-09: "officesuite stuff and
     * screensaver update should be debloated / uninstalled automatically"). A vendor app lives on a
     * read-only partition, so what frees space is: its update in /data/app (`uninstall-system-updates`),
     * its data (`uninstall --user 0`) and its compiled code in /data/dalvik-cache, which no command
     * removes. Runs only for a listed app still installed for user 0. An app that came in /data/app
     * only is uninstalled. Reversible: `cmd package install-existing <pkg>` (measured on
     * p3, p4, p6, p8: OfficeSuite 42 MB, the screensaver update 33 MB).
     */
    private fun uninstall(su: String, pkgs: List<String>): String {
        if (pkgs.isEmpty()) return "nothing listed"
        val body = pkgs.joinToString("\n") { p ->
            """
            d=${'$'}(dumpsys package $p)
            sys=${'$'}(echo "${'$'}d" | grep -E '^ +codePath=/(system|product|vendor|system_ext)/' | head -1 | sed 's/.*codePath=//')
            if [ -z "${'$'}sys" ]; then pm uninstall $p >/dev/null 2>&1 && echo "removed $p"
            else
              echo "${'$'}d" | grep -q 'codePath=/data/app' && pm uninstall-system-updates $p >/dev/null 2>&1 && echo "update $p"
              pm uninstall --user 0 $p >/dev/null 2>&1 && echo "user $p"
              pre=${'$'}(echo "${'$'}{sys#/}" | sed 's#/#@#g')
              for f in /data/dalvik-cache/*/"${'$'}pre"@*; do [ -e "${'$'}f" ] && rm -f "${'$'}f" && echo "dex $p"; done
            fi
            """.trimIndent()
        }
        val before = freeKb(su)
        val res = sh(su, body, timeoutS = 180).second.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val freed = ((freeKb(su) ?: 0) - (before ?: 0)) / 1024
        val changed = res.map { it.substringAfter(' ') }.distinct()
        if (changed.isEmpty()) return "ok (${pkgs.size} listed, nothing left)"
        return "applied (${changed.joinToString(" ")}; ${if (freed > 0) "$freed MB freed" else "under 1 MB freed"})"
    }

    private fun freeKb(su: String): Long? = sh(su, "df /data | tail -1").second.trim().split(Regex("\\s+")).getOrNull(3)?.toLongOrNull()

    // ---- backdoors

    private fun backdoors(ctx: Context, su: String): String {
        if (!sh(su, "[ -d /data/adb/modules ]").first) return "no magisk modules dir"
        val files = linkedMapOf<String, String>()
        val stop = mutableListOf<String>()
        if (sh(su, "[ -f /vendor/bin/dbgserver ]").first) { files["system/vendor/bin/dbgserver"] = STANDIN.format("dbgserver"); stop += "dbgserver" }
        if (sh(su, "[ -f /system/bin/qw ]").first) { files["system/bin/qw"] = STANDIN.format("qw"); stop += "qw" }
        // The firmware's hosts (ours stripped if the module is already mounted over it) + the block list.
        val base = sh(su, "cat /system/etc/hosts").second.lines()
        val stock = base.takeWhile { it.trim() != BEGIN } + base.dropWhile { it.trim() != END }.drop(1)
        files["system/etc/hosts"] = (stock.filter { it.isNotBlank() } + listOf(BEGIN) + HOSTS.map { "0.0.0.0 $it" } + listOf(END)).joinToString("\n") + "\n"
        val prop = "id=polyorama-hardening\nname=Polyorama hardening\nversion=3\nversionCode=3\nauthor=Polyorama\n" +
            "description=Disarms the factory LAN debug server (dbgserver) and su daemon (qw), blocks vendor telemetry and remote-install hosts (written by Polyorama).\n"
        files["module.prop"] = prop
        val sig = md5(files.entries.joinToString("\u0000") { it.key + "\u0000" + it.value })
        val have = sh(su, "cat $MODULE/polyorama.sig 2>/dev/null").second.trim()
        val wrote = if (have != sig) {
            val dir = File(ctx.filesDir, "hardening-module").apply { deleteRecursively(); mkdirs() }
            files.forEach { (rel, body) -> File(dir, rel).apply { parentFile?.mkdirs(); writeText(body) } }
            File(dir, "polyorama.sig").writeText(sig + "\n")
            val exec = files.keys.filter { it.contains("/bin/") }.joinToString(" ") { "$MODULE/$it" }
            val script = "rm -rf $MODULE && mkdir -p $MODULE && cp -r ${dir.path}/. $MODULE/ && chown -R 0:0 $MODULE" +
                " && find $MODULE -type d -exec chmod 755 {} + && find $MODULE -type f -exec chmod 644 {} +" +
                (if (exec.isNotEmpty()) " && chmod 755 $exec" else "") + " && restorecon -R $MODULE 2>/dev/null; true"
            val (ok, out) = sh(su, script)
            dir.deleteRecursively()
            if (!ok) return "module not written: ${out.take(120)}"
            AgentLog.add("hardening: module written (${files.keys.joinToString(" ")})")
            true
        } else false
        // Mounted (a boot since the module was written): what runs is the idle stand-in. Otherwise
        // the factory binary still runs: stop it now, the module keeps it off from the next boot on.
        val mounted = !wrote && sh(su, "grep -q polyorama-hardening /proc/self/mountinfo").first
        val stopped = if (mounted) emptyList() else stop.filter { sh(su, "getprop init.svc.$it").second.trim() == "running" }
            .filter { sh(su, "setprop ctl.stop $it; sleep 1; [ \"\$(getprop init.svc.$it)\" != running ]").first }
        return buildString {
            append(if (mounted) "active" else if (wrote) "module written, active from the next boot" else "module in place, active from the next boot")
            if (stopped.isNotEmpty()) append("; stopped now: ${stopped.joinToString(" ")}")
            append("; ").append(firewall(su))
        }
    }

    /** Rules live until a reboot, so they are checked at every start. */
    private fun firewall(su: String): String {
        // One rule a port: the H713's iptables has no multiport match (p5, p8, 2026-12-25).
        val bad = listOf("iptables", "ip6tables").flatMap { t -> listOf(1234, 14035).map { t to it } }.filterNot { (t, port) ->
            val rule = "INPUT ! -i lo -p tcp --dport $port -j DROP"
            sh(su, "$t -w 5 -C $rule 2>/dev/null || $t -w 5 -I $rule").first
        }
        return if (bad.isEmpty()) "ports 1234 14035 closed" else "NOT closed: ${bad.joinToString(" ") { "${it.first}:${it.second}" }}"
    }

    // ---- helpers

    private fun prop(k: String) = runCatching {
        ProcessBuilder("getprop", k).start().inputStream.bufferedReader().readText().trim()
    }.getOrDefault("")

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun sh(su: String, script: String, timeoutS: Long = 30): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }

}
