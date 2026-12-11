package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.KinectBridge
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Frigate event bridge (plan `2026-10-19-polyorama-kinect-nvr-camera-v4`, 3.5).
 *
 * Detection runs on the unit, from depth (3.1-3.2), because the Kinect faces the wall the projector
 * lights up: Frigate's pixel motion would fire on every scene and it cannot see in the dark. This
 * class only *tells* Frigate what the unit already knows, through its manual event API
 * (`POST /api/events/<camera>/<label>/create`, `PUT /api/events/<id>/end`), so Frigate records the
 * event window and puts it in Review with its own `detect` and `motion` off for this camera.
 *
 * Three labels, no more: `motion` (depth motion), `person` (the body pipeline sees someone) and
 * `fall` (standing → lying, still lying, head low). Nothing here can suppress recording: if no
 * event arrives, the reason is the switch, the network or the stream, and [state] says which.
 *
 * Runs on its own thread so a Frigate outage can never stall the Kinect loop; failures back off
 * from 1 s to 60 s and are logged with the reason.
 */
class FrigateBridge(private val svc: AgentService, private val bridge: KinectBridge) {
    companion object {
        const val URL_KEY = "frigate_url"
        const val CAMERA_KEY = "frigate_camera"
        private const val KEY_FILE = "frigate_key.txt"

        /** Motion/person events stay open this long after the last sign of them (debounce). */
        private const val MOTION_HOLD_MS = 3_000L
        private const val PERSON_HOLD_MS = 5_000L
        /** A fall needs the person still lying this long after standing, with the head this low. */
        private const val FALL_LIE_MS = 2_000L
        private const val FALL_MAX_TOP_M = 0.5
        /** How long a `fall` event stays open (it is closed by the timer, not by the posture). */
        private const val FALL_EVENT_MS = 10_000L
        /** Frigate's manual events take a duration; ours are closed explicitly, this is the safety net. */
        private const val EVENT_S = 30
        private const val TICK_MS = 1_000L
        private const val BACKOFF_MAX_MS = 60_000L
        /**
         * Health probe: one cheap GET when nothing is being sent. Without it `ok` would only ever
         * turn true when an event was created, so an empty room would read "NVR down" forever.
         */
        private const val PROBE_MS = 30_000L
    }

    /** One detected state: its Frigate event id (null while unconfigured or before the answer). */
    private class Open(val label: String) {
        var id: String? = null
        var since = 0L
        /** When Frigate accepted the current event; used to roll it over before its duration runs out. */
        var openedAt = 0L
        var lastSeen = 0L
        /** The detector's own view, independent of Frigate: true while this state holds. */
        var on = false
    }

    private val keyFile = File(svc.filesDir, KEY_FILE)
    @Volatile private var cachedKey: String? = readKey()

    @Volatile private var running = false
    private var worker: Thread? = null

    private val motionEv = Open("motion")
    private val personEv = Open("person")
    private val fallEv = Open("fall")

    /** Posture per body id, to see standing → lying; and when that transition happened. */
    private val posture = HashMap<Int, String>()
    private val lieSince = HashMap<Int, Long>()

    /** Last time Frigate answered anything (an event or the idle probe); -1 = never. */
    @Volatile private var lastOkAt = -1L
    @Volatile private var lastError: String? = null
    @Volatile private var backoff = 0L
    private var lastProbeAt = 0L
    @Volatile private var sent = 0
    @Volatile private var failed = 0
    /** The `posture` experiment is on: without it the body pipeline reports no posture, so no falls. */
    @Volatile private var postureOn = false

    // ---- settings ---------------------------------------------------------------------------

    private fun url(): String = (svc.settings.effective(URL_KEY) ?: "").trim().trimEnd('/')

    /** The camera name in Frigate; empty setting = `kinect_<unit>`. */
    fun camera(): String {
        val c = (svc.settings.effective(CAMERA_KEY) ?: "").trim()
        return if (c.isNotEmpty()) c else "kinect_" + svc.store.unitId
    }

