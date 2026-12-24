package io.github.bogdanr.polyorama.core.photos

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The "Galerie" scene's rules (photo gallery plan v1 phase 2), pure so the host tests cover them:
 * option values, change timing, and where frames go on one picture of [w] x [h] px (y up, as
 * `gl_FragCoord`). No picture lights and no labels (owner, 2026-10-16): only the frames.
 */
object Gallery {
    /** The `collection` option for the whole library (random per wall, plan v1 D4). */
    const val ALL = "all"

    /**
     * The home has a photo server (Immich); set by the agent. Without one the photo collections are not offered,
     * and one picked earlier shows the built-in art (owner 2026-12-24: most homes will never have Immich).
     */
    @Volatile var hasPhotos = true

    /** The collection to show for [slot]: itself, or the first art collection when it needs the photo server and there is none. */
    fun shown(slot: String): String =
        if (hasPhotos || io.github.bogdanr.polyorama.core.gallery.ArtShelf.isSlot(slot)) slot
        else io.github.bogdanr.polyorama.core.gallery.ArtShelf.SLOTS.first()

    /** How often each wall changes a frame, on average (what a viewer of one wall sees). */
    fun intervalMs(pace: String): Long = when (pace) { "rare" -> 60_000L; "often" -> 12_000L; else -> 25_000L }

    /**
     * Time between two changes in the whole cluster. Changes are one frame at a time across all
     * walls, so with [walls] walls each wall gets one every `walls` changes: the cluster step is
     * the per-wall pace divided by the walls (one wall at 25 s: 25 s; three walls: 8.3 s each,
     * so every wall still changes about every 25 s). Never under [MIN_STEP_MS]: one change
     * (dim + cross-fade, ~3.8 s) is done before the next starts, and walls alternate.
     */
    fun clusterIntervalMs(pace: String, walls: Int): Long = max(MIN_STEP_MS, intervalMs(pace) / walls.coerceAtLeast(1))

    const val MIN_STEP_MS = 4_000L

    /**
     * Art collections (art gallery plan): a work hangs for the collection's own pace ([paceS],
     * "normal"), longer or shorter by the scene's `pace`. Per wall, like [intervalMs].
     */
    fun artIntervalMs(pace: String, paceS: Int): Long =
        (paceS.coerceAtLeast(10) * 1000L * when (pace) { "rare" -> 2.0; "often" -> 0.4; else -> 1.0 }).toLong()

    /** [clusterIntervalMs] for a per-wall interval of [perWallMs]. */
    fun clusterStepMs(perWallMs: Long, walls: Int): Long = max(MIN_STEP_MS, perWallMs / walls.coerceAtLeast(1))

    /** An art work changes by fading out completely, then the next one fades in (frames differ in size). */
    const val ART_FADE_S = 3.2

    fun frameCount(option: String): Int = when (option) { "few" -> 3; "many" -> 7; else -> 5 }

    fun brightness(option: String): Float = when (option) { "low" -> 0.62f; "high" -> 1.0f; else -> 0.84f }

    /** A change, relative to its instant: the light dims [DIM_LEAD_S] before, the photos cross over [XFADE_S]. */
    const val DIM_LEAD_S = 1.6
    const val XFADE_S = 2.2
    /** Light while a frame changes (fraction of full), and how fast it follows (time constant). */
    const val DIM_LEVEL = 0.2
    const val LIGHT_TAU_S = 0.45
    /** A frame that appears for the first time fades in over this long. */
    const val APPEAR_S = 1.4

    data class Rect(val x: Int, val y: Int, val w: Int, val h: Int) {
        val right get() = x + w
        val top get() = y + h
        fun overlaps(o: Rect) = x < o.right && o.x < right && y < o.top && o.y < top
    }

    /**
     * One frame on the picture. [outer] = moulding edge, [photo] = the visible photo inside the mat
     * (crop to its aspect).
     */
    data class Frame(val outer: Rect, val photo: Rect, val mould: Int, val mat: Int, val slip: Int = 0) {
        val photoAspect get() = photo.w.toFloat() / photo.h
    }

    /** Moulding and mat widths for a frame whose short side is [short] px. */
    fun insets(short: Float): Pair<Int, Int> =
        (short * 0.055f).coerceIn(7f, 24f).roundToInt() to (short * 0.11f).coerceIn(10f, 44f).roundToInt()

    /**
     * The frames of one picture: the salon hang ([Salon.layout], wall units) scaled to fit [w] x [h]
     * and centred (a vertical projector gets the same hang, smaller, so every wall still has
     * [count] frames and the shared change schedule holds). [mirror] flips it (odd walls).
     */
    fun frames(count: Int, mirror: Boolean, w: Int, h: Int): List<Frame> {
        if (w <= 0 || h <= 0) return emptyList()
        val k = min(w / Salon.WALL_W, h / Salon.WALL_H)
        val ox = (w - Salon.WALL_W * k) / 2
        val oy = (h - Salon.WALL_H * k) / 2
        val slots = Salon.layout(count, mirror)
        val outers = slots.map { s ->
            val r = s.rect
            val x0 = (ox + r.x * k).roundToInt(); val y0 = (oy + r.y * k).roundToInt()
            Rect(x0, y0, (ox + r.right * k).roundToInt() - x0, (oy + r.top * k).roundToInt() - y0)
        }
        return outers.map { o ->
            val (m, mat) = insets(min(o.w, o.h).toFloat())
            val inset = m + mat
            Frame(o, Rect(o.x + inset, o.y + inset, max(1, o.w - 2 * inset), max(1, o.h - 2 * inset)), m, mat)
        }
    }

