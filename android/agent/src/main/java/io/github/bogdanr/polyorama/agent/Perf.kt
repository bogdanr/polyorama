package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Timed events for the responsiveness work (snappy plan v1): how long a request, a key, a launcher
 * render, a scene start or a main-thread stall took, in this unit's uptime and in the room's shared
 * show time (so a press on one wall and the frame on another compare). `GET /api/perf` hands them to
 * the host bench (`hy300-perf`), which turns them into latencies, doubles/drops and wall skew.
 *
 * Cheap enough to stay on: a fixed ring, one small object per event, nothing on a hot path that
 * runs per frame except [frame] (two array writes).
 */
object Perf {
    class Ev(val seq: Long, val up: Long, val show: Long, val kind: String, val name: String, val ms: Double, val extra: Map<String, Any?>)

    private const val CAP = 4000
    private val ring = ArrayDeque<Ev>(CAP)
    private var seq = 0L

    fun showMs(): Long = AgentService.instance?.showMs() ?: System.currentTimeMillis()

    fun add(kind: String, name: String, ms: Double = 0.0, extra: Map<String, Any?> = emptyMap(), up: Long = SystemClock.uptimeMillis(), show: Long = showMs()) {
        synchronized(ring) {
            ring.addLast(Ev(++seq, up, show, kind, name, ms, extra))
            if (ring.size > CAP) ring.removeFirst()
        }
    }

    fun clear() = synchronized(ring) { ring.clear() }

    // ---- Keys: dispatch lag and the first frame after the screen changed --------------------------

    /** Uptime of the key whose screen change we wait to see drawn, or 0. */
    @Volatile var keyAt = 0L
    @Volatile var keyName = ""

    /** A key event handled on [screen]; [t0] = uptime when dispatch began. */
    fun key(screen: String, code: Int, action: Int, repeat: Int, eventTime: Long, t0: Long) {
        val now = SystemClock.uptimeMillis()
        val name = android.view.KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
        add("key", name, (now - t0).toDouble(), mapOf("screen" to screen, "action" to if (action == 0) "down" else "up",
            "repeat" to repeat, "lag_ms" to (t0 - eventTime), "event_up" to eventTime), up = now)
        if (action == 0 && repeat == 0) { keyAt = eventTime; keyName = name }
    }

    /** The launcher rendered (any cause); a pending key gets its key → frame time on the next vsync. */
    fun render(ms: Double) {
        add("render", "launcher", ms)
        val k = keyAt
        if (k == 0L) return
        keyAt = 0L
        val name = keyName
        try {
            android.view.Choreographer.getInstance().postFrameCallback {
                val now = SystemClock.uptimeMillis()
                add("key_frame", name, (now - k).toDouble(), up = now)
            }
        } catch (_: Exception) {
        }
    }

    // ---- Scene frames: one run at a time on the GL thread ----------------------------------------

    private var runId: String? = null
    private var runStartNs = 0L
    private var lastFrameNs = 0L
    private var gaps = FloatArray(4096)
    private var draws = FloatArray(4096)
    private var outs = FloatArray(4096)
    private var paces = FloatArray(4096)
    private var pres = FloatArray(4096)
    private var lastEndNs = 0L
    private var n = 0
    private var targetFps = 0

    /** Every scene frame: [startNs]/[endNs] of the draw, the frame rate it was paced at. */
    fun frame(id: String?, startNs: Long, endNs: Long, fps: Int, entryNs: Long = startNs, paceNs: Long = 0L, preNs: Long = 0L) {
        if (id != runId) { endRun(); runId = id; runStartNs = startNs; lastFrameNs = 0L; n = 0 }
        if (id == null) return
        targetFps = fps
        if (lastFrameNs != 0L && n < gaps.size) {
            gaps[n] = (startNs - lastFrameNs) / 1e6f
            draws[n] = (endNs - startNs) / 1e6f
            // Outside our code: previous draw's end -> this onDrawFrame (eglSwapBuffers + GLSurfaceView).
            outs[n] = (entryNs - lastEndNs) / 1e6f
            paces[n] = paceNs / 1e6f
            pres[n] = preNs / 1e6f
            n++
        }
        lastFrameNs = startNs
        lastEndNs = endNs
    }