    val configured: Boolean get() = url().isNotEmpty()

    val isSet: Boolean get() = cachedKey != null

    /** `…ab12`, or null when no key is set (Frigate without auth needs none). */
    val hint: String? get() = cachedKey?.let { "…" + it.takeLast(4) }

    private fun readKey(): String? = try {
        keyFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null
    }

    /** Store the Frigate API token (Bearer). Empty clears it. Never logged, never returned. */
    @Synchronized fun setKey(key: String): Boolean {
        val k = key.trim()
        if (k.isEmpty()) return clearKey()
        if (k.length < 8 || k.any { it < ' ' }) return false
        return try {
            val tmp = File(keyFile.parentFile, keyFile.name + ".tmp")
            tmp.writeText(k)
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.setWritable(false, false); tmp.setWritable(true, true)
            if (!tmp.renameTo(keyFile)) { tmp.delete(); return false }
            cachedKey = k
            true
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized fun clearKey(): Boolean {
        keyFile.delete()
        cachedKey = null
        return true
    }

    // ---- lifecycle --------------------------------------------------------------------------

    fun start() {
        if (running) return
        running = true
        worker = thread(name = "frigate-bridge", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        worker?.interrupt()
        worker = null
    }

    /** Runs only while wanted (camera switch on, Kinect there: CH5); otherwise no thread at all. */
    @Synchronized
    fun follow(want: Boolean) { if (want) start() else if (running) stop() }

    private fun loop() {
        while (running) {
            val t0 = SystemClock.elapsedRealtime()
            try {
                tick(t0)
            } catch (e: Throwable) {
                AgentLog.add("frigate: ${e.javaClass.simpleName}: ${e.message}")
            }
            val spent = SystemClock.elapsedRealtime() - t0
            val wait = if (backoff > 0) backoff else TICK_MS
            try {
                Thread.sleep((wait - spent).coerceIn(50L, wait))
            } catch (e: InterruptedException) {
                runCatching { closeAll(SystemClock.elapsedRealtime()) } // stopped: end the open events
                return
            }
        }
    }

    private fun tick(now: Long) {
        // Rule 1 of the plan: one switch. Off = no detection, no events, no calls, nothing open.
        if (!bridge.cameraOn) {
            closeAll(now)
            return
        }
        val s = bridge.state ?: return
        if (!s.optBoolean("present")) { closeAll(now); return }

        val motionOn = s.optJSONObject("motion")?.optBoolean("on") == true
        val people = s.optJSONObject("people")
        val count = people?.optInt("count") ?: 0
        postureOn = s.optJSONArray("experiments")?.let { a -> (0 until a.length()).any { a.optString(it) == "posture" } } == true

        // Motion (3.1): the depth grid, so projector light and darkness change nothing.
        if (motionOn) {
            motionEv.lastSeen = now
            if (!motionEv.on) { motionEv.on = true; motionEv.since = now; publish("kinect_motion", true) }
            refresh(motionEv, now)
            ensure(motionEv, now)
        } else if (motionEv.on && now - motionEv.lastSeen > MOTION_HOLD_MS) {
            motionEv.on = false
            publish("kinect_motion", false)
            close(motionEv, now)
        }

        // People (3.2): the body pipeline's count; posture comes from the same list.
        if (count > 0) {
            personEv.lastSeen = now
            if (!personEv.on) { personEv.on = true; personEv.since = now; publish("kinect_person", true, "count" to count) }
            refresh(personEv, now)
            ensure(personEv, now)
        } else if (personEv.on && now - personEv.lastSeen > PERSON_HOLD_MS) {
            personEv.on = false
            publish("kinect_person", false)
            close(personEv, now)
        }

        // Posture needs the list, which the state summary does not carry, and the `posture`
        // experiment (without it the pipeline reports no posture at all, so no falls).
        if (postureOn && (count > 0 || personEv.id != null)) postures(now)
        else { posture.clear(); lieSince.clear() }

        // A fall event is a moment, not a state: it closes on its own timer.
        if (fallEv.on && now - fallEv.since > FALL_EVENT_MS) {
            fallEv.on = false
            close(fallEv, now)
        }

        // Idle health probe. Nothing is open, so ask Frigate something cheap: without this `ok`
        // would only ever turn true when an event was created, and an empty room would read
        // "NVR down" forever (a permanent false alarm on the HA "NVR connected" sensor).
        if (configured && motionEv.id == null && personEv.id == null && fallEv.id == null &&
            (lastProbeAt == 0L || now - lastProbeAt >= PROBE_MS)
        ) {
            lastProbeAt = now
            val (code, text) = call("GET", "/api/version", null)
            if (code in 200..299) {
                lastOkAt = now
                lastError = null
                backoff = 0
            } else {
                // A health check, not an event: record why, but do not grow the event backoff.
                lastError = "probe: HTTP $code ${text.take(120)}"
            }
        }
    }

    /**
     * Standing → lying within a couple of seconds, still lying, head low (3.2). Posture comes from
     * the body pipeline, never from a height threshold, so a kneeling, crouching or sitting person
     * is not a fall — and not a child either (the plan dropped all child classification).
     */
    private fun postures(now: Long) {
        val r = bridge.people()
        if (!r.ok) return
        val list = runCatching { JSONObject(r.text).optJSONArray("list") }.getOrNull() ?: return
        val seen = HashSet<Int>()
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val id = p.optInt("id", -1)
            if (id < 0) continue
            seen += id
            val post = p.optString("posture", "")
            val prev = posture.put(id, post)
            if (post == "lying") {
                if (prev != null && prev != "lying") lieSince[id] = now
                val since = lieSince[id] ?: now
                val top = p.optDouble("top", 99.0)
                if (now - since >= FALL_LIE_MS && top < FALL_MAX_TOP_M) {
                    AgentLog.add("frigate: fall (person $id, top ${"%.2f".format(top)} m, lying ${(now - since) / 1000}s)")
                    if (!fallEv.on) { fallEv.on = true; fallEv.since = now; publish("kinect_fall", true, "person" to id) }
                    ensure(fallEv, now)
                }
            } else {
                lieSince.remove(id)
            }
        }
        posture.keys.retainAll(seen)
        lieSince.keys.retainAll(seen)
    }

    // ---- events -----------------------------------------------------------------------------

    /**
     * Detection is the unit's, not Frigate's (plan 3.3): this is what Home Assistant and the web UI
     * see, whether or not an NVR is configured. Frigate only gets the same transitions forwarded.
     */
    private fun publish(type: String, on: Boolean, vararg extra: Pair<String, Any?>) {
        val o = Json.obj(listOf("on" to on) + extra.toList())
        Events.publish(type, Json.write(o))
    }

    private fun ensure(ev: Open, now: Long) {
        if (!configured) return
        if (ev.id != null) return
        if (backoff > 0 && now - lastOkAt < backoff) return
        if (ev.since == 0L) ev.since = now
        val body = JSONObject().apply {
            put("duration", EVENT_S)
            put("include_recording", true)
            put("draw", JSONObject().apply { put("timestamp", true) })
        }
        val (code, text) = call("POST", "/api/events/${camera()}/${ev.label}/create", body.toString())
        if (code in 200..299) {
            val id = runCatching { JSONObject(text).optString("event_id", "") }.getOrNull().orEmpty()
            if (id.isNotEmpty()) {
                ev.id = id
                ev.openedAt = now
                sent++
                lastOkAt = now
                lastError = null
                backoff = 0
                AgentLog.add("frigate: ${ev.label} opened ($id) on ${camera()}")
                return
            }
            fail(now, "${ev.label} create: no event_id in answer")
        } else {
            fail(now, "${ev.label} create: HTTP $code ${text.take(120)}")
        }
    }

    /**
     * Frigate's manual events are created with a fixed duration (EVENT_S) and end themselves.
     * A person who stays in the room longer than that would otherwise be recorded only once,
     * so the event is rolled over a few seconds before it expires: the old one is closed and
     * `ensure` opens the next on the same tick, leaving no gap. Adjacent events are merged
     * into one review item by Frigate's review maintainer.
     */
    private fun refresh(ev: Open, now: Long) {
        if (ev.id == null || ev.openedAt == 0L) return
        if (now - ev.openedAt < (EVENT_S - 5) * 1000L) return
        val since = ev.since
        close(ev, now)
        ev.since = since
    }

    private fun close(ev: Open, now: Long) {
        val id = ev.id ?: run { ev.since = 0; return }
        ev.id = null
        ev.since = 0
        ev.openedAt = 0
        // Frigate 0.17 requires an EventsEndBody on this route: an empty object is enough
        // (end_time defaults to now). Without a body it answers 422 and the event never closes.
        val (code, text) = call("PUT", "/api/events/$id/end", "{}")
        if (code in 200..299) {
            sent++
            lastOkAt = now
            lastError = null
            backoff = 0
            AgentLog.add("frigate: ${ev.label} closed ($id)")
        } else {
            fail(now, "${ev.label} end $id: HTTP $code ${text.take(120)}")
        }
    }

    private fun closeAll(now: Long) {
        for (ev in listOf(motionEv, personEv, fallEv)) if (ev.id != null) close(ev, now)
        posture.clear()
        lieSince.clear()
    }

    private fun fail(now: Long, why: String) {
        failed++
        lastError = why
        backoff = if (backoff == 0L) 1_000L else (backoff * 2).coerceAtMost(BACKOFF_MAX_MS)
        AgentLog.add("frigate: $why (retry in ${backoff / 1000}s)")
    }

    /** One HTTP call to Frigate; never throws, never logs the token. */
    private fun call(method: String, path: String, body: String?): Pair<Int, String> {
        val base = url()
        if (base.isEmpty()) return -1 to "no frigate_url"
        var c: HttpURLConnection? = null
        return try {
            c = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 4_000
                readTimeout = 6_000
                instanceFollowRedirects = false
                cachedKey?.let { setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toByteArray()) }
                }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            code to text
        } catch (e: Exception) {
            -1 to "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            c?.disconnect()
        }
    }

