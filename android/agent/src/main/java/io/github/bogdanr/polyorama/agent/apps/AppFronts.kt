package io.github.bogdanr.polyorama.agent.apps

import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.launcher.Apps
import io.github.bogdanr.polyorama.agent.launcher.CatalogRunner
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.apps.AppFront
import io.github.bogdanr.polyorama.core.apps.AppMove
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.UiState
import java.util.concurrent.Executors

/**
 * An app in front of this wall's launcher is this wall's content, and gives way like a scene
 * (owner 2026-12-03: YouTube stayed on projector 6 while the room went on to a video; "Any app
 * should behave just like any other scene").
 *
 *  - It knows what is in front here: one of our screens, or another app, whoever opened it (a
 *    tile, the phone, the web page), and says so on the `launcher` event, so every wall, the
 *    phone and the web page can name it and offer to close it.
 *  - When the room starts something, stops or goes Home ([AppFront.takes]), or a key leaves the
 *    menu open on this wall ([AppFront.menuCame]), the launcher comes back in front and the app's
 *    playback is paused.
 */
class AppFronts(private val svc: AgentService) : Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "app-front").apply { isDaemon = true } }
    private val startedAt = SystemClock.elapsedRealtime()
    /** What was in front, kept across restarts ([AppFront.OURS], [AppFront.OTHER] or a package). */
    private val saved = svc.getSharedPreferences("app_front", Context.MODE_PRIVATE)
    /** What was in front while the last agent ran: read before this one writes. */
    private val before: String? = saved.getString(FRONT, null)
    /** The first look after the start decides whether an app only came back because we restarted. */
    @Volatile private var restartCheck = true

    /** Our screens that are resumed now (written on the main thread). */
    @Volatile private var ours = 0
    /** The class of our own screen in front, when one is ("" before the first). */
    @Volatile var screen = ""
        private set
    /** Counts every change of what is in front: a look that was overtaken says nothing. */
    @Volatile private var turn = 0
    private var prev: UiState? = null

    /** Another app's screen covers this wall (none of ours is in front, and the projector is awake). */
    val foreign: Boolean get() = ours == 0 && HomeActivity.current == null && svc.power.interactive

    fun start() {
        svc.application.registerActivityLifecycleCallbacks(this)
        pool.execute { usageAccess() }
        // The launcher is usually in front already (it starts the service); if nothing of ours
        // is, the agent came back under an app: look for it.
        main.post {
            if (HomeActivity.current != null) ours = 1 else look(turn, DAY_MS, 0)
        }
        svc.cluster.addListener { s, _ -> room(s) }
    }

    // ---- What is in front ----------------------------------------------------------------------

    override fun onActivityResumed(a: Activity) {
        ours++
        turn++
        screen = a.javaClass.simpleName
        // After this screen's own onResume: HomeActivity says it is in front only there.
        main.post { pool.execute { named("", "") } }
    }

    override fun onActivityPaused(a: Activity) {
        ours = (ours - 1).coerceAtLeast(0)
        val t = ++turn
        // Another of our screens may be about to resume, and an app takes a moment to come up.
        main.postDelayed({
            if (t == turn && ours == 0) {
                // Something else is in front, maybe never named (no usage access): not ours any more.
                saved.edit().putString(FRONT, AppFront.OTHER).apply()
                pool.execute { svc.publishLauncher() }
                look(t, RECENT_MS, 0)
            }
        }, SETTLE_MS)
    }

    /** Ask the usage events which app came in front (they lag a cold start: a few tries). */
    private fun look(t: Int, windowMs: Long, tries: Int) {
        pool.execute {
            if (t != turn) return@execute
            val pkg = try { frontPackage(windowMs) } catch (e: Exception) { null }
            if (pkg != null && pkg != svc.packageName) {
                named(pkg, Apps.label(svc.packageManager, pkg) ?: pkg)
            } else if (tries < LOOKS.size) {
                main.postDelayed({ look(t, windowMs + LOOKS[tries], tries + 1) }, LOOKS[tries])
            }
        }
    }

    /**
     * Naming the app needs the usage access, which only an adb install gives; a wall updated over
     * the network lacks it (p5 on 2026-12-03). A rooted wall takes it by itself. Without it an
     * app still gives way, it just has no name unless it was opened through us.
     */
    private fun usageAccess() {
        try {
            val ops = svc.getSystemService(AppOpsManager::class.java)
            fun ok() = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, svc.applicationInfo.uid, svc.packageName) == AppOpsManager.MODE_ALLOWED
            if (ok()) return
            Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "appops set ${svc.packageName} GET_USAGE_STATS allow", timeoutS = 8)
            AgentLog.add("apps: usage access ${if (ok()) "taken with root" else "missing: an app in front of this wall has no name unless we opened it"}")
        } catch (e: Exception) {
            CrashLog.caught("app front usage access", e)
        }
    }

    /** The app whose screen came in front last in [windowMs], or null (none, or no usage access). */
    private fun frontPackage(windowMs: Long): String? {
        val usm = svc.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val ev = usm.queryEvents(now - windowMs, now) ?: return null
        var front: String? = null
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> front = e.packageName
                UsageEvents.Event.ACTIVITY_PAUSED -> if (e.packageName == front) front = null
            }
        }
        return front
    }

    /** The app in front is [pkg] ("" = none: one of our screens is): told to the room when it changed. */
    private fun named(pkg: String, label: String) {
        if (pkg.isEmpty() || came?.pkg != pkg) came = null
        val same = CatalogRunner.lastApp == pkg
        CatalogRunner.lastApp = pkg
        CatalogRunner.lastAppLabel = label
        if (!same && pkg.isNotEmpty()) AgentLog.add("apps: $label ($pkg) is in front of this wall")
        saved.edit().putString(FRONT, pkg).apply()
        try { svc.publishLauncher() } catch (e: Exception) { CrashLog.caught("app front publish", e) }
        if (restartCheck) {
            restartCheck = false
            // Our screen died over an old app (an update, a crash): it was never asked for, the launcher takes the wall back.
            if (AppFront.resurfaced(before, pkg, SystemClock.elapsedRealtime() - startedAt)) back("it came back when the agent restarted")
        }
    }

    // ---- The room takes the wall back ----------------------------------------------------------

    /** The room's state, each time it is published (main thread). */
    private fun room(s: UiState) {
        val p = prev
        prev = s
        if (p == null || (p.rev == s.rev && p.writer == s.writer)) return
        // A restarted agent first learns the room's state from the others: that is no change.
        if (SystemClock.elapsedRealtime() - startedAt < GRACE_MS || !foreign) return
        val v = svc.cluster.view()
        val why = AppFront.takes(p, s) ?: (if (AppFront.menuCame(p, s, v.active == svc.cluster.prefs.wall)) "menu" else return)
        pool.execute { back(why) }
    }

    /**
     * The launcher back in front of the app here, and the app's playback paused (a video left
     * running behind the launcher keeps its sound). [why]: what took the wall, for the log.
     * False when no app was in front.
     */
    fun back(why: String): Boolean {
        if (!foreign) return false
        val pkg = CatalogRunner.lastApp
        val label = CatalogRunner.lastAppLabel.ifEmpty { "an app" }
        if (pkg.isNotEmpty()) try { svc.media.send("pause", pkg) } catch (e: Exception) { CrashLog.caught("app front pause", e) }
        val r = svc.catalog.closeApp("the room ($why)")
        AgentLog.add("apps: $label gave way to the room ($why)${r.error?.let { ": $it" } ?: ""}")
        return r.ok
    }

    /**
     * Stop was asked on this unit: over an empty room the state looks like the menu dimming by
     * itself, so the walls with an app in front are told directly (the others see the state).
     */
    fun stopped() {
        pool.execute {
            back("stop")
            val room = try { svc.room.myRoom() } catch (e: Exception) { return@execute } // still starting
            for (m in svc.store.others()) {
                if (m.room != room) continue
                val l = svc.memberView.state(m.unitId)["launcher"] ?: continue
                if (!l.contains("\"front\":false") || !APP.containsMatchIn(l)) continue
                val addr = svc.store.addrOf(m.unitId) ?: continue
                val r = Peers.request(addr, "POST", "/api/apps/close", timeoutMs = 4000)
                if (r.code != 200) AgentLog.add("apps: stop: projector ${m.wall + 1} kept its app (${r.code})")
            }
        }
    }

    /**
     * An app just opened here on a video that played elsewhere: once it plays (the app may be
     * starting cold, asking who is watching, or showing adverts first), jump to [ms] of the video
     * [lenMs] long (0 = unknown). Gives up after five minutes, and when something else took the wall.
     */
    /**
     * The video an app was opened on here by a move: during an advert the app's session names the
     * advert (seen on projector 7, 2026-12-03: a move from there found no video and lost it), so a
     * move on from here falls back on this. Forgotten when the app leaves the front.
     */
    class Came(val pkg: String, val video: AppMove.Found, val atMs: Long)
    @Volatile var came: Came? = null

    fun resumeAt(pkg: String, ms: Long, lenMs: Long = 0) {
        val asked = SystemClock.elapsedRealtime()
        fun again() {
            main.postDelayed({
                pool.execute {
                    if (SystemClock.elapsedRealtime() - asked > RESUME_MS) { AgentLog.add("apps: $pkg never played: not resumed"); return@execute }
                    if (SystemClock.elapsedRealtime() - asked > 10_000 && !foreign) return@execute // closed again
                    // An advert first (the video's title, its own length): wait for the video itself.
                    val s = svc.media.list().firstOrNull { it.pkg == pkg }?.takeIf { !AppMove.advert(it.durationMs, lenMs) }
                    // Elsewhere than the place: at the start, or where this projector's own account
                    // left the video another day (seen on projector 6: it opened at 1142 s, not 474).
                    if (s != null && s.playing && s.durationMs > ms) {
                        if (kotlin.math.abs(s.posNow() - ms) > NEAR_MS && !svc.media.seek(pkg, ms)) AgentLog.add("apps: $pkg cannot seek: not resumed")
                    } else again()
                }
            }, 1_500)
        }
        again()
    }

    /**
     * A phone key aimed at this wall while an app is in front: the app takes it (arrows, OK, Back,
     * play/pause), as it takes this projector's own remote. Needs root (`input keyevent`), which
     * takes about a second a key. False = not ours to give (no app in front, no root, another key).
     */
    fun key(k: Key): Boolean {
        val code = KEYCODES[k] ?: return false
        if (!foreign || !java.io.File(Sys.SU).exists()) return false
        keys.execute {
            val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "input keyevent $code", timeoutS = 6)
            if (r.code != 0) AgentLog.add("apps: key ${k.name.lowercase()} into the app failed: ${r.err.take(80)}")
        }
        return true
    }
    private val keys = Executors.newSingleThreadExecutor { r -> Thread(r, "app-keys").apply { isDaemon = true } }

    override fun onActivityCreated(a: Activity, b: Bundle?) {}
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {}

    private companion object {
        /** One of our screens closing into another: the next one resumes well within this. */
        const val SETTLE_MS = 1_500L
        const val FRONT = "front"
        /** The usage events looked at after our screen left the front (it left [SETTLE_MS] ago). */
        const val RECENT_MS = 15_000L
        const val DAY_MS = 24 * 3600_000L
        /** Further looks, this long after the one before (a cold start of YouTube takes seconds). */
        val LOOKS = longArrayOf(3_000L, 8_000L, 20_000L)
        const val GRACE_MS = 20_000L
        const val RESUME_MS = 300_000L
        /** Within this of the place the video is where it was: no seek. */
        const val NEAR_MS = 15_000L
        val KEYCODES = mapOf(
            Key.UP to 19, Key.DOWN to 20, Key.LEFT to 21, Key.RIGHT to 22, Key.OK to 23, Key.BACK to 4, Key.PLAY_PAUSE to 85,
        )
        /** A peer's launcher event names an app in front. */
        val APP = Regex("\"app\":\"[^\"]+\"")
    }
}
