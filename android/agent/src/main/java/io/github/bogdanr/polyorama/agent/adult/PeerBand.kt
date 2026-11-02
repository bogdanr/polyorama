package io.github.bogdanr.polyorama.agent.adult

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.adult.Bio
import org.json.JSONObject

/**
 * The headband on another projector (owner 2026-11-02: "the band stays paired to p3, the bedroom
 * wall reads it"). When this unit has no band of its own, it asks the cluster members which one
 * streams a band (`GET /api/adult/band`, signed, members only, while unlocked) and polls that one
 * at ~15 Hz. The beat phase is moved forward by the reading's age and half the round trip, so the
 * heartbeat still lands on her beat. Silent: no reading for [STALE_MS] = no band, the scene fades
 * back as for a local band that drops.
 */
class PeerBand(private val addrs: () -> List<String>) {
    class Reading(val bio: Bio?, val state: String, val batteryPct: Int?, val unit: String)

    @Volatile private var wantUntil = 0L
    @Volatile private var addr: String? = null
    @Volatile private var last: Reading? = null
    @Volatile private var lastAt = 0L
    @Volatile private var halfRttMs = 0L
    private var t: Thread? = null

    /** Keeps the search/poll alive for a few seconds (call from each step or readiness read). */
    @Synchronized
    fun want() {
        wantUntil = SystemClock.elapsedRealtime() + WANT_MS
        if (t?.isAlive != true) t = Thread(::loop, "adult-peer-band").apply { isDaemon = true; start() }
    }

    /** The latest reading from a member's band, or null (none, or stale). */
    fun reading(nowMs: Long = SystemClock.elapsedRealtime()): Reading? {
        val r = last ?: return null
        val age = nowMs - lastAt
        if (age > STALE_MS) return null
        val b = r.bio ?: return r
        if (b.beatPhase < 0f || b.bpm <= 0f) return r
        val ph = (b.beatPhase + (age + halfRttMs) / 1000f * b.bpm / 60f) % 1f
        return Reading(b.copy(beatPhase = ph), r.state, r.batteryPct, r.unit)
    }

    private fun loop() {
        var fails = 0
        var nextScan = 0L
        try {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (now > wantUntil) {
                    if (addr != null) { AgentLog.add("adult: stopped reading the headband on ${last?.unit ?: addr}"); addr = null }
                    last = null
                    synchronized(this) { if (SystemClock.elapsedRealtime() > wantUntil) { t = null; return } }
                    continue
                }
                val a = addr
                if (a == null) {
                    if (now < nextScan) { Thread.sleep(250); continue }
                    nextScan = now + SCAN_MS
                    for (p in addrs()) {
                        val r = ask(p, 800) ?: continue
                        if (r.state == "streaming" || r.state == "idle") {
                            addr = p; fails = 0
                            AgentLog.add("adult: reading the headband on ${r.unit}")
                            break
                        }
                    }
                    continue
                }
                val t0 = SystemClock.elapsedRealtime()
                val r = ask(a, 600)
                val t1 = SystemClock.elapsedRealtime()
                if (r == null || r.state == "no_headband" || r.state == "unsupported") {
                    if (++fails >= MAX_FAILS) {
                        AgentLog.add("adult: lost the headband on ${last?.unit ?: a}")
                        addr = null; last = null; nextScan = 0L
                    }
                } else {
                    fails = 0
                    halfRttMs = (halfRttMs * 3 + (t1 - t0) / 2) / 4
                    last = r; lastAt = t1
                }
                Thread.sleep(maxOf(10L, POLL_MS - (SystemClock.elapsedRealtime() - t0)))
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            CrashLog.caught("adult peer band", e)
            synchronized(this) { t = null }
        }
    }

    private fun ask(addr: String, timeoutMs: Int): Reading? {
        val r = Peers.request(addr, "GET", "/api/adult/band", timeoutMs = timeoutMs, connectMs = minOf(timeoutMs, 500))
        if (!r.ok) return null
        return try { parse(JSONObject(r.text)) } catch (_: Exception) { null }
    }

    companion object {
        const val POLL_MS = 66L
        const val SCAN_MS = 5000L
        const val WANT_MS = 4000L
        const val STALE_MS = 1500L
        const val MAX_FAILS = 15

        fun parse(j: JSONObject): Reading {
            fun f(k: String) = j.optDouble(k, Double.NaN).toFloat()
            val bio = if (j.optBoolean("pulse_live")) Bio(
                bpm = f("bpm").takeIf { it.isFinite() } ?: 0f, locked = j.optBoolean("locked"),
                beatPhase = f("beat_phase").takeIf { it.isFinite() } ?: -1f,
                motion = f("motion").takeIf { it.isFinite() } ?: 0f,
                headRate = f("head_rate").takeIf { it.isFinite() } ?: 0f,
                pitchDeg = f("pitch"),
                clench = j.optBoolean("clench"), calm = f("calm").takeIf { it.isFinite() } ?: 0f,
                eegOk = j.optBoolean("eeg_ok"),
            ) else null
            return Reading(bio, j.optString("state", "no_headband"),
                if (j.has("battery_pct") && !j.isNull("battery_pct")) j.optInt("battery_pct") else null, j.optString("unit"))
        }
    }
}
