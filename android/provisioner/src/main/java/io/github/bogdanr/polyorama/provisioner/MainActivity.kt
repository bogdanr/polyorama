package io.github.bogdanr.polyorama.provisioner

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * One screen, two buttons: survey this projector, or prepare it.
 *
 * Everything happens in assets/provision.sh, run as this app's uid. The script
 * detects the model, dumps the inactive boot slot, patches it with Magisk,
 * flashes it, switches the slot and asks for a power cycle. No adb, no root
 * needed to start: the units ship SELinux permissive and this uid can open
 * /dev/block/mmcblk0 for write.
 *
 * Magisk (magiskboot, busybox, magiskinit, the payload) is the official release, fetched and
 * checked by build.gradle.kts, which also builds our helpers (bcab, crc32, rawio) from helpers/.
 *
 * Headless, debug builds only (bin/hy300-provision, 2026-10-28): an intent with `action=survey|check|apply`
 * starts the run without a tap and finishes when it is over. `check` does everything up to the
 * flash (dump, patch, verify, recovery set) and writes nothing to the eMMC. The result is left in
 * files/provision/status.txt (`running <mode>` -> `ok <mode>` / `fail <rc>` /
 * `needs-confirm`) so the host can poll it over `run-as`.
 *
 * In-place route (HY350 Max, 2026-11-11): when the unit's spare slot is blank the script patches
 * the running slot, after the confirmation dialog. It then also writes a USB recovery set; a
 * mounted USB stick gets a copy in this app's folder on it (Android/data/<pkg>/files).
 *
 * Polyorama install (owner, 2026-11-05): Prepare first installs the agent bundled in
 * assets/polyorama/agent.apk (unless the same or a newer one is already there), through the
 * system installer: one confirmation tap, plus the "allow this source" page the first time. Only
 * then does it root. When the root run succeeds it opens Polyorama once, so the agent leaves the
 * stopped state, makes itself HOME and comes back by itself after the power cycle. Headless runs
 * skip the install: the host installs over adb.
 *
 * First boot (2026-11-12): check/apply also stage assets/firstboot (Magisk's /data/adb/magisk
 * set, the Polyorama splash, the probe) in device-protected storage. The boot helper in the
 * patched ramdisk finishes from there as root on the first rooted boot: Magisk modules work,
 * the splash shows at once, Polyorama is HOME before the vendor launcher opens, the probe is
 * installed. Re-running apply on a rooted unit refreshes an older boot helper in place.
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var survey: TextView
    private lateinit var prepare: TextView
    private var headless = false
    private var installReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The Polyorama look (mirrors agent launcher Design: a pure black wall, light type, one
        // accent, crisp outlines, no soft chrome). This module can't see Design, so the tokens are
        // restated here.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BLACK)
            setPadding(dp(48), dp(40), dp(48), dp(40))
        }

        root.addView(TextView(this).apply {
            text = "Polyorama"
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
        }, lp(dp(2)))

        root.addView(TextView(this).apply {
            text = getString(R.string.subtitle)
            setTextColor(DIM)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            letterSpacing = 0.18f
        }, lp(dp(28)))

        status = TextView(this).apply {
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setLineSpacing(dp(4).toFloat(), 1f)
            text = getString(R.string.idle)
        }
        root.addView(status, lp(dp(28)))

        // One button does the whole job: install Polyorama, root, replace the launcher, start it.
        prepare = accentButton(getString(R.string.set_up), ACCENT, big = true) { prepare() }
        root.addView(prepare, lp(dp(16)))

        // Secondary: read-only inspection, quiet until needed.
        survey = accentButton(getString(R.string.survey), DIM, big = false) { start(mode = "survey") }
        root.addView(survey, lp(dp(28)))

        // The log must NOT take D-pad focus, or the remote gets stuck scrolling it instead of
        // reaching the buttons (that was the "unresponsive" feel). Read-only, not selectable.
        log = TextView(this).apply {
            setTextColor(DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            isFocusable = false
            isFocusableInTouchMode = false
        }
        val scroll = ScrollView(this).apply {
            isFocusable = false
            addView(log)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        // The remote lands on the main action, with a visible highlight.
        prepare.requestFocus()
        handleIntent(intent)
    }

    /**
     * A crisp outlined button in Polyorama's style. Transparent at rest; the focused control (what
     * the remote is on) lights up with an accent fill and a brighter edge, like a focused launcher
     * card, so D-pad navigation is always visible. Pressed is brighter still.
     */
    private fun accentButton(label: String, color: Int, big: Boolean, onClick: () -> Unit): TextView {
        val radius = dp(14).toFloat()
        fun rect(fill: Int, strokeColor: Int, strokeW: Int) = GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill)
            setStroke(strokeW, strokeColor)
        }
        val bg = StateListDrawable().apply {
            // Order matters: the first matching state wins.
            addState(intArrayOf(android.R.attr.state_pressed), rect(withAlpha(color, 0.32f), color, dp(3)))
            addState(intArrayOf(android.R.attr.state_focused), rect(withAlpha(color, 0.20f), color, dp(3)))
            addState(intArrayOf(-android.R.attr.state_enabled), rect(Color.TRANSPARENT, withAlpha(color, 0.30f), dp(2)))
            addState(intArrayOf(), rect(Color.TRANSPARENT, withAlpha(color, 0.60f), dp(2)))
        }
        return TextView(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.CENTER
            setTextColor(color)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (big) 22f else 16f)
            val padV = if (big) dp(20) else dp(14)
            setPadding(dp(24), padV, dp(24), padV)
            background = bg
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = false
            // D-pad OK / ENTER both fire the click on a focusable+clickable view by default.
            setOnClickListener { onClick() }
        }
    }

    private fun withAlpha(c: Int, a: Float): Int =
        Color.argb((255 * a).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /**
     * `am start -n <pkg>/.MainActivity --es action apply --ez confirm_running_slot true`
     * runs with no tap at all. Used by bin/hy300-provision.
     */
    private fun handleIntent(intent: Intent?) {
        // Test builds only: in a published one any app on the projector could root it without asking.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val action = intent?.getStringExtra(EXTRA_ACTION) ?: return
        if (action != "survey" && action != "check" && action != "apply") return
        headless = true
        start(action, intent.getBooleanExtra(EXTRA_CONFIRM, false))
    }

    /** Read by the host over `run-as`: `running <mode>`, then `ok <mode>` / `fail <rc>`. */
    private fun writeStatus(text: String) {
        runCatching {
            val dir = File(filesDir, "provision").apply { mkdirs() }
            File(dir, "status.txt").writeText(text + "\n")
        }
    }

    private fun lp(margin: Int = dp(16)) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = margin }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun append(line: String) {
        ui.post {
            log.append(line + "\n")
            (log.parent as? ScrollView)?.post {
                (log.parent as? ScrollView)?.fullScroll(ScrollView.FOCUS_DOWN)
            }
        }
    }

    private fun setStatus(text: String, color: Int = TEXT) {
        ui.post {
            status.text = text
            status.setTextColor(color)
        }
    }

    private fun setBusy(busy: Boolean) {
        ui.post {
            survey.isEnabled = !busy
            prepare.isEnabled = !busy
            // Re-seat the remote on a live button when work ends; a disabled button can't hold focus.
            if (!busy && currentFocus == null) prepare.requestFocus()
        }
    }

    private fun start(mode: String, confirmRunningSlot: Boolean = false) {
        setBusy(true)
        log.text = ""
        setStatus(getString(if (mode == "survey") R.string.surveying else R.string.running))
        writeStatus("running $mode")

        pool.execute {
            append("polyorama: " + polyoramaState())
            val dir = File(filesDir, "provision").apply { mkdirs() }
            val assetsDir = File(dir, "assets")
            val outDir = File(dir, "out-$mode")
            val script = File(dir, "provision.sh")

            try {
                // Everything the script needs, unpacked next to it.
                assetsDir.deleteRecursively()
                outDir.deleteRecursively()
                copyAssetDir("bin", File(assetsDir, "bin"))
                copyAssetDir("magisk", File(assetsDir, "magisk"))
                copyAssetDir("profiles", File(assetsDir, "profiles"))
                copyAssetDir("boot", File(assetsDir, "boot"))
                assets.open("provision.sh").use { input ->
                    script.outputStream().use { input.copyTo(it) }
                }
                script.setExecutable(true, true)

                val cmd = mutableListOf(
                    "/system/bin/sh", script.absolutePath,
                    "--assets", assetsDir.absolutePath,
                    "--mode", mode,
                    "--out", outDir.absolutePath
                )
                // Patching the running slot has no fallback image on the unit.
                if (confirmRunningSlot) cmd += "--confirm-running-slot"
                // Removable volumes (a USB stick): the script copies the recovery set there.
                for (d in removableDirs()) cmd += listOf("--export", d.absolutePath)
                // What the boot helper finishes as root on the first rooted boot.
                if (mode != "survey") stageFirstBoot()?.let { cmd += listOf("--stage", it.absolutePath) }

                val pb = ProcessBuilder(cmd)
                    .directory(dir)
                    .redirectErrorStream(true)
                pb.environment()["PATH"] =
                    "${assetsDir.absolutePath}/bin:/system/bin:/system/xbin:/sbin"
                pb.environment()["HOME"] = dir.absolutePath
                pb.environment()["TMPDIR"] = dir.absolutePath

                val proc = pb.start()
                proc.inputStream.bufferedReader().forEachLine {
                    append(it)
                    // Mirror to logcat so a unit with no adb / no running agent can be diagnosed
                    // remotely (the probe reads logcat). Captures the script AND the helper tools'
                    // stderr, since the stream is the merged output.
                    android.util.Log.i("POLYPROV", it)
                }
                val rc = proc.waitFor()

                // The script refuses to patch the running slot without an explicit
                // go-ahead (exit 5). Ask, then re-run with the flag.
                if (rc == 5 && !confirmRunningSlot) {
                    writeStatus("needs-confirm")
                    setStatus(getString(R.string.confirm_running_slot_title))
                    if (headless) {
                        append("refused: patching the running slot needs --confirm-running-slot")
                        ui.post { finish() }
                    } else {
                        askConfirmRunningSlot(mode)
                    }
                    return@execute
                }

                writeStatus(if (rc != 0) "fail $rc" else "ok $mode")
                if (rc != 0) {
                    setStatus(why(rc), ALERT)
                } else setStatus(
                    when {
                        mode == "survey" -> getString(R.string.survey_done)
                        mode == "check" -> getString(R.string.check_done)
                        installedAgentVersion() != null -> getString(R.string.done_open_polyorama)
                        else -> getString(R.string.done_power_cycle)
                    }
                )
                if (headless) ui.post { finish() }
                // A successful root run needs a cold power-cycle to boot the new slot. Show a big,
                // plain-language screen for that instead of a small status line (owner 2026-11-05).
                else if (rc == 0 && mode == "apply") ui.post { showPowerCycleScreen() }
            } catch (e: Exception) {
                append("error: ${e.javaClass.simpleName}: ${e.message}")
                writeStatus("fail -1")
                setStatus(getString(R.string.failed, -1), ALERT)
                if (headless) ui.post { finish() }
            } finally {
                setBusy(false)
            }
        }
    }

    /** provision.sh's exit codes, for people. 2 and 3 stop before anything is written. */
    private fun why(rc: Int) = when (rc) {
        2 -> getString(R.string.not_supported, android.os.Build.MODEL)
        3 -> getString(R.string.refused)
        else -> getString(R.string.failed, rc)
    }

    // ------------------------------------------------------------------ Polyorama install

    /** Prepare = install Polyorama if needed, then root. All the heavy work is off the UI thread. */
    private fun prepare() {
        setBusy(true)
        log.text = ""
        setStatus(getString(R.string.installing_polyorama))
        pool.execute {
            try {
                val bundled = bundledAgentVersion()
                val installed = installedAgentVersion()
                append("polyorama: " + polyoramaState())
                if (bundled == null || (installed != null && installed >= bundled)) {
                    // Already up to date (or nothing to install): go straight to root.
                    ui.post { start(mode = "apply") }
                } else {
                    installAgent()
                }
            } catch (e: Exception) {
                installFailed("${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /** Streams the bundled APK into a PackageInstaller session; the result comes to [onInstallResult]. */
    private fun installAgent() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = onInstallResult(i)
        }
        ui.post {
            unregisterInstallReceiver()
            installReceiver = receiver
            registerReceiver(receiver, IntentFilter(ACTION_INSTALL_RESULT))
        }
        val pi = packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(AGENT_PKG)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            assets.openFd(AGENT_ASSET).use { fd ->
                s.openWrite("base.apk", 0, fd.length).use { out ->
                    fd.createInputStream().use { it.copyTo(out) }
                    s.fsync(out)
                }
            }
            val done = Intent(ACTION_INSTALL_RESULT).setPackage(packageName)
            // FLAG_MUTABLE: the platform fills EXTRA_STATUS / EXTRA_INTENT into this intent
            // (same lesson as the agent's self-update, 2026-10-20).
            s.commit(
                PendingIntent.getBroadcast(
                    this, id, done,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                ).intentSender,
            )
        }
        append("polyorama: install session committed, waiting for the confirmation")
    }

    private fun onInstallResult(i: Intent) {
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) {
                    installFailed("pending user action but no confirmation intent")
                    return
                }
                setStatus(getString(R.string.confirm_polyorama))
                runCatching { startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { installFailed("cannot open the installer: ${it.message}") }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                unregisterInstallReceiver()
                append("polyorama: installed (version ${installedAgentVersion() ?: "?"})")
                start(mode = "apply")
            }
            else -> installFailed("status=$status $msg")
        }
    }

    private fun installFailed(why: String) {
        ui.post { unregisterInstallReceiver() }
        append("polyorama: install failed: $why")
        setStatus(getString(R.string.polyorama_failed), ALERT)
        setBusy(false)
    }

    private fun unregisterInstallReceiver() {
        installReceiver?.let { runCatching { unregisterReceiver(it) } }
        installReceiver = null
    }

    private fun installedAgentVersion(): Long? = try {
        packageManager.getPackageInfo(AGENT_PKG, 0).longVersionCode
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * versionCode of assets/polyorama/agent.apk, or null when this build carries none.
     * Cached: the first read extracts the 30 MB asset, later reads are free. Never on the UI thread.
     */
    @Volatile private var bundledVersion: Long? = null
    @Volatile private var bundledVersionRead = false
    private fun bundledAgentVersion(): Long? {
        if (bundledVersionRead) return bundledVersion
        bundledVersion = try {
            val f = File(cacheDir, "agent-version-probe.apk")
            assets.open(AGENT_ASSET).use { input -> f.outputStream().use { input.copyTo(it) } }
            val v = packageManager.getPackageArchiveInfo(f.absolutePath, 0)?.longVersionCode
            f.delete()
            v
        } catch (e: Exception) {
            null
        }
        bundledVersionRead = true
        return bundledVersion
    }

    private fun polyoramaState(): String {
        val installed = installedAgentVersion()
        val bundled = bundledAgentVersion()
        return "installed=${installed ?: "no"} bundled=${bundled ?: "none"}"
    }

    /** Opens the agent once: it leaves the stopped state and sets itself as HOME. */
    private fun openPolyorama() {
        val i = packageManager.getLaunchIntentForPackage(AGENT_PKG)
            ?: Intent(Intent.ACTION_MAIN).setClassName(AGENT_PKG, "$AGENT_PKG.HomeActivity")
        runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { append("polyorama: cannot open it: ${it.message}") }
    }

    /**
     * Full-screen, non-technical "unplug and plug back in" instruction, shown after a successful
     * root run. Big light text on black (Polyorama look), three numbered steps. The whole screen is
     * the message so a non-technical person can't miss it.
     */
    private fun showPowerCycleScreen() {
        val scroll = ScrollView(this).apply { setBackgroundColor(BLACK) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(56), dp(48), dp(56), dp(48))
            minimumHeight = resources.displayMetrics.heightPixels
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.pc_title)
            setTextColor(ACCENT)
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 52f)
            gravity = Gravity.CENTER
        }, lp(dp(12)))

        root.addView(TextView(this).apply {
            text = getString(R.string.pc_intro)
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            gravity = Gravity.CENTER
        }, lp(dp(36)))

        for ((n, s) in listOf(
            1 to R.string.pc_step1, 2 to R.string.pc_step2, 3 to R.string.pc_step3,
        )) root.addView(powerStep(n, getString(s)), lp(dp(20)))

        root.addView(TextView(this).apply {
            text = getString(R.string.pc_footer)
            setTextColor(DIM)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(6).toFloat(), 1f)
        }, lp(0).apply { topMargin = dp(36) })

        scroll.addView(root)
        setContentView(scroll)
    }

    /** One numbered step: a large accent number in a ring, then the instruction. */
    private fun powerStep(n: Int, text: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val badge = TextView(this@MainActivity).apply {
            this.text = n.toString()
            setTextColor(ACCENT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            gravity = Gravity.CENTER
            val d = dp(64)
            minWidth = d
            minHeight = d
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(withAlpha(ACCENT, 0.14f))
                setStroke(dp(2), ACCENT)
            }
        }
        addView(badge, LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(28) })
        addView(TextView(this@MainActivity).apply {
            this.text = text
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
        })
    }

    private fun askConfirmRunningSlot(mode: String) {
        ui.post {
            AlertDialog.Builder(this)
                .setTitle(R.string.confirm_running_slot_title)
                .setMessage(R.string.confirm_running_slot_body)
                .setPositiveButton(R.string.confirm_running_slot_ok) { _, _ ->
                    start(mode, confirmRunningSlot = true)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /**
     * assets/firstboot (Magisk's /data/adb/magisk set, the splash, the probe) copied to this app's
     * device-protected storage, where root can read it at post-fs-data, before any user unlock.
     * The boot helper in the patched ramdisk takes it from there (see polyorama_boot.sh).
     * Kept after the run: the helper reads it on the first boot, and again if a step failed.
     */
    private fun stageFirstBoot(): File? = runCatching {
        if (assets.list("firstboot").isNullOrEmpty()) return null
        val dir = File(createDeviceProtectedStorageContext().filesDir, "firstboot")
        dir.deleteRecursively()
        copyAssetDir("firstboot", dir)
        // Root reads it anyway; world-readable keeps a plain `ls` from adb shell useful.
        dir.walkTopDown().forEach { it.setReadable(true, false); if (it.isDirectory) it.setExecutable(true, false) }
        var d: File? = dir
        while (d != null && d.name != "user_de") { d.setExecutable(true, false); d = d.parentFile }
        append("first-boot stage: ${dir.absolutePath}")
        dir
    }.getOrElse { append("first-boot stage failed: ${it.javaClass.simpleName}: ${it.message}"); null }

    /** This app's own folder on every mounted removable volume (index 0 is internal storage). */
    private fun removableDirs(): List<File> = runCatching {
        getExternalFilesDirs(null).drop(1).filterNotNull().filter {
            android.os.Environment.getExternalStorageState(it) == android.os.Environment.MEDIA_MOUNTED
        }
    }.getOrDefault(emptyList())

    // Copy an assets subtree (everything under assets/bin) into a real directory.
    private fun copyAssetDir(assetPath: String, target: File) {
        val children = assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            // It is a file.
            target.parentFile?.mkdirs()
            assets.open(assetPath).use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            target.setExecutable(true, true)
            return
        }
        target.mkdirs()
        for (child in children) {
            copyAssetDir("$assetPath/$child", File(target, child))
        }
    }

    override fun onDestroy() {
        unregisterInstallReceiver()
        pool.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val EXTRA_CONFIRM = "confirm_running_slot"
        const val AGENT_PKG = "io.github.bogdanr.polyorama.agent"
        const val AGENT_ASSET = "polyorama/agent.apk"
        const val ACTION_INSTALL_RESULT = "io.github.bogdanr.polyorama.provisioner.INSTALL_RESULT"
        const val OPEN_DELAY_MS = 6000L

        // Polyorama palette, mirrored from agent launcher Design (black wall, light type, cyan accent).
        const val BLACK = Color.BLACK
        val TEXT = Color.rgb(0xD9, 0xD9, 0xD9)
        val DIM = Color.rgb(0x6E, 0x6E, 0x6E)
        val ACCENT = Color.rgb(0x3F, 0xD8, 0xE8)
        val ALERT = Color.rgb(0xFF, 0x5A, 0x4A)
    }
}
