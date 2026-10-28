package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * One hardware H.264 encoder, many readers (plan kinect-nvr-camera v4 2.3).
 *
 * The `:kinect` process owns the camera, so the encoder lives here too: a single capture thread
 * pulls NV12 frames, feeds [H264Encoder] and fans the access units out to every reader (RTSP
 * clients, and later anything else). A second reader never starts a second encoder — that is what
 * makes the Frigate "record" and "audio" roles affordable.
 *
 * A reader that cannot keep up is disconnected rather than skipped: dropping a P-frame would
 * corrupt its picture until the next keyframe, so a reconnect (which starts on a keyframe) is the
 * honest failure. The encoder only runs while at least one reader is attached.
 */
object CameraStream {
    private const val TAG = "polyorama-h264"
    private const val QUEUE = 32

    /** What a reader asked for. A later reader with a different config reconfigures the encoder. */
    data class Cfg(val kind: String, val step: Int, val fps: Int, val kbps: Int)

    private class Reader(
        val id: Int,
        val sink: (ByteArray) -> Boolean,
    ) {
        val queue = ArrayBlockingQueue<ByteArray>(QUEUE)
        val alive = AtomicBoolean(true)
        var thread: Thread? = null
        var sent = 0L
    }

    private val readers = CopyOnWriteArrayList<Reader>()
    private var nextId = 1
    private var cfg: Cfg? = null
    private var capture: Thread? = null
    private var encoder: H264Encoder? = null
    private var nv12 = ByteArray(0)
    private var lastError = ""

    @Volatile private var running = false
    @Volatile var frames = 0L; private set
    @Volatile var units = 0L; private set
    @Volatile var fps = 0.0; private set
    @Volatile var kbps = 0.0; private set

    /** Adds a reader; returns its id. [sink] returns false when the peer is gone. */
    @Synchronized
    fun subscribe(kind: String, w: Int, fps: Int, kbps: Int, sink: (ByteArray) -> Boolean): Int {
        val step = when {
            w >= 640 -> 1
            w >= 320 -> 2
            else -> 4
        }
        val want = Cfg(if (kind == "ir") "ir" else "rgb", step, fps.coerceIn(1, 30), kbps.coerceIn(100, 8000))
        val r = Reader(nextId++, sink)
        readers.add(r)
        r.thread = thread(name = "cam-writer-${r.id}", isDaemon = true) {
            try {
                while (r.alive.get()) {
                    val au = r.queue.poll(1, java.util.concurrent.TimeUnit.SECONDS) ?: continue
                    if (!r.sink(au)) break
                    r.sent++
                }
            } catch (e: Exception) {
                Log.d(TAG, "reader ${r.id} out: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                r.alive.set(false)
                r.queue.clear()
                Log.i(TAG, "reader ${r.id} gone after ${r.sent} units")
            }
        }
        if (cfg != want) {
            if (cfg != null) Log.i(TAG, "reconfiguring encoder: $cfg -> $want (readers resync on the next keyframe)")
            cfg = want
            restartCapture()
        }
        Log.i(TAG, "reader ${r.id} in ($want), ${readers.size} readers")
        return r.id
    }

    @Synchronized
    fun unsubscribe(id: Int) {
        val r = readers.firstOrNull { it.id == id } ?: return
        readers.remove(r)
        r.alive.set(false)
        r.queue.clear()
        r.thread?.interrupt()
        if (readers.isEmpty()) stopCapture()
        Log.i(TAG, "reader $id out, ${readers.size} left")
    }

    /** Drops a reader that fell behind (its queue filled): it must reconnect for a keyframe. */
    private fun drop(r: Reader, why: String) {
        if (r.alive.compareAndSet(true, false)) {
            Log.w(TAG, "reader ${r.id} dropped: $why")
            r.queue.clear()
        }
    }

    @Synchronized
    private fun restartCapture() {
        stopCapture()
        startCapture()
    }

    private fun startCapture() {
        val c = cfg ?: return
        val enc = H264Encoder(c.kind, c.step, c.fps, c.kbps)
        val w = if (c.kind == "ir") 640 / c.step else 640 / c.step
        val h = if (c.kind == "ir") 488 / c.step else 480 / c.step
        if (!enc.start(w, h)) {
            lastError = "no H.264 encoder accepted ${w}x$h"
            Log.e(TAG, lastError)
            // Tell every reader: closing their sink makes them reconnect and retry.
            for (r in readers) drop(r, lastError)
            return
        }
        encoder = enc
        nv12 = ByteArray(w * h * 3 / 2)
        running = true
        lastError = ""
        capture = thread(name = "cam-capture", isDaemon = true) {
            val frameMs = 1000L / c.fps
            var next = SystemClock.elapsedRealtime()
            var t0 = SystemClock.elapsedRealtime()
            var n0 = units
            var bytes = 0L
            try {
                while (running) {
                    val wh = KinectHost.frameNv12(c.kind, w, nv12, 5000)
                    if (wh == 0) {
                        if (!running) break
                        SystemClock.sleep(200)
                        next = SystemClock.elapsedRealtime()
                        continue
                    }
                    val sw = wh ushr 16
                    val sh = wh and 0xffff
                    val aus = enc.feed(nv12, sw, sh, enc.nextPtsUs())
                    if (aus.isNotEmpty()) {
                        KinectHost.noteStreamFrame()
                        frames++
                        for (au in aus) {
                            units++
                            bytes += au.size
                            for (r in readers) {
                                if (!r.alive.get()) continue
                                if (!r.queue.offer(au)) drop(r, "queue full (slow reader)")
                            }
                        }
                    }
                    next += frameMs
                    val wait = next - SystemClock.elapsedRealtime()
                    if (wait > 0) SystemClock.sleep(wait) else next = SystemClock.elapsedRealtime()
                    val now = SystemClock.elapsedRealtime()
                    if (now - t0 >= 5000) {
                        fps = (units - n0) * 1000.0 / (now - t0)
                        kbps = bytes * 8.0 / (now - t0)
                        t0 = now; n0 = units; bytes = 0
                    }
                }
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                Log.w(TAG, "capture: $lastError")
            } finally {
                Log.i(TAG, "capture out (${enc.framesIn} frames in, ${enc.unitsOut} units out)")
            }
        }
        Log.i(TAG, "capture in: $c")
    }

    @Synchronized
    private fun stopCapture() {
        running = false
        capture?.interrupt()
        capture = null
        encoder?.stop()
        encoder = null
        fps = 0.0
        kbps = 0.0
    }

    fun state(): Map<String, Any> = buildMap {
        put("readers", readers.size)
        put("encoder", encoder?.codecName ?: "")
        cfg?.let {
            put("kind", it.kind)
            put("fps_target", it.fps)
            put("kbps_target", it.kbps)
        }
        put("fps", Math.round(fps * 10) / 10.0)
        put("kbps", Math.round(kbps))
        put("frames", frames)
        put("units", units)
        if (lastError.isNotEmpty()) put("error", lastError)
    }
}
