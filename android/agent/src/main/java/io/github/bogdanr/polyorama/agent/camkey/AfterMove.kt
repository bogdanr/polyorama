package io.github.bogdanr.polyorama.agent.camkey

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Dark
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * "After a move: focus and square" (`cam_after_move`, camera-aware CH7; owner 2026-12-10: "does it by itself",
 * off by default). One keystone system stays in charge: the tilt sensor squares the picture at once, as it
 * always did; once the projector rests at its new aim, the built-in camera adds what the sensor can't know,
 * sharp focus ([FocusRun]) and the sideways angle ([AutoAlignRun], kept as this wall's alignment). The vendor's
 * own camera keystone and autofocus stay off. Turned off, nothing here moves the lens (focus-v2 FX7).
 *
 * A move is the tilt sensor's pitch or roll changing by [MOVE_DEG] from where it last rested, then holding
 * within [REST_DEG] for [REST_MS]. The run waits until the launcher is in front with the lamp on (never over a
 * film or an app), at most [WAIT_MS]; a later move asks again.
 */
object AfterMove {
    const val KEY = "cam_after_move"
    private const val MOVE_DEG = 2.0
    private const val REST_DEG = 0.3
    private const val REST_MS = 10_000L
    private const val WAIT_MS = 30 * 60_000L

    private var ref: Pair<Double, Double>? = null
    private var last: Pair<Double, Double>? = null
    private var restSince = 0L
    @Volatile private var dueAt = 0L
    @Volatile private var running = false
    @Volatile var lastRun: Json.Obj? = null; private set

    fun on(svc: AgentService): Boolean = FocusRun.unavailable() == null &&
        svc.getSharedPreferences("agent", Context.MODE_PRIVATE).getString(KEY, null) == "true"

    /** Every keystone tick with the smoothed lens [tilt] (pitch, roll in degrees); cheap when nothing moved. */
    fun tick(svc: AgentService, tilt: Pair<Double, Double>?) {
        val t = tilt ?: return
        val now = SystemClock.elapsedRealtime()
        val r = ref ?: run { ref = t; return }
        if (maxOf(abs(t.first - r.first), abs(t.second - r.second)) >= MOVE_DEG) {
            val l = last
            if (l == null || maxOf(abs(t.first - l.first), abs(t.second - l.second)) > REST_DEG) { last = t; restSince = now; return }
            if (now - restSince < REST_MS) return
            // At rest at a new aim.
            ref = t; last = null
            if (on(svc)) {
                dueAt = now
                AgentLog.add("after a move: projector re-aimed (%.1f°, %.1f° -> %.1f°, %.1f°): focus and square when the launcher is in front".format(r.first, r.second, t.first, t.second))
            }
        } else last = null
        maybeRun(svc, now)
    }

    private fun maybeRun(svc: AgentService, now: Long) {
        if (dueAt == 0L || running) return
        if (now - dueAt > WAIT_MS) { dueAt = 0L; AgentLog.add("after a move: the launcher was never in front for 30 min, skipped"); return }
        if (!on(svc)) { dueAt = 0L; return }
        if (HomeActivity.current == null || Dark.on || !svc.lamp.lit || ProjectorCamera.measuring()) return
        dueAt = 0L
        running = true
        thread(name = "after-move", isDaemon = true) {
            try {
                val f = FocusRun.run(svc, "after-move")
                val a = AutoAlignRun.run(svc, true, "after-move")
                lastRun = Json.obj("at" to System.currentTimeMillis(), "focus" to f, "align" to a)
                AgentLog.add("after a move: focus ${err(f) ?: "ok"}, square ${err(a) ?: "ok"}")
            } catch (e: Exception) {
                AgentLog.add("after a move: ${e.javaClass.simpleName}: ${e.message}")
            } finally { running = false }
        }
    }

    private fun err(o: Json.Obj): String? = Regex("\"error\":\"([^\"]+)\"").find(Json.write(o))?.groupValues?.get(1)
}
