package io.github.bogdanr.polyorama.agent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.WifiActivity
import io.github.bogdanr.polyorama.core.setup.FirstStart
import kotlin.concurrent.thread

/**
 * The first-start screen (language and Wi-Fi) for a projector nobody has set up. The launcher asks here when it comes in
 * front; [FirstStart] decides. "Done" is stored the first time the projector is found on a network or with one
 * saved, so on a projector in use this costs one check in its life, and a Wi-Fi that drops never brings it back.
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

    private fun online(ctx: Context): Boolean = WifiJoin.hasWifiIp(ctx) || runCatching {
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

    /** The launcher came in front. */
    fun check(home: Activity) {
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
