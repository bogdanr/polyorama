package io.github.bogdanr.polyorama.core.paint

import kotlin.math.hypot

/**
 * The light painting itself (plan `2026-10-30-polyorama-light-painting-v1`), without Android: hands
 * in, strokes, pot picks, gestures and hints out. The game feeds it every drawn frame; the renderer
 * and the HUD read it. Not thread-safe: callers hold [lock].
 *
 * - Each person's right hand is their brush ([Hand], `paints`); its [PenPlane] says when it paints,
 *   a light [OneEuro] takes what shake the body tracker left before the stroke's curve is laid. The
 *   paint goes where the hand is (owner 2026-11-03: LP2's lazy-brush string left the line trailing
 *   the hand, "a horrible user experience"); the curve's [Stroke.CTRL_STEP] keeps a still hand's
 *   tremor out of the line. [Hand.downAt] / [Hand.upAt] / [Hand.margin] let the wall show the
 *   hand going through the air canvas and how close it is to lifting. The brush grows as the hand
 *   pushes on towards the wall ([PenPlane.depth], [DEPTH_MIN]..[DEPTH_MAX]). A jump the hand can't
 *   make (the tracker lost it, or took something else for it) never draws a line across the wall:
 *   the line waits [JUMP_HOLD_MS], carries on if the hand comes back, else breaks. The left hand
 *   only reaches the pots (owner 2026-10-30: two brushes per person was a mess).
 * - Each person ([Painter]) starts with the next free colour and [Brush.NEON]; a hand held on a pot
 *   for [DWELL_MS] gives that person the pot's colour or brush ([Pots]). Kaleidoscope taken again
 *   steps through 4, 6 and 2 ways ([mirrorWays]); a colour taken while erasing goes back to the
 *   brush before. The undo pot ([Pots.UNDO]) takes back that person's last stroke, again every
 *   [UNDO_REPEAT_MS] while the hand stays. A hand on a pot never paints.
 * - The brushes' extras that need more than one stroke or a sound live here: Splash's splat when
 *   the hand is thrown at the wall (the brush goes down faster than [SPLAT_REACH_V]), Music's notes
 *   ([notes]).
 * - Music's beads stay music ([beats], owner 2026-11-02): a playhead sweeps the wall from left to
 *   right (between the rails, [Pots.canvasX]..[Pots.railX]) every [LOOP_MS] and plays each bead it passes again, on a beat of [STEP_MS] (left to right
 *   is time, height is pitch, the colour is the instrument). Taking the Music pot while holding
 *   Music stops or restarts it ([loopOn]); it also rests [LOOP_IDLE_MS] after the last music was
 *   painted and when nobody is there. The eraser rubs beads out of it, undo takes them back.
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
        val filter = OneEuro(PEN_MIN_CUTOFF, PEN_BETA)
        var x = 0f; var y = 0f
        /** When the brush last went through the air canvas, and when it last lifted (0 = never). */
        var downAt = 0L
        var upAt = 0L
        /** While painting: how far past the lift the hand is, 0 (about to lift) .. 1 (well past the plane). */
        var margin = 0f
        /** Smoothed speed, picture heights per second. */
        var speed = 0f
        /** The brush's width factor: speed (fast = thin) times depth (pushed further = larger). */
        var width = 1f
        /** A jump seen at this time (0 = none): no paint until the hand comes back or stays there. */
        var jumpAt = 0L
        var seenAt = 0L
        var touchedAt = 0L
        var stroke: Stroke? = null
        /** The pot under the hand (-1 = none), since when, and the pot it already took (no repeat). */
        var pot = -1
        var potSince = 0L
        var took = -1
        var tookAt = 0L
        /** Reach a frame ago and its speed (m/s, + = towards the wall): a throw. */
        var reach = Float.NaN
        var reachV = 0f
        /** Music: the last note, when, and where. */
        var noteAt = 0L
        var note = -1
        var noteX = 0f; var noteY = 0f

        /** How far the dwell on [pot] is, 0..1. */
        fun dwell(now: Long) = if (pot < 0 || took == pot) 0f else ((now - potSince).toFloat() / DWELL_MS).coerceIn(0f, 1f)
    }

    class Painter(val id: Int, var color: Int) {
        var brush = Brush.NEON
        /** The brush to go back to when a colour is taken while erasing. */
        var lastBrush = Brush.NEON
        var seenAt = 0L
    }

    /** A note to play: MIDI [pitch], [vel] 0..1, [inst] the instrument (its colour's index in [Palette.COLORS]). */
    class Note(val pitch: Int, val vel: Float, val inst: Int = 0)

    /** Music: a bead the loop plays again, where it is, its note, instrument, loudness and colour. */
    class Beat(val x: Float, val y: Float, val pitch: Int, val inst: Int, val vel: Float, val color: Int, val stroke: Stroke, val size: Float = 1f) {
        /** The eraser stroke that rubbed it out (null = on the wall). */
        var erasedBy: Stroke? = null
        /** When the loop last played it (the wall rings it). */
        var playedAt = 0L
    }

    enum class Hint { NONE, PUSH, PICK, GESTURES, MUSIC }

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
    /** Splats so far and the last one's power (0..1), droplets flung, notes to play (the game drains them). */
    var splats = 0
        private set
    var splatPower = 0f
        private set
    var flung = 0
        private set
    /** Brushes through the air canvas and lifted again (a tick each; Music's own notes say it already). */
    var touches = 0
        private set
    var lifts = 0
        private set
    val notes = ArrayDeque<Note>()
    /** Music's beads, in the order they were laid. */
    val beats = ArrayList<Beat>()
    /** The loop plays unless someone stopped it at the Music pot; [loopToggles] rises with each stop or start. */
    var loopOn = true
        private set
    var loopToggles = 0
        private set
    /** When the playhead's pass began (0 = the loop rests), and the step it played last. */
    var loopFrom = 0L
        private set
    private var loopStep = -1
    private var lastMusicAt = 0L
    private var lastSeenAt = 0L
    private val stepKeys = IntArray(MAX_STEP_NOTES)
    /** The kaleidoscope's ways for the next mirrored stroke (everyone's). */
    var mirrorWays = Mirror.WAYS[0]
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
    private var musicHintAt = 0L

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
        if (now - h.seenAt > LOST_MS) { h.filter.reset(); h.reach = Float.NaN; h.reachV = 0f; h.x = x; h.y = y; h.jumpAt = 0L }
        h.seenAt = now
        val jump = hypot(x - h.x, y - h.y)
        if (h.jumpAt == 0L && h.stroke != null && jump > JUMP_MIN && jump / dt > JUMP_SPEED) h.jumpAt = now
        if (h.jumpAt != 0L) {
            if (jump <= JUMP_MIN) h.jumpAt = 0L                 // back where it was: the line carries on
            else if (now - h.jumpAt < JUMP_HOLD_MS) return      // wait and see
            else {                                              // it really is there now: a new line
                breakLine(h); h.filter.reset(); h.x = x; h.y = y; h.speed = 0f; h.jumpAt = 0L
            }
        }
        h.filter.filter(x, y, now)
        val fx = h.filter.x; val fy = h.filter.y
        val v = hypot(fx - h.x, fy - h.y) / dt
        h.speed += (v - h.speed) * 0.35f
        h.x = fx; h.y = fy
        if (!h.reach.isNaN()) h.reachV += ((reach - h.reach) / dt - h.reachV) * 0.5f
        h.reach = reach

        val pot = Pots.hit(fx, fy, aspect)
        if (pot >= 0) {
            end(h)
            if (pot != h.pot) { h.pot = pot; h.potSince = now }
            else if (pot == Pots.UNDO) {
                // Held on undo: one stroke after the dwell, then one more every repeat.
                val due = if (h.took == pot) h.tookAt + UNDO_REPEAT_MS else h.potSince + DWELL_MS
                if (now >= due) { undo(person); h.took = pot; h.tookAt = now }
            } else if (h.took != pot && now - h.potSince >= DWELL_MS) {
                take(p, pot, now)
                h.took = pot; h.tookAt = now
                picked = true; picks++
            }
            return
        }
        h.pot = -1; h.took = -1
        if (!h.paints) { end(h); return }
        // Arms up for the clear: those hands don't paint.
        if (holds.containsKey(person)) { end(h); h.pen.lift(); return }
        val wasDown = h.pen.down
        if (!h.pen.update(reach, stature)) { end(h); return }
        if (!wasDown) { h.downAt = now; if (p.brush != Brush.MUSIC) touches++ }
        h.margin = h.pen.margin
        val want = (1.3f - 0.3f * h.speed).coerceIn(0.5f, 1.3f) * grow(h.pen.depth)
        h.width = if (!wasDown) want else h.width + (want - h.width) * WIDTH_EASE
        if (points >= MAX_POINTS) return
        val s = h.stroke ?: newStroke(p, now).also { h.stroke = it; strokes.add(it); strokesMade++ }
        val before = s.weight
        val from = s.n
        val flungBefore = s.flung
        // Thrown at the wall: the brush came down fast, paint splats where it lands.
        if (s.brush == Brush.SPLASH && !wasDown && h.reachV > SPLAT_REACH_V) {
            splatPower = ((h.reachV - SPLAT_REACH_V) / SPLAT_RANGE).coerceIn(0.15f, 1f)
            s.splat(fx, fy, splatPower, now)
            splats++
        }
        s.speed = h.speed
        s.add(fx, fy, h.width, now)
        if (s.brush == Brush.MUSIC && s.n > from) music(h, s, now)
        if (s.brush == Brush.ERASER) rubOut(s, from)
        flung += s.flung - flungBefore
        points += s.weight - before
        if (s.weight != before) version++
        if (lastPaintAt > 0 && now - lastPaintAt < 200) paintMs += now - lastPaintAt
        lastPaintAt = now
    }

    private fun newStroke(p: Painter, now: Long): Stroke = when (p.brush) {
        Brush.MIRROR -> Stroke(p.brush, p.color, p.id, now, ways = mirrorWays, mirrorX = Pots.midX(aspect))
        Brush.ERASER -> Stroke(p.brush, 0xFF000000.toInt(), p.id, now)
        else -> Stroke(p.brush, p.color, p.id, now)
    }

    /** [p] takes what pot [pot] holds. */
    private fun take(p: Painter, pot: Int, now: Long) {
        when {
            pot < Palette.COLORS.size -> {
                p.color = Palette.COLORS[pot]
                if (p.brush == Brush.ERASER) p.brush = p.lastBrush
            }
            pot == Pots.ERASER -> p.brush = Brush.ERASER
            else -> {
                val b = Pots.brush(pot) ?: return
                // The kaleidoscope taken again: the next number of ways.
                if (b == Brush.MIRROR && p.brush == Brush.MIRROR) mirrorWays = Mirror.WAYS[(Mirror.WAYS.indexOf(mirrorWays) + 1) % Mirror.WAYS.size]
                // Music taken again: the loop stops, or starts again if it rests.
                if (b == Brush.MUSIC && p.brush == Brush.MUSIC) {
                    loopOn = !looping(now)
                    if (loopOn) lastMusicAt = now
                    loopToggles++
                }
                p.brush = b; p.lastBrush = b
            }
        }
    }

    /**
     * Music: a note as the brush moves into another step of the scale (higher on the wall, higher
     * note), or keeps going along the same one; a bead of light where each note sounds.
     */
    private fun music(h: Hand, s: Stroke, now: Long) {
        val i = s.n - 1
        val px = s.x[i]; val py = s.y[i]
        val step = (((MUSIC_LOW - py) / (MUSIC_LOW - MUSIC_HIGH)) * SCALE.size).toInt().coerceIn(0, SCALE.size - 1)
        val gap = now - h.noteAt
        val moved = hypot(px - h.noteX, py - h.noteY)
        if (h.note < 0 || (step != h.note && gap >= NOTE_MIN_MS) || (moved >= NOTE_EVERY && gap >= NOTE_AGAIN_MS)) {
            h.note = step; h.noteAt = now; h.noteX = px; h.noteY = py
            // A thicker line (the hand pushed on) is a louder note and a bigger bead (owner 2026-11-03).
            val size = (h.width / REST_W).coerceIn(BEAD_MIN, BEAD_MAX)
            val vel = (0.2f + 0.4f * size).coerceIn(0.3f, 1f)
            val inst = Palette.COLORS.indexOf(s.color).coerceAtLeast(0)
            notes.addLast(Note(SCALE[step], vel, inst))
            while (notes.size > MAX_NOTES) notes.removeFirst()
            s.dot(px, py, Stroke.LINE_HALF * BEAD * size, Shape.DISC, 0f, s.len[i])
            beats.add(Beat(px, py, SCALE[step], inst, vel, if (s.rainbow) Palette.rainbowAt(s.len[i]) else s.color, s, size))
            lastMusicAt = now
        }
    }

    /** Eraser points [from] on of [s]: the beads under them leave the loop. */
    private fun rubOut(s: Stroke, from: Int) {
        if (beats.isEmpty()) return
        val r = Stroke.LINE_HALF * (Stroke.ERASER_W + BEAD)
        for (k in from until s.n) for (b in beats) {
            if (b.erasedBy == null && hypot(b.x - s.x[k], b.y - s.y[k]) < r) b.erasedBy = s
        }
    }

    /** Whether the loop plays [now]: on, beads on the wall, music painted lately, someone there. */
    fun looping(now: Long): Boolean =
        loopOn && now - lastMusicAt < LOOP_IDLE_MS && now - lastSeenAt < LOOP_ALONE_MS && beats.any { it.erasedBy == null }

    /** The playhead's x [now] (picture heights), or -1 while the loop rests. */
    fun playhead(now: Long): Float = if (loopFrom == 0L) -1f else Pots.canvasX() + ((now - loopFrom) % LOOP_MS).toFloat() / LOOP_MS * (Pots.railX(aspect) - Pots.canvasX())

    /** The loop's step for a bead at [x]: the nearest, so the playhead is on it when it sounds. */
    fun column(x: Float): Int = (((x - Pots.canvasX()) / (Pots.railX(aspect) - Pots.canvasX())) * LOOP_STEPS + 0.5f).toInt().coerceIn(0, LOOP_STEPS - 1)

    /** The playhead moves on; on each new step, the beads in that column sound (each note once). */
    private fun loop(now: Long) {
        if (!looping(now)) { loopFrom = 0L; loopStep = -1; return }
        if (loopFrom == 0L) loopFrom = now
        val step = (((now - loopFrom) / STEP_MS) % LOOP_STEPS).toInt()
        if (step == loopStep) return
        loopStep = step
        var n = 0
        for (b in beats) {
            if (b.erasedBy != null || column(b.x) != step) continue
            val key = b.pitch * 8 + b.inst
            if ((0 until n).any { stepKeys[it] == key }) continue
            stepKeys[n++] = key
            b.playedAt = now
            notes.addLast(Note(b.pitch, b.vel * LOOP_VEL, b.inst))
            if (n == MAX_STEP_NOTES) break
        }
        while (notes.size > MAX_NOTES) notes.removeFirst()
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
        points -= st.weight
        undos++; version++
        if (st.brush == Brush.MUSIC) beats.removeAll { it.stroke === st }
        if (st.brush == Brush.ERASER) for (b in beats) if (b.erasedBy === st) b.erasedBy = null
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
        if (present) lastSeenAt = now
        loop(now)
        painters.values.removeAll { now - it.seenAt > PAINTER_FORGET_MS }
        holds.entries.removeAll { (person, hold) -> now - hold.lastUp > HOLD_GRACE_MS || painters[person].let { it == null || now - it.seenAt > LOST_MS } }
        if (clearProgress(now) >= 1f) clear()
        for (i in potGlow.indices) {
            var g = 0f
            for (h in hands.values) {
                if (now - h.touchedAt > LOST_MS) continue
                val d = hypot(h.x - Pots.cx(i, aspect), h.y - Pots.cy(i))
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
        if (loopFrom != 0L && loopToggles == 0 && musicHintAt == 0L) musicHintAt = now
        return when {
            musicHintAt > 0 && loopToggles == 0 && now - musicHintAt < HINT_MS -> Hint.MUSIC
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
        beats.clear(); loopOn = true; loopFrom = 0L; loopStep = -1
        for (h in hands.values) h.stroke = null
        holds.clear(); claps.clear()
    }

    /** The line stops here, the brush stays down: the next point starts a new line. */
    private fun breakLine(h: Hand) {
        h.stroke?.let { s ->
            val before = s.weight; val from = s.n
            s.finish()
            if (s.brush == Brush.ERASER) rubOut(s, from)
            points += s.weight - before
        }
        h.stroke = null
        h.note = -1
    }

    private fun end(h: Hand) {
        if (h.pen.down || h.stroke != null) {
            h.upAt = h.touchedAt
            if (h.stroke?.brush != Brush.MUSIC) lifts++
        }
        h.pen.lift()
        h.margin = 0f
        breakLine(h)
    }

    companion object {
        /** Hold a hand on a pot this long to take its colour. */
        const val DWELL_MS = 400L
        /**
         * The brush hand's own 1€ (after the body tracker's): only what jitter is left. Lower cut-offs
         * smooth more but drag the line behind the hand (LP2's 1.2 Hz was ~130 ms behind a slow hand).
         */
        const val PEN_MIN_CUTOFF = 3f
        const val PEN_BETA = 4f
        /**
         * A jump: the hand moved more than [JUMP_MIN] (picture heights) in one frame, faster than
         * [JUMP_SPEED] (/s; a fast flick is ~2). The line waits [JUMP_HOLD_MS] for it to come back.
         */
        const val JUMP_MIN = 0.12f
        const val JUMP_SPEED = 6f
        const val JUMP_HOLD_MS = 300L
        /**
         * The brush's size at the plane and at [PenPlane.FULL] (reaching for the wall), times the
         * resting width; it stays near 1 through the middle half of the push ([grow]). Eased by
         * [WIDTH_EASE] a frame.
         */
        const val DEPTH_MIN = 0.5f
        const val DEPTH_MAX = 2f
        const val WIDTH_EASE = 0.25f
        /** A slow hand's width factor (speed thins it from there). */
        const val REST_W = 1.3f
        /** Music: a bead's size (and loudness) range, as the line's width over [REST_W]. */
        const val BEAD_MIN = 0.5f
        const val BEAD_MAX = 2f

        /**
         * The brush's size at [depth] 0..1 (owner 2026-11-03: 0.5x to 2x, near 1x for half the
         * range): a cubic round the middle, flat there, steep at the ends.
         */
        fun grow(depth: Float): Float {
            val u = 2f * depth.coerceIn(0f, 1f) - 1f
            val g = u * u * u
            return if (g < 0f) 1f + (1f - DEPTH_MIN) * g else 1f + (DEPTH_MAX - 1f) * g
        }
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

        /** Splash: a brush coming down faster than this (m/s towards the wall) splats; full power this much faster. */
        const val SPLAT_REACH_V = 0.9f
        const val SPLAT_RANGE = 1.6f
        /** Music: the lowest and highest notes' heights (the wall inside the safe margin). */
        const val MUSIC_LOW = 0.92f
        const val MUSIC_HIGH = 0.08f
        /** Music: C major pentatonic over two octaves, bottom of the wall to the top. */
        val SCALE = intArrayOf(60, 62, 64, 67, 69, 72, 74, 76, 79, 81, 84)
        /** Music: no new note sooner than this; the same note again after this much path and time. */
        const val NOTE_MIN_MS = 90L
        const val NOTE_EVERY = 0.12f
        const val NOTE_AGAIN_MS = 220L
        /** Music: a note's bead, radius in line half widths. */
        const val BEAD = 2.2f
        const val MAX_NOTES = 24
        /** The loop: 32 steps of an eighth note at 120 bpm, one pass of the wall in 8 s. */
        const val LOOP_STEPS = 32
        const val STEP_MS = 250L
        const val LOOP_MS = LOOP_STEPS * STEP_MS
        /** At most this many notes per step; the loop a little softer than the hand. */
        const val MAX_STEP_NOTES = 5
        const val LOOP_VEL = 0.8f
        /** The loop rests this long after the last music was painted, or with nobody there. */
        const val LOOP_IDLE_MS = 120_000L
        const val LOOP_ALONE_MS = 10_000L
    }
}

/**
 * The pots: two rails of dots, always there, quiet until a hand comes near. Picture heights, like
 * [PaintStudio]. Each rail has two columns; both sit low, their bottom rows level, [BOTTOM_PX]
 * above the wall's bottom edge.
 * - Left (owner 2026-11-03: where kids reach them): undo and the eraser, then the brushes
 *   ([Brush.ROW], two per row), a wider gap between the two groups.
 * - Right: the colours, two per row.
 * The canvas is the wall between the rails, [canvasX]..[railX].
 */
object Pots {
    /** The dots' radius, the spacing, the hit radius and the "near" range. */
    const val R = 0.026f
    const val GAP = 0.095f
    /** Under half the spacing: a hand is on one pot at a time. */
    const val HIT = 0.046f
    const val NEAR = 0.2f
    /** Added between undo + eraser and the brushes, so they read as two groups. */
    const val GROUP_GAP = 0.05f
    /** An outer column's centre from its edge (the 48 px safe margin plus a dot). */
    const val EDGE = 48f / 720f + R + 0.01f
    /** Room between a rail's inner column and the canvas (the "who holds it" dots sit there). */
    const val RAIL_PAD = 0.05f
    /** A rail's width from the wall's edge to the canvas. */
    const val RAIL_W = EDGE + GAP + HIT + RAIL_PAD

    /** Pot indices: the colours first (as [Palette.COLORS]), then the brushes, the eraser, undo. */
    val BRUSH0 = Palette.COLORS.size
    val ERASER = BRUSH0 + Brush.ROW.size
    val UNDO = ERASER + 1
    val count get() = UNDO + 1

    fun brush(pot: Int): Brush? = if (pot in BRUSH0 until ERASER) Brush.ROW[pot - BRUSH0] else null
    fun of(b: Brush): Int = if (b == Brush.ERASER) ERASER else BRUSH0 + Brush.ROW.indexOf(b)

    /** On the left rail (everything but the colours). */
    fun left(i: Int): Boolean = i >= BRUSH0

    private val COLOUR_ROWS = (Palette.COLORS.size + 1) / 2
    private val BRUSH_ROWS = (Brush.ROW.size + 1) / 2
    /**
     * Both rails' bottom rows: the dots' lower edge [BOTTOM_PX] panel px above the wall's bottom
     * (owner 2026-11-03: low, so kids reach them), the left rail's bottom row level with the right's.
     */
    const val BOTTOM_PX = 100f
    private val BOTTOM = 1f - BOTTOM_PX / 720f - R
    private val RIGHT_TOP = BOTTOM - (COLOUR_ROWS - 1) * GAP
    private val LEFT_TOP = BOTTOM - BRUSH_ROWS * GAP - GROUP_GAP

    /** Row on its rail and column (0 = the wall's edge side, 1 = the canvas side) of pot [i]. */
    private fun row(i: Int): Int = when {
        i == UNDO || i == ERASER -> 0
        i < BRUSH0 -> i / 2
        else -> 1 + (i - BRUSH0) / 2
    }
    private fun col(i: Int): Int = when {
        i == UNDO -> 0
        i == ERASER -> 1
        i < BRUSH0 -> 1 - i % 2
        else -> (i - BRUSH0) % 2
    }

    fun cx(i: Int, aspect: Float): Float = if (left(i)) EDGE + col(i) * GAP else aspect - EDGE - col(i) * GAP

    fun cy(i: Int): Float =
        if (left(i)) LEFT_TOP + row(i) * GAP + (if (row(i) >= 1) GROUP_GAP else 0f) else RIGHT_TOP + row(i) * GAP

    /** The canvas's left edge: right of the left rail and its holder dots. */
    fun canvasX(): Float = RAIL_W

    /** The canvas's right edge: left of the colours' rail. */
    fun railX(aspect: Float): Float = aspect - RAIL_W

    /** The canvas's middle (the kaleidoscope's centre). */
    fun midX(aspect: Float): Float = aspect / 2f

    /** How far ([x]) a hand is from the nearer rail's pots, picture heights (<= 0 = on a rail). */
    fun toRail(x: Float, aspect: Float): Float = minOf(x - (EDGE + GAP + HIT), aspect - EDGE - GAP - HIT - x)

    /** The pot under ([x], [y]), or -1. */
    fun hit(x: Float, y: Float, aspect: Float): Int {
        if (toRail(x, aspect) > 0f) return -1
        for (i in 0 until count) if (hypot(x - cx(i, aspect), y - cy(i)) <= HIT) return i
        return -1
    }
}
