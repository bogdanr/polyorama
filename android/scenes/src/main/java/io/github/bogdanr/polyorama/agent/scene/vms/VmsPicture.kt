package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.core.vms.VmsMachine

/** VMS-1's picture: whichever view of whichever machine is on show, drawn by the phone and the wall alike. */
class VmsPicture {
    private val c = VmsCanvas()
    private val bass = BassPicture(c)
    private val drums = DrumPicture(c)

    val labels: List<VmsLabel> get() = c.labels
    val handles: List<VmsHandle> get() = c.handles
    val targets: List<VmsTarget> get() = c.targets
    /**
     * The grid of the pattern on show, the picture it belongs to, and for the bass's the pitch of each row (top first).
     * Null while another picture is on show: a finger there is not on a step.
     */
    @Volatile var grid: VmsGrid? = null
        private set
    @Volatile var gridView: VmsView? = null
        private set
    val gridNotes: IntArray get() = bass.gridNotes
    var words: (String) -> String
        get() = c.words
        set(v) { c.words = v }

    fun created() = c.created()

    /**
     * Draws what [vms] has on show into a [wPx] x [hPx] target that holds a [frameW] x [frameH] frame of design
     * units; the picture takes the [w] x [h] part of that frame that starts at ([ox], [oy]). Labels and handles are
     * in the picture's own units. With [railY] (the picture's units, so above it: negative) the transport is drawn
     * there too: Play, the beat's four dots, the tempo.
     */
    fun draw(vms: VmsInstrument, now: VmsMoment, wPx: Int, hPx: Int, frameW: Float, frameH: Float, ox: Float, oy: Float, w: Float, h: Float,
             metrics: VmsMetrics, railX: Float = 0f, railY: Float = Float.NaN) {
        c.begin(wPx, hPx, frameW, frameH, ox, oy, metrics)
        // (with several walls: this wall's own picture, and the cursor only while it is in it)
        val focus = vms.cursor
        val view = vms.shown
        when (view) {
            VmsView.VOICE -> drums.voice(vms.drums, now.drums, focus, w, h)
            VmsView.PATTERN -> drums.pattern(vms.drums, vms.clock, now.step, vms.gridRow, vms.gridStep, focus, w, h)
            VmsView.LINE -> bass.pattern(vms, now, focus, w, h)
            else -> bass.draw(BassPicture.Station.values()[view.ordinal - VmsView.SOURCE.ordinal], vms.bass.signal, vms.bass.settings, (focus as? VmsFocus.Bass)?.param, now.bass, w, h, vms.bass.pattern)
        }
        grid = when (view) { VmsView.PATTERN -> drums.grid; VmsView.LINE -> bass.grid; else -> null }
        gridView = view
        if (!railY.isNaN()) transport(vms, now, focus, railX, railY)
        c.end()
    }

    /** Play as a triangle (bright while playing), Record as a disc (lit while on), the beat as four dots, the tempo as a number. */
    private fun transport(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, x: Float, y: Float) {
        val u = c.m.stroke
        val s = 11f * u
        val on = focus == VmsFocus.Transport
        val color = if (now.step >= 0) Design.BRIGHT else if (on) Design.TEXT else Design.DIM
        c.line(x - s * 0.7f, y - s, x - s * 0.7f, y + s, 3.2f, color)
        c.line(x - s * 0.7f, y - s, x + s, y, 3.2f, color)
        c.line(x - s * 0.7f, y + s, x + s, y, 3.2f, color)
        if (on) c.rects.ring(x, y, s * 2.1f, 3f * u, Design.BRIGHT)
        val rx = x + s * 3.9f
        val rec = focus == VmsFocus.Record
        if (vms.clock.recording) c.rects.disc(rx, y, s * 0.9f, Design.ALERT) else c.rects.ring(rx, y, s * 0.9f, 3f * u, if (rec) Design.TEXT else Design.DIM)
        if (rec) c.rects.ring(rx, y, s * 2.1f, 3f * u, Design.BRIGHT)
        val beat = if (now.step >= 0) (now.step.toLong() / 4 % 4).toInt() else -1
        for (b in 0..3) c.rects.disc(x + s * 7.2f + b * s * 1.5f, y, 3.2f * u, if (b == beat) Design.accent(if (vms.shown.machine == VmsMachine.DRUMS) 1 else 0) else Design.FAINT)
        c.label("${vms.clock.bpm.toInt()}", x + s * 13.2f, y + c.m.text * 0.36f, if (on || rec) Design.TEXT else Design.DIM)
    }
}
