package io.github.bogdanr.polyorama.core.paint

import kotlin.math.hypot

/**
 * The light painting itself (plan `2026-10-30-polyorama-light-painting-v1`), without Android: hands
 * in, strokes, pot picks, gestures and hints out. The game feeds it every drawn frame; the renderer
 * and the HUD read it. Not thread-safe: callers hold [lock].
 *
 * - Each person's right hand is their brush ([Hand], `paints`); its [PenPlane] says when it paints,
 *   a [OneEuro] filter takes the camera's shake out before the stroke's curve is laid. The left hand
 *   only reaches the pots (owner 2026-10-30: two brushes per person was a mess).
 * - Each person ([Painter]) starts with the next free colour; a hand held on a pot for [DWELL_MS]
 *   gives that person the pot's colour. The undo pot ([Pots.UNDO]) takes back that person's last
 *   stroke, again every [UNDO_REPEAT_MS] while the hand stays. A hand on a pot never paints.
 * - Both hands up for [CLEAR_MS] wipes the wall ([clearProgress] for the countdown); lowering a hand
 *   cancels. Three claps within [CLAP_WINDOW_MS] save it ([saves]); a wall not changed since its
 *   last save is not saved again ([saveUnchanged]).
 * - [hint] says which one-line hint the wall shows now, if any.
 * - Positions are picture heights (x 0..[aspect], y 0..1, y down).
 */
class PaintStudio {
    val lock = Any()
    var aspect = 16f / 9f

    class Hand(val person: Int, val side: Int) {
        /** The brush hand (the right one); the other only works the pots. */
        var paints = true
        val pen = PenPlane()
        val filter = OneEuro()
        var x = 0f; var y = 0f
        /** Smoothed speed, picture heights per second. */
        var speed = 0f
        var width = 1f
        var seenAt = 0L
        var touchedAt = 0L
        var stroke: Stroke? = null
        /** The pot under the hand (-1 = none), since when, and the pot it already took (no repeat). */
        var pot = -1
        var potSince = 0L
        var took = -1
        var tookAt = 0L

        /** How far the dwell on [pot] is, 0..1. */
        fun dwell(now: Long) = if (pot < 0 || took == pot) 0f else ((now - potSince).toFloat() / DWELL_MS).coerceIn(0f, 1f)
    }

    class Painter(val id: Int, var color: Int) {
        var brush = Brush.NEON
        var seenAt = 0L
    }

    enum class Hint { NONE, PUSH, PICK, GESTURES }

    val strokes = ArrayList<Stroke>()
    val hands = LinkedHashMap<Int, Hand>()
    val painters = HashMap<Int, Painter>()
    /** Points in all strokes; past [MAX_POINTS] nothing more is laid (the wall is full). */
    var points = 0
        private set
    /** Rises on every [clear]: the renderer wipes its canvas. */
    var clears = 0
        private set
    /** Rises on every save (three claps or [requestSave]): the renderer captures its canvas. */
    var saves = 0
        private set
    /** When the last save (or unchanged save) was asked for, and whether the wall was unchanged then. */
    var savedAt = 0L
        private set
    var saveUnchanged = false
        private set
    /** Rises with every change to the painting (points, undo, clear): a save is skipped if equal. */
    var version = 0
        private set
    private var savedVersion = -1
    /** Rises on every undo: the renderer repaints its canvas. */
    var undos = 0
        private set
    /** Colour picks and claps heard so far (the game's sounds follow them). */
    var picks = 0
        private set
    var clapsHeard = 0
        private set
    /** Brightness of each pot (0 = idle, 1 = a hand on it), from the nearest hand; [Pots.UNDO] last. */
    val potGlow = FloatArray(Pots.count)
    private var nextColor = 0

    /** Both hands up, per person: since when, and when they were last seen up (a short dip is noise). */
    private class Hold(val since: Long) { var lastUp = since }
    private val holds = HashMap<Int, Hold>()
    private val claps = ArrayDeque<Long>()

    // What the hints know: how much has been painted, and what people have already found out.
    private var strokesMade = 0
    private var paintMs = 0L
    private var lastPaintAt = 0L
    private var presentSince = 0L
    private var picked = false
    private var pickHintAt = 0L
    private var gestureHintAt = 0L

    fun painter(id: Int, now: Long): Painter = painters.getOrPut(id) {
        Painter(id, Palette.COLORS[nextColor++ % NEON_COLORS])
    }.also { it.seenAt = now }

