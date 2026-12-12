package io.github.bogdanr.polyorama.agent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.launcher.KeyLog
import kotlin.concurrent.thread

/**
 * The black screen in front while the lamp is off (lamp plan 2026-10-18). It stops whatever was
 * rendering behind it (the fan is off), and any key on it turns the lamp back on and closes it, so the
 * app that was in front (launcher, Plex, YouTube…) is back as it was. The key is used up: it doesn't
 * also move around the menu. Volume keys pass through.
 *
 * Its own task (`taskAffinity`), so closing it returns to the app below, not to the launcher.
 * Starting it from the service needs "display over other apps" (`hy300-install` grants it).
 */
class LampOffActivity : Activity() {
    companion object {
        @Volatile var current: LampOffActivity? = null
            private set

        fun show(ctx: Context) {
            try {
                ctx.startActivity(Intent(ctx, LampOffActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (e: Exception) {
                AgentLog.add("lamp: black screen not shown (${e.javaClass.simpleName}: ${e.message})")
            }
        }

        fun dismiss() {
            current?.let { a -> a.runOnUiThread { if (!a.isFinishing) a.finish() } }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(View(this).apply { setBackgroundColor(Color.BLACK); isFocusable = true })
        current = this
        // The lamp came back on before the screen opened (a fast key): nothing to cover.
        if (AgentService.instance?.lamp?.off == false) finish()
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE ->
                return super.dispatchKeyEvent(e)
        }
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            KeyLog.note(System.currentTimeMillis(), "lamp-off key ${e.keyCode}")
            val svc = AgentService.instance
            if (svc == null) finish() else thread(name = "lamp-key") { svc.lamp.screenKey(e.keyCode) }
        }
        return true
    }

    override fun onBackPressed() {}
}
