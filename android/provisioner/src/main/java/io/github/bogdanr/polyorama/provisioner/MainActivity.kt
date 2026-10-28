package io.github.bogdanr.polyorama.provisioner

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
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
 * Binaries (magiskboot, busybox, magiskinit, bcab, crc32) and the Magisk
 * payload are staged into assets/ by build.gradle.kts from the host toolchain;
 * they are not in git.
 *
 * Headless (bin/hy300-provision, 2026-10-28): an intent with `action=survey|apply`
 * starts the run without a tap and finishes when it is over. The result is left in
 * files/provision/status.txt (`running <mode>` -> `ok <mode>` / `fail <rc>` /
 * `needs-confirm`) so the host can poll it over `run-as`.
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var survey: Button
    private lateinit var prepare: Button
    private var headless = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }

        status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            text = getString(R.string.idle)
        }
        root.addView(status, lp())

        survey = Button(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            text = getString(R.string.survey)
            setOnClickListener { start(mode = "survey") }
        }
        root.addView(survey, lp())

        prepare = Button(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            text = getString(R.string.prepare)
            setOnClickListener { start(mode = "apply") }
        }
        root.addView(prepare, lp())

        log = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(log) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        handleIntent(intent)
    }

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
        val action = intent?.getStringExtra(EXTRA_ACTION) ?: return
        if (action != "survey" && action != "apply") return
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

    private fun lp() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(16) }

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

    private fun setStatus(text: String) {
        ui.post { status.text = text }
    }

    private fun setBusy(busy: Boolean) {
        ui.post {
            survey.isEnabled = !busy
            prepare.isEnabled = !busy
        }
    }

    private fun start(mode: String, confirmRunningSlot: Boolean = false) {
        setBusy(true)
        log.text = ""
        setStatus(getString(if (mode == "survey") R.string.surveying else R.string.running))
        writeStatus("running $mode")

        pool.execute {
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

                val pb = ProcessBuilder(cmd)
                    .directory(dir)
                    .redirectErrorStream(true)
                pb.environment()["PATH"] =
                    "${assetsDir.absolutePath}/bin:/system/bin:/system/xbin:/sbin"
                pb.environment()["HOME"] = dir.absolutePath
                pb.environment()["TMPDIR"] = dir.absolutePath

                val proc = pb.start()
                proc.inputStream.bufferedReader().forEachLine { append(it) }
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
                setStatus(
                    when {
                        rc != 0 -> getString(R.string.failed, rc)
                        mode == "survey" -> getString(R.string.survey_done)
                        else -> getString(R.string.done_power_cycle)
                    }
                )
                if (headless) ui.post { finish() }
            } catch (e: Exception) {
                append("error: ${e.javaClass.simpleName}: ${e.message}")
                writeStatus("fail -1")
                setStatus(getString(R.string.failed, -1))
                if (headless) ui.post { finish() }
            } finally {
                setBusy(false)
            }
        }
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
        pool.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val EXTRA_CONFIRM = "confirm_running_slot"
    }
}
