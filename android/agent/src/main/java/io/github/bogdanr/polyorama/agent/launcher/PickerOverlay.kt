package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState

/**
 * The wall picker over an app (owner 2026-12-04: 'Pressing the up key should show the walls and
 * allow me to select the active projector'). Up held over YouTube or Plex on the active wall opens
 * the picker with the menu closed ([io.github.bogdanr.polyorama.core.remote.Nav.pickOver]); a wall
 * whose launcher is in front draws it itself, a wall with an app in front draws it here: the same
 * [IdleView] picker on a dark veil over the app, from the overlay right the volume already uses.
 * The menu's own picker shows here too on a wall whose app is in front.
 * Main thread only (a [Cluster.Listener]).
 */
object PickerOverlay {
    private var root: FrameLayout? = null
    private var idle: IdleView? = null
    private var failed = false

    fun watch(svc: AgentService) = svc.cluster.addListener { s, _ -> update(svc, s) }

    private fun update(svc: AgentService, s: UiState) {
        val v = runCatching { svc.cluster.view() }.getOrNull()
        // As the launcher decides (HomeActivity.renderInner): the menu's picker, or the one over an app.
        val menuOpen = s.menu && s.overlay in setOf(Overlay.MENU, Overlay.SCENE, Overlay.AMBIENT)
        val want = v != null && v.clustered && s.picker && (menuOpen || !s.menu) && HomeActivity.current == null
        if (!want) { root?.visibility = View.GONE; return }
        val r = root ?: attach(svc) ?: return
        val i = idle ?: return
        i.wall = svc.cluster.prefs.wall
        i.wallName = svc.cluster.prefs.name
        i.walls = v!!.live.size
        i.picker = true
        i.pickOverApp = !s.menu
        i.pickWalls = v.live
        i.pick = s.pick
        i.pickFrom = v.active
        i.invalidate()
        r.visibility = View.VISIBLE
    }

    private fun attach(ctx: Context): FrameLayout? {
        if (failed || !Settings.canDrawOverlays(ctx)) return null
        val app = ctx.applicationContext
        val i = IdleView(app)
        val r = FrameLayout(app).apply {
            setBackgroundColor(0xD8000000.toInt())
            addView(i, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            visibility = View.GONE
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Polyorama wall picker" }
        return try {
            app.getSystemService(WindowManager::class.java).addView(r, lp)
            root = r; idle = i
            r
        } catch (e: Exception) {
            failed = true
            AgentLog.add("picker: overlay refused (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }
}