    private fun endRun() {
        val id = runId ?: return
        if (n < 5) return
        val g = gaps.copyOf(n).also { it.sort() }
        val d = draws.copyOf(n).also { it.sort() }
        val period = if (targetFps > 0) 1000f / targetFps else 0f
        val late = if (period > 0) gaps.take(n).count { it > period * 1.5f } else 0
        add("scene_frames", id, (lastFrameNs - runStartNs) / 1e6, mapOf(
            "frames" to n + 1, "fps_target" to targetFps,
            "gap_p50" to p(g, 0.5), "gap_p95" to p(g, 0.95), "gap_max" to g[n - 1].toDouble(),
            "late" to late, "over50" to gaps.take(n).count { it > 50f },
            "draw_p50" to p(d, 0.5), "draw_p95" to p(d, 0.95), "draw_max" to d[n - 1].toDouble(),
            "swap_p50" to p(outs.copyOf(n).also { it.sort() }, 0.5), "swap_p95" to p(outs.copyOf(n).also { it.sort() }, 0.95),
            "pace_p50" to p(paces.copyOf(n).also { it.sort() }, 0.5), "pre_p95" to p(pres.copyOf(n).also { it.sort() }, 0.95)))
    }

    private fun p(a: FloatArray, q: Double) = a[((a.size - 1) * q).toInt()].toDouble()

    // ---- Wall screens: create → first drawn frame ------------------------------------------------

    @Volatile private var watching = false

    fun watchActivities(app: android.app.Application) {
        if (watching) return
        watching = true
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {
                val t0 = SystemClock.uptimeMillis()
                val name = a.javaClass.simpleName
                val vto = a.window?.decorView?.viewTreeObserver ?: return
                val l = object : android.view.ViewTreeObserver.OnDrawListener {
                    var done = false
                    override fun onDraw() {
                        if (done) return
                        done = true
                        add("activity", name, (SystemClock.uptimeMillis() - t0).toDouble())
                        a.window?.decorView?.post { try { a.window?.decorView?.viewTreeObserver?.removeOnDrawListener(this) } catch (_: Exception) {} }
                    }
                }
                vto.addOnDrawListener(l)
            }
            override fun onActivityStarted(a: android.app.Activity) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }

    // ---- Thread sampler (the bench: where does a thread spend its time?) -------------------------

    /** Samples the thread whose name starts with [prefix] every [everyMs] for [ms]; top stacks by share. */
    fun sample(prefix: String, ms: Long, everyMs: Long = 5, depth: Int = 6, top: Int = 25): String {
        val t = Thread.getAllStackTraces().keys.firstOrNull { it.name.startsWith(prefix) } ?: return "{\"error\":\"no thread $prefix\"}\n"
        val seen = HashMap<String, Int>()
        var n = 0
        val end = SystemClock.uptimeMillis() + ms.coerceIn(100, 20_000)
        while (SystemClock.uptimeMillis() < end) {
            val st = t.stackTrace
            val key = st.take(depth).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            seen[key] = (seen[key] ?: 0) + 1
            n++
            Thread.sleep(everyMs)
        }
        val a = JSONArray()
        for ((k, v) in seen.entries.sortedByDescending { it.value }.take(top.coerceIn(1, 500))) a.put(JSONObject().put("pct", Math.round(1000.0 * v / n) / 10.0).put("stack", k))
        return JSONObject().put("thread", t.name).put("samples", n).put("top", a).toString(1) + "\n"
    }

    // ---- Output ---------------------------------------------------------------------------------

    fun json(since: Long, extra: JSONObject.() -> Unit = {}): String {
        val evs = synchronized(ring) { ring.filter { it.seq > since } }
        val o = JSONObject()
        o.put("now_up", SystemClock.uptimeMillis())
        o.put("now_show", showMs())
        o.put("now_wall", System.currentTimeMillis())
        o.put("seq", evs.lastOrNull()?.seq ?: since)
        val a = JSONArray()
        for (e in evs) {
            val j = JSONObject().put("seq", e.seq).put("up", e.up).put("show", e.show).put("kind", e.kind).put("name", e.name)
                .put("ms", Math.round(e.ms * 100) / 100.0)
            for ((k, v) in e.extra) j.put(k, v)
            a.put(j)
        }
        o.put("events", a)
        o.extra()
        return o.toString() + "\n"
    }
}
