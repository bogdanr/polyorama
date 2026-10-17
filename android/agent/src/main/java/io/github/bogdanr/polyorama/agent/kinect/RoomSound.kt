package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import android.util.Log
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Room sound for the music visuals (plan kinect-instruments-v5 M1.2, owner 2026-10-17): this unit's
 * own Kinect when it has one, else the nearest member's (by wall number; more Kinects later just
 * add candidates). Remote sound comes from `GET /api/kinect/audio/stream` on that member, signed
 * with the cluster secret, in the same framing as the local `:kinect` socket. Only between
 * members, live, never stored.
 */
object RoomSound {
    private const val TAG = "polyorama-sound"

    /** Kinect states that mean "no camera here" (same set as the menu's camera items). */
    val NO_CAMERA = setOf(null, "none", "no_probe", "no_service", "blocked", "disabled")

    data class Source(val unit: String, val name: String, val addr: String, val wall: Int)

    /** Where the sound comes from now; null = this unit's own Kinect. */
    sealed class From {
        object Own : From()
        data class Member(val name: String) : From()
        object Nobody : From()
    }

    fun ownKinect(svc: AgentService): Boolean = runCatching { svc.kinect.status }.getOrNull() !in NO_CAMERA

    /** Members with a working Kinect, nearest wall first. */
    fun candidates(svc: AgentService): List<Source> {
        val me = svc.store.member(svc.store.unitId)?.wall ?: 0
        return svc.store.others().mapNotNull { m ->
            val k = svc.memberView.state(m.unitId)["kinect"] ?: return@mapNotNull null
            val o = runCatching { JSONObject(k) }.getOrNull() ?: return@mapNotNull null
            val status = if (o.isNull("status")) null else o.optString("status")
            if (!o.optBoolean("present") || status in NO_CAMERA) return@mapNotNull null
            val addr = svc.store.addrOf(m.unitId) ?: return@mapNotNull null
            Source(m.unitId, m.name, addr, m.wall)
        }.sortedWith(compareBy({ Math.abs(it.wall - me) }, { it.wall }, { it.unit }))
    }

    /**
     * Streams 16 kHz mono to [onPcm] (own thread) until closed. Picks the source again on every
     * (re)connect, so a Kinect plugged in elsewhere or a member coming back is used by itself.
     */
    fun stream(
        svc: AgentService,
        onPcm: (ShortArray, Int) -> Unit,
        onState: (KinectLink.AudioState, From) -> Unit,
    ): AutoCloseable {
        if (ownKinect(svc)) {
            val h = svc.kinect.link.streamAudio(onPcm) { st -> onState(st, From.Own) }
            return h
        }
        val on = AtomicBoolean(true)
        val conn = AtomicReference<HttpURLConnection?>(null)
        thread(name = "room-sound", isDaemon = true) {
            var pcm = ShortArray(4096)
            var raw = ByteArray(8192)
            var skip = 0 // after a failure, try the next candidate first
            while (on.get()) {
                if (ownKinect(svc)) { // a Kinect plugged in here meanwhile: the screen restarts the feed
                    onState(KinectLink.AudioState.DOWN, From.Own); SystemClock.sleep(2000); continue
                }
                val all = candidates(svc)
                if (all.isEmpty()) { onState(KinectLink.AudioState.DOWN, From.Nobody); SystemClock.sleep(3000); continue }
                val src = all[skip % all.size]
                val from = From.Member(src.name)
                onState(KinectLink.AudioState.CONNECTING, from)
                try {
                    // The first chunk can take a while there: opening the mics may upload their firmware.
                    val c = Peers.openStream(src.addr, "/api/kinect/audio/stream", 2000, 30_000)
                        ?: throw EOFException("${src.name} refused the sound stream")
                    conn.set(c)
                    c.readTimeout = 5000
                    val i = DataInputStream(c.inputStream.buffered(16384))
                    var silent = 0
                    var live = false
                    while (on.get()) {
                        val n = i.readUnsignedByte() or (i.readUnsignedByte() shl 8) or (i.readUnsignedByte() shl 16) or (i.readUnsignedByte() shl 24)
                        if (n < 0 || n > 65536) throw EOFException("bad chunk length $n")
                        if (n == 0) { if (++silent == 3) onState(KinectLink.AudioState.SILENT, from); continue }
                        if (raw.size < n * 2) raw = ByteArray(n * 2)
                        if (pcm.size < n) pcm = ShortArray(n)
                        i.readFully(raw, 0, n * 2)
                        for (k in 0 until n) pcm[k] = ((raw[2 * k].toInt() and 0xff) or (raw[2 * k + 1].toInt() shl 8)).toShort()
                        if (silent >= 3 || !live) { onState(KinectLink.AudioState.LIVE, from); live = true; skip = 0 }
                        silent = 0
                        onPcm(pcm, n)
                    }
                } catch (e: Exception) {
                    if (on.get()) {
                        Log.d(TAG, "sound from ${src.name}: $e")
                        onState(KinectLink.AudioState.DOWN, from)
                        skip++
                        SystemClock.sleep(2000)
                    }
                } finally {
                    conn.getAndSet(null)?.let { runCatching { it.disconnect() } }
                }
            }
        }
        return AutoCloseable { on.set(false); conn.getAndSet(null)?.let { c -> thread(isDaemon = true) { runCatching { c.disconnect() } } } }
    }
}