    /**
     * A placed art work on the picture (art gallery plan): [frame] as for photos, [label] the
     * label's box in picture px (beside: its bottom on the frame's bottom; [labelBelow]: its top
     * under the frame), [scale] = picture px per wall unit (text sizes follow it).
     */
    data class ArtFrame(val frame: Frame, val label: Rect?, val labelBelow: Boolean, val scale: Float, val clamped: Boolean)

    /**
     * Work [i] of [count] on a [w] x [h] picture ([Hang.place] scaled and centred like [frames]).
     * [realWidthCm] > 0 with [pictureWidthCm] > 0: the work at its real width. [eyeLine]: the
     * works' centre as a fraction of the picture's height from its bottom (null = the default eye line).
     */
    fun artFrame(count: Int, i: Int, aspect: Float, mould: Float, mat: Float, label: Boolean, labelScale: Float,
                 w: Int, h: Int, realWidthCm: Double = 0.0, pictureWidthCm: Double = 0.0, maxH: Float = Hang.MAX_H,
                 slip: Float = 0f, eyeLine: Float? = null): ArtFrame {
        val k = min(w / Salon.WALL_W, h / Salon.WALL_H)
        val ox = (w - Salon.WALL_W * k) / 2
        val oy = (h - Salon.WALL_H * k) / 2
        val realW = if (realWidthCm > 0 && pictureWidthCm > 0 && k > 0) (realWidthCm * w / pictureWidthCm / k).toFloat() else 0f
        val eyeY = eyeLine?.let { (it * h - oy) / k } ?: (Salon.WALL_H * Hang.EYE_LINE)
        val s = Hang.place(count, i, aspect, mould, mat, label, labelScale, realW, maxH, slip, eyeY)
        fun px(r: Hang.Rect): Rect {
            val x0 = (ox + r.x * k).roundToInt(); val y0 = (oy + r.y * k).roundToInt()
            return Rect(x0, y0, max(1, (ox + r.right * k).roundToInt() - x0), max(1, (oy + r.top * k).roundToInt() - y0))
        }
        val o = px(s.outer)
        val m = (s.mould * k).roundToInt()
        val mt = (s.mat * k).roundToInt()
        val sl = (s.slip * k).roundToInt()
        val inset = m + mt + sl
        val f = Frame(o, Rect(o.x + inset, o.y + inset, max(1, o.w - 2 * inset), max(1, o.h - 2 * inset)), m, mt, sl)
        return ArtFrame(f, s.label?.let { px(it) }, s.labelBelow, k, s.clamped)
    }

    /** The longest side an art work is shown at with [count] per wall on a [w] x [h] picture. */
    fun largestArtPx(count: Int, w: Int, h: Int, maxH: Float = Hang.MAX_H): Int =
        (Hang.largestPhoto(count, maxH) * min(w / Salon.WALL_W, h / Salon.WALL_H)).roundToInt()

    /** The longest side a photo is shown at on a [w] x [h] picture: what the loader decodes for. */
    fun largestPhotoPx(count: Int, w: Int, h: Int): Int =
        frames(count, false, w, h).maxOfOrNull { max(it.photo.w, it.photo.h) } ?: 0

    /** The single frame that carries a message (not configured, empty, offline), centred. */
    fun messageFrame(w: Int, h: Int): Frame {
        val k = min(w / Salon.WALL_W, h / Salon.WALL_H)
        val ow = (600 * k).roundToInt(); val oh = (400 * k).roundToInt()
        val o = Rect((w - ow) / 2, ((h - oh) * 0.52f).roundToInt(), ow, oh)
        val (m, mat) = insets(min(ow, oh).toFloat())
        val inset = m + mat
        return Frame(o, Rect(o.x + inset, o.y + inset, ow - 2 * inset, oh - 2 * inset), m, mat)
    }

    /**
     * This wall's photos: its deal of the shuffled list ([PhotoSelection.deal], no photo on two
     * walls). A collection with fewer photos than walls is shared instead, each wall starting at
     * a different place, so no wall stays empty.
     */
    fun share(ids: List<String>, seed: Long, walls: Int, wall: Int): List<String> =
        if (ids.size >= walls) PhotoSelection.deal(ids, seed, walls, wall)
        else PhotoSelection.shuffle(ids, seed).let { s -> if (s.isEmpty()) s else s.drop(wall % s.size) + s.take(wall % s.size) }
}
