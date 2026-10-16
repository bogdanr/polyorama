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

    @JvmStatic external fun nativeBodyRate(hz: Int)
    @JvmStatic external fun nativeSetMount(pitchDeg: Float, mountH: Float)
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

    // Microphones (plan kinect-microphone K1/K2): own libfreenect context, audio subdevice only.
    /** Opens the audio part; [fw] = audios.bin (uploaded when the part is still in its bootloader). */
    @JvmStatic external fun nativeAudioOpen(fw: ByteArray?): String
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
