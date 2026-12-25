package io.github.bogdanr.polyorama.kinect

/**
 * JNI of `libpolykinect.so` (src/main/cpp/kjni.c). One Kinect per process; every call is thread-safe.
 *
 * Streams: depth is raw 11-bit packed, sampled natively into the 160x120 mm grid of the body
 * pipeline; colour (raw Bayer) and IR (raw 10-bit) are only converted when a viewer asks for a frame.
 * The body pipeline publishes one binary record per step (`core/kinect/BodyFrame`).
 */
object KinectNative {
    const val GRID_W = 160
    const val GRID_H = 120
    const val GRID_N = GRID_W * GRID_H
    /** Biggest body record (header + 8 people + 80x60 mask). */
    const val REC_MAX = 32 + 8 * 100 + 80 * 60 / 8
    /** KBF1 + the "KBX2" staples extension (kbody.h KB_REC2_MAX) + "KBL1" (kball.h): what [nativeWaitBody] can return. */
    const val REC2_MAX = REC_MAX + 28 + 8 * ((2 + 2 + 8 + 10 * 24 + 2) + 384 * 6) + 8 + 32 * 8

    const val VIDEO_NONE = 0
    const val VIDEO_RGB = 1
    const val VIDEO_IR = 2

    init { System.loadLibrary("polykinect") }

    @JvmStatic external fun nativeUsbList(): String
    /** camFd < 0: direct mode (libusb enumerates /dev/bus/usb). camera=false: motor only. */
    @JvmStatic external fun nativeOpen(camFd: Int, motorFd: Int, audioFd: Int, motor: Boolean, camera: Boolean): String
    @JvmStatic external fun nativeStart(depth: Boolean, video: Int): String
    @JvmStatic external fun nativeClose(): String
    /** [open, camOpen, depthOn, depthCount, depthFps, depthAgeMs, videoKind, videoCount, videoFps, videoAgeMs, usbErrors] */
    @JvmStatic external fun nativeNumbers(): DoubleArray
    /** [eventThreadCpuPct, depthCallbackMs, videoCallbackMs, bodyStepMs, bodyThreadCpuPct, frameConvertMs] */
    @JvmStatic external fun nativeStages(): DoubleArray
    /** [ok, tiltDeg, motorStatus, ax, ay, az] */
    @JvmStatic external fun nativeAccel(): DoubleArray
    @JvmStatic external fun nativeTilt(degs: Double): String
    @JvmStatic external fun nativeLed(led: Int): String
    @JvmStatic external fun nativeLog(): String

    @JvmStatic external fun nativeSetViewer(on: Boolean)
    /** kind 0 depth, 1 colour, 2 IR; step 1/2/4. Returns w shl 16 or h, 0 = no frame. */
    @JvmStatic external fun nativeFrame(kind: Int, step: Int, out: IntArray): Int
    /**
     * The same frame as NV12 (Y plane then interleaved U,V, `w*h*3/2` bytes) for the hardware
     * H.264 encoder. No ARGB round trip: one colour pixel per 2x2 Bayer block.
     * Returns `w shl 16 or h`, 0 = no frame.
     */
    @JvmStatic external fun nativeFrameNv12(kind: Int, step: Int, out: ByteArray): Int

    @JvmStatic external fun nativeBodyRate(hz: Int)
    /** Ball-sized things ("KBL1", kball.c) in every body record while [on]; returns the cost, ms a frame. */
    @JvmStatic external fun nativeBalls(on: Boolean): Double
    /**
     * Depth read at [hz] frames a second while the stream (and the IR projector) runs on; 0 = every frame
     * (kjni.c sip). Ignored while a viewer, a calibration capture or the depth recorder needs every frame.
     */
    @JvmStatic external fun nativeSip(hz: Int)
    /** [sipHz, windowMs (release to frame, EMA), leadMs, frames, misses] */
    @JvmStatic external fun nativeSipStats(): DoubleArray
    @JvmStatic external fun nativeSetMount(pitchDeg: Float, mountH: Float)
    /** Camera roll, deg (0 = level, 180 = upside down); body tracking v2 1.1. */
    @JvmStatic external fun nativeSetRoll(rollDeg: Float)
    /** Full-resolution windows budget per step, ms (<= 0 off; default 2). */
    @JvmStatic external fun nativeFineBudget(ms: Float)
    /** Foreground margin: 0 fixed 120 mm, 1 depth dependent. */
    @JvmStatic external fun nativeFgMode(mode: Int)
    @JvmStatic external fun nativeFloor2(pitchDeg: Float, rollDeg: Float): Float
    /** The empty room's floor plane as the body steps use it: returns 1 applied, -1 implausible, 0 not yet;
     *  [out] (6) = pitch, roll, height, rms, pitch correction, cells. */
    @JvmStatic external fun nativeFloorState(out: FloatArray): Int
    @JvmStatic external fun nativeLearn()
    @JvmStatic external fun nativeForget()
    /** bit 0 learning, bit 1 has a background. */
    @JvmStatic external fun nativeBgState(): Int
    @JvmStatic external fun nativeGetBackground(out: ShortArray): Boolean
    @JvmStatic external fun nativeSetBackground(bg: ShortArray?)
    /** Waits for a record newer than [afterSeq]; returns its length (0 = timeout). */
    @JvmStatic external fun nativeWaitBody(out: ByteArray, afterSeq: Int, timeoutMs: Int): Int
    @JvmStatic external fun nativeBodySeq(): Int
    /** [validPct, <1, 1-2, 2-3, 3-4, >=4 m] or null without depth. */
    @JvmStatic external fun nativeCoverage(): IntArray?
    @JvmStatic external fun nativeFloor(pitchDeg: Float): Float
    @JvmStatic external fun nativeGrid(out: ShortArray): Int
    /** Raw depth recorder (dev, plan stick-fight SF7): every [every]th packed frame, deflated, into [path]
     *  for [seconds] (<= 300); null or 0 stops. Returns a status line. */
    @JvmStatic external fun nativeDepthRec(path: String?, seconds: Int, every: Int, pitchDeg: Float, mountH: Float, rollDeg: Float): String
    /** [on, frames, dropped, bytes, deflate µs/frame, write µs/frame] */
    @JvmStatic external fun nativeDepthRecState(): LongArray

