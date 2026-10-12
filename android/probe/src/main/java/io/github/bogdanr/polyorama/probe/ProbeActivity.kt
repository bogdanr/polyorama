package io.github.bogdanr.polyorama.probe

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/**
 * One screen, usable with the remote. Deliberately has no lamp buttons: lamp tests are only
 * reachable over HTTP, so a stray remote press can't trigger them.
 */
class ProbeActivity : Activity() {
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // As HOME, this runs long before BOOT_COMPLETED reaches us: a second, faster autostart.
        Probes.log("activity created at ${android.os.SystemClock.elapsedRealtime()} ms since boot (${intent.categories})")
        ProbeService.start(this)

        output = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Refresh") { refresh() })
            addView(button("Activate device admin") { activateAdmin() })
            addView(button("Test setprop (safe)") { runInBackground { Probes.setpropTest(this@ProbeActivity) } })
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
            addView(buttons)
            addView(ScrollView(this@ProbeActivity).apply { addView(output) })
        }
        setContentView(root)
        buttons.getChildAt(0).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun refresh() = runInBackground { Probes.report(this) }

    /** Reports sample the fan for up to ~2 s, so never run them on the UI thread. */
    private fun runInBackground(work: () -> String) {
        output.text = "working..."
        thread {
            val text = work()
            runOnUiThread { output.text = text }
        }
    }

    private fun activateAdmin() {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(this))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Lets the HY300 app put the projector into standby (lock screen).",
            )
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // A finding in itself: this TV build may not ship the device admin dialog.
            Probes.log("ACTION_ADD_DEVICE_ADMIN not available: ${e.message}")
            refresh()
        }
    }
}
