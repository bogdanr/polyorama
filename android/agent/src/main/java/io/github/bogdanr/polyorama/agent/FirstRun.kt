package io.github.bogdanr.polyorama.agent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.WifiActivity
import io.github.bogdanr.polyorama.core.setup.FirstStart
import io.github.bogdanr.polyorama.core.setup.NewPlace
import kotlin.concurrent.thread

/**
 * The first-start screen (language and Wi-Fi) for a projector nobody has set up. The launcher asks here when it comes in
 * front; [FirstStart] decides. "Done" is stored the first time the projector is found on a network or with one
 * saved, so on a projector in use this costs one check in its life, and a Wi-Fi that drops never brings it back. A
 * projector that starts in another home gets the Wi-Fi screen again ([place]).
 */
object FirstRun {
    private const val PREFS = "first_start"
    private const val DONE = "done"
    private const val BEGUN = "begun"
    private const val AGAIN_MS = 3_000L

    @Volatile private var asking = false
    private var firstAsked = -1L

    /** The screen is in front (or about to be): the launcher starts nothing behind it. */
    @Volatile var showing = false

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isDone(ctx: Context) = p(ctx).getBoolean(DONE, false)

    /** Set up (or left for later on purpose): never again by itself. */
    fun done(ctx: Context, why: String) {
        if (isDone(ctx)) return
        p(ctx).edit().putBoolean(DONE, true).remove(BEGUN).apply()
        AgentLog.add("first start: done ($why)")
    }

    fun online(ctx: Context): Boolean = WifiJoin.hasWifiIp(ctx) || runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) == true
    }.getOrDefault(false)

    /** Now, off the main thread (a root call). */
    fun answer(ctx: Context): FirstStart.Answer {
        val now = SystemClock.elapsedRealtime()
        if (firstAsked < 0) firstAsked = now
        val done = isDone(ctx)
        val on = !done && online(ctx)
        return FirstStart.answer(FirstStart.Known(done, p(ctx).getBoolean(BEGUN, false), on,
            if (done || on) null else FirstStart.savedCount(WifiJoin.root("cmd wifi list-networks")), now - firstAsked))
    }

    private const val SKIPPED = "skipped_at"
    private const val SPLIT = "@@polyorama-place@@"
    /** Every network name seen since the start: the place this is. */
    @Volatile private var around: Set<String> = emptySet()
    @Volatile private var placeAsked = false

    /** The Wi-Fi screen was put away: not again by itself here, only in another place. */
    fun skipped(ctx: Context, names: Collection<String>) {
        p(ctx).edit().putStringSet(SKIPPED, around + names).apply()
        AgentLog.add("wifi screen: put away, not again in this place")
    }

    /**
     * Once per start of a projector that was set up: no network, and none of its own around ([NewPlace]) = it moved,
     * the Wi-Fi screen comes by itself. It waits for a lit wall with the launcher in front, never over an app or over
     * something started with OK meanwhile.
     */
    private fun place(home: Activity) {
        if (placeAsked) return
        placeAsked = true
        val app = home.applicationContext
        thread(name = "new-place", isDaemon = true) {
            try {
                val t0 = SystemClock.elapsedRealtime()
                var scans = 0
                var sure = false
                while (SystemClock.elapsedRealtime() - t0 < PLACE_FOR_MS) {
                    if (online(app)) return@thread
                    val svc = AgentService.instance
                    if (!sure) {
                        val out = WifiJoin.root("cmd wifi start-scan; sleep 6; cmd wifi list-networks; echo $SPLIT; cmd wifi list-scan-results")
                        if (out != null) {
                            val now = WifiWatchdog.scanned(out.substringAfter(SPLIT, "")).map { it.first }.toSet()
                            if (now.isNotEmpty()) { around = around + now; scans++ }
                            when (NewPlace.answer(WifiWatchdog.savedNames(out.substringBefore(SPLIT)), around, scans,
                                p(app).getStringSet(SKIPPED, null).orEmpty(), SystemClock.elapsedRealtime() - t0)) {
                                NewPlace.Answer.NO -> return@thread
                                NewPlace.Answer.SHOW -> sure = true
                                NewPlace.Answer.WAIT -> {}
                            }
                        }
                    }
                    val front = HomeActivity.current
                    if (sure && front != null && svc?.lamp?.lit == true && !front.busy()) {
                        if (online(app)) return@thread
                        showing = true
                        AgentLog.add("wifi screen: no network and none of its own around, a new place")
                        front.runOnUiThread {
                            runCatching { front.startActivity(Intent(front, WifiActivity::class.java).putExtra(WifiActivity.MOVED, true)) }
                                .onFailure { showing = false; AgentLog.add("wifi screen: ${it.message}") }
                        }
                        return@thread
                    }
                    Thread.sleep(if (sure) 1_000L else 4_000L)
                }
            } catch (e: Exception) {
                CrashLog.caught("new place", e)
            }
        }
    }
    private const val PLACE_FOR_MS = 30 * 60_000L

    /** The launcher came in front. */
    fun check(home: Activity) {
        if (isDone(home) && WifiJoin.canJoin()) return place(home)
        if (asking || isDone(home) || !WifiJoin.canJoin()) return // without root Android's own screens save the Wi-Fi
        asking = true
        val app = home.applicationContext
        thread(name = "first-start", isDaemon = true) {
            try {
                while (true) {
                    when (answer(app)) {
                        FirstStart.Answer.DONE -> { done(app, "on a network, or one is saved"); return@thread }
                        FirstStart.Answer.WAIT -> Thread.sleep(AGAIN_MS)
                        FirstStart.Answer.SHOW -> {
                            val front = HomeActivity.current ?: return@thread // it asks again when it is back in front
                            showing = true
                            p(app).edit().putBoolean(BEGUN, true).apply()
                            AgentLog.add("first start: no Wi-Fi saved, asking for it")
                            front.runOnUiThread {
                                runCatching { front.startActivity(Intent(front, WifiActivity::class.java).putExtra(WifiActivity.FIRST, true)) }
                                    .onFailure { showing = false; AgentLog.add("first start: ${it.message}") }
                            }
                            return@thread
                        }
                    }
                }
            } catch (e: Exception) {
                CrashLog.caught("first start", e)
            } finally {
                asking = false
            }
        }
    }
}
