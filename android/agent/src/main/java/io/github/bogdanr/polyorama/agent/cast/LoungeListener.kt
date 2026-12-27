package io.github.bogdanr.polyorama.agent.cast

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.audio.Volume
import io.github.bogdanr.polyorama.agent.launcher.Apps
import io.github.bogdanr.polyorama.core.cast.Lounge
import io.github.bogdanr.polyorama.core.remote.RoomVolume
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/**
 * The phone's volume moves the room's volume while it casts YouTube (plan cast-v1 CA2; owner
 * 2026-12-09: "We absolutely also need volume control"). The YouTube app hears the phone's volume
 * through YouTube's lounge and turns only its own player down, under the room's volume, so the
 * phone could never make the wall louder. This joins the same lounge as a quiet remote (no message
 * on the wall, checked on p6) and turns each move into steps of the room's volume ([Lounge.Rocker]).
 *
 * Light on purpose: one thread and one long-poll HTTPS request, only while YouTube is in front
 * after a cast. It ends when YouTube has been away from the front for a minute.
 */
class LoungeListener(private val svc: AgentService) {
    private companion object {
        const val AWAY_MS = 60_000L
        const val PAIR_WAIT_MS = 45_000L
        const val POLL_READ_MS = 70_000
        /** The app back to the middle this soon after the phone's last move: the app's own cut is heard only this long. */
        const val RECENTER_MS = 400L
    }

    @Volatile private var worker: Thread? = null
    @Volatile private var stopAt = 0L
    @Volatile private var pairing: String? = null
    /** This wall's YouTube screen, kept from the last pairing: a phone may come back without DIAL. */
    @Volatile private var screen: Lounge.Screen? = loadScreen()
    @Volatile private var session: Pair<String, String>? = null
    private val deviceId = UUID.randomUUID().toString()
    private val rid = AtomicInteger(1)
    private val ofs = AtomicInteger(0)
    @Volatile private var rocker = Lounge.Rocker()
    /** Put the app back to the rocker's middle once the phone has been still this long. */
    private val recenter = Runnable { rocker.recenter()?.let { send(it) } }
    @Volatile private var conn: HttpURLConnection? = null
    /** The session's event stream: its last event is where the next poll starts. */
    @Volatile private var reader = Lounge.Reader()
    private val main = Handler(Looper.getMainLooper())
    @Volatile var state = "off"; private set


    /** A phone cast: hear its lounge (again). [code]: the pairing code from its DIAL launch. */
    fun follow(code: String?) {
        if (code != null) pairing = code
        stopAt = 0
        seenFront = false
        lastFrontCheck = System.currentTimeMillis() // YouTube needs a few seconds to come up
        if (worker?.isAlive == true) return
        worker = thread(name = "cast-lounge", isDaemon = true) {
            try { run() } catch (e: Exception) { say("ended: ${e.javaClass.simpleName}: ${e.message}") }
            finally { end() }
        }
    }

    /** The phone stopped the cast. */
    fun stop() { stopAt = 1; runCatching { worker?.interrupt() }; runCatching { conn?.disconnect() } }

    private fun end() {
        session = null
        main.removeCallbacks(recenter)
        if (!state.startsWith("ended")) state = "off"
    }

    private fun say(s: String) { if (s != state) { state = s; CastLog.add("lounge $s") } }

    private fun run() {
        var scr = resolve() ?: return say(if (pairing == null) "off: no screen known yet" else "ended: YouTube did not pair")
        saveScreen(scr)
        var refreshed = false
        var fails = 0
        while (!done()) {
            val s = session ?: bind(scr) ?: run {
                // An old token (they last ~13 days): ask YouTube for a fresh one, once.
                if (!refreshed) { refreshed = true; refresh(scr)?.let { scr = it; saveScreen(it); return@run null } }
                if (++fails > 3) return say("ended: no session"); sleep(3000); null
            } ?: continue
            session = s
            val ok = poll(scr, s, reader)
            if (!ok) { session = null; if (++fails > 3) return say("ended: lounge refused"); sleep(2000) } else fails = 0
        }
        say("off")
    }

    /** The screen's lounge token: from the pairing code (YouTube registers it within ~5 s), else the one we had. */
    private fun resolve(): Lounge.Screen? {
        val code = pairing ?: return screen
        val until = System.currentTimeMillis() + PAIR_WAIT_MS
        say("pairing")
        while (System.currentTimeMillis() < until && !done()) {
            val r = http("POST", "${Lounge.BASE}/pairing/get_screen", "pairing_code=" + URLEncoder.encode(code, "UTF-8"), 10_000)
            Lounge.screen(r?.second.orEmpty())?.let { pairing = null; return it }
            sleep(2500)
        }
        return screen
    }

