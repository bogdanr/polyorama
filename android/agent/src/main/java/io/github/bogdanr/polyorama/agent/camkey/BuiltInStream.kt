package io.github.bogdanr.polyorama.agent.camkey

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.kinect.H264Encoder
import io.github.bogdanr.polyorama.agent.kinect.RtspSource
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The built-in camera as an NVR camera (camera-aware CH6, owner 2026-12-10: "we should still be able to use the
 * camera for the NVR"): `rtsp://<projector>:8555/camera`, H.264 from the hardware encoder, video only (the
 * Kinect's stream has the mics). The camera sits in the projector's front: it sees the picture and whoever
 * stands in front of it. A measuring run (auto align, focus) takes the camera for a few seconds: the stream
 * holds its last picture meanwhile. Runs only while a client watches; [upsideDown] turns it upright.
 */
class BuiltInStream(
    private val upsideDown: () -> Boolean,
    private val lit: () -> Boolean = { false },
    /** Someone in the room by a Kinect of the room: true, false, or null (no Kinect reports). */
    private val kinectRoom: () -> Boolean? = { null },
) : RtspSource {
    override val title = "Polyorama camera"
    override val hasAudio = false
    @Volatile var fps = 0.0; private set

    override fun audio(onPcm: (ShortArray, Int) -> Unit): AutoCloseable = AutoCloseable {}

    override fun video(onAu: (ByteArray) -> Unit, onEnd: () -> Unit): AutoCloseable {
        val on = AtomicBoolean(true)
        thread(name = "cam-h264", isDaemon = true) {
            var enc: H264Encoder? = null
            try {
                val size = ProjectorCamera.liveSize()
                val w = size shr 16; val h = size and 0xffff
                if (size == 0) { AgentLog.add("camera stream: the camera did not open"); return@thread }
                val e = H264Encoder("camera", 1, FPS, KBPS)
                if (!e.start(w, h)) { AgentLog.add("camera stream: no H.264 encoder for ${w}x$h"); return@thread }
                enc = e
                AgentLog.add("camera stream: on (${w}x$h, $FPS fps)")
                val buf = ByteArray(w * h * 3 / 2)
                var next = SystemClock.elapsedRealtime()
                var t0 = next; var n = 0
                var lastWhy: String? = null
                var lastRate = 0
                var seenAt = -HOLD_MS
                val motion = Motion()
                var keyAt = 0L
                var refused = 0
                while (on.get()) {
                    val why = ProjectorCamera.nv12(buf, upsideDown())
                    if (why != null) {
                        if (why != lastWhy) { lastWhy = why; AgentLog.add("camera stream: no frame ($why)") }
                        SystemClock.sleep(if (why == "busy") 200 else 1000); next = SystemClock.elapsedRealtime(); continue
                    }
                    lastWhy = null
                    val aus = e.feed(buf, w, h, e.nextPtsUs())
                    if (e.framesIn == 0L && ++refused % 30 == 0) AgentLog.add("camera stream: the encoder took no frame yet ($refused tries)")
                    for (au in aus) onAu(au)
                    n++
                    // Owner 2026-12-11: someone there with the lamp off = 15 fps; the wall in use (lamp on) or nobody
                    // there = 1 fps. Someone = a Kinect of the room sees them, or this picture moved; kept HOLD_MS.
                    val seen = SystemClock.elapsedRealtime()
                    if (kinectRoom() == true || motion.moved(buf, w, h)) seenAt = seen
                    val on = lit()
                    val busy = !on && seen - seenAt < HOLD_MS
                    val rate = devFps.takeIf { it > 0 } ?: if (busy) FPS else FPS_LIT
                    if (rate != lastRate) {
                        lastRate = rate
                        AgentLog.add("camera stream: $rate fps (" + when { on -> "lamp on"; busy -> "someone there"; else -> "nobody there" } + ")")
                        e.requestKey()
                    }
                    if (rate < FPS && SystemClock.elapsedRealtime() - keyAt >= KEY_MS) { keyAt = SystemClock.elapsedRealtime(); e.requestKey() }
                    next += 1000L / rate
                    val wait = next - SystemClock.elapsedRealtime()
                    if (wait > 0) SystemClock.sleep(wait) else next = SystemClock.elapsedRealtime()
                    val now = SystemClock.elapsedRealtime()
                    if (now - t0 >= 5000) { fps = n * 1000.0 / (now - t0); t0 = now; n = 0 }
                }
            } catch (x: Throwable) {
                AgentLog.add("camera stream: ${x.javaClass.simpleName}: ${x.message}")
            } finally {
                enc?.stop()
                fps = 0.0
                AgentLog.add("camera stream: off")
                onEnd()
            }
        }
        return AutoCloseable { on.set(false) }
    }

    companion object {
        const val FPS = 15
        /** Measurements only (`POST /api/dev/camera/fps?n=`): a fixed rate, 0 = the rule. */
        @Volatile var devFps = 0
        const val FPS_LIT = 1
        /** After the last sign of someone, full rate this long. */
        const val HOLD_MS = 60_000L
        /** At [FPS_LIT], a keyframe this often: a viewer joining sees a picture within it. */
        const val KEY_MS = 2_000L
        const val KBPS = 1000
        const val PORT = 8555
    }
}

/**
 * Movement in the camera's picture (CH6): every 8th pixel of every 8th row of the luma, against the frame before.
 * Moved = more than [SHARE] of those samples changed by more than [STEP] levels. Light that shifts slowly (the
 * automatic exposure) changes all of them a little, a person a part of them a lot. ~4800 samples a frame.
 */
class Motion {
    private var last: ByteArray? = null

    fun moved(nv12: ByteArray, w: Int, h: Int): Boolean {
        val n = (w / 8) * (h / 8)
        val cur = ByteArray(n)
        var i = 0
        for (y in 0 until h step 8) for (x in 0 until w step 8) { if (i < n) cur[i++] = nv12[y * w + x] }
        val prev = last
        last = cur
        if (prev == null || prev.size != n) return false
        var changed = 0
        for (k in 0 until n) if (kotlin.math.abs((cur[k].toInt() and 0xff) - (prev[k].toInt() and 0xff)) > STEP) changed++
        return changed > n * SHARE
    }

    private companion object {
        const val STEP = 24
        const val SHARE = 0.01
    }
}