    // Projector calibration capture (kcal.c): Gray-code stripes seen by the colour camera + averaged depth.
    /** Clears and arms the capture; 0 ok, -1 no memory, -2 no factory registration (capture runs, cells fail). */
    @JvmStatic external fun nativeCalStart(): Int
    @JvmStatic external fun nativeCalStop()
    @JvmStatic external fun nativeCalDepth(on: Boolean)
    @JvmStatic external fun nativeCalDepthFrames(): Int
    /** Slot 0 = pattern, 1 = inverse: the next [frames] colour frames after [skip]. */
    @JvmStatic external fun nativeCalArm(slot: Int, frames: Int, skip: Int)
    @JvmStatic external fun nativeCalGot(slot: Int): Int
    /** Slots -> code bit ([axis] -1: contrast only); returns the pair's 90th percentile contrast (levels). */
    @JvmStatic external fun nativeCalBit(axis: Int, bit: Int): Float
    /** Colour auto exposure + white balance; 0 = ok. */
    @JvmStatic external fun nativeCalAutoExposure(on: Boolean): Int
    /** Room light: [ok, colour mean 0..255, exposure us, colour frames]; ok only while colour runs. */
    @JvmStatic external fun nativeLight(): DoubleArray
    /** [CAL_FIELDS] floats per projector cell (px, py, u, v, d m, pixels); returns the count (< 0 error). */
    @JvmStatic external fun nativeCalCells(nx: Int, ny: Int, minCon: Float, minPx: Int, maxMoveMm: Int, out: FloatArray, stats: IntArray): Int
    /** Quick check: bright spots of slot 0 minus slot 1 (CAL_SPOT_FIELDS floats each: x, y colour cells, peak, area). */
    @JvmStatic external fun nativeCalSpots(minCon: Float, minPx: Int, maxPx: Int, out: FloatArray): Int
    /** Depth of [n] spots: 4 floats each (u, v, d m, pixels; zeros = none); returns how many got one. */
    @JvmStatic external fun nativeCalSpotDepth(spots: FloatArray, n: Int, radius: Float, maxMoveMm: Int, out: FloatArray): Int
    const val CAL_SPOT_FIELDS = 4

    const val CAL_FIELDS = 6

    // Microphones (plan kinect-microphone K1/K2): own libfreenect context, audio subdevice only.
    /** Opens the audio part; [fw] = audios.bin (uploaded when the part is still in its bootloader). */
    /** [micFd]: the audio part's UsbManager fd (Android 14) or -1 (libusb finds it); "REENUMERATE ..." = open its new fd. */
    @JvmStatic external fun nativeAudioOpen(fw: ByteArray?, micFd: Int): String
    @JvmStatic external fun nativeAudioClose(): String
    /** [streaming, samples/s, mic1..4 dBFS, cancelled dBFS, peak dBFS, direction deg (NaN), conf, blocks, n, 0, history...] */
    @JvmStatic external fun nativeAudioStats(): DoubleArray

    // kaudio front end (plan kinect-sound D1): mono mix out for aubio, onsets in, events out.
    /** Mono mix not yet pulled into [out]; start[0] = stream position of out[0]. */
    @JvmStatic external fun nativeAudioPull(out: FloatArray, start: LongArray): Int
    @JvmStatic external fun nativeAudioOnset(pos: Long, strength: Float)
    /** Pending events, [AUDIO_EV_FIELDS] doubles each (see kjni.c). Returns the count. */
    @JvmStatic external fun nativeAudioEvents(out: DoubleArray): Int
    /** [open, level, floor, band, flatness, voice, pos, onsets in, rejected, dropped, busy ms] */
    @JvmStatic external fun nativeAudioFrontState(): DoubleArray
    // dev recorder (plan kinect-sound 0.4)
    @JvmStatic external fun nativeAudioRecStart(seconds: Int): String
    @JvmStatic external fun nativeAudioRecState(): LongArray
    @JvmStatic external fun nativeAudioRecTake(): ByteArray?

    const val AUDIO_EV_FIELDS = 12
}
