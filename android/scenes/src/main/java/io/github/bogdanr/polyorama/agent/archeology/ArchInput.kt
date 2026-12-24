package io.github.bogdanr.polyorama.agent.archeology

import android.os.SystemClock
import io.github.bogdanr.polyorama.core.remote.Key

/**
 * What the remote asks of the artefact on this wall (plan archeology v1): Left/Right turn it,
 * Up/Down zoom it. Presses move a target; the renderer eases towards it (ease-out), so a tap is a
 * smooth step and a held key (auto-repeat) a steady turn. Any thread writes, the GL thread reads.
 */
object ArchInput {
    /** One tap turns 15°; each auto-repeat 6° more (a held key: ~120°/s at 20 repeats/s). */
    private const val TAP_DEG = 15.0
    private const val HOLD_DEG = 6.0
    private const val ZOOM_STEP = 1.25
    /** A drag right across the wall turns this far; one wheel notch zooms this much. */
    private const val DRAG_DEG = 270.0
    private const val WHEEL_STEP = 1.12

    @Volatile var yawDeg = 0.0
    @Volatile var zoom = 1.0
    /** The artefact's turn limit either way (catalog `turn_deg`), 0 = all the way round. */
    @Volatile var turnMaxDeg = 0.0
    /** Last remote input (elapsedRealtime): the slow sway waits after someone used the remote. */
    @Volatile var lastMs = 0L

    /** Bench (`POST /api/archeology/bench`): forced level of detail / texture levels skipped; -1 = auto. */
    @Volatile var benchLod = -1
    @Volatile var benchSkip = -1
    /** Bench: render scale (0.2..1, -1 = auto), MSAA samples (-1 = auto, 0 = none), anisotropy (-1 = auto). */
    @Volatile var benchScale = -1.0
    @Volatile var benchSamples = -1
    @Volatile var benchAniso = -1
    /** Bench: tone levels black/white/gamma overriding the catalog's (NaN = the catalog's). */
    /** Bench feature bits: 1 = cull back faces, 2 = normal map at half size, 4 = no normal map, 8 = no textures,
     *  16 = time the pass exactly (glFinish), 32 = skip the draw call, 64 = a quarter of the triangles,
     *  128 = draw into our own buffer instead of the wall's surface. */
    @Volatile var benchFeat = 0
    @Volatile var benchTone = floatArrayOf(Float.NaN, Float.NaN, Float.NaN)
    /** Set when a pack or the bench changed: the renderer reloads the artefact. */
    @Volatile var reload = false
    /** The renderer's last load and frame facts, for `GET /api/archeology`. */
    @Volatile var stats: Map<String, Any?> = emptyMap()
    /** The renderer's view once a second (head seen, eye, yaw, zoom, detailed frame shown). */
    @Volatile var live: Map<String, Any?> = emptyMap()

    fun key(k: Key, repeat: Int) {
        val step = if (repeat == 0) TAP_DEG else HOLD_DEG
        when (k) {
            Key.LEFT -> yawDeg -= step
            Key.RIGHT -> yawDeg += step
            Key.UP -> zoom = (zoom * ZOOM_STEP).coerceAtMost(io.github.bogdanr.polyorama.core.archeology.ArchView.ZOOM_MAX.toDouble())
            Key.DOWN -> zoom = (zoom / ZOOM_STEP).coerceAtLeast(1.0)
            else -> return
        }
        touched()
    }

    /** The mouse drags the artefact round by its front (plan mouse v1): [share] of the wall's width, + = to the right. */
    fun drag(share: Double) { yawDeg += share * DRAG_DEG; touched() }

    /** The mouse wheel: [notches] up (closer) or down. */
    fun wheel(notches: Double) {
        zoom = (zoom * Math.pow(WHEEL_STEP, notches)).coerceIn(1.0, io.github.bogdanr.polyorama.core.archeology.ArchView.ZOOM_MAX.toDouble())
        touched()
    }

    private fun touched() {
        val lim = turnMaxDeg
        if (lim > 0) yawDeg = yawDeg.coerceIn(-lim, lim)
        lastMs = SystemClock.elapsedRealtime()
    }

    /** A new artefact: facing front, real size. */
    fun reset() {
        yawDeg = 0.0
        zoom = 1.0
    }
}
