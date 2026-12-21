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
     * The tape machine instead of the pads, on the device that has the sound of the cursor's pad (the one that is
     * heard) while the machine is open ([VmsInstrument.deckOpen]). False: nothing drawn, the pads are to be.
     */
    fun deck(vms: VmsInstrument, w: Float, h: Float): Boolean {
        if (!vms.deckOpen) return false
        val o = vms.sampler.deckState(deck) ?: return false
        val m = c.m
        // (while it records, the creature on the machine is the one being born)
        val shape = (if (deck.recording >= 0f) vms.sampler.mic?.soFar() else null) ?: vms.sampler.pads[vms.sampler.deckPad.coerceAtLeast(0)].shape
        // (a machine that records, or has nothing on it yet, is white: the sound has no colour of its own before it is one)
        val colour = if (deck.empty || deck.recording >= 0f) Design.TEXT and 0xFFFFFF else shape.family.colour
        io.github.bogdanr.polyorama.core.sampler.TapeDeck.draw(o, shape, deck, m.pad, 0f, w - 2 * m.pad, h, Design.STROKE * m.stroke, m.text, this, colour)
        io.github.bogdanr.polyorama.core.sampler.TapeDeck.clues(o, deck, m.pad, 0f, w - 2 * m.pad, h, Design.STROKE * m.stroke, m.text, this)
        return true
    }

    fun draw(vms: VmsInstrument, focus: VmsFocus?, w: Float, h: Float) {
        val m = c.m
        val stroke = Design.STROKE * m.stroke
        val top = m.text * 0.4f
        val pitchY = (h - top - m.text * 0.3f) / SIDE
        // wider than tall where the wall is: the creatures keep their size and get air between them
        val pitchX = minOf(pitchY * 1.5f, (w - 2 * m.pad) / SIDE)
        val r = minOf(pitchX, pitchY) * 0.47f
        cell = r
        val x0 = (w - pitchX * SIDE) / 2 + pitchX / 2
        val y0 = top + pitchY / 2
        for (i in 0 until VmsInstrument.SAMPLER_PADS) {
            val cx = x0 + (i % SIDE) * pitchX; val cy = y0 + (i / SIDE) * pitchY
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