    /**
     * Ask Frigate now (Connections: "Test"): the HTTP status of its version call, or -1 and why.
     * 401 or 403 means it answers and turns the key down.
     */
    fun probe(): Pair<Int, String> {
        val r = call("GET", "/api/version", null)
        if (r.first in 200..299) { lastOkAt = SystemClock.elapsedRealtime(); lastError = null }
        return r
    }

    // ---- state ------------------------------------------------------------------------------

    /** For `/api/kinect` and the web card: is the bridge working, and what is open right now. */
    fun state(): Json.Obj {
        val now = SystemClock.elapsedRealtime()
        fun ev(o: Open) = Json.obj("open" to (o.id != null), "id" to o.id)
        return Json.obj(
            "configured" to configured,
            "url" to url(),
            "camera" to camera(),
            "key_set" to isSet,
            "key_hint" to hint,
            // Falls need the `posture` experiment; without it the bridge sends motion and person only.
            "posture" to postureOn,
            "ok" to (lastError == null && lastOkAt > 0),
            "last_ok_ms" to if (lastOkAt < 0) -1 else now - lastOkAt,
            "last_error" to lastError,
            "sent" to sent,
            "failed" to failed,
            "events" to Json.obj("motion" to ev(motionEv), "person" to ev(personEv), "fall" to ev(fallEv)),
        )
    }
}
