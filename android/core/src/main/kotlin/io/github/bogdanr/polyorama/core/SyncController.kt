package io.github.bogdanr.polyorama.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Keeps a video player on the [Timeline] (plan v3 5.2), extracted from the 0.4 spike's
 * VideoActivity.control(): small errors are trimmed with the playback speed (±[maxDev], smooth
 * on the H713, v4 0.4), large ones with a seek that aims [seekLeadMs] ahead and learns the
 * real seek latency from where it lands.
 *
 * Pure: the caller measures the error of the frame on screen and applies the returned [Action].
 * Not thread-safe; call it from the player's thread.
 */
class SyncController(
    private val maxDev: Double = 0.01,
    private val tauMs: Double = 3000.0,
    private val deadbandMs: Double = 2.0,
    private val seekAboveMs: Double = 200.0,
    private val settleMs: Long = 1000,
    private val stalledSeekEveryMs: Long = 3000,
    private val speedQuantum: Double = 0.0005,
    initialSeekLeadMs: Double = 300.0,
) {
    sealed interface Action {
        object None : Action
        data class Speed(val speed: Double) : Action
        /** Seek so that the wall shows the timeline position at show time now + [leadMs]. */
        data class Seek(val leadMs: Double) : Action
    }

    var seekLeadMs = initialSeekLeadMs
        private set
    var seeks = 0
        private set
    var speed = 1.0
        private set

    private var lastSeekMs = Long.MIN_VALUE / 2
    private var pendingSeekCheck = false

    /**
     * @param errMs error of the latest frame shown (+ = wall ahead), NaN if none is fresh
     * @param nowMs a monotonic ms clock
     */
    fun update(errMs: Double, nowMs: Long): Action {
        if (errMs.isNaN()) {
            // Nothing on screen yet (or stalled): jump straight to the timeline.
            return if (nowMs - lastSeekMs > stalledSeekEveryMs) seek(nowMs) else Action.None
        }
        if (nowMs - lastSeekMs < settleMs) return Action.None
        if (pendingSeekCheck) {
            // Early landing (e < 0) means the lead was too short, and vice versa.
            seekLeadMs = (seekLeadMs - errMs).coerceIn(0.0, 3000.0)
            pendingSeekCheck = false
        }
        if (abs(errMs) > seekAboveMs) return seek(nowMs)
        val target = if (abs(errMs) < deadbandMs) 1.0 else 1.0 - (errMs / tauMs).coerceIn(-maxDev, maxDev)
        val steps = (1 / speedQuantum).roundToInt() // exact: 1.0 stays 1.0
        val q = (target * steps).roundToInt().toDouble() / steps
        if (q == speed) return Action.None
        speed = q
        return Action.Speed(q)
    }

    private fun seek(nowMs: Long): Action {
        seeks++
        lastSeekMs = nowMs
        pendingSeekCheck = true
        speed = 1.0
        return Action.Seek(seekLeadMs)
    }
}
