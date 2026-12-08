package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Sys
import java.io.File

/**
 * The HY450's built-in camera (UVC "HD camera", `/dev/video0`, YUYV 640 × 480, picture rotated
 * 180°), for the camera keystone and autofocus (plan camera-keystone-focus CK6). Opened on demand,
 * kept streaming between grabs (a grab costs its settle + averaged frames, ~36 ms each), closed after
 * [IDLE_MS]. The vendor's `com.hysd.vafocus` opens it too, only for its own runs, which we keep off.
 *
 * Exposure is manual ([EXPOSURE]): the hidden sensor gain still moves, so every measure we take is a
 * ratio of frames grabbed together (pattern vs inverse, fine vs coarse), never an absolute level.
 */
object ProjectorCamera {
    const val PATH = "/dev/video0"
    const val W = 640
    const val H = 480
    /** V4L2 controls (UVC): auto exposure (1 = manual), absolute exposure. */
    const val AUTO_EXPOSURE = 0x009a0901
    const val EXPOSURE = 0x009a0902
    private const val IDLE_MS = 30_000L

    private val loaded by lazy { runCatching { System.loadLibrary("pcam") }.onFailure { AgentLog.add("camera: native library: ${it.message}") }.isSuccess }
    private var handle = 0L
    private var size = 0
    private var lastUse = 0L
    private var closer: Thread? = null

    /** Only the HY450 has one (the HY300 has neither camera nor focus motor). */
    fun present(): Boolean = Sys.HY450 && File(PATH).exists()

    @JvmStatic private external fun nOpen(path: String): Long
    @JvmStatic private external fun nInfo(h: Long): String
    @JvmStatic private external fun nSetCtrl(h: Long, id: Int, v: Int): Int
    @JvmStatic private external fun nStart(h: Long, w: Int, hh: Int): Int
    @JvmStatic private external fun nGrab(h: Long, skip: Int, n: Int, out: FloatArray, means: FloatArray?): Int
    @JvmStatic private external fun nFlush(h: Long): Int
    @JvmStatic private external fun nNext(h: Long, out: FloatArray, ts: LongArray): Int
    @JvmStatic private external fun nClose(h: Long)

    /** [t]: when the camera took it (ns, [System.nanoTime]'s clock), 0 where unknown. */
    class Frame(val w: Int, val h: Int, val luma: FloatArray, val means: FloatArray, val ms: Long, val t: Long = 0)

    @Synchronized
    private fun open(): String? {
        if (handle > 0) return null
        if (!present()) return "no camera"
        if (!loaded) return "camera library not loaded"
        val h = nOpen(PATH)
        if (h <= 0) return "open $PATH: errno ${-h}"
        handle = h
        val s = nStart(h, W, H)
        if (s < 0) { nClose(h); handle = 0; return "stream: errno ${-s}" }
        size = s
        AgentLog.add("camera: streaming ${s shr 16}x${s and 0xffff}")
        startCloser()
        return null
    }

    private fun startCloser() {
        if (closer?.isAlive == true) return
        closer = Thread({
            while (true) {
                Thread.sleep(5_000)
                synchronized(this) {
                    if (handle > 0 && System.currentTimeMillis() - lastUse > IDLE_MS) { nClose(handle); handle = 0; exposureSet = null; AgentLog.add("camera: closed (idle)") }
                    if (handle == 0L) return@Thread
                }
            }
        }, "camera-idle").apply { isDaemon = true; start() }
    }

    /** Lets go of the device now (the vendor's camera keystone opens it for its own run). */
    @Synchronized
    fun close() { if (handle > 0) { nClose(handle); handle = 0; exposureSet = null; AgentLog.add("camera: closed (handed over)") } }

    @Synchronized
    fun info(): String { open()?.let { return it }; lastUse = System.currentTimeMillis(); return nInfo(handle) }

    /** Sets a control; null = done, else why not. */
    @Synchronized
    fun set(id: Int, value: Int): String? {
        open()?.let { return it }
        lastUse = System.currentTimeMillis()
        val r = nSetCtrl(handle, id, value)
        return if (r == 0) null else "control %08x = %d: errno %d".format(id, value, -r)
    }

