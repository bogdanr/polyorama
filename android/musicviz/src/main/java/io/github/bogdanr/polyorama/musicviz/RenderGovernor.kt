package io.github.bogdanr.polyorama.musicviz

/**
 * Pure policies of [Visualizer] (no Android, no GL: unit-tested on the host).
 *
 * Why: uncapped projectM benches took the projector's CPU from 67 to 84-88 degC in minutes (trip
 * points 70/90 degC, plan kinect-instruments-v5 M0.4). The visualizer must cap its frame rate and
 * give quality back on its own when the unit heats up, then take it again once it has cooled.
 */

/**
 * Temperature step-down. At or above [Visualizer.Thermal.stepDownC] it drops one quality level
 * at once, then one more every [Visualizer.Thermal.holdMs] while still hot (the drop needs time
 * to show in the temperature). At or above [Visualizer.Thermal.hotC] the frame rate is also
 * capped to [Visualizer.Thermal.hotFps] until the temperature is back under stepDownC. Below
 * [Visualizer.Thermal.recoverC] for [Visualizer.Thermal.recoverHoldMs] it gives one level back,
 * then one per recoverHoldMs. Between recoverC and stepDownC nothing changes (hysteresis).
 */
class ThermalPolicy(private val cfg: Visualizer.Thermal) {
    /** Quality levels below the one the owner chose. */
    var drop = 0
        private set
    /** Frame rate capped to [Visualizer.Thermal.hotFps]. */
    var hot = false
        private set
    private var lastChangeMs = Long.MIN_VALUE / 2
    private var coolSinceMs = -1L

    /** [maxDrop]: levels that exist below the chosen quality. True when [drop] or [hot] changed. */
    fun update(nowMs: Long, tempC: Double, maxDrop: Int): Boolean {
        val d0 = drop
        val h0 = hot
        if (tempC >= cfg.hotC) hot = true else if (tempC < cfg.stepDownC) hot = false
        when {
            tempC >= cfg.stepDownC -> {
                coolSinceMs = -1
                if (drop < maxDrop && nowMs - lastChangeMs >= cfg.holdMs) {
                    drop++
                    lastChangeMs = nowMs
                }
            }
            tempC < cfg.recoverC -> {
                if (coolSinceMs < 0) coolSinceMs = nowMs
                if (drop > 0 && nowMs - coolSinceMs >= cfg.recoverHoldMs &&
                    nowMs - lastChangeMs >= cfg.recoverHoldMs
                ) {
                    drop--
                    lastChangeMs = nowMs
                }
            }
            else -> coolSinceMs = -1
        }
        drop = drop.coerceIn(0, maxDrop.coerceAtLeast(0))
        return d0 != drop || h0 != hot
    }
}

/**
 * Frame-rate cap for a renderer whose host may call it more often than wanted (a GLSurfaceView
 * in continuous mode runs at the display's 60 Hz). [waitNs] says how long to hold the next frame
 * so frames start about 1/fps apart; [slackNs] keeps a host that already paces at fps (Choreographer
 * every 2nd vsync, with jitter) from being delayed by a vsync.
 */
class FramePacer(fps: Int, private val slackNs: Long = 2_000_000L) {
    @Volatile var fps: Int = fps.coerceAtLeast(1)
        set(v) { field = v.coerceAtLeast(1) }
    val periodNs: Long get() = 1_000_000_000L / fps
    private var lastStartNs = 0L

    fun waitNs(nowNs: Long): Long {
        if (lastStartNs == 0L) return 0L
        return (lastStartNs + periodNs - slackNs - nowNs).coerceAtLeast(0L)
    }

    fun started(nowNs: Long) {
        lastStartNs = nowNs
    }
}
