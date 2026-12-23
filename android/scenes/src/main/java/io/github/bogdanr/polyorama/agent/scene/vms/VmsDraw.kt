package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter
import io.github.bogdanr.polyorama.core.vms.VmsRole
import io.github.bogdanr.polyorama.core.vms.VmsRoles

/**
 * VMS-1 on a wall (plan VMS-1 v1): one picture of one machine at a time, under a rail that names the machines
 * (the one on show in its colour), shows the transport, and names that machine's pictures. With several walls in the
 * room each shows a picture of its own ([io.github.bogdanr.polyorama.core.vms.VmsInstrument.place]). Everything comes
 * from the wall's [VmsFeed]; with none (the phone's scene player) it draws nothing.
 */
class VmsDraw : SceneDraw {
    private val picture = VmsPicture()
    private val hud = VmsPadHud()
    private val card = VmsLessonCard()
    private val text = TextPainter()
    private var fails = 0
    private var dealt: Array<VmsRole> = emptyArray()
    private var dealtFor: FloatArray? = null
    private var row = FloatArray(0)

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
        val wall = s.surface == io.github.bogdanr.polyorama.core.room.Kind.WALL
        var role: VmsRole? = null
        val forced = feed.forcedRole()
        if (forced != null) { role = forced; feed.place(forced, true) }
        else if (wall && s.strips > 1 && feed.byRole()) {
            // by importance: each picture's angle from straight ahead (the room's own, or with no room known the strip's order)
            val angles = s.around?.takeIf { s.aroundAt in it.indices } ?: row.takeIf { it.size == s.strips } ?: VmsRoles.row(s.strips).also { row = it }
            val at = if (s.around != null && s.aroundAt in angles.indices) s.aroundAt else s.strip.coerceIn(0, angles.size - 1)
            if (angles !== dealtFor || dealt.size != angles.size) { dealt = VmsRoles.deal(angles); dealtFor = angles }
            role = dealt[at]
            feed.place(role, dealt.contains(VmsRole.BORN))
        } else if (wall) feed.place(s.strip, s.strips) else feed.place(0, 1)
        val now = feed.frame()
        val vms = feed.vms
        picture.words = feed::word
        // the pad's knobs, the room's speakers and the songs: what the host knows and the pictures show
        picture.hints = feed.hints(); picture.room = feed.room(); picture.songs = feed.songs()
        // An upright wall gets the frame turned: the pictures have a tall arrangement, and the rail takes two lines.
        val tall = h > w
        val fw = if (tall) Design.H else Design.W
        val fh = if (tall) Design.W else Design.H
        // opened as one picture alone (the Sampler): no rail, the picture has the wall
        val alone = vms.only != null
        // the front has the rail, the pad and the lessons; a wall beside it a line of its own; the mixer and the sand the whole wall
        val front = role == null || role == VmsRole.FRONT || role == VmsRole.ALONE
        val bare = alone || (role != null && (role.sand || role == VmsRole.MIXER))
        val top = if (bare) Design.SAFE * 0.5f else if (!front) HEAD else if (tall) RAIL + LINE2 else RAIL
        // a pad playing VMS-1 here (SMC-PAD plan PD4): the picture leaves it a strip at its foot, and goes quiet under its cheat sheet
        val pad = if (front) feed.pad() else null
        hud.strings = feed::string; hud.words = feed::word
        hud.update(pad, System.currentTimeMillis())
        // a lesson (SMC-PAD plan PD8): the picture leaves it a band of its own above the pad's strip
        val lesson = if (front) feed.lesson() else null
        card.strings = feed::string
        val band = if (lesson != null) VmsLessonCard.BAND else 0f
        val ph = fh - top - Design.SAFE * 0.5f - (if (pad != null) VmsPadHud.STRIP else 0f) - band
        val t = System.currentTimeMillis()
        // the rail (the machines and their slots, the transport, the machine's pictures) is the picture's own: its words come with the picture's
        // (the pad's instructions take the rail's place too: the whole wall is theirs)
        val how = pad != null && hud.sheet > 0f
        picture.draw(vms, now, w, h, fw, fh, 0f, top, fw, ph, VmsMetrics.WALL, TRANSPORT_X, if (how || alone || !front) Float.NaN else LINE - 10f - top, tall,
            dim = hud.dim, overlay = if (pad == null && lesson == null) null else { c ->
                if (pad != null) hud.draw(c, pad, fw, ph + band, ph + band, cursorHere = vms.cursor != null, above = top - VmsPadHud.SHEET_TOP)
                if (lesson != null) card.draw(c, lesson, fw, ph + band, picture, vms, pad, ph + band, t)
            }, headY = if (!front && !bare) HEAD_LINE - top else Float.NaN)
        val k = minOf(w / fw, h / fh)
        val ox = (w - fw * k) / 2
        val oy = (h - fh * k) / 2
        for (l in picture.labels) text.draw(l.text, ox + l.x * k, oy + (l.y + top) * k, Math.round(l.size * k), l.color, l.align, w, h)
        // (what counts is that something is on the wall: the sand has no words, and counted by them its wall was taken for an
        // empty one and drawn five times a second, owner 2026-12-23: "super slow")
        sand = role?.sand == true; pace.frame(sand)
        return picture.labels.size + picture.drawn
    }

    private var sand = false
    /** Everything moves at 30 frames a second; the sand, which is all movement, at 60 where the wall can. */
    override val wantFps: Int get() = if (sand && pace.fast) FPS_SAND else FPS
    private val pace = SandPace()

    /** Falls back to 30 frames a second on a wall that does not keep 60: an even 30 is smoother than an uneven 45. */
    private class SandPace {
        var fast = true
            private set
        private var last = 0L; private var slow = 0f
        fun frame(on: Boolean) {
            val t = System.nanoTime(); val dt = (t - last) / 1e9f; last = t
            if (!on || !fast || dt > 0.5f) { slow = 0f; return }
            slow = (slow + (if (dt > 1 / 48f) dt else -2 * dt)).coerceAtLeast(0f)
            if (slow > 1.5f) { fast = false; SceneHost.current.log("vms: the sand at 30 frames a second, this wall does not keep 60") }
        }
    }

    companion object {
        const val FPS = 30
        const val FPS_SAND = 60
        /** Height of the rail on top and its text's baseline, in design px (the rest of its layout: [VmsPicture]'s RAIL_ constants). */
        const val RAIL = 118f
        /** The room a wall beside the front keeps on top for its own line (the machine in hand, the picture's name), and that line's baseline. */
        const val HEAD = 96f
        const val HEAD_LINE = 76f
        const val LINE = 88f
        /** On an upright wall the pictures' names stand on a second line, this much lower. */
        const val LINE2 = VmsPicture.RAIL_LINE2
        /** Where the transport's Play stands on the rail: after the machines and their slots. */
        const val TRANSPORT_X = VmsPicture.RAIL_SAFE + 3 * VmsPicture.RAIL_MACHINE + 22f
    }
}
