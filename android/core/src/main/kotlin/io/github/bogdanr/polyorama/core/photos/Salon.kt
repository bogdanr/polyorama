package io.github.bogdanr.polyorama.core.photos

/**
 * Frames on a wall (photo gallery plan v1 D1/D5, 1.3), pure geometry in world units: one wall is
 * [WALL_W] x [WALL_H], origin bottom-left, y up (as the scene renderer).
 *
 * "Salon" hang: 3..7 frames of mixed sizes (landscape 3:2, portrait 2:3, square), centred on a
 * shared eye line so the frames line up across walls. Each slot's rectangle is the outer edge of
 * the frame (moulding + mat + photo); the renderer insets the photo itself.
 */
object Salon {
    const val WALL_W = 1280f
    const val WALL_H = 720f
    const val MIN_FRAMES = 3
    const val MAX_FRAMES = 7
    /** Space kept free at the wall's edges (a frame never touches the seam to the next wall). */
    const val MARGIN = 32f
    /** Smallest gap between two frames. */
    const val GAP = 20f

    enum class Shape(val aspect: Float) { LANDSCAPE(1.5f), PORTRAIT(2f / 3f), SQUARE(1f) }

    data class Rect(val x: Float, val y: Float, val w: Float, val h: Float) {
        val right get() = x + w
        val top get() = y + h
        val aspect get() = w / h
    }

    data class Slot(val rect: Rect, val shape: Shape)

    private class T(val cx: Float, val cy: Float, val w: Float, val h: Float, val shape: Shape)

    private fun l(cx: Float, cy: Float, w: Float) = T(cx, cy, w, w / 1.5f, Shape.LANDSCAPE)
    private fun p(cx: Float, cy: Float, h: Float) = T(cx, cy, h * 2f / 3f, h, Shape.PORTRAIT)
    private fun s(cx: Float, cy: Float, w: Float) = T(cx, cy, w, w, Shape.SQUARE)

    /** Arrangements around (0, eye line); centred horizontally by [layout]. */
    private val TEMPLATES: Map<Int, List<T>> = mapOf(
        3 to listOf(p(-330f, 0f, 360f), l(0f, 0f, 360f), p(330f, 0f, 360f)),
        4 to listOf(p(-400f, 0f, 360f), l(-60f, 0f, 390f), s(250f, 90f, 160f), s(250f, -90f, 160f)),
        5 to listOf(s(-480f, 90f, 150f), s(-480f, -90f, 150f), l(-160f, 0f, 390f), p(180f, 0f, 360f), p(450f, 0f, 300f)),
        6 to listOf(s(-470f, 95f, 150f), s(-470f, -95f, 150f), l(-150f, 0f, 390f), l(180f, 85f, 225f), l(180f, -85f, 225f), p(460f, 0f, 330f)),
        7 to listOf(s(-490f, 95f, 140f), s(-490f, -95f, 140f), p(-290f, 0f, 300f), l(30f, 0f, 360f),
            l(330f, 85f, 200f), l(330f, -85f, 200f), p(540f, 0f, 240f)),
    )

    /**
     * The frames of one wall. [count] is clamped to 3..7; [mirror] flips the hang left/right (walls
     * alternate so the room doesn't repeat itself); [eyeLine] is the height of the frames' centre
     * line as a fraction of the wall (the same on every wall).
     */
    fun layout(count: Int, mirror: Boolean = false, eyeLine: Float = 0.52f): List<Slot> {
        val t = TEMPLATES.getValue(count.coerceIn(MIN_FRAMES, MAX_FRAMES))
        val minX = t.minOf { it.cx - it.w / 2 }
        val maxX = t.maxOf { it.cx + it.w / 2 }
        val shift = -(minX + maxX) / 2
        val cy = WALL_H * eyeLine
        return t.map { e ->
            val cx = WALL_W / 2 + (if (mirror) -(e.cx + shift) else e.cx + shift)
            Slot(Rect(cx - e.w / 2, cy + e.cy - e.h / 2, e.w, e.h), e.shape)
        }
    }

    /** A face from Immich, normalised to the photo: 0..1, origin top-left (image space). */
    data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
        val w get() = x2 - x1
        val h get() = y2 - y1
        val cx get() = (x1 + x2) / 2
        val cy get() = (y1 + y2) / 2
        val area get() = w * h

        companion object {
            /** From an Immich face record (`boundingBoxX1..Y2` in `imageWidth x imageHeight` pixels). */
            fun of(x1: Int, y1: Int, x2: Int, y2: Int, imageW: Int, imageH: Int): Box? {
                if (imageW <= 0 || imageH <= 0 || x2 <= x1 || y2 <= y1) return null
                return Box((x1.toFloat() / imageW).coerceIn(0f, 1f), (y1.toFloat() / imageH).coerceIn(0f, 1f),
                    (x2.toFloat() / imageW).coerceIn(0f, 1f), (y2.toFloat() / imageH).coerceIn(0f, 1f))
            }
        }
    }

    /** Part of the photo to show, normalised 0..1 like [Box] (u along the width, v down). */
    data class Crop(val u0: Float, val v0: Float, val u1: Float, val v1: Float)

    /**
     * The largest crop of aspect [targetAspect] (w/h) out of a photo of aspect [photoAspect] that
     * keeps the faces (D5): centred on all faces if they fit, else on the largest one, with the
     * faces a little above the middle (head room, as a photographer frames). No faces: centred.
     */
    fun crop(photoAspect: Float, targetAspect: Float, faces: List<Box> = emptyList()): Crop {
        require(photoAspect > 0 && targetAspect > 0)
        // Crop size as a fraction of the photo's width (cw) and height (ch).
        val (cw, ch) = if (photoAspect > targetAspect) (targetAspect / photoAspect) to 1f else 1f to (photoAspect / targetAspect)
        if (faces.isEmpty() || (cw >= 0.999f && ch >= 0.999f)) return centred(cw, ch, 0.5f, 0.5f)
        val all = Box(faces.minOf { it.x1 }, faces.minOf { it.y1 }, faces.maxOf { it.x2 }, faces.maxOf { it.y2 })
        val focus = if (all.w <= cw && all.h <= ch) all else faces.maxByOrNull { it.area }!!
        // Faces at ~40 % from the crop's top when there is room for it.
        val cy = if (focus.h < ch * 0.6f) focus.cy + ch * 0.1f else focus.cy
        return centred(cw, ch, focus.cx, cy)
    }

    private fun centred(cw: Float, ch: Float, cx: Float, cy: Float): Crop {
        val u0 = (cx - cw / 2).coerceIn(0f, 1f - cw)
        val v0 = (cy - ch / 2).coerceIn(0f, 1f - ch)
        return Crop(u0, v0, u0 + cw, v0 + ch)
    }
}