    /**
     * Manual exposure at [value] (the spike: 313 in a dim room, 80 in daylight). Set only when it
     * changes, retried once: while streaming the camera sometimes stalls a control write (EPIPE, p1
     * 2026-11-05).
     */
    @Synchronized
    fun exposure(value: Int): String? {
        if (handle > 0 && exposureSet == value) return null
        // HY450C (Realtek 0bda:5803): the mode itself cannot be set (EACCES); the time still may.
        fun once() = set(AUTO_EXPOSURE, 1)?.takeUnless { it.endsWith("errno 13") } ?: set(EXPOSURE, value)
        // A failed write can leave the camera stalled (p3 2026-12-04: EOVERFLOW, then EPIPE on every retry on the
        // same handle): the retry goes to a freshly opened one.
        val why = once()?.let { close(); Thread.sleep(40); once() }
        exposureSet = if (why == null) value else null
        return why
    }
    private var exposureSet: Int? = null

    /** Drops the frames already queued (exposed before the pattern changed); how many. */
    @Synchronized
    fun flush(): Int { if (open() != null) return 0; return nFlush(handle) }

    /** Drops [skip] frames, averages [n]. */
    @Synchronized
    fun grab(skip: Int, n: Int): Result<Frame> {
        open()?.let { return Result.failure(IllegalStateException(it)) }
        val w = size shr 16; val h = size and 0xffff
        val out = FloatArray(w * h); val means = FloatArray(skip + n)
        val t = System.currentTimeMillis()
        val r = nGrab(handle, skip, n, out, means)
        lastUse = System.currentTimeMillis()
        if (r != 0) {
            nClose(handle); handle = 0; exposureSet = null // a dead stream (unplugged, vendor app took it): reopen next time
            return Result.failure(IllegalStateException("grab: errno ${-r}"))
        }
        return Result.success(Frame(w, h, out, means, lastUse - t))
    }

    /**
     * The next frame as it comes, with its capture time (autofocus reads every frame while the lens moves,
     * plan focus-v2). [into] is reused when it has the right size.
     */
    @Synchronized
    fun next(into: FloatArray? = null): Result<Frame> {
        open()?.let { return Result.failure(IllegalStateException(it)) }
        val w = size shr 16; val h = size and 0xffff
        val out = into?.takeIf { it.size == w * h } ?: FloatArray(w * h)
        val ts = LongArray(1)
        val t0 = System.currentTimeMillis()
        val r = nNext(handle, out, ts)
        lastUse = System.currentTimeMillis()
        if (r != 0) {
            nClose(handle); handle = 0; exposureSet = null
            return Result.failure(IllegalStateException("frame: errno ${-r}"))
        }
        return Result.success(Frame(w, h, out, FloatArray(0), lastUse - t0, ts[0]))
    }

    /**
     * One frame once the picture stopped changing: single frames until the mean moved less than
     * [STEADY] of the change so far (at least [min] frames, at most [max]). The camera sees a new
     * pattern 2-4 frames after it is drawn (rolling shutter + its own pipeline). The answer's
     * [Frame.means] holds every frame's mean, its [Frame.ms] the whole wait.
     */
    fun grabSettled(min: Int = 2, max: Int = 8, steady: Float = STEADY): Result<Frame> {
        val t = System.currentTimeMillis()
        val means = mutableListOf<Float>()
        var last: Frame? = null
        for (k in 0 until max) {
            val f = grab(0, 1).getOrElse { return Result.failure(it) }
            means += f.means[0]; last = f
            if (k + 1 >= min && k >= 1) {
                val step = kotlin.math.abs(means[k] - means[k - 1]); val total = kotlin.math.abs(means[k] - means[0])
                if (total > 1f && step <= steady * total) break
                if (k >= 3 && total <= 1f && step <= 0.5f) break // nothing changed (the same pattern again)
            }
        }
        val f = last!!
        return Result.success(Frame(f.w, f.h, f.luma, means.toFloatArray(), System.currentTimeMillis() - t))
    }
    private const val STEADY = 0.05f

    /** 16-bit PGM (big-endian, value × 256), like the spike's averaged grabs. */
    fun pgm16(f: Frame): ByteArray {
        val head = "P5\n${f.w} ${f.h}\n65535\n".toByteArray()
        val out = ByteArray(head.size + f.w * f.h * 2)
        System.arraycopy(head, 0, out, 0, head.size)
        var o = head.size
        for (v in f.luma) { val q = (v * 256).toInt().coerceIn(0, 65535); out[o++] = (q shr 8).toByte(); out[o++] = q.toByte() }
        return out
    }
}