    private fun refresh(scr: Lounge.Screen): Lounge.Screen? =
        http("POST", "${Lounge.BASE}/pairing/get_lounge_token_batch", "screen_ids=" + URLEncoder.encode(scr.id, "UTF-8"), 10_000)
            ?.second?.let { Lounge.refreshed(it, scr.id) }

    private fun prefs() = svc.getSharedPreferences("cast", android.content.Context.MODE_PRIVATE)
    private fun loadScreen(): Lounge.Screen? = runCatching {
        val p = prefs(); val id = p.getString("screen_id", null); val t = p.getString("screen_token", null)
        if (id != null && t != null) Lounge.Screen(id, t) else null
    }.getOrNull()
    private fun saveScreen(s: Lounge.Screen) {
        screen = s
        runCatching { prefs().edit().putString("screen_id", s.id).putString("screen_token", s.token).apply() }
    }

    private fun bind(scr: Lounge.Screen): Pair<String, String>? {
        rid.set(1); ofs.set(0); rocker = Lounge.Rocker()
        val r = http("POST", "${Lounge.BASE}/bc/bind?" + Lounge.bindQuery(scr.token, deviceId, rid.getAndIncrement().toString()), "count=0", 15_000)
            ?: return null
        if (r.first != 200) return null
        reader = Lounge.Reader()
        val ev = reader.feed(r.second)
        val s = Lounge.session(ev) ?: return null
        session = s
        say("listening")
        ev.forEach { onEvent(it) }
        return s
    }

    /** One long-poll: events until YouTube's server closes it. False when the session is gone. */
    private fun poll(scr: Lounge.Screen, s: Pair<String, String>, reader: Lounge.Reader): Boolean {
        val url = URL("${Lounge.BASE}/bc/bind?" + Lounge.bindQuery(scr.token, deviceId, "rpc", s, aid = reader.last.coerceAtLeast(0), poll = true))
        val c = url.openConnection() as HttpURLConnection
        conn = c
        c.connectTimeout = 10_000; c.readTimeout = POLL_READ_MS
        try {
            if (c.responseCode != 200) return false
            InputStreamReader(c.inputStream, Charsets.UTF_8).use { inp ->
                val buf = CharArray(2048)
                while (!done()) {
                    val n = try { inp.read(buf) } catch (e: java.net.SocketTimeoutException) { break }
                    if (n < 0) break
                    reader.feed(String(buf, 0, n)).forEach { onEvent(it) }
                }
            }
            return true
        } catch (e: java.io.IOException) {
            return !done() // a dropped connection: poll again
        } finally { conn = null; c.disconnect() }
    }

    private fun onEvent(e: Lounge.Event) {
        svc.dial?.sense?.note { event(e, deviceId) }
        val (v, muted) = Lounge.volume(e) ?: return
        val r = rocker
        val ch = r.report(v, muted)
        main.removeCallbacks(recenter)
        main.postDelayed(recenter, if (ch == null) 0L else RECENTER_MS)
        ch ?: return
        main.post {
            val room = Volume.room
            if (!room.known) return@post
            val next = room.copy(level = (room.level + ch.delta).coerceIn(0, RoomVolume.MAX), muted = ch.muted ?: (room.muted && ch.delta == 0))
            if (next.level != room.level || next.muted != room.muted) Volume.setRoom(svc, next, "YouTube")
        }
    }

    private fun send(level: Int) {
        val scr = screen ?: return
        val s = session ?: return
        thread(name = "cast-lounge-send", isDaemon = true) {
            val body = "count=1&ofs=${ofs.getAndIncrement()}&req0__sc=setVolume&req0_volume=$level"
            http("POST", "${Lounge.BASE}/bc/bind?" + Lounge.bindQuery(scr.token, deviceId, rid.getAndIncrement().toString(), s), body, 10_000)
        }
    }

    /** Stopped, or YouTube away from the front for [AWAY_MS]. */
    private fun done(): Boolean {
        if (stopAt == 1L) return true
        val now = System.currentTimeMillis()
        if (now - lastFrontCheck < 15_000) return false
        lastFrontCheck = now
        val app = Apps.front(svc, 30 * 60_000L)
        if (app == DialServer.YT_PKG) { stopAt = 0; seenFront = true; return false }
        if (stopAt == 0L) {
            stopAt = now + AWAY_MS
            // Before YouTube's first frame the launcher is still in front: not a departure.
            if (seenFront) CastLog.add("YouTube left the front (now: ${app ?: "Polyorama"})")
        }
        return now >= stopAt
    }
    @Volatile private var lastFrontCheck = 0L
    @Volatile private var seenFront = false

    private fun http(method: String, url: String, body: String?, timeoutMs: Int): Pair<Int, String>? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        c.disconnect()
        code to text
    } catch (e: Exception) { null }

    private fun sleep(ms: Long) = try { Thread.sleep(ms) } catch (e: InterruptedException) {}
}