    /**
     * One hand this frame: [x], [y] in picture heights, [reach] in metres (see [PenPlane]),
     * [stature] in metres (0 = unknown), [seen] = the camera saw it (not just predicted), [paints] =
     * the brush hand (side 0 by convention: the right one).
     */
    fun hand(person: Int, side: Int, x: Float, y: Float, reach: Float, stature: Float, seen: Boolean, now: Long, paints: Boolean = side == 0) {
        val key = person * 2 + side
        val h = hands.getOrPut(key) { Hand(person, side).also { it.x = x; it.y = y; it.seenAt = now; it.touchedAt = now } }
        h.paints = paints
        val p = painter(person, now)
        val dt = (now - h.touchedAt).coerceAtLeast(1L) / 1000f
        h.touchedAt = now
        if (!seen) {
            // Briefly hidden (behind the other arm): hold the line, then lift.
            if (now - h.seenAt > LOST_MS) { end(h); h.filter.reset() }
            return
        }
        if (now - h.seenAt > LOST_MS) h.filter.reset()
        h.seenAt = now
        h.filter.filter(x, y, now)
        val fx = h.filter.x; val fy = h.filter.y
        val v = hypot(fx - h.x, fy - h.y) / dt
        h.speed += (v - h.speed) * 0.35f
        h.x = fx; h.y = fy
        h.width += ((1.3f - 0.3f * h.speed).coerceIn(0.5f, 1.3f) - h.width) * 0.4f

        val pot = Pots.hit(fx, fy, aspect)
        if (pot >= 0) {
            end(h)
            if (pot != h.pot) { h.pot = pot; h.potSince = now }
            else if (pot == Pots.UNDO) {
                // Held on undo: one stroke after the dwell, then one more every repeat.
                val due = if (h.took == pot) h.tookAt + UNDO_REPEAT_MS else h.potSince + DWELL_MS
                if (now >= due) { undo(person); h.took = pot; h.tookAt = now }
            } else if (h.took != pot && now - h.potSince >= DWELL_MS) {
                p.color = Palette.COLORS[pot]
                h.took = pot; h.tookAt = now
                picked = true; picks++
            }
            return
        }
        h.pot = -1; h.took = -1
        if (!h.paints) { end(h); return }
        // Arms up for the clear: those hands don't paint.
        if (holds.containsKey(person)) { end(h); h.pen.lift(); return }
        if (!h.pen.update(reach, stature)) { end(h); return }
        if (points >= MAX_POINTS) return
        val s = h.stroke ?: Stroke(p.brush, p.color, person, now).also { h.stroke = it; strokes.add(it); strokesMade++ }
        val before = s.n
        s.add(fx, fy, h.width, now)
        points += s.n - before
        if (s.n != before) version++
        if (lastPaintAt > 0 && now - lastPaintAt < 200) paintMs += now - lastPaintAt
        lastPaintAt = now
    }

    /** [person]'s both hands are above the head ([up]) or not, this frame. */
    fun handsUp(person: Int, up: Boolean, now: Long) {
        val hold = holds[person]
        when {
            up && hold == null -> holds[person] = Hold(now)
            up -> hold!!.lastUp = now
            hold != null && now - hold.lastUp > HOLD_GRACE_MS -> holds.remove(person)
        }
    }

    /** How far the clear is (0..1), from whoever has held both hands up longest; -1 = nobody. */
    fun clearProgress(now: Long): Float {
        var p = -1f
        for (hd in holds.values) p = maxOf(p, ((now - hd.since).toFloat() / CLEAR_MS).coerceIn(0f, 1f))
        return p
    }

    /** A clap anywhere in the room (two people clapping together, or two detectors, count once). */
    fun clap(now: Long) {
        while (claps.isNotEmpty() && now - claps.first() > CLAP_WINDOW_MS) claps.removeFirst()
        if (claps.isNotEmpty() && now - claps.last() < CLAP_SAME_MS) return
        claps.addLast(now)
        clapsHeard++
        if (claps.size >= CLAPS_TO_SAVE) {
            claps.clear()
            requestSave(now)
        }
    }

    /** Claps counted towards a save right now (0..2). */
    fun clapCount(now: Long) = claps.count { now - it <= CLAP_WINDOW_MS }

    /**
     * Saves the wall: true = a new save ([saves] rises). A black wall is not saved; a wall unchanged
     * since its last save is not saved again, but [savedAt] / [saveUnchanged] still say so on the wall.
     */
    fun requestSave(now: Long): Boolean {
        if (points == 0) return false
        savedAt = now
        saveUnchanged = version == savedVersion
        if (saveUnchanged) return false
        saves++; savedVersion = version
        return true
    }

    /** Takes back [person]'s last stroke; false = they have none on the wall. */
    fun undo(person: Int): Boolean {
        val i = strokes.indexOfLast { it.painter == person }
        if (i < 0) return false
        val st = strokes.removeAt(i)
        for (h in hands.values) if (h.stroke === st) h.stroke = null
        points -= st.n
        undos++; version++
        return true
    }

