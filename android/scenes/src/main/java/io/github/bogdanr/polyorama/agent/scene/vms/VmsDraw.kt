package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsView

/**
 * VMS-1 on a wall (plan VMS-1 v1): one picture of one machine at a time, under a rail that names the machines
 * (the one on show in its colour), shows the transport, and names that machine's pictures. With several walls in the
 * room each shows a picture of its own ([io.github.bogdanr.polyorama.core.vms.VmsInstrument.place]). Everything comes
 * from the wall's [VmsFeed]; with none (the phone's scene player) it draws nothing.
 */
class VmsDraw : SceneDraw {
    private val picture = VmsPicture()
    private val text = TextPainter()
    private var fails = 0

    override fun created() { picture.created(); text.created() }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val n = frame(s, w, h)
        fails = 0
        n
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("vms frame", t)
        0
    }

    private fun frame(s: SceneSnap, w: Int, h: Int): Int {
        val feed = VmsFeed.current ?: return 0
        // which of the room's walls this is: with several, each shows a picture of its own (a ceiling or a floor follows the cursor)
        if (s.surface == io.github.bogdanr.polyorama.core.room.Kind.WALL) feed.place(s.strip, s.strips) else feed.place(0, 1)
        val now = feed.frame()
        val vms = feed.vms
        picture.words = feed::word
        // An upright wall gets the frame turned: the pictures have a tall arrangement, and the rail takes two lines.
        val tall = h > w
        val fw = if (tall) Design.H else Design.W
        val fh = if (tall) Design.W else Design.H
        val top = if (tall) RAIL + LINE2 else RAIL
        picture.draw(vms, now, w, h, fw, fh, 0f, top, fw, fh - top - Design.SAFE * 0.5f, VmsMetrics.WALL, TRANSPORT_X, LINE - 10f - top)
        val k = minOf(w / fw, h / fh)
        val ox = (w - fw * k) / 2
        val oy = (h - fh * k) / 2
        // the rail: the machines, the one on show in its colour; then that machine's pictures, the current one white
        val shown = vms.shown
        val machine = shown.machine
        var x = Design.SAFE
        for (mc in VmsMachine.values()) {
            text.draw(feed.word(mc.label), ox + x * k, oy + LINE * k, Math.round(Design.BODY * k), if (mc == machine) Design.accent(if (mc == VmsMachine.DRUMS) 1 else 0) else Design.DIM, 0, w, h)
            x += MACHINE_SLOT
        }
        val views = VmsView.of(machine)
        x = fw - Design.SAFE
        val line = if (tall) LINE + LINE2 else LINE
        val slot = if (views.size > 3) SLOT_NARROW else SLOT
        for (v in views.reversed()) {
            val on = v == shown
            text.draw(feed.word(v.label), ox + x * k, oy + line * k, Math.round((if (on) Design.LABEL else Design.BODY) * k), if (on) Design.TEXT else Design.DIM, 2, w, h)
            x -= slot
        }
        for (l in picture.labels) text.draw(l.text, ox + l.x * k, oy + (l.y + top) * k, Math.round(l.size * k), l.color, l.align, w, h)
        return picture.labels.size
    }

    companion object {
        /** Height of the rail on top, its text's baseline, and the room each name gets on it, in design px. */
        const val RAIL = 118f
        const val LINE = 88f
        /** On an upright wall the pictures' names stand on a second line, this much lower. */
        const val LINE2 = 64f
        const val SLOT = 190f
        /** The same when a machine has four pictures. */
        const val SLOT_NARROW = 160f
        const val MACHINE_SLOT = 130f
        /** Where the transport's Play stands on the rail. */
        const val TRANSPORT_X = 48f + 2 * 130f + 40f
    }
}
