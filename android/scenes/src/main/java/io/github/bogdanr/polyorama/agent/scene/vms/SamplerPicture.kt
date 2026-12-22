package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.sampler.Creature
import io.github.bogdanr.polyorama.core.sampler.CreatureInk
import io.github.bogdanr.polyorama.core.sampler.CreaturePose
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument

/**
 * The sampler's pads (plan sampler v1, SA2): sixteen places as a pad controller's 4 x 4 pads lie, read like a page.
 * A pad that holds a sound shows the sound's creature ([Creature]): asleep until it is struck, then awake, singing
 * with the sound running down both its cheeks, and asleep again a moment after. An empty pad is a faint ring. The
 * cursor's pad stands in a frame. No words: the wall stays a wall of creatures.
 */
class SamplerPicture(private val c: VmsCanvas) : io.github.bogdanr.polyorama.core.sampler.DeckInk {
    private val pose = CreaturePose()
    /** Where each pad's middle was drawn last, and the cells' radius, in the picture's units: for a finger. */
    val centres = FloatArray(2 * VmsInstrument.SAMPLER_PADS)
    @Volatile var cell = 0f
        private set

    override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) { c.lines.seg(ax, ay, 0f, bx, by, 0f, width, colour or OPAQUE) }
    override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) { c.rects.disc(cx, cy, radius, colour or OPAQUE) }

    override fun text(text: String, x: Float, y: Float, size: Float, colour: Int, align: Int) { c.text(text, x, y, colour or OPAQUE, align, size) }

    private val deck = io.github.bogdanr.polyorama.core.sampler.DeckState()

    /**
     * The tape machine, with the sound of the cursor's pad on it; while the knobs are its own ([VmsInstrument.deckOpen])
     * their numbers stand beside what they move. False: there is no sound to put on it, nothing is drawn.
     */
    fun deck(vms: VmsInstrument, w: Float, h: Float): Boolean {
        val o = vms.sampler.deckState(deck) ?: return false
        val m = c.m
        // (while it records, the creature on the machine is the one being born)
        val shape = (if (deck.recording >= 0f) vms.sampler.mic?.soFar() else null) ?: vms.sampler.pads[vms.sampler.deckPad.coerceAtLeast(0)].shape
        // (a machine that records, or has nothing on it yet, is white: the sound has no colour of its own before it is one)
        val colour = if (deck.empty || deck.recording >= 0f) Design.TEXT and 0xFFFFFF else shape.family.colour
        io.github.bogdanr.polyorama.core.sampler.TapeDeck.draw(o, shape, deck, m.pad, 0f, w - 2 * m.pad, h, Design.STROKE * m.stroke, m.text, this, colour)
        tapeRun = 1.32f * minOf((w - 2 * m.pad) / 1.78f, h) * (if (deck.reverse) -1f else 1f)
        tapeSpan = (deck.window / o.seconds.coerceAtLeast(0.01f)).coerceAtMost(6f)
        // (a phone has no knobs to number: its tape is cut with a finger, [tapeAt])
        if (vms.deckOpen && m !== VmsMetrics.PHONE) io.github.bogdanr.polyorama.core.sampler.TapeDeck.clues(o, deck, m.pad, 0f, w - 2 * m.pad, h, Design.STROKE * m.stroke, m.text, this)
        return true
    }

    private var tapeRun = 1f
    private var tapeSpan = 1f

    /** What a finger that lands at [x] in a picture [w] wide takes of the tape: 1 its beginning mark, 2 its end mark, 0 the tape itself. */
    fun tapeAt(x: Float, w: Float, reach: Float): Int {
        val a = Math.abs(w / 2 + (deck.start - deck.head) / tapeSpan * tapeRun - x); val b = Math.abs(w / 2 + (deck.end - deck.head) / tapeSpan * tapeRun - x)
        return if (minOf(a, b) > reach) 0 else if (a <= b) 1 else 2
    }

    /** How much of the take a finger passes that moves [dx] along the tape. */
    fun tapePart(dx: Float): Float = dx / tapeRun * tapeSpan

    /**
     * Where a sound of the sampler is born (plan vms-room-layout v1): the creature of the pad in hand, as large as the
     * wall, and beside it the sound it is made of, laid out straight. The beginning is at the top of the head and at the
     * left; while it is heard a white line runs down its cheeks and along the sound at once, so one sees that the two
     * are the same thing. While the microphone records, both grow.
     */
    fun source(vms: VmsInstrument, w: Float, h: Float) {
        val m = c.m
        val p = vms.sampler.pads[vms.padCell]
        val recording = vms.sampler.recPad == vms.padCell
        val mic = if (recording) vms.sampler.mic else null
        val shape = mic?.soFar() ?: p.shape
        val reach = minOf(h * 0.5f, w * 0.24f)
        // (a short sound's creature is a small one among the others; here it is alone and fills its place)
        val r = reach / shape.size.coerceAtLeast(0.62f) * 0.98f
        val cx = m.pad + reach * 1.02f; val cy = h * 0.52f
        val stroke = Design.STROKE * m.stroke * 1.3f
        if (!p.full && mic == null) { c.rects.ring(cx, cy, r * 0.4f, 4f * m.stroke, Design.FAINT); return }
        val colour = if (mic != null) Design.TEXT and 0xFFFFFF else shape.family.colour
        if (mic != null) {
            pose.awake = 1f; pose.level = 0f; pose.playhead = -1f; pose.pulse = 0f; pose.blink = 0f; pose.time = 0f
            pose.grown = (Math.log(1.0 + 4.0 * mic.seconds) / Math.log(1.0 + 4.0 * 30.0)).toFloat().coerceIn(0.03f, 1f)
        } else vms.sampler.pose(vms.padCell, pose)
        Creature.draw(shape, pose, cx, cy, r, stroke, this, colour)
        // the same line, straight
        val x0 = cx + reach * 1.15f; val x1 = w - m.pad
        val n = ((x1 - x0) / 9f).toInt()
        val tall = h * 0.3f
        for (i in 0 until n) {
            val t = i / (n - 1f)
            if (t > pose.grown) break
            val a = maxOf(3f, shape.skinAt(t) * tall)
            val d = if (pose.playhead >= 0f) pose.playhead - t else 1f
            val sung = d >= -0.005f && d < 0.05f
            c.rects.box(x0 + i * 9f, cy, 5f, 2 * a * (if (sung) 1.12f else 1f), 2.5f, if (sung) Design.BRIGHT else if (mic != null) Design.TEXT else (colour or OPAQUE).let { if (pose.awake > 0.5f) it else Design.mix(it, Design.BLACK, 0.3f) })
        }
        if (p.name.isNotEmpty() && mic == null) c.text(p.name.take(26), x0, cy - tall - m.text * 0.9f, Design.TEXT, VmsLabel.LEFT, Design.LABEL)
        val seconds = mic?.seconds ?: (p.playMs / 1000f)
        c.text(String.format(java.util.Locale.ROOT, "%.2f s", seconds), x1, cy + tall + m.text * 1.7f, Design.DIM, VmsLabel.RIGHT)
    }

    fun draw(vms: VmsInstrument, focus: VmsFocus?, w: Float, h: Float) {
        val m = c.m
        val stroke = Design.STROKE * m.stroke
        val top = m.text * 0.4f
        // (a phone on its side is low: two rows of eight)
        val across = if (m === VmsMetrics.PHONE && w > h * 2.4f) 8 else SIDE; val down = VmsInstrument.SAMPLER_PADS / across
        val pitchY = (h - top - m.text * 0.3f) / down
        // wider than tall where the wall is: the creatures keep their size and get air between them
        val pitchX = minOf(pitchY * 1.5f, (w - 2 * m.pad) / across)
        val r = minOf(pitchX, pitchY) * 0.45f
        val pattern = vms.beat.pattern; val heard = vms.heardStep()
        cell = r
        val x0 = (w - pitchX * across) / 2 + pitchX / 2
        val y0 = top + pitchY / 2
        for (i in 0 until VmsInstrument.SAMPLER_PADS) {
            val cx = x0 + (i % across) * pitchX; val cy = y0 + (i / across) * pitchY
            centres[2 * i] = cx; centres[2 * i + 1] = cy
            val p = vms.sampler.pads[i]
            if (vms.sampler.recPad == i) {
                // being recorded: the creature grows from the top of its head for as long as the pad is held, in a red ring
                val mic = vms.sampler.mic
                val soFar = mic?.soFar()
                if (soFar != null) {
                    val s = mic.seconds
                    pose.awake = 1f; pose.level = 0f; pose.playhead = -1f; pose.pulse = 0f; pose.blink = 0f; pose.time = 0f
                    pose.grown = (Math.log(1.0 + 4.0 * s) / Math.log(1.0 + 4.0 * 30.0)).toFloat().coerceIn(0.03f, 1f)
                    Creature.draw(soFar, pose, cx, cy, r, stroke, this, Design.TEXT and 0xFFFFFF)
                }
                val beat = 0.5f + 0.5f * Math.sin(System.nanoTime() / 1e9 * 2 * Math.PI * 1.2).toFloat()
                c.rects.ring(cx, cy, r * (1.02f + 0.03f * beat), 4f * m.stroke, Design.ALERT)
            } else if (p.full) { vms.sampler.pose(i, pose); Creature.draw(p.shape, pose, cx, cy, r, stroke, this) }
            else c.rects.ring(cx, cy, r * 0.22f, 3f * m.stroke, Design.FAINT)
            // under it its sixteen steps of the pattern, small: who sings by itself, and when
            if (!pattern.silent(i)) {
                val d = minOf(r * 2.3f / 17f, (pitchX - 16f) / 17f)
                val y = cy + pitchY * 0.46f
                for (s in 0 until 16) {
                    val on = pattern.tier(i, s) != 0
                    val x = cx + (s - 7.5f) * d + (s / 4 - 1.5f) * d * 0.33f
                    if (on) c.rects.rect(x - d * 0.36f, y - 4f * m.stroke, d * 0.72f, 6f * m.stroke, 1f, if (s == heard) Design.BRIGHT else if (vms.beat.muted(i)) Design.DIM else p.shape.family.colour or OPAQUE)
                    else c.rects.rect(x - 1.5f, y - 2.5f * m.stroke, 3f, 3f, 1f, if (s == heard) Design.TEXT else Design.FAINT)
                }
            }
            if (focus == VmsFocus.Pads && vms.padCell == i) c.rects.box(cx, cy, minOf(pitchX, pitchY * 1.15f) - 6f, pitchY - 6f, r * 0.3f, Design.LIT, 3f)
            c.pressArea(PAD_ID + i, cx, cy, pitchX / 2, pitchY / 2)
        }
    }

    companion object {
        const val SIDE = 4
        private const val OPAQUE = 0xFF000000.toInt()
        /** A pad's press area is this plus the pad ([VmsCanvas.pressArea]). */
        const val PAD_ID = 400
    }
}