    /** After the frame's hands: drop hands and painters gone for a while, light the pots, run the clear. */
    fun sweep(now: Long) {
        val it = hands.values.iterator()
        var present = false
        while (it.hasNext()) {
            val h = it.next()
            if (now - h.touchedAt > LOST_MS) end(h) else present = true
            if (now - h.touchedAt > FORGET_MS) it.remove()
        }
        presentSince = if (!present) 0L else if (presentSince == 0L) now else presentSince
        painters.values.removeAll { now - it.seenAt > PAINTER_FORGET_MS }
        holds.entries.removeAll { (person, hold) -> now - hold.lastUp > HOLD_GRACE_MS || painters[person].let { it == null || now - it.seenAt > LOST_MS } }
        if (clearProgress(now) >= 1f) clear()
        for (i in potGlow.indices) {
            var g = 0f
            for (h in hands.values) {
                if (now - h.touchedAt > LOST_MS) continue
                val d = hypot(h.x - Pots.cx(i, aspect), h.y - Pots.CY)
                g = maxOf(g, if (h.pot == i) 1f else (1f - (d - Pots.R) / Pots.NEAR).coerceIn(0f, 0.6f))
            }
            potGlow[i] = g
        }
    }

    /**
     * The one hint the wall shows now: how to paint (someone is there and hasn't painted for a
     * while), then how to change colour (after a few strokes, until they have), then the two
     * gestures (once, after some painting). Nothing while a gesture is under way.
     */
    fun hint(now: Long): Hint {
        if (presentSince == 0L || holds.isNotEmpty() || clapCount(now) > 0) return Hint.NONE
        if (hands.values.any { it.stroke != null }) return Hint.NONE
        if (strokesMade >= PICK_AFTER_STROKES && !picked && pickHintAt == 0L) pickHintAt = now
        if (paintMs >= GESTURES_AFTER_MS && gestureHintAt == 0L) gestureHintAt = now
        return when {
            gestureHintAt > 0 && now - gestureHintAt < HINT_MS -> Hint.GESTURES
            pickHintAt > 0 && !picked && now - pickHintAt < HINT_MS -> Hint.PICK
            now - presentSince >= PUSH_AFTER_MS && now - lastPaintAt >= (if (strokesMade < PICK_AFTER_STROKES) IDLE_MS else IDLE_AGAIN_MS) -> Hint.PUSH
            else -> Hint.NONE
        }
    }

    /** A fresh black wall (strokes kept by nobody). */
    fun clear() {
        if (strokes.isNotEmpty()) version++
        strokes.clear(); points = 0; clears++
        for (h in hands.values) h.stroke = null
        holds.clear(); claps.clear()
    }

    private fun end(h: Hand) {
        h.pen.lift()
        h.stroke?.let { s -> val before = s.n; s.finish(); points += s.n - before }
        h.stroke = null
    }

    companion object {
        /** Hold a hand on a pot this long to take its colour. */
        const val DWELL_MS = 400L
        /** A hand unseen this long lifts its brush. */
        const val LOST_MS = 250L
        /** ...and is forgotten after this long. */
        const val FORGET_MS = 2000L
        /** A person keeps their colour this long out of view. */
        const val PAINTER_FORGET_MS = 30_000L
        const val MAX_POINTS = 400_000
        /** Held on undo: one more stroke back this often. */
        const val UNDO_REPEAT_MS = 700L
        /** Painters start on the six colours in turn (never the rainbow). */
        const val NEON_COLORS = 6

        /** Both hands up this long clears the wall; a hand down for longer than the grace cancels. */
        const val CLEAR_MS = 10_000L
        const val HOLD_GRACE_MS = 400L
        /** Three claps within the window save; claps closer than [CLAP_SAME_MS] are one clap. */
        const val CLAPS_TO_SAVE = 3
        const val CLAP_WINDOW_MS = 2500L
        const val CLAP_SAME_MS = 150L

        /** Hints: how long one shows, and when. */
        const val HINT_MS = 6000L
        const val PUSH_AFTER_MS = 2000L
        const val IDLE_MS = 5000L
        /** ...again once nobody has painted for this long (new people walked in). */
        const val IDLE_AGAIN_MS = 30_000L
        const val PICK_AFTER_STROKES = 3
        const val GESTURES_AFTER_MS = 15_000L
    }
}

/**
 * The colour pots (plan v1): one row of dots along the bottom edge, always there, quiet until a
 * hand comes near. Picture heights, like [PaintStudio].
 */
object Pots {
    /** Centre height of the row, its dots' radius, the spacing, the hit radius and the "near" range. */
    const val CY = 0.93f
    const val R = 0.026f
    const val GAP = 0.1f
    const val HIT = 0.05f
    const val NEAR = 0.2f

    /** The colours, then the undo pot, which sits left of them after a wider gap. */
    val UNDO = Palette.COLORS.size
    val count get() = Palette.COLORS.size + 1
    const val UNDO_GAP = 0.16f

    fun cx(i: Int, aspect: Float): Float {
        val first = aspect / 2f - (Palette.COLORS.size - 1) / 2f * GAP
        return if (i == UNDO) first - UNDO_GAP else first + i * GAP
    }

    /** The pot under ([x], [y]), or -1. */
    fun hit(x: Float, y: Float, aspect: Float): Int {
        if (kotlin.math.abs(y - CY) > HIT) return -1
        for (i in 0 until count) if (hypot(x - cx(i, aspect), y - CY) <= HIT) return i
        return -1
    }
}
